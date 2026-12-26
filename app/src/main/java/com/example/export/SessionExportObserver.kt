package com.example.export

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/** Active execution phases shown in Recent Exports and Studio without affecting the history cap. */
enum class ActiveExportPhase(val label: String) {
    GENERATING("Generating"),
    PAUSED("Paused"),
    BUILDING("Building"),
    WRITING("Writing"),
    VALIDATING("Validating")
}

/** Unified display model for an active in-process export task. */
data class ActiveExportTask(
    val runId: String,
    val kind: ExportKind,
    val title: String,
    val phase: ActiveExportPhase,
    val statusDetail: String,
    val progressPercent: Int?,
    val destinationLabel: String,
    val canPause: Boolean = false,
    val canResume: Boolean = false,
    val canCancel: Boolean = false,
    val canCancelValidation: Boolean = false,
    val epubTaskId: String? = null
)

/**
 * Pure, process-lifetime observer replacing the old Compose `SessionExportRecorder`.
 *
 * Started once on `LexiVoiceApplication.appScope` so terminal outcomes are captured even
 * when `MainActivity` is stopped or recreated. Active tasks live in [activeTasks] and are
 * never evicted by the `SessionExportHistory.MAX_ENTRIES` terminal cap.
 *
 * Contract limitation: `ExportProgressState` and `M4bCompileProgressState` do not emit
 * producer-supplied job IDs or verified output child URIs / audio `audiobookId`. This
 * observer assigns a unique monotonic `runId` per `isRunning: false -> true` edge and
 * snapshots pending config/request at start. Rapid start+finish cycles that conflate
 * between StateFlow emissions cannot be distinguished without protected service changes.
 */
