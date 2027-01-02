package com.example.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.R
import com.example.data.db.BookEntity
import com.example.data.prefs.AppColorTheme
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.AppThemeMode
import com.example.data.prefs.AppUiDensity
import com.example.data.prefs.FeatureTourId
import com.example.data.prefs.FeatureTourState
import com.example.data.prefs.FloatingOverlaySettings
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.RememberedExportOptions
import com.example.data.prefs.ExportOptionsResolver
import com.example.data.repo.BackupSyncRepository
import com.example.export.EpubCheckRunner
import com.example.export.ExportChaptersActivity
import com.example.overlay.FloatingOverlayController
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsStateHolder
import com.example.ui.components.AppColorThemeSelector
import com.example.ui.components.AppMotionSection
import com.example.ui.components.LexiPullToRefreshBox
import com.example.ui.components.ReadingModeSection
import com.example.ui.components.TtsControlsModalSheet
import com.example.ui.theme.chromeAppBarHeight
import com.example.ui.theme.chromeSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun iconForSettingsPage(page: SettingsPageId): ImageVector = when (page) {
    SettingsPageId.APPEARANCE_AND_MOTION -> Icons.Default.Palette
    SettingsPageId.READING -> Icons.Default.MenuBook
    SettingsPageId.VOICES_AND_ENGINES -> Icons.Default.RecordVoiceOver
    SettingsPageId.PLAYBACK -> Icons.Default.GraphicEq
    SettingsPageId.LIBRARY_AND_FOLDERS -> Icons.Default.FolderOpen
    SettingsPageId.EXPORT_DEFAULTS -> Icons.Default.Tune
    SettingsPageId.PERMISSIONS -> Icons.Default.Security
    SettingsPageId.BACKUP_AND_RESTORE -> Icons.Default.CloudUpload
    SettingsPageId.HELP_AND_TOURS -> Icons.Default.HelpOutline
    SettingsPageId.ABOUT_AND_UPDATES -> Icons.Default.Info
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onOpenPronunciationRules: () -> Unit = {},
    onOpenBookFolders: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onOpenStudio: () -> Unit = {},
    onOpenPermissionsWalkthrough: () -> Unit = {},
    onOpenExportEpub: (Long) -> Unit = {},
    onOpenReaderForTour: (bookId: Long, tourKey: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val prefsRepo = app.preferencesRepository
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val ttsState by TtsStateHolder.state.collectAsStateWithLifecycle()
    val savedExportFolders by prefsRepo.savedExportFolders.collectAsStateWithLifecycle(initialValue = emptyList())
    val overlaySettings by prefsRepo.floatingOverlaySettings.collectAsStateWithLifecycle(initialValue = FloatingOverlaySettings())
    val readerSettings by prefsRepo.readerSettings.collectAsStateWithLifecycle(initialValue = ReaderSettings())
    val appThemeMode by prefsRepo.appThemeMode.collectAsStateWithLifecycle(initialValue = AppThemeMode.SYSTEM)
    val appColorTheme by prefsRepo.appColorTheme.collectAsStateWithLifecycle(initialValue = AppColorTheme.CLASSIC_ORANGE)
    val appUiDensity by prefsRepo.appUiDensity.collectAsStateWithLifecycle(initialValue = AppUiDensity.COMPACT)
    val appMotionMode by prefsRepo.appMotionMode.collectAsStateWithLifecycle(initialValue = AppMotionMode.FULL)
    val touchVibrationEnabled by prefsRepo.touchVibrationEnabled.collectAsStateWithLifecycle(initialValue = true)
    val showBookCoverInTtsNotification by prefsRepo.showBookCoverInTtsNotification.collectAsStateWithLifecycle(initialValue = true)
    val featureTourState by prefsRepo.featureTourState.collectAsStateWithLifecycle(initialValue = FeatureTourState())
    val rememberedExportOptions by prefsRepo.rememberedExportOptions.collectAsStateWithLifecycle(initialValue = RememberedExportOptions())
    val visibleBooks by remember { app.database.bookDao().observeAllVisibleBooks() }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    var settingsQuery by rememberSaveable { mutableStateOf("") }
    var activePageName by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedRowName by rememberSaveable { mutableStateOf<String?>(null) }
    val activePage = remember(activePageName) {
        activePageName?.let { name -> SettingsPageId.entries.firstOrNull { it.name == name } }
    }
    val focusedRow = remember(focusedRowName) {
        focusedRowName?.let { name -> SettingsRowId.entries.firstOrNull { it.name == name } }
    }

    var resumeTick by remember { mutableIntStateOf(0) }
    var isPullRefreshing by remember { mutableStateOf(false) }
    var showTtsSheet by remember { mutableStateOf(false) }
    var showAboutNotice by remember { mutableStateOf(false) }
    var pendingBookTourAction by remember { mutableStateOf<HelpTourBookAction?>(null) }
    var validatorInstalled by remember { mutableStateOf(EpubCheckRunner.isAvailable(context)) }
    var validatorDownloading by remember { mutableStateOf(false) }
    var validatorProgress by remember { mutableStateOf(0f) }
    var validatorError by remember { mutableStateOf<String?>(null) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf("") }
    var folderAccessMap by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    LaunchedEffect(resumeTick, savedExportFolders) {
        val appContext = context.applicationContext
        folderAccessMap = withContext(Dispatchers.IO) {
            savedExportFolders.associate { folder ->
                folder.uri to ExportOptionsResolver.isSafFolderAccessible(appContext, folder.uri)
            }
        }
    }

    LaunchedEffect(resumeTick) {
        if (!validatorDownloading) {
            val appContext = context.applicationContext
            validatorInstalled = withContext(Dispatchers.IO) {
                runCatching { EpubCheckRunner.isAvailable(appContext) }.getOrDefault(validatorInstalled)
            }
        }
    }

    fun refreshSettingsState() {
        if (isPullRefreshing) return
        isPullRefreshing = true
        scope.launch {
            try {
                // Commit at least one refreshing frame so M3 PullToRefreshBox enters and settles cleanly.
                withFrameNanos { }
                resumeTick++
                val appContext = context.applicationContext
                val available = withContext(Dispatchers.IO) {
                    runCatching { EpubCheckRunner.isAvailable(appContext) }.getOrNull()
                }
                if (available != null && !validatorDownloading) {
                    validatorInstalled = available
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Keep existing state; finally restores idle pull-to-refresh state.
            } finally {
                isPullRefreshing = false
            }
        }
    }

    val homeListState = rememberLazyListState()
    val subpageListState = rememberLazyListState()

    BackHandler(enabled = activePage != null) {
        activePageName = null
        focusedRowName = null
    }

    LaunchedEffect(focusedRow, activePage) {
        val target = focusedRow ?: return@LaunchedEffect
        val page = activePage ?: return@LaunchedEffect
        val targetIndex = rowScrollIndex(page, target)
        if (targetIndex >= 0) {
            subpageListState.animateScrollToItem(targetIndex)
        }
        delay(2200)
        if (focusedRowName == target.name) {
            focusedRowName = null
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasAudioMediaAccess = remember(resumeTick) {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
    val hasAllFilesScanCapability = context.resources.getBoolean(R.bool.feature_all_files_scan)
    val hasAllFilesAccess = remember(resumeTick) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
    }
    val hasNotificationPerm = remember(resumeTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
    }
    val hasOverlayPerm = remember(resumeTick) { Settings.canDrawOverlays(context) }
    val isIgnoringBatteryOptimizations = remember(resumeTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumeTick++ }
    val audioMediaPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumeTick++ }

    val snackbarHostState = remember { SnackbarHostState() }
    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                app.backupSyncRepository.exportToUriChecked(uri).fold(
                    onSuccess = { snackbarHostState.showSnackbar("Exported rules, bookmarks & highlights (.json)") },
                    onFailure = { err -> snackbarHostState.showSnackbar(err.message ?: "Failed to export backup file") }
                )
            }
        }
    }
    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                app.backupSyncRepository.importFromUri(uri).fold(
                    onSuccess = { summary ->
                        snackbarHostState.showSnackbar(
                            "Imported ${summary.addedRules} rule(s), ${summary.addedBookmarks} highlight(s), " +
                                "${summary.restoredReadingPositions} reading position(s) & " +
                                "${summary.restoredAudiobookPositions} audiobook position(s)" +
                                if (summary.skippedBookRules > 0) {
                                    " \u2014 ${summary.skippedBookRules} book rule(s) skipped, their book is not in the library yet"
                                } else ""
                        )
                    },
                    onFailure = { err ->
                        snackbarHostState.showSnackbar("Import failed: ${err.message ?: "Invalid JSON"}")
                    }
                )
            }
        }
    }

    val capabilities = remember(hasAllFilesScanCapability, savedExportFolders.size) {
        SettingsSearchCapabilities(
            hasAllFilesScan = hasAllFilesScanCapability,
            epubCheckEnabled = com.example.BuildConfig.EPUBCHECK,
            inAppUpdaterEnabled = com.example.BuildConfig.IN_APP_UPDATER,
            hasSavedExportFolders = savedExportFolders.isNotEmpty()
        )
    }

    fun launchBookTour(action: HelpTourBookAction, book: BookEntity) {
        scope.launch {
            when (action) {
                HelpTourBookAction.EXPORT_AUDIO -> {
                    prefsRepo.resetFeatureTour(FeatureTourId.EXPORT_AUDIO)
                    ExportChaptersActivity.launchForBook(
                        context = context,
                        title = book.title,
                        author = book.author,
                        fileKey = book.fileKey,
                        isDirectPath = book.isDirectPath,
                        coverPath = book.coverPath
                    )
                }
                HelpTourBookAction.EXPORT_EPUB -> {
                    prefsRepo.resetFeatureTour(FeatureTourId.EXPORT_EPUB)
                    onOpenExportEpub(book.id)
                }
                HelpTourBookAction.EDIT_TERMS -> {
                    prefsRepo.resetFeatureTour(FeatureTourId.EDIT_TERMS)
                    onOpenReaderForTour(book.id, FeatureTourId.EDIT_TERMS.key)
                }
                HelpTourBookAction.PRONUNCIATION_RULES -> {
                    prefsRepo.resetFeatureTour(FeatureTourId.PRONUNCIATION_RULES)
                    onOpenReaderForTour(book.id, FeatureTourId.PRONUNCIATION_RULES.key)
                }
            }
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                expandedHeight = chromeAppBarHeight(),
                modifier = Modifier.statusBarsPadding(),
                navigationIcon = {
                    if (activePage != null) {
                        IconButton(
                            onClick = {
                                activePageName = null
                                focusedRowName = null
                            },
                            modifier = Modifier.testTag("settings_subpage_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Settings")
                        }
                    }
                },
                title = { Text(activePage?.title ?: "Settings") }
            )
        }
    ) { paddingValues ->
        if (activePage == null) {
            val searchResults = remember(settingsQuery, capabilities) {
                if (settingsQuery.isBlank()) emptyList() else searchSettingsDescriptors(settingsQuery, capabilities)
            }
            LexiPullToRefreshBox(
                isRefreshing = isPullRefreshing,
                onRefresh = { refreshSettingsState() },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                testTag = "settings_pull_to_refresh"
            ) {
            LazyColumn(
                state = homeListState,
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(chromeSpace(12, 16)),
                verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 12))
            ) {
                item(key = "search_bar") {
                    OutlinedTextField(
                        value = settingsQuery,
                        onValueChange = { settingsQuery = it },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (settingsQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { settingsQuery = "" },
                                    modifier = Modifier.testTag("settings_search_clear")
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        placeholder = { Text("Search all settings") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_search")
                    )
                }

                if (settingsQuery.isNotBlank()) {
                    if (searchResults.isEmpty()) {
                        item(key = "search_empty") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp)
                                    .testTag("settings_search_empty"),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "No setting matches \"${settingsQuery.trim()}\".",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = { settingsQuery = "" },
                                    modifier = Modifier.testTag("settings_search_empty_clear")
                                ) {
                                    Text("Clear search")
                                }
                            }
                        }
                    } else {
                        items(searchResults, key = { "sr_${it.id.name}" }) { descriptor ->
                            val targetPage = settingsPageForRow(descriptor.id)
                            SettingsSearchResultRow(
                                descriptor = descriptor,
                                pageTitle = targetPage.title,
                                onClick = {
                                    activePageName = targetPage.name
                                    focusedRowName = descriptor.id.name
                                }
                            )
                        }
                    }
                } else {
                    SettingsPageSection.entries.forEach { section ->
                        val pagesInSection = SettingsPageId.entries.filter { it.section == section }
                        item(key = "section_${section.name}") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SettingsSectionLabel(title = section.title)
                                SettingsOutlinedCard {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        pagesInSection.forEachIndexed { idx, page ->
                                            if (idx > 0) {
                                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                            }
                                            SettingsDestinationRow(
                                                icon = iconForSettingsPage(page),
                                                title = page.title,
                                                summary = page.summary,
                                                testTag = "settings_nav_${page.name.lowercase()}",
                                                onClick = {
                                                    activePageName = page.name
                                                    focusedRowName = null
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
        } else {
            LexiPullToRefreshBox(
                isRefreshing = isPullRefreshing,
                onRefresh = { refreshSettingsState() },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                testTag = "settings_pull_to_refresh"
            ) {
            LazyColumn(
                state = subpageListState,
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(chromeSpace(12, 16)),
                verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 12))
            ) {
                when (activePage) {
                    SettingsPageId.APPEARANCE_AND_MOTION -> {
                        item(key = "appearance_theme") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.UI_DENSITY ||
                                    focusedRow == SettingsRowId.APP_THEME ||
                                    focusedRow == SettingsRowId.APP_COLOR_THEME
                            ) {
                                Column(
                                    modifier = Modifier.padding(chromeSpace(12, 16)),
                                    verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 12))
                                ) {
                                    Column {
                                        Text("Interface density", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "Controls and panels only; book typography and phone text size are unchanged.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            AppUiDensity.entries.forEach { mode ->
                                                FilterChip(
                                                    selected = appUiDensity == mode,
                                                    onClick = { scope.launch { prefsRepo.setAppUiDensity(mode) } },
                                                    label = { Text(mode.label) },
                                                    modifier = Modifier.testTag("settings_ui_density_${mode.name.lowercase()}")
                                                )
                                            }
                                        }
                                        Text(
                                            appUiDensity.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Column {
                                        Text("Appearance mode", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = "System follows the phone's dark mode. Light and dark override it for LexiVoice only; a book's own reading theme is still chosen inside the book.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        AppThemeMode.entries.forEach { mode ->
                                            FilterChip(
                                                selected = appThemeMode == mode,
                                                onClick = { scope.launch { prefsRepo.setAppThemeMode(mode) } },
                                                label = { Text(mode.label) },
                                                modifier = Modifier.testTag("settings_theme_mode_${mode.name.lowercase()}")
                                            )
                                        }
                                    }
                                    Text(
                                        text = appThemeMode.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    AppColorThemeSelector(
                                        selected = appColorTheme,
                                        appearanceMode = appThemeMode,
                                        onSelect = { theme -> scope.launch { prefsRepo.setAppColorTheme(theme) } }
                                    )
                                }
                            }
                        }
                        item(key = "appearance_motion") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.APP_MOTION || focusedRow == SettingsRowId.TOUCH_VIBRATION,
                                testTag = "settings_app_motion_card"
                            ) {
                                AppMotionSection(
                                    motionMode = appMotionMode,
                                    touchVibrationEnabled = touchVibrationEnabled,
                                    onMotionModeChange = { mode -> scope.launch { prefsRepo.setAppMotionMode(mode) } },
                                    onTouchVibrationChange = { enabled -> scope.launch { prefsRepo.setTouchVibrationEnabled(enabled) } },
                                    modifier = Modifier.padding(chromeSpace(12, 16))
                                )
                            }
                        }
                        item(key = "appearance_floating") {
                            FloatingOverlayControlsCard(
                                settings = overlaySettings,
                                highlighted = focusedRow == SettingsRowId.FLOATING_PLAYER,
                                onMasterEnabledChange = { enabled -> FloatingOverlayController.setMasterEnabled(context, enabled) },
                                onUpdateSettings = { transform -> scope.launch { prefsRepo.updateFloatingOverlaySettings(transform) } }
                            )
                        }
                    }

                    SettingsPageId.READING -> {
                        item(key = "reading_mode") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.READING_MODE ||
                                    focusedRow == SettingsRowId.VERTICAL_CHAPTER_LAYOUT
                            ) {
                                ReadingModeSection(
                                    readerSettings = readerSettings,
                                    onUpdateSettings = { transform ->
                                        val next = transform(readerSettings)
                                        scope.launch { prefsRepo.updateReaderSettings { next } }
                                        readerSettings
                                    },
                                    modifier = Modifier.padding(chromeSpace(12, 16)),
                                    showVerticalLayoutToggle = true,
                                    isNaturalVerticalChapter = true,
                                    isFixedLayoutVertical = false
                                )
                            }
                        }
                        item(key = "reading_volume") {
                            SettingsOutlinedCard(highlighted = focusedRow == SettingsRowId.VOLUME_KEYS) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(chromeSpace(12, 16)),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text("Volume keys turn pages", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "Use Volume Down / Up to turn pages or scroll while reading",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = readerSettings.volumeKeysTurnPages,
                                        onCheckedChange = { checked ->
                                            scope.launch { prefsRepo.updateReaderSettings { it.copy(volumeKeysTurnPages = checked) } }
                                        },
                                        modifier = Modifier.testTag("settings_volume_keys_switch")
                                    )
                                }
                            }
                        }
                        item(key = "reading_display_guide") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.READER_DISPLAY_GUIDE,
                                testTag = "settings_reader_display_guide"
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(chromeSpace(12, 16)),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Display & typography", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = "In Reader Options → Visual / Themes. Open a book to adjust font size, line spacing, margins, and reading theme.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    OutlinedButton(
                                        onClick = onOpenLibrary,
                                        modifier = Modifier.testTag("settings_open_library_for_display")
                                    ) { Text("Library") }
                                }
                            }
                        }
                    }

                    SettingsPageId.VOICES_AND_ENGINES -> {
                        item(key = "voices_active") {
                            SettingsOutlinedCard(highlighted = focusedRow == SettingsRowId.VOICE_AND_ENGINE) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(chromeSpace(12, 16)),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Voice and engine", style = MaterialTheme.typography.titleSmall)
                                        val summary = buildString {
                                            append(ttsState.availableEngines.firstOrNull { it.packageName == ttsState.selectedEnginePackage }?.label ?: "System Default")
                                            if (ttsState.selectedLocaleTag.isNotBlank()) append(" • ${ttsState.selectedLocaleTag}")
                                        }
                                        Text(
                                            text = summary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    OutlinedButton(
                                        onClick = { showTtsSheet = true },
                                        modifier = Modifier.testTag("settings_configure_tts_button")
                                    ) { Text("Configure") }
                                }
                            }
                        }
                        item(key = "voices_rules") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.PRONUNCIATION_RULES,
                                testTag = "settings_speaking_text_process_button"
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(onClick = onOpenPronunciationRules)
                                        .padding(chromeSpace(12, 16)),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Spellcheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Pronunciation rules", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = "Custom pronunciation & word replacement rules for TTS and audio export",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    OutlinedButton(onClick = onOpenPronunciationRules) { Text("Rules") }
                                }
                            }
                        }
                        item(key = "voices_engines") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SettingsSectionLabel(title = "Installed speech engines")
                                SettingsOutlinedCard(
                                    highlighted = focusedRow == SettingsRowId.SPEECH_ENGINES,
                                    testTag = "settings_engine_list"
                                ) {
                                    Column(Modifier.padding(vertical = 4.dp)) {
                                        val engines = ttsState.availableEngines
                                        if (engines.isEmpty()) {
                                            Text(
                                                text = "No speech engines reported yet. Open a book and start narration once, then come back.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                            )
                                        }
                                        engines.forEachIndexed { idx, engine ->
                                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                            val isDisabled = engine.packageName in ttsState.disabledEngines
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 52.dp)
                                                    .clickable {
                                                        scope.launch {
                                                            val next = if (isDisabled) ttsState.disabledEngines - engine.packageName
                                                            else ttsState.disabledEngines + engine.packageName
                                                            prefsRepo.updateTtsSettings { it.copy(disabledEngines = next) }
                                                            TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_RELOAD_ENGINES)
                                                        }
                                                    }
                                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                                    .testTag("engine_toggle_${engine.packageName}"),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(engine.label.ifBlank { engine.packageName }, style = MaterialTheme.typography.bodyMedium)
                                                    Text(
                                                        text = if (isDisabled) "Off — will not narrate" else engine.packageName,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Switch(checked = !isDisabled, onCheckedChange = null)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SettingsPageId.PLAYBACK -> {
                        item(key = "playback_card") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.REWIND_SECONDS ||
                                    focusedRow == SettingsRowId.FORWARD_SECONDS ||
                                    focusedRow == SettingsRowId.TTS_NOTIFICATION_COVER
                            ) {
                                Column(
                                    modifier = Modifier.padding(chromeSpace(12, 16)),
                                    verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 12))
                                ) {
                                    SettingsStepperRow(
                                        title = "Rewind",
                                        seconds = readerSettings.audiobookRewindSeconds,
                                        testTag = "settings_rewind",
                                        onChange = { next ->
                                            scope.launch { prefsRepo.updateReaderSettings { it.copy(audiobookRewindSeconds = next) } }
                                        }
                                    )
                                    SettingsStepperRow(
                                        title = "Forward",
                                        seconds = readerSettings.audiobookForwardSeconds,
                                        testTag = "settings_forward",
                                        onChange = { next ->
                                            scope.launch { prefsRepo.updateReaderSettings { it.copy(audiobookForwardSeconds = next) } }
                                        }
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Text("Notifications", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable {
                                                scope.launch { prefsRepo.setShowBookCoverInTtsNotification(!showBookCoverInTtsNotification) }
                                            }
                                            .testTag("settings_tts_notification_cover"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Show book cover in TTS notification", style = MaterialTheme.typography.bodyLarge)
                                            Text(
                                                "Display the active book's cover on the playback notification and lock screen.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = showBookCoverInTtsNotification,
                                            onCheckedChange = { checked ->
                                                scope.launch { prefsRepo.setShowBookCoverInTtsNotification(checked) }
                                            },
                                            modifier = Modifier.testTag("settings_tts_notification_cover_switch")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SettingsPageId.LIBRARY_AND_FOLDERS -> {
                        item(key = "library_folders_card") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.SHOW_LIBRARY_FOLDERS ||
                                    focusedRow == SettingsRowId.BOOK_FOLDERS
                            ) {
                                Column(
                                    modifier = Modifier.padding(chromeSpace(12, 16)),
                                    verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 12))
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text("Show folder filters in the library", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "Display indexed folder filter pills in the Library screen",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = readerSettings.showLibraryFolders,
                                            onCheckedChange = { checked ->
                                                scope.launch { prefsRepo.updateReaderSettings { it.copy(showLibraryFolders = checked) } }
                                            },
                                            modifier = Modifier.testTag("settings_show_library_folders_switch")
                                        )
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(onClick = onOpenBookFolders)
                                            .padding(vertical = 4.dp)
                                            .testTag("settings_book_folders_row"),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Book folders", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "Manage indexed folders and scan permissions for your books",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        OutlinedButton(
                                            onClick = onOpenBookFolders,
                                            modifier = Modifier.testTag("settings_book_folders_button")
                                        ) { Text("Manage") }
                                    }
                                }
                            }
                        }
                    }

                    SettingsPageId.EXPORT_DEFAULTS -> {
                        if (savedExportFolders.isNotEmpty()) {
                            item(key = "export_folders_header") {
                                SettingsSectionLabel(title = "Saved export folders (${savedExportFolders.size})")
                            }
                            items(savedExportFolders, key = { it.uri }) { folder ->
                                SettingsOutlinedCard(highlighted = focusedRow == SettingsRowId.SAVED_EXPORT_FOLDERS) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = folder.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (folderAccessMap[folder.uri] == false) {
                                                Text(
                                                    text = "Permission revoked — choose again during export",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                        IconButton(onClick = { scope.launch { prefsRepo.removeSavedExportFolder(folder.uri) } }) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = "Remove Saved Export Folder")
                                        }
                                    }
                                }
                            }
                        } else {
                            item(key = "export_folders_empty") {
                                SettingsOutlinedCard(
                                    highlighted = focusedRow == SettingsRowId.PRODUCTION_EMPTY_GUIDANCE,
                                    testTag = "settings_production_empty_card"
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(chromeSpace(12, 16)),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("No saved export folders yet", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "Folders appear here after you pick a destination while exporting in Studio.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        OutlinedButton(
                                            onClick = onOpenStudio,
                                            modifier = Modifier.testTag("settings_production_open_studio")
                                        ) { Text("Studio") }
                                    }
                                }
                            }
                        }
                        if (com.example.BuildConfig.EPUBCHECK) {
                            item(key = "export_validator") {
                                SettingsValidatorRow(
                                    installed = validatorInstalled,
                                    downloading = validatorDownloading,
                                    progress = validatorProgress,
                                    errorMessage = validatorError,
                                    highlighted = focusedRow == SettingsRowId.VALIDATOR,
                                    onDownload = {
                                        if (validatorDownloading) return@SettingsValidatorRow
                                        val appContext = context.applicationContext
                                        validatorDownloading = true
                                        validatorProgress = 0f
                                        validatorError = null
                                        scope.launch {
                                            val ok = EpubCheckRunner.download(appContext) { p ->
                                                validatorProgress = p.coerceIn(0f, 1f)
                                            }
                                            validatorDownloading = false
                                            validatorInstalled = EpubCheckRunner.isAvailable(appContext)
                                            validatorError = if (ok && validatorInstalled) {
                                                null
                                            } else {
                                                EpubCheckRunner.lastDownloadError
                                                    ?: "Download failed. Check your connection and try again."
                                            }
                                        }
                                    },
                                    onRemove = {
                                        EpubCheckRunner.remove(context)
                                        validatorInstalled = EpubCheckRunner.isAvailable(context)
                                        validatorError = null
                                        validatorProgress = 0f
                                    }
                                )
                            }
                        }
                        item(key = "remembered_export_defaults") {
                            val resolvedEpub = remember(rememberedExportOptions) {
                                ExportOptionsResolver.resolveEpubDefaults(
                                    remembered = rememberedExportOptions,
                                    epubCheckSupportedInEdition = com.example.BuildConfig.EPUBCHECK
                                )
                            }
                            val resolvedAudio = remember(rememberedExportOptions, savedExportFolders, folderAccessMap) {
                                ExportOptionsResolver.resolveAudioDefaults(
                                    remembered = rememberedExportOptions,
                                    savedFolders = savedExportFolders,
                                    isFolderAccessible = { uri -> folderAccessMap[uri] == true }
                                )
                            }
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.REMEMBERED_EXPORT_DEFAULTS,
                                testTag = "settings_remembered_export_defaults_card"
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(chromeSpace(12, 16)),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Remembered export choices",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = "LexiVoice remembers safe reusable output, text replacement, validation check, and chapter-share format options between exports. Read-along sync always starts ON for EPUB audio exports.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    val audioFolderSummary = if (resolvedAudio.folderDisplayName.isNotBlank()) {
                                        resolvedAudio.folderDisplayName
                                    } else {
                                        "Choose during export"
                                    }
                                    val audioCoverSummary = if (resolvedAudio.includeBookCover) "Book cover" else "No cover"
                                    val audioNarratorSummary = resolvedAudio.narrator.ifBlank { "Not set" }
                                    val audioGenreSummary = resolvedAudio.genre.ifBlank { "Not set" }
                                    Text(
                                        text = "Audio: $audioFolderSummary · $audioCoverSummary · $audioNarratorSummary · $audioGenreSummary",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    val epubRulesSummary = if (resolvedEpub.applyRules) "Apply replacements: On" else "Apply replacements: Off"
                                    val epubCheckSummary = when (resolvedEpub.checkMode) {
                                        RememberedExportOptions.EPUB_CHECK_OFFICIAL -> "Check: Official EPUBCheck"
                                        RememberedExportOptions.EPUB_CHECK_SKIP -> "Check: Skip"
                                        else -> "Check: Built-in"
                                    }
                                    Text(
                                        text = "Edited EPUB: $epubRulesSummary · $epubCheckSummary",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    val shareSummary = when (rememberedExportOptions.shareChapterFormat) {
                                        RememberedExportOptions.SHARE_FORMAT_TEXT -> "Text"
                                        RememberedExportOptions.SHARE_FORMAT_TXT -> ".txt"
                                        RememberedExportOptions.SHARE_FORMAT_HTML -> ".html"
                                        else -> ".md"
                                    }
                                    Text(
                                        text = "Share chapter: $shareSummary",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                prefsRepo.resetAllExportOptions()
                                                snackbarHostState.showSnackbar("Export options reset to defaults.")
                                            }
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("settings_reset_export_defaults_button")
                                    ) {
                                        Text("Reset export options")
                                    }
                                }
                            }
                        }
                    }

                    SettingsPageId.PERMISSIONS -> {
                        item(key = "perm_notifications") {
                            SettingsPermissionCard(
                                title = "Notifications",
                                subtitle = if (hasNotificationPerm) "Granted — lock-screen media controls & export notifications active"
                                else "Needed for Android 13+ background playback & export progress notifications",
                                isGranted = hasNotificationPerm,
                                highlighted = focusedRow == SettingsRowId.PERM_NOTIFICATIONS,
                                icon = { Icon(Icons.Default.Notifications, contentDescription = null) },
                                onGrant = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                            )
                        }
                        if (hasAllFilesScanCapability) {
                            item(key = "perm_all_files") {
                                SettingsPermissionCard(
                                    title = "Find books anywhere on the device",
                                    subtitle = if (hasAllFilesAccess) "Granted — EPUBs anywhere on this device are found automatically"
                                    else "Allow LexiVoice Pro to scan all folders for EPUBs automatically",
                                    isGranted = hasAllFilesAccess,
                                    highlighted = focusedRow == SettingsRowId.PERM_ALL_FILES,
                                    icon = { Icon(Icons.Default.Security, contentDescription = null) },
                                    onGrant = {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                                                )
                                            }
                                        }
                                    }
                                )
                            }
                        }
                        item(key = "perm_audio") {
                            SettingsPermissionCard(
                                title = "Find audiobooks automatically",
                                subtitle = if (hasAudioMediaAccess) "Granted — .m4b and .mp3 audiobooks are found automatically"
                                else "Allow LexiVoice to find audiobooks on this device automatically",
                                isGranted = hasAudioMediaAccess,
                                highlighted = focusedRow == SettingsRowId.PERM_AUDIO_MEDIA,
                                icon = { Icon(Icons.Default.Security, contentDescription = null) },
                                onGrant = {
                                    audioMediaPermLauncher.launch(
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_AUDIO
                                        else Manifest.permission.READ_EXTERNAL_STORAGE
                                    )
                                }
                            )
                        }
                        item(key = "perm_overlay") {
                            SettingsPermissionCard(
                                title = "Floating TTS Overlay",
                                subtitle = if (hasOverlayPerm) "Granted — compact T2S reading bar can float above other apps"
                                else "Optional: allow compact reading bar to float over browsers & other apps",
                                isGranted = hasOverlayPerm,
                                highlighted = focusedRow == SettingsRowId.PERM_OVERLAY,
                                icon = { Icon(Icons.Default.PictureInPictureAlt, contentDescription = null) },
                                onGrant = {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                                }
                            )
                        }
                        item(key = "perm_battery") {
                            SettingsPermissionCard(
                                title = "Keep running in the background",
                                subtitle = if (isIgnoringBatteryOptimizations) "Unrestricted — TTS playback and batch MP3 export stay alive in background"
                                else "Recommended: allow unrestricted background use so screen-off TTS & exports don't pause",
                                isGranted = isIgnoringBatteryOptimizations,
                                highlighted = focusedRow == SettingsRowId.PERM_BATTERY,
                                actionLabel = "Allow",
                                icon = { Icon(Icons.Default.BatteryChargingFull, contentDescription = null) },
                                onGrant = {
                                    @SuppressLint("BatteryLife")
                                    val req = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                                    if (runCatching { context.startActivity(req) }.isFailure) {
                                        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                                    }
                                }
                            )
                        }
                    }

                    SettingsPageId.BACKUP_AND_RESTORE -> {
                        item(key = "backup_manual") {
                            SettingsOutlinedCard(highlighted = focusedRow == SettingsRowId.BACKUP_RESTORE) {
                                Column(
                                    modifier = Modifier.padding(chromeSpace(12, 16)),
                                    verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 12))
                                ) {
                                    Text(
                                        text = "LexiVoice automatically mirrors ${BackupSyncRepository.AUTO_MIRROR_FILENAME} to your configured audio export folder whenever rules, bookmarks, or highlights change.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { exportBackupLauncher.launch(BackupSyncRepository.AUTO_MIRROR_FILENAME) },
                                            modifier = Modifier.weight(1f).testTag("settings_export_backup_button")
                                        ) {
                                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Export (.json)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Button(
                                            onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                                            modifier = Modifier.weight(1f).testTag("settings_import_backup_button")
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Import / Merge", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "backup_auto") {
                            AutoBackupSettingsCard(
                                onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                            )
                        }
                    }

                    SettingsPageId.HELP_AND_TOURS -> {
                        item(key = "help_tours_content") {
                            HelpAndToursContent(
                                featureTourState = featureTourState,
                                highlightedRow = focusedRow,
                                onOpenPermissionsWalkthrough = onOpenPermissionsWalkthrough,
                                onRequestBookTour = { action -> pendingBookTourAction = action },
                                onResetAllTours = {
                                    scope.launch {
                                        prefsRepo.resetAllFeatureTours()
                                        snackbarHostState.showSnackbar("Guides will appear again next time you open each feature.")
                                    }
                                }
                            )
                        }
                    }

                    SettingsPageId.ABOUT_AND_UPDATES -> {
                        item(key = "about_row") {
                            SettingsOutlinedCard(
                                highlighted = focusedRow == SettingsRowId.ABOUT,
                                testTag = "settings_about_row"
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showAboutNotice = true }
                                        .padding(chromeSpace(12, 16)),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(text = "About LexiVoice", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "Version ${com.example.BuildConfig.VERSION_NAME}. Licence, copyright notice and privacy.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (com.example.BuildConfig.IN_APP_UPDATER) {
                            item(key = "about_updates") {
                                SettingsOutlinedCard(highlighted = focusedRow == SettingsRowId.CHECK_UPDATES) {
                                    Column(
                                        modifier = Modifier.padding(chromeSpace(12, 16)),
                                        verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 10))
                                    ) {
                                        Text(
                                            text = "Installed version ${com.example.BuildConfig.VERSION_NAME}. Checks the project's GitHub releases page and installs a newer build over this one.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    updateBusy = true
                                                    updateMessage = "Checking for updates\u2026"
                                                    val result = com.example.data.update.UpdateChecker.fetchLatest(context)
                                                    val info = result.getOrNull()
                                                    if (info == null) {
                                                        updateMessage = "Could not check: ${result.exceptionOrNull()?.message ?: "unknown error"}"
                                                        updateBusy = false
                                                        return@launch
                                                    }
                                                    val installed = com.example.BuildConfig.VERSION_NAME
                                                    if (!com.example.data.update.UpdateChecker.isUpdateAvailable(context, info)) {
                                                        updateMessage = "You are on the newest build. Installed $installed, latest release ${info.versionName}."
                                                        updateBusy = false
                                                        return@launch
                                                    }
                                                    updateMessage = "Downloading ${info.versionName}\u2026"
                                                    runCatching {
                                                        com.example.data.update.UpdateChecker.download(context, info) { percent ->
                                                            scope.launch { updateMessage = "Downloading ${info.versionName}\u2026 $percent%" }
                                                        }
                                                    }.onSuccess { apk ->
                                                        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                                                            context.packageManager.canRequestPackageInstalls()
                                                        if (canInstall) {
                                                            updateMessage = "Downloaded ${info.versionName}. Opening the installer\u2026"
                                                            runCatching { com.example.data.update.UpdateChecker.install(context, apk) }
                                                                .onFailure { updateMessage = "Could not open the installer: ${it.message}" }
                                                        } else {
                                                            updateMessage = "Allow LexiVoice to install unknown apps, then check again."
                                                            runCatching {
                                                                context.startActivity(
                                                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                                                                )
                                                            }
                                                        }
                                                    }.onFailure { updateMessage = "Download failed: ${it.message}" }
                                                    updateBusy = false
                                                }
                                            },
                                            enabled = !updateBusy,
                                            modifier = Modifier.fillMaxWidth().testTag("settings_check_updates_button")
                                        ) {
                                            Text(if (updateBusy) "Working\u2026" else "Check for updates")
                                        }
                                        if (updateMessage.isNotBlank()) {
                                            Text(
                                                text = updateMessage,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }

    pendingBookTourAction?.let { action ->
        TourBookPickerDialog(
            action = action,
            books = visibleBooks,
            onDismiss = { pendingBookTourAction = null },
            onSelectBook = { book ->
                pendingBookTourAction = null
                launchBookTour(action, book)
            },
            onOpenLibrary = onOpenLibrary
        )
    }

    if (showTtsSheet) {
        TtsControlsModalSheet(ttsState = ttsState, onDismiss = { showTtsSheet = false })
    }

    if (showAboutNotice) {
        AlertDialog(
            onDismissRequest = { showAboutNotice = false },
            title = { Text("About LexiVoice") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(chromeSpace(6, 10))) {
                    Text(
                        text = "Version ${com.example.BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("LexiVoice is free software, released under the GNU General Public License v3.0. You may use, study, share and modify it; a modified version you distribute has to stay under the same licence. The source is at github.com/ar994885/Lexi-Voice.")
                    Text("Audio export is meant for personal, offline listening and for accessibility. The books you convert are your own copies: please respect the copyright of any book or text you convert, and do not share or publish the resulting audio without the rights holder's permission.")
                    Text("Everything runs on this device. There is no account, no analytics and no cloud: your books, highlights, reading position and audio files stay where you put them.")
                    Text("Reading aloud uses whichever text-to-speech engine is installed on your phone. If that engine downloads voices, it does so under its own terms, not LexiVoice's.")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showAboutNotice = false },
                    modifier = Modifier.testTag("settings_about_close")
                ) { Text("Close") }
            }
        )
    }
}

private fun rowScrollIndex(page: SettingsPageId, row: SettingsRowId): Int = when (page) {
    SettingsPageId.APPEARANCE_AND_MOTION -> when (row) {
        SettingsRowId.UI_DENSITY, SettingsRowId.APP_THEME, SettingsRowId.APP_COLOR_THEME -> 0
        SettingsRowId.APP_MOTION, SettingsRowId.TOUCH_VIBRATION -> 1
        SettingsRowId.FLOATING_PLAYER -> 2
        else -> 0
    }
    SettingsPageId.READING -> when (row) {
        SettingsRowId.READING_MODE, SettingsRowId.VERTICAL_CHAPTER_LAYOUT -> 0
        SettingsRowId.VOLUME_KEYS -> 1
        SettingsRowId.READER_DISPLAY_GUIDE -> 2
        else -> 0
    }
    SettingsPageId.VOICES_AND_ENGINES -> when (row) {
        SettingsRowId.VOICE_AND_ENGINE -> 0
        SettingsRowId.PRONUNCIATION_RULES -> 1
        SettingsRowId.SPEECH_ENGINES -> 2
        else -> 0
    }
    SettingsPageId.PLAYBACK -> 0
    SettingsPageId.LIBRARY_AND_FOLDERS -> 0
    SettingsPageId.EXPORT_DEFAULTS -> when (row) {
        SettingsRowId.VALIDATOR -> 1
        SettingsRowId.REMEMBERED_EXPORT_DEFAULTS -> 2
        else -> 0
    }
    SettingsPageId.PERMISSIONS -> when (row) {
        SettingsRowId.PERM_NOTIFICATIONS -> 0
        SettingsRowId.PERM_ALL_FILES -> 1
        SettingsRowId.PERM_AUDIO_MEDIA -> 2
        SettingsRowId.PERM_OVERLAY -> 3
        SettingsRowId.PERM_BATTERY -> 4
        else -> 0
    }
    SettingsPageId.BACKUP_AND_RESTORE -> if (row == SettingsRowId.AUTO_BACKUP) 1 else 0
    SettingsPageId.HELP_AND_TOURS -> 0
    SettingsPageId.ABOUT_AND_UPDATES -> if (row == SettingsRowId.CHECK_UPDATES) 1 else 0
}
