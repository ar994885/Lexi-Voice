package com.example.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "LexiPageTurnSfx"

// Bundled, real single-sheet paper recording. See page-turn-rustle.LICENSE.txt.
internal const val PAGE_TURN_SAMPLE_RATE = 24_000
internal const val PAGE_TURN_ASSET = "page-turn-rustle.pcm"

/** Read bounded little-endian signed 16-bit mono PCM; reject malformed assets. */
internal fun readPageTurnPcm(input: java.io.InputStream): ShortArray {
    val maxBytes = PAGE_TURN_SAMPLE_RATE * 2 // at most one second
    val data = ByteArray(maxBytes)
    var count = 0
    while (count < data.size) {
        val read = input.read(data, count, data.size - count)
        if (read < 0) break
        if (read == 0) {
            val byte = input.read()
            if (byte < 0) break
            data[count++] = byte.toByte()
        } else {
            count += read
        }
    }
    require(count > 0 && count % 2 == 0 && input.read() == -1) { "Invalid page-turn PCM asset" }
    return ShortArray(count / 2) { i ->
        ((data[i * 2].toInt() and 0xff) or (data[i * 2 + 1].toInt() shl 8)).toShort()
    }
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
    private val runAsync: Boolean = true,
    private val backendFactory: ((ShortArray, Int) -> PageTurnAudioBackend?)? = null,
    private val sampleProvider: (() -> ShortArray)? = null,
    private val logger: (level: String, message: String, error: Throwable?) -> Unit = ::defaultLog
) {
    private val lock = Any()
    private val released = AtomicBoolean(false)
    private var backend: PageTurnAudioBackend? = null
    private val loggedInit = AtomicBoolean(false)
    private val loggedFailure = AtomicBoolean(false)
    // The asset is read once on the existing playback worker. No synthesized-noise fallback:
    // a damaged/missing asset should be silent and logged, not resurrect the harsh sound.
    private val pcm: ShortArray? by lazy {
        runCatching {
            val samples = sampleProvider?.invoke() ?: requireNotNull(context).assets
                .open(PAGE_TURN_ASSET).use(::readPageTurnPcm)
            require(samples.isNotEmpty())
            samples
        }.onFailure { logFailureOnce("Unable to read bundled paper rustle", it) }.getOrNull()
    }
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
        val samples = pcm ?: return null
        val created = try {
            if (backendFactory != null) {
                backendFactory.invoke(samples, PAGE_TURN_SAMPLE_RATE)
            } else {
                createAndroidTrackBackend(samples, PAGE_TURN_SAMPLE_RATE)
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
            logger("I", "Initialized page-turn rustle (${samples.size} samples @ ${PAGE_TURN_SAMPLE_RATE}Hz, ${volumeSummary()})", null)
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
