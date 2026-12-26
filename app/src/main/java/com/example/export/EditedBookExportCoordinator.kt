package com.example.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI

/** Supported validation modes for edited EPUB exports. */
object EditedEpubCheckMode {
    const val BUILTIN = "builtin"
    const val OFFICIAL = "official"
    const val SKIP = "skip"

    fun normalize(raw: String): String = when (raw) {
        BUILTIN, OFFICIAL, SKIP -> raw
        else -> BUILTIN
    }
}

/**
 * One field shown in Step 5 metadata review.
 *
 * [originalValue] is populated only when the app actually holds the original value
 * (currently Title, Author, and Language from `BookEntity`). For the other 9 OPF
 * fields it is `null`, so the UI explicitly says the original is not available
 * instead of fabricating an empty original.
 */
data class EditedMetadataFieldDiff(
    val label: String,
    val originalValue: String?,
    val newValue: String,
    val isExpandable: Boolean = false
)

/** Builds the complete Step 5 diff across all 12 submitted metadata fields. */
fun buildEditedMetadataDiff(
    bookTitle: String,
    bookAuthor: String,
    bookLanguage: String,
    title: String,
    subtitle: String,
    author: String,
    language: String,
    series: String,
    seriesIndex: String,
    publisher: String,
    date: String,
    identifier: String,
    rights: String,
    subjects: List<String>,
    synopsis: String
): List<EditedMetadataFieldDiff> {
    val diffs = mutableListOf<EditedMetadataFieldDiff>()

    val trimmedTitle = title.trim()
    if (trimmedTitle.isNotEmpty() && trimmedTitle != bookTitle) {
        diffs += EditedMetadataFieldDiff("Title", bookTitle, trimmedTitle)
    }
    val trimmedSubtitle = subtitle.trim()
    if (trimmedSubtitle.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff("Subtitle", null, trimmedSubtitle)
    }
    val trimmedAuthor = author.trim()
    if (trimmedAuthor.isNotEmpty() && trimmedAuthor != bookAuthor) {
        diffs += EditedMetadataFieldDiff("Author", bookAuthor, trimmedAuthor)
    }
    val trimmedLanguage = language.trim()
    if (trimmedLanguage.isNotEmpty() && trimmedLanguage != bookLanguage) {
        diffs += EditedMetadataFieldDiff("Language", bookLanguage, trimmedLanguage)
    }
    val trimmedSeries = series.trim()
    if (trimmedSeries.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff("Series", null, trimmedSeries)
    }
    val trimmedSeriesIndex = seriesIndex.trim()
    if (trimmedSeriesIndex.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff("Series index", null, trimmedSeriesIndex)
    }
    val trimmedPublisher = publisher.trim()
    if (trimmedPublisher.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff("Publisher", null, trimmedPublisher)
    }
    val trimmedDate = date.trim()
    if (trimmedDate.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff("Date", null, trimmedDate)
    }
    val trimmedIdentifier = identifier.trim()
    if (trimmedIdentifier.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff("Identifier", null, trimmedIdentifier)
    }
    val trimmedRights = rights.trim()
    if (trimmedRights.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff("Rights", null, trimmedRights)
    }
    val cleanSubjects = subjects.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (cleanSubjects.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff(
            label = "Subjects",
            originalValue = null,
            newValue = cleanSubjects.joinToString(", "),
            isExpandable = true
        )
    }
    val trimmedSynopsis = synopsis.trim()
    if (trimmedSynopsis.isNotEmpty()) {
        diffs += EditedMetadataFieldDiff(
            label = "Synopsis",
            originalValue = null,
            newValue = trimmedSynopsis,
            isExpandable = true
        )
    }
    return diffs
}

/**
 * Checks whether [destinationUriString] appears to refer to the same document as the
 * original EPUB so we never overwrite the source file in place.
 */
