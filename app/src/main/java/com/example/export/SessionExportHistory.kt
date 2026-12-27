package com.example.export

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What produced a record. Drives the row icon and the wording. */
enum class ExportKind { AUDIOBOOK, EDITED_BOOK, BUILT_AUDIOBOOK }

/** How it ended. A cancel is not a failure and must not look like one. */
enum class ExportOutcome { DONE, FAILED, CANCELLED }

/**
 * One finished (or stopped) export, for S19.
 *
 * Deliberately in memory only: the app has no persistent export log, and this programme
 * does not add a database table. Everything here dies with the process, which is why
 * every surface that shows it says "This session".
 *
 * [onRetry] is captured at record time from the config the service already keeps, so a
 * retry re-runs the same export rather than opening a wizard with nothing in it. It is
 * null where no config survives (an edited book), and the row then shows no retry.
 */
data class ExportRecord(
    val id: Long,
    val kind: ExportKind,
    val name: String,
    val detail: String,
    val destinationLabel: String,
    val destinationUri: String?,
    val audiobookId: Long?,
    val outcome: ExportOutcome,
    val errorMessage: String?,
    val timestampMs: Long,
    val onRetry: ((Context) -> Unit)? = null,
    /**
     * The single file this export produced, when there is exactly one: the built .m4b, or
     * the edited .epub. Null for a chapter export, whose output is a folder of files with
     * names this record does not know — and deleting a folder we cannot enumerate
     * precisely would risk another book's export.
     */
    val fileName: String? = null,
    /** Unique in-process run ID when supplied by the producer or observer. */
    val runId: String? = null,
    /** Post-write validation status for edited EPUB exports (kept separate from write outcome). */
    val validationNote: String? = null,
    /** True when [destinationUri] points to a folder tree rather than a single output file. */
    val isFolderDestination: Boolean? = null,
    /** Exact URIs of files confirmed written by this run for honest fallback browsing (F04). */
    val savedArtifactUris: List<String> = emptyList(),
    /** Authoritative chapter-by-chapter ledger when backed by the hardened MP3 pipeline (E5/E6). */
    val runLedger: ExportRunLedger? = null
)

/**
 * Recent export entries shown in Recent Exports and Studio, newest first, capped at [MAX_ENTRIES].
 *
 * Audio exports hydrate from app-private [ExportRunStore] ledgers at startup so failed/incomplete
 * runs remain retryable across process death; in-memory tests continue to use [record], [remove],
 * and [clear] directly.
 */
object SessionExportHistory {

    const val MAX_ENTRIES = 10

    private val _entries = MutableStateFlow<List<ExportRecord>>(emptyList())
    val entries: StateFlow<List<ExportRecord>> = _entries.asStateFlow()

    private var nextId = 1L

    fun record(
        kind: ExportKind,
        name: String,
        detail: String,
        destinationLabel: String,
        destinationUri: String?,
        audiobookId: Long?,
        outcome: ExportOutcome,
        errorMessage: String?,
        onRetry: ((Context) -> Unit)? = null,
        fileName: String? = null,
        runId: String? = null,
        validationNote: String? = null,
        isFolderDestination: Boolean? = null,
        savedArtifactUris: List<String> = emptyList(),
        runLedger: ExportRunLedger? = null
    ): ExportRecord {
        if (runId != null) {
            val existing = _entries.value.firstOrNull { it.runId == runId }
            if (existing != null) {
                if (runLedger != null && existing.runLedger == null) {
                    val updated = existing.copy(runLedger = runLedger)
                    _entries.update { list -> list.map { if (it.runId == runId) updated else it } }
                    return updated
                }
                return existing
            }
        }
        val record = ExportRecord(
            id = nextId++,
            kind = kind,
            name = name,
            detail = detail,
            destinationLabel = destinationLabel,
            destinationUri = destinationUri,
            audiobookId = audiobookId,
            outcome = outcome,
            errorMessage = errorMessage,
            timestampMs = System.currentTimeMillis(),
            onRetry = onRetry,
            fileName = fileName,
            runId = runId,
            validationNote = validationNote,
            isFolderDestination = isFolderDestination,
            savedArtifactUris = savedArtifactUris,
            runLedger = runLedger
        )
        _entries.update { current -> (listOf(record) + current).take(MAX_ENTRIES) }
        return record
    }

