package com.example.ui.components

import org.junit.Assert.*
import org.junit.Test

class ReaderHandoffRulesTest {
    @Test fun oldDocumentAndDuplicateCallbackCannotBeAccepted() {
        val epoch = ReaderHandoffEpoch()
        val first = epoch.begin()
        val second = epoch.begin()
        assertFalse(epoch.accept(first, "\"$first\""))
        assertFalse(epoch.accept(second, "\"$first\""))
        assertFalse(epoch.accept(second, null))
        assertTrue(epoch.accept(second, "\"$second\""))
        assertFalse(epoch.accept(second, "\"$second\""))
    }

    @Test fun oldVisualCallbackCannotRevealNewChapter() {
        val epoch = ReaderHandoffEpoch()
        val first = epoch.begin()
        assertTrue(epoch.accept(first, "\"$first\""))
        val second = epoch.begin()
        assertFalse(epoch.isCurrent(first))
        assertTrue(epoch.isCurrent(second))
        assertFalse(epoch.isAccepted(second))
    }

    @Test fun releaseInvalidatesEveryPendingCallback() {
        val epoch = ReaderHandoffEpoch()
        val token = epoch.begin()
        assertTrue(epoch.accept(token, "\"$token\""))
        epoch.dispose()
        assertFalse(epoch.isCurrent(token))
        assertFalse(epoch.isAccepted(token))
        assertFalse(epoch.accept(token, "\"$token\""))
    }

    @Test fun pullDisplacementIsDirectionalAndBounded() {
        assertEquals(42f, chapterPullOffsetDp(-1, .5f), .001f)
        assertEquals(-42f, chapterPullOffsetDp(1, .5f), .001f)
        assertEquals(0f, chapterPullOffsetDp(0, 1f), .001f)
        assertEquals(0f, chapterPullOffsetDp(1, -1f), .001f)
        assertEquals(-MAX_CHAPTER_PULL_GAP_DP, chapterPullOffsetDp(1, 1.3f), .001f)
    }

    @Test fun ringAlwaysFitsTheGapIncludingSpringBack() {
        for (sign in listOf(-1, 1)) {
            for (i in 0..84) {
                val gap = i.toFloat()
                val size = chapterPullRingSizeDp(sign * gap)
                assertTrue(size in 0f..40f)
                assertTrue(size <= gap)
            }
        }
    }
}

class ReaderChapterBuffersTest {
    @org.junit.Test
    fun oldPageSurvivesUntilVisualCommit() {
        val b = ReaderChapterBuffers<Any>()
        val a = Any()
        val next = Any()
        b.stage(a)
        org.junit.Assert.assertNull(b.active)
        org.junit.Assert.assertNull(b.commit())
        b.stage(next)
        org.junit.Assert.assertSame(a, b.active)
        org.junit.Assert.assertSame(next, b.pending)
        org.junit.Assert.assertSame(a, b.commit())
        org.junit.Assert.assertSame(next, b.active)
        org.junit.Assert.assertNull(b.pending)
    }

    @org.junit.Test
    fun supersededOrFailedCandidateDoesNotReplaceActive() {
        val b = ReaderChapterBuffers<Any>()
        val a = Any()
        val failed = Any()
        val replacement = Any()
        b.stage(a)
        b.commit()
        b.stage(failed)
        org.junit.Assert.assertSame(failed, b.discardPending())
        org.junit.Assert.assertSame(a, b.active)
        b.stage(replacement)
        org.junit.Assert.assertSame(replacement, b.discardPending())
        org.junit.Assert.assertSame(a, b.active)
    }

    @org.junit.Test(expected = IllegalStateException::class)
    fun thirdRendererCannotBeStagedWithoutRetiringCandidate() {
        val b = ReaderChapterBuffers<Any>()
        b.stage(Any())
        b.commit()
        b.stage(Any())
        b.stage(Any())
    }

    @org.junit.Test
    fun disposalReleasesBothExactlyOnce() {
        val b = ReaderChapterBuffers<Any>()
        val a = Any()
        val next = Any()
        b.stage(a)
        b.commit()
        b.stage(next)
        org.junit.Assert.assertSame(next, b.discardPending())
        org.junit.Assert.assertSame(a, b.releaseActive())
        org.junit.Assert.assertNull(b.discardPending())
        org.junit.Assert.assertNull(b.releaseActive())
    }
}