fun isSameDocumentDestination(
    sourceFileKey: String,
    isDirectPath: Boolean,
    destinationUriString: String,
    sourceAuthority: String? = null,
    sourceDocId: String? = null,
    destAuthority: String? = null,
    destDocId: String? = null
): Boolean {
    val srcRaw = sourceFileKey.trim()
    val dstRaw = destinationUriString.trim()
    if (srcRaw.isEmpty() || dstRaw.isEmpty()) return false
    if (srcRaw == dstRaw) return true

    if (!sourceAuthority.isNullOrBlank() &&
        !destAuthority.isNullOrBlank() &&
        !sourceDocId.isNullOrBlank() &&
        !destDocId.isNullOrBlank() &&
        sourceAuthority == destAuthority &&
        sourceDocId == destDocId
    ) {
        return true
    }

    if (isDirectPath) {
        val srcPath = normalizePathOrNull(srcRaw)
        val dstPath = normalizePathOrNull(dstRaw)
        if (srcPath != null && dstPath != null && srcPath == dstPath) {
            return true
        }
    }
    return false
}

private fun normalizePathOrNull(value: String): String? {
    val path = if (value.startsWith("file://")) {
        runCatching { URI(value).path }.getOrNull() ?: value.removePrefix("file://")
    } else if (!value.contains("://")) {
        value
    } else {
        return null
    }
    if (path.isBlank()) return null
    return runCatching { File(path).canonicalPath }.getOrElse {
        File(path).absolutePath.trimEnd('/')
    }
}

/** Validation result attached to a successfully written edited EPUB. */
sealed class EditedValidationOutcome {
    data class Skipped(val reason: String) : EditedValidationOutcome()
    data class Checked(val report: EpubValidationReport) : EditedValidationOutcome()
    data class TimedOut(val message: String) : EditedValidationOutcome()
    data class Failed(val message: String) : EditedValidationOutcome()
    data object Cancelled : EditedValidationOutcome()
}

/**
 * Classifies [EpubCheckRunner.Result] without relying on protected changes to `EpubCheckRunner`.
 *
 * `EpubCheckRunner.validate(...)` returns `Result(false, "", emptyList(), "EPUBCheck timed out")`
 * on its 4-minute timeout and `null` when unavailable or when copying the URI fails.
 */
object EditedValidationClassifier {
    fun classifyOfficialResult(result: EpubCheckRunner.Result?): EditedValidationOutcome {
        if (result == null) {
            return EditedValidationOutcome.Failed(
                "Official EPUBCheck could not read the saved file or is not installed."
            )
        }
        val failure = result.failure
        if (!failure.isNullOrBlank()) {
            return if (failure.contains("timed out", ignoreCase = true)) {
                EditedValidationOutcome.TimedOut("The official check timed out after 4 minutes.")
            } else {
                EditedValidationOutcome.Failed(failure)
            }
        }
        return EditedValidationOutcome.Checked(result.asReport())
    }
}

/** Immutable snapshot captured when the user confirms export. */
data class EditedBookExportRequest(
    val taskId: String,
    val bookId: Long,
    val bookTitle: String,
    val sourceFileKey: String,
    val isDirectPath: Boolean,
    val applyRules: Boolean,
    val metadata: EpubMetadataOverride,
    val destinationUriString: String,
    val destinationName: String,
    val checkMode: String
)

/** App-scoped state machine for the single in-process edited-book export. */
sealed class EditedBookExportUiState {
    data object Idle : EditedBookExportUiState()

    data class Writing(
        val taskId: String,
        val bookId: Long,
        val bookTitle: String,
        val destinationUriString: String,
        val destinationName: String,
        val processed: Int = 0,
        val total: Int = 0
    ) : EditedBookExportUiState()

    data class Validating(
        val taskId: String,
        val bookId: Long,
        val bookTitle: String,
        val destinationUriString: String,
        val destinationName: String,
        val processedChapters: Int,
        val checkMode: String,
        val elapsedSeconds: Int = 0
    ) : EditedBookExportUiState()

