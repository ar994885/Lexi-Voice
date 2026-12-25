package com.example.ui.components

import kotlin.math.abs

/** A document can be accepted once, and only by the navigation that requested it. */
internal class ReaderHandoffEpoch {
    var current: Long = 0L
        private set
    private var accepted: Long = 0L
    private var disposed = false

    fun begin(): Long {
        check(!disposed)
        return ++current
    }

    fun isCurrent(request: Long): Boolean =
        !disposed && request != 0L && current == request

    fun isAccepted(request: Long): Boolean = isCurrent(request) && accepted == request

    fun accept(request: Long, quotedMarker: String?): Boolean {
        if (!isCurrent(request) || isAccepted(request) || quotedMarker != "\"$request\"") return false
        accepted = request
        return true
    }

    fun dispose() {
        disposed = true
        ++current
    }
}

/**
 * Ownership of at most two renderer instances. The caller removes and
 * destroys a returned object before allocating another candidate.
 */
internal class ReaderChapterBuffers<T : Any> {
    var active: T? = null
        private set
    var pending: T? = null
        private set

    fun stage(candidate: T) {
        check(pending == null && candidate !== active)
        pending = candidate
    }

    /** Only called after the current candidate's visual-state callback. */
    fun commit(): T? {
        val incoming = checkNotNull(pending)
        val outgoing = active
        active = incoming
        pending = null
        return outgoing
    }

    fun discardPending(): T? {
        val outgoing = pending
        pending = null
        return outgoing
    }

    fun releaseActive(): T? {
        val outgoing = active
        active = null
        return outgoing
    }
}

internal const val MAX_CHAPTER_PULL_GAP_DP = 84f

/** -1 is previous (paper moves down), +1 is next (paper moves up). */
internal fun chapterPullOffsetDp(direction: Int, progress: Float): Float =
    -direction.coerceIn(-1, 1) * MAX_CHAPTER_PULL_GAP_DP * progress.coerceIn(0f, 1f)

/** Leave at least four dp between the ring and each edge of the exposed paper gap. */
internal fun chapterPullRingSizeDp(paperOffsetDp: Float): Float =
    (abs(paperOffsetDp) - 8f).coerceIn(0f, 40f)
