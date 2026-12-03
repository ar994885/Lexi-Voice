package com.example.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue window is the part of gapless playback that used to be untestable: it lived
 * inside a foreground service and could only be exercised with a real engine on a real
 * phone. It is now arithmetic over a list, so the fake-engine tests below are exact.
 */
class LiveQueueTest {

    private fun utterance(id: String, sentence: Int) = QueuedUtterance(
        utteranceId = id,
        sentenceIndex = sentence,
        voiceKey = VoiceKey("engine", "voice", "en-IN", 1.0f, 1.0f)
    )

    @Test
    fun `a run accepts four utterances and then stops`() {
        val queue = LiveUtteranceQueue()
        queue.beginRun(utterance("a", 0).voiceKey)
        repeat(4) { i ->
            assertTrue(queue.hasRoom())
            assertTrue(queue.accept(utterance("u$i", i)))
        }
        assertEquals(4, queue.outstanding())
        assertFalse(queue.hasRoom())
        assertFalse(queue.accept(utterance("u4", 4)))
        assertEquals(4, queue.outstanding())
    }

    @Test
    fun `refill is needed below two outstanding, not at two`() {
        val queue = LiveUtteranceQueue()
        queue.beginRun(utterance("a", 0).voiceKey)
        repeat(4) { i -> queue.accept(utterance("u$i", i)) }
        assertFalse(queue.needsRefill())

        queue.markStarted("u0")
        queue.markFinished("u0")
        assertEquals(3, queue.outstanding())
        assertFalse(queue.needsRefill())

        queue.markStarted("u1")
        queue.markFinished("u1")
        assertEquals(2, queue.outstanding())
        assertFalse(queue.needsRefill())

        queue.markStarted("u2")
        queue.markFinished("u2")
        assertEquals(1, queue.outstanding())
        assertTrue(queue.needsRefill())
    }

    @Test
    fun `the first utterance of a run flushes and the rest add`() {
        val queue = LiveUtteranceQueue()
        queue.beginRun(utterance("a", 0).voiceKey)
        assertTrue(queue.flushRequired())
        queue.accept(utterance("u0", 0))
        assertFalse(queue.flushRequired())
        queue.accept(utterance("u1", 1))
        assertFalse(queue.flushRequired())
    }

    @Test
    fun `only the started utterance is the audible one`() {
        val queue = LiveUtteranceQueue()
        queue.beginRun(utterance("a", 0).voiceKey)
        queue.accept(utterance("u0", 7))
        queue.accept(utterance("u1", 8))

        // Accepted is not started: the pointer must not move yet.
        assertNull(queue.activeSentenceIndex())

        assertEquals(7, queue.markStarted("u0")?.sentenceIndex)
        assertEquals(7, queue.activeSentenceIndex())
        assertTrue(queue.isActive("u0"))
        assertFalse(queue.isActive("u1"))

        queue.markFinished("u0")
        assertNull(queue.activeSentenceIndex())
        assertEquals(1, queue.outstanding())
    }

    @Test
    fun `finishing an unknown or already retired id changes nothing`() {
        val queue = LiveUtteranceQueue()
        queue.beginRun(utterance("a", 0).voiceKey)
        queue.accept(utterance("u0", 0))
        assertNull(queue.markFinished("nope"))
        assertEquals(1, queue.outstanding())
        queue.markFinished("u0")
        assertNull(queue.markFinished("u0"))
        assertEquals(0, queue.outstanding())
    }

    @Test
    fun `reset forgets the queue and the run key`() {
        val queue = LiveUtteranceQueue()
        queue.beginRun(utterance("a", 0).voiceKey)
        queue.accept(utterance("u0", 0))
        queue.markStarted("u0")
        queue.reset()
        assertEquals(0, queue.outstanding())
        assertNull(queue.runKey)
        assertNull(queue.activeSentenceIndex())
        assertTrue(queue.flushRequired())
    }

    @Test
    fun `voice keys compare on effective values, not raw settings`() {
        val a = VoiceKey("com.google.android.tts", "en-in-x-ene-local", "en-IN", 1.0f, 1.0f)
        val same = VoiceKey("com.google.android.tts", "en-in-x-ene-local", "en-IN", 1.0f, 1.0f)
        val otherVoice = a.copy(voice = "en-in-x-ena-local")
        val otherRate = a.copy(rate = 1.25f)
        val otherEngine = a.copy(engine = "com.marmalade.tts")

        assertTrue(a.sameAs(same))
        assertFalse(a.sameAs(otherVoice))
        assertFalse(a.sameAs(otherRate))
        assertFalse(a.sameAs(otherEngine))
        assertFalse(a.sameAs(null))
    }

    @Test
    fun `blank engine and voice names compare as equal`() {
        val a = VoiceKey("", "", "", 1.0f, 1.0f)
        val b = VoiceKey(null, null, null, 1.0f, 1.0f)
        assertTrue(a.sameAs(b))
    }

    @Test
    fun `snapshot is a copy and cannot be used to mutate the queue`() {
        val queue = LiveUtteranceQueue()
        queue.beginRun(utterance("a", 0).voiceKey)
        queue.accept(utterance("u0", 0))
        val snapshot = queue.snapshot()
        assertEquals(1, snapshot.size)
        assertEquals(1, queue.outstanding())
    }
}
