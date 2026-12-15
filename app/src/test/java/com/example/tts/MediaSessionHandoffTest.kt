package com.example.tts

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Who owns the earphone button, and who is allowed to take it.
 *
 * The handoff bug was directional: TTS → audiobook worked, audiobook → TTS did not, with
 * both mini-players left open. The arbiter is where ownership is decided, so the rule it
 * enforces is pinned here: a player may only make its session active while it owns the
 * keys, which stops a late callback in the player that just lost them from taking the
 * button stack back after the other player has started.
 *
 * What this cannot cover: where Android actually delivers a physical button. That needs a
 * device and is recorded as pending phone verification.
 */
class MediaSessionHandoffTest {

    @After
    fun clearOwner() {
        MediaSessionArbiter.release(MediaSessionArbiter.OWNER_TTS)
        MediaSessionArbiter.release(MediaSessionArbiter.OWNER_AUDIOBOOK)
    }

    @Test
    fun `nothing owns the keys at rest so either player may activate`() {
        assertEquals("", MediaSessionArbiter.currentOwner())
        assertTrue(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_TTS))
        assertTrue(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_AUDIOBOOK))
    }

    @Test
    fun `the owner may activate and the other player may not`() {
        MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_AUDIOBOOK)
        assertEquals(MediaSessionArbiter.OWNER_AUDIOBOOK, MediaSessionArbiter.currentOwner())
        assertTrue(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_AUDIOBOOK))
        assertFalse(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_TTS))
    }

    @Test
    fun `TTS takes the keys from a paused audiobook`() {
        MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_AUDIOBOOK)
        // The reported sequence: pause the audiobook, start TTS on screen.
        MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_TTS)
        assertEquals(MediaSessionArbiter.OWNER_TTS, MediaSessionArbiter.currentOwner())
        assertTrue(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_TTS))
        // The paused audiobook may not quietly reactivate itself afterwards.
        assertFalse(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_AUDIOBOOK))
    }

    @Test
    fun `the reverse handoff still gives the audiobook the keys`() {
        MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_TTS)
        MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_AUDIOBOOK)
        assertEquals(MediaSessionArbiter.OWNER_AUDIOBOOK, MediaSessionArbiter.currentOwner())
        assertTrue(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_AUDIOBOOK))
        assertFalse(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_TTS))
    }

    @Test
    fun `releasing the keys only clears the owner that held them`() {
        MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_TTS)
        MediaSessionArbiter.release(MediaSessionArbiter.OWNER_AUDIOBOOK)
        assertEquals(MediaSessionArbiter.OWNER_TTS, MediaSessionArbiter.currentOwner())
        MediaSessionArbiter.release(MediaSessionArbiter.OWNER_TTS)
        assertEquals("", MediaSessionArbiter.currentOwner())
        assertTrue(MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_AUDIOBOOK))
    }

    @Test
    fun `one physical press runs one action even when two routes deliver it`() {
        var now = 1_000L
        val debouncer = MediaKeyDebouncer(clockMs = { now })
        assertFalse(debouncer.shouldIgnore(87))
        // The same press arriving again from the other route, milliseconds later.
        now += 5L
        assertTrue(debouncer.shouldIgnore(87))
        // A second, separate press is a new action.
        now = 1_400L
        assertFalse(debouncer.shouldIgnore(87))
        // A different key is never collapsed into the previous one.
        now = 1_450L
        assertFalse(debouncer.shouldIgnore(88))
    }

    @Test
    fun `a headset that reports a zero event time keeps working after the first press`() {
        // The event's own timestamp is not consulted any more; presses are separated by
        // when they arrive. A headset reporting eventTime = 0 for every press used to make
        // the second and every later press look like a duplicate of the first, which left
        // the button dead for the life of the service.
        var now = 0L
        val debouncer = MediaKeyDebouncer(clockMs = { now })
        repeat(3) { press ->
            assertFalse("press ${press + 1} must still act", debouncer.shouldIgnore(85))
            now += 1_000L
        }
    }
}
