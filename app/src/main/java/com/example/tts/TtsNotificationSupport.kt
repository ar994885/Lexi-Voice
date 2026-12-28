package com.example.tts

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

internal data class TtsProgressFlushTarget(
    val bookId: Long,
    val chapterIndex: Int,
    val sentenceIndex: Int,
    val totalChapters: Int
)

/**
 * Pure policies governing TTS teardown on task removal / notification dismissal,
 * stale transport-action rejection, and safe detached progress flushing.
 */
internal object TtsTeardownPolicy {
    /**
     * When the app task is swiped away:
     * - Actively playing TTS keeps running (background listening contract).
     * - Paused or idle TTS tears down so no stale notification/service lingers.
     */
    fun shouldTeardownOnTaskRemoved(isPlaying: Boolean, isActive: Boolean): Boolean =
        !isPlaying && (isActive || true)

    /**
     * Swipe-dismissing a notification may tear down only when paused or inactive.
     * It must never interrupt actively playing speech.
     */
    fun shouldTeardownOnDismissPaused(isPlaying: Boolean): Boolean = !isPlaying

    /**
     * Rejects stale notification/media transport actions after stop/teardown so old controls
     * cannot revive speech or reclaim media keys.
     */
    fun canHandleTransportAction(
        isActive: Boolean,
        isPlaying: Boolean,
        isTearingDown: Boolean,
        stoppedCleanly: Boolean
    ): Boolean = !isTearingDown && !stoppedCleanly && (isActive || isPlaying)

    /**
     * Resolves the book identity for final/detached progress persistence strictly from the
     * active playback state rather than mutable reader-prepared [sessionContent].
     * Prevents paused book A teardown from overwriting newly opened book B's progress.
     */
    fun resolveProgressFlushTarget(
        state: TtsPlaybackState,
        sessionContent: TtsSessionContent?
    ): TtsProgressFlushTarget? {
        if (!state.isActive || state.sourceType != TtsSourceType.BOOK || state.bookId <= 0L) {
            return null
        }
        val matchingChapters = if (sessionContent != null && sessionContent.bookId == state.bookId) {
            sessionContent.chapters.size
        } else {
            0
        }
        val totalChapters = state.chapterCount.takeIf { it > 0 } ?: matchingChapters
        return TtsProgressFlushTarget(
            bookId = state.bookId,
            chapterIndex = state.chapterIndex.coerceAtLeast(0),
            sentenceIndex = state.sentenceIndex.coerceAtLeast(0),
            totalChapters = totalChapters
        )
    }
}

/**
 * Pure policies and bounded bitmap decoding for TTS notification book cover artwork.
 */
internal object TtsNotificationCoverPolicy {
    const val MAX_ARTWORK_DIMENSION_PX = 512

    fun shouldResolveBookCover(
        preferenceEnabled: Boolean,
        isActive: Boolean,
        sourceType: TtsSourceType,
        bookId: Long
    ): Boolean = preferenceEnabled && isActive && sourceType == TtsSourceType.BOOK && bookId > 0L

    fun shouldApplyLoadedCover(
        requestedBookId: Long,
        activePreferenceEnabled: Boolean,
        isTearingDown: Boolean,
        currentState: TtsPlaybackState
    ): Boolean = activePreferenceEnabled &&
        !isTearingDown &&
        currentState.isActive &&
        currentState.sourceType == TtsSourceType.BOOK &&
        currentState.bookId == requestedBookId &&
        requestedBookId > 0L

    fun computeInSampleSize(width: Int, height: Int, maxDim: Int = MAX_ARTWORK_DIMENSION_PX): Int {
        if (width <= 0 || height <= 0 || maxDim <= 0) return 1
        var sample = 1
        val largest = maxOf(width, height)
        while ((largest / sample) > maxDim) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    /** Safely decodes a local cover image off the main thread with bounded dimensions. */
    fun decodeDownsampledCoverBitmap(coverPath: String?, maxDim: Int = MAX_ARTWORK_DIMENSION_PX): Bitmap? {
        if (coverPath.isNullOrBlank()) return null
        val file = File(coverPath)
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }
}
