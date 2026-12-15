package com.example.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Plain JVM tests, no Android: the two rules behind "press Play" are pure functions on purpose.
 *
 * Both of these behaviours shipped broken — Play started the wrong sentence after a chapter change,
 * and Play after a sleep-timer chapter boundary replayed the last line and parked again — and
 * neither had a test, because the logic lived inside a Service and a Compose screen.
 */
class TtsResumeRulesTest {

    // ---- where Play starts ---------------------------------------------------------------

    @Test
    fun `a stored position in the open chapter is resumed`() {
        assertEquals(42, TtsResumeRules.startSentence(3, 42, onScreenChapter = 3))
    }

    @Test
    fun `a stored position from another chapter is not used`() {
        // The reader changed chapter; the stored sentence belongs to the old one.
        assertEquals(0, TtsResumeRules.startSentence(3, 42, onScreenChapter = 4))
    }

    @Test
    fun `no stored book starts at the top`() {
        assertEquals(0, TtsResumeRules.startSentence(null, null, onScreenChapter = 0))
    }

    @Test
    fun `a negative stored sentence starts at the top`() {
        assertEquals(0, TtsResumeRules.startSentence(0, -1, onScreenChapter = 0))
    }

    @Test
    fun `the first sentence of the open chapter is resumed as itself`() {
        assertEquals(0, TtsResumeRules.startSentence(7, 0, onScreenChapter = 7))
    }

    // ---- Play after a sleep-timer chapter boundary ----------------------------------------

    @Test
    fun `parked at a boundary, Play opens the next chapter`() {
        assertEquals(
            5,
            TtsResumeRules.nextChapterAfterPark(parkedAtBoundary = true, currentChapter = 4, chapterCount = 10)
        )
    }

    @Test
    fun `parked at the last chapter, Play resumes normally`() {
        // Nowhere to go: better to replay than to do nothing.
        assertNull(
            TtsResumeRules.nextChapterAfterPark(parkedAtBoundary = true, currentChapter = 9, chapterCount = 10)
        )
    }

    @Test
    fun `not parked, Play resumes normally`() {
        assertNull(
            TtsResumeRules.nextChapterAfterPark(parkedAtBoundary = false, currentChapter = 4, chapterCount = 10)
        )
    }

    @Test
    fun `a single-chapter book has no next chapter`() {
        assertNull(
            TtsResumeRules.nextChapterAfterPark(parkedAtBoundary = true, currentChapter = 0, chapterCount = 1)
        )
    }

    @Test
    fun `a negative chapter index never yields a next chapter`() {
        assertNull(
            TtsResumeRules.nextChapterAfterPark(parkedAtBoundary = true, currentChapter = -1, chapterCount = 3)
        )
    }
}
