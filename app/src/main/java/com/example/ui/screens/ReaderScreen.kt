package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.attribution.CastVerificationPack
import com.example.attribution.CharacterCastJsonStore
import com.example.data.repo.WholeBookCastStateHolder
import com.example.export.ExportChaptersActivity
import com.example.export.ExportStateHolder
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsSourceType
import com.example.tts.TtsStateHolder
import com.example.overlay.FloatingOverlayController
import com.example.ui.ReaderViewModel
import com.example.ui.ReaderUiState
import com.example.ui.components.BookmarksAndHighlightsSheet
import com.example.attribution.ChapterScriptSharePack
import com.example.ui.components.CharacterCastSheet
import com.example.ui.components.ChapterPullDirection
import com.example.ui.components.CustomCssEditorDialog
import com.example.ui.components.CustomThemeCreatorDialog
import com.example.ui.components.EpubWebView
import com.example.ui.components.InBookSearchSheet
import com.example.ui.components.ReaderAppearanceBottomBar
import com.example.ui.components.ReaderAudioPlayerDockedBar
import com.example.ui.components.ReaderControlSheet
import com.example.ui.components.ReaderMiscSheet
import com.example.data.prefs.ReaderMode
import com.example.ui.components.PagedReader
import com.example.ui.components.SeamlessChapterBannerHoldMs
import com.example.ui.components.SeamlessChapterTransitionBanner
import com.example.ui.components.ReaderPullRing
import com.example.ui.components.chapterPullOffsetDp
import com.example.ui.components.ReaderSettingsHubSheet
import com.example.ui.components.ReaderSettingsPanel
import com.example.ui.components.ReaderTypographySheet
import com.example.ui.components.TextSelectionActionBar
import com.example.ui.components.TextSelectionRectInfo
import com.example.ui.components.TtsControlsModalSheet
import com.example.ui.components.isSafeExternalUrl
import com.example.ui.theme.ReaderThemeMode
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    bookId: Long,
    viewModel: ReaderViewModel,
    onBack: () -> Unit,
    onOpenPronunciationRules: (Long) -> Unit = {},
    onOpenAudiobook: (Long) -> Unit = {},
    onOpenBookDetails: (Long) -> Unit = {},
    onExportEditedBook: (Long) -> Unit = {},
    onRegisterVolumeKeyHandler: (((Int) -> Boolean)?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = context.applicationContext as LexiVoiceApplication
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val readerSessionId = remember(bookId) { System.nanoTime() }
    val observedUiState by viewModel.uiState.collectAsStateWithLifecycle()
    // MainActivity owns this ViewModel; reopening the route must not seed
    // from its previous, stale BookEntity before openBook returns fresh data.
    val uiState by rememberUpdatedState(
        observedUiState.takeIf { it.readerSessionId == readerSessionId } ?: ReaderUiState()
    )
    val readerSettings by viewModel.readerSettings.collectAsStateWithLifecycle()
    val importedCustomFonts by viewModel.importedCustomFonts.collectAsStateWithLifecycle()
    val allBookmarksAndHighlights by viewModel.bookmarksAndHighlights.collectAsStateWithLifecycle(initialValue = emptyList())
    val ttsState by TtsStateHolder.state.collectAsStateWithLifecycle()
    val exportProgress by ExportStateHolder.state.collectAsStateWithLifecycle()

    val bookFileKey = uiState.book?.fileKey.orEmpty()
    val linkedAudiobooks by remember(bookFileKey) {
        if (bookFileKey.isNotBlank()) {
            app.audiobookRepository.observeAudiobooksForEpub(bookFileKey)
        } else {
            flowOf(emptyList())
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryAudiobook = linkedAudiobooks.firstOrNull()

    val castCandidates by viewModel.castCandidates.collectAsStateWithLifecycle()
    val wholeBookScan by WholeBookCastStateHolder.state.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()

    var showTocSheet by remember { mutableStateOf(false) }
    var showSearchSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showEditedTermsSheet by remember { mutableStateOf(false) }
    var termPrefill by remember { mutableStateOf("") }
    val editedTerms by viewModel.editedTerms.collectAsStateWithLifecycle()
    // Chapter-pull gesture feedback: direction, tension, and the brief commit spin.
    var pullDirection by remember { mutableIntStateOf(0) }
    var pullProgress by remember { mutableFloatStateOf(0f) }
    var pullCommitting by remember { mutableStateOf(false) }
    var pullThresholdClicked by remember { mutableStateOf(false) }
    val pullHaptics = LocalHapticFeedback.current
    // This is a visual translation, never padding/reflow. The reader retains
    // the same viewport size, sentence positions and scroll extent.
    val pullPaperOffsetDp by animateFloatAsState(
        targetValue = if (readerSettings.readingMode == ReaderMode.SCROLL)
            chapterPullOffsetDp(pullDirection, pullProgress) else 0f,
        animationSpec = tween(if (pullDirection == 0) 180 else 36),
        label = "chapterPullPaper"
    )
    // Title of the chapter just crossed into, held for the bubble's lifetime.
    // Null means no bubble; the timer below clears it back to null.
    var seamlessBannerTitle by remember { mutableStateOf<String?>(null) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showReaderSettingsHub by remember { mutableStateOf(false) }
    var showReaderControlSheet by remember { mutableStateOf(false) }
    var showReaderMiscSheet by remember { mutableStateOf(false) }
    var noteTargetId by remember { mutableStateOf<Long?>(null) }
    var noteDraftOpen by remember { mutableStateOf(false) }
    var noteDraftImage by remember { mutableStateOf("") }
    var noteImageBase64 by remember { mutableStateOf("") }
    var showCustomCssDialog by remember { mutableStateOf(false) }
    var showCustomThemeDialog by remember { mutableStateOf(false) }
    var pendingVerificationDiff by remember { mutableStateOf<CastVerificationPack.DiffResult.Ready?>(null) }
    var pendingChapterScriptDiff by remember { mutableStateOf<ChapterScriptSharePack.ImportResult.Ready?>(null) }
    val castImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.parseVerificationImport(uri) { result ->
                when (result) {
                    is CastVerificationPack.DiffResult.Ready -> {
                        pendingVerificationDiff = result
                    }
                    is CastVerificationPack.DiffResult.Invalid -> {
                        Toast.makeText(context, result.error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
    val chapterScriptImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.parseChapterAiImport(uri) { result ->
                when (result) {
                    is ChapterScriptSharePack.ImportResult.Ready -> {
                        pendingChapterScriptDiff = result
                    }
                    is ChapterScriptSharePack.ImportResult.Invalid -> {
                        Toast.makeText(context, result.error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importCustomFont(context, it) }
    }
    val noteImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val encoded = withContext(Dispatchers.IO) {
                    com.example.ui.components.NoteImages.encode(context, uri)
                }
                if (encoded.isNotBlank()) noteImageBase64 = encoded
            }
        }
    }
    var showTtsSheet by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showAudioPlayerBar by remember { mutableStateOf(false) }
    var showReaderChrome by remember { mutableStateOf(true) }
    var currentPage by remember(uiState.currentChapterIndex) { mutableIntStateOf(0) }
    var totalPages by remember(uiState.currentChapterIndex) { mutableIntStateOf(1) }
    // Page jumps and volume-key turns belong to the document/mode where
    // they were issued. Never replay a slider jump when a chapter loads.
    var targetPageTrigger by remember(bookId, uiState.currentChapterIndex, readerSettings.readingMode) {
        mutableStateOf<Pair<Int, Long>?>(null)
    }
    var pageFlipTrigger by remember(bookId, uiState.currentChapterIndex, readerSettings.readingMode) {
        mutableStateOf<Pair<Int, Long>?>(null)
    }
    var webActionTrigger by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var targetAnchorTrigger by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var selectedWordForRule by remember(bookId, uiState.currentChapterIndex) { mutableStateOf("") }
    var selectedSentenceForAction by remember(bookId, uiState.currentChapterIndex) { mutableIntStateOf(-1) }
    var selectionRectInfo by remember(bookId, uiState.currentChapterIndex) { mutableStateOf(TextSelectionRectInfo()) }
    var webViewContainerSize by remember { mutableStateOf(IntSize.Zero) }
    var selectionPillSize by remember { mutableStateOf(IntSize.Zero) }
    var showQuickRuleDialog by remember { mutableStateOf(false) }
    // Seeds are delivered by the current open request. Including the
    // loaded book key handles a saved chapter whose index is also the loading
    // placeholder (0). Subsequent chapter navigation explicitly supplies zero.
    var latestScrollY by rememberSaveable(readerSessionId, uiState.book?.id, uiState.currentChapterIndex) {
        mutableIntStateOf(uiState.initialScrollOffset)
    }
    var chapterProgressRatio by rememberSaveable(readerSessionId, uiState.book?.id, uiState.currentChapterIndex) {
        mutableFloatStateOf(uiState.initialPagedRatio)
    }
    var viewportPresented by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, readerSettings.readingMode) {
        mutableStateOf(false)
    }
    var chapterPresented by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex) {
        mutableStateOf(false)
    }
    var lastReaderMode by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex) {
        mutableStateOf(readerSettings.readingMode)
    }
    // A fractional jump belongs to the chapter it was issued for.
    var scrollFractionTrigger by remember(bookId, uiState.currentChapterIndex, readerSettings.readingMode) { mutableStateOf<Pair<Float, Long>?>(null) }
    // Phase 15.2 — following the spoken sentence. One flag drives both the scroll and the
    // dimming, so the page can never be following in one sense and not the other.
    var followEnabled by remember(bookId) { mutableStateOf(false) }
    var pagedVisibleSentence by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, readerSettings.readingMode) {
        mutableIntStateOf(-1)
    }
    // Never replay the previous chapter's sentence index when a new document becomes ready.
    var followTrigger by remember(bookId, uiState.currentChapterIndex) { mutableStateOf<Pair<Int, Long>?>(null) }
    var showAudiobookAvailablePrompt by remember(bookId) { mutableStateOf(false) }
    var promptedAudiobookForSession by remember(bookId) { mutableStateOf(false) }
    var pendingTtsActionDuringExport by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingExternalUrl by remember { mutableStateOf<String?>(null) }
    var showFinishBookDialog by remember { mutableStateOf(false) }

    val clearTextSelection: () -> Unit = {
        selectedWordForRule = ""
        selectedSentenceForAction = -1
        selectionRectInfo = TextSelectionRectInfo()
        webActionTrigger = "CLEAR_SELECTION" to System.nanoTime()
    }

    var wasLifecyclePaused by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> wasLifecyclePaused = true
                Lifecycle.Event.ON_RESUME -> {
                    if (wasLifecyclePaused) {
                        wasLifecyclePaused = false
                        viewModel.reloadCurrentChapterForRules()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Neighbours for Paged mode's chapter peel. Empty until the preload lands, which is
    // fine: the engine refuses a peel it has no page for.
    val bookCharacters by viewModel.bookCharacters.collectAsStateWithLifecycle()
    val isAnalyzingCast by viewModel.isAnalyzingCast.collectAsStateWithLifecycle()
    val narrativeConfig by viewModel.narrativeConfig.collectAsStateWithLifecycle()
    val castingError by viewModel.castingError.collectAsStateWithLifecycle()
    var showCharacterCastSheet by remember { mutableStateOf(false) }

    val prevChapterNeighbor by viewModel.prevChapterNeighbor.collectAsStateWithLifecycle()
    val nextChapterNeighbor by viewModel.nextChapterNeighbor.collectAsStateWithLifecycle()

    val chapterHighlights = remember(allBookmarksAndHighlights, uiState.currentChapterIndex) {
        allBookmarksAndHighlights.filter {
            it.chapterIndex == uiState.currentChapterIndex && it.type == "HIGHLIGHT"
        }
    }
    val chapterHasBookmark = remember(allBookmarksAndHighlights, uiState.currentChapterIndex) {
        allBookmarksAndHighlights.any {
            it.chapterIndex == uiState.currentChapterIndex && it.type == "BOOKMARK"
        }
    }

    // Apply per-reader brightness preference and restore system brightness when leaving ReaderScreen
    val brightnessPref = readerSettings.brightnessLevel
    DisposableEffect(view, brightnessPref) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = if (brightnessPref < 0f) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                brightnessPref.coerceIn(0.05f, 1.0f)
            }
            window.attributes = lp
        }
        onDispose { }
    }
    DisposableEffect(view) {
        onDispose {
            val window = view.context.findActivity()?.window
            if (window != null) {
                val lp = window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        }
    }

    // Volume Key Page Turning
    DisposableEffect(readerSettings.volumeKeysTurnPages, bookId, uiState.currentChapterIndex, readerSettings.readingMode) {
        if (readerSettings.volumeKeysTurnPages) {
            onRegisterVolumeKeyHandler { keyCode ->
                when (keyCode) {
                    KeyEvent.KEYCODE_VOLUME_DOWN -> {
                        followEnabled = false
                        pageFlipTrigger = 1 to System.nanoTime()
                        true
                    }
                    KeyEvent.KEYCODE_VOLUME_UP -> {
                        followEnabled = false
                        pageFlipTrigger = -1 to System.nanoTime()
                        true
                    }
                    else -> false
                }
            }
        } else {
            onRegisterVolumeKeyHandler(null)
        }
        onDispose {
            onRegisterVolumeKeyHandler(null)
        }
    }

    // The reader's docked bar is a transport of its own, so the floating bubble stands
    // down for exactly as long as that bar is on screen. Hide the bar (the X, or the
    // centre tap) and the bubble is free to come back.
    DisposableEffect(showAudioPlayerBar) {
        FloatingOverlayController.setPlayerSurface("reader_docked_bar", showAudioPlayerBar)
        onDispose { FloatingOverlayController.setPlayerSurface("reader_docked_bar", false) }
    }

    // Back is not the only way out. Swiping the app away never runs BackHandler, so the
    // position was never written and the next cold open started at the top of the chapter.
    // ON_STOP is the last callback a swipe reliably delivers.
    val readerLifecycleOwner = LocalLifecycleOwner.current
    // Navigation can resize an outgoing WebView while its route is still
    // composed. The last visible location, not those exit-time callbacks,
    // is the bookmark. Freeze synchronously before leaving or pausing.
    var viewportFrozen by remember(readerSessionId) { mutableStateOf(false) }
    val flushViewport by rememberUpdatedState<() -> Unit>({
        if (!viewportFrozen && viewportPresented && !uiState.isLoading && uiState.book?.id == bookId) {
            viewModel.saveScrollProgress(if (readerSettings.readingMode == ReaderMode.SCROLL) latestScrollY else 0)
            viewModel.flushPagedRatio(chapterProgressRatio)
        }
    })
    val freezeViewport by rememberUpdatedState<() -> Unit>({
        if (!viewportFrozen) {
            flushViewport()
            viewportFrozen = true
        }
    })
    DisposableEffect(readerLifecycleOwner, readerSessionId) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> freezeViewport()
                Lifecycle.Event.ON_RESUME -> viewportFrozen = false
                else -> Unit
            }
        }
        readerLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { readerLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(readerSettings.readingMode) {
        pullDirection = 0
        pullProgress = 0f
        pullCommitting = false
        pullThresholdClicked = false
    }

    LaunchedEffect(pullCommitting) {
        if (pullCommitting) {
            kotlinx.coroutines.delay(280)
            pullCommitting = false
        }
    }

    // Entering Continuous Flow with a ratio in hand means Paged mode left off partway
    // through the chapter: scroll there. Entering Paged does the same in reverse through
    // initialProgressRatio, so both directions agree on one number.
    LaunchedEffect(readerSettings.readingMode, uiState.book?.id, uiState.currentChapterIndex) {
        val changedMode = lastReaderMode != readerSettings.readingMode
        if (changedMode && readerSettings.readingMode == ReaderMode.SCROLL && chapterProgressRatio > 0f) {
            scrollFractionTrigger = chapterProgressRatio to System.nanoTime()
        }
        lastReaderMode = readerSettings.readingMode
    }

    // The bubble is time-boxed, not event-boxed: whatever sets a title, it goes
    // away 1.8 s later. Re-setting a title restarts the effect, so a fast pair of
    // transitions shows the latest chapter for a full hold instead of stacking.
    // The bubble follows the chapter that is open, not the one requested: it fires when the
    // payload for the new chapter arrives, so its title can never name a chapter the reader
    // is not looking at. Forward moves only — going back needs no announcement, and the
    // first chapter of a session is not a transition.
    var lastAnnouncedChapter by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(uiState.currentChapterIndex, uiState.webChapterPayload) {
        val payload = uiState.webChapterPayload ?: return@LaunchedEffect
        val index = uiState.currentChapterIndex
        if (lastAnnouncedChapter == -1) {
            lastAnnouncedChapter = index
            return@LaunchedEffect
        }
        if (index == lastAnnouncedChapter + 1 && payload.chapterIndex == index) {
            seamlessBannerTitle = uiState.chapters.getOrNull(index)
                ?.title
                ?.takeIf { it.isNotBlank() }
                ?: payload.chapterTitle.takeIf { it.isNotBlank() }
                ?: "Chapter ${index + 1}"
        }
        lastAnnouncedChapter = index
    }

    LaunchedEffect(seamlessBannerTitle) {
        if (!seamlessBannerTitle.isNullOrBlank()) {
            kotlinx.coroutines.delay(SeamlessChapterBannerHoldMs)
            seamlessBannerTitle = null
        }
    }

    BackHandler {
        freezeViewport()
        onBack()
    }

    LaunchedEffect(bookId) {
        viewModel.openBook(bookId, readerSessionId)
    }

    LaunchedEffect(primaryAudiobook?.id, uiState.isLoading) {
        if (primaryAudiobook != null && !uiState.isLoading && !promptedAudiobookForSession) {
            promptedAudiobookForSession = true
            showAudiobookAvailablePrompt = true
        }
    }

    val isTtsPlayingThisBook = ttsState.isActive &&
        ttsState.sourceType == TtsSourceType.BOOK &&
        ttsState.bookId == bookId

    // Word paint is only meaningful on the surface showing the book that is being read,
    // in the chapter that is being read, while it is actually playing. Everything else —
    // another book, another chapter, a paused player — keeps the sentence highlight and
    // nothing more.
    val liveWordPaint by TtsStateHolder.wordPaint.collectAsStateWithLifecycle()
    val wordPaintFrame = liveWordPaint?.takeIf {
        isTtsPlayingThisBook &&
            ttsState.isPlaying &&
            ttsState.chapterIndex == uiState.currentChapterIndex
    }

    // The follow/stop rule (Phase 15.2): following is on while TTS reads this chapter in
    // the reader, off when playback stops, and re-armed by a chapter change. A manual
    // scroll turns it off until one of those happens.
    // Do not write a placeholder ratio on composition/open. Only the
    // actually presented page may update the saved viewport.
    LaunchedEffect(isTtsPlayingThisBook, ttsState.chapterIndex, uiState.currentChapterIndex) {
        followEnabled = isTtsPlayingThisBook && ttsState.chapterIndex == uiState.currentChapterIndex
    }
    // Debounced: a fast sentence advance collapses into one scroll instead of a stack.
    LaunchedEffect(ttsState.sentenceIndex, followEnabled, uiState.currentChapterIndex) {
        if (followEnabled && isTtsPlayingThisBook && ttsState.chapterIndex == uiState.currentChapterIndex) {
            kotlinx.coroutines.delay(120)
            followTrigger = ttsState.sentenceIndex to System.nanoTime()
        }
    }

    // Coming back into a book that is already being read aloud should show the
    // player bar straight away instead of making the user hunt for the headphones
    // button. When nothing is being read for this book the reader stays clean.
    LaunchedEffect(Unit) {
        if (isTtsPlayingThisBook) showAudioPlayerBar = true
    }

    val hostActivity = context.findActivity()

    // Keep Screen Awake is a window flag, not a view flag: a view flag is dropped
    // every time the reader's view is re-attached, which is why the toggle looked
    // like it did nothing.
    DisposableEffect(readerSettings.keepScreenAwake, hostActivity) {
        val window = hostActivity?.window
        if (readerSettings.keepScreenAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // Show System Notification Bar hides only the status bar, only while a book is
    // open. Two mechanisms on purpose: the insets controller is the modern path but
    // is a no-op on some builds, and FLAG_FULLSCREEN is the old path that still works
    // there. Every call is guarded, so a window that is going away cannot crash it.
    DisposableEffect(readerSettings.showSystemStatusBar, hostActivity) {
        val window = hostActivity?.window
        val controller = window?.let { WindowInsetsControllerCompat(it, it.decorView) }
        if (window != null) {
            runCatching {
                if (readerSettings.showSystemStatusBar) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    controller?.show(WindowInsetsCompat.Type.statusBars())
                } else {
                    window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    controller?.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller?.hide(WindowInsetsCompat.Type.statusBars())
                }
            }
        }
        onDispose {
            runCatching {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                controller?.show(WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    LaunchedEffect(ttsState.chapterIndex, isTtsPlayingThisBook) {
        if (isTtsPlayingThisBook && ttsState.chapterIndex != uiState.currentChapterIndex) {
            viewModel.syncChapterFromTts(ttsState.chapterIndex)
        }
    }

    // A paused player belongs to the chapter it paused in, so the press only goes to it when that
    // is the chapter on screen. Handing it over on "same book" alone let it resume Chapter 2's
    // sentence index inside Chapter 3's text — Chapter 3 read from the middle. Any other Play
    // starts the open chapter from a position that belongs to the open chapter.
    val resumesPausedPlayer = isTtsPlayingThisBook &&
        com.example.ui.TtsResumeRules.resumesPausedPlayer(
            pausedBookId = ttsState.bookId,
            pausedChapterIndex = ttsState.chapterIndex,
            openBookId = bookId,
            openChapterIndex = uiState.currentChapterIndex
        )

    val triggerReadAloudAction: () -> Unit = {
        val action: () -> Unit = {
            showAudioPlayerBar = true
            if (resumesPausedPlayer) {
                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
            } else {
                // The stored sentence index belongs to the stored chapter. `book` in the UI
                // state is a snapshot taken when the reader opened, and updateReadingProgress()
                // writes the row without refreshing it, so after a manual chapter change the two
                // disagree: the chapter on screen has moved on, currentSentenceIndex has not.
                // Using it anyway started reading the new chapter from wherever the previous one
                // had got to. Only resume a position that belongs to the chapter being shown.
                val savedStart = com.example.ui.TtsResumeRules.startSentence(
                    bookChapterIndex = uiState.book?.currentChapterIndex,
                    bookSentenceIndex = uiState.book?.currentSentenceIndex,
                    onScreenChapter = uiState.currentChapterIndex
                )
                val visible = pagedVisibleSentence.takeIf { idx ->
                    readerSettings.readingMode == ReaderMode.PAGED &&
                        uiState.webChapterPayload?.sentences?.getOrNull(idx)?.globalIndex == idx
                }
                val startIdx = visible ?: savedStart
                viewModel.playFromSentence(startIdx)
            }
        }
        if (exportProgress.isRunning && !ttsState.isPlaying) {
            pendingTtsActionDuringExport = action
        } else {
            action()
        }
    }

    val theme = readerSettings.themeMode
    val isCustomTheme = theme == ReaderThemeMode.CUSTOM
    val effectiveBg = remember(theme, readerSettings.customThemeBgHex) {
        if (isCustomTheme) {
            runCatching { Color(android.graphics.Color.parseColor(readerSettings.customThemeBgHex)) }
                .getOrDefault(theme.background)
        } else theme.background
    }
    val effectiveText = remember(theme, readerSettings.customThemeTextHex) {
        if (isCustomTheme) {
            runCatching { Color(android.graphics.Color.parseColor(readerSettings.customThemeTextHex)) }
                .getOrDefault(theme.text)
        } else theme.text
    }
    val effectiveChromeBg = remember(theme, readerSettings.customThemeBgHex) {
        if (isCustomTheme) effectiveBg else theme.chromeBg
    }
    val effectiveSecondaryText = remember(theme, effectiveText) {
        if (isCustomTheme) effectiveText.copy(alpha = 0.7f) else theme.secondaryText
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(effectiveBg)
    ) {
        // Full-Screen Book Content & Quiet Running Footer (edge-to-edge)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            if (exportProgress.isRunning) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reader_export_tts_warning_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = "Export active warning",
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Audio export running (${exportProgress.batchProgressPercent}%) — avoid TTS playback until finished so exported audio is clean.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .onGloballyPositioned { webViewContainerSize = it.size }
            ) {
                when {
                    uiState.isLoading -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                    uiState.errorMessage != null -> {
                        Text(
                            text = uiState.errorMessage.orEmpty(),
                            color = effectiveText,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp)
                        )
                    }
                    uiState.webChapterPayload != null && uiState.book != null -> {
                        val book = uiState.book!!
                        val payload = uiState.webChapterPayload!!
                        val activeGlobalIdx = if (isTtsPlayingThisBook && ttsState.chapterIndex == uiState.currentChapterIndex) {
                            ttsState.sentenceIndex
                        } else {
                            uiState.jumpHighlightSentenceIndex
                        }

                        if (readerSettings.readingMode == ReaderMode.PAGED) {
                            // Paged mode is its own surface with its own engine. The scroll
                            // reader is not mounted at all while this is up, so its physics
                            // and its follow behaviour cannot be disturbed by pagination.
                            PagedReader(
                                fileKey = book.fileKey,
                                isDirectPath = book.isDirectPath,
                                chapterPayload = payload,
                                // During a fast handoff the previous cache emissions can
                                // still belong to the chapter we just left. Never animate
                                // a wrong chapter as the newly requested neighbour.
                                prevChapterPayload = prevChapterNeighbor?.takeIf { it.chapterIndex == payload.chapterIndex - 1 },
                                nextChapterPayload = nextChapterNeighbor?.takeIf { it.chapterIndex == payload.chapterIndex + 1 },
                                readerSettings = readerSettings,
                                activeSentenceIndex = activeGlobalIdx,
                                hasPrevChapter = uiState.currentChapterIndex > 0,
                                hasNextChapter = uiState.currentChapterIndex < uiState.chapters.lastIndex,
                                chapterHighlights = chapterHighlights,
                                anchoredTerms = editedTerms,
                                wordPaint = wordPaintFrame,
                                enableSentenceTap = false,
                                onSentenceTapped = { _ -> },
                                onPrevChapterRequested = {
                                    if (uiState.currentChapterIndex > 0) {
                                        viewModel.selectChapter(uiState.currentChapterIndex - 1, jumpToEnd = true)
                                    }
                                },
                                onNextChapterRequested = {
                                    if (uiState.currentChapterIndex < uiState.chapters.lastIndex) {
                                        viewModel.selectChapter(uiState.currentChapterIndex + 1)
                                    } else if (!book.isFinished) {
                                        showFinishBookDialog = true
                                    }
                                },
                                onEndOfBookReached = {
                                    if (uiState.currentChapterIndex >= uiState.chapters.lastIndex && !book.isFinished) {
                                        showFinishBookDialog = true
                                    }
                                },
                                onTextSelectedWithSentence = { selected, sentIdx ->
                                    selectedWordForRule = selected.trim()
                                    selectedSentenceForAction = sentIdx
                                },
                                onHighlightTapped = { id -> noteTargetId = id },
                                onTextSelectedWithRect = { rectInfo ->
                                    selectionRectInfo = rectInfo
                                    if (rectInfo.text.isNotBlank()) {
                                        selectedWordForRule = rectInfo.text.trim()
                                    } else {
                                        selectedWordForRule = ""
                                        selectedSentenceForAction = -1
                                    }
                                },
                                initialPageOnLoad = if (chapterPresented) 0 else uiState.initialPageOnLoad,
                                // Only when arriving from the other mode partway through the
                                // chapter; a fresh open restores from its own saved position.
                                initialProgressRatio = chapterProgressRatio
                                    .takeIf { it > 0f && (chapterPresented || uiState.initialPageOnLoad == 0) },
                                initialAnchorOnLoad = uiState.initialAnchorOnLoad,
                                targetPageTrigger = targetPageTrigger,
                                pageFlipTrigger = pageFlipTrigger,
                                ratioJumpTrigger = scrollFractionTrigger,
                                webActionTrigger = webActionTrigger,
                                targetAnchorTrigger = targetAnchorTrigger,
                                onPageStateChanged = { cur, tot ->
                                    if (!viewportFrozen) {
                                        currentPage = cur
                                        totalPages = tot
                                    }
                                },
                                followSpeech = followEnabled && isTtsPlayingThisBook,
                                jumpToHighlightedSentence = !isTtsPlayingThisBook && uiState.jumpHighlightSentenceIndex >= 0,
                                onUserPageNavigation = { followEnabled = false },
                                onVisibleSentenceChanged = { idx ->
                                    if (!viewportFrozen) pagedVisibleSentence = idx
                                },
                                onProgressRatioChanged = { ratio ->
                                    if (!viewportFrozen) {
                                        viewportPresented = true
                                        chapterPresented = true
                                        chapterProgressRatio = ratio
                                        viewModel.savePagedRatio(ratio)
                                    }
                                },
                                onCenterTapped = {
                                    if (selectedWordForRule.isNotBlank()) {
                                        clearTextSelection()
                                    } else {
                                        val hiding = showReaderChrome
                                        if (!hiding && showAudioPlayerBar) {
                                            showAudioPlayerBar = false
                                        } else {
                                            showReaderChrome = !showReaderChrome
                                            if (hiding) showAudioPlayerBar = false
                                        }
                                    }
                                },
                                onExternalLinkClicked = { url -> pendingExternalUrl = url },
                                onInternalLinkClicked = { rawHref ->
                                    viewModel.navigateToInternalLink(rawHref) { anchor ->
                                        targetAnchorTrigger = anchor to System.nanoTime()
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            EpubWebView(
                                fileKey = book.fileKey,
                                isDirectPath = book.isDirectPath,
                                chapterPayload = payload,
                                readerSettings = readerSettings,
                                activeSentenceIndex = activeGlobalIdx,
                                hasPrevChapter = uiState.currentChapterIndex > 0,
                                hasNextChapter = uiState.currentChapterIndex < uiState.chapters.lastIndex,
                                chapterHighlights = chapterHighlights,
                                wordPaint = wordPaintFrame,
                                enableSentenceTap = false,
                                onSentenceTapped = { _ -> },
                                onPullPrevChapter = {
                                    pullCommitting = true
                                    followEnabled = false
                                    if (uiState.currentChapterIndex > 0) {
                                        // Pulling back has to land at the END of the previous
                                        // chapter. This used to depend on paged mode, which is
                                        // retired, so it always opened at the chapter's start.
                                        viewModel.selectChapter(uiState.currentChapterIndex - 1, jumpToEnd = true)
                                    }
                                },
                                onPullNextChapter = {
                                    pullCommitting = true
                                    followEnabled = false
                                    if (uiState.currentChapterIndex < uiState.chapters.lastIndex) {
                                        // The bubble is raised by the effect below, once the
                                        // chapter is actually open, so it cannot name a chapter
                                        // that has not loaded yet.
                                        viewModel.selectChapter(uiState.currentChapterIndex + 1)
                                    } else if (!book.isFinished) {
                                        showFinishBookDialog = true
                                    }
                                },
                                onEndOfBookReached = {
                                    if (uiState.currentChapterIndex >= uiState.chapters.lastIndex && !book.isFinished) {
                                        showFinishBookDialog = true
                                    }
                                },
                                // Handed back to the WebView once, on the first page load after a
                                // configuration change; the WebView ignores it for later loads.
                                initialScrollY = latestScrollY,
                                scrollFractionTrigger = scrollFractionTrigger,
                                onScrollFractionChanged = { fraction ->
                                    if (!viewportFrozen) chapterProgressRatio = fraction
                                },
                                followTrigger = followTrigger,
                                followAnchorFraction = 0.4f,
                                focusMode = followEnabled && isTtsPlayingThisBook,
                                onUserScrollStarted = { followEnabled = false },
                                onScrollChanged = { y ->
                                    if (!viewportFrozen) {
                                        viewportPresented = true
                                        chapterPresented = true
                                        latestScrollY = y
                                        // Written while reading, not only on the way out.
                                        viewModel.saveScrollProgressDebounced(y)
                                    }
                                },
                                onTextSelectedWithSentence = { selected, sentIdx ->
                                    selectedWordForRule = selected.trim()
                                    selectedSentenceForAction = sentIdx
                                },
                                onHighlightTapped = { id -> noteTargetId = id },
                                onTextSelectedWithRect = { rectInfo ->
                                    selectionRectInfo = rectInfo
                                    if (rectInfo.text.isNotBlank()) {
                                        selectedWordForRule = rectInfo.text.trim()
                                    } else {
                                        selectedWordForRule = ""
                                        selectedSentenceForAction = -1
                                    }
                                },
                                initialPageOnLoad = if (chapterPresented) 0 else uiState.initialPageOnLoad,
                                initialAnchorOnLoad = uiState.initialAnchorOnLoad,
                                targetPageTrigger = targetPageTrigger,
                                pageFlipTrigger = pageFlipTrigger,
                                webActionTrigger = webActionTrigger,
                                targetAnchorTrigger = targetAnchorTrigger,
                                onPageStateChanged = { cur, tot ->
                                    if (!viewportFrozen) {
                                        currentPage = cur
                                        totalPages = tot
                                    }
                                },
                                onCenterTapped = {
                                    if (selectedWordForRule.isNotBlank()) {
                                        clearTextSelection()
                                    } else {
                                        // A centre tap always leaves the page clear: with the
                                        // chrome hidden it dismisses the docked player, and
                                        // with the chrome showing it hides the chrome and the
                                        // player together.
                                        val hiding = showReaderChrome
                                        if (!hiding && showAudioPlayerBar) {
                                            showAudioPlayerBar = false
                                        } else {
                                            showReaderChrome = !showReaderChrome
                                            if (hiding) showAudioPlayerBar = false
                                        }
                                    }
                                },
                                onExternalLinkClicked = { url ->
                                    pendingExternalUrl = url
                                },
                                onInternalLinkClicked = { rawHref ->
                                    viewModel.navigateToInternalLink(rawHref) { anchor ->
                                        targetAnchorTrigger = anchor to System.nanoTime()
                                    }
                                },
                                modifier = Modifier.fillMaxSize().graphicsLayer {
                                    translationY = pullPaperOffsetDp.dp.toPx()
                                },
                                anchoredTerms = editedTerms,
                                onPullProgress = { dir, progress ->
                                    pullDirection = when (dir) {
                                        ChapterPullDirection.NEXT -> 1
                                        ChapterPullDirection.PREV -> -1
                                        ChapterPullDirection.NONE -> 0
                                    }
                                    pullProgress = progress
                                    if (dir == ChapterPullDirection.NONE) {
                                        pullThresholdClicked = false
                                    } else if (progress >= 1f && !pullThresholdClicked) {
                                        pullThresholdClicked = true
                                        pullHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                }
                            )
                        }
                        SeamlessChapterTransitionBanner(
                            chapterTitle = seamlessBannerTitle,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 12.dp)
                        )
                        ReaderPullRing(
                            paperOffsetDp = if (readerSettings.readingMode == ReaderMode.SCROLL) pullPaperOffsetDp else 0f,
                            committing = pullCommitting,
                            hasTarget = if (pullPaperOffsetDp <= 0f) {
                                uiState.currentChapterIndex < uiState.chapters.lastIndex
                            } else {
                                uiState.currentChapterIndex > 0
                            },
                            accent = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // Floating Selection Action Pill anchored directly above (or below near top chrome) selected text
                val showSelectionPill = selectedWordForRule.isNotBlank() && uiState.book != null
                if (showSelectionPill) {
                    val offsetPx = remember(
                        selectionRectInfo,
                        selectionPillSize,
                        webViewContainerSize,
                        showReaderChrome
                    ) {
                        val containerW = webViewContainerSize.width
                        val containerH = webViewContainerSize.height
                        val gapPx = with(density) { 10.dp.roundToPx() }
                        val edgeMarginPx = with(density) { 8.dp.roundToPx() }
                        val topChromePx = if (showReaderChrome) {
                            with(density) { 64.dp.roundToPx() }
                        } else {
                            edgeMarginPx
                        }
                        val pillW = selectionPillSize.width
                        val pillH = selectionPillSize.height
                        if (containerW <= 0 || containerH <= 0) {
                            IntOffset(edgeMarginPx, topChromePx)
                        } else if (selectionRectInfo.text.isNotBlank() && selectionRectInfo.viewportWidthCssPx > 1f) {
                            val scaleX = containerW.toFloat() / selectionRectInfo.viewportWidthCssPx
                            val scaleY = if (selectionRectInfo.viewportHeightCssPx > 1f) {
                                containerH.toFloat() / selectionRectInfo.viewportHeightCssPx
                            } else {
                                scaleX
                            }
                            val selTopPx = selectionRectInfo.topCssPx * scaleY
                            val selBottomPx = selectionRectInfo.bottomCssPx * scaleY
                            val selCenterX = ((selectionRectInfo.leftCssPx + selectionRectInfo.rightCssPx) / 2f) * scaleX

                            val maxX = (containerW - pillW - edgeMarginPx).coerceAtLeast(edgeMarginPx)
                            val x = (selCenterX - pillW / 2f).roundToInt().coerceIn(edgeMarginPx, maxX)

                            val aboveY = (selTopPx - pillH - gapPx).roundToInt()
                            val isFullViewportSelection = selTopPx <= topChromePx && selBottomPx >= containerH - gapPx
                            val y = when {
                                isFullViewportSelection -> topChromePx + gapPx
                                aboveY >= topChromePx -> aboveY
                                else -> {
                                    val maxY = (containerH - pillH - gapPx).coerceAtLeast(topChromePx)
                                    (selBottomPx + gapPx).roundToInt().coerceIn(topChromePx, maxY)
                                }
                            }
                            IntOffset(x, y)
                        } else {
                            val maxX = (containerW - pillW - edgeMarginPx).coerceAtLeast(edgeMarginPx)
                            IntOffset(((containerW - pillW) / 2).coerceIn(edgeMarginPx, maxX), topChromePx + gapPx)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .offset { offsetPx }
                            .onGloballyPositioned { selectionPillSize = it.size }
                    ) {
                        TextSelectionActionBar(
                            selectedText = selectedWordForRule,
                            canReadFromHere = selectedSentenceForAction >= 0,
                            onAddNote = { noteDraftOpen = true },
                            // "Edit" is a text edit, not a pronunciation rule: it opens
                            // the Edited Terms editor with this selection anchored.
                            onEditSelectedText = {
                                termPrefill = selectedWordForRule
                                showEditedTermsSheet = true
                            },
                            onHighlightColor = { hex ->
                                viewModel.saveHighlight(
                                    sentenceIndex = selectedSentenceForAction.coerceAtLeast(0),
                                    selectedText = selectedWordForRule,
                                    colorHex = hex,
                                    startOffset = selectionRectInfo.startOffset,
                                    endOffset = selectionRectInfo.endOffset,
                                    highlightAll = false
                                )
                                clearTextSelection()
                            },
                            onReadAloudFromHere = {
                                val idx = selectedSentenceForAction
                                clearTextSelection()
                                if (idx >= 0) {
                                    val action: () -> Unit = {
                                        showAudioPlayerBar = true
                                        viewModel.playFromSentence(idx)
                                    }
                                    if (exportProgress.isRunning) {
                                        pendingTtsActionDuringExport = action
                                    } else {
                                        action()
                                    }
                                }
                            },
                            onDefineSelection = {
                                val query = Uri.encode("define $selectedWordForRule")
                                clearTextSelection()
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$query"))
                                    )
                                }
                            },
                            onAddPronunciationRule = {
                                showQuickRuleDialog = true
                            },
                            onCopySelection = {
                                clipboardManager.setText(AnnotatedString(selectedWordForRule))
                                clearTextSelection()
                                scope.launch { snackbarHostState.showSnackbar("Copied to clipboard") }
                            },
                            onSelectAll = {
                                webActionTrigger = "SELECT_ALL" to System.nanoTime()
                            },
                            onShareSelection = {
                                val shareText = selectedWordForRule
                                clearTextSelection()
                                runCatching {
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, shareText)
                                    }
                                    context.startActivity(Intent.createChooser(sendIntent, "Share excerpt"))
                                }
                            },
                            onDismiss = { clearTextSelection() }
                        )
                    }
                }
            }

            // Quiet 24.dp Running Footer
            if (!uiState.isLoading && uiState.errorMessage == null && uiState.chapters.isNotEmpty()) {
                val chapterTitle = uiState.webChapterPayload?.chapterTitle
                    ?.ifBlank { uiState.chapters.getOrNull(uiState.currentChapterIndex)?.title.orEmpty() }
                    .orEmpty()
                // The top bar carries the position and the bottom bar carries the
                // percentage, so the footer shows the chapter title and nothing else.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .background(effectiveBg)
                        .padding(horizontal = 16.dp)
                        .testTag("reader_running_footer"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = chapterTitle,
                        fontSize = 11.sp,
                        color = effectiveSecondaryText.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Floating Top Bar Overlay
        AnimatedVisibility(
            visible = showReaderChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Surface(
                color = effectiveChromeBg.copy(alpha = 0.96f),
                shadowElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                TopAppBar(
                    modifier = Modifier.statusBarsPadding(),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        titleContentColor = effectiveText,
                        navigationIconContentColor = effectiveText,
                        actionIconContentColor = effectiveText
                    ),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                freezeViewport()
                                onBack()
                            },
                            modifier = Modifier.testTag("reader_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Library")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = uiState.book?.title ?: "Reader",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            // Chapter position only: the chapter name belongs in the
                            // footer, and the same figure must not appear twice (8.5.1).
                            // Front matter is in the list but is not a chapter, so the raw index
                            // is not a chapter number: cover, information and synopsis used to
                            // make chapter 1 read "Chapter 4 of 692". A split chapter is one
                            // entry now, so its fragments no longer consume a number either.
                            val chaptersNow = uiState.chapters
                            val currentChapter = chaptersNow.getOrNull(uiState.currentChapterIndex)
                            val numberedTotal = chaptersNow.count { !it.isFrontMatter }
                            val chNum = when {
                                chaptersNow.isEmpty() -> ""
                                currentChapter == null -> ""
                                currentChapter.isFrontMatter -> currentChapter.title
                                numberedTotal == 0 ->
                                    "Chapter ${uiState.currentChapterIndex + 1} of ${chaptersNow.size}"
                                else -> {
                                    val position = chaptersNow
                                        .take(uiState.currentChapterIndex + 1)
                                        .count { !it.isFrontMatter }
                                    "Chapter $position of $numberedTotal"
                                }
                            }
                            Text(
                                text = chNum,
                                style = MaterialTheme.typography.bodySmall,
                                color = effectiveSecondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        Box(modifier = Modifier.testTag("reader_top_search")) {
                            IconButton(
                                onClick = { showSearchSheet = true },
                                modifier = Modifier
                                    .size(width = 38.dp, height = 48.dp)
                                    .testTag("reader_search_button")
                            ) {
                                Icon(Icons.Default.Search, contentDescription = "Search in book")
                            }
                        }
                        Box(modifier = Modifier.testTag("reader_top_contents")) {
                            IconButton(
                                onClick = { showTocSheet = true },
                                modifier = Modifier
                                    .size(width = 38.dp, height = 48.dp)
                                    .testTag("reader_toc_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                    contentDescription = "Contents"
                                )
                            }
                        }
                        Box(modifier = Modifier.testTag("reader_top_more")) {
                            IconButton(
                                onClick = { showMoreMenu = true },
                                modifier = Modifier
                                    .size(width = 38.dp, height = 48.dp)
                                    .testTag("reader_more_menu_button")
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More")
                            }
                        }
                    }
                )
            }
        }

        // Floating Bottom Appearance Capsule or Docked TTS Bar
        AnimatedVisibility(
            // The docked player appears when the reader asks for it (play, or the
            // audio control) and goes away when it is collapsed or the chrome is
            // hidden. It must never be pinned by the playback state alone: doing that
            // left the appearance bar unreachable while TTS kept running.
            visible = showReaderChrome || showAudioPlayerBar,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 18.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End
            ) {
            if (showAudioPlayerBar && isTtsPlayingThisBook && !followEnabled) {
                // Follow yields to the user and offers itself back (Phase 15.2).
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = "Follow",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .testTag("reader_follow_chip")
                            .clickable {
                                followEnabled = true
                                followTrigger = ttsState.sentenceIndex to System.nanoTime()
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            if (showAudioPlayerBar) {
                ReaderAudioPlayerDockedBar(
                    ttsState = ttsState,
                    onOpenControlsSheet = { showTtsSheet = true },
                    onPlayClick = triggerReadAloudAction,
                    onStopAndClose = {
                        viewModel.stopTtsPlayback()
                        followEnabled = false
                        showAudioPlayerBar = false
                    }
                )
            } else {
                val barChapters = uiState.chapters
                val barCurrent = barChapters.getOrNull(uiState.currentChapterIndex)
                val barNumberedTotal = barChapters.count { !it.isFrontMatter }
                val barPosition = barChapters.take(uiState.currentChapterIndex + 1)
                    .count { !it.isFrontMatter }
                ReaderAppearanceBottomBar(
                    readerSettings = readerSettings,
                    currentChapterIndex = uiState.currentChapterIndex,
                    totalChapters = uiState.chapters.size,
                    chapterNumberOverride = barPosition.takeIf { barNumberedTotal > 0 },
                    chapterTotalOverride = barNumberedTotal.takeIf { it > 0 },
                    isFrontMatterChapter = barCurrent?.isFrontMatter == true,
                    currentPage = currentPage,
                    totalPages = totalPages,
                    isTtsActive = isTtsPlayingThisBook,
                    onSelectChapter = { chIdx -> viewModel.selectChapter(chIdx) },
                    onJumpToPage = { pg ->
                        followEnabled = false
                        targetPageTrigger = pg to System.nanoTime()
                    },
                    onUpdateSettings = { transform -> viewModel.updateReaderSettings(transform) },
                    onOpenTypographySheet = { showAppearanceSheet = true },
                    onReadAloudClick = { triggerReadAloudAction() },
                    onOpenMore = { showMoreMenu = true }
                )
            }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 86.dp)
        )
    }

    // More: seven unique destinations, no duplicates (8.5.5).
    if (showMoreMenu) {
        ModalBottomSheet(
            onDismissRequest = { showMoreMenu = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
                    .testTag("reader_more_menu")
            ) {
                Text(
                    text = "More",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )

                // Character voices: the way into the cast without going through the player.
                ListItem(
                    headlineContent = { Text("Character voices (${bookCharacters.size})") },
                    leadingContent = {
                        Icon(
                            Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    modifier = Modifier.clickable {
                        showMoreMenu = false
                        showCharacterCastSheet = true
                    }
                )

                // The top bar is down to three icons, so saving a bookmark lives
                // here (8.5.1: "bookmark becomes a long-press or a row in More").
                ListItem(
                    headlineContent = {
                        Text(
                            if (chapterHasBookmark) "Remove bookmark on this page"
                            else "Bookmark this page"
                        )
                    },
                    leadingContent = {
                        Icon(
                            imageVector = if (chapterHasBookmark) {
                                Icons.Default.Bookmark
                            } else {
                                Icons.Default.BookmarkAdd
                            },
                            contentDescription = null,
                            tint = if (chapterHasBookmark) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    },
                    modifier = Modifier
                        .clickable {
                            showMoreMenu = false
                            val sentIdx = if (isTtsPlayingThisBook) ttsState.sentenceIndex else 0
                            viewModel.toggleBookmarkAtCurrentPosition(sentIdx)
                        }
                        .testTag("reader_bookmark_button")
                )

                val highlightCount = allBookmarksAndHighlights.count { it.type == "HIGHLIGHT" }
                val bookmarkCount = allBookmarksAndHighlights.size - highlightCount
                ListItem(
                    headlineContent = { Text("Bookmarks & highlights (${allBookmarksAndHighlights.size})") },
                    supportingContent = { Text("$bookmarkCount bookmarks · $highlightCount highlights") },
                    leadingContent = { Icon(Icons.Default.Bookmarks, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            showMoreMenu = false
                            showBookmarksSheet = true
                        }
                        .testTag("reader_menu_bookmarks")
                )

                ListItem(
                    headlineContent = { Text("Text & pronunciation rules (${editedTerms.size})") },
                    supportingContent = { Text("Change how words are shown and spoken in this book") },
                    leadingContent = { Icon(Icons.Default.RecordVoiceOver, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            showMoreMenu = false
                            freezeViewport()
                            onOpenPronunciationRules(bookId)
                        }
                        .testTag("reader_menu_pronunciation_rules")
                )

                if (primaryAudiobook != null) {
                    ListItem(
                        headlineContent = { Text("Read-along audiobook") },
                        supportingContent = { Text("Open the synced audiobook at this sentence") },
                        leadingContent = { Icon(Icons.Default.Headphones, contentDescription = null) },
                        modifier = Modifier
                            .clickable {
                                showMoreMenu = false
                                viewModel.syncCurrentProgressToAudiobook(primaryAudiobook) { aid ->
                                    freezeViewport()
                                    onOpenAudiobook(aid)
                                }
                            }
                            .testTag("reader_menu_open_audiobook")
                    )
                }

                ListItem(
                    headlineContent = { Text("Export edited book") },
                    supportingContent = { Text("Save a copy with your rules applied; the original stays as it is") },
                    leadingContent = {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                    },
                    modifier = Modifier
                        .clickable {
                            showMoreMenu = false
                            freezeViewport()
                            onExportEditedBook(bookId)
                        }
                        .testTag("reader_export_edited_epub_button")
                )

                ListItem(
                    headlineContent = { Text("Create audiobook") },
                    supportingContent = { Text("Turn this book into MP3 chapters or one M4B file") },
                    leadingContent = { Icon(Icons.Default.AudioFile, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            showMoreMenu = false
                            val book = uiState.book ?: return@clickable
                            ExportChaptersActivity.launchForBook(
                                context = context,
                                title = book.title,
                                author = book.author,
                                fileKey = book.fileKey,
                                isDirectPath = book.isDirectPath,
                                coverPath = book.coverPath
                            )
                        }
                        .testTag("reader_export_audio_button")
                )

                ListItem(
                    headlineContent = { Text("Display settings") },
                    supportingContent = { Text("Layout, text size, theme and advanced reader options") },
                    leadingContent = { Icon(Icons.Default.Tune, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            showMoreMenu = false
                            showReaderSettingsHub = true
                        }
                        .testTag("reader_menu_settings")
                )

                ListItem(
                    headlineContent = { Text("Book details") },
                    supportingContent = { Text("Cover, progress, rules and book actions") },
                    leadingContent = { Icon(Icons.Default.Info, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            showMoreMenu = false
                            freezeViewport()
                            onOpenBookDetails(bookId)
                        }
                        .testTag("reader_menu_book_details")
                )
            }
        }
    }

    // Auto-scrolling Table of Contents Sheet
    if (showTocSheet) {
        val tocListState = rememberLazyListState()
        LaunchedEffect(showTocSheet, uiState.currentChapterIndex) {
            val target = uiState.currentChapterIndex.coerceAtLeast(0)
            if (target < uiState.chapters.size) {
                tocListState.scrollToItem(target)
            }
        }
        ModalBottomSheet(
            onDismissRequest = { showTocSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    text = "Table of Contents (${uiState.chapters.size})",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                LazyColumn(
                    state = tocListState,
                    modifier = Modifier.height(420.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(uiState.chapters, key = { it.index }) { ch ->
                        val isCurrent = ch.index == uiState.currentChapterIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.selectChapter(ch.index)
                                    showTocSheet = false
                                }
                                .padding(vertical = 10.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${ch.index + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(40.dp)
                            )
                            Text(
                                text = stripLeadingChapterNumber(ch.title, ch.index),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (showSearchSheet) {
        InBookSearchSheet(
            query = searchQuery,
            isSearching = isSearching,
            results = searchResults,
            onQueryChange = { viewModel.updateSearchQuery(it) },
            onSearchSubmit = { viewModel.executeInBookSearch() },
            onJumpToResult = { hit ->
                showSearchSheet = false
                viewModel.requestJumpToLocation(bookId, hit.chapterIndex, hit.sentenceIndex)
            },
            onDismiss = { showSearchSheet = false }
        )
    }

    if (showEditedTermsSheet) {
        com.example.ui.components.ReaderEditedTermsSheet(
            terms = editedTerms,
            prefillText = termPrefill,
            onSave = { id, original, replacement, scope, matchCase, sentence, start, end ->
                viewModel.saveEditedTerm(
                    id = id,
                    original = original,
                    replacement = replacement,
                    termScope = scope,
                    matchCase = matchCase,
                    sentenceIndex = sentence,
                    startOffset = start,
                    endOffset = end,
                    chapterKey = uiState.chapters.getOrNull(uiState.currentChapterIndex)?.href.orEmpty(),
                    occurrenceIndex = selectionRectInfo.occurrenceIndex
                )
            },
            onDelete = { id -> viewModel.deleteEditedTerm(id) },
            onDismiss = {
                showEditedTermsSheet = false
                termPrefill = ""
            }
        )
    }

    // One sheet, two tabs (8.7). Highlights used to be a second sheet with the
    // same rows filtered differently.
    if (showBookmarksSheet) {
        BookmarksAndHighlightsSheet(
            items = allBookmarksAndHighlights,
            onJumpToItem = { item ->
                showBookmarksSheet = false
                viewModel.requestJumpToLocation(bookId, item.chapterIndex, item.sentenceIndex)
            },
            onDeleteItem = { id -> viewModel.deleteBookmarkOrHighlight(id) },
            onDismiss = { showBookmarksSheet = false }
        )
    }

    if (showCharacterCastSheet) {
        CharacterCastSheet(
            bookTitle = uiState.book?.title.orEmpty(),
            characters = bookCharacters,
            availableVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices },
            catalogs = ttsState.multiEngineCatalogs,
            // The chapter's own review list plus the whole-book one, newest evidence first.
            candidates = (castCandidates + wholeBookScan.candidates)
                .distinctBy { it.canonicalName.lowercase(java.util.Locale.ROOT) },
            isScanningWholeBook = wholeBookScan.isRunning,
            wholeBookProgressLabel = listOf(wholeBookScan.phaseLabel, wholeBookScan.progressLabel)
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            wholeBookMessage = wholeBookScan.message,
            wholeBookError = wholeBookScan.errorMessage,
            multiVoiceEnabled = ttsState.multiVoiceEnabled,
            narrativeConfig = narrativeConfig,
            pendingVerificationDiff = pendingVerificationDiff,
            pendingChapterScriptDiff = pendingChapterScriptDiff,
            onSaveNarrativeConfig = { viewModel.saveNarrativeConfig(it) },
            onUpdateNarratorVoice = { viewModel.updateNarratorVoice(it) },
            activeSpeakerName = ttsState.activeSpeakerName,
            isAnalyzing = isAnalyzingCast,
            errorMessage = castingError.orEmpty().ifBlank { ttsState.multiVoiceErrorMessage },
            onToggleMultiVoice = { enabled ->
                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_MULTI_VOICE) {
                    putExtra(TtsPlaybackService.EXTRA_BOOL, enabled)
                }
            },
            onAnalyzeChapter = { viewModel.analyzeCurrentChapterCast(forceReanalyze = true) },
            onAnalyzeWholeBook = { viewModel.startWholeBookScan(forceReanalyze = false) },
            onReanalyzeWholeBook = { viewModel.startWholeBookScan(forceReanalyze = true) },
            onCancelWholeBookScan = { viewModel.cancelWholeBookScan() },
            onAutoReassignVoices = { viewModel.autoReassignVoices() },
            onUpdateCharacter = { viewModel.updateCharacter(it) },
            onAddCharacter = { name, gender, archetype ->
                viewModel.addManualCharacter(name, gender, archetype)
            },
            onDeleteCharacter = { viewModel.deleteCharacter(it) },
            onPromoteCandidate = { viewModel.promoteCastCandidate(it) },
            onIgnoreCandidate = { viewModel.ignoreCastCandidate(it) },
            onCleanupCast = { viewModel.pruneWeakCast() },
            onShareForAi = {
                viewModel.buildAiVerificationText { shareText ->
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Verify cast: ${uiState.book?.title.orEmpty()}")
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    context.startActivity(Intent.createChooser(send, "Share cast for AI verification"))
                }
            },
            onImportCast = { castImportLauncher.launch(arrayOf("*/*")) },
            onShareChapterForAi = {
                viewModel.buildChapterAiShareText { shareText ->
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(
                            Intent.EXTRA_SUBJECT,
                            "Verify chapter ${uiState.currentChapterIndex + 1} speakers: ${uiState.book?.title.orEmpty()}"
                        )
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    context.startActivity(Intent.createChooser(send, "Share chapter for AI verification"))
                }
            },
            onImportChapterScript = { chapterScriptImportLauncher.launch(arrayOf("*/*")) },
            onApplyVerificationDiff = { diff, applyGender, applyMerges, applyRemovals, approvedAdditions, applyAliasAdditions, allowRemovingApproved ->
                viewModel.applyVerificationDiff(
                    diff = diff,
                    applyGenderUpdates = applyGender,
                    applyMerges = applyMerges,
                    applyRemovals = applyRemovals,
                    approvedAdditionKeys = approvedAdditions,
                    applyAliasAdditions = applyAliasAdditions,
                    allowRemovingApprovedCharacters = allowRemovingApproved
                ) { message ->
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
                pendingVerificationDiff = null
            },
            onDismissVerificationDiff = { pendingVerificationDiff = null },
            onApplyChapterScriptDiff = { chapterDiff, replaceUserApproved ->
                viewModel.applyChapterAiImport(
                    result = chapterDiff,
                    replaceUserApproved = replaceUserApproved
                ) { message ->
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
                pendingChapterScriptDiff = null
            },
            onDismissChapterScriptDiff = { pendingChapterScriptDiff = null },
            onClearCast = { viewModel.clearCast() },
            onTestVoice = { viewModel.testVoice(it) },
            onDismiss = { showCharacterCastSheet = false }
        )
    }

    if (showAppearanceSheet) {
        ReaderTypographySheet(
            readerSettings = readerSettings,
            onUpdateSettings = { transform -> viewModel.updateReaderSettings(transform) },
            onOpenCustomCssDialog = { showCustomCssDialog = true },
            onOpenCustomThemeDialog = { showCustomThemeDialog = true },
            onPickCustomFont = { fontPickerLauncher.launch(arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/font-sfnt", "*/*")) },
            importedFonts = importedCustomFonts,
            onSelectImportedFont = { name -> viewModel.selectCustomFont(name) },
            onDeleteImportedFont = { name -> viewModel.deleteCustomFont(name) },
            onDismiss = { showAppearanceSheet = false }
        )
    }

    if (showCustomCssDialog) {
        CustomCssEditorDialog(
            initialCss = readerSettings.customCss,
            onDismiss = { showCustomCssDialog = false },
            onSave = { newCss ->
                viewModel.updateReaderSettings { it.copy(customCss = newCss) }
                showCustomCssDialog = false
            }
        )
    }

    if (showCustomThemeDialog) {
        CustomThemeCreatorDialog(
            initialBg = readerSettings.customThemeBgHex,
            initialText = readerSettings.customThemeTextHex,
            initialLink = readerSettings.customThemeLinkHex,
            onDismiss = { showCustomThemeDialog = false },
            onSave = { bg, text, link ->
                viewModel.updateReaderSettings {
                    it.copy(
                        themeMode = ReaderThemeMode.CUSTOM,
                        customThemeBgHex = bg,
                        customThemeTextHex = text,
                        customThemeLinkHex = link
                    )
                }
                showCustomThemeDialog = false
            }
        )
    }

    if (showReaderSettingsHub) {
        ReaderSettingsHubSheet(
            onDismiss = { showReaderSettingsHub = false },
            onOpenPanel = { panel ->
                showReaderSettingsHub = false
                when (panel) {
                    ReaderSettingsPanel.VISUAL -> showAppearanceSheet = true
                    ReaderSettingsPanel.CONTROL -> showReaderControlSheet = true
                    // One export path: the metadata, cover and EPUBCheck choices now
                    // live in S13, so this opens the wizard instead of the old dialog.
                    // The dialog below is unreachable and is removed in the next patch.
                    ReaderSettingsPanel.METADATA -> {
                        freezeViewport()
                        onExportEditedBook(bookId)
                    }
                    ReaderSettingsPanel.MISCELLANEOUS -> showReaderMiscSheet = true
                }
            }
        )
    }

    if (showReaderControlSheet) {
        ReaderControlSheet(
            readerSettings = readerSettings,
            onUpdateSettings = { transform -> viewModel.updateReaderSettings(transform) },
            onDismiss = { showReaderControlSheet = false }
        )
    }

    if (showReaderMiscSheet) {
        ReaderMiscSheet(
            readerSettings = readerSettings,
            onUpdateSettings = { transform -> viewModel.updateReaderSettings(transform) },
            onDismiss = { showReaderMiscSheet = false }
        )
    }

    if (noteDraftOpen) {
        com.example.ui.components.ReaderNoteDialog(
            quotedText = selectedWordForRule,
            initialNote = "",
            initialHighlightAll = false,
            imageBase64 = noteDraftImage,
            isNew = true,
            onPickImage = { noteImagePicker.launch("image/*") },
            onClearImage = { noteDraftImage = "" },
            onDelete = { noteDraftOpen = false },
            onDismiss = {
                noteDraftOpen = false
                noteDraftImage = ""
            },
            onConfirm = { note, highlightAll ->
                viewModel.saveHighlight(
                    sentenceIndex = selectedSentenceForAction.coerceAtLeast(0),
                    selectedText = selectedWordForRule,
                    colorHex = "#FFEB3B",
                    startOffset = selectionRectInfo.startOffset,
                    endOffset = selectionRectInfo.endOffset,
                    highlightAll = highlightAll,
                    note = note,
                    noteImage = noteDraftImage
                )
                noteDraftOpen = false
                noteDraftImage = ""
                clearTextSelection()
            }
        )
    }

    val noteTarget = noteTargetId?.let { id -> allBookmarksAndHighlights.firstOrNull { it.id == id } }
    if (noteTarget != null) {
        com.example.ui.components.ReaderNoteDialog(
            quotedText = noteTarget.selectedText,
            initialNote = noteTarget.note,
            initialHighlightAll = noteTarget.highlightAll,
            imageBase64 = noteImageBase64.ifBlank { noteTarget.noteImage },
            onPickImage = { noteImagePicker.launch("image/*") },
            onClearImage = { noteImageBase64 = "" },
            onDelete = {
                viewModel.deleteBookmarkOrHighlight(noteTarget.id)
                noteTargetId = null
                noteImageBase64 = ""
            },
            onDismiss = {
                noteTargetId = null
                noteImageBase64 = ""
            },
            onConfirm = { note, highlightAll ->
                viewModel.updateHighlightNote(
                    id = noteTarget.id,
                    note = note,
                    noteImage = noteImageBase64.ifBlank { noteTarget.noteImage },
                    highlightAll = highlightAll
                )
                noteTargetId = null
                noteImageBase64 = ""
            }
        )
    }

    if (showTtsSheet) {
        TtsControlsModalSheet(
            ttsState = ttsState,
            onDismiss = { showTtsSheet = false }
        )
    }

    if (showQuickRuleDialog && uiState.book != null) {
        val currentBook = uiState.book!!
        PronunciationRuleEditorDialog(
            existingRule = null,
            defaultFindText = selectedWordForRule,
            defaultBookId = currentBook.id,
            availableBooks = listOf(currentBook),
            onDismiss = { showQuickRuleDialog = false },
            onSave = { findText, replaceWith, ruleScope, ruleBookId, matchCase, wholeWord, applyToAudio, applyToReaderText ->
                scope.launch {
                    app.pronunciationRepository.saveRule(
                        findText = findText,
                        replaceWith = replaceWith,
                        scope = ruleScope,
                        bookId = ruleBookId,
                        matchCase = matchCase,
                        wholeWordOnly = wholeWord,
                        isEnabled = true,
                        applyToAudio = applyToAudio,
                        applyToReaderText = applyToReaderText
                    )
                    showQuickRuleDialog = false
                    clearTextSelection()
                    viewModel.reloadCurrentChapterForRules()
                }
            }
        )
    }

    val externalUrl = pendingExternalUrl
    if (externalUrl != null) {
        AlertDialog(
            onDismissRequest = { pendingExternalUrl = null },
            title = { Text("Open External Link?") },
            text = {
                Text("Do you want to open this external web link in your browser?\n\n$externalUrl")
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingExternalUrl = null
                        runCatching {
                            // Second line of defence: only http(s) is launched, so a
                            // crafted EPUB cannot drive an intent:// or custom scheme.
                            if (isSafeExternalUrl(externalUrl)) {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(externalUrl)))
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_open_external_link")
                ) {
                    Text("Open Browser")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingExternalUrl = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showFinishBookDialog) {
        AlertDialog(
            onDismissRequest = { showFinishBookDialog = false },
            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
            title = { Text("Reached End of Book") },
            text = {
                Text("You've reached the end of \"${uiState.book?.title ?: "this book"}\". Mark this book as Finished?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.markCurrentBookFinished(true)
                        showFinishBookDialog = false
                    },
                    modifier = Modifier.testTag("confirm_finish_book_button")
                ) {
                    Text("Mark as Finished")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFinishBookDialog = false }) {
                    Text("Keep Reading")
                }
            }
        )
    }

    if (showAudiobookAvailablePrompt && primaryAudiobook != null) {
        val syncedCh = (uiState.book?.currentChapterIndex ?: uiState.currentChapterIndex) + 1
        AlertDialog(
            onDismissRequest = { showAudiobookAvailablePrompt = false },
            icon = { Icon(Icons.Default.Headphones, contentDescription = null) },
            title = { Text("Audiobook Audio Available") },
            text = {
                Text(
                    "This book has exported audiobook audio (${primaryAudiobook.chapterCount} chapter(s)). " +
                        "Switch to the Audiobook Player synced around Chapter $syncedCh or continue reading here?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAudiobookAvailablePrompt = false
                        viewModel.syncCurrentProgressToAudiobook(primaryAudiobook) { aid ->
                            freezeViewport()
                            onOpenAudiobook(aid)
                        }
                    },
                    modifier = Modifier.testTag("reader_prompt_open_audiobook_button")
                ) {
                    Text("Listen in Audiobook Player")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAudiobookAvailablePrompt = false },
                    modifier = Modifier.testTag("reader_prompt_continue_reading_button")
                ) {
                    Text("Continue Reading")
                }
            }
        )
    }

    val queuedTtsAction = pendingTtsActionDuringExport
    if (queuedTtsAction != null) {
        AlertDialog(
            onDismissRequest = { pendingTtsActionDuringExport = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Audio Export in Progress") },
            text = {
                Text(
                    "Live TTS playback and background audio export share the same speech engine. " +
                        "Playing TTS right now can degrade audio quality or cause exported chapters to skip sentences."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { pendingTtsActionDuringExport = null },
                    modifier = Modifier.testTag("reader_wait_for_export_button")
                ) {
                    Text("Wait for Export")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingTtsActionDuringExport = null
                        queuedTtsAction()
                    },
                    modifier = Modifier.testTag("reader_play_tts_anyway_button")
                ) {
                    Text("Play Anyway")
                }
            }
        )
    }
}

/**
 * TOC rows used to render "144." in a leading column and then the book's own title,
 * which often already begins with its number, giving "144. 140. Title" (8.7).
 * The number is stripped only when it matches this chapter's position, so a title
 * that legitimately starts with a number keeps it.
 */
private fun stripLeadingChapterNumber(title: String, index: Int): String {
    val trimmed = title.trim()
    val match = Regex("^(\\d{1,4})\\s*[.):\\u2013\\u2014-]?\\s+").find(trimmed) ?: return trimmed
    val number = match.groupValues[1].toIntOrNull() ?: return trimmed
    if (number != index + 1) return trimmed
    val rest = trimmed.substring(match.range.last + 1).trim()
    return rest.ifBlank { trimmed }
}
