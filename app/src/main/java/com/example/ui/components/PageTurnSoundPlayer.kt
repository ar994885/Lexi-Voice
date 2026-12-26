package com.example.ui.components

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * Generates a short, gentle paper-rustle PCM sample (band-passed noise with smooth fade envelope).
 * Deterministic and bounded so tests can verify duration, amplitude, and end tapering on the JVM.
 */
internal fun generatePageTurnNoisePcm(
    sampleRate: Int = 22_050,
    durationMs: Int = 85
): ShortArray {
    val safeRate = sampleRate.coerceIn(8_000, 48_000)
    val safeDuration = durationMs.coerceIn(20, 200)
    val count = ((safeRate.toLong() * safeDuration) / 1000L).toInt().coerceAtLeast(1)
    val pcm = ShortArray(count)

    // Deterministic LCG noise so output is reproducible and needs no bundled audio asset.
    var seed = 0x51A7BEEFL
    var lpState = 0.0
    var hpPrevIn = 0.0
    var hpState = 0.0

    // One-pole low-pass (~2.8 kHz) + high-pass (~450 Hz) bandpass shaping for a soft paper brush.
    val lpAlpha = (2.0 * PI * 2800.0 / safeRate).let { it / (it + 1.0) }.coerceIn(0.05, 0.95)
    val hpRc = 1.0 / (2.0 * PI * 450.0)
    val dt = 1.0 / safeRate
    val hpAlpha = (hpRc / (hpRc + dt)).coerceIn(0.05, 0.99)

    for (i in 0 until count) {
        seed = seed * 1664525L + 1013904223L
        val white = (((seed ushr 16) and 0xFFFFL).toDouble() / 32768.0) - 1.0

        lpState += lpAlpha * (white - lpState)
        hpState = hpAlpha * (hpState + lpState - hpPrevIn)
        hpPrevIn = lpState

        val progress = if (count <= 1) 1.0 else i.toDouble() / (count - 1).toDouble()
        // Smooth asymmetric envelope (slightly faster attack, soft tail) with exact 0 endpoints.
        val envelope = sin(progress * PI) * (1.0 - 0.32 * progress)
        val sample = (hpState * envelope * 0.42).coerceIn(-0.65, 0.65)
        pcm[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
    return pcm
}

/**
 * Plays a single short page-turn rustle natively on committed paged turns.
 * Uses [AudioAttributes.USAGE_ASSISTANCE_SONIFICATION] with zero audio-focus requests
 * so it never pauses or interferes with TTS, audiobooks, or external media sessions.
 */
internal class PageTurnSoundPlayer(
    private val sampleRate: Int = 22_050,
    private val durationMs: Int = 85
) {
    private val lock = Any()
    private var track: AudioTrack? = null
    private var released = false
    private val pcm: ShortArray by lazy { generatePageTurnNoisePcm(sampleRate, durationMs) }

    fun play() {
        synchronized(lock) {
            if (released) return
            runCatching {
                val active = ensureTrackLocked() ?: return@runCatching
                if (active.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    active.stop()
                }
                active.setPlaybackHeadPosition(0)
                active.reloadStaticData()
                active.play()
            }
        }
    }

    fun release() {
        synchronized(lock) {
            released = true
            runCatching {
                track?.stop()
                track?.release()
            }
            track = null
        }
    }

    private fun ensureTrackLocked(): AudioTrack? {
        track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.let { return it }
        runCatching { track?.release() }
        track = null
        val samples = pcm
        val byteSize = samples.size * 2
        val built = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(byteSize)
            .build()
        // MODE_STATIC starts in STATE_NO_STATIC_DATA until its first successful write.
        if (built.state == AudioTrack.STATE_UNINITIALIZED) {
            built.release()
            return null
        }
        val written = built.write(samples, 0, samples.size)
        if (written != samples.size || built.state != AudioTrack.STATE_INITIALIZED) {
            built.release()
            return null
        }
        track = built
        return built
    }
}
