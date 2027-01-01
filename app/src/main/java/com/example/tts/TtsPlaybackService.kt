package com.example.tts

import android.os.SystemClock
import android.view.KeyEvent

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import com.example.BuildConfig
import com.example.LexiVoiceApplication
import com.example.MainActivity
import com.example.R
import com.example.audiobook.M4bPlaybackService
import com.example.audiobook.M4bPlayerStateHolder
import com.example.data.db.BookCharacterEntity
import com.example.data.repo.ChapterCastResult
import com.example.epub.EpubParser
import com.example.epub.ReaderSentence
import com.example.epub.continuationHrefs
import com.example.overlay.FloatingOverlayController
import com.example.overlay.UnifiedOverlaySource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

class TtsPlaybackService : Service() {

    /*
     * ============================================================================
     *  DO NOT REMOVE. HEADPHONE / BLUETOOTH MEDIA KEYS LIVE HERE.
     * ============================================================================
     *  The phone has ONE set of media keys. Android sends them to exactly ONE
     *  active MediaSession - the highest ranked one (playing > paused, then most
     *  recently updated). It does not send them to every session.
     *
     *  LexiVoice has TWO players (this TTS service and M4bPlaybackService), each
     *  with its own session. If both sessions are active at once, one of them
     *  silently stops receiving keys - usually this one - and the user presses
     *  play/pause on their earphones while speech keeps playing.
     *
     *  THIS HAS REGRESSED SEVERAL TIMES WHILE ADDING FEATURES.
     *
     *  Before changing anything here, check ALL of these:
     *   1. One key-down runs exactly ONE action. handleIntent() below already
     *      dispatches into the session callback; if the raw ACTION_MEDIA_BUTTON
     *      block then runs the same event, a single press pauses and immediately
     *      resumes, so the button looks dead. Keep the fallback for events the
     *      session path does not handle, but make sure only one of them acts.
     *      M4bPlaybackService calls handleIntent and nothing else - copy that.
     *   2. This session is activated (setActive(true)) when playback starts, and
     *      the other player's session is deactivated first
     *      (MediaSessionArbiter.acquire(...)).
     *   3. Playback state is published on every transition: PLAYING while
     *      speaking, PAUSED while paused. Never PLAYING while paused.
     *   4. The media callback still maps PLAY_PAUSE / NEXT / PREVIOUS / STOP to
     *      pausePlayback / resumePlayback / nextSentence / previousSentence /
     *      stopPlaybackAndService. With the utterance queue, these must also
     *      flush the queue (see section 4.3 of the implementation brief).
     *   5. setActive(false) on stop and on destroy.
     *   6. No new MediaSession is created anywhere for this app - previews, the
     *      overlay, the scratchpad and notifications all reuse this one.
     *
     *  Manual test after ANY change here: pair earphones, start TTS playback,
     *  press pause, play, next, previous on the earphones. If any key does
     *  nothing, this block was violated.
     * ============================================================================
     */

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var tts: TextToSpeech? = null
    private var activeEnginePackage: String = ""
    private var mediaSession: MediaSessionCompat? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sleepTimerJob: Job? = null
    private var sleepTimerMinutes: Int = 0

    private var currentUtteranceId: String = ""

    // ---- Media keys -------------------------------------------------------
    /**
     * Swallows the second copy of one physical press. A press can arrive twice: once
     * through handleIntent() into the session callback and once as a raw intent, and
     * some headsets send one click from two sources.
     */
    private val mediaKeyDebouncer = MediaKeyDebouncer()

    // ---- Gapless live queue (Feature B) -----------------------------------
    /** What the engine has accepted and not finished. See LiveUtteranceQueue. */
    private val liveQueue = LiveUtteranceQueue()

    /** Utterance id -> everything needed to paint it and to trace a callback back. */
    private val queuedRecords = HashMap<String, PreparedUtterance>()

    /**
     * Utterance id -> what to paint for it.
     *
     * Kept separately from [queuedRecords] because word paint must work with queueing
     * off as well: the two features are independent, and turning gapless off must not
     * turn word paint off with it.
     */
    private val paintRecords = HashMap<String, PaintSource>()

    /**
     * Bumped on every pause, seek, stop, chapter change and run reset. A callback that
     * arrives from an older generation is ignored, so a stopped queue cannot advance a
     * new one.
     */
    private var playbackGeneration: Int = 0

    /** Next sentence index to submit; never the audible sentence. */
    private var queueCursor: Int = 0

    /** Audible and resume positions move together on an explicit transport seek. */
    private val queuedResumePosition = QueuedResumePosition()

    /**
     * Set when playback parked on a chapter boundary because the sleep timer is
     * END_OF_CHAPTER, so the next Play continues into the next chapter instead of
     * replaying this chapter's last sentence.
     */
    private var pausedAtEndOfChapter: Boolean = false

    private var queueFillJob: Job? = null

    // ---- Live word paint (Feature A) --------------------------------------
    private var estimatorJob: Job? = null
    private var wordPaintGeneration: Int = 0
    private var wordPaintReceivedRange: Boolean = false
    private var lastWordPaint: WordPaintFrame? = null
    private var lastWordPaintAt: Long = 0L

    /**
     * Which timing path produced the paint in this playback run: "engine", "estimated",
     * or "" before either has painted. The on-device report needs to know whether the
     * engine's ranges or the estimator drove the highlight, and whether it changed. Logged
     * once per source per run, at most twice, never per word and never with any text.
     */
    private var loggedSessionActive: Boolean? = null

    private var loggedPaintSource: String = ""
    private var paintSourceLogCount: Int = 0

    /** Remembers where an unmappable chapter was last reported, so it is logged once. */
    private var unmappedLoggedBook: Long = -1L
    private var unmappedLoggedChapter: Int = -1

    /** Mirrors the preference so the TTS init callback can read it without suspending. */
    @Volatile private var disabledEngines: Set<String> = emptySet()

    // ---- Character voices -------------------------------------------------
    /** Sentence index -> speaker for the chapter on screen, loaded from the saved script. */
    private var cachedAssignments: Map<Int, SentenceSpeakerAssignment> = emptyMap()
    private var cachedCastBookId: Long = -1L
    private var cachedCastChapter: Int = -1
    private var cachedCastVersion: Long = -1L
    /** One initialised engine per package, so a character on another engine does not stall. */
    private var multiEnginePool: MultiEngineTtsPool? = null

    private var lastProgressWriteAt = 0L

    /**
     * Which way we are walking the sentence list. Skipping a chunk with nothing
     * speakable in it has to continue in the same direction: going back onto a
     * lone "]" used to skip forward again, so "previous" appeared stuck.
     */
    private var skipDirectionBackward = false
    private var pendingSpeakAfterInit: Boolean = false
    private var pendingTestSpeakText: String? = null

    // ---- F10-E: idempotent teardown guard + detached final progress flush ----
    @Volatile private var isTearingDown: Boolean = false
    @Volatile private var stoppedCleanly: Boolean = false
    private val progressFlushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ---- F10-F: guarded, downsampled active-book notification cover art ----
    @Volatile private var showBookCoverInNotification: Boolean = true
    private var cachedCoverBookId: Long = -1L
    private var cachedCoverPath: String = ""
    private var cachedCoverBitmap: Bitmap? = null
    private var coverLoadAttemptedBookId: Long = -1L
    private var coverLoadJob: Job? = null

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pausePlayback()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Unit
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LexiVoice::TtsWakeLock")

        mediaSession = MediaSessionCompat(this, "LexiVoiceTtsSession").apply {
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSessionCompat.Callback() {
                // These four lines are the whole diagnosis for a dead earphone button:
                // they say whether the press reached THIS player at all.
                // Direct transport commands: Android's system media controls — the lock
                // screen, the output switcher — name one player on purpose, so these act
                // here and are never handed to the audiobook. Hardware keys arrive in
                // onMediaButtonEvent() below and are routed.
                override fun onPlay() {
                    Log.i(MediaSessionArbiter.LOG_TAG, "tts: onPlay from a transport command")
                    resumePlayback()
                }

                override fun onPause() {
                    Log.i(MediaSessionArbiter.LOG_TAG, "tts: onPause from a transport command")
                    pausePlayback()
                }

                override fun onSkipToNext() = nextSentence()
                override fun onSkipToPrevious() = previousSentence()
                override fun onStop() {
                    Log.i(MediaSessionArbiter.LOG_TAG, "tts: onStop from a key")
                    teardownPlaybackAndService("session_onStop")
                }

                /**
                 * Handled here as well as in onStartCommand, because a headset button
                 * arrives by one of two routes depending on the OEM and on whether the
                 * session is the system's chosen media-button session. Consuming the
                 * key here covers the case where the session gets it and the
                 * transport-control callbacks above are skipped.
                 */
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    if (event != null) {
                        Log.i(
                            MediaSessionArbiter.LOG_TAG,
                            "tts: raw key code=${event.keyCode} action=${event.action} repeat=${event.repeatCount} eventTime=${event.eventTime}"
                        )
                    }
                    if (event != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        // Same debounce as the raw fallback: one physical press runs one
                        // action even when two sources deliver it. One mapping for both
                        // routes as well — dispatchMediaKey() is the only place a key
                        // becomes an action, so the session route and the raw route cannot
                        // drift apart.
                        if (mediaKeyDebouncer.shouldIgnore(event.keyCode)) return true
                        if (dispatchMediaKey(event)) return true
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            })
            // NOT active yet: a session that is active while another player is playing
            // splits the media keys and one player goes deaf (see the block comment at
            // the top of this class). Ownership is taken in
            // updateMediaSessionAndNotification() the moment this player starts.
            isActive = false
        }
        MediaSessionArbiter.register(MediaSessionArbiter.OWNER_TTS) { mediaSession }
        // No setMediaButtonReceiver() here, on purpose.
        //
        // It used to pass a combined action mask (PLAY_PAUSE | PLAY | PAUSE | NEXT |
        // PREVIOUS | STOP) to MediaButtonReceiver.buildMediaButtonPendingIntent(), which
        // takes ONE PlaybackStateCompat.ACTION_* value and turns it into a single key
        // event. A mask produced an unknown key code - and, worse, the helper always
        // aims its PendingIntent at the manifest MediaButtonReceiver, which cannot
        // resolve a handler service in this app and threw on every press. Correcting the
        // mask alone would not have helped: the PendingIntent would still target that
        // receiver.
        //
        // Buttons now take the ordinary route: Android hands the key to this session's
        // callback (onMediaButtonEvent, below) whenever the session is the active one,
        // which is the same path the audiobook player already uses successfully. A key
        // that arrives while neither session is active has no target and is dropped,
        // which is what "safely ignore" means here.

