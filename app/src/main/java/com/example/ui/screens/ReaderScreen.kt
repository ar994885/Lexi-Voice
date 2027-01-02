package com.example.ui.screens

import com.example.ui.theme.chromeAppBarHeight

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Image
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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
import com.example.ui.components.FootnotePopupOverlay
import com.example.ui.components.FootnoteReturnBanner
import com.example.ui.components.InBookSearchSheet
import com.example.data.prefs.forReaderDocument
import com.example.data.prefs.readerColorHex
import com.example.data.prefs.ReaderPaperTexture
import com.example.ui.components.ReaderBackgroundStore
import com.example.ui.components.ReaderStatusFooter
import com.example.ui.components.ReaderRulerOverlay
import com.example.ui.components.ReaderNavigationDrawer
import com.example.ui.components.ReaderDrawerTab
import com.example.ui.components.ReaderPerformanceHud
import com.example.data.prefs.ReaderLookup
import com.example.data.prefs.ReaderGestureKind
import com.example.data.prefs.ReaderGestureValue
import com.example.data.prefs.ReaderTapAction
import com.example.ui.components.ReaderGestureControls
import com.example.ui.components.ReaderGesturePreview
import com.example.ui.components.ReaderAppearanceBottomBar
import com.example.ui.components.ReaderAudioPlayerDockedBar
import com.example.ui.components.ReaderControlSheet
import com.example.ui.components.ReaderMiscSheet
import com.example.data.prefs.ReaderMode
import com.example.ui.components.PagedReader
import com.example.ui.components.ReaderAxisState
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
import com.example.data.prefs.ReaderToolbarAction
import com.example.data.prefs.ReaderToolbarSettings
import com.example.data.prefs.ToolbarPlacement
import com.example.ui.components.ReaderToolbarItem
import com.example.ui.components.ReaderTopShortcuts
import com.example.ui.components.ReaderMoreDrawer
import com.example.ui.components.ReaderToolbarSettingsSheet
import com.example.ui.components.toolbarIcon
import androidx.compose.ui.graphics.toArgb
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Pause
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
    initialBookmarks: Boolean = false,
    initialReaderTour: String = "",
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
    // Resolve the saved book profile before mounting either renderer; never briefly apply a
    // different book's typography or recalculate with initial placeholder settings.
    val scopedSettings = key(bookId) {
        val value by remember(bookId) { app.preferencesRepository.readerSettingsForBook(bookId) }
            .collectAsStateWithLifecycle(initialValue = null)
        value
    }
    val persistedReaderSettings = scopedSettings ?: return
    val benchmarkController = remember(bookId, readerSessionId) { com.example.ui.components.ReaderBenchmarkController() }
    val benchmarkUiState by benchmarkController.uiState.collectAsStateWithLifecycle()
    val benchmarkRunning = benchmarkUiState.running
    val chapterBenchmarkController = remember(bookId, readerSessionId) { com.example.ui.components.ChapterTransitionBenchmarkController() }
    val chapterBenchmarkUiState by chapterBenchmarkController.uiState.collectAsStateWithLifecycle()
    val chapterBenchmarkRunning = chapterBenchmarkUiState.running
    val anyBenchmarkRunning = benchmarkRunning || chapterBenchmarkRunning
    val readerSettings = benchmarkController.overrideSettings ?: chapterBenchmarkController.overrideSettings ?: persistedReaderSettings
    var pendingBenchmarkRestore by remember(bookId, readerSessionId) {
        mutableStateOf<com.example.ui.components.BenchmarkRestoreSnapshot?>(null)
    }
    var pendingChapterBenchmarkRestore by remember(bookId, readerSessionId) {
        mutableStateOf<com.example.ui.components.BenchmarkRestoreSnapshot?>(null)
    }
    // The Studio benchmark temporarily uses the live reader. Keep the original
    // saved position protected until a NEW, matching chapter presentation is verified.
    var restoreNavigationSeq by remember(bookId, readerSessionId) { mutableStateOf<Long?>(null) }
    var restorePresentedNavigationSeq by remember(bookId, readerSessionId) { mutableStateOf<Long?>(null) }
    var restoreObservedPage by remember(bookId, readerSessionId) { mutableStateOf<Int?>(null) }
    var restoreObservedRatio by remember(bookId, readerSessionId) { mutableStateOf<Float?>(null) }
    var restoreObservedScroll by remember(bookId, readerSessionId) { mutableStateOf<Int?>(null) }
    var restoringChapterTrack by remember(bookId, readerSessionId) { mutableStateOf(false) }
    var benchmarkRestoreFailed by remember(bookId, readerSessionId) { mutableStateOf(false) }
    val restoreRequest = pendingBenchmarkRestore ?: pendingChapterBenchmarkRestore
    val restoringBenchmark = restoreRequest != null
    fun benchmarkProtected(): Boolean =
        benchmarkController.isRunning || chapterBenchmarkController.isRunning ||
            pendingBenchmarkRestore != null || pendingChapterBenchmarkRestore != null || benchmarkRestoreFailed
    fun restoreTargetsCurrentNavigation(): Boolean =
        restoreNavigationSeq?.let { uiState.navigationSeq > it } == true &&
            pendingBenchmarkRestore?.let {
                uiState.currentChapterIndex == it.chapterIndex &&
                    readerSettings.readingMode == it.settings.readingMode
            } == true
    fun observingRestore(): Boolean =
        restoreTargetsCurrentNavigation() && restorePresentedNavigationSeq == uiState.navigationSeq

    fun noteRestoreDocumentPresented() {
        if (!restoreTargetsCurrentNavigation()) return
        restorePresentedNavigationSeq = uiState.navigationSeq
        restoreObservedPage = null
        restoreObservedRatio = null
        restoreObservedScroll = null
    }

    val lastChapterLoadMeta by viewModel.lastChapterLoadMeta.collectAsStateWithLifecycle()
    LaunchedEffect(lastChapterLoadMeta) {
        lastChapterLoadMeta?.let { chapterBenchmarkController.onChapterLoadMeta(it) }
    }
    val benchmarkClipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val benchmarkSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val report = benchmarkController.activeReport ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val saved = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(report.toJson().toByteArray(Charsets.UTF_8))
                } ?: error("Could not open destination file")
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    if (saved.isSuccess) "Benchmark report saved" else (saved.exceptionOrNull()?.message ?: "Could not save benchmark report"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
    val chapterBenchmarkSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val report = chapterBenchmarkController.activeReport ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val saved = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(report.toJson().toByteArray(Charsets.UTF_8))
                } ?: error("Could not open destination file")
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    if (saved.isSuccess) "Chapter transitions report saved" else (saved.exceptionOrNull()?.message ?: "Could not save report"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
    DisposableEffect(benchmarkController, chapterBenchmarkController) {
        onDispose {
            if (benchmarkController.isRunning) benchmarkController.cancel("Reader closed")
            if (chapterBenchmarkController.isRunning) chapterBenchmarkController.cancel("Reader closed")
        }
    }
    val toolbarPreferences by app.preferencesRepository.readerToolbarSettings.collectAsStateWithLifecycle(initialValue=ReaderToolbarSettings())
    val importedCustomFonts by viewModel.importedCustomFonts.collectAsStateWithLifecycle()
    val allBookmarksAndHighlights by viewModel.bookmarksAndHighlights.collectAsStateWithLifecycle(initialValue = emptyList())
    val ttsState by TtsStateHolder.state.collectAsStateWithLifecycle()
    val exportProgress by ExportStateHolder.state.collectAsStateWithLifecycle()

    val benchmarkAudioState by com.example.audiobook.M4bPlayerStateHolder.state.collectAsStateWithLifecycle()
    LaunchedEffect(anyBenchmarkRunning, ttsState.isPlaying, benchmarkAudioState.isPlaying, exportProgress.isRunning) {
        if (ttsState.isPlaying || benchmarkAudioState.isPlaying || exportProgress.isRunning) {
            if (benchmarkController.isRunning) benchmarkController.cancel("Playback or export started")
            if (chapterBenchmarkController.isRunning) chapterBenchmarkController.cancel("Playback or export started")
        }
    }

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
    var showBookmarksSheet by rememberSaveable(bookId,initialBookmarks) { mutableStateOf(initialBookmarks) }
    var showImagesDrawer by remember { mutableStateOf(false) }
    var showNotesDrawer by remember { mutableStateOf(false) }
    var showEditedTermsSheet by remember { mutableStateOf(false) }
    var termPrefill by remember { mutableStateOf("") }
    var termSelection by remember(bookId) { mutableStateOf<com.example.ui.components.ReaderTermSelection?>(null) }
    var paragraphSelection by remember(bookId) { mutableStateOf<com.example.ui.components.ReaderParagraphSelection?>(null) }
    val editedTerms by viewModel.editedTerms.collectAsStateWithLifecycle()
    val currentEditChapterKey = uiState.chapters.getOrNull(uiState.currentChapterIndex)?.href.orEmpty()

    // Chapter-pull gesture feedback: direction, tension, and the brief commit spin.
    var pullDirection by remember { mutableIntStateOf(0) }
    var pullProgress by remember { mutableFloatStateOf(0f) }
    var pullCommitting by remember { mutableStateOf(false) }
    var pullThresholdClicked by remember { mutableStateOf(false) }
    val pullHaptics = LocalHapticFeedback.current
    var axisState by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, uiState.navigationSeq, readerSettings.readingMode) {
        mutableStateOf(ReaderAxisState.forMode(readerSettings.readingMode))
    }
    // This is a visual translation, never padding/reflow. The reader retains
    // the same viewport size, sentence positions and scroll extent.
    val pullPaperOffsetDp by animateFloatAsState(
        targetValue = if (readerSettings.readingMode == ReaderMode.SCROLL && !axisState.isLogicalScrollerX)
            chapterPullOffsetDp(pullDirection, pullProgress) else 0f,
        animationSpec = tween(if (pullDirection == 0) 180 else 36),
        label = "chapterPullPaper"
    )
    val horizontalPullMotion = remember(readerSessionId) { com.example.ui.components.HorizontalPullMotion() }
    LaunchedEffect(uiState.currentChapterIndex, uiState.navigationSeq, axisState.isLogicalScrollerX, readerSettings.readingMode) {
        horizontalPullMotion.reset()
        pullDirection = 0
        pullProgress = 0f
        pullThresholdClicked = false
    }
    // Title of the chapter just crossed into, held for the bubble's lifetime.
    // Null means no bubble; the timer below clears it back to null.
    var seamlessBannerTitle by remember { mutableStateOf<String?>(null) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var initialReaderOptionsTab by remember { mutableIntStateOf(0) }
    var showPerformanceHud by remember(bookId) { mutableStateOf(false) }
    // Plain holder: frame samples do not invalidate the reader composition.
    val lastFrameSample = remember(bookId) { java.util.concurrent.atomic.AtomicReference<Pair<String,com.example.ui.components.ReaderFrameSummary>?>(null) }
    val utilityState=remember(bookId){com.example.ui.components.ReaderUtilityState()}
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
    var backgroundImportRunning by remember { mutableStateOf(false) }
    fun importBackground(uri: android.net.Uri) {
        if (backgroundImportRunning) return
        backgroundImportRunning = true
        scope.launch {
            try {
                val token = withContext(Dispatchers.IO) { ReaderBackgroundStore.importImage(context,uri) }
                app.preferencesRepository.updateReaderSettingsForBook(bookId) {
                    it.copy(themeDecor=it.themeDecor.copy(texture=ReaderPaperTexture.CUSTOM,customBackgroundId=token))
                }
                withContext(Dispatchers.IO) {
                    // Only app-created background derivatives, never the user's image or EPUB.
                    runCatching { ReaderBackgroundStore.pruneDerivatives(context,token,readerSettings.themeDecor.customBackgroundId) }
                }
            } catch(cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch(e: OutOfMemoryError) {
                snackbarHostState.showSnackbar("Image is too large to prepare. Choose a smaller image.")
            } catch(e: com.example.export.LowStorageException) {
                snackbarHostState.showSnackbar(e.message ?: "Not enough storage to prepare this background image.")
            } catch(e: Exception) {
                val msg = if (com.example.export.StoragePreflight.isOutOfSpaceError(e)) {
                    "Not enough storage to prepare this background image. Your previous background was kept."
                } else {
                    "Could not load background image"
                }
                snackbarHostState.showSnackbar(msg)
            } finally {
                backgroundImportRunning=false
            }
        }
    }
    val backgroundPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(::importBackground)
    }
    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importCustomFont(context, it, bookId) }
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
    var showToolbarEditor by remember { mutableStateOf(false) }
    var autoScrollRequested by remember(bookId, uiState.currentChapterIndex, readerSettings.readingMode) { mutableStateOf(false) }
    val gesturePreview = remember(bookId,uiState.currentChapterIndex,readerSettings.readingMode) { mutableStateOf<ReaderGestureValue?>(null) }
    var showAudioPlayerBar by remember { mutableStateOf(false) }
    var showReaderChrome by remember { mutableStateOf(true) }
    var scrollScreenfuls by remember(readerSessionId,uiState.currentChapterIndex,readerSettings.readingMode) { mutableStateOf<Pair<Int,Int>?>(null) }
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
    var webActionTrigger by remember(bookId, readerSettings.readingMode) { mutableStateOf<Pair<String, Long>?>(null) }
    var targetAnchorTrigger by remember(bookId, readerSettings.readingMode) { mutableStateOf<Pair<String, Long>?>(null) }
    var targetScrollYTrigger by remember(bookId, readerSettings.readingMode) { mutableStateOf<Pair<Int, Long>?>(null) }
    var selectedWordForRule by remember(bookId, uiState.currentChapterIndex) { mutableStateOf("") }
    var selectedSentenceForAction by remember(bookId, uiState.currentChapterIndex) { mutableIntStateOf(-1) }
    var selectionRectInfo by remember(bookId, uiState.currentChapterIndex) { mutableStateOf(TextSelectionRectInfo()) }
    var webViewContainerSize by remember { mutableStateOf(IntSize.Zero) }
    var selectionPillSize by remember { mutableStateOf(IntSize.Zero) }
    var showQuickRuleDialog by remember { mutableStateOf(false) }
    var showShareChapterSheet by remember { mutableStateOf(false) }
    var activeReaderTourKey by remember(bookId, initialReaderTour) { mutableStateOf(initialReaderTour) }
    val allLibraryBooks by remember { app.database.bookDao().observeAllVisibleBooks() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    // Seeds are delivered by the current open request. Including the
    // loaded book key handles a saved chapter whose index is also the loading
    // placeholder (0). Subsequent chapter navigation explicitly supplies zero.
    var latestScrollY by rememberSaveable(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, uiState.navigationSeq) {
        mutableIntStateOf(uiState.initialScrollOffset)
    }
    var chapterProgressRatio by rememberSaveable(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, uiState.navigationSeq) {
        mutableFloatStateOf(uiState.initialPagedRatio)
    }
    var viewportPresented by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, uiState.navigationSeq, readerSettings.readingMode) {
        mutableStateOf(false)
    }
    var chapterPresented by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, uiState.navigationSeq) {
        mutableStateOf(false)
    }
    var lastReaderMode by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex) {
        mutableStateOf(readerSettings.readingMode)
    }
    // Hold only the already presented renderer during a same-chapter mode
    // switch. The incoming engine prepares behind it and signals visual readiness.
    var presentedReaderMode by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, uiState.navigationSeq) {
        mutableStateOf<ReaderMode?>(null)
    }
    val modeHandoffPending = presentedReaderMode != null && presentedReaderMode != readerSettings.readingMode
    // Capture the outgoing visible sentence once, before composing the incoming engine.
    // Null means capture is pending; -1 permits the ratio fallback on non-text pages.
    var modeHandoffSentence by remember(readerSessionId, uiState.book?.id, uiState.currentChapterIndex, uiState.navigationSeq, readerSettings.readingMode) {
        mutableStateOf<Int?>(null)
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
    LaunchedEffect(bookId, uiState.currentChapterIndex, readerSettings.readingMode) {
        if (selectedWordForRule.isNotBlank() || selectionRectInfo.text.isNotBlank()) {
            selectedWordForRule = ""
            selectedSentenceForAction = -1
            selectionRectInfo = TextSelectionRectInfo()
        }
    }

    var wasLifecyclePaused by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> wasLifecyclePaused = true
                Lifecycle.Event.ON_RESUME -> {
                    if (wasLifecyclePaused) {
                        wasLifecyclePaused = false
                        if(!utilityState.resumeBlocked && !benchmarkProtected())viewModel.reloadCurrentChapterForRules()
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
    val footnotePopup by viewModel.footnotePopup.collectAsStateWithLifecycle()
    val footnoteOrigin by viewModel.footnoteOrigin.collectAsStateWithLifecycle()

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
    DisposableEffect(readerSettings.volumeKeysTurnPages, readerSettings.gestures.invertVolume, bookId, uiState.currentChapterIndex, readerSettings.readingMode) {
        if (readerSettings.volumeKeysTurnPages) {
            onRegisterVolumeKeyHandler { keyCode ->
                if (benchmarkProtected()) keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN else when (keyCode) {
                    KeyEvent.KEYCODE_VOLUME_DOWN -> {
                        followEnabled = false
                        pageFlipTrigger = (if (readerSettings.gestures.invertVolume) -1 else 1) to System.nanoTime()
                        autoScrollRequested = false
                        true
                    }
                    KeyEvent.KEYCODE_VOLUME_UP -> {
                        followEnabled = false
                        pageFlipTrigger = (if (readerSettings.gestures.invertVolume) 1 else -1) to System.nanoTime()
                        autoScrollRequested = false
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
    var readerForeground by remember(readerSessionId) {
        mutableStateOf(readerLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    LaunchedEffect(pendingChapterBenchmarkRestore, anyBenchmarkRunning, readerForeground) {
        val pending = pendingChapterBenchmarkRestore ?: return@LaunchedEffect
        if (!anyBenchmarkRunning && readerForeground) {
            restoringChapterTrack = true
            pendingBenchmarkRestore = pending
            pendingChapterBenchmarkRestore = null
        }
    }
    LaunchedEffect(pendingBenchmarkRestore, anyBenchmarkRunning, readerForeground) {
        val pending = pendingBenchmarkRestore ?: return@LaunchedEffect
        if (anyBenchmarkRunning || !readerForeground || restoreNavigationSeq != null) return@LaunchedEffect
        restoreNavigationSeq = uiState.navigationSeq
        restorePresentedNavigationSeq = null
        restoreObservedPage = null
        restoreObservedRatio = null
        restoreObservedScroll = null
        // No queued slider, flip, anchor, or scroll trigger from the benchmark
        // or previous renderer may override the new document's restore seed.
        targetPageTrigger = null
        pageFlipTrigger = null
        scrollFractionTrigger = null
        targetAnchorTrigger = null
        targetScrollYTrigger = null
        webActionTrigger = null
        // Horizontal Paged restoration uses its captured page exactly; vertical
        // and Flow keep their existing ratio/scroll restore. A new navigation
        // sequence is part of both renderers' content keys.
        val target = com.example.ui.components.benchmarkRestoreTarget(
            pending.settings.readingMode, pending.originalLogicalScrollerX, pending.page, pending.ratio
        )
        viewModel.selectChapter(
            chapterIndex = pending.chapterIndex,
            restoredScrollOffset = pending.scrollY,
            restoredPagedRatio = target.pagedRatio,
            allowTtsChapterRestart = false,
            suppressHistoryWrite = true,
            restoredPageIndex = target.pageIndex
        )
    }
    LaunchedEffect(pendingBenchmarkRestore, restoreNavigationSeq, restorePresentedNavigationSeq, viewportPresented,
        presentedReaderMode, restoreObservedPage, restoreObservedRatio, restoreObservedScroll,
        axisState, uiState.navigationSeq, readerForeground) {
        val pending = pendingBenchmarkRestore ?: return@LaunchedEffect
        if (!readerForeground || !observingRestore() || !viewportPresented ||
            presentedReaderMode != pending.settings.readingMode ||
            axisState.isLogicalScrollerX != pending.originalLogicalScrollerX) return@LaunchedEffect
        val matches = com.example.ui.components.benchmarkRestorePositionMatches(
            pending.settings.readingMode, pending.originalLogicalScrollerX,
            pending.page, pending.ratio, pending.scrollY,
            restoreObservedPage, restoreObservedRatio, restoreObservedScroll
        )
        if (matches) {
            if (restoringChapterTrack) chapterBenchmarkController.confirmRestoration()
            else benchmarkController.confirmRestoration()
            showReaderChrome = pending.showChrome
            followEnabled = pending.followEnabled
            autoScrollRequested = pending.autoScrollRequested && !TtsStateHolder.state.value.isPlaying &&
                !com.example.audiobook.M4bPlayerStateHolder.state.value.isPlaying && !axisState.isLogicalScrollerX
            pendingBenchmarkRestore = null
            restoreNavigationSeq = null
            restorePresentedNavigationSeq = null
            restoringChapterTrack = false
        }
    }
    fun stopBenchmarkRestoration(reason: String) {
        if (pendingBenchmarkRestore == null && pendingChapterBenchmarkRestore == null) return
        if (pendingChapterBenchmarkRestore != null || restoringChapterTrack)
            chapterBenchmarkController.recordRestoreFailure(reason)
        else benchmarkController.recordRestoreFailure(reason)
        // Show the partial report now; protect the durable pre-benchmark seed
        // until the user leaves and reopens the book. No benchmark position save.
        benchmarkRestoreFailed = true
        pendingChapterBenchmarkRestore = null
        pendingBenchmarkRestore = null
        restoreNavigationSeq = null
        restorePresentedNavigationSeq = null
        restoringChapterTrack = false
    }
    // Start the deadline when any restore is requested, not only when the
    // navigation callback arrives. Backgrounding must not silently restart it.
    LaunchedEffect(restoreRequest) {
        val request = restoreRequest ?: return@LaunchedEffect
        kotlinx.coroutines.delay(16_000L)
        if (pendingBenchmarkRestore === request || pendingChapterBenchmarkRestore === request) {
            stopBenchmarkRestoration("RESTORE_TIMEOUT")
        }
    }
    LaunchedEffect(modeHandoffPending, readerSettings.readingMode, readerForeground) {
        if (modeHandoffPending && readerForeground) {
            kotlinx.coroutines.delay(450)
            if (modeHandoffSentence == null) modeHandoffSentence = -1
        }
    }
    LaunchedEffect(modeHandoffPending, readerSettings.readingMode, readerForeground) {
        if (modeHandoffPending && readerForeground) {
            // Surface watchdog exposes a retry after eight seconds. Do not
            // indefinitely hide its error controls behind the old renderer.
            kotlinx.coroutines.delay(9_000)
            presentedReaderMode = readerSettings.readingMode
        }
    }
    val timeClock = remember(readerSessionId) { com.example.ui.ReaderForegroundClock() }
    val flushViewport by rememberUpdatedState<() -> Unit>({
        if (!viewportFrozen && viewportPresented && !uiState.isLoading && uiState.book?.id == bookId) {
            if (!benchmarkProtected()) {
                if (!axisState.isLogicalScrollerX) {
                    viewModel.saveScrollProgress(if (readerSettings.readingMode == ReaderMode.SCROLL) latestScrollY else 0)
                }
                viewModel.flushPagedRatio(chapterProgressRatio)
            }
        }
    })
    val freezeViewport by rememberUpdatedState<() -> Unit>({
        if (!viewportFrozen) {
            flushViewport()
            viewportFrozen = true
        }
    })
    val utilityActions=com.example.ui.components.rememberReaderUtilityActions(
        state=utilityState,repository=app.backupSyncRepository,
        flushViewport=flushViewport,freezeViewport=freezeViewport,
        awaitViewportSaves={viewModel.awaitViewportSaves()},
        closeAppearance={showAppearanceSheet=false;autoScrollRequested=false},
        exitReader=onBack
    )
    DisposableEffect(readerLifecycleOwner, readerSessionId) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    if (benchmarkController.isRunning) {
                        benchmarkController.cancel("Activity paused")
                    }
                    if (chapterBenchmarkController.isRunning) {
                        chapterBenchmarkController.cancel("Activity paused")
                    }
                    readerForeground = false
                    viewModel.recordReaderForegroundTime(bookId,timeClock.checkpoint(android.os.SystemClock.uptimeMillis(),false))
                    freezeViewport()
                }
                Lifecycle.Event.ON_RESUME -> {
                    readerForeground = true
                    if (!utilityState.resumeBlocked) viewportFrozen = false
                }
                else -> Unit
            }
        }
        readerLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { readerLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // A coarse clock is active only while the real chapter is visible and resumed.
    // No frame callbacks, TTS clock, screen wake lock or library progress writes.
    val countReaderTime = !anyBenchmarkRunning && readerForeground && !viewportFrozen && viewportPresented && !uiState.isLoading &&
        uiState.book?.id == bookId && !showAppearanceSheet && !showMoreMenu && !showToolbarEditor && !showTtsSheet &&
        !showTocSheet && !showBookmarksSheet && !showImagesDrawer && !showNotesDrawer &&
        !showSearchSheet && !showEditedTermsSheet && !showCharacterCastSheet && !noteDraftOpen && noteTargetId == null &&
        !showCustomCssDialog && !showCustomThemeDialog && !showQuickRuleDialog && !showShareChapterSheet && !utilityState.blocksReading
    LaunchedEffect(readerSessionId,countReaderTime) {
        if (!countReaderTime) return@LaunchedEffect
        timeClock.checkpoint(android.os.SystemClock.uptimeMillis(),true)
        try {
            while (true) {
                kotlinx.coroutines.delay(30_000L)
                viewModel.recordReaderForegroundTime(bookId,timeClock.checkpoint(android.os.SystemClock.uptimeMillis(),true))
            }
        } finally {
            viewModel.recordReaderForegroundTime(bookId,timeClock.checkpoint(android.os.SystemClock.uptimeMillis(),false))
        }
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
        if (changedMode && !modeHandoffPending && !benchmarkProtected() && readerSettings.readingMode == ReaderMode.SCROLL && chapterProgressRatio > 0f) {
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

    val restoreSameChapterFootnoteOrigin: (String?, Int, Float) -> Unit = { anchorId, scrollOffset, pagedRatio ->
        when {
            !anchorId.isNullOrBlank() -> targetAnchorTrigger = anchorId to System.nanoTime()
            readerSettings.readingMode == ReaderMode.PAGED || axisState.isLogicalScrollerX -> {
                scrollFractionTrigger = pagedRatio.coerceIn(0f, 1f) to System.nanoTime()
            }
            else -> targetScrollYTrigger = scrollOffset.coerceAtLeast(0) to System.nanoTime()
        }
    }

    BackHandler {
        when {
            benchmarkController.isRunning -> benchmarkController.cancel("Cancelled by user")
            chapterBenchmarkController.isRunning -> chapterBenchmarkController.cancel("Cancelled by user")
            restoringBenchmark -> stopBenchmarkRestoration("RESTORE_CANCELLED")
            footnotePopup != null -> viewModel.dismissFootnotePopup()
            footnoteOrigin != null && uiState.book?.id == footnoteOrigin?.bookId -> {
                viewModel.returnToFootnoteOrigin(restoreSameChapterFootnoteOrigin)
            }
            else -> {
                freezeViewport()
                onBack()
            }
        }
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
    DisposableEffect(readerSettings.showSystemStatusBar, readerSettings.gestures.immersive, hostActivity) {
        val window = hostActivity?.window
        val controller = window?.let { WindowInsetsControllerCompat(it, it.decorView) }
        if (window != null) {
            runCatching {
                if (readerSettings.gestures.immersive) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller?.hide(WindowInsetsCompat.Type.systemBars())
                } else if (readerSettings.showSystemStatusBar) {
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
                controller?.show(if(readerSettings.gestures.immersive) WindowInsetsCompat.Type.systemBars() else WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    LaunchedEffect(ttsState.chapterIndex, isTtsPlayingThisBook) {
        if (!benchmarkProtected() && isTtsPlayingThisBook && ttsState.chapterIndex != uiState.currentChapterIndex) {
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

    val toggleReaderChrome: () -> Unit = {
        if (selectedWordForRule.isNotBlank()) clearTextSelection()
        else {
            val hiding = showReaderChrome
            if (!hiding && showAudioPlayerBar) showAudioPlayerBar = false
            else { showReaderChrome = !showReaderChrome; if (hiding) showAudioPlayerBar = false }
        }
    }
    val readerTap: ((Int)->Unit)? = if (readerSettings.gestures.customTapZones) { zone ->
        autoScrollRequested = false
        if (selectedWordForRule.isNotBlank()) clearTextSelection()
        else if (zone in 0..8) when(readerSettings.gestures.mapFor(readerSettings.readingMode==ReaderMode.PAGED)[zone]) {
            ReaderTapAction.MENU -> toggleReaderChrome()
            ReaderTapAction.CONTENTS -> showTocSheet = true
            ReaderTapAction.MARKS -> showBookmarksSheet = true
            ReaderTapAction.BOOKMARK -> viewModel.toggleBookmarkAtCurrentPosition(if (isTtsPlayingThisBook) ttsState.sentenceIndex else 0)
            ReaderTapAction.PREVIOUS_PAGE -> { followEnabled=false; pageFlipTrigger=-1 to System.nanoTime() }
            ReaderTapAction.NEXT_PAGE -> { followEnabled=false; pageFlipTrigger=1 to System.nanoTime() }
            ReaderTapAction.PREVIOUS_CHAPTER -> if(uiState.currentChapterIndex>0) viewModel.selectChapter(uiState.currentChapterIndex-1,jumpToEnd=true)
            ReaderTapAction.NEXT_CHAPTER -> if(uiState.currentChapterIndex<uiState.chapters.lastIndex) viewModel.selectChapter(uiState.currentChapterIndex+1)
            ReaderTapAction.TTS -> triggerReadAloudAction()
            ReaderTapAction.OPTIONS -> { initialReaderOptionsTab=0;showAppearanceSheet=true }
            ReaderTapAction.NONE -> Unit
        }
        Unit
    } else null
    val pageTurnSoundPlayer = remember(context.applicationContext) {
        com.example.ui.components.PageTurnSoundPlayer(context = context.applicationContext)
    }
    DisposableEffect(pageTurnSoundPlayer) {
        onDispose { pageTurnSoundPlayer.release() }
    }
    val pageTurnSound: ()->Unit = {
        if(!benchmarkProtected() && readerSettings.pageTurnSound) pageTurnSoundPlayer.play()
    }
    val pageTurnHaptic: ()->Unit = {
        if(!benchmarkProtected() && readerSettings.gestures.turnHaptics) pullHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val settingsBrightness=readerSettings.brightnessLevel
    val gestureBrightness = remember(settingsBrightness, context) {
        if(settingsBrightness<0f) runCatching {
            android.provider.Settings.System.getInt(context.contentResolver,android.provider.Settings.System.SCREEN_BRIGHTNESS,180)/255f
        }.getOrDefault(.7f).coerceIn(.05f,1f) else settingsBrightness
    }
    fun previewWindowBrightness(value:Float) {
        hostActivity?.window?.let { window ->
            val attrs=window.attributes
            if(kotlin.math.abs(attrs.screenBrightness-value) >= .01f) {
                attrs.screenBrightness=value
                window.attributes=attrs
            }
        }
    }
    val readerGestures = if(readerSettings.gestures.leftBrightness || readerSettings.gestures.rightFontSize || readerSettings.gestures.pinchFontSize)
        ReaderGestureControls(readerSettings.gestures,gestureBrightness,readerSettings.fontSizeSp,
            onPreview={ value ->
                gesturePreview.value=value
                if(value.kind==ReaderGestureKind.BRIGHTNESS)previewWindowBrightness(value.value)
            },
            onFinished={ value ->
                val was=gesturePreview.value
                gesturePreview.value=null
                when(value?.kind){
                    ReaderGestureKind.BRIGHTNESS -> viewModel.updateReaderSettings(bookId){it.copy(brightnessLevel=value.value)}
                    ReaderGestureKind.FONT_SIZE -> viewModel.updateReaderSettings(bookId){it.copy(fontSizeSp=value.value.roundToInt().toFloat().coerceIn(12f,36f),
                        typography=it.typography.copy(overrideTextSize=true).withExplicitOverride(com.example.data.prefs.TypographyOverrideField.TEXT_SIZE))}
                    null -> if(was?.kind==ReaderGestureKind.BRIGHTNESS) previewWindowBrightness(settingsBrightness)
                }
            }) else null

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

    // A single action catalogue drives the visible bars and More. Moving a control
    // changes only native chrome, never the reading engines or player.
    val darkToolbarTheme=if(isCustomTheme)androidx.core.graphics.ColorUtils.calculateLuminance(effectiveChromeBg.toArgb())<.42 else theme.isDark
    val runToolbarAction:(ReaderToolbarAction)->Unit={ action ->
        showMoreMenu=false
        when(action){
            ReaderToolbarAction.SEARCH->showSearchSheet=true
            ReaderToolbarAction.IMAGES->showImagesDrawer=true
            ReaderToolbarAction.BOOKMARK->viewModel.toggleBookmarkAtCurrentPosition(if(isTtsPlayingThisBook)ttsState.sentenceIndex else 0)
            ReaderToolbarAction.CONTENTS->showTocSheet=true
            ReaderToolbarAction.MODE->viewModel.updateReaderSettings(bookId){it.copy(readingMode=if(it.readingMode==ReaderMode.PAGED)ReaderMode.SCROLL else ReaderMode.PAGED)}
            ReaderToolbarAction.DAY_NIGHT->viewModel.updateReaderSettings(bookId){current->
                val options=current.themeDecor
                val preferred=if(darkToolbarTheme)options.lastDayTheme else options.lastNightTheme
                val candidate=runCatching{ReaderThemeMode.valueOf(preferred)}.getOrNull()
                val candidateDark=if(candidate==ReaderThemeMode.CUSTOM)
                    runCatching{androidx.core.graphics.ColorUtils.calculateLuminance(android.graphics.Color.parseColor(current.customThemeBgHex))<.42}.getOrDefault(false)
                    else candidate?.isDark
                val next=if(candidate!=null&&candidateDark!=darkToolbarTheme)candidate
                    else if(darkToolbarTheme)ReaderThemeMode.WARM_SEPIA else ReaderThemeMode.DARK_SLATE
                current.copy(themeMode=next,themeDecor=if(darkToolbarTheme)options.copy(lastNightTheme=current.themeMode.name)
                    else options.copy(lastDayTheme=current.themeMode.name))
            }
            ReaderToolbarAction.THEMES->{initialReaderOptionsTab=1;showAppearanceSheet=true}
            ReaderToolbarAction.LISTEN->triggerReadAloudAction()
            ReaderToolbarAction.OPTIONS->{initialReaderOptionsTab=0;showAppearanceSheet=true}
            ReaderToolbarAction.PREVIOUS->if(uiState.currentChapterIndex>0)viewModel.selectChapter(uiState.currentChapterIndex-1)
            ReaderToolbarAction.NEXT->if(uiState.currentChapterIndex<uiState.chapters.lastIndex)viewModel.selectChapter(uiState.currentChapterIndex+1)
            ReaderToolbarAction.MARKS->showBookmarksSheet=true
            ReaderToolbarAction.NOTES->showNotesDrawer=true
            ReaderToolbarAction.AUTO_SCROLL->if(readerSettings.readingMode==ReaderMode.SCROLL && !axisState.isLogicalScrollerX)autoScrollRequested=!autoScrollRequested
            ReaderToolbarAction.CAST->showCharacterCastSheet=true
            ReaderToolbarAction.EDIT_TEXT->{termPrefill="";termSelection=null;paragraphSelection=null;showEditedTermsSheet=true}
            ReaderToolbarAction.PRONUNCIATION->{freezeViewport();onOpenPronunciationRules(bookId)}
            ReaderToolbarAction.READ_ALONG->primaryAudiobook?.let{audiobook->viewModel.syncCurrentProgressToAudiobook(audiobook){aid->freezeViewport();onOpenAudiobook(aid)} }
            ReaderToolbarAction.EXPORT_BOOK->{freezeViewport();onExportEditedBook(bookId)}
            ReaderToolbarAction.CREATE_AUDIO->uiState.book?.let{book->
                ExportChaptersActivity.launchForBook(context=context,title=book.title,author=book.author,
                    fileKey=book.fileKey,isDirectPath=book.isDirectPath,coverPath=book.coverPath)
            }
            ReaderToolbarAction.SHARE_CHAPTER->{showMoreMenu=false;showShareChapterSheet=true}
            ReaderToolbarAction.BOOK_DETAILS->{freezeViewport();onOpenBookDetails(bookId)}
            ReaderToolbarAction.PERFORMANCE->{if(!showPerformanceHud)lastFrameSample.set(null);showPerformanceHud=!showPerformanceHud}
            ReaderToolbarAction.CUSTOMIZE->{autoScrollRequested=false;showToolbarEditor=true}
            ReaderToolbarAction.BACK_LIBRARY->{freezeViewport();onBack()}
        }
    }
    val dispatchToolbarAction by rememberUpdatedState(runToolbarAction)
    val toolbarBookReady=uiState.book?.id==bookId && !uiState.isLoading
    // TTS word progress changes often. Skip rebuilding the native shortcut catalogue
    // unless a displayed label, enabled state or count actually changed.
    val toolbarItems=remember(toolbarBookReady,uiState.currentChapterIndex,uiState.chapters.size,
        chapterHasBookmark,isTtsPlayingThisBook,readerSettings.readingMode,axisState.isLogicalScrollerX,darkToolbarTheme,
        autoScrollRequested,bookCharacters.size,allBookmarksAndHighlights.size,editedTerms.size,
        showPerformanceHud,primaryAudiobook?.id) { ReaderToolbarAction.entries.associateWith { action ->
        val bookReady=toolbarBookReady
        val enabled=when(action){
            ReaderToolbarAction.PREVIOUS->bookReady&&uiState.currentChapterIndex>0
            ReaderToolbarAction.NEXT->bookReady&&uiState.currentChapterIndex<uiState.chapters.lastIndex
            ReaderToolbarAction.AUTO_SCROLL->bookReady&&readerSettings.readingMode==ReaderMode.SCROLL&&!axisState.isLogicalScrollerX
            ReaderToolbarAction.READ_ALONG->bookReady&&primaryAudiobook!=null
            ReaderToolbarAction.MODE,ReaderToolbarAction.DAY_NIGHT,ReaderToolbarAction.THEMES,
            ReaderToolbarAction.OPTIONS,ReaderToolbarAction.PERFORMANCE,ReaderToolbarAction.CUSTOMIZE,
            ReaderToolbarAction.BACK_LIBRARY->true
            else->bookReady
        }
        val icon=when(action){
            ReaderToolbarAction.BOOKMARK->if(chapterHasBookmark)Icons.Default.Bookmark else Icons.Default.BookmarkAdd
            ReaderToolbarAction.DAY_NIGHT->if(darkToolbarTheme)Icons.Default.DarkMode else Icons.Default.BrightnessHigh
            ReaderToolbarAction.LISTEN->if(isTtsPlayingThisBook)Icons.Default.Pause else Icons.Default.Headphones
            else->action.toolbarIcon()
        }
        val shortLabel=when(action){
            ReaderToolbarAction.MODE->if(readerSettings.readingMode==ReaderMode.PAGED)"Paged"else"Flow"
            ReaderToolbarAction.DAY_NIGHT->if(darkToolbarTheme)"Night"else"Day"
            ReaderToolbarAction.SEARCH->"Search"
            ReaderToolbarAction.BOOKMARK->"Bookmark"
            ReaderToolbarAction.LISTEN->"Listen"
            ReaderToolbarAction.OPTIONS->"Options"
            ReaderToolbarAction.MARKS->"Marks"
            ReaderToolbarAction.NOTES->"Notes"
            ReaderToolbarAction.AUTO_SCROLL->"Auto-scroll"
            ReaderToolbarAction.CAST->"Voices"
            ReaderToolbarAction.EDIT_TEXT->"Edit text"
            ReaderToolbarAction.PRONUNCIATION->"Pronounce"
            ReaderToolbarAction.READ_ALONG->"Read-along"
            ReaderToolbarAction.EXPORT_BOOK->"Export"
            ReaderToolbarAction.CREATE_AUDIO->"Create"
            ReaderToolbarAction.SHARE_CHAPTER->"Share chap."
            ReaderToolbarAction.BOOK_DETAILS->"Details"
            ReaderToolbarAction.PERFORMANCE->"HUD"
            ReaderToolbarAction.CUSTOMIZE->"Toolbars"
            ReaderToolbarAction.PREVIOUS->"Previous"
            ReaderToolbarAction.NEXT->"Next"
            ReaderToolbarAction.BACK_LIBRARY->"Library"
            else->action.title
        }
        val title=when(action){
            ReaderToolbarAction.BOOKMARK->if(chapterHasBookmark)"Remove bookmark on this page"else"Bookmark this page"
            ReaderToolbarAction.MODE->"Reading mode · ${shortLabel}"
            ReaderToolbarAction.DAY_NIGHT->if(darkToolbarTheme)"Switch to day theme"else"Switch to night theme"
            ReaderToolbarAction.AUTO_SCROLL->if(autoScrollRequested)"Stop auto-scroll"else"Start auto-scroll"
            ReaderToolbarAction.CAST->"Character voices (${bookCharacters.size})"
            ReaderToolbarAction.MARKS->"Bookmarks & highlights (${allBookmarksAndHighlights.size})"
            ReaderToolbarAction.EDIT_TEXT->"Edit book text (${editedTerms.size})"
            ReaderToolbarAction.PERFORMANCE->if(showPerformanceHud)"Hide performance HUD"else"Show performance HUD"
            else->action.title
        }
        val description=when(action){
            ReaderToolbarAction.CUSTOMIZE->"Place shortcuts in the top or bottom bar and hide the slider"
            ReaderToolbarAction.AUTO_SCROLL->if(enabled)"Touch the page to stop"else"Available in Continuous Flow"
            ReaderToolbarAction.READ_ALONG->if(enabled)"Open the synced audiobook at this sentence"else"No synced audiobook"
            ReaderToolbarAction.IMAGES->"Browse illustrations and export original image files"
            ReaderToolbarAction.EDIT_TEXT->"Non-destructive edits and separate EPUB export"
            ReaderToolbarAction.PRONUNCIATION->"Change speech only"
            ReaderToolbarAction.EXPORT_BOOK->"Save a separate copy; the original stays as it is"
            ReaderToolbarAction.CREATE_AUDIO->"MP3 chapters"
            ReaderToolbarAction.SHARE_CHAPTER->"Share the full current chapter as text, .md, .txt, or .html"
            ReaderToolbarAction.PERFORMANCE->"Measured UI frame timings, not WebView compositor FPS"
            else->null
        }
        ReaderToolbarItem(action,icon,shortLabel,title,description,enabled){dispatchToolbarAction(action)}
    } }
    val topToolbarItems=remember(toolbarPreferences.top,toolbarItems){toolbarPreferences.top.mapNotNull(toolbarItems::get)}
    val bottomToolbarItems=remember(toolbarPreferences.bottom,toolbarItems){toolbarPreferences.bottom.mapNotNull(toolbarItems::get)}
    ReaderBoxBoundary(
        modifier = modifier
            .fillMaxSize()
            .background(effectiveBg)
    ) {
        // Full-Screen Book Content & Quiet Running Footer (edge-to-edge).
        // The reading Column is independent of transient chrome visibility. Floating bars
        // temporarily cover the edges and hiding them reveals exactly the same text;
        // they never change WebView dimensions or page counts.
        ReaderColumnBoundary(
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

            ReaderBoxBoundary(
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

                        val renderModes = if (modeHandoffPending && modeHandoffSentence == null) {
                            listOfNotNull(presentedReaderMode)
                        } else listOfNotNull(
                            readerSettings.readingMode,
                            presentedReaderMode?.takeIf { it != readerSettings.readingMode }
                        )
                        for (renderMode in renderModes) key(renderMode) {
                            val isTargetMode = renderMode == readerSettings.readingMode
                            Box(Modifier.fillMaxSize().zIndex(if (isTargetMode) 0f else 1f)) {
                        if (renderMode == ReaderMode.PAGED) {
                            // Both engines coexist only during the short visual handoff.
                            PagedReader(
                                fileKey = book.fileKey,
                                isDirectPath = book.isDirectPath,
                                chapterPayload = payload,
                                navigationSequence = uiState.navigationSeq,
                                // During a fast handoff the previous cache emissions can
                                // still belong to the chapter we just left. Never animate
                                // a wrong chapter as the newly requested neighbour.
                                prevChapterPayload = prevChapterNeighbor?.takeIf { it.chapterIndex == payload.chapterIndex - 1 },
                                nextChapterPayload = nextChapterNeighbor?.takeIf { it.chapterIndex == payload.chapterIndex + 1 },
                                readerSettings = readerSettings.copy(readingMode = renderMode).forReaderDocument(),
                                activeSentenceIndex = activeGlobalIdx,
                                hasPrevChapter = uiState.currentChapterIndex > 0,
                                hasNextChapter = uiState.currentChapterIndex < uiState.chapters.lastIndex,
                                chapterHighlights = chapterHighlights,
                                wordPaint = wordPaintFrame,
                                enableSentenceTap = false,
                                onSentenceTapped = { _ -> },
                                onPrevChapterRequested = request@{
                                    if (!isTargetMode || uiState.currentChapterIndex <= 0) return@request false
                                    if (benchmarkProtected()) return@request false
                                    viewModel.selectChapter(uiState.currentChapterIndex - 1, jumpToEnd = true)
                                    true
                                },
                                onNextChapterRequested = request@{
                                    if (!isTargetMode || benchmarkProtected()) return@request false
                                    if (uiState.currentChapterIndex < uiState.chapters.lastIndex) {
                                        viewModel.selectChapter(uiState.currentChapterIndex + 1)
                                        true
                                    } else {
                                        if (!book.isFinished) showFinishBookDialog = true
                                        false
                                    }
                                },
                                onEndOfBookReached = request@{
                                    if (!isTargetMode) return@request
                                    if (uiState.currentChapterIndex >= uiState.chapters.lastIndex && !book.isFinished) {
                                        showFinishBookDialog = true
                                    }
                                },
                                onTextSelectedWithSentence = selection@{ selected, sentIdx ->
                                    if (!isTargetMode) return@selection
                                    selectedWordForRule = selected.trim()
                                    selectedSentenceForAction = sentIdx
                                },
                                onHighlightTapped = { id -> if (isTargetMode) noteTargetId = id },
                                onTextSelectedWithRect = selection@{ rectInfo ->
                                    if (!isTargetMode) return@selection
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
                                targetPageTrigger = targetPageTrigger.takeIf { isTargetMode },
                                pageFlipTrigger = pageFlipTrigger.takeIf { isTargetMode },
                                ratioJumpTrigger = scrollFractionTrigger.takeIf { isTargetMode },
                                webActionTrigger = webActionTrigger.takeIf { isTargetMode },
                                targetAnchorTrigger = targetAnchorTrigger.takeIf { isTargetMode },
                                onPageStateChanged = { cur, tot ->
                                    if (isTargetMode && !viewportFrozen) {
                                        if (observingRestore()) restoreObservedPage = cur
                                        currentPage = cur
                                        totalPages = tot
                                        benchmarkController.onPageStateChanged(cur, tot)
                                        chapterBenchmarkController.onPageStateChanged(uiState.currentChapterIndex, cur, tot)
                                    }
                                },
                                followSpeech = isTargetMode && !benchmarkProtected() && followEnabled && isTtsPlayingThisBook,
                                jumpToHighlightedSentence = isTargetMode && !benchmarkProtected() && !isTtsPlayingThisBook && uiState.jumpHighlightSentenceIndex >= 0,
                                onUserPageNavigation = { if (isTargetMode) followEnabled = false },
                                onVisibleSentenceChanged = { idx ->
                                    if (isTargetMode && !viewportFrozen) pagedVisibleSentence = idx
                                },
                                onProgressRatioChanged = { ratio ->
                                    if (isTargetMode && !viewportFrozen) {
                                        viewportPresented = true
                                        chapterPresented = true
                                        chapterBenchmarkController.onScrollFractionChanged(uiState.currentChapterIndex, ratio)
                                        if (observingRestore()) restoreObservedRatio = ratio
                                        if (!benchmarkProtected() || observingRestore()) chapterProgressRatio = ratio
                                        if (!benchmarkProtected()) viewModel.savePagedRatio(ratio)
                                    }
                                },
                                onCenterTapped = { if (isTargetMode) toggleReaderChrome() },
                                gestureControls = readerGestures.takeIf { isTargetMode },
                                onTapZone = readerTap.takeIf { isTargetMode },
                                onPageTurnHaptic = { if (isTargetMode) pageTurnHaptic() },
                                onPageTurnSound = { if (isTargetMode) pageTurnSound() },
                                onExternalLinkClicked = { url -> if (isTargetMode) pendingExternalUrl = url },
                                onInternalLinkClicked = targetLink@{ rawHref ->
                                    if (!isTargetMode) return@targetLink
                                    viewModel.navigateToInternalLink(rawHref) { anchor ->
                                        targetAnchorTrigger = anchor to System.nanoTime()
                                    }
                                },
                                onFootnoteLinkClicked = targetLink@{ payloadJson ->
                                    if (!isTargetMode) return@targetLink
                                    viewModel.onFootnoteReferenceClicked(
                                        payloadJson = payloadJson,
                                        currentScrollOffset = 0,
                                        currentPagedRatio = chapterProgressRatio,
                                        isPagedMode = true
                                    )
                                },
                                onFootnoteBacklinkClicked = targetLink@{ rawHref ->
                                    if (!isTargetMode) return@targetLink
                                    viewModel.handleFootnoteBacklink(
                                        rawHref = rawHref,
                                        onSameChapterAnchor = { anchor -> targetAnchorTrigger = anchor to System.nanoTime() },
                                        onSameChapterRestore = restoreSameChapterFootnoteOrigin
                                    )
                                },
                                captureHandoffAnchor = !isTargetMode && modeHandoffPending && modeHandoffSentence == null,
                                onHandoffAnchorCaptured = { index ->
                                    if (!isTargetMode && modeHandoffPending && modeHandoffSentence == null) modeHandoffSentence = index
                                },
                                initialHandoffSentence = modeHandoffSentence?.takeIf { isTargetMode && modeHandoffPending },
                                initialHandoffRatio = chapterProgressRatio.takeIf { isTargetMode && modeHandoffPending },
                                onDocumentPresented = {
                                    if (isTargetMode) {
                                        presentedReaderMode = renderMode
                                        noteRestoreDocumentPresented()
                                        benchmarkController.onDocumentPresented(renderMode)
                                        chapterBenchmarkController.onDocumentPresented(uiState.currentChapterIndex, renderMode)
                                    }
                                },
                                onAxisStateChanged = { next ->
                                    if (isTargetMode) {
                                        axisState = next
                                        benchmarkController.onAxisStateChanged(next)
                                        chapterBenchmarkController.onAxisStateChanged(next)
                                        if (next.isLogicalScrollerX) autoScrollRequested = false
                                    }
                                },
                                onTurnTelemetry = { rec ->
                                    if (isTargetMode) {
                                        benchmarkController.onTurnTelemetry(rec)
                                        chapterBenchmarkController.onTurnTelemetry(rec)
                                    }
                                },
                                onTurnCapturePhaseChanged = { active ->
                                    if (isTargetMode) {
                                        benchmarkController.setCapturePhase(active)
                                        chapterBenchmarkController.setCapturePhase(active)
                                    }
                                },
                                onChapterSurfaceEvent = { ev ->
                                    if (isTargetMode) chapterBenchmarkController.onSurfaceEvent(ev)
                                },
                                onPullProgress = pullProgress@{ dir, progress ->
                                    if (!isTargetMode) return@pullProgress
                                    if (axisState.isLogicalScrollerX) {
                                        horizontalPullMotion.update(scope, axisState.axis, dir, progress)
                                    } else {
                                        pullDirection = when (dir) {
                                            ChapterPullDirection.NEXT -> 1
                                            ChapterPullDirection.PREV -> -1
                                            ChapterPullDirection.NONE -> 0
                                        }
                                        pullProgress = progress
                                    }
                                    if (dir == ChapterPullDirection.NONE) {
                                        pullThresholdClicked = false
                                    } else if (progress >= 1f && !pullThresholdClicked) {
                                        pullThresholdClicked = true
                                        if (!benchmarkProtected()) pullHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                },
                                modifier = Modifier.fillMaxSize().graphicsLayer {
                                    translationX = horizontalPullMotion.offsetDp.floatValue.dp.toPx()
                                }
                            )
                        } else {
                            EpubWebView(
                                fileKey = book.fileKey,
                                isDirectPath = book.isDirectPath,
                                chapterPayload = payload,
                                navigationSequence = uiState.navigationSeq,
                                readerSettings = readerSettings.copy(readingMode = renderMode).forReaderDocument(),
                                activeSentenceIndex = activeGlobalIdx,
                                hasPrevChapter = uiState.currentChapterIndex > 0,
                                hasNextChapter = uiState.currentChapterIndex < uiState.chapters.lastIndex,
                                chapterHighlights = chapterHighlights,
                                wordPaint = wordPaintFrame,
                                enableSentenceTap = false,
                                onSentenceTapped = { _ -> },
                                onPullPrevChapter = request@{
                                    if (!isTargetMode || benchmarkProtected()) return@request
                                    pullCommitting = true
                                    followEnabled = false
                                    if (uiState.currentChapterIndex > 0) {
                                        // Pulling back has to land at the END of the previous
                                        // chapter. This used to depend on paged mode, which is
                                        // retired, so it always opened at the chapter's start.
                                        viewModel.selectChapter(uiState.currentChapterIndex - 1, jumpToEnd = true)
                                    }
                                },
                                onPullNextChapter = request@{
                                    if (!isTargetMode || benchmarkProtected()) return@request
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
                                onEndOfBookReached = request@{
                                    if (!isTargetMode) return@request
                                    if (uiState.currentChapterIndex >= uiState.chapters.lastIndex && !book.isFinished) {
                                        showFinishBookDialog = true
                                    }
                                },
                                // Handed back to the WebView once, on the first page load after a
                                // configuration change; the WebView ignores it for later loads.
                                initialScrollY = latestScrollY,
                                scrollFractionTrigger = scrollFractionTrigger.takeIf { isTargetMode },
                                onScreenfulsChanged = if (readerSettings.footer.enabled &&
                                    (readerSettings.footer.chapterPages || readerSettings.footer.bookPages)) { page, count ->
                                    if (isTargetMode && !viewportFrozen) scrollScreenfuls = page to count
                                } else null,
                                onScrollFractionChanged = { fraction ->
                                    if (isTargetMode && !viewportFrozen) {
                                        chapterProgressRatio = fraction
                                        if (observingRestore()) restoreObservedRatio = fraction
                                        benchmarkController.onScrollFractionChanged(fraction)
                                        chapterBenchmarkController.onScrollFractionChanged(uiState.currentChapterIndex, fraction)
                                        if (axisState.isLogicalScrollerX) {
                                            viewportPresented = true
                                            chapterPresented = true
                                            if (!benchmarkProtected()) viewModel.savePagedRatio(fraction)
                                        }
                                    }
                                },
                                followTrigger = followTrigger.takeIf { isTargetMode && !benchmarkProtected() && followEnabled && isTtsPlayingThisBook && it?.first == ttsState.sentenceIndex },
                                followAnchorFraction = 0.4f,
                                focusMode = isTargetMode && !benchmarkProtected() && followEnabled && isTtsPlayingThisBook,
                                onUserScrollStarted = { if (isTargetMode) { followEnabled = false; autoScrollRequested = false } },
                                autoScrollEnabled = isTargetMode && !benchmarkProtected() && autoScrollRequested && !axisState.isLogicalScrollerX && !viewportFrozen && !ttsState.isPlaying &&
                                    footnotePopup == null &&
                                    !showAppearanceSheet && !showTtsSheet && !showMoreMenu && !showTocSheet &&
                                    !showBookmarksSheet && !showImagesDrawer && !showNotesDrawer && !showSearchSheet && !showEditedTermsSheet &&
                                    !showCustomCssDialog && !showCustomThemeDialog &&
                                    !showCharacterCastSheet && !noteDraftOpen && noteTargetId == null &&
                                    selectedWordForRule.isBlank(),
                                autoScrollSpeed = readerSettings.focus.scrollSpeed,
                                onAutoScrollStopped = { if (isTargetMode) autoScrollRequested = false },
                                onScrollChanged = { y ->
                                    if (isTargetMode && !viewportFrozen) {
                                        viewportPresented = true
                                        chapterPresented = true
                                        if (observingRestore()) restoreObservedScroll = y
                                        if (!benchmarkProtected() || observingRestore()) latestScrollY = y
                                        if (!benchmarkProtected()) viewModel.saveScrollProgressDebounced(y)
                                    }
                                },
                                onTextSelectedWithSentence = selection@{ selected, sentIdx ->
                                    if (!isTargetMode) return@selection
                                    selectedWordForRule = selected.trim()
                                    selectedSentenceForAction = sentIdx
                                },
                                onHighlightTapped = { id -> if (isTargetMode) noteTargetId = id },
                                onTextSelectedWithRect = selection@{ rectInfo ->
                                    if (!isTargetMode) return@selection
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
                                targetPageTrigger = targetPageTrigger.takeIf { isTargetMode },
                                pageFlipTrigger = pageFlipTrigger.takeIf { isTargetMode },
                                webActionTrigger = webActionTrigger.takeIf { isTargetMode },
                                targetAnchorTrigger = targetAnchorTrigger.takeIf { isTargetMode },
                                targetScrollYTrigger = targetScrollYTrigger.takeIf { isTargetMode },
                                onPageStateChanged = { cur, tot ->
                                    if (isTargetMode && !viewportFrozen) {
                                        if (observingRestore()) restoreObservedPage = cur
                                        currentPage = cur
                                        totalPages = tot
                                    }
                                },
                                onCenterTapped = { if (isTargetMode) toggleReaderChrome() },
                                gestureControls = readerGestures.takeIf { isTargetMode },
                                onTapZone = readerTap.takeIf { isTargetMode },
                                onPageTurnHaptic = { if (isTargetMode) pageTurnHaptic() },
                                onExternalLinkClicked = { url ->
                                    if (isTargetMode) pendingExternalUrl = url
                                },
                                onInternalLinkClicked = targetLink@{ rawHref ->
                                    if (!isTargetMode) return@targetLink
                                    viewModel.navigateToInternalLink(rawHref) { anchor ->
                                        targetAnchorTrigger = anchor to System.nanoTime()
                                    }
                                },
                                onFootnoteLinkClicked = targetLink@{ payloadJson ->
                                    if (!isTargetMode) return@targetLink
                                    viewModel.onFootnoteReferenceClicked(
                                        payloadJson = payloadJson,
                                        currentScrollOffset = latestScrollY,
                                        currentPagedRatio = chapterProgressRatio,
                                        isPagedMode = false
                                    )
                                },
                                onFootnoteBacklinkClicked = targetLink@{ rawHref ->
                                    if (!isTargetMode) return@targetLink
                                    viewModel.handleFootnoteBacklink(
                                        rawHref = rawHref,
                                        onSameChapterAnchor = { anchor -> targetAnchorTrigger = anchor to System.nanoTime() },
                                        onSameChapterRestore = restoreSameChapterFootnoteOrigin
                                    )
                                },
                                captureHandoffAnchor = !isTargetMode && modeHandoffPending && modeHandoffSentence == null,
                                onHandoffAnchorCaptured = { index ->
                                    if (!isTargetMode && modeHandoffPending && modeHandoffSentence == null) modeHandoffSentence = index
                                },
                                initialHandoffSentence = modeHandoffSentence?.takeIf { isTargetMode && modeHandoffPending },
                                initialHandoffRatio = chapterProgressRatio.takeIf { isTargetMode && modeHandoffPending },
                                initialPagedRatio = chapterProgressRatio.takeIf { it > 0f },
                                onAxisStateChanged = { next ->
                                    if (isTargetMode) {
                                        axisState = next
                                        benchmarkController.onAxisStateChanged(next)
                                        chapterBenchmarkController.onAxisStateChanged(next)
                                        if (next.isLogicalScrollerX) autoScrollRequested = false
                                    }
                                },
                                onDocumentPresented = {
                                    if (isTargetMode) {
                                        presentedReaderMode = renderMode
                                        noteRestoreDocumentPresented()
                                        benchmarkController.onDocumentPresented(renderMode)
                                        chapterBenchmarkController.onDocumentPresented(uiState.currentChapterIndex, renderMode)
                                    }
                                },
                                onChapterSurfaceEvent = { ev ->
                                    if (isTargetMode) chapterBenchmarkController.onSurfaceEvent(ev)
                                },
                                modifier = Modifier.fillMaxSize().graphicsLayer {
                                    translationY = pullPaperOffsetDp.dp.toPx()
                                    translationX = horizontalPullMotion.offsetDp.floatValue.dp.toPx()
                                },
                                onPullProgress = pullProgress@{ dir, progress ->
                                    if (!isTargetMode) return@pullProgress
                                    if (axisState.isLogicalScrollerX) {
                                        horizontalPullMotion.update(scope, axisState.axis, dir, progress)
                                    } else {
                                        pullDirection = when (dir) {
                                            ChapterPullDirection.NEXT -> 1
                                            ChapterPullDirection.PREV -> -1
                                            ChapterPullDirection.NONE -> 0
                                        }
                                        pullProgress = progress
                                    }
                                    if (dir == ChapterPullDirection.NONE) {
                                        pullThresholdClicked = false
                                    } else if (progress >= 1f && !pullThresholdClicked) {
                                        pullThresholdClicked = true
                                        if (!benchmarkProtected()) pullHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                }
                            )
                        }
                            }
                        }
                        if (modeHandoffPending) {
                            // The outgoing surface is display-only; don't replay a
                            // tap or swipe in either engine before the handoff.
                            Box(Modifier.matchParentSize().zIndex(2f).pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                }
                            })
                        }
                        SeamlessChapterTransitionBanner(
                            chapterTitle = seamlessBannerTitle,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 12.dp)
                        )
                        ReaderPullRing(
                            paperOffsetDp = if (readerSettings.readingMode == ReaderMode.SCROLL && !axisState.isLogicalScrollerX) pullPaperOffsetDp else 0f,
                            committing = pullCommitting,
                            hasTarget = if (pullPaperOffsetDp <= 0f) {
                                uiState.currentChapterIndex < uiState.chapters.lastIndex
                            } else {
                                uiState.currentChapterIndex > 0
                            },
                            accent = MaterialTheme.colorScheme.primary
                        )
                        if (axisState.isLogicalScrollerX) {
                            com.example.ui.components.ReaderHorizontalPullRing(
                                paperOffsetDp = horizontalPullMotion.offsetDp,
                                axis = axisState.axis,
                                committing = pullCommitting,
                                hasPrev = uiState.currentChapterIndex > 0,
                                hasNext = uiState.currentChapterIndex < uiState.chapters.lastIndex,
                                accent = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (!uiState.isLoading && uiState.errorMessage == null && readerSettings.focus.ruler) {
                    ReaderRulerOverlay(readerSettings.focus, { fraction ->
                        viewModel.updateReaderSettings(bookId) { it.copy(focus=it.focus.copy(rulerPosition=fraction)) }
                    }, Modifier.matchParentSize())
                }

                ReaderGesturePreview(gesturePreview,Modifier.align(Alignment.TopCenter).padding(top=12.dp))

                // Floating Selection Action Pill anchored directly above (or below near top edge) selected text
                val showSelectionPill = selectedWordForRule.isNotBlank() && uiState.book != null
                if (showSelectionPill) {
                    val offsetPx = remember(
                        selectionRectInfo,
                        selectionPillSize,
                        webViewContainerSize
                    ) {
                        val gapPx = with(density) { 10.dp.roundToPx() }
                        val edgeMarginPx = with(density) { 8.dp.roundToPx() }
                        com.example.ui.components.SelectionPillAnchor.computeOffset(
                            rect = selectionRectInfo,
                            containerWidthPx = webViewContainerSize.width,
                            containerHeightPx = webViewContainerSize.height,
                            pillWidthPx = selectionPillSize.width,
                            pillHeightPx = selectionPillSize.height,
                            gapPx = gapPx,
                            edgeMarginPx = edgeMarginPx,
                            topInsetPx = edgeMarginPx
                        )
                    }

                    Box(
                        modifier = Modifier
                            .offset { offsetPx }
                            .onGloballyPositioned { selectionPillSize = it.size }
                    ) {
                        TextSelectionActionBar(
                            selectedText = selectedWordForRule,
                            canReadFromHere = selectedSentenceForAction >= 0,
                            defaultHighlightColor = readerSettings.focus.annotationColor,
                            onAddNote = { noteDraftOpen = true },
                            // "Edit" is a text edit, not a pronunciation rule: it opens
                            // the Edited Terms editor with this selection anchored.
                            onEditSelectedText = {
                                val info=selectionRectInfo
                                val selected=selectedWordForRule
                                val sentence=selectedSentenceForAction
                                val chapter=currentEditChapterKey
                                val payload=uiState.webChapterPayload
                                val para=payload?.paragraphs?.firstOrNull{p->p.sentences.any{it.globalIndex==sentence}}
                                val anchor=para?.editAnchor
                                clearTextSelection()
                                scope.launch {
                                    val all=withContext(Dispatchers.IO){runCatching{app.pronunciationRepository.getRulesForExport(bookId)}.getOrDefault(emptyList())}
                                    if(currentEditChapterKey!=chapter || uiState.webChapterPayload!==payload)return@launch
                                    termPrefill=selected
                                    paragraphSelection=anchor?.let{com.example.ui.components.ReaderParagraphSelection(it,para?.sentences?.firstOrNull()?.globalIndex ?: sentence,
                                        para?.sentences?.map{it.globalIndex}?.toSet().orEmpty(),chapter)}
                                    val projected=para?.let{com.example.epub.ReaderSelectionMapping.projectLegacy(it,chapter,all,bookId)}.orEmpty()
                                    val range=anchor?.let{com.example.epub.ReaderSelectionMapping.resolve(it,info.paragraphText,
                                        info.paragraphStart,info.paragraphEnd,all+projected,bookId)}
                                    val partialLegacyConflict=range!=null&&projected.any {
                                        it.startOffset<range.last+1&&range.first<it.endOffset&&
                                            (it.startOffset!=range.first||it.endOffset!=range.last+1)
                                    }
                                    termSelection=if(range!=null && anchor!=null&&!partialLegacyConflict)
                                        com.example.ui.components.ReaderTermSelection(anchor.chapterKey,sentence,range.first,range.last+1,
                                            anchor.ordinal,anchor.original,projected.firstOrNull{it.startOffset==range.first&&it.endOffset==range.last+1}?.id)
                                    else {
                                        // Old WORD format remains available for a verified single sentence
                                        // outside an eligible paragraph. Unknown offsets are never guessed.
                                        val source=payload?.sentences?.firstOrNull{it.globalIndex==sentence}?.text.orEmpty()
                                        val a=info.startOffset;val b=info.endOffset
                                        if(anchor==null&&a>=0&&b>a&&b<=source.length&&source.substring(a,b)==selected)
                                            com.example.ui.components.ReaderTermSelection(chapter,sentence,a,b,info.occurrenceIndex)
                                        else null
                                    }
                                    if (activeReaderTourKey == com.example.data.prefs.FeatureTourId.EDIT_TERMS.key) {
                                        activeReaderTourKey = ""
                                    }
                                    showEditedTermsSheet=true
                                }
                            },
                            onHighlightColor = { hex ->
                                viewModel.saveHighlight(
                                    sentenceIndex = selectedSentenceForAction.coerceAtLeast(0),
                                    selectedText = selectedWordForRule,
                                    colorHex = hex,
                                    startOffset = selectionRectInfo.startOffset,
                                    endOffset = selectionRectInfo.endOffset,
                                    highlightAll = false,
                                    highlightStyle = readerSettings.focus.annotationStyle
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
                                val selected = selectedWordForRule
                                clearTextSelection()
                                if (readerSettings.focus.lookup == ReaderLookup.DEVICE) {
                                    val lookup = Intent(Intent.ACTION_PROCESS_TEXT).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_PROCESS_TEXT, selected)
                                        putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                                    }
                                    runCatching { context.startActivity(Intent.createChooser(lookup, "Look up selected text")) }
                                        .onFailure { scope.launch { snackbarHostState.showSnackbar("No compatible lookup app available") } }
                                } else {
                                    val query = Uri.encode("define $selected")
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$query"))) }
                                }
                            },
                            onAddPronunciationRule = {
                                if (activeReaderTourKey == com.example.data.prefs.FeatureTourId.PRONUNCIATION_RULES.key) {
                                    activeReaderTourKey = ""
                                }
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
                            onShareChapter = {
                                clearTextSelection()
                                showShareChapterSheet = true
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
                fun footerAction(action:com.example.data.prefs.ReaderFooterAction):(() -> Unit)? = when(action) {
                    com.example.data.prefs.ReaderFooterAction.NONE -> null
                    com.example.data.prefs.ReaderFooterAction.BOOK_INFO -> { { freezeViewport();onOpenBookDetails(bookId) } }
                    com.example.data.prefs.ReaderFooterAction.MARKS -> { { showBookmarksSheet=true } }
                    com.example.data.prefs.ReaderFooterAction.CONTENTS -> { { showTocSheet=true } }
                }
                ReaderStatusFooter(
                    settings = readerSettings.footer,
                    onLeftCorner = if (!benchmarkProtected()) footerAction(readerSettings.gestures.footerLeft) else null,
                    onRightCorner = if (!benchmarkProtected()) footerAction(readerSettings.gestures.footerRight) else null,
                    leftLabel = readerSettings.gestures.footerLeft.label,
                    rightLabel = readerSettings.gestures.footerRight.label,
                    title = chapterTitle,
                    chapterIndex = uiState.currentChapterIndex,
                    chapterCount = uiState.chapters.size,
                    chapterRatio = chapterProgressRatio,
                    currentPage = if (readerSettings.readingMode == ReaderMode.PAGED) currentPage else scrollScreenfuls?.first ?: 0,
                    totalPages = if (readerSettings.readingMode == ReaderMode.PAGED) totalPages else scrollScreenfuls?.second ?: 0,
                    pagesKnown = if (readerSettings.readingMode == ReaderMode.PAGED) viewportPresented else scrollScreenfuls != null,
                    approximatePages = readerSettings.readingMode == ReaderMode.SCROLL || axisState.isLogicalScrollerX,
                    compatibilityLabel = axisState.compatibilityLabel,
                    background = effectiveBg,
                    foreground = readerColorHex(readerSettings.themeDecor.footerHex)?.let { Color(android.graphics.Color.parseColor(it)) } ?: effectiveSecondaryText
                )
            }
        }

        // Floating top chrome: the text is temporarily underneath the controls, not repaginated.
        AnimatedVisibility(
            visible = showReaderChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
        ) {
            Surface(
                color = effectiveChromeBg,
                shadowElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                TopAppBar(
                    modifier = Modifier.statusBarsPadding(),
                    expandedHeight = chromeAppBarHeight(),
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
                        ReaderTopShortcuts(topToolbarItems)
                        Box(modifier = Modifier.testTag("reader_top_more")) {
                            IconButton(
                                onClick = { showMoreMenu = true },
                                modifier = Modifier
                                    .size(width = 48.dp, height = 48.dp)
                                    .testTag("reader_more_menu_button")
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More")
                            }
                        }
                    }
                )
            }
        }
        // Floating bottom chrome: keep the WebView viewport fixed.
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
                .padding(bottom = if (!uiState.isLoading && uiState.errorMessage == null && uiState.chapters.isNotEmpty()) 24.dp else 0.dp)
                .fillMaxWidth()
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
                    onUpdateSettings = { transform -> viewModel.updateReaderSettings(bookId, transform) },
                    onOpenTypographySheet = { initialReaderOptionsTab=0;showAppearanceSheet = true },
                    onOpenContents = { showTocSheet=true },
                    onOpenThemes = { initialReaderOptionsTab=1;showAppearanceSheet=true },
                    onReadAloudClick = { triggerReadAloudAction() },
                    onOpenMore = { showMoreMenu = true },
                    showSeek=toolbarPreferences.showSeek,
                    customShortcuts=bottomToolbarItems
                )
            }
            }
        }

        // Native paint-only overlays are independent of document layout and never take
        // pointer input. They do not alter the EPUB, app theme, or page geometry.
        if (readerSettings.themeDecor.warmth > 0) Box(
            Modifier.matchParentSize().background(Color(0xFFFFA23A).copy(alpha = readerSettings.themeDecor.warmth.coerceIn(0,60) / 100f * .35f))
        )
        if (readerSettings.themeDecor.dimmer > 0) Box(
            Modifier.matchParentSize().background(Color.Black.copy(alpha = readerSettings.themeDecor.dimmer.coerceIn(0,70)/100f))
        )

        if(showPerformanceHud && !anyBenchmarkRunning) key(readerSettings.readingMode) {
            ReaderPerformanceHud(hostActivity?.window,Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start=12.dp,top=74.dp),
                onSample={lastFrameSample.set(readerSettings.readingMode.name to it)})
        }
        if (anyBenchmarkRunning || restoringBenchmark || benchmarkRestoreFailed) {
            Box(Modifier.matchParentSize().zIndex(100f).pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            })
        }
        if (benchmarkRunning) {
            com.example.ui.components.ReaderBenchmarkOverlay(
                state = benchmarkUiState,
                onCancel = { benchmarkController.cancel("Cancelled by user") },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(101f)
                    .statusBarsPadding()
                    .padding(top = 12.dp)
            )
        } else if (chapterBenchmarkRunning) {
            com.example.ui.components.ReaderBenchmarkOverlay(
                state = chapterBenchmarkUiState,
                onCancel = { chapterBenchmarkController.cancel("Cancelled by user") },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(101f)
                    .statusBarsPadding()
                    .padding(top = 12.dp)
            )
        } else if (restoringBenchmark) {
            com.example.ui.components.ReaderBenchmarkOverlay(
                state = com.example.ui.components.BenchmarkUiState(
                    running = true,
                    titlePrefix = "Restore",
                    modeIndex = 1,
                    totalModes = 1,
                    modeLabel = "Original reading position",
                    phaseLabel = "Returning to your original chapter and page…",
                    actionCurrent = 0,
                    actionTotal = 1,
                    liveSummary = "You can cancel restoration and save the partial report."
                ),
                onCancel = { stopBenchmarkRestoration("RESTORE_CANCELLED") },
                modifier = Modifier.align(Alignment.TopCenter).zIndex(101f).statusBarsPadding().padding(top = 12.dp)
            )
        } else if (benchmarkRestoreFailed) {
            Surface(
                modifier = Modifier.align(Alignment.TopCenter).zIndex(101f).statusBarsPadding().padding(12.dp).fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text("Original position could not be verified. Your saved reading progress is protected. Save the partial report, then reopen the book.")
                    TextButton(onClick = { freezeViewport(); onBack() }) { Text("Return to library") }
                }
            }
        }
        // Overlay only: the existing reader retains the same viewport and WebView.
        ReaderNavigationDrawer(
            visible = uiState.book?.id==bookId && (showTocSheet || showBookmarksSheet || showImagesDrawer || showNotesDrawer),
            initialTab = if(showImagesDrawer) ReaderDrawerTab.IMAGES else if(showNotesDrawer) ReaderDrawerTab.NOTES else if(showBookmarksSheet) ReaderDrawerTab.MARKS else ReaderDrawerTab.CONTENTS,
            chapters = uiState.chapters,currentChapter = uiState.currentChapterIndex,
            bookmarks = allBookmarksAndHighlights.filter{it.bookId==bookId},fileKey = uiState.book?.fileKey.orEmpty(),
            directPath = uiState.book?.isDirectPath ?: false,
            chapterLabel = { ch -> stripLeadingChapterNumber(ch.title,ch.index) },
            onClose = { showTocSheet=false;showBookmarksSheet=false;showImagesDrawer=false;showNotesDrawer=false },
            onChapter = { index ->
                showTocSheet=false;showBookmarksSheet=false;showImagesDrawer=false;showNotesDrawer=false
                autoScrollRequested=false;viewModel.selectChapter(index)
            },
            onMark = { item ->
                showTocSheet=false;showBookmarksSheet=false;showImagesDrawer=false;showNotesDrawer=false
                viewModel.requestJumpToLocation(bookId,item.chapterIndex,item.sentenceIndex)
            },
            onEditNote = { id ->
                showTocSheet=false;showBookmarksSheet=false;showImagesDrawer=false;showNotesDrawer=false;noteTargetId=id
            },
            onDeleteMark = { id -> viewModel.deleteBookmarkOrHighlight(id) }
        )

        ReaderMoreDrawer(
            visible = showMoreMenu,
            toolbarPreferences = toolbarPreferences,
            toolbarItems = toolbarItems,
            onClose = { showMoreMenu = false }
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 86.dp)
        )
    }

    ReaderCompositionSection {
        if(showToolbarEditor){
            ReaderToolbarSettingsSheet(toolbarPreferences,onApply={ updated->
                scope.launch {
                    try{
                        app.preferencesRepository.saveReaderToolbarSettings(updated)
                        showToolbarEditor=false
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){snackbarHostState.showSnackbar("Could not save toolbar settings")}
                }
            },onDismiss={showToolbarEditor=false})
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
                selection = termSelection,
                paragraphSelection = paragraphSelection,
                onSave = { edit ->
                    flushViewport()
                    viewModel.saveEditedTerm(
                        id = edit.id,
                        original = edit.original,
                        replacement = edit.replacement,
                        termScope = edit.scope,
                        matchCase = edit.matchCase,
                        sentenceIndex = edit.anchor?.sentenceIndex ?: 0,
                        startOffset = edit.anchor?.startOffset ?: 0,
                        endOffset = edit.anchor?.endOffset ?: 0,
                        chapterKey = edit.anchor?.chapterKey.orEmpty(),
                        occurrenceIndex = edit.anchor?.occurrenceIndex ?: 0,
                        enabled = edit.enabled,
                        wholeWordOnly = edit.wholeWordOnly
                    )
                },
                onDelete = { id -> flushViewport(); viewModel.deleteEditedTerm(id) },
                onEnabled = { id, enabled -> flushViewport(); viewModel.setEditedTermEnabled(id,enabled) },
                onExportCopy = { showEditedTermsSheet=false; freezeViewport(); onExportEditedBook(bookId) },
                onDismiss = {
                    showEditedTermsSheet = false
                    termPrefill = ""
                    termSelection = null
                    paragraphSelection = null
                }
            )
        }

        if (showCharacterCastSheet) {
            CharacterCastSheetHost(
                bookTitle = uiState.book?.title.orEmpty(),
                bookCharacters = bookCharacters,
                ttsState = ttsState,
                castCandidates = castCandidates,
                wholeBookScan = wholeBookScan,
                narrativeConfig = narrativeConfig,
                pendingVerificationDiff = pendingVerificationDiff,
                pendingChapterScriptDiff = pendingChapterScriptDiff,
                isAnalyzingCast = isAnalyzingCast,
                castingError = castingError,
                currentChapterIndex = uiState.currentChapterIndex,
                viewModel = viewModel,
                context = context,
                onPickCastImport = { castImportLauncher.launch(arrayOf("*/*")) },
                onPickChapterScriptImport = { chapterScriptImportLauncher.launch(arrayOf("*/*")) },
                onClearVerificationDiff = { pendingVerificationDiff = null },
                onClearChapterScriptDiff = { pendingChapterScriptDiff = null },
                onDismiss = { showCharacterCastSheet = false }
            )
        }

    }

    ReaderCompositionSection {
        // Keep benchmark dispatch closures bound to the active readingMode's triggers across
        // SCROLL <-> PAGED recompositions so programmatic turns never write to orphaned states.
        val latestBenchmarkDispatchPageFlip by rememberUpdatedState<(Int) -> Unit> { delta ->
            pageFlipTrigger = delta to System.nanoTime()
        }
        val latestBenchmarkDispatchScrollFraction by rememberUpdatedState<(Float) -> Unit> { ratio ->
            scrollFractionTrigger = ratio.coerceIn(0f, 1f) to System.nanoTime()
        }
        val latestBenchmarkDispatchPagedRatio by rememberUpdatedState<(Float) -> Unit> { ratio ->
            scrollFractionTrigger = ratio.coerceIn(0f, 1f) to System.nanoTime()
        }
        val latestBenchmarkDispatchScrollY by rememberUpdatedState<(Int) -> Unit> { y ->
            targetScrollYTrigger = y.coerceAtLeast(0) to System.nanoTime()
        }
        val latestBenchmarkSetChromeVisible by rememberUpdatedState<(Boolean) -> Unit> { visible ->
            showReaderChrome = visible
        }
        val latestBenchmarkSetFollowEnabled by rememberUpdatedState<(Boolean) -> Unit> { enabled ->
            followEnabled = enabled
        }
        val latestBenchmarkSetAutoScroll by rememberUpdatedState<(Boolean) -> Unit> { enabled ->
            autoScrollRequested = enabled
        }
        val latestBenchmarkOnBeforeRun by rememberUpdatedState<() -> Unit> {
            flushViewport()
        }
        val latestBenchmarkOnRestored by rememberUpdatedState<(com.example.ui.components.BenchmarkRestoreSnapshot) -> Unit> { restored ->
            restoringChapterTrack = false
            pendingBenchmarkRestore = restored
        }

        if (showAppearanceSheet) {
            val publisherInventory by viewModel.publisherFontInventory.collectAsStateWithLifecycle()
            val publisherLoading by viewModel.publisherFontLoading.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { if (selectedWordForRule.isNotBlank()) clearTextSelection() }
            ReaderTypographySheet(
                readerSettings = readerSettings,
                onUpdateSettings = { transform -> viewModel.updateReaderSettings(bookId, transform) },
                onOpenCustomCssDialog = { showCustomCssDialog = true },
                onOpenCustomThemeDialog = { showCustomThemeDialog = true },
                onPickCustomFont = { fontPickerLauncher.launch(arrayOf("font/ttf", "font/otf", "font/woff2", "application/x-font-ttf", "application/font-sfnt", "*/*")) },
                importedFonts = importedCustomFonts,
                publisherFontInventory=publisherInventory,
                publisherFontLoading=publisherLoading,
                onScanPublisherFonts={viewModel.scanPublisherFontInventory()},
                onSelectImportedFont = { name -> viewModel.selectCustomFont(name, bookId) },
                onDeleteImportedFont = { name -> viewModel.deleteCustomFont(name) },
                onDismiss = { showAppearanceSheet = false },
                onExportMetadata = { showAppearanceSheet = false; freezeViewport(); onExportEditedBook(bookId) },
                onPickBackground = { if (!backgroundImportRunning) backgroundPickerLauncher.launch(arrayOf("image/*")) },
                onUseCoverBackground = uiState.book?.coverPath?.takeIf { it.isNotBlank() }?.let { path ->
                    { importBackground(android.net.Uri.fromFile(java.io.File(path))) }
                },
                backgroundImportRunning = backgroundImportRunning,
                initialTab=initialReaderOptionsTab,
                autoScrollActive = autoScrollRequested,
                onToggleAutoScroll = { enabled -> autoScrollRequested = enabled && readerSettings.readingMode == ReaderMode.SCROLL && !axisState.isLogicalScrollerX },
                onOpenTts = { showAppearanceSheet = false; autoScrollRequested = false; showTtsSheet = true },
                onExportReadingBackup=utilityActions.exportBackup,
                onRestoreReadingBackup=utilityActions.restoreBackup,
                onCustomizeToolbars={showAppearanceSheet=false;autoScrollRequested=false;showToolbarEditor=true},
                isNaturalVerticalChapter = axisState.isNaturalVerticalChapter,
                isFixedLayoutVertical = axisState.isFixedLayout && axisState.isNaturalVerticalChapter,
                performanceHudEnabled = showPerformanceHud,
                onTogglePerformanceHud = { if(!showPerformanceHud)lastFrameSample.set(null);showPerformanceHud = !showPerformanceHud },
                onCopyBenchmark = { utilityActions.copyBenchmark(lastFrameSample.get()) },
                onRunBenchmark = {
                    val check = com.example.ui.components.canStartBenchmark(
                        ttsPlaying = ttsState.isPlaying,
                        audiobookPlaying = com.example.audiobook.M4bPlayerStateHolder.state.value.isPlaying,
                        alreadyRunning = benchmarkProtected(),
                        documentReady = readerForeground && !viewportFrozen && !modeHandoffPending &&
                            viewportPresented && !uiState.isLoading && uiState.webChapterPayload != null &&
                            uiState.book?.id == bookId && webViewContainerSize.width > 0 &&
                            webViewContainerSize.height > 0 && footnotePopup == null && footnoteOrigin == null && !exportProgress.isRunning
                    )
                    when (check) {
                        is com.example.ui.components.BenchmarkStartCheck.Blocked -> {
                            Toast.makeText(context, check.reason, Toast.LENGTH_LONG).show()
                        }
                        com.example.ui.components.BenchmarkStartCheck.Allowed -> {
                            val snap = com.example.ui.components.BenchmarkRestoreSnapshot(
                                settings = persistedReaderSettings,
                                chapterIndex = uiState.currentChapterIndex,
                                chapterCount = uiState.chapters.size,
                                page = currentPage,
                                ratio = chapterProgressRatio,
                                scrollY = latestScrollY,
                                showChrome = showReaderChrome,
                                followEnabled = followEnabled,
                                autoScrollRequested = autoScrollRequested,
                                viewportWidthPx = webViewContainerSize.width,
                                viewportHeightPx = webViewContainerSize.height,
                                density = context.resources.displayMetrics.density,
                                originalLogicalScrollerX = axisState.isLogicalScrollerX
                            )
                            showAppearanceSheet = false
                            benchmarkController.start(
                                scope = scope,
                                activity = hostActivity,
                                snapshot = snap,
                                currentAxis = axisState,
                                currentTotalPages = totalPages,
                                dispatchPageFlip = { delta ->
                                    latestBenchmarkDispatchPageFlip(delta)
                                },
                                dispatchScrollFraction = { ratio ->
                                    latestBenchmarkDispatchScrollFraction(ratio)
                                },
                                dispatchPagedRatio = { ratio ->
                                    latestBenchmarkDispatchPagedRatio(ratio)
                                },
                                dispatchScrollY = { y ->
                                    latestBenchmarkDispatchScrollY(y)
                                },
                                setChromeVisible = { visible -> latestBenchmarkSetChromeVisible(visible) },
                                setFollowEnabled = { enabled -> latestBenchmarkSetFollowEnabled(enabled) },
                                setAutoScroll = { enabled -> latestBenchmarkSetAutoScroll(enabled) },
                                onBeforeRun = { latestBenchmarkOnBeforeRun() },
                                awaitViewportSaves = { viewModel.awaitViewportSaves() },
                                onRestored = { restored -> latestBenchmarkOnRestored(restored) }
                            )
                        }
                    }
                },
                onRunChapterTransitionBenchmark = {
                    val check = com.example.ui.components.canStartBenchmark(
                        ttsPlaying = ttsState.isPlaying,
                        audiobookPlaying = com.example.audiobook.M4bPlayerStateHolder.state.value.isPlaying,
                        alreadyRunning = benchmarkProtected(),
                        documentReady = readerForeground && !viewportFrozen && !modeHandoffPending &&
                            viewportPresented && !uiState.isLoading && uiState.webChapterPayload != null &&
                            uiState.book?.id == bookId && webViewContainerSize.width > 0 &&
                            webViewContainerSize.height > 0 && footnotePopup == null && footnoteOrigin == null && !exportProgress.isRunning
                    )
                    when (check) {
                        is com.example.ui.components.BenchmarkStartCheck.Blocked -> {
                            Toast.makeText(context, check.reason, Toast.LENGTH_LONG).show()
                        }
                        com.example.ui.components.BenchmarkStartCheck.Allowed -> {
                            val snap = com.example.ui.components.BenchmarkRestoreSnapshot(
                                settings = persistedReaderSettings,
                                chapterIndex = uiState.currentChapterIndex,
                                chapterCount = uiState.chapters.size,
                                page = currentPage,
                                ratio = chapterProgressRatio,
                                scrollY = latestScrollY,
                                showChrome = showReaderChrome,
                                followEnabled = followEnabled,
                                autoScrollRequested = autoScrollRequested,
                                viewportWidthPx = webViewContainerSize.width,
                                viewportHeightPx = webViewContainerSize.height,
                                density = context.resources.displayMetrics.density,
                                originalLogicalScrollerX = axisState.isLogicalScrollerX
                            )
                            showAppearanceSheet = false
                            chapterBenchmarkController.start(
                                scope = scope,
                                activity = hostActivity,
                                snapshot = snap,
                                currentAxis = axisState,
                                currentTotalPages = totalPages,
                                clearNeighborCache = { viewModel.clearNeighborCacheForBenchmark() },
                                selectChapterForBenchmark = { targetIdx, jumpToEnd ->
                                    viewModel.selectChapter(
                                        chapterIndex = targetIdx,
                                        jumpToEnd = jumpToEnd,
                                        allowTtsChapterRestart = false,
                                        suppressHistoryWrite = true
                                    )
                                },
                                setChromeVisible = { visible -> latestBenchmarkSetChromeVisible(visible) },
                                setFollowEnabled = { enabled -> latestBenchmarkSetFollowEnabled(enabled) },
                                setAutoScroll = { enabled -> latestBenchmarkSetAutoScroll(enabled) },
                                onBeforeRun = { latestBenchmarkOnBeforeRun() },
                                awaitViewportSaves = { viewModel.awaitViewportSaves() },
                                onRestored = { restored ->
                                    pendingChapterBenchmarkRestore = restored
                                }
                            )
                        }
                    }
                },
                onDiagnostics = {
                    val snapshot = com.example.ui.components.ReaderDiagnosticSnapshot(
                        mode = readerSettings.readingMode.name,
                        chapter = uiState.currentChapterIndex + 1,
                        chapterCount = uiState.chapters.size,
                        viewportReady = viewportPresented,
                        progress = chapterProgressRatio
                    )
                    utilityActions.diagnostics(snapshot)
                }
            )
        }
        benchmarkController.activeReport?.takeIf { !restoringBenchmark }?.let { report ->
            com.example.ui.components.ReaderBenchmarkReportDialog(
                report = report,
                onCopyJson = {
                    benchmarkClipboard.setText(androidx.compose.ui.text.AnnotatedString(report.toJson()))
                    Toast.makeText(context, "Benchmark JSON copied", Toast.LENGTH_SHORT).show()
                },
                onSaveJson = {
                    benchmarkSaveLauncher.launch("lexivoice-benchmark-v${report.schemaVersion}.json")
                },
                onDismiss = { benchmarkController.dismissReport() }
            )
        }
        chapterBenchmarkController.activeReport?.takeIf { !restoringBenchmark }?.let { report ->
            com.example.ui.components.ChapterTransitionBenchmarkReportDialog(
                report = report,
                onCopyJson = {
                    benchmarkClipboard.setText(androidx.compose.ui.text.AnnotatedString(report.toJson()))
                    Toast.makeText(context, "Chapter transitions JSON copied", Toast.LENGTH_SHORT).show()
                },
                onSaveJson = {
                    chapterBenchmarkSaveLauncher.launch("lexivoice-chapter-transitions-v${report.schemaVersion}.json")
                },
                onDismiss = { chapterBenchmarkController.dismissReport() }
            )
        }

        if (showCustomCssDialog) {
            CustomCssEditorDialog(
                initialCss = readerSettings.customCss,
                onDismiss = { showCustomCssDialog = false },
                onSave = { newCss ->
                    viewModel.updateReaderSettings(bookId) { it.copy(customCss = newCss) }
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
                    viewModel.updateReaderSettings(bookId) {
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
                        ReaderSettingsPanel.VISUAL -> { initialReaderOptionsTab=0;showAppearanceSheet = true }
                        ReaderSettingsPanel.CONTROL -> showReaderControlSheet = true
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
                onUpdateSettings = { transform -> viewModel.updateReaderSettings(bookId, transform) },
                onDismiss = { showReaderControlSheet = false },
                isNaturalVerticalChapter = axisState.isNaturalVerticalChapter,
                isFixedLayoutVertical = axisState.isFixedLayout && axisState.isNaturalVerticalChapter
            )
        }

        if (showReaderMiscSheet) {
            ReaderMiscSheet(
                readerSettings = readerSettings,
                onUpdateSettings = { transform -> viewModel.updateReaderSettings(bookId, transform) },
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
                        colorHex = readerSettings.focus.annotationColor,
                        startOffset = selectionRectInfo.startOffset,
                        endOffset = selectionRectInfo.endOffset,
                        highlightAll = highlightAll,
                        note = note,
                        noteImage = noteDraftImage,
                        highlightStyle = readerSettings.focus.annotationStyle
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
            val ruleBooks = remember(currentBook, allLibraryBooks) {
                (listOf(currentBook) + allLibraryBooks).distinctBy { it.id }
            }
            PronunciationRuleEditorDialog(
                existingRule = null,
                defaultFindText = selectedWordForRule,
                defaultBookId = currentBook.id,
                availableBooks = ruleBooks,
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

        if (showShareChapterSheet) {
            val payload = uiState.webChapterPayload
            val chapterTitle = payload?.chapterTitle
                ?.ifBlank { uiState.chapters.getOrNull(uiState.currentChapterIndex)?.title.orEmpty() }
                .orEmpty()
                .ifBlank { "Chapter ${uiState.currentChapterIndex + 1}" }
            com.example.ui.components.ChapterShareSheet(
                bookTitle = uiState.book?.title.orEmpty(),
                chapterTitle = chapterTitle,
                paragraphs = payload?.paragraphs.orEmpty(),
                sentences = payload?.sentences.orEmpty(),
                plainText = payload?.plainText.orEmpty(),
                onDismiss = { showShareChapterSheet = false },
                onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
        }

        if (activeReaderTourKey.isNotBlank() && !showEditedTermsSheet && !showQuickRuleDialog) {
            val isEditTour = activeReaderTourKey == com.example.data.prefs.FeatureTourId.EDIT_TERMS.key
            val hasSelection = selectedWordForRule.isNotBlank()
            val guideText = if (isEditTour) {
                if (!hasSelection) "Step 1: Long-press any word or phrase in the chapter to select it."
                else "Step 2: Tap Edit on the selection bar (or open ⋮ → Edit) to open Edit Terms."
            } else {
                if (!hasSelection) "Step 1: Long-press any word or phrase in the chapter to select it."
                else "Step 2: Tap ⋮ on the selection bar, then choose Pronunciation rule."
            }
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.BottomCenter
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 72.dp)
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .testTag("reader_walkthrough_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = guideText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { activeReaderTourKey = "" },
                            modifier = Modifier.testTag("reader_walkthrough_dismiss")
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
        }

    }

    ReaderCompositionSection {
        ReaderPromptsHost(
            externalUrl = pendingExternalUrl,
            onDismissExternalUrl = { pendingExternalUrl = null },
            onConfirmExternalUrl = { url ->
                pendingExternalUrl = null
                runCatching {
                    if (isSafeExternalUrl(url)) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                }
            },
            showFinishBookDialog = showFinishBookDialog,
            bookTitle = uiState.book?.title ?: "this book",
            onDismissFinishBook = { showFinishBookDialog = false },
            onConfirmFinishBook = {
                viewModel.markCurrentBookFinished(true)
                showFinishBookDialog = false
            },
            audiobookPrompt = primaryAudiobook.takeIf { showAudiobookAvailablePrompt },
            syncedChapterNumber = (uiState.book?.currentChapterIndex ?: uiState.currentChapterIndex) + 1,
            onDismissAudiobookPrompt = { showAudiobookAvailablePrompt = false },
            onOpenAudiobookPrompt = { ab ->
                showAudiobookAvailablePrompt = false
                viewModel.syncCurrentProgressToAudiobook(ab) { aid ->
                    freezeViewport()
                    onOpenAudiobook(aid)
                }
            },
            queuedTtsAction = pendingTtsActionDuringExport,
            onDismissQueuedTts = { pendingTtsActionDuringExport = null },
            onConfirmQueuedTts = { action ->
                pendingTtsActionDuringExport = null
                action()
            }
        )

        val activeOrigin = footnoteOrigin
        FootnoteReturnBanner(
            visible = activeOrigin != null && footnotePopup == null && uiState.book?.id == activeOrigin.bookId,
            chromeVisible = showReaderChrome || showAudioPlayerBar,
            onReturnToOrigin = { viewModel.returnToFootnoteOrigin(restoreSameChapterFootnoteOrigin) },
            onDismiss = { viewModel.clearFootnoteOrigin() }
        )

        FootnotePopupOverlay(
            footnote = footnotePopup,
            onDismiss = { viewModel.dismissFootnotePopup() },
            onGoToFullNote = {
                viewModel.goToFullFootnote(
                    onSameChapterAnchor = { anchor ->
                        targetAnchorTrigger = anchor to System.nanoTime()
                    }
                )
            }
        )
    }
}

/**
 * Compose's Box/Column content is inline. ReaderScreen already has many state slots,
 * callbacks and overlays; inlining the entire hierarchy into one JVM method exceeded
 * the classfile's 64 KiB method limit. These deliberately non-inline composable boundaries
 * preserve the native layout/scopes and state ownership while generating separate methods.
 */
@Composable
private fun ReaderBoxBoundary(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier = modifier, content = content)
}

@Composable
private fun ReaderColumnBoundary(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = modifier, content = content)
}

/** No container, no padding or input changes; only a composable code-generation boundary. */
@Composable
private fun ReaderCompositionSection(content: @Composable () -> Unit) {
    content()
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

@Composable
private fun CharacterCastSheetHost(
    bookTitle: String,
    bookCharacters: List<com.example.data.db.BookCharacterEntity>,
    ttsState: com.example.tts.TtsPlaybackState,
    castCandidates: List<com.example.attribution.CastCandidate>,
    wholeBookScan: com.example.data.repo.WholeBookCastState,
    narrativeConfig: com.example.attribution.CastNarrativeConfig,
    pendingVerificationDiff: CastVerificationPack.DiffResult.Ready?,
    pendingChapterScriptDiff: ChapterScriptSharePack.ImportResult.Ready?,
    isAnalyzingCast: Boolean,
    castingError: String?,
    currentChapterIndex: Int,
    viewModel: ReaderViewModel,
    context: Context,
    onPickCastImport: () -> Unit,
    onPickChapterScriptImport: () -> Unit,
    onClearVerificationDiff: () -> Unit,
    onClearChapterScriptDiff: () -> Unit,
    onDismiss: () -> Unit
) {
    CharacterCastSheet(
        bookTitle = bookTitle,
        characters = bookCharacters,
        availableVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices },
        catalogs = ttsState.multiEngineCatalogs,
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
                    putExtra(Intent.EXTRA_SUBJECT, "Verify cast: $bookTitle")
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                context.startActivity(Intent.createChooser(send, "Share cast for AI verification"))
            }
        },
        onImportCast = onPickCastImport,
        onShareChapterForAi = {
            viewModel.buildChapterAiShareText { shareText ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(
                        Intent.EXTRA_SUBJECT,
                        "Verify chapter ${currentChapterIndex + 1} speakers: $bookTitle"
                    )
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                context.startActivity(Intent.createChooser(send, "Share chapter for AI verification"))
            }
        },
        onImportChapterScript = onPickChapterScriptImport,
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
            onClearVerificationDiff()
        },
        onDismissVerificationDiff = onClearVerificationDiff,
        onApplyChapterScriptDiff = { chapterDiff, replaceUserApproved ->
            viewModel.applyChapterAiImport(
                result = chapterDiff,
                replaceUserApproved = replaceUserApproved
            ) { message ->
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
            onClearChapterScriptDiff()
        },
        onDismissChapterScriptDiff = onClearChapterScriptDiff,
        onClearCast = { viewModel.clearCast() },
        onTestVoice = { viewModel.testVoice(it) },
        onDismiss = onDismiss
    )
}

@Composable
private fun ReaderPromptsHost(
    externalUrl: String?,
    onDismissExternalUrl: () -> Unit,
    onConfirmExternalUrl: (String) -> Unit,
    showFinishBookDialog: Boolean,
    bookTitle: String,
    onDismissFinishBook: () -> Unit,
    onConfirmFinishBook: () -> Unit,
    audiobookPrompt: com.example.data.db.AudiobookEntity?,
    syncedChapterNumber: Int,
    onDismissAudiobookPrompt: () -> Unit,
    onOpenAudiobookPrompt: (com.example.data.db.AudiobookEntity) -> Unit,
    queuedTtsAction: (() -> Unit)?,
    onDismissQueuedTts: () -> Unit,
    onConfirmQueuedTts: (() -> Unit) -> Unit
) {
    if (externalUrl != null) {
        AlertDialog(
            onDismissRequest = onDismissExternalUrl,
            title = { Text("Open External Link?") },
            text = {
                Text("Do you want to open this external web link in your browser?\n\n$externalUrl")
            },
            confirmButton = {
                Button(
                    onClick = { onConfirmExternalUrl(externalUrl) },
                    modifier = Modifier.testTag("confirm_open_external_link")
                ) {
                    Text("Open Browser")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissExternalUrl) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showFinishBookDialog) {
        AlertDialog(
            onDismissRequest = onDismissFinishBook,
            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
            title = { Text("Reached End of Book") },
            text = {
                Text("You've reached the end of \"$bookTitle\". Mark this book as Finished?")
            },
            confirmButton = {
                Button(
                    onClick = onConfirmFinishBook,
                    modifier = Modifier.testTag("confirm_finish_book_button")
                ) {
                    Text("Mark as Finished")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissFinishBook) {
                    Text("Keep Reading")
                }
            }
        )
    }

    if (audiobookPrompt != null) {
        AlertDialog(
            onDismissRequest = onDismissAudiobookPrompt,
            icon = { Icon(Icons.Default.Headphones, contentDescription = null) },
            title = { Text("Audiobook Audio Available") },
            text = {
                Text(
                    "This book has exported audiobook audio (${audiobookPrompt.chapterCount} chapter(s)). " +
                        "Switch to the Audiobook Player synced around Chapter $syncedChapterNumber or continue reading here?"
                )
            },
            confirmButton = {
                Button(
                    onClick = { onOpenAudiobookPrompt(audiobookPrompt) },
                    modifier = Modifier.testTag("reader_prompt_open_audiobook_button")
                ) {
                    Text("Listen in Audiobook Player")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissAudiobookPrompt,
                    modifier = Modifier.testTag("reader_prompt_continue_reading_button")
                ) {
                    Text("Continue Reading")
                }
            }
        )
    }

    if (queuedTtsAction != null) {
        AlertDialog(
            onDismissRequest = onDismissQueuedTts,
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
                    onClick = onDismissQueuedTts,
                    modifier = Modifier.testTag("reader_wait_for_export_button")
                ) {
                    Text("Wait for Export")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onConfirmQueuedTts(queuedTtsAction) },
                    modifier = Modifier.testTag("reader_play_tts_anyway_button")
                ) {
                    Text("Play Anyway")
                }
            }
        )
    }
}
