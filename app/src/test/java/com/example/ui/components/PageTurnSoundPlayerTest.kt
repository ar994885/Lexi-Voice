package com.example.ui.components

import android.media.AudioTrack
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class PageTurnSoundPlayerTest {
    private fun actualAsset(): java.io.File = sequenceOf(
        java.io.File("src/main/assets/$PAGE_TURN_ASSET"),
        java.io.File("app/src/main/assets/$PAGE_TURN_ASSET")
    ).first { it.isFile }

    @Test fun bundledRecordingIsAudibleBoundedAndTapered() {
        val pcm = actualAsset().inputStream().use(::readPageTurnPcm)
        val duration = pcm.size.toDouble() / PAGE_TURN_SAMPLE_RATE
        assertTrue(duration in 0.5..0.9)
        assertEquals(0.toShort(), pcm.first())
        assertEquals(0.toShort(), pcm.last())
        val peak = pcm.maxOf { abs(it.toInt()) }
        val rms = sqrt(pcm.sumOf { it.toDouble() * it.toDouble() } / pcm.size) / Short.MAX_VALUE
        assertTrue(peak in 5000..8500)
        assertTrue(rms in 0.035..0.070)
        assertTrue(abs(pcm[1].toInt()) < 300)
        assertTrue(abs(pcm[pcm.size - 2].toInt()) < 300)
    }

    @Test fun pcmReaderUsesSignedLittleEndianAndRejectsInvalidSizes() {
        val pcm = readPageTurnPcm(byteArrayOf(0x34, 0x12, -1, -1).inputStream())
        assertArrayEquals(shortArrayOf(0x1234, -1), pcm)
        for (bytes in listOf(byteArrayOf(), byteArrayOf(1), ByteArray(PAGE_TURN_SAMPLE_RATE * 2 + 2))) {
            assertTrue(runCatching { readPageTurnPcm(bytes.inputStream()) }.isFailure)
        }
    }

    @Test fun recreatesTrackWhenReloadFailsAndAlwaysReleasesOnStopError() {
        var creations = 0
        var plays = 0
        var releases = 0
        val logs = mutableListOf<String>()

        val player = PageTurnSoundPlayer(
            runAsync = false,
            sampleProvider = { shortArrayOf(0, 20, 0) },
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
