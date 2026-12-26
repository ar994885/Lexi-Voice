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
    val isFolderDestination: Boolean? = null
)

/**
 * The session's exports, newest first.
 *
 * Capped at [MAX_ENTRIES]: this is a task centre, not an archive, and nothing here is
 * worth unbounded memory.
 *
 * The cap is 10 rather than 20 because a failed or cancelled record holds an `onRetry`
 * that closes over the whole [ExportBatchConfig] — chapter list included, tens of KB on
 * a 448-chapter book. Successful records hold no config, so ten is a few hundred KB at
 * worst instead of about a megabyte.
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
        isFolderDestination: Boolean? = null
    ): ExportRecord {
        if (runId != null) {
            val existing = _entries.value.firstOrNull { it.runId == runId }
            if (existing != null) return existing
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
            isFolderDestination = isFolderDestination
        )
        _entries.update { current -> (listOf(record) + current).take(MAX_ENTRIES) }
        return record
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
