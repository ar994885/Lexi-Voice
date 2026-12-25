package com.example.ui.components

import kotlin.math.abs

/**
 * Paged-only tap recognition in WebView-local physical pixels. DOM click coordinates
 * may be synthetic or distorted by a translated multicolumn document. The DOM bridge
 * is still responsible for deciding whether the click was plain content (not a link,
 * highlight or selection); it does not supply the zone.
 *
 * Owned and consumed on the UI thread; a physical tap is one-shot and expires.
 */
internal class PagedTapTracker {
    private data class Down(val x: Float, val y: Float, val width: Int, val height: Int, val time: Long)
    private data class Tap(val zone: Int, val time: Long)
    private var down: Down? = null
    private var pending: Tap? = null
    private var lastPointerAt: Long? = null

    fun down(x: Float, y: Float, width: Int, height: Int, time: Long, blocked: Boolean) {
        lastPointerAt = time
        pending = null
        down = if (!blocked && valid(x, y, width, height)) Down(x, y, width, height, time) else null
    }

    fun move(x: Float, y: Float, time: Long, slop: Float, blocked: Boolean) {
        lastPointerAt = time
        val start = down ?: return
        if (blocked || !withinSlop(start, x, y, slop)) down = null
    }

    fun up(x: Float, y: Float, width: Int, height: Int, time: Long,
           slop: Float, longPressMs: Long, blocked: Boolean) {
        lastPointerAt = time
        val start = down
        down = null
        pending = null
        if (start == null || blocked || time - start.time !in 0 until longPressMs ||
            start.width != width || start.height != height ||
            !valid(x, y, width, height) || !withinSlop(start, x, y, slop)) return
        val col = (start.x * 3f / width).toInt().coerceIn(0, 2)
        val row = (start.y * 3f / height).toInt().coerceIn(0, 2)
        pending = Tap(row * 3 + col, time)
    }

    fun cancel(time: Long) {
        lastPointerAt = time
        down = null
        pending = null
    }

    /** A click without a recent pointer (e.g. keyboard/TalkBack) means Menu, not Contents. */
    fun consume(time: Long): Int? {
        val tap = pending
        pending = null
        if (tap != null) return tap.zone.takeIf { time - tap.time in 0..750 }
        if (down != null || lastPointerAt?.let { time - it in 0..1000 } == true) return null
        return 4
    }

    private fun valid(x: Float, y: Float, width: Int, height: Int) =
        x.isFinite() && y.isFinite() && width > 0 && height > 0 &&
            x >= 0f && y >= 0f && x < width && y < height

    private fun withinSlop(start: Down, x: Float, y: Float, slop: Float) =
        x.isFinite() && y.isFinite() && abs(x - start.x) <= slop && abs(y - start.y) <= slop
}
