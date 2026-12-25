package com.example.ui

/**
 * A persisted viewport can initialize only an actual open of the exact saved
 * chapter. Returning to that chapter by a new navigation starts where that
 * navigation says (first/last page or explicit link), not where it was read before.
 */
internal data class ReaderViewportSeed(val scrollOffset: Int, val pagedRatio: Float) {
    val hasVisualPosition get() = scrollOffset > 0 || pagedRatio > 0f

    companion object {
        fun forOpen(
            savedChapter: Int,
            targetChapter: Int,
            savedScrollOffset: Int,
            savedPagedRatio: Float,
            explicitJump: Boolean
        ): ReaderViewportSeed {
            if (explicitJump || savedChapter != targetChapter) return ReaderViewportSeed(0, 0f)
            return ReaderViewportSeed(
                savedScrollOffset.coerceAtLeast(0),
                savedPagedRatio.takeIf { it in 0f..1f } ?: 0f
            )
        }
    }
}
