package com.example.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderViewportSeedTest {
    @Test fun normalReopenRestoresPageFourOfNine() {
        val seed = ReaderViewportSeed.forOpen(3, 3, 0, 3f / 8f, false)
        assertEquals(3f / 8f, seed.pagedRatio, .0001f)
        assertTrue(seed.hasVisualPosition)
    }
    @Test fun normalReopenRestoresExactScrollOffset() {
        val seed = ReaderViewportSeed.forOpen(3, 3, 12345, .5f, false)
        assertEquals(12345, seed.scrollOffset)
        assertTrue(seed.hasVisualPosition)
    }
    @Test fun anotherChapterDoesNotInheritOldViewport() {
        val seed = ReaderViewportSeed.forOpen(3, 2, 12345, .5f, false)
        assertEquals(ReaderViewportSeed(0, 0f), seed)
        assertFalse(seed.hasVisualPosition)
    }
    @Test fun explicitJumpWinsOverSavedViewportEvenInSameChapter() {
        assertEquals(ReaderViewportSeed(0, 0f),
            ReaderViewportSeed.forOpen(3, 3, 12345, .5f, true))
    }
    @Test fun invalidLegacyPositionsAreNotApplied() {
        assertEquals(ReaderViewportSeed(0, 0f),
            ReaderViewportSeed.forOpen(3, 3, -1, -1f, false))
        assertEquals(ReaderViewportSeed(0, 0f),
            ReaderViewportSeed.forOpen(3, 3, 0, Float.NaN, false))
    }
}