    data class Completed(
        val taskId: String,
        val bookId: Long,
        val bookTitle: String,
        val destinationUriString: String,
        val destinationName: String,
        val processedChapters: Int,
        val validation: EditedValidationOutcome
    ) : EditedBookExportUiState()

    data class CancelledValidation(
        val taskId: String,
        val bookId: Long,
        val bookTitle: String,
        val destinationUriString: String,
        val destinationName: String,
        val processedChapters: Int
    ) : EditedBookExportUiState()

    data class Failed(
        val taskId: String,
        val bookId: Long,
        val bookTitle: String,
        val destinationUriString: String,
        val destinationName: String,
        val errorMessage: String,
        val writeAttempted: Boolean = true
    ) : EditedBookExportUiState()

    val isActive: Boolean
        get() = this is Writing || this is Validating

    val activeTaskId: String?
        get() = when (this) {
            Idle -> null
            is Writing -> taskId
            is Validating -> taskId
            is Completed -> taskId
            is CancelledValidation -> taskId
            is Failed -> taskId
        }

    val activeBookId: Long?
        get() = when (this) {
            Idle -> null
            is Writing -> bookId
            is Validating -> bookId
            is Completed -> bookId
            is CancelledValidation -> bookId
            is Failed -> bookId
        }

    val activeBookTitle: String?
        get() = when (this) {
            Idle -> null
            is Writing -> bookTitle
            is Validating -> bookTitle
            is Completed -> bookTitle
            is CancelledValidation -> bookTitle
            is Failed -> bookTitle
        }
}

/** Event passed to [SessionExportHistory] exactly once per write attempt. */
data class EditedExportHistoryEvent(
    val name: String,
    val detail: String,
    val destinationLabel: String,
    val destinationUri: String?,
    val outcome: ExportOutcome,
    val errorMessage: String?,
    val fileName: String?,
    val runId: String? = null
)

/**
 * Process-scoped coordinator for the edited EPUB export flow.
 *
 * Lives on `LexiVoiceApplication` so leaving the screen or rotating preserves progress,
 * validation elapsed time, cancel-validation safety, and terminal results without
 * risking duplicate launches or stale callback overwrites.
 */
