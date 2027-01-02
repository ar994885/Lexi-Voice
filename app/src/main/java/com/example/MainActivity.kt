package com.example

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import com.example.data.prefs.AppUiDensity
import com.example.ui.theme.LocalAppUiDensity

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.export.ExportChaptersActivity
import com.example.overlay.FloatingOverlayController
import com.example.overlay.UnifiedOverlaySource
import com.example.tts.TtsPlaybackService
import com.example.ui.AudiobooksViewModel
import com.example.ui.LibraryViewModel
import com.example.ui.ReaderViewModel
import com.example.ui.components.InAppFloatingTtsPopup
import com.example.ui.components.MiniPlayerBar
import com.example.ui.screens.AudiobooksScreen
import com.example.ui.screens.BookScreen
import com.example.ui.screens.FoldersAndPermissionsScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.M4bPlayerScreen
import com.example.ui.screens.RecentExportsScreen
import com.example.ui.screens.PasteAndSpeakScreen
import com.example.ui.screens.ReaderScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SpeakingTextProcessScreen
import com.example.ui.screens.StudioExportEpubScreen
import com.example.ui.screens.StudioScreen
import com.example.data.prefs.AppThemeMode
import com.example.data.prefs.AppColorTheme
import com.example.ui.theme.LexiVoiceTheme
import kotlinx.coroutines.flow.MutableStateFlow

object Routes {
    const val LIBRARY = "library"
    const val AUDIOBOOKS = "audiobooks"
    const val M4B_BUILDER = "m4b_builder"
    const val PASTE_SPEAK = "paste_speak"
    const val FOLDERS = "folders"
    const val AUDIO_FOLDERS = "audio_folders"
    const val SETTINGS = "settings"
    const val PERMISSIONS_REVIEW = "permissions_review"
    const val STUDIO = "studio"
    const val RECENT_EXPORTS = "recent_exports"
    const val BOOK = "book/{bookId}"
    const val EXPORT_EPUB = "export_epub/{bookId}"
    const val READER = "reader/{bookId}?marks={marks}&tour={tour}"
    const val M4B_PLAYER = "m4b_player/{audiobookId}"
    const val PRONUNCIATION_RULES = "pronunciation_rules?bookId={bookId}"

    fun bookRoute(bookId: Long): String = "book/$bookId"
    fun exportEpubRoute(bookId: Long): String = "export_epub/$bookId"
    fun readerRoute(bookId: Long, marks: Boolean = false, tour: String = ""): String {
        val params = buildList {
            if (marks) add("marks=true")
            if (tour.isNotBlank()) add("tour=${android.net.Uri.encode(tour)}")
        }
        return if (params.isEmpty()) "reader/$bookId" else "reader/$bookId?${params.joinToString("&")}"
    }
    fun m4bPlayerRoute(audiobookId: Long): String = "m4b_player/$audiobookId"
    fun pronunciationRulesRoute(bookId: Long = -1L): String = "pronunciation_rules?bookId=$bookId"
}

data class OverlayDeepLinkRequest(
    val source: UnifiedOverlaySource,
    val bookId: Long,
    val audiobookId: Long,
    val chapterIndex: Int,
    val sentenceIndex: Int,
    val timestamp: Long = System.currentTimeMillis()
)

private data class BarDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

/** The four destinations of section 5.1, in order. */
private val BAR_ITEMS = listOf(
    BarDestination(
        route = Routes.LIBRARY,
        labelRes = R.string.tab_library,
        selectedIcon = Icons.AutoMirrored.Filled.MenuBook,
        unselectedIcon = Icons.AutoMirrored.Outlined.MenuBook,
        testTag = "tab_library"
    ),
    BarDestination(
        route = Routes.AUDIOBOOKS,
        labelRes = R.string.tab_listen,
        selectedIcon = Icons.Filled.Headphones,
        unselectedIcon = Icons.Outlined.Headphones,
        testTag = "tab_listen"
    ),
    BarDestination(
        route = Routes.STUDIO,
        labelRes = R.string.tab_studio,
        selectedIcon = Icons.Filled.GraphicEq,
        unselectedIcon = Icons.Outlined.GraphicEq,
        testTag = "tab_studio"
    ),
    BarDestination(
        route = Routes.SETTINGS,
        labelRes = R.string.tab_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "tab_settings"
    )
)

// Apply navigation-bar space in the destination, never around NavHost.
// A fullscreen destination keeps its viewport throughout enter/exit transitions.
@Composable
private fun BarPaddedDestination(padding: PaddingValues, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
        content()
    }
}

