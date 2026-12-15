package com.example.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    // ---- which player the press goes to ---------------------------------------------------

    @Test
    fun `a player paused in the open chapter is resumed`() {
        assertTrue(
            TtsResumeRules.resumesPausedPlayer(
                pausedBookId = 7,
                pausedChapterIndex = 2,
                openBookId = 7,
                openChapterIndex = 2
            )
        )
    }

    @Test
    fun `pause mid-Chapter 2, open Chapter 3, press Play`() {
        // The reported bug: the press went to the paused player, which resumed on Chapter 2's
        // sentence index inside Chapter 3's text. It must start Chapter 3 from the top instead.
        assertFalse(
            TtsResumeRules.resumesPausedPlayer(
                pausedBookId = 7,
                pausedChapterIndex = 2,
                openBookId = 7,
                openChapterIndex = 3
            )
        )
        // The same answer when the press reaches the player directly (notification, headset
        // button, mini player) instead of through the reader's Play button.
        assertEquals(
            0,
            TtsResumeRules.resumeSentence(
                pausedBookId = 7,
                pausedChapterIndex = 2,
                pausedSentenceIndex = 40,
                loadedBookId = 7,
                loadedChapterIndex = 3
            )
        )
    }

    @Test
    fun `the player still resumes the chapter it paused in`() {
        assertEquals(
            40,
            TtsResumeRules.resumeSentence(
                pausedBookId = 7,
                pausedChapterIndex = 2,
                pausedSentenceIndex = 40,
                loadedBookId = 7,
                loadedChapterIndex = 2
            )
        )
    }

    @Test
    fun `Chapter 3 of another book does not inherit the old position`() {
        // Same chapter number, different book: the position was never in this book's text.
        assertEquals(
            0,
            TtsResumeRules.resumeSentence(
                pausedBookId = 7,
                pausedChapterIndex = 2,
                pausedSentenceIndex = 40,
                loadedBookId = 8,
                loadedChapterIndex = 2
            )
        )
    }

    @Test
    fun `a player paused in another book is not this reader's player`() {
        assertFalse(
            TtsResumeRules.resumesPausedPlayer(
                pausedBookId = 7,
                pausedChapterIndex = 2,
                openBookId = 8,
                openChapterIndex = 2
            )
        )
    }

    @Test
    fun `no player at all hands nothing over`() {
        assertFalse(
            TtsResumeRules.resumesPausedPlayer(
                pausedBookId = -1L,
                pausedChapterIndex = 0,
                openBookId = 7,
                openChapterIndex = 0
            )
        )
    }

    // ---- Play after a sleep-timer chapter boundary ----------------------------------------

    @Test
    fun `a parked boundary does not survive into a chapter the reader opened`() {
        // Parked at the end of Chapter 2 by the sleep timer, then Chapter 3 was opened. Play
        // resumes Chapter 3 at its top — it does not skip on to Chapter 4, and it does not
        // replay Chapter 2's last line.
        assertEquals(
            0,
            TtsResumeRules.resumeSentence(
                pausedBookId = 7,
                pausedChapterIndex = 2,
                pausedSentenceIndex = 88,
                loadedBookId = 7,
                loadedChapterIndex = 3
            )
        )
    }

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