class EditedBookExportCoordinator(
    private val scope: CoroutineScope,
    private val recordHistory: (EditedExportHistoryEvent) -> Unit = { event ->
        SessionExportHistory.record(
            kind = ExportKind.EDITED_BOOK,
            name = event.name,
            detail = event.detail,
            destinationLabel = event.destinationLabel,
            destinationUri = event.destinationUri,
            audiobookId = null,
            outcome = event.outcome,
            errorMessage = event.errorMessage,
            onRetry = null,
            fileName = event.fileName,
            runId = event.runId,
            isFolderDestination = false
        )
    },
    private val tickIntervalMs: Long = 1_000L
) {
    private val lock = Any()
    private val _state = MutableStateFlow<EditedBookExportUiState>(EditedBookExportUiState.Idle)
    val state: StateFlow<EditedBookExportUiState> = _state.asStateFlow()

    private var taskSequence = 0L
    private var validationGeneration = 0L
    private val historyRecordedTasks = mutableSetOf<String>()

    @Volatile
    var currentExportJob: Job? = null
        private set

    private var currentValidationJob: Job? = null
    private var currentElapsedJob: Job? = null

    /**
     * Atomically launches a new edited EPUB export if no other export/validation is active.
     *
     * Returns the assigned `taskId`, or `null` when refused because another task is active.
     */
    fun tryStartExport(
        bookId: Long,
        bookTitle: String,
        sourceFileKey: String,
        isDirectPath: Boolean,
        applyRules: Boolean,
        metadata: EpubMetadataOverride,
        destinationUriString: String,
        destinationName: String,
        checkMode: String,
        exportFn: suspend (request: EditedBookExportRequest, onProgress: (Int, Int) -> Unit) -> EpubExportResult,
        validateBuiltInFn: suspend (destinationUriString: String) -> EpubValidationReport,
        validateOfficialFn: suspend (destinationUriString: String) -> EpubCheckRunner.Result?,
        isOfficialAvailableFn: () -> Boolean,
        onExportJobChanged: (Job?) -> Unit = {},
        onFinished: (EditedBookExportRequest) -> Unit = {}
    ): String? {
        val request: EditedBookExportRequest
        synchronized(lock) {
            if (_state.value.isActive || currentExportJob?.isActive == true) {
                return null
            }
            val taskId = "epub_export_${++taskSequence}"
            request = EditedBookExportRequest(
                taskId = taskId,
                bookId = bookId,
                bookTitle = bookTitle,
                sourceFileKey = sourceFileKey,
                isDirectPath = isDirectPath,
                applyRules = applyRules,
                metadata = metadata,
                destinationUriString = destinationUriString,
                destinationName = destinationName,
                checkMode = EditedEpubCheckMode.normalize(checkMode)
            )
            _state.value = EditedBookExportUiState.Writing(
                taskId = taskId,
                bookId = bookId,
                bookTitle = bookTitle,
                destinationUriString = destinationUriString,
                destinationName = destinationName
            )
        }

        val job = scope.launch {
            var completedWrite = false
            var processedChapters = 0
            try {
                val exportResult = exportFn(request) { done, total ->
                    synchronized(lock) {
                        val cur = _state.value
                        if (cur is EditedBookExportUiState.Writing && cur.taskId == request.taskId) {
                            _state.value = cur.copy(processed = done, total = total)
                        }
                    }
                }
                if (exportResult.success) {
                    completedWrite = true
                    processedChapters = exportResult.processedChapters
                    recordHistoryOnce(
                        request.taskId,
                        EditedExportHistoryEvent(
                            name = request.destinationName.ifBlank { "${request.bookTitle} (edited)" },
                            detail = "${exportResult.processedChapters} chapter(s)",
                            destinationLabel = request.destinationName,
                            destinationUri = request.destinationUriString,
                            outcome = ExportOutcome.DONE,
                            errorMessage = null,
                            fileName = request.destinationName.takeIf { it.isNotBlank() },
                            runId = request.taskId
                        )
                    )
                } else {
                    val reason = exportResult.errorMessage?.takeIf { it.isNotBlank() }
                        ?: "The copy could not be written."
                    recordHistoryOnce(
                        request.taskId,
                        EditedExportHistoryEvent(
                            name = request.destinationName.ifBlank { "${request.bookTitle} (edited)" },
                            detail = "Write failed",
                            destinationLabel = request.destinationName,
                            destinationUri = null,
                            outcome = ExportOutcome.FAILED,
                            errorMessage = reason,
                            fileName = null,
                            runId = request.taskId
                        )
                    )
                    synchronized(lock) {
                        if (_state.value.activeTaskId == request.taskId) {
                            _state.value = EditedBookExportUiState.Failed(
                                taskId = request.taskId,
                                bookId = request.bookId,
                                bookTitle = request.bookTitle,
                                destinationUriString = request.destinationUriString,
                                destinationName = request.destinationName,
                                errorMessage = reason,
                                writeAttempted = true
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                if (!completedWrite) {
                    val reason = "Export was interrupted before completion."
                    recordHistoryOnce(
                        request.taskId,
                        EditedExportHistoryEvent(
                            name = request.destinationName.ifBlank { "${request.bookTitle} (edited)" },
                            detail = "Write interrupted",
                            destinationLabel = request.destinationName,
                            destinationUri = null,
                            outcome = ExportOutcome.FAILED,
                            errorMessage = reason,
                            fileName = null,
                            runId = request.taskId
                        )
                    )
                    synchronized(lock) {
                        if (_state.value.activeTaskId == request.taskId) {
                            _state.value = EditedBookExportUiState.Failed(
                                taskId = request.taskId,
                                bookId = request.bookId,
                                bookTitle = request.bookTitle,
                                destinationUriString = request.destinationUriString,
                                destinationName = request.destinationName,
                                errorMessage = reason,
                                writeAttempted = true
                            )
                        }
                    }
                }
                throw ce
            } catch (t: Throwable) {
                if (!completedWrite) {
                    val reason = t.message?.takeIf { it.isNotBlank() } ?: "The copy could not be written."
                    recordHistoryOnce(
                        request.taskId,
                        EditedExportHistoryEvent(
                            name = request.destinationName.ifBlank { "${request.bookTitle} (edited)" },
                            detail = "Write failed",
                            destinationLabel = request.destinationName,
                            destinationUri = null,
                            outcome = ExportOutcome.FAILED,
                            errorMessage = reason,
                            fileName = null,
                            runId = request.taskId
                        )
                    )
                    synchronized(lock) {
                        if (_state.value.activeTaskId == request.taskId) {
                            _state.value = EditedBookExportUiState.Failed(
                                taskId = request.taskId,
                                bookId = request.bookId,
                                bookTitle = request.bookTitle,
                                destinationUriString = request.destinationUriString,
                                destinationName = request.destinationName,
                                errorMessage = reason,
                                writeAttempted = true
                            )
                        }
                    }
                }
            } finally {
                synchronized(lock) {
                    currentExportJob = null
                }
                onExportJobChanged(null)
                runCatching { onFinished(request) }
            }

            if (completedWrite) {
                startPostWriteValidation(
                    request = request,
                    processedChapters = processedChapters,
                    validateBuiltInFn = validateBuiltInFn,
                    validateOfficialFn = validateOfficialFn,
                    isOfficialAvailableFn = isOfficialAvailableFn
                )
            }
        }

        synchronized(lock) {
            currentExportJob = job
        }
        onExportJobChanged(job)
        return request.taskId
    }

    private fun startPostWriteValidation(
        request: EditedBookExportRequest,
        processedChapters: Int,
        validateBuiltInFn: suspend (destinationUriString: String) -> EpubValidationReport,
        validateOfficialFn: suspend (destinationUriString: String) -> EpubCheckRunner.Result?,
        isOfficialAvailableFn: () -> Boolean
    ) {
        when (request.checkMode) {
            EditedEpubCheckMode.SKIP -> {
                synchronized(lock) {
                    if (_state.value.activeTaskId == request.taskId) {
                        _state.value = EditedBookExportUiState.Completed(
                            taskId = request.taskId,
                            bookId = request.bookId,
                            bookTitle = request.bookTitle,
                            destinationUriString = request.destinationUriString,
                            destinationName = request.destinationName,
                            processedChapters = processedChapters,
                            validation = EditedValidationOutcome.Skipped("You skipped the check.")
                        )
                    }
                }
            }
            EditedEpubCheckMode.OFFICIAL -> {
                val available = runCatching { isOfficialAvailableFn() }.getOrDefault(false)
                if (!available) {
                    synchronized(lock) {
                        if (_state.value.activeTaskId == request.taskId) {
                            _state.value = EditedBookExportUiState.Completed(
                                taskId = request.taskId,
                                bookId = request.bookId,
                                bookTitle = request.bookTitle,
                                destinationUriString = request.destinationUriString,
                                destinationName = request.destinationName,
                                processedChapters = processedChapters,
                                validation = EditedValidationOutcome.Skipped(
                                    "Official EPUBCheck was not downloaded yet."
                                )
                            )
                        }
                    }
                } else {
                    launchValidationJob(
                        taskId = request.taskId,
                        bookId = request.bookId,
                        bookTitle = request.bookTitle,
                        destinationUriString = request.destinationUriString,
                        destinationName = request.destinationName,
                        processedChapters = processedChapters,
                        checkMode = EditedEpubCheckMode.OFFICIAL
                    ) {
                        val result = validateOfficialFn(request.destinationUriString)
                        EditedValidationClassifier.classifyOfficialResult(result)
                    }
                }
            }
            else -> {
                launchValidationJob(
                    taskId = request.taskId,
                    bookId = request.bookId,
                    bookTitle = request.bookTitle,
                    destinationUriString = request.destinationUriString,
                    destinationName = request.destinationName,
                    processedChapters = processedChapters,
                    checkMode = EditedEpubCheckMode.BUILTIN
                ) {
                    val report = validateBuiltInFn(request.destinationUriString)
                    EditedValidationOutcome.Checked(report)
                }
            }
        }
    }

    /**
     * Cancels only the active validation job while preserving the already-written file.
     * Guarded by `(taskId, validationGeneration)` so even if `EpubCheckRunner` swallows
     * `CancellationException`, its stale return value cannot overwrite this state.
     */
    fun cancelValidation(taskId: String): Boolean {
        val jobToCancel: Job?
        val elapsedToCancel: Job?
        synchronized(lock) {
            val cur = _state.value
            if (cur !is EditedBookExportUiState.Validating || cur.taskId != taskId) {
                return false
            }
            validationGeneration++
            jobToCancel = currentValidationJob
            elapsedToCancel = currentElapsedJob
            currentValidationJob = null
            currentElapsedJob = null
            _state.value = EditedBookExportUiState.CancelledValidation(
                taskId = cur.taskId,
                bookId = cur.bookId,
                bookTitle = cur.bookTitle,
                destinationUriString = cur.destinationUriString,
                destinationName = cur.destinationName,
                processedChapters = cur.processedChapters
            )
        }
        elapsedToCancel?.cancel()
        jobToCancel?.cancel()
        return true
    }

    /**
     * Runs the built-in structural checker on the already-saved file without re-exporting.
     */
    fun runBuiltInCheckOnSavedCopy(
        taskId: String,
        validateBuiltInFn: suspend (destinationUriString: String) -> EpubValidationReport
    ): Boolean {
        val bookId: Long
        val bookTitle: String
        val destinationUriString: String
        val destinationName: String
        val processedChapters: Int
        synchronized(lock) {
            when (val cur = _state.value) {
                is EditedBookExportUiState.CancelledValidation -> {
                    if (cur.taskId != taskId) return false
                    bookId = cur.bookId
                    bookTitle = cur.bookTitle
                    destinationUriString = cur.destinationUriString
                    destinationName = cur.destinationName
                    processedChapters = cur.processedChapters
                }
                is EditedBookExportUiState.Completed -> {
                    if (cur.taskId != taskId) return false
                    bookId = cur.bookId
                    bookTitle = cur.bookTitle
                    destinationUriString = cur.destinationUriString
                    destinationName = cur.destinationName
                    processedChapters = cur.processedChapters
                }
                else -> return false
            }
        }
        launchValidationJob(
            taskId = taskId,
            bookId = bookId,
            bookTitle = bookTitle,
            destinationUriString = destinationUriString,
            destinationName = destinationName,
            processedChapters = processedChapters,
            checkMode = EditedEpubCheckMode.BUILTIN
        ) {
            EditedValidationOutcome.Checked(validateBuiltInFn(destinationUriString))
        }
        return true
    }

    /** Transitions a cancelled or failed validation state to completed/unchecked without re-exporting. */
    fun keepUnchecked(taskId: String): Boolean {
        synchronized(lock) {
            return when (val cur = _state.value) {
                is EditedBookExportUiState.CancelledValidation -> {
                    if (cur.taskId != taskId) return false
                    _state.value = EditedBookExportUiState.Completed(
                        taskId = cur.taskId,
                        bookId = cur.bookId,
                        bookTitle = cur.bookTitle,
                        destinationUriString = cur.destinationUriString,
                        destinationName = cur.destinationName,
                        processedChapters = cur.processedChapters,
                        validation = EditedValidationOutcome.Skipped("Kept unchecked.")
                    )
                    true
                }
                is EditedBookExportUiState.Completed -> {
                    if (cur.taskId != taskId) return false
                    if (cur.validation is EditedValidationOutcome.TimedOut ||
                        cur.validation is EditedValidationOutcome.Failed ||
                        cur.validation is EditedValidationOutcome.Cancelled
                    ) {
                        _state.value = cur.copy(
                            validation = EditedValidationOutcome.Skipped("Kept unchecked.")
                        )
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }

    /**
     * Resets the coordinator to [EditedBookExportUiState.Idle] only when the current
     * terminal state matches [taskId]. Never cancels or clears an active/unrelated task.
     */
    fun acknowledgeResult(taskId: String): Boolean {
        synchronized(lock) {
            val cur = _state.value
            if (cur.isActive || cur.activeTaskId != taskId) return false
            _state.value = EditedBookExportUiState.Idle
            return true
        }
    }

    private fun launchValidationJob(
        taskId: String,
        bookId: Long,
        bookTitle: String,
        destinationUriString: String,
        destinationName: String,
        processedChapters: Int,
        checkMode: String,
        block: suspend () -> EditedValidationOutcome
    ) {
        val myGeneration: Long
        val previousElapsed: Job?
        val previousValidation: Job?
        synchronized(lock) {
            myGeneration = ++validationGeneration
            previousElapsed = currentElapsedJob
            previousValidation = currentValidationJob
            _state.value = EditedBookExportUiState.Validating(
                taskId = taskId,
                bookId = bookId,
                bookTitle = bookTitle,
                destinationUriString = destinationUriString,
                destinationName = destinationName,
                processedChapters = processedChapters,
                checkMode = checkMode,
                elapsedSeconds = 0
            )
        }
        previousElapsed?.cancel()
        previousValidation?.cancel()

        val elapsedJob = scope.launch {
            while (true) {
                delay(tickIntervalMs)
                synchronized(lock) {
                    val cur = _state.value
                    if (cur is EditedBookExportUiState.Validating &&
                        cur.taskId == taskId &&
                        validationGeneration == myGeneration
                    ) {
                        _state.value = cur.copy(elapsedSeconds = cur.elapsedSeconds + 1)
                    } else {
                        return@launch
                    }
                }
            }
        }

        val validationJob = scope.launch {
            val outcome = try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                EditedValidationOutcome.Failed(
                    t.message?.takeIf { it.isNotBlank() } ?: "Validation could not complete."
                )
            } finally {
                synchronized(lock) {
                    if (validationGeneration == myGeneration) {
                        currentElapsedJob?.cancel()
                        currentElapsedJob = null
                        currentValidationJob = null
                    }
                }
            }
            synchronized(lock) {
                if (validationGeneration == myGeneration && _state.value.activeTaskId == taskId) {
                    _state.value = EditedBookExportUiState.Completed(
                        taskId = taskId,
                        bookId = bookId,
                        bookTitle = bookTitle,
                        destinationUriString = destinationUriString,
                        destinationName = destinationName,
                        processedChapters = processedChapters,
                        validation = outcome
                    )
                }
            }
        }

        synchronized(lock) {
            if (validationGeneration == myGeneration) {
                currentElapsedJob = elapsedJob
                currentValidationJob = validationJob
            } else {
                elapsedJob.cancel()
                validationJob.cancel()
            }
        }
    }

    private fun recordHistoryOnce(taskId: String, event: EditedExportHistoryEvent) {
        val shouldRecord = synchronized(lock) {
            historyRecordedTasks.add(taskId)
        }
        if (shouldRecord) {
            recordHistory(event)
        }
    }
}