/**
 * Screens that are not top level, so the bar hides on them: the reader, the player, the
 * text-rules screen, the Book detail screen (5.3), and the two Studio wizards.
 *
 * The wizards are here because they own their back handling and their own state: a tab
 * tapped mid-flow would silently abandon a half-configured build or export, losing the
 * chapter selection with no warning. The EPUB export route also has no bar item to light
 * up, so keeping the bar would draw it with nothing selected.
 */
private val BAR_HIDDEN_ROUTES = setOf(
    Routes.READER,
    Routes.M4B_PLAYER,
    Routes.PRONUNCIATION_RULES,
    Routes.BOOK,
    Routes.M4B_BUILDER,
    Routes.EXPORT_EPUB,
    Routes.PERMISSIONS_REVIEW
)

/**
 * Screens that host the in-app mini bar (S18). These are the destinations with the bottom
 * navigation, minus Quick Listen, which already draws its own docked TTS bar — two player
 * surfaces on one screen is the thing S18 forbids.
 */
private val MINI_BAR_ROUTES = setOf(
    Routes.LIBRARY,
    Routes.AUDIOBOOKS,
    Routes.AUDIO_FOLDERS,
    Routes.STUDIO,
    Routes.FOLDERS,
    Routes.SETTINGS,
    Routes.RECENT_EXPORTS
)

/**
 * Which bar item is selected for a route. The sub-screens that keep the bar (folders,
 * Quick Listen) light up the destination they will move under in a later phase, so the
 * bar never looks like nothing is selected.
 */
private fun selectedTabFor(route: String?): String? = when (route) {
    Routes.LIBRARY, Routes.FOLDERS -> Routes.LIBRARY
    Routes.AUDIOBOOKS, Routes.AUDIO_FOLDERS, Routes.PASTE_SPEAK -> Routes.AUDIOBOOKS
    Routes.STUDIO, Routes.M4B_BUILDER, Routes.RECENT_EXPORTS -> Routes.STUDIO
    Routes.SETTINGS -> Routes.SETTINGS
    else -> null
}

class MainActivity : ComponentActivity() {
    private val deepLinkFlow = MutableStateFlow<OverlayDeepLinkRequest?>(null)
    private val openRecentExportsFlow = MutableStateFlow(false)
    private val openEpubUriFlow = MutableStateFlow<Pair<android.net.Uri, String?>?>(null)
    private var volumeKeyHandler: ((Int) -> Boolean)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        TtsPlaybackService.sendAction(this, TtsPlaybackService.ACTION_INIT_ENGINES)
        handleOverlayIntent(intent)
        handleViewEpubIntent(intent)
        if (intent?.getBooleanExtra(com.example.export.AudioExportService.EXTRA_OPEN_RECENT_EXPORTS, false) == true) {
            openRecentExportsFlow.value = true
        }

        setContent {
            // The app's colour scheme: the phone's own dark mode unless the user chose one
            // in Settings. Read here, above the theme, so every screen and the floating
            // player follow the same choice.
            val prefsRepo = (application as LexiVoiceApplication).preferencesRepository
            val themeMode by prefsRepo.appThemeMode.collectAsStateWithLifecycle(
                initialValue = AppThemeMode.SYSTEM
            )
            val darkTheme = themeMode.isDark(isSystemInDarkTheme())
            val appColorTheme by prefsRepo.appColorTheme.collectAsStateWithLifecycle(
                initialValue = AppColorTheme.CLASSIC_ORANGE
            )
            val uiDensity by prefsRepo.appUiDensity.collectAsStateWithLifecycle(
                initialValue = AppUiDensity.COMPACT
            )
            val appMotionMode by prefsRepo.appMotionMode.collectAsStateWithLifecycle(
                initialValue = com.example.data.prefs.AppMotionMode.FULL
            )
            val touchVibrationEnabled by prefsRepo.touchVibrationEnabled.collectAsStateWithLifecycle(
                initialValue = true
            )
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            LexiVoiceTheme(
                darkTheme = darkTheme,
                appColorTheme = appColorTheme,
                uiDensity = uiDensity,
                appMotionMode = appMotionMode,
                touchVibrationEnabled = touchVibrationEnabled
            ) {
                LexiVoiceAppRoot(
                    deepLinkFlow = deepLinkFlow,
                    onConsumeDeepLink = { deepLinkFlow.value = null },
                    openRecentExportsFlow = openRecentExportsFlow,
                    onConsumeOpenRecentExports = { openRecentExportsFlow.value = false },
                    openEpubUriFlow = openEpubUriFlow,
                    onConsumeOpenEpubUri = { openEpubUriFlow.value = null },
                    onRegisterVolumeKeyHandler = { handler -> volumeKeyHandler = handler }
                )
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (volumeKeyHandler?.invoke(keyCode) == true) {
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) &&
            volumeKeyHandler != null
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOverlayIntent(intent)
        handleViewEpubIntent(intent)
        if (intent.getBooleanExtra(com.example.export.AudioExportService.EXTRA_OPEN_RECENT_EXPORTS, false)) {
            openRecentExportsFlow.value = true
        }
    }

    private fun handleViewEpubIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data
        val mimeType = intent.type
        // Clear immediately so rotation never replays the import.
        intent.action = null
        intent.data = null
        if (uri != null) {
            openEpubUriFlow.value = uri to mimeType
        }
    }

