package com.example.tts

import com.example.ui.TtsResumeRules
import org.junit.Assert.assertEquals
import org.junit.Test

class QueuedResumePositionTest {
    @Test fun `paused chapter next must not reuse the previous chapter's sentence`() {
        val cursor = QueuedResumePosition()
        cursor.started(48)
        cursor.capturePause(48)
        // Service loads the next chapter without starting the engine.
        cursor.reposition(0)
        assertEquals(-1, cursor.audibleIndex)
        // Both published and loaded chapter are now 2, so the old identity gate
        // alone would not catch a stale index of 48.
        assertEquals(0, TtsResumeRules.resumeSentence(7, 2, cursor.resumeIndex, 7, 2))
    }

    @Test fun `paused previous chapter via previous sentence selects its last line`() {
        val cursor = QueuedResumePosition()
        cursor.started(0)
        cursor.capturePause(0)
        cursor.reposition(91)
        cursor.capturePause(null)
        assertEquals(91, cursor.resumeIndex)
    }

    @Test fun `paused next or previous chapter repeatedly starts at chosen destination`() {
        val cursor = QueuedResumePosition()
        cursor.started(75)
        cursor.capturePause(75)
        repeat(5) {
            cursor.reposition(0)
            cursor.capturePause(null)
            assertEquals(0, cursor.resumeIndex)
        }
    }

    @Test fun `pause before a new utterance starts cannot undo a seek`() {
        val cursor = QueuedResumePosition()
        cursor.started(22)
        cursor.reposition(23)
        cursor.capturePause(null)
        assertEquals(23, cursor.resumeIndex)
        assertEquals(-1, cursor.audibleIndex)
    }

    @Test fun `ordinary pause uses the audible sentence not the queue tail`() {
        val cursor = QueuedResumePosition()
        cursor.reposition(3)
        cursor.started(4)
        cursor.capturePause(4)
        assertEquals(4, cursor.resumeIndex)
        cursor.capturePause(null)
        assertEquals(4, cursor.resumeIndex)
    }
}
