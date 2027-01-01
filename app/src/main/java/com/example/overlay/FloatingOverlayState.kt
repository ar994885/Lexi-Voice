package com.example.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.provider.Settings
import com.example.MainActivity
import com.example.audiobook.M4bPlaybackService
import com.example.audiobook.M4bPlayerStateHolder
import com.example.data.prefs.FloatingAppearanceMode
import com.example.data.prefs.FloatingOverlaySettings
import com.example.data.prefs.PreferencesRepository
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsSourceType
import com.example.tts.TtsStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class UnifiedOverlaySource {
    NONE,
    TTS,
    AUDIOBOOK
}

data class ResolvedOverlayColors(
    val backgroundArgb: Int,
    val borderArgb: Int,
    val borderWidthDp: Int,
    val primaryTextArgb: Int,
    val secondaryIconArgb: Int
)

object OverlayStyleHelper {
    fun resolveColors(settings: FloatingOverlaySettings): ResolvedOverlayColors {
        val bgArgb: Int
        val borderArgb: Int
        val borderWidthDp: Int
        if (settings.appearanceMode == FloatingAppearanceMode.CUSTOM) {
            bgArgb = settings.backgroundColorArgb
            borderArgb = settings.borderColorArgb
            borderWidthDp = settings.borderWidthDp.coerceIn(0, 2)
        } else {
            bgArgb = 0xE61E1E24.toInt()
            borderArgb = 0x33FFFFFF
            borderWidthDp = 1
        }

        val a = AndroidColor.alpha(bgArgb)
        val r = AndroidColor.red(bgArgb) / 255.0
        val g = AndroidColor.green(bgArgb) / 255.0
        val b = AndroidColor.blue(bgArgb) / 255.0
        val luminance = 0.299 * r + 0.587 * g + 0.114 * b
        val isLightOpaque = (a >= 110) && (luminance >= 0.55)

        return ResolvedOverlayColors(
            backgroundArgb = bgArgb,
            borderArgb = borderArgb,
            borderWidthDp = borderWidthDp,
            primaryTextArgb = if (isLightOpaque) 0xFF1A1A22.toInt() else 0xFFF5F5F7.toInt(),
            secondaryIconArgb = if (isLightOpaque) 0xFF4F5260.toInt() else 0xFFB8BCC8.toInt()
        )
    }
}

data class FloatingOverlayConfig(
    val isVisible: Boolean = false,
    val isTemporarilyHidden: Boolean = false,
    /**
     * True while a screen that draws its own transport is on screen: the reader's docked
     * bar, Quick Listen's docked bar, or the audiobook player. That is the only thing that
     * hides the floating bubble — one player surface per screen, never two.
     *
     * This replaces the redesign's `readerActive` + `appInForeground` pair. Those two hid
     * the bubble whenever the app was in front and then picked a different surface per
     * screen; the original bubble floated over everything, the app included, and the only
     * thing it ever deferred to was another transport already on the screen.
     */
    val playerSurfaceActive: Boolean = false,
    /**
     * True while LexiVoice itself is in front. Bookkeeping only: the bubble is not hidden
     * by it any more, because the original bubble was a system overlay that drew over its
     * own app too.
     */
    val appInForeground: Boolean = false,
    /** Whether Android currently allows the system bubble. Refreshed on start/resume. */
    val overlayPermission: Boolean = false,
    val lastActiveSource: UnifiedOverlaySource = UnifiedOverlaySource.NONE,
    /**
     * Where the in-app popup was left, in px from its anchor. Held here rather than in the
     * composition so it survives leaving the screen, rotation and process death — the popup
     * used to remount at the default offset, which is the corner the docked mini bar
     * occupies, so it read as the same player jumping about (Phase 13, bug 3).
     */
    val popupOffsetX: Float = 24f,
    val popupOffsetY: Float = 140f,
    val popupMinimised: Boolean = false,
    val popupBubbleOffsetX: Float = 24f,
    val popupBubbleOffsetY: Float = 220f
)