    private fun handleOverlayIntent(intent: Intent?) {
        val srcName = intent?.getStringExtra(FloatingOverlayController.EXTRA_OVERLAY_SOURCE) ?: return
        val source = runCatching { UnifiedOverlaySource.valueOf(srcName) }.getOrNull() ?: return
        if (source == UnifiedOverlaySource.NONE) return
        deepLinkFlow.value = OverlayDeepLinkRequest(
            source = source,
            bookId = intent.getLongExtra(FloatingOverlayController.EXTRA_BOOK_ID, -1L),
            audiobookId = intent.getLongExtra(FloatingOverlayController.EXTRA_AUDIOBOOK_ID, -1L),
            chapterIndex = intent.getIntExtra(FloatingOverlayController.EXTRA_CHAPTER_INDEX, 0),
            sentenceIndex = intent.getIntExtra(FloatingOverlayController.EXTRA_SENTENCE_INDEX, 0)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LexiVoiceAppRoot(
    deepLinkFlow: MutableStateFlow<OverlayDeepLinkRequest?>,
    onConsumeDeepLink: () -> Unit,
    openRecentExportsFlow: MutableStateFlow<Boolean>,
    onConsumeOpenRecentExports: () -> Unit,
    openEpubUriFlow: MutableStateFlow<Pair<android.net.Uri, String?>?>,
    onConsumeOpenEpubUri: () -> Unit,
    onRegisterVolumeKeyHandler: (((Int) -> Boolean)?) -> Unit
) {
    val context = LocalContext.current
    val navController = rememberNavController()

    val libraryViewModel: LibraryViewModel = viewModel()
    val readerViewModel: ReaderViewModel = viewModel()
    val audiobooksViewModel: AudiobooksViewModel = viewModel()
    val overlayState by FloatingOverlayController.state.collectAsStateWithLifecycle()
    val pendingDeepLink by deepLinkFlow.collectAsStateWithLifecycle()
    val pendingOpenRecent by openRecentExportsFlow.collectAsStateWithLifecycle()
    var forceReadAlongTrigger by remember { mutableLongStateOf(0L) }

    LaunchedEffect(pendingOpenRecent) {
        if (pendingOpenRecent) {
            onConsumeOpenRecentExports()
            navController.navigate(Routes.RECENT_EXPORTS) {
                launchSingleTop = true
            }
        }
    }

    // Phase 1 keeps the old hamburger on every existing screen alive by pointing it at a
    // small sheet, because the drawer is gone and Quick Listen and Book folders have no
    // other entry point until Phase 6C and Phase 2 give them one. Deleting this sheet is
    // the last step of those phases.
    var showMoreSheet by remember { mutableStateOf(false) }
    val moreSheetState = rememberModalBottomSheetState()

    // The Studio tiles need a book. Until Phase 5 builds S12 step 1, they pick one from
    // this list and open the Book screen.
    val recentBooks by libraryViewModel.recentBooks.collectAsStateWithLifecycle()
    val libraryBooks by libraryViewModel.libraryBooks.collectAsStateWithLifecycle()
    val hasLoadedLibrary by libraryViewModel.hasLoadedLibrary.collectAsStateWithLifecycle()
    val studioBooks = remember(recentBooks, libraryBooks) {
        (recentBooks + libraryBooks).distinctBy { it.id }
    }

    // Which Studio tile sent the user to the Book screen ("create" or "export-epub").
    // Cleared as soon as the Book screen acts on it, so rotation cannot replay it.
    var pendingBookAction by remember { mutableStateOf<String?>(null) }
    val pendingOpenEpubUri by openEpubUriFlow.collectAsStateWithLifecycle()
    // An .epub opened from a file manager or a share sheet (cold or warm) arrives as a VIEW
    // intent. Import it with full content validation and open the reader only on success.
    LaunchedEffect(pendingOpenEpubUri) {
        val (uri, mimeType) = pendingOpenEpubUri ?: return@LaunchedEffect
        onConsumeOpenEpubUri()
        libraryViewModel.importSingleEpub(
            uri = uri,
            mimeTypeHint = mimeType,
            onRejected = { reason ->
                android.widget.Toast.makeText(
                    context,
                    reason,
                    android.widget.Toast.LENGTH_LONG
                ).show()
            },
            onImported = { bookId ->
                if (bookId > 0L) {
                    navController.navigate(Routes.readerRoute(bookId)) {
                        launchSingleTop = true
                    }
                }
            }
        )
    }

    // Notification permission is requested from Settings → Storage & permissions
    // instead of unconditionally on first launch.

    fun executeJump(
        source: UnifiedOverlaySource,
        bookId: Long,
        audiobookId: Long,
        chapterIndex: Int,
        sentenceIndex: Int,
        forceReadAlong: Boolean = true
    ) {
        when (source) {
            UnifiedOverlaySource.AUDIOBOOK -> {
                if (audiobookId > 0L) {
                    if (forceReadAlong) {
                        forceReadAlongTrigger = System.currentTimeMillis()
                    }
                    navController.navigate(Routes.m4bPlayerRoute(audiobookId)) {
                        launchSingleTop = true
                    }
                }
            }
            UnifiedOverlaySource.TTS -> {
                if (bookId > 0L) {
                    val entry = navController.currentBackStackEntry
                    val alreadyReading = entry?.destination?.route == Routes.READER &&
                        entry?.arguments?.getLong("bookId") == bookId
                    readerViewModel.requestJumpToLocation(bookId, chapterIndex, sentenceIndex,
                        deferUntilOpen = !alreadyReading)
                    navController.navigate(Routes.readerRoute(bookId)) {
                        launchSingleTop = true
                    }
                } else {
                    navController.navigate(Routes.PASTE_SPEAK) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
            UnifiedOverlaySource.NONE -> Unit
        }
    }

    LaunchedEffect(pendingDeepLink) {
        val req = pendingDeepLink ?: return@LaunchedEffect
        executeJump(
            source = req.source,
            bookId = req.bookId,
            audiobookId = req.audiobookId,
            chapterIndex = req.chapterIndex,
            sentenceIndex = req.sentenceIndex
        )
        onConsumeDeepLink()
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    // The reader no longer claims the bubble from here. It registers its own docked bar
    // when that bar is actually on screen (see ReaderScreen), which is narrower than "the
    // reader route is in front" — with the bar hidden there is nothing to defer to.
    // The system bubble belongs outside the app (S18). The activity's own lifecycle is
    // the honest signal for that: started = the app is in front, stopped = it is not.
    // The overlay's "in front" flag is a process fact (Phase 13, bug 2): this Activity and
    // ExportChaptersActivity both count, and the flag only clears when the last one stops.
    val app = LocalContext.current.applicationContext as LexiVoiceApplication
    val activityLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(activityLifecycleOwner) {
        var counted = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    if (!counted) {
                        counted = true
                        app.activityStarted()
                    }
                    // The user may have granted the overlay permission in system settings
                    // while we were away; pick it up now rather than on the next play.
                    // `context` is this composable's handle (LocalContext.current); there is
                    // no `activity` in scope here, which is what broke the 15.x build
                    // (Phase 15.5). refreshOverlayPermission takes a Context.
                    FloatingOverlayController.refreshOverlayPermission(context)
                }
                // Settings may pause this Activity without stopping it (e.g. multi-window).
                // Reconcile again on resume; the controller is idempotent.
                Lifecycle.Event.ON_RESUME -> FloatingOverlayController.refreshOverlayPermission(context)
                Lifecycle.Event.ON_STOP -> if (counted) {
                    counted = false
                    app.activityStopped()
                }
                else -> Unit
            }
        }
        activityLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            activityLifecycleOwner.lifecycle.removeObserver(observer)
            // Leaving composition while started must not leave the counter raised.
            if (counted) {
                counted = false
                app.activityStopped()
            }
        }
    }

    val showBottomBar = currentRoute == null || currentRoute !in BAR_HIDDEN_ROUTES
    val showMiniBar = currentRoute == null || currentRoute in MINI_BAR_ROUTES

    fun navigateTopLevel(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    // Every existing screen still takes an onOpenDrawer callback. Until the phase that
    // restyles its top bar, that callback opens the temporary More sheet.
    val openMoreAction: () -> Unit = { showMoreSheet = true }

    // Export state recording runs once at process scope in LexiVoiceApplication.onCreate().

    // Resolve onboarding gate once before showing either the wizard or the main Scaffold.
    // Existing installs with books/audiobooks/preferences auto-complete silently and never replay.
    var onboardingResolved by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(false) }
    var onboardingInitialStep by remember { mutableStateOf(com.example.data.prefs.OnboardingStep.WELCOME) }
    LaunchedEffect(Unit) {
        val state = app.preferencesRepository.getOnboardingStateOnce()
        val hasExisting = if (state.completedVersion >= com.example.data.prefs.ONBOARDING_SCHEMA_VERSION) {
            true
        } else {
            app.hasExistingUserData()
        }
        val needed = com.example.data.prefs.shouldShowOnboarding(
            storedCompletedVersion = state.completedVersion,
            hasExistingUserData = hasExisting,
            inProgress = state.inProgress
        )
        if (!needed && state.completedVersion < com.example.data.prefs.ONBOARDING_SCHEMA_VERSION) {
            app.preferencesRepository.completeOnboarding()
        }
        onboardingInitialStep = if (state.inProgress) state.currentStep else com.example.data.prefs.OnboardingStep.WELCOME
        showOnboarding = needed
        onboardingResolved = true
    }

    if (!onboardingResolved) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        )
        return
    }