    /** Attaches or refreshes the persisted [ExportRunLedger] on an existing recorded row. */
    fun attachRunLedger(runId: String, ledger: ExportRunLedger) {
        if (runId.isBlank()) return
        _entries.update { current ->
            current.map { record ->
                if (record.runId == runId) {
                    val artifacts = ledger.succeededChapters.mapNotNull { it.fileUri }
                    record.copy(
                        detail = ledger.headline.ifBlank { record.detail },
                        outcome = when (ledger.outcomeKind) {
                            ExportRunOutcomeKind.COMPLETED_ALL, ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED -> ExportOutcome.DONE
                            ExportRunOutcomeKind.CANCELLED -> ExportOutcome.CANCELLED
                            else -> ExportOutcome.FAILED
                        },
                        errorMessage = if (ledger.outcomeKind == ExportRunOutcomeKind.COMPLETED_ALL ||
                            ledger.outcomeKind == ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED
                        ) {
                            null
                        } else {
                            ledger.subheadline.takeIf { it.isNotBlank() } ?: record.errorMessage
                        },
                        savedArtifactUris = artifacts,
                        runLedger = ledger
                    )
                } else {
                    record
                }
            }
        }
    }

    /** Hydrates non-active persisted MP3 export ledgers into history on app launch. */
    fun hydrateFromLedgers(
        ledgers: List<ExportRunLedger>,
        retryFactory: ((ExportRunLedger) -> ((Context) -> Unit)?)? = null
    ) {
        if (ledgers.isEmpty()) return
        _entries.update { current ->
            val existingRunIds = current.mapNotNull { it.runId }.toHashSet()
            val hydrated = ledgers
                .filter { !it.isActive && it.runId.isNotBlank() && it.runId !in existingRunIds }
                .sortedByDescending { it.updatedAtMs }
                .map { ledger ->
                    val outcome = when (ledger.outcomeKind) {
                        ExportRunOutcomeKind.COMPLETED_ALL,
                        ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED -> ExportOutcome.DONE
                        ExportRunOutcomeKind.CANCELLED -> ExportOutcome.CANCELLED
                        ExportRunOutcomeKind.INCOMPLETE_FAILED,
                        ExportRunOutcomeKind.INTERRUPTED,
                        ExportRunOutcomeKind.ACTIVE -> ExportOutcome.FAILED
                    }
                    val artifacts = ledger.succeededChapters.mapNotNull { it.fileUri }
                    ExportRecord(
                        id = nextId++,
                        kind = ExportKind.AUDIOBOOK,
                        name = ledger.sourceTitle.ifBlank { "Audiobook export" },
                        detail = ledger.headline.ifBlank {
                            formatSavedChaptersDetail(ledger.counts.succeeded, ledger.counts.selected)
                        },
                        destinationLabel = ledger.outputFolderName,
                        destinationUri = ledger.actualFolderUri ?: ledger.outputTreeUri.takeIf { it.isNotBlank() },
                        audiobookId = null,
                        outcome = outcome,
                        errorMessage = if (outcome == ExportOutcome.DONE) {
                            null
                        } else {
                            ledger.subheadline.takeIf { it.isNotBlank() }
                        },
                        timestampMs = ledger.updatedAtMs.takeIf { it > 0L } ?: ledger.createdAtMs,
                        onRetry = if (ledger.hasAnyFailedOrRemaining) retryFactory?.invoke(ledger) else null,
                        fileName = null,
                        runId = ledger.runId,
                        validationNote = null,
                        isFolderDestination = true,
                        savedArtifactUris = artifacts,
                        runLedger = ledger
                    )
                }
            (current + hydrated)
                .sortedByDescending { it.timestampMs }
                .take(MAX_ENTRIES)
        }
    }

    /** Updates the post-write validation status on an existing record without adding a duplicate row. */
    fun updateValidationNote(runId: String, note: String?) {
        _entries.update { current ->
            current.map { record ->
                if (record.runId == runId) record.copy(validationNote = note) else record
            }
        }
    }

    fun remove(id: Long) {
        _entries.update { current -> current.filterNot { it.id == id } }
    }

    fun clear() {
        _entries.value = emptyList()
    }
}