data class FloatingOverlayState(
    /**
     * What the user asked for, regardless of where they are: the overlay setting is on.
     * In-app surfaces read this. [isVisible] additionally requires the service to be
     * running and no other transport on the screen.
     */
    val userEnabled: Boolean = true,
    val isVisible: Boolean = false,
    val masterEnabled: Boolean = true,
    val isTemporarilyHidden: Boolean = false,
    /**
     * True while a screen is drawing its own transport. The in-app fallback popup reads
     * this so it never sits on top of a docked bar or the full player.
     */
    val playerSurfaceActive: Boolean = false,
    val activeSource: UnifiedOverlaySource = UnifiedOverlaySource.NONE,
    val isPlaying: Boolean = false,
    val displayText: String = "Tap Play to speak",
    val subtitleText: String = "",
    val bookId: Long = -1L,
    val audiobookId: Long = -1L,
    val chapterIndex: Int = 0,
    val sentenceIndex: Int = 0,
    val appearanceSettings: FloatingOverlaySettings = FloatingOverlaySettings(),
    /** Reactive permission state; the popup and permission prompt must update without a master-toggle. */
    val overlayPermission: Boolean = false
)

/**
 * Pure policy for D4: a competing player surface only suppresses the system overlay
 * while a foreground Activity is actually visible on screen. When the user switches to
 * Home, Recents, or another app, Compose routes remain alive and keep their registered
 * surface keys even though nothing is drawn on screen.
 */
internal fun resolveOverlaySuppression(
    appInForeground: Boolean,
    playerSurfaceActive: Boolean
): Boolean = appInForeground && playerSurfaceActive

internal fun resolveBubbleVisible(
    userEnabled: Boolean,
    serviceVisible: Boolean,
    appInForeground: Boolean,
    playerSurfaceActive: Boolean
): Boolean = userEnabled && serviceVisible && !resolveOverlaySuppression(appInForeground, playerSurfaceActive)

