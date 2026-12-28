package com.example.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "LexiPageTurnSfx"

/**
 * Generates a natural, gentle single-sheet paper-rustle PCM sample.
 *
 * Uses Paul Kellet pink-filtered noise shaped by a gentle sweeping bandpass and an
 * asymmetric lift -> brush -> settle envelope so it sounds like physical paper turning
 * on a phone speaker rather than a beep, click, or harsh white-noise burst.
 * Deterministic and offline so tests can verify duration, envelope, and bounds on the JVM.
 */
internal fun generatePageTurnNoisePcm(
    sampleRate: Int = 24_000,
    durationMs: Int = 190
): ShortArray {
    val safeRate = sampleRate.coerceIn(8_000, 48_000)
    val safeDuration = durationMs.coerceIn(20, 400)
    val count = ((safeRate.toLong() * safeDuration) / 1000L).toInt().coerceAtLeast(1)
    val raw = DoubleArray(count)

    // Deterministic LCG noise so output is reproducible and needs no external audio asset.
    var seed = 0x51A7BEEFL
    // Paul Kellet refined pink-noise filter state (warmer, softer than white noise).
    var b0 = 0.0
    var b1 = 0.0
    var b2 = 0.0
    var b3 = 0.0
    var b4 = 0.0
    var b5 = 0.0
    var b6 = 0.0

    var lpState1 = 0.0
    var lpState2 = 0.0
    var hpPrevIn = 0.0
    var hpState = 0.0
    val dt = 1.0 / safeRate

    for (i in 0 until count) {
        seed = seed * 1664525L + 1013904223L
        val white = (((seed ushr 16) and 0xFFFFL).toDouble() / 32768.0) - 1.0

        b0 = 0.99886 * b0 + white * 0.0555179
        b1 = 0.99332 * b1 + white * 0.0750759
        b2 = 0.96900 * b2 + white * 0.1538520
        b3 = 0.86650 * b3 + white * 0.3104856
        b4 = 0.55000 * b4 + white * 0.5329522
        b5 = -0.7616 * b5 - white * 0.0168980
        val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362) * 0.11
        b6 = white * 0.115926

        val p = if (count <= 1) 1.0 else i.toDouble() / (count - 1).toDouble()
        // Sweeping warm bandpass (1.2-2.2 kHz LP, 240-420 Hz HP) with 2-pole LP roll-off so
        // sibilant hiss is tamed into a soft single-page paper brush.
        val arch = sin(p * PI)
        val lpCutoffHz = 1200.0 + 1000.0 * arch
        val hpCutoffHz = 240.0 + 180.0 * arch

        val lpOmega = 2.0 * PI * lpCutoffHz * dt
        val lpAlpha = (lpOmega / (lpOmega + 1.0)).coerceIn(0.04, 0.90)
        lpState1 += lpAlpha * (pink - lpState1)
        lpState2 += lpAlpha * (lpState1 - lpState2)

        val hpRc = 1.0 / (2.0 * PI * hpCutoffHz)
        val hpAlpha = (hpRc / (hpRc + dt)).coerceIn(0.05, 0.99)
        hpState = hpAlpha * (hpState + lpState2 - hpPrevIn)
        hpPrevIn = lpState2

        // Smooth C1-continuous Hann-tapered paper-brush envelope: gentle lift -> soft crest -> tapered settle.
        val env = when {
            p < 0.14 -> {
                val u = p / 0.14
                (0.5 - 0.5 * kotlin.math.cos(PI * u)) * 0.52
            }
            p < 0.48 -> {
                val u = (p - 0.14) / 0.34
                0.52 + 0.48 * (0.5 - 0.5 * kotlin.math.cos(PI * u))
            }
            else -> {
                val u = (p - 0.48) / 0.52
                (0.5 + 0.5 * kotlin.math.cos(PI * u)).pow(1.35)
            }
        }
        // Subtle slow paper-fiber motion without rapid flutter or harsh transients.
        val grain = 0.90 + 0.07 * sin(2.0 * PI * (p * 1.6 + 0.15)) + 0.03 * sin(2.0 * PI * (p * 3.4))
        raw[i] = hpState * env * grain
    }

    // Force exact zero endpoints to prevent start/stop DC clicks.
    raw[0] = 0.0
    raw[count - 1] = 0.0

    // Soft, gentle paper-brush RMS (~0.092 FS) and conservative peak ceiling (<= 0.36 FS).
    val maxAbs = raw.maxOf { abs(it) }.coerceAtLeast(1e-6)
    val rms = sqrt(raw.sumOf { it * it } / count).coerceAtLeast(1e-6)
    val targetRms = 0.092
    val maxPeak = 0.36
    val gain = minOf(targetRms / rms, maxPeak / maxAbs)

    val pcm = ShortArray(count)
    for (i in 0 until count) {
        val v = (raw[i] * gain).coerceIn(-maxPeak, maxPeak)
        pcm[i] = (v * Short.MAX_VALUE).toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }
    pcm[0] = 0
    pcm[count - 1] = 0
    return pcm
}

