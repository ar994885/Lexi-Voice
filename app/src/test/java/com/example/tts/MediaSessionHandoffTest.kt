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
        val debouncer = MediaKeyDebouncer()
        assertFalse(debouncer.shouldIgnore(87, 1_000L))
        // The same press arriving again from the other route.
        assertTrue(debouncer.shouldIgnore(87, 1_000L))
        // A second, separate press is a new action.
        assertFalse(debouncer.shouldIgnore(87, 1_400L))
        // A different key is never collapsed into the previous one.
        assertFalse(debouncer.shouldIgnore(88, 1_450L))
    }
}