class SessionExportObserver(
    private val scope: CoroutineScope,
    private val audioStateFlow: StateFlow<ExportProgressState>,
    private val compileStateFlow: StateFlow<M4bCompileProgressState>,
    private val epubStateFlow: StateFlow<EditedBookExportUiState>,
    private val audioConfigProvider: () -> ExportBatchConfig? = { ExportStateHolder.pendingBatchConfig },
    private val compileRequestProvider: () -> M4bCompileRequest? = { M4bCompileStateHolder.pendingRequest },
    private val recordTerminal: (
        kind: ExportKind,
        name: String,
        detail: String,
        destinationLabel: String,
        destinationUri: String?,
        audiobookId: Long?,
        outcome: ExportOutcome,
        errorMessage: String?,
        onRetry: ((android.content.Context) -> Unit)?,
        fileName: String?,
        runId: String,
        isFolderDestination: Boolean?
    ) -> Unit = { kind, name, detail, destLabel, destUri, audiobookId, outcome, error, onRetry, fileName, runId, isFolder ->
        SessionExportHistory.record(
            kind = kind,
            name = name,
            detail = detail,
            destinationLabel = destLabel,
            destinationUri = destUri,
            audiobookId = audiobookId,
            outcome = outcome,
            errorMessage = error,
            onRetry = onRetry,
            fileName = fileName,
            runId = runId,
            isFolderDestination = isFolder
        )
    },
    private val updateValidationNote: (runId: String, note: String?) -> Unit = { runId, note ->
        SessionExportHistory.updateValidationNote(runId, note)
    },
    private val startAudioExport: (android.content.Context, ExportBatchConfig) -> Unit = AudioExportService::startExport,
    private val startM4bCompile: (android.content.Context, M4bCompileRequest) -> Unit = M4bCompileService::startCompile
) {
    private val started = AtomicBoolean(false)
    private val lock = Any()
    private var audioRunSeq = 0L
    private var compileRunSeq = 0L

    private val _activeTasks = MutableStateFlow<List<ActiveExportTask>>(emptyList())
    val activeTasks: StateFlow<List<ActiveExportTask>> = _activeTasks.asStateFlow()

    private var activeAudioRunId: String? = null
    private var activeAudioConfig: ExportBatchConfig? = null
    private val recordedAudioRuns = mutableSetOf<String>()

    private var activeCompileRunId: String? = null
    private var activeCompileRequest: M4bCompileRequest? = null
    private val recordedCompileRuns = mutableSetOf<String>()

    /** Starts collecting all three export state holders exactly once on [scope]. */
    fun start() {
        if (!started.compareAndSet(false, true)) return

        scope.launch {
            audioStateFlow.collect { state -> handleAudioState(state) }
        }
        scope.launch {
            compileStateFlow.collect { state -> handleCompileState(state) }
        }
        scope.launch {
            epubStateFlow.collect { state -> handleEpubState(state) }
        }
    }

    private fun handleAudioState(state: ExportProgressState) {
        if (state.isRunning) {
            val runId: String
            synchronized(lock) {
                runId = activeAudioRunId ?: run {
                    val created = "audio_run_${++audioRunSeq}"
                    activeAudioRunId = created
                    activeAudioConfig = audioConfigProvider()
                    created
                }
            }
            val config = synchronized(lock) { activeAudioConfig }
            val title = config?.sourceTitle?.takeIf { it.isNotBlank() }
                ?: state.outputFolderName.takeIf { it.isNotBlank() }
                ?: "Audiobook export"
            val detail = buildString {
                if (state.totalChapters > 0 && state.currentChapterNumber > 0) {
                    append("Chapter ${state.currentChapterNumber} of ${state.totalChapters}")
                }
                if (state.currentChapterTitle.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(state.currentChapterTitle)
                }
            }
            upsertActiveTask(
                ActiveExportTask(
                    runId = runId,
                    kind = ExportKind.AUDIOBOOK,
                    title = title,
                    phase = if (state.isPaused) ActiveExportPhase.PAUSED else ActiveExportPhase.GENERATING,
                    statusDetail = detail,
                    progressPercent = state.batchProgressPercent.takeIf { state.totalChapters > 0 }?.coerceIn(0, 100),
                    destinationLabel = state.outputFolderName,
                    canPause = !state.isPaused,
                    canResume = state.isPaused,
                    canCancel = true
                )
            )
            return
        }

        val finishedRunId: String?
        val capturedConfig: ExportBatchConfig?
        val shouldRecord: Boolean
        synchronized(lock) {
            finishedRunId = activeAudioRunId
            capturedConfig = activeAudioConfig
            activeAudioRunId = null
            activeAudioConfig = null
            shouldRecord = finishedRunId != null && recordedAudioRuns.add(finishedRunId)
        }
        if (finishedRunId != null) {
            removeActiveTask(finishedRunId)
        }
        if (shouldRecord && finishedRunId != null) {
            val name = capturedConfig?.sourceTitle?.takeIf { it.isNotBlank() }
                ?: state.outputFolderName.takeIf { it.isNotBlank() }
                ?: "Audiobook export"
            val detail = buildString {
                if (state.exportedFilesCount > 0) {
                    append("${state.exportedFilesCount} chapter(s) reported")
                }
                state.m4aCreatedName?.takeIf { it.isNotBlank() }?.let {
                    if (isNotEmpty()) append(" · ")
                    append(it)
                }
            }
            val outcome = when {
                state.isCompleted -> ExportOutcome.DONE
                state.isCancelled -> ExportOutcome.CANCELLED
                else -> ExportOutcome.FAILED
            }
            recordTerminal(
                ExportKind.AUDIOBOOK,
                name,
                detail,
                state.outputFolderName,
                capturedConfig?.outputTreeUri,
                null,
                outcome,
                state.errorMessage,
                if (capturedConfig != null && outcome != ExportOutcome.DONE) {
                    { ctx -> startAudioExport(ctx, capturedConfig) }
                } else {
                    null
                },
                null,
                finishedRunId,
                true
            )
        }
    }

    private fun handleCompileState(state: M4bCompileProgressState) {
        if (state.isRunning) {
            val runId: String
            synchronized(lock) {
                runId = activeCompileRunId ?: run {
                    val created = "compile_run_${++compileRunSeq}"
                    activeCompileRunId = created
                    activeCompileRequest = compileRequestProvider()
                    created
                }
            }
            val request = synchronized(lock) { activeCompileRequest }
            val title = request?.metadata?.title?.takeIf { it.isNotBlank() }
                ?: state.createdFileName.takeIf { it.isNotBlank() }
                ?: "Built audiobook"
            val destLabel = request?.targetFolderUri?.let { labelForExportUri(it) }.orEmpty()
            upsertActiveTask(
                ActiveExportTask(
                    runId = runId,
                    kind = ExportKind.BUILT_AUDIOBOOK,
                    title = title,
                    phase = ActiveExportPhase.BUILDING,
                    statusDetail = state.statusText,
                    progressPercent = state.progressPercent.coerceIn(0, 100),
                    destinationLabel = destLabel,
                    canPause = false,
                    canResume = false,
                    canCancel = true
                )
            )
            return
        }

        val finishedRunId: String?
        val capturedRequest: M4bCompileRequest?
        val shouldRecord: Boolean
        synchronized(lock) {
            finishedRunId = activeCompileRunId
            capturedRequest = activeCompileRequest
            activeCompileRunId = null
            activeCompileRequest = null
            shouldRecord = finishedRunId != null && recordedCompileRuns.add(finishedRunId)
        }
        if (finishedRunId != null) {
            removeActiveTask(finishedRunId)
        }
        if (shouldRecord && finishedRunId != null) {
            val name = state.createdFileName.takeIf { it.isNotBlank() }
                ?: capturedRequest?.metadata?.title?.takeIf { it.isNotBlank() }
                ?: "Built audiobook"
            val chapterCount = capturedRequest?.chapters?.size ?: 0
            val outcome = when {
                state.isCompleted -> ExportOutcome.DONE
                state.isCancelled -> ExportOutcome.CANCELLED
                else -> ExportOutcome.FAILED
            }
            recordTerminal(
                ExportKind.BUILT_AUDIOBOOK,
                name,
                if (chapterCount > 0) "$chapterCount chapter(s)" else "",
                capturedRequest?.targetFolderUri?.let { labelForExportUri(it) }.orEmpty(),
                capturedRequest?.targetFolderUri,
                state.createdAudiobookId.takeIf { it > 0L },
                outcome,
                state.errorMessage,
                if (capturedRequest != null && outcome != ExportOutcome.DONE) {
                    { ctx -> startM4bCompile(ctx, capturedRequest) }
                } else {
                    null
                },
                state.createdFileName.takeIf { it.isNotBlank() },
                finishedRunId,
                capturedRequest?.targetFolderUri?.let { isTreeOnlyExportUri(it) }
            )
        }
    }

    /**
     * Tracks active state and post-write validation notes for [EditedBookExportCoordinator].
     * Terminal `DONE` / `FAILED` rows are already recorded once per `taskId` inside the
     * coordinator itself, so we never insert a second row here.
     */
    private fun handleEpubState(state: EditedBookExportUiState) {
        when (state) {
            is EditedBookExportUiState.Writing -> {
                val pct = if (state.total > 0) ((state.processed * 100) / state.total).coerceIn(0, 100) else null
                val detail = if (state.total > 0) {
                    "${state.processed} of ${state.total} entries"
                } else {
                    "Writing edited copy…"
                }
                upsertActiveTask(
                    ActiveExportTask(
                        runId = state.taskId,
                        kind = ExportKind.EDITED_BOOK,
                        title = state.destinationName.ifBlank { "${state.bookTitle} (edited)" },
                        phase = ActiveExportPhase.WRITING,
                        statusDetail = detail,
                        progressPercent = pct,
                        destinationLabel = state.destinationName,
                        canPause = false,
                        canResume = false,
                        canCancel = false,
                        canCancelValidation = false,
                        epubTaskId = state.taskId
                    )
                )
            }
            is EditedBookExportUiState.Validating -> {
                val modeLabel = if (state.checkMode == EditedEpubCheckMode.OFFICIAL) {
                    "Official EPUBCheck"
                } else {
                    "Built-in structural check"
                }
                upsertActiveTask(
                    ActiveExportTask(
                        runId = state.taskId,
                        kind = ExportKind.EDITED_BOOK,
                        title = state.destinationName.ifBlank { "${state.bookTitle} (edited)" },
                        phase = ActiveExportPhase.VALIDATING,
                        statusDetail = modeLabel,
                        progressPercent = null,
                        destinationLabel = state.destinationName,
                        canPause = false,
                        canResume = false,
                        canCancel = false,
                        canCancelValidation = true,
                        epubTaskId = state.taskId
                    )
                )
            }
            is EditedBookExportUiState.CancelledValidation -> {
                removeActiveByKind(ExportKind.EDITED_BOOK)
                updateValidationNote(state.taskId, "Check cancelled (file saved)")
            }
            is EditedBookExportUiState.Completed -> {
                removeActiveByKind(ExportKind.EDITED_BOOK)
                val note = when (val v = state.validation) {
                    is EditedValidationOutcome.Skipped -> "Not checked: ${v.reason}"
                    is EditedValidationOutcome.Checked -> "${v.report.engine}: ${v.report.summary()}"
                    is EditedValidationOutcome.TimedOut -> "Check timed out (file saved)"
                    is EditedValidationOutcome.Failed -> "Check failed (file saved)"
                    EditedValidationOutcome.Cancelled -> "Check cancelled (file saved)"
                }
                updateValidationNote(state.taskId, note)
            }
            is EditedBookExportUiState.Failed -> {
                removeActiveByKind(ExportKind.EDITED_BOOK)
            }
            EditedBookExportUiState.Idle -> {
                removeActiveByKind(ExportKind.EDITED_BOOK)
            }
        }
    }

    private fun upsertActiveTask(task: ActiveExportTask) {
        _activeTasks.update { current ->
            val without = current.filterNot { it.kind == task.kind && it.runId != task.runId }
            val index = without.indexOfFirst { it.runId == task.runId }
            if (index >= 0) {
                without.toMutableList().apply { set(index, task) }
            } else {
                listOf(task) + without
            }
        }
    }

    private fun removeActiveTask(runId: String) {
        _activeTasks.update { current -> current.filterNot { it.runId == runId } }
    }

    private fun removeActiveByKind(kind: ExportKind) {
        _activeTasks.update { current -> current.filterNot { it.kind == kind } }
    }
}

