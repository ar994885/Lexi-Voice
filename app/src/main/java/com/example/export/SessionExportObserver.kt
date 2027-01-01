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
 * Consumes producer-supplied `runId`, verified `savedChaptersCount`, actual
 * `outputFolderUri`, and `savedArtifactUris` from `ExportProgressState` (F02/F03/F04).
 * M4B compilation observation is retired (F01).
 */
class SessionExportObserver(
    private val scope: CoroutineScope,
    private val audioStateFlow: StateFlow<ExportProgressState>,
    private val epubStateFlow: StateFlow<EditedBookExportUiState>,
    private val audioConfigProvider: () -> ExportBatchConfig? = { ExportStateHolder.pendingBatchConfig },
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
        isFolderDestination: Boolean?,
        savedArtifactUris: List<String>
    ) -> Unit = { kind, name, detail, destLabel, destUri, audiobookId, outcome, error, onRetry, fileName, runId, isFolder, artifacts ->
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
            isFolderDestination = isFolder,
            savedArtifactUris = artifacts
        )
    },
    private val updateValidationNote: (runId: String, note: String?) -> Unit = { runId, note ->
        SessionExportHistory.updateValidationNote(runId, note)
    },
    private val startAudioExport: (android.content.Context, ExportBatchConfig) -> Unit = { ctx, cfg ->
        AudioExportService.startExport(ctx, cfg)
    }
) {
    private val started = AtomicBoolean(false)
    private val lock = Any()
    private var audioRunSeq = 0L

    private val _activeTasks = MutableStateFlow<List<ActiveExportTask>>(emptyList())
    val activeTasks: StateFlow<List<ActiveExportTask>> = _activeTasks.asStateFlow()

    private var activeAudioRunId: String? = null
    private var activeAudioConfig: ExportBatchConfig? = null
    private val recordedAudioRuns = mutableSetOf<String>()

    /** Starts collecting MP3 audio and edited EPUB export state holders once on [scope]. */
    fun start() {
        if (!started.compareAndSet(false, true)) return

        scope.launch {
            audioStateFlow.collect { state -> handleAudioState(state) }
        }
        scope.launch {
            epubStateFlow.collect { state -> handleEpubState(state) }
        }
    }

    private fun handleAudioState(state: ExportProgressState) {
        val stateRunId = state.runId.takeIf { it.isNotBlank() }

        if (state.isRunning) {
            val runId: String
            val config: ExportBatchConfig?
            synchronized(lock) {
                val existing = activeAudioRunId
                if (existing == null || (stateRunId != null && stateRunId != existing)) {
                    // Close out a prior orphaned active id if a new run took over.
                    val created = stateRunId ?: "audio_run_${++audioRunSeq}"
                    activeAudioRunId = created
                    val candidate = audioConfigProvider()
                    activeAudioConfig = candidate?.takeIf {
                        stateRunId == null || it.runId.isBlank() || it.runId == stateRunId
                    }
                    runId = created
                } else {
                    runId = existing
                    if (activeAudioConfig == null) {
                        val candidate = audioConfigProvider()
                        activeAudioConfig = candidate?.takeIf {
                            stateRunId == null || it.runId.isBlank() || it.runId == stateRunId
                        }
                    }
                }
                config = activeAudioConfig
            }
            val title = config?.sourceTitle?.takeIf { it.isNotBlank() }
                ?: state.outputFolderName.takeIf { it.isNotBlank() }
                ?: "Audiobook export"
            val total = state.requestedChaptersCount.takeIf { it > 0 } ?: state.totalChapters
            val detail = buildString {
                if (total > 0 && state.currentChapterNumber > 0) {
                    append("Chapter ${state.currentChapterNumber} of $total")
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
                    progressPercent = state.batchProgressPercent.takeIf { total > 0 }?.coerceIn(0, 100),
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
            val active = activeAudioRunId
            // Reject stale terminal callbacks belonging to a different run.
            if (active != null && stateRunId != null && stateRunId != active) return
            finishedRunId = active
            capturedConfig = activeAudioConfig
            activeAudioRunId = null
            activeAudioConfig = null
            shouldRecord = finishedRunId != null && recordedAudioRuns.add(finishedRunId)
        }
        if (finishedRunId != null) {
            removeActiveTask(finishedRunId)
        }
        if (shouldRecord && finishedRunId != null) {
            val ledger = state.runLedger
            val name = ledger?.sourceTitle?.takeIf { it.isNotBlank() }
                ?: capturedConfig?.sourceTitle?.takeIf { it.isNotBlank() }
                ?: state.outputFolderName.takeIf { it.isNotBlank() }
                ?: "Audiobook export"
            val savedCount = ledger?.counts?.succeeded
                ?: state.savedChaptersCount.takeIf { it > 0 }
                ?: state.exportedFilesCount.coerceAtLeast(0)
            val requestedCount = ledger?.counts?.selected
                ?: state.requestedChaptersCount.takeIf { it > 0 }
                ?: state.totalChapters.takeIf { it > 0 }
                ?: capturedConfig?.chapters?.size
                ?: 0
            val detail = ledger?.headline?.takeIf { it.isNotBlank() }
                ?: formatSavedChaptersDetail(savedCount, requestedCount)
            val outcome = when {
                ledger != null -> when (ledger.outcomeKind) {
                    ExportRunOutcomeKind.COMPLETED_ALL,
                    ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED -> ExportOutcome.DONE
                    ExportRunOutcomeKind.CANCELLED -> ExportOutcome.CANCELLED
                    ExportRunOutcomeKind.INCOMPLETE_FAILED,
                    ExportRunOutcomeKind.INTERRUPTED,
                    ExportRunOutcomeKind.ACTIVE -> ExportOutcome.FAILED
                }
                state.isCompleted && savedCount > 0 -> ExportOutcome.DONE
                state.isCancelled -> ExportOutcome.CANCELLED
                else -> ExportOutcome.FAILED
            }
            val terminalError = when {
                outcome == ExportOutcome.DONE -> null
                ledger != null && ledger.subheadline.isNotBlank() -> ledger.subheadline
                else -> state.errorMessage
            }
            // Prefer the actual child output folder URI reported by the service (F04).
            // Never silently guess a child path from the base tree URI.
            val recordedDestUri = ledger?.actualFolderUri?.takeIf { it.isNotBlank() }
                ?: state.outputFolderUri?.takeIf { it.isNotBlank() }
                ?: capturedConfig?.outputTreeUri?.takeIf { it.isNotBlank() }
            val targetedRetryMode = ledger?.let { ExportRetryPlanner.availableActions(it).firstOrNull()?.mode }
            val targetedRetryConfig = if (ledger != null && targetedRetryMode != null) {
                ExportRetryPlanner.buildConfigForMode(ledger, targetedRetryMode)
            } else {
                // A rejected targeted plan with no ledger must not resurrect a stale
                // captured configuration. Current actionable lineage is in Recent exports.
                capturedConfig?.takeIf { it.retryContext == null }?.copy(runId = "")
            }
            recordTerminal(
                ExportKind.AUDIOBOOK,
                name,
                detail,
                ledger?.outputFolderName?.takeIf { it.isNotBlank() } ?: state.outputFolderName,
                recordedDestUri,
                null,
                outcome,
                terminalError,
                if (targetedRetryConfig != null && outcome != ExportOutcome.DONE) {
                    { ctx -> startAudioExport(ctx, targetedRetryConfig) }
                } else {
                    null
                },
                null,
                finishedRunId,
                state.isFolderDestination,
                ledger?.succeededChapters?.mapNotNull { it.fileUri } ?: state.savedArtifactUris
            )
            if (ledger != null) {
                SessionExportHistory.attachRunLedger(finishedRunId, ledger)
            }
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

/** Formats accurate chapter MP3 counts without counting cover, sync map, or retired M4B files. */
fun formatSavedChaptersDetail(savedCount: Int, requestedCount: Int): String = when {
    requestedCount > 0 && savedCount < requestedCount -> "$savedCount of $requestedCount chapters saved"
    savedCount == 1 -> "1 chapter saved"
    savedCount > 1 -> "$savedCount chapters saved"
    requestedCount > 0 -> "0 of $requestedCount chapters saved"
    else -> "0 chapters saved"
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