    if (showOnboarding) {
        com.example.ui.screens.OnboardingScreen(
            audiobooksViewModel = audiobooksViewModel,
            initialStep = onboardingInitialStep,
            onCompleted = { autoBackupEnabled ->
                showOnboarding = false
                runCatching { com.example.library.FolderSyncWorker.schedulePeriodic(context) }
                if (autoBackupEnabled) {
                    runCatching { com.example.backup.AutoBackupWorker.enqueueImmediate(context) }
                }
            }
        )
        return
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            Column {
                if (showMiniBar) {
                    MiniPlayerBar(
                        onOpen = { snapshot ->
                            executeJump(
                                source = snapshot.activeSource,
                                bookId = snapshot.bookId,
                                audiobookId = snapshot.audiobookId,
                                chapterIndex = snapshot.chapterIndex,
                                sentenceIndex = snapshot.sentenceIndex,
                                forceReadAlong = false
                            )
                        }
                    )
                }
                if (showBottomBar) {
                    LexiBottomBar(
                        currentRoute = currentRoute,
                        onSelect = { route -> navigateTopLevel(route) }
                    )
                }
            }
        }
    ) { innerPadding ->
        // The NavHost itself must keep a constant full-window viewport. An
        // outgoing reader is still composed while the Library bar appears.
        // Padding that parent shrinks its WebView during the exit animation.
        Box(modifier = Modifier.fillMaxSize()) {
            NavHost(
                navController = navController,
                startDestination = Routes.LIBRARY,
                modifier = Modifier.fillMaxSize()
            ) {
                composable(Routes.LIBRARY) {
                    BarPaddedDestination(innerPadding) {
                        LibraryScreen(
                            viewModel = libraryViewModel,
                            onOpenBook = { bookId ->
                                navController.navigate(Routes.readerRoute(bookId))
                            },
                            onNavigateToFolders = { navigateTopLevel(Routes.FOLDERS) },
                            onOpenBookDetails = { id ->
                                navController.navigate(Routes.bookRoute(id)) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenAudiobook = { id ->
                                forceReadAlongTrigger = System.currentTimeMillis()
                                navController.navigate(Routes.m4bPlayerRoute(id)) {
                                    launchSingleTop = true
                                }
                            },
                            onCreateAudiobook = { book ->
                                ExportChaptersActivity.launchForBook(
                                    context = context,
                                    title = book.title,
                                    author = book.author,
                                    fileKey = book.fileKey,
                                    isDirectPath = book.isDirectPath,
                                    coverPath = book.coverPath
                                )
                            },
                            onExportEditedBook = { id ->
                                navController.navigate(Routes.exportEpubRoute(id)) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                }

                composable(Routes.AUDIOBOOKS) {
                    BarPaddedDestination(innerPadding) {
                        AudiobooksScreen(
                            viewModel = audiobooksViewModel,
                            books = studioBooks,
                            onOpenPlayer = { audiobookId ->
                                navController.navigate(Routes.m4bPlayerRoute(audiobookId))
                            },
                            onOpenQuickListen = { navigateTopLevel(Routes.PASTE_SPEAK) },
                            onOpenStudio = { navigateTopLevel(Routes.STUDIO) },
                            onOpenBookDetails = { bookId ->
                                navController.navigate(Routes.bookRoute(bookId)) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenAudioFolders = {
                                navController.navigate(Routes.AUDIO_FOLDERS) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                }

                composable(Routes.STUDIO) {
                    BarPaddedDestination(innerPadding) {
                        val studioScanProgress by libraryViewModel.scanProgress.collectAsStateWithLifecycle()
                        StudioScreen(
                            books = studioBooks,
                            onOpenBook = { bookId, action ->
                                pendingBookAction = action
                                navController.navigate(Routes.bookRoute(bookId)) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenLibrary = { navigateTopLevel(Routes.LIBRARY) },
                            onOpenRecentExports = {
                                navController.navigate(Routes.RECENT_EXPORTS) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenPlayer = { audiobookId ->
                                navController.navigate(Routes.m4bPlayerRoute(audiobookId))
                            },
                            onOpenPronunciationRules = {
                                navController.navigate(Routes.pronunciationRulesRoute()) {
                                    launchSingleTop = true
                                }
                            },
                            onExportEditedBook = { bookId ->
                                navController.navigate(Routes.exportEpubRoute(bookId)) {
                                    launchSingleTop = true
                                }
                            },
                            isLoadingBooks = !hasLoadedLibrary,
                            isRefreshing = studioScanProgress.isScanning,
                            onRefresh = { libraryViewModel.syncNow() }
                        )
                    }
                }

                composable(Routes.RECENT_EXPORTS) {
                    BarPaddedDestination(innerPadding) {
                        RecentExportsScreen(
                            onBack = {
                                if (!navController.popBackStack()) {
                                    navigateTopLevel(Routes.STUDIO)
                                }
                            },
                            onOpenPlayer = { audiobookId ->
                                navController.navigate(Routes.m4bPlayerRoute(audiobookId))
                            }
                        )
                    }
                }

                composable(Routes.M4B_BUILDER) {
                    // Legacy route retired along with M4B creation; bounce gracefully to Studio.
                    LaunchedEffect(Unit) {
                        navigateTopLevel(Routes.STUDIO)
                    }
                }

                composable(Routes.PASTE_SPEAK) {
                    BarPaddedDestination(innerPadding) {
                        PasteAndSpeakScreen()
                    }
                }

                composable(Routes.FOLDERS) {
                    BarPaddedDestination(innerPadding) {
                        FoldersAndPermissionsScreen(
                            viewModel = libraryViewModel,
                            onNavigateToSettings = { navigateTopLevel(Routes.SETTINGS) }
                        )
                    }
                }

                composable(Routes.AUDIO_FOLDERS) {
                    BarPaddedDestination(innerPadding) {
                        com.example.ui.screens.AudioFoldersScreen(
                            viewModel = audiobooksViewModel,
                            onBack = {
                                if (!navController.popBackStack()) {
                                    navigateTopLevel(Routes.AUDIOBOOKS)
                                }
                            },
                            onNavigateToSettings = { navigateTopLevel(Routes.SETTINGS) }
                        )
                    }
                }

                composable(Routes.SETTINGS) {
                    BarPaddedDestination(innerPadding) {
                        SettingsScreen(
                            onOpenPronunciationRules = {
                                navController.navigate(Routes.pronunciationRulesRoute()) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenBookFolders = { navigateTopLevel(Routes.FOLDERS) },
                            onOpenLibrary = { navigateTopLevel(Routes.LIBRARY) },
                            onOpenStudio = { navigateTopLevel(Routes.STUDIO) },
                            onOpenPermissionsWalkthrough = {
                                navController.navigate(Routes.PERMISSIONS_REVIEW) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenExportEpub = { bookId ->
                                navController.navigate(Routes.exportEpubRoute(bookId)) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenReaderForTour = { bookId, tourKey ->
                                navController.navigate(Routes.readerRoute(bookId, tour = tourKey)) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                }

                composable(Routes.PERMISSIONS_REVIEW) {
                    com.example.ui.screens.OnboardingScreen(
                        audiobooksViewModel = audiobooksViewModel,
                        initialStep = com.example.data.prefs.OnboardingStep.WELCOME,
                        reviewMode = true,
                        onCompleted = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Routes.BOOK,
                    arguments = listOf(navArgument("bookId") { type = NavType.LongType })
                ) { entry ->
                    val bookId = entry.arguments?.getLong("bookId") ?: -1L
                    BookScreen(
                        bookId = bookId,
                        viewModel = libraryViewModel,
                        onBack = { navController.popBackStack() },
                        onOpenReader = { id ->
                            navController.navigate(Routes.readerRoute(id)) {
                                launchSingleTop = true
                            }
                        },
                        onOpenAudiobook = { id ->
                            forceReadAlongTrigger = System.currentTimeMillis()
                            navController.navigate(Routes.m4bPlayerRoute(id)) {
                                launchSingleTop = true
                            }
                        },
                        onCreateAudiobook = { book ->
                            ExportChaptersActivity.launchForBook(
                                context = context,
                                title = book.title,
                                author = book.author,
                                fileKey = book.fileKey,
                                isDirectPath = book.isDirectPath,
                                coverPath = book.coverPath
                            )
                        },
                        onExportEditedBook = { book ->
                            navController.navigate(Routes.exportEpubRoute(book.id)) {
                                launchSingleTop = true
                            }
                        },
                        onOpenPronunciationRules={ id->
                            navController.navigate(Routes.pronunciationRulesRoute(id)){launchSingleTop=true}
                        },
                        onOpenBookmarks={ id->
                            navController.navigate(Routes.readerRoute(id,marks=true)){launchSingleTop=true}
                        },
                        onOpenBookFolders = { navigateTopLevel(Routes.FOLDERS) },
                        initialAction = pendingBookAction,
                        onActionConsumed = { pendingBookAction = null }
                    )
                }

                composable(
                    route = Routes.EXPORT_EPUB,
                    arguments = listOf(navArgument("bookId") { type = NavType.LongType })
                ) { entry ->
                    val bookId = entry.arguments?.getLong("bookId") ?: -1L
                    val bookFlow = remember(bookId) { libraryViewModel.observeBook(bookId) }
                    val book by bookFlow.collectAsStateWithLifecycle(initialValue = null)
                    val current = book
                    if (current != null) {
                        StudioExportEpubScreen(
                            book = current,
                            viewModel = libraryViewModel,
                            onBack = { navController.popBackStack() },
                            onOpenRules = { id ->
                                navController.navigate(Routes.pronunciationRulesRoute(id)) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                }

                composable(
                    route = Routes.PRONUNCIATION_RULES,
                    arguments = listOf(
                        navArgument("bookId") {
                            type = NavType.LongType
                            defaultValue = -1L
                        }
                    )
                ) { entry ->
                    val targetBookId = entry.arguments?.getLong("bookId") ?: -1L
                    SpeakingTextProcessScreen(
                        initialBookId = targetBookId,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Routes.READER,
                    arguments = listOf(
                        navArgument("bookId") { type = NavType.LongType },
                        navArgument("marks") { type = NavType.BoolType; defaultValue = false },
                        navArgument("tour") { type = NavType.StringType; defaultValue = "" }
                    )
                ) { entry ->
                    val bookId = entry.arguments?.getLong("bookId") ?: -1L
                    ReaderScreen(
                        bookId = bookId,
                        initialBookmarks = entry.arguments?.getBoolean("marks") ?: false,
                        initialReaderTour = entry.arguments?.getString("tour").orEmpty(),
                        viewModel = readerViewModel,
                        onBack = { navController.popBackStack() },
                        onOpenBookDetails = { id ->
                            navController.navigate(Routes.bookRoute(id)) {
                                launchSingleTop = true
                            }
                        },
                        onExportEditedBook = { id ->
                            navController.navigate(Routes.exportEpubRoute(id)) {
                                launchSingleTop = true
                            }
                        },
                        onOpenPronunciationRules = { bid ->
                            navController.navigate(Routes.pronunciationRulesRoute(bid)) {
                                launchSingleTop = true
                            }
                        },
                        onOpenAudiobook = { aid ->
                            forceReadAlongTrigger = System.currentTimeMillis()
                            navController.navigate(Routes.m4bPlayerRoute(aid)) {
                                launchSingleTop = true
                            }
                        },
                        onRegisterVolumeKeyHandler = onRegisterVolumeKeyHandler
                    )
                }

                composable(
                    route = Routes.M4B_PLAYER,
                    arguments = listOf(navArgument("audiobookId") { type = NavType.LongType })
                ) { entry ->
                    val audiobookId = entry.arguments?.getLong("audiobookId") ?: -1L
                    M4bPlayerScreen(
                        audiobookId = audiobookId,
                        forceReadAlongTrigger = forceReadAlongTrigger,
                        onBack = { navController.popBackStack() },
                        onOpenBookDetails = { bookId ->
                            navController.navigate(Routes.bookRoute(bookId)) {
                                launchSingleTop = true
                            }
                        }
                    )
                }
            }

            // One rule, replacing the per-screen ownership table:
            //
            //   the system bubble is the player whenever Android lets it draw, and it draws
            //   over LexiVoice as well as over other apps;
            //   this popup is the fallback for a device without that permission;
            //   either surface stands down only while a screen is drawing a transport of
            //   its own (the reader's docked bar, Quick Listen's docked bar, the audiobook
            //   player), which those screens register themselves.
            //
            // So the popup is mounted unconditionally and decides nothing about routes. Its
            // position is its own remembered offset — never anchored to the bottom-end,
            // where the mini bar sits.
            BarPaddedDestination(innerPadding) {
                InAppFloatingTtsPopup(
                    overlayState = overlayState,
                    onTapSentence = { state ->
                        executeJump(
                            source = state.activeSource,
                            bookId = state.bookId,
                            audiobookId = state.audiobookId,
                            chapterIndex = state.chapterIndex,
                            sentenceIndex = state.sentenceIndex
                        )
                    }
                )
            }
        }
    }

    if (showMoreSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMoreSheet = false },
            sheetState = moreSheetState
        ) {
            MoreSheet(
                onQuickListen = {
                    showMoreSheet = false
                    navigateTopLevel(Routes.PASTE_SPEAK)
                },
                onBookFolders = {
                    showMoreSheet = false
                    navigateTopLevel(Routes.FOLDERS)
                }
            )
        }
    }
}

@Composable
private fun LexiBottomBar(
    currentRoute: String?,
    onSelect: (String) -> Unit
) {
    val selectedTab = selectedTabFor(currentRoute)
    // Use a short, accessible navigation row only in Compact. The roomy native
    // Material3 bar is preserved for Comfortable and large system text.
    if (LocalAppUiDensity.current == AppUiDensity.COMPACT && LocalDensity.current.fontScale <= 1.3f) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    Modifier.fillMaxWidth().windowInsetsPadding(NavigationBarDefaults.windowInsets)
                        .selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BAR_ITEMS.forEach { item ->
                        val selected = selectedTab == item.route
                        Column(
                            Modifier.weight(1f).heightIn(min = 56.dp)
                                .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(item.route) })
                                .testTag(item.testTag).padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                Modifier.width(22.dp).height(2.dp).background(
                                    if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
                                )
                            )
                            Spacer(Modifier.height(5.dp))
                            Icon(
                                if (selected) item.selectedIcon else item.unselectedIcon,
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                stringResource(item.labelRes),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        return
    }
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        BAR_ITEMS.forEach { item ->
            val selected = selectedTab == item.route
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(item.route) },
                icon = {
                    Icon(
                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                        contentDescription = null
                    )
                },
                label = {
                    // Clamp the label's font scale rather than allow two lines: at system
                    // scale 2.0 the four one-word labels ellipsised to "Libr…", "List…"
                    // (8J, bug 5). 1.3 keeps them whole and still respects accessibility
                    // everywhere else on the screen.
                    val density = LocalDensity.current
                    Text(
                        text = stringResource(item.labelRes),
                        // sp is multiplied by fontScale at layout, so multiplying by 1.3
                        // made the label BIGGER at 2.0 (12 x 1.3 x 2.0 = 31.2 sp). Dividing
                        // by the actual scale cancels it: 12 x 1.3 = 15.6 sp at any scale
                        // above 1.3, and untouched below it (Phase 10, bug 1).
                        fontSize = (12f * minOf(1f, 1.3f / density.fontScale)).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                ),
                modifier = Modifier.testTag(item.testTag)
            )
        }
    }
}

/**
 * Temporary surface, deleted once Quick Listen moves under Listen (Phase 6C) and Book
 * folders moves under Library (Phase 2). It exists so that removing the drawer does not
 * orphan two working screens in the meantime.
 */
@Composable
private fun MoreSheet(
    onQuickListen: () -> Unit,
    onBookFolders: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp)
            .testTag("legacy_more_sheet")
    ) {
        Text(
            text = stringResource(R.string.more_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        MoreSheetRow(
            icon = Icons.Filled.ContentPaste,
            label = stringResource(R.string.more_quick_listen),
            onClick = onQuickListen
        )
        MoreSheetRow(
            icon = Icons.Filled.Folder,
            label = stringResource(R.string.more_book_folders),
            onClick = onBookFolders
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun MoreSheetRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