object FloatingOverlayController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val config = MutableStateFlow(FloatingOverlayConfig())
    private val serviceReconciler = OverlayServiceReconciler()
    private val appearanceFlow = MutableStateFlow(FloatingOverlaySettings())
    /** Screens currently drawing their own transport; see [setPlayerSurface]. */
    private val playerSurfaces = MutableStateFlow<Set<String>>(emptySet())
    private var prefsCollectorJob: Job? = null
    private var prefsRepoRef: PreferencesRepository? = null
    val state: StateFlow<FloatingOverlayState> = combine(
        TtsStateHolder.state,
        M4bPlayerStateHolder.state,
        config,
        appearanceFlow
    ) { tts, m4b, cfg, appearance ->
        val resolvedSource = when {
            tts.isPlaying -> UnifiedOverlaySource.TTS
            m4b.isPlaying -> UnifiedOverlaySource.AUDIOBOOK
            cfg.lastActiveSource == UnifiedOverlaySource.AUDIOBOOK && m4b.isActive -> UnifiedOverlaySource.AUDIOBOOK
            cfg.lastActiveSource == UnifiedOverlaySource.TTS && tts.isActive -> UnifiedOverlaySource.TTS
            m4b.isActive -> UnifiedOverlaySource.AUDIOBOOK
            tts.isActive || tts.sourceType != TtsSourceType.NONE -> UnifiedOverlaySource.TTS
            else -> UnifiedOverlaySource.NONE
        }

        // One user-facing switch (9.2, bug 3). The in-app surfaces — the docked mini bar
        // and the floating popup — read this, so they no longer depend on a second flag
        // that only the reader's sheet could set.
        val userEnabled = appearance.masterEnabled
        // Only suppress the floating bubble while a competing transport surface is actually visible
        // in a foreground activity (D4). When the app moves to Home/Recents/another app, Compose
        // routes remain alive and keep their playerSurfaces keys even though nothing is on screen.
        val effectivePlayerSurfaceActive = resolveOverlaySuppression(
            appInForeground = cfg.appInForeground,
            playerSurfaceActive = cfg.playerSurfaceActive
        )
        val bubbleVisible = userEnabled && cfg.isVisible && !effectivePlayerSurfaceActive

        when (resolvedSource) {
            UnifiedOverlaySource.AUDIOBOOK -> {
                val chapterName = m4b.chapters.getOrNull(m4b.currentChapterIndex)?.title.orEmpty()
                val text = m4b.activeSyncText.ifBlank {
                    chapterName.ifBlank { m4b.title.ifBlank { "Audiobook Ready" } }
                }
                FloatingOverlayState(
                    userEnabled = userEnabled,
                    isVisible = bubbleVisible,
                    masterEnabled = appearance.masterEnabled,
                    // Only the user's own collapse hides it; a screen's transport is
                    // handled by playerSurfaceActive, not by faking a collapse.
                    isTemporarilyHidden = cfg.isTemporarilyHidden,
                    playerSurfaceActive = effectivePlayerSurfaceActive,
                    activeSource = UnifiedOverlaySource.AUDIOBOOK,
                    isPlaying = m4b.isPlaying,
                    displayText = text,
                    subtitleText = m4b.title,
                    audiobookId = m4b.audiobookId,
                    chapterIndex = m4b.activeSyncChapterIndex.takeIf { m4b.hasSyncedEpub } ?: m4b.currentChapterIndex,
                    sentenceIndex = m4b.activeSyncSentenceIndex.coerceAtLeast(0),
                    appearanceSettings = appearance,
                    overlayPermission = cfg.overlayPermission
                )
            }
            UnifiedOverlaySource.TTS -> {
                val text = tts.currentSentenceText.ifBlank {
                    tts.currentParagraphText.ifBlank {
                        tts.chapterTitle.ifBlank { tts.bookTitle.ifBlank { "Tap Play to speak" } }
                    }
                }
                FloatingOverlayState(
                    userEnabled = userEnabled,
                    isVisible = bubbleVisible,
                    masterEnabled = appearance.masterEnabled,
                    // Only the user's own collapse hides it; a screen's transport is
                    // handled by playerSurfaceActive, not by faking a collapse.
                    isTemporarilyHidden = cfg.isTemporarilyHidden,
                    playerSurfaceActive = effectivePlayerSurfaceActive,
                    activeSource = UnifiedOverlaySource.TTS,
                    isPlaying = tts.isPlaying,
                    displayText = text,
                    subtitleText = tts.bookTitle,
                    bookId = tts.bookId,
                    chapterIndex = tts.chapterIndex,
                    sentenceIndex = tts.sentenceIndex,
                    appearanceSettings = appearance,
                    overlayPermission = cfg.overlayPermission
                )
            }
            UnifiedOverlaySource.NONE -> {
                FloatingOverlayState(
                    userEnabled = userEnabled,
                    isVisible = bubbleVisible,
                    masterEnabled = appearance.masterEnabled,
                    // Only the user's own collapse hides it; a screen's transport is
                    // handled by playerSurfaceActive, not by faking a collapse.
                    isTemporarilyHidden = cfg.isTemporarilyHidden,
                    playerSurfaceActive = effectivePlayerSurfaceActive,
                    activeSource = UnifiedOverlaySource.NONE,
                    isPlaying = false,
                    displayText = "Open an EPUB or Audiobook to play",
                    appearanceSettings = appearance,
                    overlayPermission = cfg.overlayPermission
                )
            }
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = FloatingOverlayState()
    )

    fun attachPreferences(prefsRepo: PreferencesRepository) {
        prefsRepoRef = prefsRepo
        prefsCollectorJob?.cancel()
        prefsCollectorJob = scope.launch {
            prefsRepo.floatingOverlaySettings.collect { settings ->
                appearanceFlow.value = settings
            }
        }
    }

    @Synchronized
    fun setMasterEnabled(context: Context, enabled: Boolean) {
        appearanceFlow.update { it.copy(masterEnabled = enabled) }
        prefsRepoRef?.let { repo ->
            scope.launch {
                repo.updateFloatingOverlaySettings { it.copy(masterEnabled = enabled) }
            }
        }
        setVisibleInternal(context, enabled)
    }

    /**
     * Called when playback starts (TTS or audiobook). Starts the system bubble when the
     * user's switch is on and the permission is granted — and does nothing otherwise,
     * because [setVisible] would turn the switch on by itself and this must not.
     *
     * Before 9.2 nothing set `isVisible` at playback start, so a user who enabled the
     * feature where Settings advertises it got a bubble that could never appear.
     */
    @Synchronized
    fun onPlaybackStarted(context: Context) {
        if (!appearanceFlow.value.masterEnabled) return
        // No permission gate: the intent to show is independent of who can draw it. The
        // system bubble needs the overlay permission, the in-app popup does not, and both
        // read the same flag — so a device without the permission still gets a player.
        setVisibleInternal(context, true)
    }

    /**
     * Reconcile on every permission refresh, not just on a change to the permission bit.
     * A bubble requested before a grant is not the same thing as an already-started service;
     * a previously rejected or destroyed service may also need another attempt on resume.
     * This never changes the user's visibility/collapse preference or playback state.
     */
    @Synchronized
    fun refreshOverlayPermission(context: Context) {
        val granted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        config.update { it.copy(overlayPermission = granted) }
        serviceReconciler.reconcile(
            masterEnabled = appearanceFlow.value.masterEnabled,
            visibilityRequested = config.value.isVisible,
            permissionGranted = granted
        ) { command ->
            runCatching {
                val intent = Intent(context, FloatingOverlayService::class.java)
                when (command) {
                    OverlayServiceReconciler.Command.SHOW ->
                        context.startService(intent.setAction(FloatingOverlayService.ACTION_SHOW)) != null
                    OverlayServiceReconciler.Command.HIDE -> {
                        // stopService never starts a new service after permission is revoked.
                        context.stopService(intent)
                        true
                    }
                }
            }.getOrDefault(false)
        }
    }

    internal fun onSystemOverlayServiceDestroyed() = serviceReconciler.onServiceDestroyed()

    /** Notification Stop is a deliberate dismissal, not a permission or playback change. */
    @Synchronized
    internal fun onSystemOverlayDismissedByUser() {
        updateVisibilityRequest(false)
    }

    /** True when the user's switch is on but Android has not granted the overlay. */
    fun needsOverlayPermission(context: Context): Boolean =
        appearanceFlow.value.masterEnabled && !Settings.canDrawOverlays(context)

    /** Persists where the user dragged the in-app popup (or its minimised bubble). */
    fun setPopupOffset(x: Float, y: Float, minimised: Boolean) {
        config.update {
            if (minimised) it.copy(popupBubbleOffsetX = x, popupBubbleOffsetY = y)
            else it.copy(popupOffsetX = x, popupOffsetY = y)
        }
    }

    /** Where the popup should start this time: the last position, not the default. */
    fun popupOffset(minimised: Boolean): Pair<Float, Float> = with(config.value) {
        if (minimised) popupBubbleOffsetX to popupBubbleOffsetY else popupOffsetX to popupOffsetY
    }

    fun markActiveSource(source: UnifiedOverlaySource) {
        if (source == UnifiedOverlaySource.NONE) return
        config.update { it.copy(lastActiveSource = source) }
    }

    @Synchronized
    fun setVisible(context: Context, visible: Boolean) {
        if (visible && !appearanceFlow.value.masterEnabled) {
            appearanceFlow.update { it.copy(masterEnabled = true) }
            prefsRepoRef?.let { repo ->
                scope.launch {
                    repo.updateFloatingOverlaySettings { it.copy(masterEnabled = true) }
                }
            }
        }
        setVisibleInternal(context, visible)
    }

    private fun setVisibleInternal(context: Context, visible: Boolean) {
        updateVisibilityRequest(visible)
        refreshOverlayPermission(context)
    }

    private fun updateVisibilityRequest(visible: Boolean) {
        // Repeated playback callbacks preserve the user's explicit collapse. The system
        // service is reconciled separately, including when this request is already true.
        if (visible && config.value.isVisible) return
        config.update {
            it.copy(
                isVisible = visible,
                isTemporarilyHidden = false
            )
        }
        val effective = appearanceFlow.value.masterEnabled && visible
        TtsStateHolder.updateState {
            it.copy(floatingPopupVisible = effective, floatingPopupTemporarilyHidden = false)
        }
    }

    /**
     * A screen's claim on the bubble, keyed so two screens in a navigation transition
     * cannot clear each other's claim: each caller registers its own key and removes it
     * when it leaves. While any key is held the bubble stays down, because that screen is
     * already drawing a transport of its own.
     */
    fun setPlayerSurface(key: String, active: Boolean) {
        val next = if (active) {
            playerSurfaces.value + key
        } else {
            playerSurfaces.value - key
        }
        if (next == playerSurfaces.value) return
        playerSurfaces.value = next
        config.update { it.copy(playerSurfaceActive = next.isNotEmpty()) }
    }

    /**
     * Whether LexiVoice is in front. Bookkeeping only since the bubble was restored to the
     * original behaviour: it drew over its own app then, and it does so again, so this flag
     * no longer hides anything. Kept because the activity counter is a useful process fact
     * and because removing a public flag from a controller is a wider change than this one.
     */
    fun setAppActive(active: Boolean) {
        config.update { it.copy(appInForeground = active) }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        config.update { it.copy(isTemporarilyHidden = hidden) }
        TtsStateHolder.updateState { it.copy(floatingPopupTemporarilyHidden = hidden) }
    }

    fun togglePlayPause(context: Context) {
        when (state.value.activeSource) {
            UnifiedOverlaySource.AUDIOBOOK -> {
                M4bPlaybackService.sendAction(context, M4bPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
            }
            UnifiedOverlaySource.TTS -> {
                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
            }
            UnifiedOverlaySource.NONE -> {
                val m4b = M4bPlayerStateHolder.state.value
                val tts = TtsStateHolder.state.value
                when {
                    m4b.audiobookId > 0L -> M4bPlaybackService.sendAction(context, M4bPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
                    tts.bookId > 0L -> TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
                }
            }
        }
    }

    fun skipPrevious(context: Context) {
        when (state.value.activeSource) {
            UnifiedOverlaySource.AUDIOBOOK -> {
                M4bPlaybackService.sendAction(context, M4bPlaybackService.ACTION_PREV_SENTENCE)
            }
            UnifiedOverlaySource.TTS -> {
                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_PREV_SENTENCE)
            }
            UnifiedOverlaySource.NONE -> Unit
        }
    }

    fun skipNext(context: Context) {
        when (state.value.activeSource) {
            UnifiedOverlaySource.AUDIOBOOK -> {
                M4bPlaybackService.sendAction(context, M4bPlaybackService.ACTION_NEXT_SENTENCE)
            }
            UnifiedOverlaySource.TTS -> {
                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_NEXT_SENTENCE)
            }
            UnifiedOverlaySource.NONE -> Unit
        }
    }

    fun buildDeepLinkIntent(context: Context, snapshot: FloatingOverlayState = state.value): Intent {
        return Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OVERLAY_SOURCE, snapshot.activeSource.name)
            putExtra(EXTRA_BOOK_ID, snapshot.bookId)
            putExtra(EXTRA_AUDIOBOOK_ID, snapshot.audiobookId)
            putExtra(EXTRA_CHAPTER_INDEX, snapshot.chapterIndex)
            putExtra(EXTRA_SENTENCE_INDEX, snapshot.sentenceIndex)
        }
    }

    const val EXTRA_OVERLAY_SOURCE = "extra_overlay_source"
    const val EXTRA_BOOK_ID = "extra_overlay_book_id"
    const val EXTRA_AUDIOBOOK_ID = "extra_overlay_audiobook_id"
    const val EXTRA_CHAPTER_INDEX = "extra_overlay_chapter_index"
    const val EXTRA_SENTENCE_INDEX = "extra_overlay_sentence_index"
}
