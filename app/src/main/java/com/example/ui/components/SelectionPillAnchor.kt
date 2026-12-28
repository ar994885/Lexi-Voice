package com.example.ui.components

import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/**
 * Pure anchoring helper for D3 (floating text selection action pill).
 *
 * Maps a single visible selection rect in CSS visual-viewport coordinates into the
 * native reading container's pixel coordinate space, prefers placing the pill above
 * the selection with a short gap, falls back below when room above is insufficient,
 * and clamps strictly within the visible container bounds.
 */
object SelectionPillAnchor {

    fun computeOffset(
        rect: TextSelectionRectInfo,
        containerWidthPx: Int,
        containerHeightPx: Int,
        pillWidthPx: Int,
        pillHeightPx: Int,
        gapPx: Int,
        edgeMarginPx: Int,
        topInsetPx: Int
    ): IntOffset {
        val safeTop = topInsetPx.coerceAtLeast(edgeMarginPx)
        if (containerWidthPx <= 0 || containerHeightPx <= 0) {
            return IntOffset(edgeMarginPx, safeTop)
        }
        val maxX = (containerWidthPx - pillWidthPx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        if (rect.text.isBlank() || rect.viewportWidthCssPx <= 1f) {
            val fallbackX = ((containerWidthPx - pillWidthPx) / 2).coerceIn(edgeMarginPx, maxX)
            return IntOffset(fallbackX, safeTop + gapPx)
        }

        val scaleX = containerWidthPx.toFloat() / rect.viewportWidthCssPx
        val scaleY = if (rect.viewportHeightCssPx > 1f) {
            containerHeightPx.toFloat() / rect.viewportHeightCssPx
        } else {
            scaleX
        }

        val selLeft = rect.leftCssPx.coerceIn(0f, rect.viewportWidthCssPx)
        val selRight = rect.rightCssPx.coerceIn(selLeft, rect.viewportWidthCssPx)
        val selTop = rect.topCssPx.coerceIn(0f, rect.viewportHeightCssPx.coerceAtLeast(1f))
        val selBottom = rect.bottomCssPx.coerceIn(selTop, rect.viewportHeightCssPx.coerceAtLeast(1f))

        val selTopPx = selTop * scaleY
        val selBottomPx = selBottom * scaleY
        val selCenterX = ((selLeft + selRight) / 2f) * scaleX

        val x = (selCenterX - pillWidthPx / 2f).roundToInt().coerceIn(edgeMarginPx, maxX)
        val maxY = (containerHeightPx - pillHeightPx - edgeMarginPx).coerceAtLeast(safeTop)
        val aboveY = (selTopPx - pillHeightPx - gapPx).roundToInt()
        val isFullViewportSelection = selTopPx <= safeTop && selBottomPx >= containerHeightPx - gapPx

        val y = when {
            isFullViewportSelection -> (safeTop + gapPx).coerceAtMost(maxY)
            aboveY >= safeTop -> aboveY.coerceIn(safeTop, maxY)
            else -> (selBottomPx + gapPx).roundToInt().coerceIn(safeTop, maxY)
        }
        return IntOffset(x, y)
    }
}
