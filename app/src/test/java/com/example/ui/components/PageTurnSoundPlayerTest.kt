package com.example.ui.components

import android.media.AudioTrack
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class PageTurnSoundPlayerTest {
    @Test fun generatesExpectedPaperRustleDurationAndAudibleEnergy() {
        val pcm = generatePageTurnNoisePcm(sampleRate = 24_000, durationMs = 210)
        assertEquals((24_000 * 210) / 1000, pcm.size)
        assertEquals(0.toShort(), pcm.first())
        assertEquals(0.toShort(), pcm.last())
        val peak = pcm.maxOf { abs(it.toInt()) }
        val rms = sqrt(pcm.sumOf { it.toDouble() * it.toDouble() } / pcm.size)
        assertTrue("Expected audible paper-rustle peak, got peak=$peak", peak > 10_000)
        assertTrue("Expected bounded peak without clipping, got peak=$peak", peak <= 24_000)
        assertTrue("Expected sustained rustle RMS energy, got rms=$rms", rms > 2_500.0)
    }

    @Test fun outputIsDeterministicAndClampsExtremeArguments() {
        val a = generatePageTurnNoisePcm(24_000, 210)
        val b = generatePageTurnNoisePcm(24_000, 210)
        assertArrayEquals(a, b)

        val minClamped = generatePageTurnNoisePcm(100, 1)
        assertEquals((8_000 * 20) / 1000, minClamped.size)
        val maxClamped = generatePageTurnNoisePcm(192_000, 5_000)
        assertEquals((48_000 * 400) / 1000, maxClamped.size)
    }

    @Test fun recreatesTrackWhenReloadFailsAndAlwaysReleasesOnStopError() {
        var creations = 0
        var plays = 0
        var releases = 0
        val logs = mutableListOf<String>()

        val player = PageTurnSoundPlayer(
            runAsync = false,
            backendFactory = { _, _ ->
                creations++
                val isFirst = creations == 1
                object : PageTurnAudioBackend {
                    override val isInitialized: Boolean = true
                    override var isPlaying: Boolean = false
                    override fun stop() {
                        if (!isFirst) throw IllegalStateException("stop failed")
                    }
                    override fun rewind(): Int = AudioTrack.SUCCESS
                    override fun reload(): Int = if (isFirst) AudioTrack.ERROR_INVALID_OPERATION else AudioTrack.SUCCESS
                    override fun play() {
                        isPlaying = true
                        plays++
                    }
                    override fun release() {
                        releases++
                    }
                }
            },
            logger = { _, msg, _ -> logs += msg }
        )

        player.play()
        assertEquals(2, creations)
        assertEquals(1, plays)
        assertEquals(1, releases) // first failed backend released before recreation
        assertTrue(logs.any { it.contains("reload=") })

        player.release()
        assertEquals(2, releases) // second backend released despite stop() throwing

        player.play() // ignored after release
        assertEquals(1, plays)
    }

    @Test fun staticTrackAcceptsNoStaticDataAndTransitionsToInitializedAfterFullWrite() {
        val samples = ShortArray(128) { it.toShort() }
        var state = AudioTrack.STATE_NO_STATIC_DATA
        var released = false
        var writtenCount = 0
        val ops = object : StaticTrackInitOps {
            override val state: Int get() = state
            override fun write(samples: ShortArray): Int {
                writtenCount = samples.size
                state = AudioTrack.STATE_INITIALIZED
                return samples.size
            }
            override fun release() {
                released = true
            }
        }
        val written = initializeStaticTrack(samples, ops) { _, _ -> }
        assertEquals(samples.size, written)
        assertEquals(samples.size, writtenCount)
        assertFalse(released)
    }

    @Test fun staticTrackRejectsUninitializedPartialZeroNegativeWrongPostStateAndException() {
        val samples = ShortArray(64) { 1 }

        // Invalid initial state
        var released = false
        var writeCalled = false
        assertNull(
            initializeStaticTrack(
                samples,
                object : StaticTrackInitOps {
                    override val state: Int = AudioTrack.STATE_UNINITIALIZED
                    override fun write(samples: ShortArray): Int {
                        writeCalled = true
                        return samples.size
                    }
                    override fun release() { released = true }
                }
            ) { _, _ -> }
        )
        assertFalse(writeCalled)
        assertTrue(released)

        // Partial / zero / negative writes
        for (badWrite in listOf(0, -1, samples.size - 1)) {
            released = false
            assertNull(
                initializeStaticTrack(
                    samples,
                    object : StaticTrackInitOps {
                        override val state: Int = AudioTrack.STATE_NO_STATIC_DATA
                        override fun write(samples: ShortArray): Int = badWrite
                        override fun release() { released = true }
                    }
                ) { _, _ -> }
            )
            assertTrue("Expected release for write=$badWrite", released)
        }

        // Post-write state remains STATE_NO_STATIC_DATA
        released = false
        assertNull(
            initializeStaticTrack(
                samples,
                object : StaticTrackInitOps {
                    override val state: Int = AudioTrack.STATE_NO_STATIC_DATA
                    override fun write(samples: ShortArray): Int = samples.size
                    override fun release() { released = true }
                }
            ) { _, _ -> }
        )
        assertTrue(released)

        // Exception during write
        released = false
        assertNull(
            initializeStaticTrack(
                samples,
                object : StaticTrackInitOps {
                    override val state: Int = AudioTrack.STATE_NO_STATIC_DATA
                    override fun write(samples: ShortArray): Int = throw IllegalStateException("boom")
                    override fun release() { released = true }
                }
            ) { _, _ -> }
        )
        assertTrue(released)
    }
}