internal interface StaticTrackInitOps {
    val state: Int
    fun write(samples: ShortArray): Int
    fun release()
}

/**
 * Initializes a `MODE_STATIC` AudioTrack safely.
 *
 * Freshly constructed `MODE_STATIC` tracks start in [AudioTrack.STATE_NO_STATIC_DATA] on real
 * Android devices until sample data is written; only after a complete write do they transition
 * to [AudioTrack.STATE_INITIALIZED].
 */
internal fun initializeStaticTrack(
    samples: ShortArray,
    ops: StaticTrackInitOps,
    logFailure: (String, Throwable?) -> Unit
): Int? {
    val initialState = ops.state
    if (initialState != AudioTrack.STATE_NO_STATIC_DATA && initialState != AudioTrack.STATE_INITIALIZED) {
        logFailure("AudioTrack state=$initialState before static write", null)
        runCatching { ops.release() }
        return null
    }
    val written = try {
        ops.write(samples)
    } catch (t: Throwable) {
        logFailure("AudioTrack write() threw for ${samples.size} samples", t)
        runCatching { ops.release() }
        return null
    }
    if (written != samples.size) {
        logFailure("AudioTrack write() returned $written for ${samples.size} samples", null)
        runCatching { ops.release() }
        return null
    }
    val postWriteState = ops.state
    if (postWriteState != AudioTrack.STATE_INITIALIZED) {
        logFailure("AudioTrack state=$postWriteState after static write", null)
        runCatching { ops.release() }
        return null
    }
    return written
}

internal interface PageTurnAudioBackend {
    val isInitialized: Boolean
    val isPlaying: Boolean
    fun stop()
    fun rewind(): Int
    fun reload(): Int
    fun play()
    fun release()
}

private class AndroidStaticAudioTrackBackend(
    private val track: AudioTrack,
    private val onInitLog: String
) : PageTurnAudioBackend {
    override val isInitialized: Boolean get() = track.state == AudioTrack.STATE_INITIALIZED
    override val isPlaying: Boolean get() = track.playState == AudioTrack.PLAYSTATE_PLAYING

    override fun stop() {
        track.stop()
    }

    override fun rewind(): Int = track.setPlaybackHeadPosition(0)

    override fun reload(): Int = track.reloadStaticData()

    override fun play() {
        track.play()
    }

    override fun release() {
        track.release()
    }

    override fun toString(): String = onInitLog
}

/**
 * Plays a single short paper-rustle sound natively on committed paged turns.
 *
 * Uses [AudioAttributes.USAGE_MEDIA] with [AudioAttributes.CONTENT_TYPE_SONIFICATION]
 * and ZERO audio-focus requests:
 * - `USAGE_ASSISTANCE_SONIFICATION` routes to `STREAM_SYSTEM`, which is frequently muted
 *   on phones even when Media volume is turned up.
 * - `USAGE_MEDIA` without requesting audio focus follows the user's listening volume
 *   and mute state without pausing, ducking, or interrupting TTS, audiobooks, or external media.
 */
