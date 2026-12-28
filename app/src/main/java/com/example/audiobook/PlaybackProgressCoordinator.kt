package com.example.audiobook

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.ArrayDeque

/**
 * Immutable resolved position computed while player and playlist metadata are both intact.
 */
data class ResolvedTrackPosition(
    val mediaItemIndex: Int,
    val mediaItemUri: String?,
    val chapterOffsetMs: Long,
    val chapterRelativePositionMs: Long,
    val globalPositionMs: Long
)

/**
 * Immutable progress snapshot queued for serialized persistence.
 *
 * A snapshot carries both a monotonic [sessionGeneration] (to fence callbacks from stale or
 * closed playback sessions) and a strictly increasing [writeSequence] (so delayed writes can
 * never overwrite a newer stop snapshot or deliberate seek-to-zero).
 */
data class AudiobookProgressSnapshot(
    val sessionGeneration: Long,
    val writeSequence: Long,
    val audiobookId: Long,
    val mediaItemIndex: Int,
    val mediaItemUri: String?,
    val chapterRelativePositionMs: Long,
    val chapterOffsetMs: Long,
    val globalPositionMs: Long,
    val durationMs: Long,
    val sourceEpubKey: String?,
    val matchedSegment: SyncAlignmentSegment?,
    val fallbackTotalChapters: Int,
    val isFinalStopSnapshot: Boolean,
    val recordedAtMs: Long
)

/**
 * Coordinates audiobook playback session fencing, offset-safe global position resolution,
 * and serialized FIFO progress persistence.
 *
 * Why this exists (Beta.1 Round 2, A1):
 * Stopping an MP3-folder audiobook used to clear `playlistChapterFiles` before ExoPlayer
 * stopped and while `onIsPlayingChanged(false)` / `onDestroy()` still called `persistProgressNow()`.
 * Because `isPlaylistMode` was still true and the file list was empty, `fileStartMs(idx)` collapsed
 * to `0L`, saving chapter-relative time (e.g., 10s of Chapter 100 -> 10s of Chapter 1) and
 * cancelling the service scope before the original write completed.
 *
 * This coordinator enforces three invariants:
 * 1. **Fail-closed offset resolution:** In playlist mode, an empty or out-of-range track list
 *    never fabricates `0L + chapterRelativePositionMs`; it returns `null` and refuses to persist.
 * 2. **Session generation fencing:** `fenceAndFinalize(...)` atomically captures one immutable
 *    final snapshot while player and playlist metadata are intact, then closes and advances the
 *    session generation so late callbacks (`onIsPlayingChanged`, `onDestroy`, pollers, observers)
 *    are idempotent no-ops.
 * 3. **Serialized FIFO persistence on a surviving scope:** All writes drain strictly one-at-a-time
 *    on [persistScope] (application scope in production), preserving order across delayed ticks,
 *    the final stop snapshot, and any subsequent session (including a deliberate seek to 0).
 */