        serviceScope.launch {
            val prefsRepo = (application as LexiVoiceApplication).preferencesRepository
            showBookCoverInNotification = prefsRepo.showBookCoverInTtsNotification.first()
            val prefs = prefsRepo.ttsSettings.first()
            TtsStateHolder.updateState {
                it.copy(
                    speechRate = prefs.speechRate,
                    pitch = prefs.pitch,
                    selectedEnginePackage = prefs.enginePackage,
                    selectedVoiceName = prefs.voiceName,
                    selectedLocaleTag = prefs.localeTag,
                    // Read back, not just written. Without this the switch came up off on
                    // every cold start and the sheet disagreed with what playback did.
                    multiVoiceEnabled = prefs.multiVoiceEnabled,
                    disabledEngines = prefs.disabledEngines
                )
            }
            disabledEngines = prefs.disabledEngines
            if (!isTearingDown) {
                initTts(prefs.enginePackage.ifBlank { null })
            }
        }
        serviceScope.launch {
            val prefsRepo = (application as LexiVoiceApplication).preferencesRepository
            prefsRepo.showBookCoverInTtsNotification.collect { enabled ->
                val changed = showBookCoverInNotification != enabled
                showBookCoverInNotification = enabled
                if (!enabled) {
                    clearCoverArtCache()
                }
                if (changed && !isTearingDown && TtsStateHolder.state.value.isActive) {
                    updateMediaSessionAndNotification()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
            // Exactly one handler per key-down.
            //
            // handleIntent() dispatches synchronously into the session callback and
            // returns nothing, so the session cannot say whether it took the event. The
            // rule is therefore: let the session have it when the session is active, and
            // use the raw block only when it is not. Running both was a single press
            // pausing and immediately resuming, which reads as a dead button while
            // speech carries on.
            //
            // Wrapped because handleIntent() is a library call that has thrown from
            // inside a broadcast before (the media-button receiver path). A key that
            // cannot be routed must leave the app running, not take it down.
            @Suppress("DEPRECATION")
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            val sessionOwnsKeys = mediaSession?.isActive == true
            runCatching { MediaButtonReceiver.handleIntent(mediaSession, intent) }
                .onFailure { Log.w(TAG, "media key could not be handed to the session", it) }
            if (!sessionOwnsKeys &&
                event != null &&
                event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0 &&
                !mediaKeyDebouncer.shouldIgnore(event.keyCode)
            ) {
                dispatchMediaKey(event)
            }
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_INIT_ENGINES -> {
                if (!isTearingDown && tts == null) {
                    initTts(TtsStateHolder.state.value.selectedEnginePackage.ifBlank { null })
                }
            }
            ACTION_PLAY_BOOK -> {
                isTearingDown = false
                stoppedCleanly = false
                val sentenceIdx = intent.getIntExtra(EXTRA_SENTENCE_INDEX, 0)
                startForegroundWithNotification()
                playFromSentence(sentenceIdx, TtsSourceType.BOOK)
            }
            ACTION_PLAY_SCRATCHPAD -> {
                isTearingDown = false
                stoppedCleanly = false
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Paste & Speak"
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                val sentenceIdx = intent.getIntExtra(EXTRA_SENTENCE_INDEX, 0)
                val parsed = EpubParser.parsePlainTextToChapter(title, text)
                TtsStateHolder.setSessionContent(
                    TtsSessionContent(
                        bookId = -1L,
                        bookTitle = title,
                        bookAuthor = "Quick Text",
                        fileKey = "",
                        isDirectPath = false,
                        chapters = emptyList(),
                        currentChapterIndex = 0,
                        paragraphs = parsed.paragraphs,
                        sentences = parsed.sentences
                    )
                )
                clearCoverArtCache()
                startForegroundWithNotification()
                playFromSentence(sentenceIdx, TtsSourceType.SCRATCHPAD)
            }
            ACTION_TOGGLE_PLAY_PAUSE -> {
                val st = TtsStateHolder.state.value
                if (!TtsTeardownPolicy.canHandleTransportAction(st.isActive, st.isPlaying, isTearingDown, stoppedCleanly)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                if (st.isPlaying) pausePlayback() else resumePlayback()
                if (!TtsStateHolder.state.value.isActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                }
            }
            ACTION_PAUSE -> {
                if (TtsStateHolder.state.value.isPlaying) pausePlayback()
            }
            ACTION_RESUME -> {
                val st = TtsStateHolder.state.value
                if (!TtsTeardownPolicy.canHandleTransportAction(st.isActive, st.isPlaying, isTearingDown, stoppedCleanly)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                resumePlayback()
                if (!TtsStateHolder.state.value.isActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                }
            }
            ACTION_NEXT_SENTENCE -> {
                val st = TtsStateHolder.state.value
                if (!TtsTeardownPolicy.canHandleTransportAction(st.isActive, st.isPlaying, isTearingDown, stoppedCleanly)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                nextSentence()
                if (!TtsStateHolder.state.value.isActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                }
            }
            ACTION_PREV_SENTENCE -> {
                val st = TtsStateHolder.state.value
                if (!TtsTeardownPolicy.canHandleTransportAction(st.isActive, st.isPlaying, isTearingDown, stoppedCleanly)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                previousSentence()
                if (!TtsStateHolder.state.value.isActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                }
            }
            ACTION_NEXT_CHAPTER -> {
                val st = TtsStateHolder.state.value
                if (!TtsTeardownPolicy.canHandleTransportAction(st.isActive, st.isPlaying, isTearingDown, stoppedCleanly)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                jumpChapter(delta = 1)
                if (!TtsStateHolder.state.value.isActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                }
            }
            ACTION_PREV_CHAPTER -> {
                val st = TtsStateHolder.state.value
                if (!TtsTeardownPolicy.canHandleTransportAction(st.isActive, st.isPlaying, isTearingDown, stoppedCleanly)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                jumpChapter(delta = -1)
                if (!TtsStateHolder.state.value.isActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    cancelTtsNotification()
                }
            }
            ACTION_SET_RATE -> {
                val rate = intent.getFloatExtra(EXTRA_FLOAT, 1.0f).coerceIn(0.5f, 3.0f)
                TtsStateHolder.updateState { it.copy(speechRate = rate) }
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
                    // Never reconfigure an engine that still holds queued utterances.
                    invalidateQueueForSeek()
                }
                tts?.setSpeechRate(rate)
                if (TtsStateHolder.state.value.isPlaying) speakCurrentSentence()
            }
            ACTION_SET_PITCH -> {
                val pitch = intent.getFloatExtra(EXTRA_FLOAT, 1.0f).coerceIn(0.5f, 2.0f)
                TtsStateHolder.updateState { it.copy(pitch = pitch) }
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
                    invalidateQueueForSeek()
                }
                tts?.setPitch(pitch)
                if (TtsStateHolder.state.value.isPlaying) speakCurrentSentence()
            }
            ACTION_SET_ENGINE -> {
                val pkg = intent.getStringExtra(EXTRA_STRING).orEmpty()
                TtsStateHolder.updateState {
                    it.copy(
                        selectedEnginePackage = pkg,
                        selectedVoiceName = "",
                        selectedLocaleTag = "",
                        isEngineReady = false
                    )
                }
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) invalidateQueueForSeek()
                initTts(pkg.ifBlank { null })
            }
            ACTION_SET_LANGUAGE -> {
                val localeTag = intent.getStringExtra(EXTRA_LOCALE).orEmpty()
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) invalidateQueueForSeek()
                applyLanguageSelection(localeTag)
                if (TtsStateHolder.state.value.isPlaying) speakCurrentSentence()
            }
            ACTION_SET_VOICE -> {
                val voiceName = intent.getStringExtra(EXTRA_STRING).orEmpty()
                val localeTag = intent.getStringExtra(EXTRA_LOCALE).orEmpty()
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) invalidateQueueForSeek()
                applyVoiceSelection(voiceName, localeTag)
                if (TtsStateHolder.state.value.isPlaying) speakCurrentSentence()
            }
            ACTION_RELOAD_ENGINES -> {
                serviceScope.launch {
                    val prefs = (application as LexiVoiceApplication)
                        .preferencesRepository.ttsSettings.first()
                    disabledEngines = prefs.disabledEngines
                    val currentEngine = tts
                    val currentState = TtsStateHolder.state.value
                    val resolvedDefaultPkg = if (currentEngine != null) {
                        runCatching { currentEngine.defaultEngine.orEmpty() }.getOrDefault("")
                    } else {
                        ""
                    }
                    val needsReinit = shouldReinitTtsOnEngineListReload(
                        hasInitializedEngine = currentEngine != null,
                        isEngineReady = currentState.isEngineReady,
                        selectedEnginePackage = currentState.selectedEnginePackage,
                        activeEnginePackage = activeEnginePackage,
                        resolvedDefaultEnginePackage = resolvedDefaultPkg,
                        disabledEngines = prefs.disabledEngines
                    )
                    val refreshedOptions = if (currentEngine != null) {
                        runCatching {
                            currentEngine.engines.map {
                                TtsEngineOption(it.name, it.label, isEnabled = it.name !in prefs.disabledEngines)
                            }
                        }.getOrDefault(
                            currentState.availableEngines.map {
                                it.copy(isEnabled = it.packageName !in prefs.disabledEngines)
                            }
                        )
                    } else {
                        currentState.availableEngines.map {
                            it.copy(isEnabled = it.packageName !in prefs.disabledEngines)
                        }
                    }
                    TtsStateHolder.updateState {
                        it.copy(
                            disabledEngines = prefs.disabledEngines,
                            availableEngines = refreshedOptions
                        )
                    }
                    if (needsReinit) {
                        initTts(currentState.selectedEnginePackage.ifBlank { null })
                    } else {
                        val runningPkg = activeEnginePackage.ifBlank { resolvedDefaultPkg }
                        val enabledEngines = refreshedOptions.filter { it.isEnabled }
                        val catalog = runCatching {
                            pool().discoverAllEnginesAndVoices(
                                primaryEngine = currentEngine,
                                primaryPackage = runningPkg,
                                installedEngines = enabledEngines
                            )
                        }.getOrNull()
                        if (catalog != null) {
                            TtsStateHolder.updateState { cur ->
                                cur.copy(
                                    allMultiEngineVoices = catalog.voices,
                                    multiEngineCatalogs = catalog.engines
                                )
                            }
                        }
                    }
                }
            }
            ACTION_SET_MULTI_VOICE -> {
                val enabled = intent.getBooleanExtra(EXTRA_BOOL, false)
                val app = application as? LexiVoiceApplication
                // Persisted, so the switch survives a restart and the export screen reads
                // the same value playback does.
                app?.let { host ->
                    serviceScope.launch {
                        runCatching {
                            host.preferencesRepository.updateTtsSettings { s ->
                                s.copy(multiVoiceEnabled = enabled)
                            }
                        }
                    }
                }
                TtsStateHolder.updateState {
                    it.copy(
                        multiVoiceEnabled = enabled,
                        multiVoiceErrorMessage = "",
                        // Leaving the mode clears the speaker chip, so the bar cannot keep
                        // showing a character nobody is voicing any more.
                        activeSpeakerName = if (enabled) it.activeSpeakerName else "",
                        activeSpeakerVoiceLabel = if (enabled) it.activeSpeakerVoiceLabel else ""
                    )
                }
                if (enabled) {
                    cachedCastBookId = -1L
                    cachedCastChapter = -1
                    cachedCastVersion = -1L
                    cachedAssignments = emptyMap()
                    cachedCast = emptyList()
                }
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) invalidateQueueForSeek()
                if (TtsStateHolder.state.value.isPlaying) speakCurrentSentence()
            }
            ACTION_TEST_CHARACTER_VOICE -> {
                val enginePkg = intent.getStringExtra(EXTRA_ENGINE_LOCAL).orEmpty()
                val voiceName = intent.getStringExtra(EXTRA_VOICE_LOCAL).orEmpty()
                val localeTag = intent.getStringExtra(EXTRA_LOCALE).orEmpty()
                val pitchOffset = intent.getFloatExtra(EXTRA_FLOAT, 1.0f)
                val rateOffset = intent.getFloatExtra(EXTRA_RATE_OFFSET, 1.0f)
                serviceScope.launch { auditionCharacterVoice(enginePkg, voiceName, localeTag, pitchOffset, rateOffset) }
            }
            ACTION_REANALYZE_CHAPTER_CAST -> {
                serviceScope.launch { reanalyzeActiveChapterCast() }
            }
            ACTION_RELOAD_CAST -> {
                cachedCastBookId = -1L
                cachedCastChapter = -1
                cachedCastVersion = -1L
                cachedAssignments = emptyMap()
                cachedCast = emptyList()
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) invalidateQueueForSeek()
                if (TtsStateHolder.state.value.isPlaying) speakCurrentSentence()
            }
            ACTION_SET_SLEEP_TIMER -> {
                val modeName = intent.getStringExtra(EXTRA_STRING) ?: SleepTimerMode.OFF.name
                val minutes = intent.getIntExtra(EXTRA_INT, 0)
                val mode = runCatching { SleepTimerMode.valueOf(modeName) }.getOrDefault(SleepTimerMode.OFF)
                configureSleepTimer(mode, minutes)
            }
            ACTION_SET_FLOATING_POPUP -> {
                val visible = intent.getBooleanExtra(EXTRA_BOOL, true)
                FloatingOverlayController.setVisible(this, visible)
            }
            ACTION_TEMP_HIDE_FLOATING -> {
                val hidden = intent.getBooleanExtra(EXTRA_BOOL, true)
                FloatingOverlayController.setTemporarilyHidden(hidden)
            }
            ACTION_TEST_SPEAK -> {
                val sampleText = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                if (sampleText.isNotBlank()) {
                    speakPronunciationTest(sampleText)
                }
            }
            ACTION_STOP -> teardownPlaybackAndService("action_stop")
            ACTION_DISMISS_PAUSED -> {
                if (TtsTeardownPolicy.shouldTeardownOnDismissPaused(TtsStateHolder.state.value.isPlaying)) {
                    teardownPlaybackAndService("notification_dismissed")
                }
            }
        }

        return START_NOT_STICKY
    }