/** Last readable segment of a SAF tree or document URI / path. */
fun labelForExportUri(uri: String): String {
    val decoded = runCatching { URLDecoder.decode(uri, StandardCharsets.UTF_8.name()) }.getOrDefault(uri)
    val tail = decoded.substringAfterLast("/tree/", decoded).substringAfterLast(':')
    return tail.substringAfterLast('/').ifBlank { decoded.substringAfterLast('/') }
}

/**
 * True only when [uriString] represents a directory tree (not a single document URI
 * constructed via `buildDocumentUriUsingTree`, which contains both `/tree/` and `/document/`).
 */
fun isTreeOnlyExportUri(uriString: String): Boolean =
    uriString.contains("/tree/") && !uriString.contains("/document/")

/** Accurate MIME type for opening or sharing an [ExportRecord]. */
fun mimeTypeForExportRecord(record: ExportRecord): String {
    val uri = record.destinationUri.orEmpty()
    val isFolder = record.isFolderDestination ?: isTreeOnlyExportUri(uri)
    if (isFolder) return "vnd.android.document/directory"
    return when (record.kind) {
        ExportKind.EDITED_BOOK -> "application/epub+zip"
        ExportKind.BUILT_AUDIOBOOK -> "audio/mp4"
        ExportKind.AUDIOBOOK -> {
            val lower = (record.fileName ?: uri).lowercase()
            if (lower.endsWith(".m4b") || lower.endsWith(".m4a")) "audio/mp4" else "audio/mpeg"
        }
    }
}