class PlaybackProgressCoordinator(
    private val persistScope: CoroutineScope,
    private val writer: suspend (AudiobookProgressSnapshot) -> Unit
) {
    private val lock = Any()
    private var currentGeneration: Long = 0L
    private var activeSessionOpen: Boolean = false
    private var finalizedGeneration: Long = -1L
    private var activeAudiobookId: Long = -1L
    private var nextSequence: Long = 0L

    private val pendingQueue = ArrayDeque<AudiobookProgressSnapshot>()
    private var draining: Boolean = false
    private val lastCommittedSeqByBook = mutableMapOf<Long, Long>()
    private val idleWaiters = mutableListOf<CompletableDeferred<Unit>>()

    /**
     * Begins a fresh playback session for [audiobookId] and returns its monotonic generation token.
     */
    fun beginSession(audiobookId: Long): Long = synchronized(lock) {
        currentGeneration += 1L
        activeSessionOpen = true
        activeAudiobookId = audiobookId
        currentGeneration
    }

    /**
     * True iff [generation] is the currently open session (and matches [audiobookId] when given).
     */
    fun isCurrentSession(generation: Long, audiobookId: Long? = null): Boolean = synchronized(lock) {
        activeSessionOpen &&
            generation == currentGeneration &&
            (audiobookId == null || activeAudiobookId == audiobookId)
    }

    fun isSessionOpen(): Boolean = synchronized(lock) { activeSessionOpen }

    fun activeSessionGeneration(): Long = synchronized(lock) {
        if (activeSessionOpen) currentGeneration else -1L
    }

    fun activeBookId(): Long = synchronized(lock) {
        if (activeSessionOpen) activeAudiobookId else -1L
    }

    /**
     * Captures and enqueues a non-final progress snapshot if the session is still open and matches
     * [expectedGeneration] (when provided). Returns the enqueued snapshot, or `null` if rejected.
     */
    fun captureAndEnqueue(
        expectedGeneration: Long? = null,
        audiobookId: Long,
        isPlaylistMode: Boolean,
        chapterFiles: List<Mp3ChapterFileMeta>,
        mediaItemIndex: Int,
        chapterRelativePositionMs: Long,
        overrideGlobalPositionMs: Long? = null,
        durationMs: Long,
        sourceEpubKey: String?,
        syncSegments: List<SyncAlignmentSegment>,
        fallbackTotalChapters: Int,
        recordedAtMs: Long = System.currentTimeMillis()
    ): AudiobookProgressSnapshot? {
        val snapshotToDrain: AudiobookProgressSnapshot = synchronized(lock) {
            if (!activeSessionOpen) return null
            if (expectedGeneration != null && expectedGeneration != currentGeneration) return null
            if (audiobookId <= 0L || audiobookId != activeAudiobookId) return null

            val resolved = buildResolvedPosition(
                isPlaylistMode = isPlaylistMode,
                chapterFiles = chapterFiles,
                mediaItemIndex = mediaItemIndex,
                chapterRelativePositionMs = chapterRelativePositionMs,
                overrideGlobalPositionMs = overrideGlobalPositionMs
            ) ?: return null

            val matchedSeg = if (!sourceEpubKey.isNullOrBlank() && syncSegments.isNotEmpty()) {
                SyncAlignmentSerializer.findSegmentContaining(syncSegments, resolved.globalPositionMs)
            } else {
                null
            }

            val seq = nextSequence + 1L
            nextSequence = seq
            val snap = AudiobookProgressSnapshot(
                sessionGeneration = currentGeneration,
                writeSequence = seq,
                audiobookId = audiobookId,
                mediaItemIndex = resolved.mediaItemIndex,
                mediaItemUri = resolved.mediaItemUri,
                chapterRelativePositionMs = resolved.chapterRelativePositionMs,
                chapterOffsetMs = resolved.chapterOffsetMs,
                globalPositionMs = resolved.globalPositionMs,
                durationMs = durationMs,
                sourceEpubKey = sourceEpubKey,
                matchedSegment = matchedSeg,
                fallbackTotalChapters = fallbackTotalChapters,
                isFinalStopSnapshot = false,
                recordedAtMs = recordedAtMs
            )
            enqueueLocked(snap)
            snap
        }
        return snapshotToDrain
    }

    /**
     * Atomically captures one final stop snapshot (via [buildSnapshot]) while player/playlist
     * state is still intact, closes the current session, and advances the generation token so
     * every subsequent callback from the tearing-down session is fenced out.
     *
     * Idempotent: calling this again after the session is already closed or finalized returns `null`.
     */
    fun fenceAndFinalize(
        buildSnapshot: (sessionGeneration: Long, audiobookId: Long) -> AudiobookProgressSnapshot?
    ): AudiobookProgressSnapshot? {
        val generationToFinalize: Long
        val bookIdToFinalize: Long
        synchronized(lock) {
            if (!activeSessionOpen) return null
            if (finalizedGeneration == currentGeneration) return null
            generationToFinalize = currentGeneration
            bookIdToFinalize = activeAudiobookId
        }

        // Build snapshot outside the drain lock while caller still holds live player & playlist.
        val candidate = buildSnapshot(generationToFinalize, bookIdToFinalize)

        return synchronized(lock) {
            if (!activeSessionOpen || currentGeneration != generationToFinalize) {
                return@synchronized null
            }
            activeSessionOpen = false
            finalizedGeneration = generationToFinalize
            currentGeneration += 1L
            activeAudiobookId = -1L

            if (candidate == null || candidate.audiobookId <= 0L) {
                return@synchronized null
            }

            val seq = nextSequence + 1L
            nextSequence = seq
            val finalized = candidate.copy(
                sessionGeneration = generationToFinalize,
                writeSequence = seq,
                isFinalStopSnapshot = true
            )
            enqueueLocked(finalized)
            finalized
        }
    }

    /**
     * Helper for callers inside [fenceAndFinalize] to construct a validated snapshot without
     * allocating sequence numbers prematurely.
     */
    fun buildSnapshotCandidate(
        sessionGeneration: Long,
        audiobookId: Long,
        isPlaylistMode: Boolean,
        chapterFiles: List<Mp3ChapterFileMeta>,
        mediaItemIndex: Int,
        chapterRelativePositionMs: Long,
        overrideGlobalPositionMs: Long? = null,
        durationMs: Long,
        sourceEpubKey: String?,
        syncSegments: List<SyncAlignmentSegment>,
        fallbackTotalChapters: Int,
        recordedAtMs: Long = System.currentTimeMillis()
    ): AudiobookProgressSnapshot? {
        if (audiobookId <= 0L) return null
        val resolved = buildResolvedPosition(
            isPlaylistMode = isPlaylistMode,
            chapterFiles = chapterFiles,
            mediaItemIndex = mediaItemIndex,
            chapterRelativePositionMs = chapterRelativePositionMs,
            overrideGlobalPositionMs = overrideGlobalPositionMs
        ) ?: return null

        val matchedSeg = if (!sourceEpubKey.isNullOrBlank() && syncSegments.isNotEmpty()) {
            SyncAlignmentSerializer.findSegmentContaining(syncSegments, resolved.globalPositionMs)
        } else {
            null
        }

        return AudiobookProgressSnapshot(
            sessionGeneration = sessionGeneration,
            writeSequence = 0L,
            audiobookId = audiobookId,
            mediaItemIndex = resolved.mediaItemIndex,
            mediaItemUri = resolved.mediaItemUri,
            chapterRelativePositionMs = resolved.chapterRelativePositionMs,
            chapterOffsetMs = resolved.chapterOffsetMs,
            globalPositionMs = resolved.globalPositionMs,
            durationMs = durationMs,
            sourceEpubKey = sourceEpubKey,
            matchedSegment = matchedSeg,
            fallbackTotalChapters = fallbackTotalChapters,
            isFinalStopSnapshot = true,
            recordedAtMs = recordedAtMs
        )
    }

    /**
     * Suspends until all queued and in-flight writes have finished. Useful for deterministic tests.
     */
    suspend fun awaitIdle() {
        val deferred = synchronized(lock) {
            if (!draining && pendingQueue.isEmpty()) return
            CompletableDeferred<Unit>().also { idleWaiters.add(it) }
        }
        deferred.await()
    }

    private fun enqueueLocked(snapshot: AudiobookProgressSnapshot) {
        pendingQueue.addLast(snapshot)
        if (!draining) {
            draining = true
            startDrainLoop()
        }
    }

    private fun startDrainLoop() {
        persistScope.launch {
            while (true) {
                val next: AudiobookProgressSnapshot? = synchronized(lock) {
                    if (pendingQueue.isEmpty()) {
                        draining = false
                        val waiters = idleWaiters.toList()
                        idleWaiters.clear()
                        waiters.forEach { it.complete(Unit) }
                        null
                    } else {
                        pendingQueue.removeFirst()
                    }
                }
                if (next == null) break

                val shouldWrite = synchronized(lock) {
                    val lastSeq = lastCommittedSeqByBook[next.audiobookId] ?: 0L
                    next.writeSequence > lastSeq
                }
                if (!shouldWrite) continue

                try {
                    writer(next)
                    synchronized(lock) {
                        val lastSeq = lastCommittedSeqByBook[next.audiobookId] ?: 0L
                        if (next.writeSequence > lastSeq) {
                            lastCommittedSeqByBook[next.audiobookId] = next.writeSequence
                        }
                    }
                } catch (_: Exception) {
                    // Keep the drain loop healthy so subsequent snapshots (e.g., final stop) still run.
                }
            }
        }
    }

    companion object {
        /**
         * Resolves a chapter-relative playback position to a global audiobook timeline position.
         *
         * Returns `null` when [isPlaylistMode] is true and [chapterFiles] is empty or
         * [mediaItemIndex] is out of bounds. Never synthesizes `0L + chapterRelativePositionMs`.
         */
        fun resolveGlobalPosition(
            isPlaylistMode: Boolean,
            chapterFiles: List<Mp3ChapterFileMeta>,
            mediaItemIndex: Int,
            chapterRelativePositionMs: Long
        ): ResolvedTrackPosition? {
            val safeRel = chapterRelativePositionMs.coerceAtLeast(0L)
            if (!isPlaylistMode) {
                return ResolvedTrackPosition(
                    mediaItemIndex = 0,
                    mediaItemUri = null,
                    chapterOffsetMs = 0L,
                    chapterRelativePositionMs = safeRel,
                    globalPositionMs = safeRel
                )
            }
            if (chapterFiles.isEmpty() || mediaItemIndex !in chapterFiles.indices) {
                return null
            }
            val track = chapterFiles[mediaItemIndex]
            val offset = track.startMs.coerceAtLeast(0L)
            return ResolvedTrackPosition(
                mediaItemIndex = mediaItemIndex,
                mediaItemUri = track.fileUri,
                chapterOffsetMs = offset,
                chapterRelativePositionMs = safeRel,
                globalPositionMs = offset + safeRel
            )
        }

        private fun buildResolvedPosition(
            isPlaylistMode: Boolean,
            chapterFiles: List<Mp3ChapterFileMeta>,
            mediaItemIndex: Int,
            chapterRelativePositionMs: Long,
            overrideGlobalPositionMs: Long?
        ): ResolvedTrackPosition? {
            if (overrideGlobalPositionMs != null) {
                val safeGlobal = overrideGlobalPositionMs.coerceAtLeast(0L)
                if (!isPlaylistMode) {
                    return ResolvedTrackPosition(
                        mediaItemIndex = 0,
                        mediaItemUri = null,
                        chapterOffsetMs = 0L,
                        chapterRelativePositionMs = safeGlobal,
                        globalPositionMs = safeGlobal
                    )
                }
                if (chapterFiles.isEmpty()) return null
                val idx = chapterFiles.indexOfLast { safeGlobal >= it.startMs }
                    .coerceIn(0, chapterFiles.lastIndex)
                val track = chapterFiles[idx]
                val offset = track.startMs.coerceAtLeast(0L)
                return ResolvedTrackPosition(
                    mediaItemIndex = idx,
                    mediaItemUri = track.fileUri,
                    chapterOffsetMs = offset,
                    chapterRelativePositionMs = (safeGlobal - offset).coerceAtLeast(0L),
                    globalPositionMs = safeGlobal
                )
            }
            return resolveGlobalPosition(
                isPlaylistMode = isPlaylistMode,
                chapterFiles = chapterFiles,
                mediaItemIndex = mediaItemIndex,
                chapterRelativePositionMs = chapterRelativePositionMs
            )
        }
    }
}
