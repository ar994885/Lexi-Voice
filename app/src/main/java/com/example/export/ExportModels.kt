package com.example.export

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class ExportChapterRequest(
    val index: Int,
    val originalTitle: String,
    val exportTitle: String,
    val href: String,
    /**
     * Every document of the chapter, [href] first. Empty means "just [href]", which is what a
     * scratchpad export and an older caller produce. Without it an export of a split chapter
     * would write only its first fragment.
     */
    val hrefs: List<String> = emptyList(),
    val wordCount: Int,
    val estimatedMinutes: Int,
    val plainTextOverride: String? = null
)

/**
 * Metadata and output options for MP3 chapter export.
 * Class name retained for binary/test compatibility; M4B creation is retired, so
 * [normalizedMp3Only] always enforces `enabled = false` and `keepMp3Files = true`.
 */
data class M4aMetadataConfig(
    val enabled: Boolean = false,
    val keepMp3Files: Boolean = true,
    val syncWithEpub: Boolean = true,
    val title: String = "",
    val author: String = "",
    val album: String = "",
    val narrator: String = "LexiVoice TTS",
    val year: String = "2026",
    val genre: String = "Audiobook",
    val includeCover: Boolean = true,
    val coverOverrideUri: String? = null
) {
    /** Forces MP3-only output even if a stale/legacy caller passes M4B flags. */
    fun normalizedMp3Only(): M4aMetadataConfig = copy(enabled = false, keepMp3Files = true)
}

data class ExportRetryContext(
    val rootRunId: String,
    val parentRunId: String,
    val retryAttemptNumber: Int,
    val fullSelectedChapters: List<ExportChapterRequest>,
    val targetChapterIndices: List<Int>,
    val priorResultsByIndex: Map<Int, ChapterExportResult>
)

data class ExportBatchConfig(
    val sourceTitle: String,
    val bookFileKey: String,
    val isDirectPath: Boolean,
    val coverPath: String?,
    val outputTreeUri: String,
    val outputFolderName: String,
    val chapters: List<ExportChapterRequest>,
    val m4aMetadata: M4aMetadataConfig,
    val enginePackage: String = "",
    val voiceName: String = "",
    val localeTag: String = "",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    /** Synthesise each sentence through its character's own voice, when a script exists. */
    val multiVoiceEnabled: Boolean = false,
    /** Unique in-process run ID assigned at accepted submission time (F03). */
    val runId: String = "",
    /** Immutable source identity bound to this export run (F03). */
    val sourceKey: ExportDraftSourceKey? = null,
    /** Optional targeted retry/resume lineage context carrying prior verified chapters (E6). */
    val retryContext: ExportRetryContext? = null
) {
    /** Produces a canonical MP3-only copy carrying a guaranteed non-blank [runId]. */
    fun normalizedForRun(assignedRunId: String): ExportBatchConfig = copy(
        runId = assignedRunId.ifBlank { UUID.randomUUID().toString() },
        m4aMetadata = m4aMetadata.normalizedMp3Only(),
        sourceKey = sourceKey ?: if (bookFileKey.isNotBlank()) {
            ExportDraftSourceKey.forEpub(bookFileKey, isDirectPath)
        } else {
            null
        }
    )
}

data class ExportProgressState(
    val runId: String = "",
    val sourceKey: ExportDraftSourceKey? = null,
    val isRunning: Boolean = false,
    val isCompleted: Boolean = false,
    val isCancelled: Boolean = false,
    // Paused on purpose, still resumable: isRunning stays true, because the pipeline is
    // suspended between chunks rather than stopped. Phase 5B.
    val isPaused: Boolean = false,
    val errorMessage: String? = null,
    val currentChapterTitle: String = "",
    val currentChapterProgressPercent: Int = 0,
    /** 1-based ordinal within the selected batch (not EPUB index). */
    val currentChapterNumber: Int = 0,
    /** 0-based EPUB chapter index currently being processed, or -1 if unknown. */
    val activeChapterIndex: Int = -1,
    val totalChapters: Int = 0,
    val requestedChaptersCount: Int = 0,
    val batchProgressPercent: Int = 0,
    /** Count of unique chapter MP3s confirmed written with non-empty bytes (F02). */
    val savedChaptersCount: Int = 0,
    /** Mirrors [savedChaptersCount] for compatibility with existing readers. */
    val exportedFilesCount: Int = 0,
    val outputFolderName: String = "",
    /** Actual created/used child book folder DocumentFile URI (F04). */
    val outputFolderUri: String? = null,
    /** Base SAF tree URI grant originally selected by the user (F04). */
    val baseFolderTreeUri: String? = null,
    val isFolderDestination: Boolean = true,
    /** Actual successfully written chapter MP3 URIs for fallback browsing (F04). */
    val savedArtifactUris: List<String> = emptyList(),
    /** Always null now that M4B creation is retired (kept for legacy reader compatibility). */
    val m4aCreatedName: String? = null,
    /** Full per-chapter accounting ledger for active/terminal UI, notifications, and retry planning (E5/E6). */
    val runLedger: ExportRunLedger? = null
)

