package com.example.ui.components

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class PageTurnSoundPlayerTest {
    @Test fun generatesExpectedDurationAndBoundedAmplitude() {
        val pcm = generatePageTurnNoisePcm(sampleRate = 22_050, durationMs = 85)
        assertEquals((22_050 * 85) / 1000, pcm.size)
        assertEquals(0.toShort(), pcm.first())
        assertEquals(0.toShort(), pcm.last())
        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue("Expected audible rustle energy, got peak=$peak", peak > 500)
        assertTrue("Expected soft bounded amplitude, got peak=$peak", peak <= 22_000)
    }

    @Test fun outputIsDeterministicAndClampsExtremeArguments() {
        val a = generatePageTurnNoisePcm(22_050, 85)
        val b = generatePageTurnNoisePcm(22_050, 85)
        assertArrayEquals(a, b)

        val minClamped = generatePageTurnNoisePcm(100, 1)
        assertEquals((8_000 * 20) / 1000, minClamped.size)
        val maxClamped = generatePageTurnNoisePcm(192_000, 5_000)
        assertEquals((48_000 * 200) / 1000, maxClamped.size)
    }
}