    /**
     * Runs one hardware media key. The only mapping in the app: the session callback's
     * onMediaButtonEvent and the raw fallback both land here, so a key means the same thing
     * whichever route delivered it.
     *
     * The transport keys are routed rather than obeyed — see [MediaKeyRouting] — because a
     * press can arrive at the player that is not the one speaking. Returns false for a key
     * this player does not handle.
     */
    private fun dispatchMediaKey(event: KeyEvent): Boolean {
        val selfPlaying = TtsStateHolder.state.value.isPlaying
        val otherPlaying = M4bPlayerStateHolder.state.value.isPlaying
        val selfIsCurrent = holdsMediaKeys()
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK ->
                // Toggle is pause or resume, never a sentence jump: the reader's position
                // is where the user left it.
                applyRoute(
                    MediaKeyRouting.onToggle(selfPlaying, otherPlaying, selfIsCurrent),
                    pauseLocally = selfPlaying
                ) {
                    // The resolved command, never a toggle: the audiobook decides a toggle
                    // from ExoPlayer, which reports not-playing while it buffers, so a
                    // forwarded toggle could come back as Play.
                    when (MediaKeyRouting.forwardedToggle(otherPlaying)) {
                        ForwardedCommand.PAUSE ->
                            M4bPlaybackService.sendAction(this, M4bPlaybackService.ACTION_PAUSE)
                        ForwardedCommand.RESUME ->
                            M4bPlaybackService.sendAction(this, M4bPlaybackService.ACTION_RESUME)
                    }
                }
            KeyEvent.KEYCODE_MEDIA_PLAY ->
                applyRoute(
                    MediaKeyRouting.onPlay(selfPlaying, otherPlaying, selfIsCurrent),
                    pauseLocally = false
                ) { M4bPlaybackService.sendAction(this, M4bPlaybackService.ACTION_RESUME) }
            KeyEvent.KEYCODE_MEDIA_PAUSE ->
                applyRoute(
                    MediaKeyRouting.onPause(selfPlaying, otherPlaying),
                    pauseLocally = true
                ) { M4bPlaybackService.sendAction(this, M4bPlaybackService.ACTION_PAUSE) }
            KeyEvent.KEYCODE_MEDIA_NEXT -> nextSentence()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> previousSentence()
            KeyEvent.KEYCODE_MEDIA_STOP -> stopPlaybackAndService()
            else -> return false
        }
        return true
    }

    /**
     * True while this player is the one Android will deliver a press to. Nothing playing on
     * either side and nobody owning the keys counts as "mine": the press that arrives is as
     * good as any other.
     */
    private fun holdsMediaKeys(): Boolean {
        val owner = MediaSessionArbiter.currentOwner()
        return owner.isEmpty() || owner == MediaSessionArbiter.OWNER_TTS
    }

    /**
     * One routed press. [pauseLocally] says what this key means when it belongs to this
     * player: the toggle pauses only while this player is the one speaking. [forward] sends
     * the same press to the audiobook as an explicit command — never as a key event, so it
     * runs once and cannot bounce back.
     */
    private fun applyRoute(route: PressRoute, pauseLocally: Boolean, forward: () -> Unit) {
        when (route) {
            PressRoute.HANDLE_LOCAL -> if (pauseLocally) pausePlayback() else resumePlayback()
            PressRoute.FORWARD -> {
                Log.i(
                    MediaSessionArbiter.LOG_TAG,
                    "tts: press reached the wrong player — handing it to the audiobook"
                )
                forward()
            }
            PressRoute.IGNORE ->
                Log.i(MediaSessionArbiter.LOG_TAG, "tts: press changes nothing")
        }
    }

    private fun initTts(enginePackage: String?) {
        tts?.stop()
        tts?.shutdown()

        // A disabled engine never narrates, so an engine the reader switched off is
        // resolved to the system default (or the first enabled engine) *before* the
        // instance is created. The requested package stays in the state untouched, so
        // switching that engine back on restores the reader's own choice.
        val requested = enginePackage.orEmpty()
        val requestedIsDisabled = requested.isNotBlank() && requested in disabledEngines
        activeEnginePackage = if (requestedIsDisabled) "" else requested

        val listener = TextToSpeech.OnInitListener { status ->
            if (isTearingDown) return@OnInitListener
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@OnInitListener
                val disabled = disabledEngines
                // Every installed engine is published, carrying its own on/off flag.
                // Filtering the list here is what made a switched-off engine vanish from
                // Settings — the one screen where the switch has to stay reachable — so
                // the filter now happens at the voice-selection consumers instead.
                val allEngines = runCatching {
                    engine.engines.map {
                        TtsEngineOption(it.name, it.label, isEnabled = it.name !in disabled)
                    }
                }.getOrDefault(emptyList())
                val enabledEngines = allEngines.filter { it.isEnabled }

                val resolvedPkg = activeEnginePackage.ifBlank {
                    engine.defaultEngine.orEmpty()
                }

                val voices = runCatching {
                    engine.voices.orEmpty()
                        .sortedWith(compareBy({ it.locale.displayName }, { it.name }))
                        .map { v ->
                            TtsVoiceOption(
                                name = v.name,
                                localeTag = v.locale.toLanguageTag(),
                                displayLocale = v.locale.displayName,
                                isNetworkRequired = v.isNetworkConnectionRequired
                            )
                        }
                }.getOrDefault(emptyList())

                val languages = buildLanguageOptions(engine, voices)

                val st = TtsStateHolder.state.value
                val defaultTag = Locale.getDefault().toLanguageTag()
                val resolvedLocaleTag = st.selectedLocaleTag.takeIf { tag ->
                    tag.isNotBlank() && languages.any { it.localeTag.equals(tag, ignoreCase = true) }
                } ?: languages.firstOrNull { it.localeTag.equals(defaultTag, ignoreCase = true) }?.localeTag
                    ?: languages.firstOrNull { it.localeTag.startsWith("en", ignoreCase = true) }?.localeTag
                    ?: languages.firstOrNull()?.localeTag
                    ?: defaultTag

                engine.setSpeechRate(st.speechRate)
                engine.setPitch(st.pitch)

                if (st.selectedVoiceName.isNotBlank() && voices.any { it.name == st.selectedVoiceName }) {
                    applyVoiceOnEngine(engine, st.selectedVoiceName, resolvedLocaleTag)
                } else if (resolvedLocaleTag.isNotBlank()) {
                    engine.language = Locale.forLanguageTag(resolvedLocaleTag)
                }

                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    /**
                     * The only place the audible sentence is known for certain.
                     *
                     * With a queue, submitting an utterance says nothing about what is
                     * being spoken: four are in the engine and the first may still be
                     * waiting behind the previous one. So progress, the reader highlight
                     * and the word paint all move here, on the real start.
                     */
                    override fun onStart(utteranceId: String?) {
                        val id = utteranceId ?: return
                        if (TtsFeatureFlags.gaplessQueueEnabled(this@TtsPlaybackService)) {
                            serviceScope.launch { onQueuedUtteranceStarted(id) }
                            return
                        }
                        // Queue off, word paint on: the sentence starts here too.
                        if (!TtsFeatureFlags.wordPaintEnabled(this@TtsPlaybackService)) return
                        if (id != currentUtteranceId) return
                        val paint = paintRecords[id] ?: return
                        serviceScope.launch { beginWordPaintFor(paint) }
                    }

                    override fun onDone(utteranceId: String?) {
                        val id = utteranceId ?: return
                        if (TtsFeatureFlags.gaplessQueueEnabled(this@TtsPlaybackService)) {
                            serviceScope.launch { onQueuedUtteranceDone(id) }
                            return
                        }
                        if (id == currentUtteranceId) {
                            serviceScope.launch { handleSentenceFinished() }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        val id = utteranceId ?: return
                        if (TtsFeatureFlags.gaplessQueueEnabled(this@TtsPlaybackService)) {
                            serviceScope.launch { onQueuedUtteranceFailed(id) }
                            return
                        }
                        if (id == currentUtteranceId) {
                            reportTtsFailure(
                                "The speech engine stopped without producing audio.",
                                missingVoiceData = false
                            )
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        val failedId = utteranceId ?: return
                        if (TtsFeatureFlags.gaplessQueueEnabled(this@TtsPlaybackService)) {
                            serviceScope.launch { onQueuedUtteranceFailed(failedId) }
                            return
                        }
                        if (failedId != currentUtteranceId) return
                        val message = when (errorCode) {
                            TextToSpeech.ERROR_SYNTHESIS ->
                                "The speech engine could not synthesise this text (error $errorCode)."
                            TextToSpeech.ERROR_INVALID_REQUEST ->
                                "The speech request was rejected by the engine (error $errorCode)."
                            TextToSpeech.ERROR_OUTPUT ->
                                "The speech engine could not write its audio output (error $errorCode)."
                            else ->
                                "The speech engine reported an error (code $errorCode)."
                        }
                        reportTtsFailure(message, missingVoiceData = false)
                    }

                    /**
                     * Called on a binder thread, with offsets into the string the engine
                     * was given. Nothing here touches the WebView: the range is posted to
                     * the main thread and mapped through the utterance's spoken->screen
                     * map first.
                     */
                    override fun onRangeStart(
                        utteranceId: String?,
                        start: Int,
                        end: Int,
                        frame: Int
                    ) {
                        val id = utteranceId ?: return
                        if (!TtsFeatureFlags.wordPaintEnabled(this@TtsPlaybackService)) return
                        serviceScope.launch { onEngineRangeStart(id, start, end) }
                    }
                })

                TtsStateHolder.updateState {
                    it.copy(
                        isEngineReady = true,
                        // The reader's own choice stays in the state even while it is
                        // switched off, so flipping the switch back on restores that engine
                        // instead of silently leaving the book on the system default.
                        selectedEnginePackage = if (requested.isNotBlank()) requested else resolvedPkg,
                        selectedLocaleTag = resolvedLocaleTag,
                        availableEngines = allEngines,
                        availableLanguages = languages,
                        availableVoices = voices,
                        statusMessage = ""
                    )
                }

                // Every voice on every enabled engine, for the cast picker and for
                // automatic assignment. Network voices are kept and labelled rather than
                // dropped, so an engine that only offers online voices still appears.
                serviceScope.launch {
                    val pool = pool()
                    val catalog = runCatching {
                        pool.discoverAllEnginesAndVoices(
                            primaryEngine = engine,
                            primaryPackage = resolvedPkg,
                            installedEngines = enabledEngines
                        )
                    }.getOrNull()
                    if (catalog != null) {
                        TtsStateHolder.updateState {
                            it.copy(
                                allMultiEngineVoices = catalog.voices,
                                multiEngineCatalogs = catalog.engines
                            )
                        }
                    }
                }

                if (pendingSpeakAfterInit || TtsStateHolder.state.value.isPlaying) {
                    pendingSpeakAfterInit = false
                    speakCurrentSentence()
                } else {
                    pendingTestSpeakText?.let { sample ->
                        pendingTestSpeakText = null
                        speakPronunciationTest(sample)
                    }
                }
            } else {
                TtsStateHolder.updateState {
                    it.copy(
                        isEngineReady = false,
                        isPlaying = false,
                        statusMessage = "TTS engine failed to initialize"
                    )
                }
            }
        }

        tts = if (activeEnginePackage.isNotBlank()) {
            TextToSpeech(applicationContext, listener, activeEnginePackage)
        } else {
            TextToSpeech(applicationContext, listener)
        }
    }

    private fun buildLanguageOptions(
        engine: TextToSpeech,
        voices: List<TtsVoiceOption>
    ): List<TtsLanguageOption> {
        val voiceCountByTag = voices.groupingBy { it.localeTag }.eachCount()
        val localeMap = linkedMapOf<String, Locale>()

        voices.forEach { v ->
            if (v.localeTag.isNotBlank()) {
                localeMap.putIfAbsent(v.localeTag, Locale.forLanguageTag(v.localeTag))
            }
        }
        runCatching { engine.availableLanguages }.getOrNull()?.forEach { loc ->
            val tag = loc.toLanguageTag()
            if (tag.isNotBlank() && tag != "und") {
                localeMap.putIfAbsent(tag, loc)
            }
        }

        val defaultLocale = Locale.getDefault()
        val defaultTag = defaultLocale.toLanguageTag()

        return localeMap.entries.map { (tag, loc) ->
            TtsLanguageOption(
                localeTag = tag,
                displayName = loc.displayName.ifBlank { tag },
                voiceCount = voiceCountByTag[tag] ?: 0
            )
        }.sortedWith(
            compareBy<TtsLanguageOption>(
                { !(it.localeTag.equals(defaultTag, ignoreCase = true)) },
                { !(it.localeTag.startsWith("en", ignoreCase = true)) },
                { it.displayName.lowercase(Locale.ROOT) }
            )
        )
    }

    private fun applyLanguageSelection(localeTag: String) {
        val st = TtsStateHolder.state.value
        val matchingVoice = st.availableVoices.firstOrNull {
            it.localeTag.equals(localeTag, ignoreCase = true)
        }
        TtsStateHolder.updateState {
            it.copy(
                selectedLocaleTag = localeTag,
                selectedVoiceName = matchingVoice?.name.orEmpty()
            )
        }
        tts?.let { engine ->
            if (matchingVoice != null) {
                applyVoiceOnEngine(engine, matchingVoice.name, localeTag)
            } else if (localeTag.isNotBlank()) {
                engine.language = Locale.forLanguageTag(localeTag)
            }
        }
    }

    private fun applyVoiceSelection(voiceName: String, localeTag: String) {
        TtsStateHolder.updateState {
            it.copy(
                selectedVoiceName = voiceName,
                selectedLocaleTag = localeTag.ifBlank { it.selectedLocaleTag }
            )
        }
        tts?.let { applyVoiceOnEngine(it, voiceName, localeTag) }
    }

    private fun applyVoiceOnEngine(engine: TextToSpeech, voiceName: String, localeTag: String) {
        val match = runCatching {
            engine.voices?.firstOrNull { it.name == voiceName }
        }.getOrNull()
        if (match != null) {
            engine.voice = match
        } else if (localeTag.isNotBlank()) {
            engine.language = Locale.forLanguageTag(localeTag)
        }
    }

    private fun playFromSentence(sentenceIndex: Int, sourceType: TtsSourceType) {
        // An explicit start outranks a parked chapter boundary.
        pausedAtEndOfChapter = false
        skipDirectionBackward = false
        val session = TtsStateHolder.sessionContent ?: return
        if (session.sentences.isEmpty()) return

        val clampedIdx = sentenceIndex.coerceIn(0, session.sentences.lastIndex)
        queuedResumePosition.reposition(clampedIdx)
        val sentence = session.sentences[clampedIdx]
        val paragraphText = session.paragraphs.getOrNull(sentence.paragraphIndex)?.text ?: sentence.text
        val chapterTitle = session.chapters.getOrNull(session.currentChapterIndex)?.title
            ?: session.bookTitle

        // Playback has begun: start the bubble if the user asked for it and Android
        // allows it. Doing this here rather than in the UI means every entry point that
        // starts reading — reader, popup, media button — behaves the same (9.2, bug 3).
        FloatingOverlayController.onPlaybackStarted(this)
        TtsStateHolder.updateState {
            it.copy(
                isActive = true,
                isPlaying = true,
                sourceType = sourceType,
                bookId = session.bookId,
                bookTitle = session.bookTitle,
                bookAuthor = session.bookAuthor,
                fileKey = session.fileKey,
                isDirectPath = session.isDirectPath,
                chapterIndex = session.currentChapterIndex,
                chapterCount = session.chapters.size.coerceAtLeast(1),
                chapterTitle = chapterTitle,
                sentenceIndex = clampedIdx,
                totalSentencesInChapter = session.sentences.size,
                currentParagraphIndex = sentence.paragraphIndex,
                currentParagraphText = paragraphText,
                currentSentenceText = sentence.text
            )
        }

        FloatingOverlayController.markActiveSource(UnifiedOverlaySource.TTS)
        if (M4bPlayerStateHolder.state.value.isPlaying) {
            // An explicit pause, not a toggle. The reader is taking over, and a toggle sent
            // to a player whose published state lags would start the audiobook instead of
            // stopping it.
            M4bPlaybackService.sendAction(this, M4bPlaybackService.ACTION_PAUSE)
        }
        requestAudioFocusAndWakeLock()
        if (TtsStateHolder.state.value.isEngineReady) {
            speakCurrentSentence()
        } else {
            pendingSpeakAfterInit = true
        }
        updateMediaSessionAndNotification()
    }

    /**
     * Surfaces a speech failure to the UI instead of failing silently.
     *
     * Resets isPlaying so the transport controls do not claim playback that is
     * not happening, and records whether the cause is missing voice data so the
     * UI can offer the install action.
     */
    private fun reportTtsFailure(message: String, missingVoiceData: Boolean) {
        Log.w(TAG, "TTS failure: $message")
        TtsStateHolder.updateState {
            it.copy(
                isPlaying = false,
                ttsErrorMessage = message,
                missingVoiceData = missingVoiceData
            )
        }
        updateMediaSessionAndNotification()
    }

    /**
     * Entry point every caller uses. Chooses the queue or the single-utterance path.
     *
     * With the flag off this is byte-for-byte the old behaviour: one sentence, one
     * QUEUE_FLUSH, and the next sentence starts on onDone.
     */
    private fun speakCurrentSentence() {
        if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
            startQueuedPlaybackFrom(TtsStateHolder.state.value.sentenceIndex)
            return
        }
        speakCurrentSentenceLegacy()
    }

    private fun speakCurrentSentenceLegacy() {
        val session = TtsStateHolder.sessionContent ?: return
        val st = TtsStateHolder.state.value
        // Re-arm a persistent sleep timer after a timer-triggered pause.
        if (st.sleepTimerMode == SleepTimerMode.MINUTES &&
            sleepTimerMinutes > 0 &&
            sleepTimerJob?.isActive != true
        ) {
            startSleepCountdown(sleepTimerMinutes * 60_000L)
        }
        val sentence = session.sentences.getOrNull(st.sentenceIndex) ?: return
        val paragraphText = session.paragraphs.getOrNull(sentence.paragraphIndex)?.text ?: sentence.text

        // Only on the transition into playing: this path runs once per sentence, and
        // calling the controller each time started the overlay service over and over,
        // which is what flickered a surface in the reader once a sentence (Phase 12,
        // bug 2). Resume-after-stop still counts as a transition, so it still fires.
        val wasPlaying = TtsStateHolder.state.value.isPlaying
        TtsStateHolder.updateState {
            it.copy(
                isPlaying = true,
                isActive = true,
                currentParagraphIndex = sentence.paragraphIndex,
                currentParagraphText = paragraphText,
                currentSentenceText = sentence.text
            )
        }
        if (!wasPlaying) FloatingOverlayController.onPlaybackStarted(this)

        persistBookProgress(st.bookId, session.currentChapterIndex, st.sentenceIndex, session.chapters.size)

        val engine = tts
        if (engine == null || !st.isEngineReady) {
            pendingSpeakAfterInit = true
            return
        }

        val bookIdForRules = session.bookId.takeIf { st.sourceType == TtsSourceType.BOOK && it > 0L }
        serviceScope.launch {
            val app = application as? LexiVoiceApplication
            val rules = withContext(Dispatchers.IO) {
                app?.pronunciationRepository?.getEnabledRulesForPlayback(bookIdForRules).orEmpty()
            }
            val latestState = TtsStateHolder.state.value
            if (!latestState.isPlaying || latestState.sentenceIndex != st.sentenceIndex) return@launch
            // The spoken string and its map to the screen come from one pass, so word
            // paint keeps working with queueing turned off. With the map disabled this
            // produces exactly the bytes the old two-step path produced: rules, then
            // brackets and whitespace.
            val spoken = SpokenTextBuilder.build(
                display = sentence.text,
                rules = PronunciationProcessor.mappingRulesFor(rules, bookIdForRules),
                buildMap = TtsFeatureFlags.wordPaintEnabled(this@TtsPlaybackService)
            )
            val speakableText = spoken.text
            if (!spoken.mapped && speakableText.isNotEmpty()) logUnmappedOnce(session)

            // A chunk with no speakable character in it -- "...", a divider line, or
            // whatever a rule just emptied -- is rendered by the engine as a stray
            // vowel or click, not silence.
            if (speakableText.none { it.isLetterOrDigit() }) {
                if (skipDirectionBackward) previousSentence() else nextSentence()
                return@launch
            }
            // Something is actually being spoken, so the next automatic skip starts
            // from a clean slate.
            skipDirectionBackward = false

            if (TtsFeatureFlags.wordPaintEnabled(this@TtsPlaybackService)) {
                paintRecords[currentUtteranceId] = PaintSource(
                    sentenceIndex = st.sentenceIndex,
                    displayText = sentence.text,
                    spoken = spoken,
                    rate = latestState.speechRate
                )
            }

            // ---- Character voices -----------------------------------------
            // Only for an imported book, and only when the switch is on. Everything below
            // resolves a speaker, then speaks through that character's own engine, voice,
            // language, pitch and rate. A chapter with no saved script keeps the narrator.
            if (latestState.multiVoiceEnabled &&
                latestState.sourceType == TtsSourceType.BOOK &&
                session.bookId > 0L
            ) {
                if (!ensureChapterCastLoaded(session)) return@launch
                val post = TtsStateHolder.state.value
                if (!post.isPlaying || post.sentenceIndex != st.sentenceIndex) return@launch

                val assignment = cachedAssignments[sentence.globalIndex]
                val speaker = resolveCharacterForAssignment(assignment)
                val speakerName = speaker?.canonicalName ?: CharacterVoiceCatalog.NARRATOR_NAME
                val voiceLabel = speaker?.localVoiceName?.ifBlank { post.selectedVoiceName }
                    ?.ifBlank { "Device voice" } ?: "Device voice"
                TtsStateHolder.updateState {
                    it.copy(
                        activeSpeakerName = speakerName,
                        activeSpeakerGender = speaker?.gender ?: CharacterVoiceCatalog.GENDER_NEUTRAL,
                        activeSpeakerColorHex = speaker?.colorHex
                            ?: CharacterVoiceCatalog.pickColorHex(0, isNarrator = true),
                        activeSpeakerVoiceLabel = voiceLabel,
                        multiVoiceErrorMessage = ""
                    )
                }
                updateMediaSessionAndNotification()

                val targetEngine = speaker?.localEnginePackage.orEmpty().ifBlank { post.selectedEnginePackage }
                val targetVoice = speaker?.localVoiceName.orEmpty().ifBlank { post.selectedVoiceName }
                val targetLocale = speaker?.localLocaleTag.orEmpty().ifBlank { post.selectedLocaleTag }
                val effectiveRate = (post.speechRate * (speaker?.rateOffset ?: 1f)).coerceIn(0.5f, 3.0f)
                val effectivePitch = (post.pitch * (speaker?.pitchOffset ?: 1f)).coerceIn(0.5f, 2.0f)

                currentUtteranceId = "utt_${UUID.randomUUID()}"
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                }

                // Same engine as the book's: speak on the service's own instance, so the
                // listener that advances the sentence is the one already attached. Routing
                // this through the pool attached a second listener to the same engine and
                // fired two advances per sentence.
                if (targetEngine.isBlank() || targetEngine == post.selectedEnginePackage) {
                    val voice = if (targetVoice.isNotBlank()) {
                        runCatching { engine.voices?.firstOrNull { it.name == targetVoice } }.getOrNull()
                    } else null
                    if (voice != null) {
                        runCatching { engine.voice = voice }
                    } else if (targetLocale.isNotBlank()) {
                        runCatching { engine.language = Locale.forLanguageTag(targetLocale) }
                    }
                    engine.setSpeechRate(effectiveRate)
                    engine.setPitch(effectivePitch)
                    val ok = engine.speak(speakableText, TextToSpeech.QUEUE_FLUSH, params, currentUtteranceId) ==
                        TextToSpeech.SUCCESS
                    if (!ok) {
                        reportMultiVoiceFailure("This character's voice could not start. Narration is paused.")
                        pausePlayback()
                    }
                    updateMediaSessionAndNotification()
                    return@launch
                }

                // A different engine: the pool speaks and its completion callback advances
                // the sentence. If it cannot start, say so rather than quietly letting the
                // narrator's voice stand in — a character sounding like someone else is
                // harder to notice than silence.
                val spoke = pool().speak(
                    text = speakableText,
                    enginePackage = targetEngine,
                    voiceName = targetVoice,
                    localeTag = targetLocale,
                    speechRate = effectiveRate,
                    pitch = effectivePitch,
                    utteranceId = currentUtteranceId
                )
                if (!spoke) {
                    reportMultiVoiceFailure(
                        "The voice assigned to this character could not start. It may need its language data downloaded, or its engine may have been uninstalled. Narration is paused."
                    )
                    pausePlayback()
                }
                updateMediaSessionAndNotification()
                return@launch
            }

            // Pre-flight: on several engines a language with no installed voice
            // data produces silence and never fires onError, so the app would look
            // like it was playing. Check first and report clearly instead.
            val localeTag = latestState.selectedLocaleTag
            if (localeTag.isNotBlank()) {
                val availability = engine.isLanguageAvailable(Locale.forLanguageTag(localeTag))
                if (availability == TextToSpeech.LANG_MISSING_DATA ||
                    availability == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    reportTtsFailure(
                        "No voice data is installed for $localeTag. Install voice data to use text-to-speech.",
                        missingVoiceData = true
                    )
                    return@launch
                }
            }

            currentUtteranceId = "utt_${UUID.randomUUID()}"
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            engine.setSpeechRate(latestState.speechRate)
            engine.setPitch(latestState.pitch)
            engine.speak(speakableText, TextToSpeech.QUEUE_FLUSH, params, currentUtteranceId)
        }

        updateMediaSessionAndNotification()
    }

    private fun speakPronunciationTest(sampleText: String) {
        val engine = tts
        val st = TtsStateHolder.state.value
        if (engine == null || !st.isEngineReady) {
            pendingTestSpeakText = sampleText
            if (engine == null) {
                initTts(st.selectedEnginePackage.ifBlank { null })
            }
            return
        }
        if (st.isPlaying) {
            pausePlayback()
        }
        currentUtteranceId = "test_${UUID.randomUUID()}"
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        engine.setSpeechRate(st.speechRate)
        engine.setPitch(st.pitch)
        engine.speak(sampleText, TextToSpeech.QUEUE_FLUSH, params, currentUtteranceId)
    }

    /**
     * The pool, built once and always with its completion callbacks attached.
     *
     * Without them a line spoken through a second engine never reports back, so the sentence
     * never advances and narration stops dead at the first character who speaks on another
     * engine. The callbacks existed on the pool and were never passed.
     */
    private fun pool(): MultiEngineTtsPool =
        multiEnginePool ?: MultiEngineTtsPool(
            context = applicationContext,
            onUtteranceDone = { id ->
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
                    if (queuedRecords.containsKey(id)) {
                        serviceScope.launch { onQueuedUtteranceDone(id) }
                    }
                } else if (id == currentUtteranceId) {
                    serviceScope.launch { handleSentenceFinished() }
                }
            },
            onUtteranceError = { id, code ->
                if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
                    if (queuedRecords.containsKey(id)) {
                        serviceScope.launch { onQueuedUtteranceFailed(id) }
                    }
                } else if (id == currentUtteranceId) {
                    reportMultiVoiceFailure("The voice for this character failed to speak (error $code).")
                }
            },
            // A pooled engine owns its own queue, so its start is the only signal that
            // the character's line has actually begun.
            onUtteranceStarted = { id ->
                if (TtsFeatureFlags.gaplessQueueEnabled(this) && queuedRecords.containsKey(id)) {
                    serviceScope.launch { onQueuedUtteranceStarted(id) }
                }
            },
            onRangeStart = { id, start, end ->
                if (TtsFeatureFlags.gaplessQueueEnabled(this) && queuedRecords.containsKey(id)) {
                    serviceScope.launch { onEngineRangeStart(id, start, end) }
                }
            }
        ).also { multiEnginePool = it }

    // ======================================================================
    // Feature B — gapless queue
    // ======================================================================

    /**
     * One sentence, fully resolved: the bytes to speak, the map back to the screen, and
     * the voice configuration the engine will be put in.
     */
    private data class PreparedUtterance(
        val sentenceIndex: Int,
        val displayText: String,
        val spoken: SpokenText,
        val voiceKey: VoiceKey,
        val usePrimaryEngine: Boolean,
        val enginePackage: String,
        val voiceName: String,
        val localeTag: String,
        val rate: Float,
        val pitch: Float
    )

    /** What the painter needs for one utterance. */
    private data class PaintSource(
        val sentenceIndex: Int,
        val displayText: String,
        val spoken: SpokenText,
        /** The rate this utterance is spoken at: the estimator's pace depends on it. */
        val rate: Float
    )

    private fun PreparedUtterance.toPaintSource(): PaintSource = PaintSource(
        sentenceIndex = sentenceIndex,
        displayText = displayText,
        spoken = spoken,
        rate = rate
    )

    /** The voice configuration for one sentence, resolved once and reused for its key. */
    private data class ResolvedVoice(
        val enginePackage: String,
        val voiceName: String,
        val localeTag: String,
        val rate: Float,
        val pitch: Float,
        val speakerName: String,
        val usePrimaryEngine: Boolean
    )

    /** Shared by both paths: starts playback at [sentenceIndex] through the queue. */
    private fun startQueuedPlaybackFrom(sentenceIndex: Int) {
        val session = TtsStateHolder.sessionContent ?: return
        val st = TtsStateHolder.state.value
        if (st.sleepTimerMode == SleepTimerMode.MINUTES &&
            sleepTimerMinutes > 0 &&
            sleepTimerJob?.isActive != true
        ) {
            startSleepCountdown(sleepTimerMinutes * 60_000L)
        }
        if (session.sentences.isEmpty()) return

        val wasPlaying = st.isPlaying
        TtsStateHolder.updateState { it.copy(isPlaying = true, isActive = true) }
        if (!wasPlaying) FloatingOverlayController.onPlaybackStarted(this)

        val engine = tts
        if (engine == null || !st.isEngineReady) {
            // Publish the session before waiting for the engine. This used to return first,
            // which left the reader's session claiming PAUSED while the screen said Play was
            // pressed — the state Android ranks sessions by, so a paused audiobook stayed the
            // media-button session until an utterance happened to start.
            updateMediaSessionAndNotification()
            pendingSpeakAfterInit = true
            return
        }
        beginQueuePlayback(sentenceIndex)
        updateMediaSessionAndNotification()
    }

    /** Discards whatever the engine holds and starts a fresh run at [startIndex]. */
    private fun beginQueuePlayback(startIndex: Int) {
        val session = TtsStateHolder.sessionContent ?: return
        if (session.sentences.isEmpty()) return

        playbackGeneration++
        queueFillJob?.cancel()
        queueFillJob = null
        liveQueue.reset()
        queuedRecords.clear()
        paintRecords.clear()
        cancelWordPaint()
        currentUtteranceId = ""
        // The engine's own queue must be empty before a run starts, otherwise the first
        // flush would throw away a sentence that is already queued.
        tts?.stop()

        queueCursor = startIndex.coerceIn(0, session.sentences.lastIndex)
        queuedResumePosition.reposition(queueCursor)
        // Any run that actually starts clears the boundary marker: the reader has moved
        // somewhere on purpose, so the next Play must not jump a chapter.
        pausedAtEndOfChapter = false
        // A new run: the diagnostic starts again from "nothing painted yet".
        loggedPaintSource = ""
        paintSourceLogCount = 0
        fillQueue()
    }

    /**
     * Tops the engine's queue up to [LiveUtteranceQueue.QUEUE_DEPTH].
     *
     * A run ends where the effective voice configuration changes, so this stops at the
     * first sentence that needs a different voice. The next run is started when the
     * queue drains, with its own flush. Nothing is pre-submitted across a voice change,
     * because reconfiguring an engine flushes what it already holds.
     */
    private fun fillQueue() {
        if (!TtsFeatureFlags.gaplessQueueEnabled(this)) return
        if (queueFillJob?.isActive == true) return
        val generation = playbackGeneration
        queueFillJob = serviceScope.launch {
            val session = TtsStateHolder.sessionContent ?: return@launch
            val initial = TtsStateHolder.state.value
            val bookIdForRules = session.bookId.takeIf {
                initial.sourceType == TtsSourceType.BOOK && it > 0L
            }
            val app = application as? LexiVoiceApplication
            val rules = withContext(Dispatchers.IO) {
                app?.pronunciationRepository?.getEnabledRulesForPlayback(bookIdForRules).orEmpty()
            }.let { PronunciationProcessor.mappingRulesFor(it, bookIdForRules) }

            while (liveQueue.hasRoom()) {
                if (generation != playbackGeneration) return@launch
                val state = TtsStateHolder.state.value
                if (!state.isPlaying) return@launch
                val content = TtsStateHolder.sessionContent ?: return@launch
                if (queueCursor >= content.sentences.size) break

                val sentence = content.sentences[queueCursor]
                val prepared = prepareUtterance(content, sentence, queueCursor, state, rules)
                if (prepared == null) {
                    // Nothing speakable in this chunk -- "...", a divider, or a rule that
                    // emptied it. Skip it in the same direction the legacy path used.
                    queueCursor++
                    if (liveQueue.outstanding() == 0 && content.sentences.isNotEmpty()) {
                        val next = queueCursor.coerceAtMost(content.sentences.lastIndex)
                        TtsStateHolder.updateState { it.copy(sentenceIndex = next) }
                    }
                    continue
                }

                val runKey = liveQueue.runKey
                if (runKey != null && !prepared.voiceKey.sameAs(runKey)) break
                if (runKey == null) liveQueue.beginRun(prepared.voiceKey)

                val flush = liveQueue.flushRequired()
                val utteranceId = "utt_${UUID.randomUUID()}"
                if (!submitUtterance(prepared, utteranceId, flush)) break
                liveQueue.accept(
                    QueuedUtterance(utteranceId, prepared.sentenceIndex, prepared.voiceKey)
                )
                queuedRecords[utteranceId] = prepared
                paintRecords[utteranceId] = prepared.toPaintSource()
                queueCursor++
            }
        }
    }

    private suspend fun prepareUtterance(
        session: TtsSessionContent,
        sentence: ReaderSentence,
        sentenceIndex: Int,
        state: TtsPlaybackState,
        rules: List<MappingRule>
    ): PreparedUtterance? {
        val spoken = SpokenTextBuilder.build(
            display = sentence.text,
            rules = rules,
            // The map is only worth building when something will paint it.
            buildMap = TtsFeatureFlags.wordPaintEnabled(this)
        )
        if (!spoken.mapped && spoken.text.isNotEmpty()) logUnmappedOnce(session)
        if (spoken.text.none { it.isLetterOrDigit() }) return null

        val voice = resolveVoiceForSentence(session, sentence, state)
        return PreparedUtterance(
            sentenceIndex = sentenceIndex,
            displayText = sentence.text,
            spoken = spoken,
            voiceKey = VoiceKey(
                engine = voice.enginePackage,
                voice = voice.voiceName,
                language = voice.localeTag,
                rate = voice.rate,
                pitch = voice.pitch
            ),
            usePrimaryEngine = voice.usePrimaryEngine,
            enginePackage = voice.enginePackage,
            voiceName = voice.voiceName,
            localeTag = voice.localeTag,
            rate = voice.rate,
            pitch = voice.pitch
        )
    }

    /**
     * Resolves engine, voice, language, rate and pitch for one sentence.
     *
     * This is the same resolution the single-sentence path performs inside its
     * multi-voice branch, lifted out so the queue can compute a run key from it. Both
     * paths call it, so a character cannot sound different depending on which path is
     * running.
     */
    private suspend fun resolveVoiceForSentence(
        session: TtsSessionContent,
        sentence: ReaderSentence,
        state: TtsPlaybackState
    ): ResolvedVoice {
        if (state.multiVoiceEnabled &&
            state.sourceType == TtsSourceType.BOOK &&
            session.bookId > 0L
        ) {
            if (ensureChapterCastLoaded(session)) {
                val post = TtsStateHolder.state.value
                val assignment = cachedAssignments[sentence.globalIndex]
                val speaker = resolveCharacterForAssignment(assignment)
                val speakerName = speaker?.canonicalName ?: CharacterVoiceCatalog.NARRATOR_NAME
                val targetEngine = speaker?.localEnginePackage.orEmpty()
                    .ifBlank { post.selectedEnginePackage }
                val targetVoice = speaker?.localVoiceName.orEmpty()
                    .ifBlank { post.selectedVoiceName }
                val targetLocale = speaker?.localLocaleTag.orEmpty()
                    .ifBlank { post.selectedLocaleTag }
                val effectiveRate = (post.speechRate * (speaker?.rateOffset ?: 1f)).coerceIn(0.5f, 3.0f)
                val effectivePitch = (post.pitch * (speaker?.pitchOffset ?: 1f)).coerceIn(0.5f, 2.0f)
                return ResolvedVoice(
                    enginePackage = targetEngine,
                    voiceName = targetVoice,
                    localeTag = targetLocale,
                    rate = effectiveRate,
                    pitch = effectivePitch,
                    speakerName = speakerName,
                    // Same engine as the book's: speak on the service's own instance so the
                    // listener that advances the sentence is the one already attached.
                    usePrimaryEngine = targetEngine.isBlank() || targetEngine == post.selectedEnginePackage
                )
            }
        }
        return ResolvedVoice(
            enginePackage = state.selectedEnginePackage,
            voiceName = state.selectedVoiceName,
            localeTag = state.selectedLocaleTag,
            rate = state.speechRate,
            pitch = state.pitch,
            speakerName = CharacterVoiceCatalog.NARRATOR_NAME,
            usePrimaryEngine = true
        )
    }

    /**
     * Hands one utterance to the engine. FLUSH only at the head of a run; ADD for the
     * rest of it. The voice is configured only on a flush, which is the only moment the
     * engine is guaranteed to hold nothing from a previous configuration.
     */
    private suspend fun submitUtterance(
        prepared: PreparedUtterance,
        utteranceId: String,
        flush: Boolean
    ): Boolean {
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD

        if (prepared.usePrimaryEngine) {
            val engine = tts ?: return false
            if (flush) {
                if (prepared.voiceName.isNotBlank()) {
                    applyVoiceOnEngine(engine, prepared.voiceName, prepared.localeTag)
                } else if (prepared.localeTag.isNotBlank()) {
                    runCatching { engine.language = Locale.forLanguageTag(prepared.localeTag) }
                }
                engine.setSpeechRate(prepared.rate)
                engine.setPitch(prepared.pitch)
            }
            // The run-homogeneity invariant: a voice is only ever reconfigured at the
            // head of a run, while the engine holds nothing from the previous one.
            if (BuildConfig.DEBUG && !flush && liveQueue.flushRequired()) {
                error("voice reconfigured while utterances were still pending")
            }
            return engine.speak(prepared.spoken.text, queueMode, params, utteranceId) ==
                TextToSpeech.SUCCESS
        }

        return pool().speak(
            text = prepared.spoken.text,
            enginePackage = prepared.enginePackage,
            voiceName = prepared.voiceName,
            localeTag = prepared.localeTag,
            speechRate = prepared.rate,
            pitch = prepared.pitch,
            utteranceId = utteranceId,
            queueMode = queueMode,
            configureVoice = flush
        )
    }

    /** onStart: the audible sentence is known here, and only here. */
    private fun onQueuedUtteranceStarted(utteranceId: String) {
        val record = liveQueue.markStarted(utteranceId) ?: return
        val prepared = queuedRecords[utteranceId] ?: return
        val session = TtsStateHolder.sessionContent ?: return
        val sentence = session.sentences.getOrNull(record.sentenceIndex) ?: return

        queuedResumePosition.started(record.sentenceIndex)
        val paragraphText = session.paragraphs.getOrNull(sentence.paragraphIndex)?.text
            ?: sentence.text
        TtsStateHolder.updateState {
            it.copy(
                isPlaying = true,
                isActive = true,
                sentenceIndex = record.sentenceIndex,
                currentParagraphIndex = sentence.paragraphIndex,
                currentParagraphText = paragraphText,
                currentSentenceText = sentence.text
            )
        }
        // Progress is written on the sentence that is speaking. With four utterances
        // queued, onDone lags the reader's actual position by up to four sentences.
        persistBookProgress(
            bookId = TtsStateHolder.state.value.bookId,
            chapterIdx = session.currentChapterIndex,
            sentenceIdx = record.sentenceIndex,
            totalChapters = session.chapters.size
        )
        updateMediaSessionAndNotification()
        prepared.toPaintSource().let { beginWordPaintFor(it) }
        fillQueue()
    }

    /** onDone: retire the utterance, then refill or move on. Never advance the pointer. */
    private fun onQueuedUtteranceDone(utteranceId: String) {
        val record = liveQueue.markFinished(utteranceId) ?: return
        queuedRecords.remove(utteranceId)
        paintRecords.remove(utteranceId)
        if (record.sentenceIndex == queuedResumePosition.audibleIndex) {
            cancelWordPaint()
        }
        if (liveQueue.outstanding() > 0) {
            fillQueue()
            return
        }
        continueAfterQueueDrained()
    }

    /** onError: report against the sentence it belonged to and drop the rest. */
    private fun onQueuedUtteranceFailed(utteranceId: String) {
        val record = liveQueue.markFinished(utteranceId) ?: return
        queuedRecords.clear()
        paintRecords.clear()
        liveQueue.reset()
        queueFillJob?.cancel()
        queueFillJob = null
        cancelWordPaint()
        reportTtsFailure(
            "The speech engine stopped at sentence ${record.sentenceIndex + 1} without producing audio.",
            missingVoiceData = false
        )
    }

    /**
     * The engine queue is empty. Either the run has more text (a voice change, or
     * unreadable chunks were skipped), or the chapter is over.
     */
    private fun continueAfterQueueDrained() {
        val st = TtsStateHolder.state.value
        if (!st.isPlaying) return
        val session = TtsStateHolder.sessionContent ?: return

        if (queueCursor < session.sentences.size) {
            startRunFrom(queueCursor)
            return
        }

        if (st.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER) {
            // Stay armed: resuming carries on into the next chapter, and the end of
            // that chapter stops playback again until the user turns it off.
            //
            // Remember that the pause happened at the boundary. Without this flag the
            // next Play resumed on the resume cursor, which is the chapter's LAST
            // sentence, so it replayed the final line and immediately parked again —
            // the button looked dead. The audiobook player does not have the problem
            // because ExoPlayer holds the whole book as one playlist and simply carries
            // on into the next item.
            pausedAtEndOfChapter = true
            pausePlayback()
            return
        }

        if (st.sourceType == TtsSourceType.BOOK &&
            session.currentChapterIndex + 1 < session.chapters.size
        ) {
            loadAndPlayChapter(session.currentChapterIndex + 1, startAtEnd = false)
        } else {
            pausePlayback()
        }
    }

    /** Starts a new run at [index] with a flush. */
    private fun startRunFrom(index: Int) {
        val session = TtsStateHolder.sessionContent ?: return
        if (session.sentences.isEmpty()) return
        val clamped = index.coerceIn(0, session.sentences.lastIndex)
        queueFillJob?.cancel()
        queueFillJob = null
        liveQueue.reset()
        queuedRecords.clear()
        paintRecords.clear()
        cancelWordPaint()
        queueCursor = clamped
        TtsStateHolder.updateState { it.copy(sentenceIndex = clamped) }
        fillQueue()
    }

    /**
     * Stops the engine and forgets the queue without touching isPlaying.
     *
     * Used by every transport action that moves the pointer, and by every settings
     * change that reconfigures the voice: the queue holds utterances under the old
     * configuration and they must not play after it changes.
     */
    private fun invalidateQueueForSeek() {
        playbackGeneration++
        queueFillJob?.cancel()
        queueFillJob = null
        liveQueue.reset()
        queuedRecords.clear()
        paintRecords.clear()
        cancelWordPaint()
        currentUtteranceId = ""
        tts?.stop()
    }

    // ======================================================================
    // Feature A — word paint
    // ======================================================================

    /**
     * Starts the paint for [prepared]: clears the previous word, then waits a short grace
     * period for a real engine range before falling back to the estimator.
     */
    private fun beginWordPaintFor(prepared: PaintSource) {
        if (!TtsFeatureFlags.wordPaintEnabled(this)) return
        estimatorJob?.cancel()
        wordPaintReceivedRange = false
        wordPaintGeneration++
        val generation = wordPaintGeneration
        lastWordPaint = null
        // Clear first: the previous sentence's last word must not stay lit.
        TtsStateHolder.setWordPaint(
            WordPaintFrame(prepared.sentenceIndex, -1, -1, playbackGeneration)
        )

        val words = WordSegmentation.words(prepared.displayText)
        if (words.isEmpty() || !prepared.spoken.mapped) return

        estimatorJob = serviceScope.launch {
            delay(RANGE_GRACE_MS)
            if (generation != wordPaintGeneration || wordPaintReceivedRange) return@launch
            runPacedEstimator(prepared, words, generation)
        }
    }

    /**
     * Engines that never report ranges still get a word paint.
     *
     * The duration model is the one in the brief: words at 180 wpm scaled by rate, plus
     * a pause per comma and per terminator, distributed across words by length.
     */
    private suspend fun runPacedEstimator(
        prepared: PaintSource,
        words: List<WordSegmentation.WordSpan>,
        generation: Int
    ) {
        val intervals = WordPaintEstimator.intervals(prepared.displayText, words, prepared.rate)
        if (intervals.isEmpty()) return
        val startedAt = SystemClock.elapsedRealtime()
        while (generation == wordPaintGeneration) {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (elapsed > intervals.last().second) break
            var index = intervals.indexOfLast { it.first <= elapsed }
            if (index < 0) index = 0
            val word = words[index.coerceIn(0, words.lastIndex)]
            emitWordPaint(
                WordPaintFrame(prepared.sentenceIndex, word.start, word.end, playbackGeneration),
                PAINT_SOURCE_ESTIMATED
            )
            delay(ESTIMATOR_TICK_MS)
        }
    }

    /**
     * A real engine range arrived. It cancels the estimator for this sentence and wins
     * for the rest of it.
     */
    private fun onEngineRangeStart(utteranceId: String, spokenStart: Int, spokenEnd: Int) {
        if (!TtsFeatureFlags.wordPaintEnabled(this)) return
        val prepared = paintRecords[utteranceId] ?: return
        if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
            if (liveQueue.active()?.utteranceId != utteranceId) return
        } else if (utteranceId != currentUtteranceId) {
            return
        }
        wordPaintReceivedRange = true
        estimatorJob?.cancel()
        estimatorJob = null

        val spoken = prepared.spoken
        if (!spoken.mapped) return
        val display = spoken.displayRange(spokenStart, spokenEnd) ?: return
        val words = WordSegmentation.words(prepared.displayText)
        val touched = WordSegmentation.wordsInRange(words, display.first, display.last + 1)
        if (touched.isEmpty()) return
        emitWordPaint(
            WordPaintFrame(
                sentenceIndex = prepared.sentenceIndex,
                start = touched.first().start,
                end = touched.last().end,
                generation = playbackGeneration
            ),
            PAINT_SOURCE_ENGINE
        )
    }

    /**
     * Sends one paint frame, at most ~15 per second, and never the same frame twice.
     * A clear frame is always sent: leaving the last word lit on a paused or stopped
     * sentence is exactly the stale highlight the brief calls out.
     */
    private fun emitWordPaint(frame: WordPaintFrame, source: String) {
        val last = lastWordPaint
        if (last != null &&
            last.sentenceIndex == frame.sentenceIndex &&
            last.start == frame.start &&
            last.end == frame.end
        ) {
            return
        }
        if (!frame.isClear) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastWordPaintAt < PAINT_MIN_INTERVAL_MS) return
            lastWordPaintAt = now
            logPaintSourceOnce(source)
        }
        lastWordPaint = frame
        TtsStateHolder.setWordPaint(frame)
    }

    /**
     * Says once — twice at most, when the path changes mid-run — which timing source is
     * painting. Deliberately terse and text-free: the report needs the engine, the mode
     * and the source, not the book.
     */
    private fun logPaintSourceOnce(source: String) {
        if (loggedPaintSource == source || paintSourceLogCount >= 2) return
        loggedPaintSource = source
        paintSourceLogCount++
        Log.i(TAG, "Word paint timing source: $source")
    }

    /**
     * Says once per chapter that word paint is off here, and why.
     *
     * Per sentence would be a line every few seconds for the length of the book; not at
     * all would leave "the words stopped lighting up" with no explanation anywhere.
     */
    private fun logUnmappedOnce(session: TtsSessionContent) {
        if (unmappedLoggedBook == session.bookId &&
            unmappedLoggedChapter == session.currentChapterIndex
        ) {
            return
        }
        unmappedLoggedBook = session.bookId
        unmappedLoggedChapter = session.currentChapterIndex
        Log.w(
            TAG,
            "Word paint off for this chapter: the spoken text could not be mapped back " +
                "to the displayed text (book ${session.bookId}, chapter " +
                "${session.currentChapterIndex}). Sentence highlighting continues."
        )
    }

    private fun cancelWordPaint() {
        estimatorJob?.cancel()
        estimatorJob = null
        wordPaintGeneration++
        wordPaintReceivedRange = false
        lastWordPaint = null
        TtsStateHolder.clearWordPaint()
    }

    private suspend fun handleSentenceFinished() {
        val st = TtsStateHolder.state.value
        if (!st.isPlaying) return
        val session = TtsStateHolder.sessionContent ?: return

        val nextIdx = st.sentenceIndex + 1
        if (nextIdx < session.sentences.size) {
            TtsStateHolder.updateState { it.copy(sentenceIndex = nextIdx) }
            speakCurrentSentence()
        } else {
            if (st.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER) {
                // Stay armed: resuming carries on into the next chapter, and the end
                // of that chapter stops playback again until the user turns it off.
                pausedAtEndOfChapter = true
                pausePlayback()
                return
            }

            if (st.sourceType == TtsSourceType.BOOK &&
                session.currentChapterIndex + 1 < session.chapters.size
            ) {
                loadAndPlayChapter(session.currentChapterIndex + 1, startAtEnd = false)
            } else {
                pausePlayback()
            }
        }
    }

    private fun loadAndPlayChapter(targetChapterIdx: Int, startAtEnd: Boolean) {
        // An explicit chapter change outranks a parked chapter boundary.
        pausedAtEndOfChapter = false
        // A chapter boundary ends the backward walk, so a run of unreadable chunks
        // can never walk the reader back through the whole book.
        skipDirectionBackward = false
        if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
            // A chapter change flushes: the new chapter's first utterance starts a run.
            invalidateQueueForSeek()
        }
        val session = TtsStateHolder.sessionContent ?: return
        if (targetChapterIdx !in session.chapters.indices) return
        val chapterSummary = session.chapters[targetChapterIdx]

        serviceScope.launch {
            val content = withContext(Dispatchers.IO) {
                EpubParser.loadChapterContent(
                    context = applicationContext,
                    fileKey = session.fileKey,
                    isDirectPath = session.isDirectPath,
                    chapterIndex = targetChapterIdx,
                    chapterHref = chapterSummary.href,
                    chapterTitle = chapterSummary.title,
                    // Playback of a split chapter has to speak its later fragments too,
                    // otherwise it stops part-way and jumps to the next chapter.
                    continuationHrefs = chapterSummary.continuationHrefs
                )
            }
            if (content.sentences.isEmpty()) {
                if (targetChapterIdx + 1 < session.chapters.size) {
                    loadAndPlayChapter(targetChapterIdx + 1, startAtEnd = false)
                } else {
                    pausePlayback()
                }
                return@launch
            }
            val startSentence = if (startAtEnd) content.sentences.lastIndex else 0
            // A chapter skip while paused never calls beginQueuePlayback. Reset the
            // private resume cursor BEFORE publishing the new chapter, or its old
            // audible sentence index will be mistaken for a position in the new text.
            queuedResumePosition.reposition(startSentence)
            TtsStateHolder.setSessionContent(
                session.copy(
                    currentChapterIndex = targetChapterIdx,
                    paragraphs = content.paragraphs,
                    sentences = content.sentences
                )
            )
            val sentence = content.sentences[startSentence]
            val paraText = content.paragraphs.getOrNull(sentence.paragraphIndex)?.text ?: sentence.text
            TtsStateHolder.updateState {
                it.copy(
                    chapterIndex = targetChapterIdx,
                    chapterTitle = chapterSummary.title,
                    sentenceIndex = startSentence,
                    totalSentencesInChapter = content.sentences.size,
                    currentParagraphIndex = sentence.paragraphIndex,
                    currentParagraphText = paraText,
                    currentSentenceText = sentence.text
                )
            }
            if (TtsStateHolder.state.value.isPlaying) {
                speakCurrentSentence()
            } else {
                updateMediaSessionAndNotification()
            }
        }
    }

    private fun pausePlayback() {
        if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
            // Remember the sentence that was actually speaking, not the refill cursor:
            // four sentences are queued and only one of them is audible.
            queuedResumePosition.capturePause(liveQueue.activeSentenceIndex())
            playbackGeneration++
            queueFillJob?.cancel()
            queueFillJob = null
            liveQueue.reset()
            queuedRecords.clear()
            paintRecords.clear()
            cancelWordPaint()
        }
        currentUtteranceId = ""
        tts?.stop()
        flushProgress()
        releaseWakeLock()
        TtsStateHolder.updateState { it.copy(isPlaying = false) }
        updateMediaSessionAndNotification()
    }

    private fun resumePlayback() {
        val session = TtsStateHolder.sessionContent ?: return
        // Back into the media-button stack: a session deactivated on stop has to be
        // reactivated, or the headset button keeps going to whoever else is there. The
        // arbiter deactivates the audiobook's session first, so only one player owns
        // the keys.
        MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_TTS)
        mediaSession?.isActive = true
        if (session.sentences.isEmpty()) return
        FloatingOverlayController.markActiveSource(UnifiedOverlaySource.TTS)
        if (M4bPlayerStateHolder.state.value.isPlaying) {
            // An explicit pause, not a toggle. The reader is taking over, and a toggle sent
            // to a player whose published state lags would start the audiobook instead of
            // stopping it.
            M4bPlaybackService.sendAction(this, M4bPlaybackService.ACTION_PAUSE)
        }
        requestAudioFocusAndWakeLock()
        TtsStateHolder.updateState { it.copy(isPlaying = true, isActive = true) }
        // Opening a chapter — or another book — while paused pushes new text into the session
        // under a player that is still holding the old position. Everything recorded for the old
        // text then points at something that is no longer loaded: the sentence RESUME starts on,
        // and the sleep timer's parked boundary. Reusing either spoke the new chapter from
        // part-way through, and parked on Chapter 2 would have skipped Chapter 3 altogether.
        val published = TtsStateHolder.state.value
        val gapless = TtsFeatureFlags.gaplessQueueEnabled(this)
        val positionReplaced = published.bookId != session.bookId ||
            published.chapterIndex != session.currentChapterIndex
        if (positionReplaced) {
            pausedAtEndOfChapter = false
            // Publish the chapter the session holds, so the reader follows the playback it just
            // started instead of jumping back to the chapter the player paused in.
            TtsStateHolder.updateState {
                it.copy(
                    chapterIndex = session.currentChapterIndex,
                    chapterTitle = session.chapters.getOrNull(session.currentChapterIndex)?.title
                        ?: session.bookTitle,
                    sentenceIndex = 0,
                    totalSentencesInChapter = session.sentences.size
                )
            }
        }
        // Parked on a chapter boundary by the END_OF_CHAPTER timer: Play continues into the
        // next chapter. Shared by both playback paths, so the single-utterance path gets the
        // same behaviour as the queued one.
        val parkedNextChapter = com.example.ui.TtsResumeRules.nextChapterAfterPark(
            parkedAtBoundary = pausedAtEndOfChapter,
            currentChapter = session.currentChapterIndex,
            chapterCount = session.chapters.size
        )
        pausedAtEndOfChapter = false
        if (parkedNextChapter != null) {
            // isPlaying is already true above, so loadAndPlayChapter speaks the new chapter
            // straight away.
            loadAndPlayChapter(parkedNextChapter, startAtEnd = false)
            return
        }
        // Resume where the audible sentence was, but only in the book and chapter it was recorded
        // in. Mid-sentence resume is not supported and is not being added here.
        //
        // Only the queued path refreshes the resume cursor on pause, so with gapless off the
        // published sentence index is the position — the queued index would be stale.
        val resumeAt = com.example.ui.TtsResumeRules.resumeSentence(
            pausedBookId = published.bookId,
            pausedChapterIndex = published.chapterIndex,
            pausedSentenceIndex = if (gapless) {
                queuedResumePosition.resumeIndex.takeIf { it >= 0 } ?: published.sentenceIndex
            } else {
                published.sentenceIndex
            },
            loadedBookId = session.bookId,
            loadedChapterIndex = session.currentChapterIndex
        )
        if (gapless) {
            startQueuedPlaybackFrom(resumeAt)
            return
        }
        // The single-utterance path speaks the published index, so point it at the sentence
        // this decision chose.
        if (resumeAt != TtsStateHolder.state.value.sentenceIndex) {
            TtsStateHolder.updateState { it.copy(sentenceIndex = resumeAt) }
        }
        speakCurrentSentence()
    }

    private fun nextSentence() {
        val session = TtsStateHolder.sessionContent ?: return
        val st = TtsStateHolder.state.value
        if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
            // Stop and invalidate first: the queue holds utterances from before the
            // move and they must not play after it.
            invalidateQueueForSeek()
        }
        skipDirectionBackward = false
        val next = st.sentenceIndex + 1
        if (next < session.sentences.size) {
            TtsStateHolder.updateState { it.copy(sentenceIndex = next) }
            queuedResumePosition.reposition(next)
            if (st.isPlaying) {
                speakCurrentSentence()
            } else {
                val sentence = session.sentences[next]
                val paraText = session.paragraphs.getOrNull(sentence.paragraphIndex)?.text ?: sentence.text
                TtsStateHolder.updateState {
                    it.copy(
                        currentParagraphIndex = sentence.paragraphIndex,
                        currentParagraphText = paraText,
                        currentSentenceText = sentence.text
                    )
                }
                updateMediaSessionAndNotification()
            }
        } else if (st.sourceType == TtsSourceType.BOOK &&
            session.currentChapterIndex + 1 < session.chapters.size
        ) {
            loadAndPlayChapter(session.currentChapterIndex + 1, startAtEnd = false)
        }
    }

    private fun previousSentence() {
        val session = TtsStateHolder.sessionContent ?: return
        val st = TtsStateHolder.state.value
        if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
            invalidateQueueForSeek()
        }
        skipDirectionBackward = true
        val prev = st.sentenceIndex - 1
        if (prev >= 0) {
            TtsStateHolder.updateState { it.copy(sentenceIndex = prev) }
            queuedResumePosition.reposition(prev)
            if (st.isPlaying) {
                speakCurrentSentence()
            } else {
                val sentence = session.sentences[prev]
                val paraText = session.paragraphs.getOrNull(sentence.paragraphIndex)?.text ?: sentence.text
                TtsStateHolder.updateState {
                    it.copy(
                        currentParagraphIndex = sentence.paragraphIndex,
                        currentParagraphText = paraText,
                        currentSentenceText = sentence.text
                    )
                }
                updateMediaSessionAndNotification()
            }
        } else if (st.sourceType == TtsSourceType.BOOK && session.currentChapterIndex > 0) {
            loadAndPlayChapter(session.currentChapterIndex - 1, startAtEnd = true)
        }
    }

    private fun jumpChapter(delta: Int) {
        val session = TtsStateHolder.sessionContent ?: return
        if (TtsStateHolder.state.value.sourceType != TtsSourceType.BOOK) return
        val target = (session.currentChapterIndex + delta).coerceIn(0, session.chapters.lastIndex)
        if (target != session.currentChapterIndex) {
            loadAndPlayChapter(target, startAtEnd = false)
        }
    }

    private fun configureSleepTimer(mode: SleepTimerMode, minutes: Int) {
        sleepTimerJob?.cancel()
        when (mode) {
            SleepTimerMode.OFF -> {
                TtsStateHolder.updateState {
                    it.copy(sleepTimerMode = SleepTimerMode.OFF, sleepRemainingMs = 0L)
                }
            }
            SleepTimerMode.END_OF_CHAPTER -> {
                TtsStateHolder.updateState {
                    it.copy(sleepTimerMode = SleepTimerMode.END_OF_CHAPTER, sleepRemainingMs = 0L)
                }
            }
            SleepTimerMode.MINUTES -> {
                sleepTimerMinutes = minutes.coerceIn(1, 600)
                val totalMs = sleepTimerMinutes * 60_000L
                TtsStateHolder.updateState {
                    it.copy(sleepTimerMode = SleepTimerMode.MINUTES, sleepRemainingMs = totalMs)
                }
                startSleepCountdown(totalMs)
            }
        }
    }

    /**
     * Counts down a sleep timer. When it expires playback pauses but the timer stays
     * armed, so resuming starts a fresh countdown — the timer is a persistent limit
     * the user switches off explicitly, not a one-shot.
     */
    private fun startSleepCountdown(totalMs: Long) {
        sleepTimerJob?.cancel()
        sleepTimerJob = serviceScope.launch {
            var remaining = totalMs
            while (remaining > 0L) {
                delay(1000L)
                remaining -= 1000L
                TtsStateHolder.updateState { it.copy(sleepRemainingMs = remaining.coerceAtLeast(0L)) }
            }
            pausePlayback()
            TtsStateHolder.updateState { it.copy(sleepRemainingMs = totalMs) }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val st = TtsStateHolder.state.value
        if (TtsTeardownPolicy.shouldTeardownOnTaskRemoved(st.isPlaying, st.isActive)) {
            Log.i(TAG, "Task removed while paused/idle; tearing down TTS notification/service")
            teardownPlaybackAndService("task_removed_paused_or_idle")
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun stopPlaybackAndService() {
        teardownPlaybackAndService("stop")
    }

    private fun teardownPlaybackAndService(reason: String) {
        if (stoppedCleanly) {
            cancelTtsNotification()
            stopSelf()
            return
        }
        stoppedCleanly = true
        isTearingDown = true
        pendingSpeakAfterInit = false
        pendingTestSpeakText = null

        // Persist the exact audible position on a detached IO scope BEFORE clearing state
        // or cancelling serviceScope so the final write is never lost.
        flushProgressDetached()

        sleepTimerJob?.cancel()
        sleepTimerJob = null
        if (TtsFeatureFlags.gaplessQueueEnabled(this)) {
            playbackGeneration++
            queueFillJob?.cancel()
            queueFillJob = null
            liveQueue.reset()
            queuedRecords.clear()
            paintRecords.clear()
        }
        cancelWordPaint()
        currentUtteranceId = ""
        clearCoverArtCache()
        runCatching { tts?.stop() }
        runCatching { multiEnginePool?.stopAll() }
        releaseAudioFocus()
        releaseWakeLock()
        FloatingOverlayController.setVisible(this, false)
        TtsStateHolder.clearSessionContent()
        TtsStateHolder.updateState { it.clearedForInactiveSession() }
        mediaSession?.let { session ->
            runCatching {
                session.setMetadata(null)
                session.setPlaybackState(
                    PlaybackStateCompat.Builder()
                        .setState(PlaybackStateCompat.STATE_STOPPED, 0L, 0f)
                        .build()
                )
                session.isActive = false
            }
        }
        MediaSessionArbiter.release(MediaSessionArbiter.OWNER_TTS)
        stopForeground(STOP_FOREGROUND_REMOVE)
        cancelTtsNotification()
        Log.i(TAG, "TTS torn down cleanly (reason=$reason)")
        stopSelf()
    }

    private fun cancelTtsNotification() {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.cancel(NOTIFICATION_ID)
        }
    }

    private fun clearCoverArtCache() {
        coverLoadJob?.cancel()
        coverLoadJob = null
        cachedCoverBookId = -1L
        cachedCoverPath = ""
        cachedCoverBitmap = null
        coverLoadAttemptedBookId = -1L
    }

    private fun resolveActiveCoverBitmap(st: TtsPlaybackState): Bitmap? {
        if (!TtsNotificationCoverPolicy.shouldResolveBookCover(
                preferenceEnabled = showBookCoverInNotification,
                isActive = st.isActive,
                sourceType = st.sourceType,
                bookId = st.bookId
            )
        ) {
            if (cachedCoverBitmap != null || coverLoadJob != null || cachedCoverBookId != -1L) {
                clearCoverArtCache()
            }
            return null
        }

        val targetBookId = st.bookId
        if (cachedCoverBookId == targetBookId && cachedCoverBitmap != null) {
            return cachedCoverBitmap
        }
        if (coverLoadAttemptedBookId == targetBookId) {
            return null
        }

        coverLoadJob?.cancel()
        cachedCoverBitmap = null
        cachedCoverBookId = -1L
        cachedCoverPath = ""
        coverLoadAttemptedBookId = targetBookId

        val app = application as? LexiVoiceApplication ?: return null
        coverLoadJob = serviceScope.launch {
            val coverPath = withContext(Dispatchers.IO) {
                runCatching { app.libraryRepository.getBookById(targetBookId)?.coverPath.orEmpty() }
                    .getOrDefault("")
            }
            val bitmap = withContext(Dispatchers.IO) {
                TtsNotificationCoverPolicy.decodeDownsampledCoverBitmap(coverPath)
            }
            val latest = TtsStateHolder.state.value
            if (!TtsNotificationCoverPolicy.shouldApplyLoadedCover(
                    requestedBookId = targetBookId,
                    activePreferenceEnabled = showBookCoverInNotification,
                    isTearingDown = isTearingDown,
                    currentState = latest
                )
            ) {
                return@launch
            }
            cachedCoverBookId = targetBookId
            cachedCoverPath = coverPath
            cachedCoverBitmap = bitmap
            if (bitmap != null) {
                updateMediaSessionAndNotification()
            }
        }
        return null
    }

    /** Writes the exact current position, bypassing the throttle above. */
    private fun flushProgress() {
        val target = TtsTeardownPolicy.resolveProgressFlushTarget(
            state = TtsStateHolder.state.value,
            sessionContent = TtsStateHolder.sessionContent
        ) ?: return
        lastProgressWriteAt = 0L
        persistBookProgress(
            bookId = target.bookId,
            chapterIdx = target.chapterIndex,
            sentenceIdx = target.sentenceIndex,
            totalChapters = target.totalChapters
        )
    }

    /** Detached final write used during stop/teardown so serviceScope cancellation cannot drop it. */
    private fun flushProgressDetached() {
        val target = TtsTeardownPolicy.resolveProgressFlushTarget(
            state = TtsStateHolder.state.value,
            sessionContent = TtsStateHolder.sessionContent
        ) ?: return
        val app = application as? LexiVoiceApplication ?: return
        lastProgressWriteAt = 0L
        progressFlushScope.launch {
            runCatching {
                app.libraryRepository.updateReadingProgress(
                    bookId = target.bookId,
                    chapterIndex = target.chapterIndex,
                    sentenceIndex = target.sentenceIndex,
                    scrollOffset = 0,
                    totalChapters = target.totalChapters
                )
            }
        }
    }

    /**
     * Removes the punctuation these engines vocalise. Square, corner, angle and
     * fullwidth brackets carry no sound in a spoken sentence, but a TTS engine fed
     * one will emit a short vowel or click for it. The reader still shows them.
     */
    /**
     * Loads the chapter's saved script and cast, or leaves the narrator in place.
     *
     * Strictly no analysis here: playback reuses what Analyze Chapter produced. A chapter
     * nobody has analysed simply reads in the narrator's voice, which is the same result
     * the reader got before character voices existed.
     */
    private suspend fun ensureChapterCastLoaded(session: TtsSessionContent): Boolean {
        val app = application as? LexiVoiceApplication ?: return false
        val bookId = session.bookId
        val chapter = session.currentChapterIndex
        if (bookId <= 0L) return false
        val currentVersion = app.characterVoiceRepository.scriptCacheVersion
        if (cachedCastBookId == bookId &&
            cachedCastChapter == chapter &&
            cachedCastVersion == currentVersion &&
            cachedAssignments.isNotEmpty()
        ) {
            return true
        }
        val expectedHash = if (session.sentences.isNotEmpty()) {
            com.example.attribution.ChapterScriptSupport.computeChapterContentFingerprint(session.sentences)
        } else {
            null
        }
        val loaded = withContext(Dispatchers.IO) {
            val ready = app.characterVoiceRepository.getSavedChapterScriptOrNull(
                bookId = bookId,
                chapterIndex = chapter,
                expectedContentHash = expectedHash,
                expectedLegacyContentHash = if (expectedHash != null) {
                    com.example.attribution.ChapterScriptSupport.computeLegacyChapterFingerprint(session.sentences)
                } else null
            )
            ready to app.characterVoiceRepository.getCharactersForBook(bookId)
        }
        cachedCastBookId = bookId
        cachedCastChapter = chapter
        cachedCastVersion = currentVersion
        cachedAssignments = loaded.first?.assignments.orEmpty()
        cachedCast = loaded.second
        if (multiEnginePool == null) {
            multiEnginePool = pool()
        }
        return true
    }

    /** The cast row for one assignment, matched on the canonical name the engine emitted. */
    private fun resolveCharacterForAssignment(assignment: SentenceSpeakerAssignment?): BookCharacterEntity? {
        val name = assignment?.speakerName?.takeIf { it.isNotBlank() } ?: return null
        return cachedCast.firstOrNull { it.canonicalName.equals(name, ignoreCase = true) }
    }

    /**
     * Speaks one character's sample through that character's own engine, without touching
     * the book's position or the queue. This is the only way to hear a voice before
     * committing a whole chapter to it.
     */
    private suspend fun auditionCharacterVoice(
        enginePackage: String,
        voiceName: String,
        localeTag: String,
        pitchOffset: Float,
        rateOffset: Float
    ) {
        val state = TtsStateHolder.state.value
        // A preview must not be swallowed by, or flush, a running narration queue: it
        // speaks on the same engines, so pause first and let the user resume.
        if (state.isPlaying) pausePlayback()
        val pool = pool()
        val sample = "This is how this character will sound."
        currentUtteranceId = "test_${UUID.randomUUID()}"
        val spoke = pool.speak(
            text = sample,
            enginePackage = enginePackage,
            voiceName = voiceName,
            localeTag = localeTag.ifBlank { state.selectedLocaleTag },
            speechRate = (state.speechRate * rateOffset).coerceIn(0.5f, 3.0f),
            pitch = (state.pitch * pitchOffset).coerceIn(0.5f, 2.0f),
            utteranceId = currentUtteranceId,
            fallbackEngine = tts
        )
        if (!spoke) {
            reportMultiVoiceFailure(
                "That voice could not start. It may need voice data downloaded, or it may belong to an engine that is no longer installed."
            )
        }
    }

    /** Runs the offline engine on the chapter on screen, then reloads what it produced. */
    private suspend fun reanalyzeActiveChapterCast() {
        val app = application as? LexiVoiceApplication ?: return
        val session = TtsStateHolder.sessionContent ?: return
        if (session.bookId <= 0L) return
        TtsStateHolder.updateState { it.copy(isAnalyzingChapter = true, multiVoiceErrorMessage = "") }
        val result = withContext(Dispatchers.IO) {
            app.characterVoiceRepository.analyzeChapterManually(
                bookId = session.bookId,
                chapterIndex = session.currentChapterIndex,
                rawXhtml = null,
                sentences = session.sentences,
                availableLocalVoices = TtsStateHolder.state.value.allMultiEngineVoices,
                localeTag = TtsStateHolder.state.value.selectedLocaleTag,
                forceReanalyze = true
            )
        }
        cachedCastBookId = -1L
        cachedCastChapter = -1
        TtsStateHolder.updateState {
            it.copy(
                isAnalyzingChapter = false,
                multiVoiceErrorMessage = when (result) {
                    is ChapterCastResult.Error -> result.message
                    is ChapterCastResult.Ready -> ""
                }
            )
        }
        if (TtsStateHolder.state.value.isPlaying) speakCurrentSentence()
    }

    /** A cast row for the book on screen; refreshed when the book or chapter changes. */
    private var cachedCast: List<BookCharacterEntity> = emptyList()

    private fun reportMultiVoiceFailure(message: String) {
        TtsStateHolder.updateState { it.copy(multiVoiceErrorMessage = message) }
    }

    private fun persistBookProgress(bookId: Long, chapterIdx: Int, sentenceIdx: Int, totalChapters: Int) {
        if (bookId <= 0L) return
        val app = application as? LexiVoiceApplication ?: return
        // TTS finishes a sentence every few seconds. Writing progress on each one
        // makes the library's Room flows re-emit continuously, and the "Recent
        // Books" row re-sorts under the user while they look at it -- that is the
        // flicker on the library screen. Write at most every few seconds; pause
        // and stop flush the exact position through flushProgress().
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgressWriteAt < PROGRESS_WRITE_INTERVAL_MS) return
        lastProgressWriteAt = now
        serviceScope.launch {
            app.libraryRepository.updateReadingProgress(
                bookId = bookId,
                chapterIndex = chapterIdx,
                sentenceIndex = sentenceIdx,
                scrollOffset = 0,
                totalChapters = totalChapters
            )
        }
    }

    private fun requestAudioFocusAndWakeLock() {
        val am = audioManager ?: return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(audioFocusChangeListener)
            .build()
        audioFocusRequest = req
        am.requestAudioFocus(req)

        wakeLock?.let { wl ->
            if (!wl.isHeld) wl.acquire(4 * 60 * 60 * 1000L)
        }
    }

    private fun releaseAudioFocus() {
        val am = audioManager ?: return
        audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { wl -> if (wl.isHeld) wl.release() }
    }

    private fun startForegroundWithNotification() {
        startForeground(NOTIFICATION_ID, buildMediaNotification())
    }

    private fun updateMediaSessionAndNotification() {
        val st = TtsStateHolder.state.value
        val session = mediaSession ?: return

        if (st.isPlaying) {
            // Re-assert ownership on every transition to playing. Recency is part of how
            // Android ranks sessions, so taking the keys once at startup is not enough:
            // the audiobook may have played since.
            MediaSessionArbiter.acquire(MediaSessionArbiter.OWNER_TTS)
            if (!session.isActive && MediaSessionArbiter.mayActivate(MediaSessionArbiter.OWNER_TTS)) {
                session.isActive = true
            }
        }

        val playbackState = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackStateCompat.ACTION_STOP
            )
            .setState(
                if (st.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                st.sentenceIndex.toLong(),
                st.speechRate
            )
            .build()
        session.setPlaybackState(playbackState)
        // After the state is published, so the line matches what Android ranks on.
        logSessionActiveOnce(session, st.isPlaying)

        val coverArt = resolveActiveCoverBitmap(st)
        val metadataBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, st.chapterTitle.ifBlank { st.bookTitle })
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, st.bookAuthor.ifBlank { "LexiVoice TTS" })
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, st.bookTitle)
        if (coverArt != null) {
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, coverArt)
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, coverArt)
        }
        session.setMetadata(metadataBuilder.build())

        if (st.isActive && !isTearingDown) {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, buildMediaNotification(coverArt))
        }
    }

    /** One line per transition, so the dump and the log can be read together. */
    private fun logSessionActiveOnce(session: MediaSessionCompat, playing: Boolean) {
        val active = session.isActive
        if (loggedSessionActive == active) return
        loggedSessionActive = active
        Log.i(
            MediaSessionArbiter.LOG_TAG,
            "tts: session active=$active playing=$playing owner=${MediaSessionArbiter.currentOwner()}"
        )
    }

    private fun buildMediaNotification(
        coverArt: Bitmap? = resolveActiveCoverBitmap(TtsStateHolder.state.value)
    ): android.app.Notification {
        val st = TtsStateHolder.state.value
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prevPending = servicePendingIntent(1, ACTION_PREV_SENTENCE)
        val playPausePending = servicePendingIntent(2, ACTION_TOGGLE_PLAY_PAUSE)
        val nextPending = servicePendingIntent(3, ACTION_NEXT_SENTENCE)
        val stopPending = servicePendingIntent(4, ACTION_STOP)
        val dismissPausedPending = servicePendingIntent(5, ACTION_DISMISS_PAUSED)

        return NotificationCompat.Builder(this, LexiVoiceApplication.CHANNEL_TTS_PLAYBACK)
            .setSmallIcon(R.drawable.ic_notification_lexivoice)
            .setLargeIcon(coverArt)
            .setContentTitle(st.bookTitle.ifBlank { "LexiVoice TTS" })
            .setContentText(st.currentSentenceText.ifBlank { st.chapterTitle })
            .setSubText(st.chapterTitle)
            .setContentIntent(openAppIntent)
            .apply {
                if (!st.isPlaying) {
                    setDeleteIntent(dismissPausedPending)
                }
            }
            .setOngoing(st.isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Previous", prevPending)
            .addAction(
                if (st.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (st.isPlaying) "Pause" else "Play",
                playPausePending
            )
            .addAction(android.R.drawable.ic_media_next, "Next", nextPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun servicePendingIntent(reqCode: Int, action: String): PendingIntent {
        val intent = Intent(this, TtsPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    override fun onDestroy() {
        isTearingDown = true
        val st = TtsStateHolder.state.value
        if (!stoppedCleanly && (st.isActive || st.isPlaying)) {
            flushProgressDetached()
        }
        // Even if the engine never called back, nothing may be left pending.
        playbackGeneration++
        queueFillJob?.cancel()
        queueFillJob = null
        estimatorJob?.cancel()
        estimatorJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        liveQueue.reset()
        queuedRecords.clear()
        paintRecords.clear()
        clearCoverArtCache()
        TtsStateHolder.clearWordPaint()
        if (st.sourceType != TtsSourceType.NONE || st.isActive || st.isPlaying ||
            st.bookTitle.isNotEmpty() || st.totalSentencesInChapter > 0
        ) {
            TtsStateHolder.clearSessionContent()
            TtsStateHolder.updateState { it.clearedForInactiveSession() }
        }
        cancelTtsNotification()
        MediaSessionArbiter.unregister(MediaSessionArbiter.OWNER_TTS)
        releaseAudioFocus()
        releaseWakeLock()
        // Rule 4 of the media-key invariant: never leave a session active after destroy.
        runCatching {
            mediaSession?.setMetadata(null)
            mediaSession?.setPlaybackState(
                PlaybackStateCompat.Builder()
                    .setState(PlaybackStateCompat.STATE_STOPPED, 0L, 0f)
                    .build()
            )
            mediaSession?.isActive = false
        }
        mediaSession?.release()
        runCatching { multiEnginePool?.shutdownAll(exceptInstance = tts) }
        multiEnginePool = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TtsPlaybackService"
        private const val NOTIFICATION_ID = 4101
        private const val PROGRESS_WRITE_INTERVAL_MS = 5_000L

        /**
         * How long a sentence may run before the paced estimator takes over. Engines
         * that report ranges do so within the first few words; waiting longer than this
         * leaves the first words unpainted on engines that do.
         */
        private const val RANGE_GRACE_MS = 350L

        /** Estimator tick. 80 ms is well inside the 15-paints-per-second budget. */
        private const val ESTIMATOR_TICK_MS = 80L

        /** Minimum gap between two real word paints (~15 per second). */
        private const val PAINT_MIN_INTERVAL_MS = 66L

        /** The two timing paths that can paint a word, named for the once-per-run log. */
        private const val PAINT_SOURCE_ENGINE = "engine"
        private const val PAINT_SOURCE_ESTIMATED = "estimated"

        const val ACTION_INIT_ENGINES = "com.example.tts.INIT_ENGINES"
        const val ACTION_PLAY_BOOK = "com.example.tts.PLAY_BOOK"
        const val ACTION_PLAY_SCRATCHPAD = "com.example.tts.PLAY_SCRATCHPAD"
        const val ACTION_TOGGLE_PLAY_PAUSE = "com.example.tts.TOGGLE_PLAY_PAUSE"
        const val ACTION_PAUSE = "com.example.tts.PAUSE"
        const val ACTION_RESUME = "com.example.tts.RESUME"
        const val ACTION_NEXT_SENTENCE = "com.example.tts.NEXT_SENTENCE"
        const val ACTION_PREV_SENTENCE = "com.example.tts.PREV_SENTENCE"
        const val ACTION_NEXT_CHAPTER = "com.example.tts.NEXT_CHAPTER"
        const val ACTION_PREV_CHAPTER = "com.example.tts.PREV_CHAPTER"
        const val ACTION_SET_RATE = "com.example.tts.SET_RATE"
        const val ACTION_SET_PITCH = "com.example.tts.SET_PITCH"
        const val ACTION_SET_ENGINE = "com.example.tts.SET_ENGINE"
        const val ACTION_SET_LANGUAGE = "com.example.tts.SET_LANGUAGE"
        const val ACTION_SET_VOICE = "com.example.tts.SET_VOICE"
        const val ACTION_SET_SLEEP_TIMER = "com.example.tts.SET_SLEEP_TIMER"
        const val ACTION_SET_FLOATING_POPUP = "com.example.tts.SET_FLOATING_POPUP"
        const val ACTION_TEMP_HIDE_FLOATING = "com.example.tts.TEMP_HIDE_FLOATING"
        const val ACTION_TEST_SPEAK = "com.example.tts.TEST_SPEAK"
        /** Turn per-character voices on or off. */
        const val ACTION_SET_MULTI_VOICE = "com.example.tts.SET_MULTI_VOICE"
        /** Re-read the disabled-engine list and rebuild the engine list. */
        const val ACTION_RELOAD_ENGINES = "com.example.tts.RELOAD_ENGINES"
        /** Speak one character's sample through their own engine, without moving the book. */
        const val ACTION_TEST_CHARACTER_VOICE = "com.example.tts.TEST_CHARACTER_VOICE"
        /** Run the offline attribution engine on the chapter on screen. */
        const val ACTION_REANALYZE_CHAPTER_CAST = "com.example.tts.REANALYZE_CHAPTER_CAST"
        /** Forget the cached script and cast, so the next sentence reloads them. */
        const val ACTION_RELOAD_CAST = "com.example.tts.RELOAD_CAST"

        const val EXTRA_RATE_OFFSET = "rate_offset"
        const val EXTRA_VOICE_LOCAL = "voice_local"
        const val EXTRA_ENGINE_LOCAL = "engine_local"
        const val ACTION_STOP = "com.example.tts.STOP"
        const val ACTION_DISMISS_PAUSED = "com.example.tts.DISMISS_PAUSED"

        const val EXTRA_SENTENCE_INDEX = "sentence_index"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_FLOAT = "float_val"
        const val EXTRA_INT = "int_val"
        const val EXTRA_STRING = "string_val"
        const val EXTRA_LOCALE = "locale_val"
        const val EXTRA_BOOL = "bool_val"

        fun sendAction(context: Context, action: String, extras: (Intent.() -> Unit)? = null) {
            val intent = Intent(context, TtsPlaybackService::class.java).setAction(action)
            extras?.invoke(intent)
            val needsForeground = action == ACTION_PLAY_BOOK ||
                action == ACTION_PLAY_SCRATCHPAD ||
                action == ACTION_RESUME ||
                action == ACTION_TOGGLE_PLAY_PAUSE ||
                action == ACTION_NEXT_SENTENCE ||
                action == ACTION_PREV_SENTENCE ||
                action == ACTION_NEXT_CHAPTER ||
                action == ACTION_PREV_CHAPTER
            if (needsForeground) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                runCatching { context.startService(intent) }
            }
        }
    }
}

internal fun shouldReinitTtsOnEngineListReload(
    hasInitializedEngine: Boolean,
    isEngineReady: Boolean,
    selectedEnginePackage: String,
    activeEnginePackage: String,
    resolvedDefaultEnginePackage: String,
    disabledEngines: Set<String>
): Boolean {
    if (!hasInitializedEngine || !isEngineReady) return true
    val currentRunningPkg = activeEnginePackage.ifBlank { resolvedDefaultEnginePackage }
    if (currentRunningPkg.isBlank()) return true
    if (currentRunningPkg in disabledEngines) return true
    if (selectedEnginePackage.isNotBlank() &&
        selectedEnginePackage !in disabledEngines &&
        selectedEnginePackage != currentRunningPkg
    ) {
        return true
    }
    return false
}