/** Result of attempting to reserve the single-flight audio export runner. */
sealed class ExportReservationResult {
    data class Accepted(val config: ExportBatchConfig) : ExportReservationResult()
    data class RejectedBusy(val activeRunId: String?, val activeTitle: String?) : ExportReservationResult()
    data class RejectedInvalid(val reason: String) : ExportReservationResult()
}

object ExportStateHolder {
    private val _state = MutableStateFlow(ExportProgressState())
    val state: StateFlow<ExportProgressState> = _state.asStateFlow()

    private val lock = Any()
    private var reservedRunId: String? = null
    private var reservedConfig: ExportBatchConfig? = null
    private var consumedRunId: String? = null

    @Volatile
    var pendingBatchConfig: ExportBatchConfig? = null

    /**
     * Atomically reserves the single-flight audio export slot before async service start.
     * Never cancels or overwrites an already-running or already-reserved job.
     */
    fun tryReserveRun(rawConfig: ExportBatchConfig): ExportReservationResult {
        if (rawConfig.chapters.isEmpty()) {
            return ExportReservationResult.RejectedInvalid("Select at least one chapter to export.")
        }
        synchronized(lock) {
            val current = _state.value
            val busyRunId = reservedRunId ?: current.runId.takeIf { current.isRunning && it.isNotBlank() }
            if (reservedRunId != null || current.isRunning) {
                val activeTitle = reservedConfig?.sourceTitle
                    ?: pendingBatchConfig?.sourceTitle
                    ?: current.outputFolderName.ifBlank { null }
                return ExportReservationResult.RejectedBusy(busyRunId, activeTitle)
            }
            val newRunId = UUID.randomUUID().toString()
            val normalized = rawConfig.normalizedForRun(newRunId)
            reservedRunId = newRunId
            reservedConfig = normalized
            consumedRunId = null
            pendingBatchConfig = normalized
            return ExportReservationResult.Accepted(normalized)
        }
    }

    /**
     * Consumes the reserved config **strictly once** so duplicate or replayed START intents
     * (including a second START carrying the exact same `runId`) are rejected.
     * The reservation itself remains held until [releaseReservation] is called after cleanup.
     */
    fun consumeReservedConfig(expectedRunId: String? = null): ExportBatchConfig? = synchronized(lock) {
        val activeReservedId = reservedRunId ?: return null
        val candidate = reservedConfig ?: return null
        if (consumedRunId == activeReservedId) return null
        if (expectedRunId != null && expectedRunId.isNotBlank() && candidate.runId != expectedRunId) {
            return null
        }
        consumedRunId = activeReservedId
        reservedConfig = null
        candidate
    }

    /** Releases the reservation only if it still belongs to [runId]. */
    fun releaseReservation(runId: String) {
        synchronized(lock) {
            if (reservedRunId == runId) {
                reservedRunId = null
                reservedConfig = null
                consumedRunId = null
            }
            if (pendingBatchConfig?.runId == runId) {
                pendingBatchConfig = null
            }
        }
    }

    /**
     * Updates state only if [runId] owns the active reservation or matches the current state run.
     * Rejects stale/foreign updates even when the current state is terminal and reservation is null.
     */
    fun updateForRun(runId: String, transform: (ExportProgressState) -> ExportProgressState): Boolean {
        if (runId.isBlank()) return false
        synchronized(lock) {
            val current = _state.value
            if (reservedRunId != null && reservedRunId != runId) return false
            if (reservedRunId == runId) {
                _state.value = transform(current)
                return true
            }
            if (current.runId.isNotBlank() && current.runId != runId) return false
            _state.value = transform(current)
            return true
        }
    }

    fun isOwnedOrIdle(runId: String): Boolean = synchronized(lock) {
        reservedRunId == null || reservedRunId == runId
    }

    fun currentReservedRunId(): String? = synchronized(lock) { reservedRunId }

    fun update(transform: (ExportProgressState) -> ExportProgressState) {
        synchronized(lock) {
            _state.update(transform)
        }
    }

    fun reset() {
        synchronized(lock) {
            reservedRunId = null
            reservedConfig = null
            consumedRunId = null
            pendingBatchConfig = null
            _state.value = ExportProgressState()
        }
    }
}