internal class PageTurnSoundPlayer(
    private val context: Context? = null,
    private val sampleRate: Int = 24_000,
    private val durationMs: Int = 190,
    private val runAsync: Boolean = true,
    private val backendFactory: ((ShortArray, Int) -> PageTurnAudioBackend?)? = null,
    private val logger: (level: String, message: String, error: Throwable?) -> Unit = ::defaultLog
) {
    private val lock = Any()
    private val released = AtomicBoolean(false)
    private var backend: PageTurnAudioBackend? = null
    private val loggedInit = AtomicBoolean(false)
    private val loggedFailure = AtomicBoolean(false)
    private val pcm: ShortArray by lazy { generatePageTurnNoisePcm(sampleRate, durationMs) }
    private val executor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "lexi-page-turn-sfx").apply { isDaemon = true }
        }
    }

    fun play() {
        if (released.get()) return
        if (runAsync && backendFactory == null) {
            runCatching {
                executor.execute { playInternal() }
            }.onFailure { err ->
                logFailureOnce("Failed to schedule page-turn sound playback", err)
            }
        } else {
            playInternal()
        }
    }

    internal fun playInternal() {
        synchronized(lock) {
            if (released.get()) return
            if (attemptPlayLocked(allowRecreate = true)) {
                loggedFailure.set(false)
            }
        }
    }

    private fun attemptPlayLocked(allowRecreate: Boolean): Boolean {
        val active = ensureBackendLocked() ?: return false
        return try {
            if (active.isPlaying) {
                runCatching { active.stop() }
                    .onFailure { logFailureOnce("stop() failed before replay", it) }
            }
            val rewindStatus = active.rewind()
            val reloadStatus = active.reload()
            if (rewindStatus != AudioTrack.SUCCESS || reloadStatus != AudioTrack.SUCCESS) {
                logFailureOnce(
                    "Static track reset returned rewind=$rewindStatus reload=$reloadStatus; recreating",
                    null
                )
                releaseBackendLocked()
                return if (allowRecreate) attemptPlayLocked(allowRecreate = false) else false
            }
            active.play()
            true
        } catch (t: Throwable) {
            logFailureOnce("Page-turn AudioTrack play failed", t)
            releaseBackendLocked()
            if (allowRecreate) attemptPlayLocked(allowRecreate = false) else false
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        val doRelease = {
            synchronized(lock) {
                releaseBackendLocked()
            }
        }
        if (runAsync && backendFactory == null) {
            runCatching {
                executor.execute(doRelease)
                executor.shutdown()
            }.onFailure {
                doRelease()
            }
        } else {
            doRelease()
        }
    }

    private fun releaseBackendLocked() {
        val current = backend ?: return
        backend = null
        try {
            runCatching {
                if (current.isPlaying) current.stop()
            }
        } finally {
            runCatching { current.release() }
        }
    }

    private fun ensureBackendLocked(): PageTurnAudioBackend? {
        backend?.takeIf { it.isInitialized }?.let { return it }
        releaseBackendLocked()
        val samples = pcm
        val created = try {
            if (backendFactory != null) {
                backendFactory.invoke(samples, sampleRate)
            } else {
                createAndroidTrackBackend(samples, sampleRate)
            }
        } catch (t: Throwable) {
            logFailureOnce("Failed to create page-turn AudioTrack", t)
            null
        }
        if (created == null || !created.isInitialized) {
            created?.let { runCatching { it.release() } }
            logFailureOnce("Page-turn AudioTrack was not initialized", null)
            return null
        }
        backend = created
        if (loggedInit.compareAndSet(false, true)) {
            logger("I", "Initialized page-turn rustle (${samples.size} samples @ ${sampleRate}Hz, ${volumeSummary()})", null)
        }
        return created
    }

    private fun createAndroidTrackBackend(samples: ShortArray, rate: Int): PageTurnAudioBackend? {
        val byteSize = samples.size * 2
        val built = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(byteSize)
            .build()
        val initOps = object : StaticTrackInitOps {
            override val state: Int get() = built.state
            override fun write(samples: ShortArray): Int = built.write(samples, 0, samples.size)
            override fun release() = built.release()
        }
        val written = initializeStaticTrack(samples, initOps, ::logFailureOnce) ?: return null
        val routed = runCatching { built.routedDevice?.type }.getOrNull()
        val routeInfo = "usage=MEDIA write=$written/${samples.size} routed=$routed"
        return AndroidStaticAudioTrackBackend(built, routeInfo)
    }

    private fun volumeSummary(): String {
        val ctx = context ?: return "volume=unknown"
        return runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@runCatching "volume=no_audio_mgr"
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val ringer = am.ringerMode
            "mediaVol=$cur/$max ringer=$ringer"
        }.getOrDefault("volume=unavailable")
    }

    private fun logFailureOnce(message: String, error: Throwable?) {
        if (loggedFailure.compareAndSet(false, true)) {
            logger("W", "$message (${volumeSummary()})", error)
        }
    }

    companion object {
        private fun defaultLog(level: String, message: String, error: Throwable?) {
            if (level == "W") {
                Log.w(TAG, message, error)
            } else {
                Log.i(TAG, message)
            }
        }
    }
}
