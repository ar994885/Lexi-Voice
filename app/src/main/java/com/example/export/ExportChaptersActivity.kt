package com.example.export

import com.example.data.prefs.AppUiDensity
import com.example.data.prefs.AppThemeMode
import com.example.data.prefs.AppColorTheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.compose.ui.semantics.Role
import com.example.ui.components.LexiChoiceChip
import com.example.ui.components.LexiChoiceRow
import com.example.ui.components.FeatureTourReplayButton
import com.example.ui.components.FeatureTourSpotlightOverlay
import com.example.ui.components.rememberSpotlightTargetRegistry
import com.example.ui.components.rememberTourActivation
import com.example.ui.components.tourTarget
import com.example.data.prefs.ExportAudioTourDriver
import com.example.data.prefs.ExportAudioTourPhase
import com.example.data.prefs.ExportAudioTourSnapshot
import com.example.data.prefs.FeatureTourId
import com.example.ui.components.LexiSelectionSwitch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import com.example.ui.components.InAppFloatingTtsPopup
import com.example.overlay.FloatingOverlayController
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.compose.AsyncImage
import com.example.LexiVoiceApplication
import com.example.data.prefs.ExportOptionsResolver
import com.example.data.prefs.RememberedExportOptions
import com.example.data.prefs.SavedExportFolder
import com.example.epub.EpubChapterSummary
import com.example.epub.EpubParser
import com.example.epub.allHrefs
import com.example.epub.continuationHrefs
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsStateHolder
import com.example.ui.components.ChapterTitleDialog
import com.example.ui.theme.LexiVoiceTheme
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExportChaptersActivity : ComponentActivity() {

    // Counted with MainActivity so the overlay knows LexiVoice is still in front while this
    // wizard is open; without it MainActivity's ON_STOP made the flag false and the system
    // bubble drew over this screen (Phase 13, bug 2).
    private var foregroundCounted = false

    override fun onStart() {
        super.onStart()
        if (!foregroundCounted) {
            foregroundCounted = true
            (application as LexiVoiceApplication).activityStarted()
        }
    }

    override fun onStop() {
        if (foregroundCounted) {
            foregroundCounted = false
            (application as LexiVoiceApplication).activityStopped()
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val bookTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Audiobook"
        val bookAuthor = intent.getStringExtra(EXTRA_AUTHOR) ?: "Unknown Author"
        val fileKey = intent.getStringExtra(EXTRA_FILE_KEY).orEmpty()
        val isDirectPath = intent.getBooleanExtra(EXTRA_IS_DIRECT_PATH, false)
        val coverPath = intent.getStringExtra(EXTRA_COVER_PATH)
        val scratchpadText = intent.getStringExtra(EXTRA_SCRATCHPAD_TEXT)

        val draftViewModel = ViewModelProvider(this)[ExportChaptersDraftViewModel::class.java]
        val sourceKey = if (scratchpadText != null) {
            ExportDraftSourceKey.forScratchpad(bookTitle, scratchpadText)
        } else {
            ExportDraftSourceKey.forEpub(fileKey, isDirectPath)
        }
        draftViewModel.ensureInitialized(
            sourceKey = sourceKey,
            sourceTitle = bookTitle,
            sourceAuthor = bookAuthor,
            coverPath = coverPath,
            cacheDir = cacheDir
        )

        setContent {
            val prefs = (application as LexiVoiceApplication).preferencesRepository
            val uiDensity by prefs.appUiDensity.collectAsStateWithLifecycle(initialValue = AppUiDensity.COMPACT)
            val themeMode by prefs.appThemeMode.collectAsStateWithLifecycle(initialValue = AppThemeMode.SYSTEM)
            val darkTheme = themeMode.isDark(isSystemInDarkTheme())
            val appColorTheme by prefs.appColorTheme.collectAsStateWithLifecycle(
                initialValue = AppColorTheme.CLASSIC_ORANGE
            )
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            LexiVoiceTheme(darkTheme = darkTheme, appColorTheme = appColorTheme, uiDensity = uiDensity) {
                // This is a separate Activity, so nothing mounted in the main NavHost can
                // draw here — which used to make this the one screen with no way to pause
                // playback (Phase 11A, bug 3). It hosts the same popup component, reading
                // the same controller state, so there is still exactly one player.
                Box(modifier = Modifier.fillMaxSize()) {
                    ExportChaptersScreen(
                        draftViewModel = draftViewModel,
                        sourceTitle = bookTitle,
                        fileKey = fileKey,
                        isDirectPath = isDirectPath,
                        coverPath = coverPath,
                        scratchpadText = scratchpadText,
                        onBack = { finish() }
                    )
                    val overlayState by FloatingOverlayController.state.collectAsStateWithLifecycle()
                    InAppFloatingTtsPopup(
                        overlayState = overlayState,
                        onTapSentence = { /* the reader is the jump target; this wizard is not */ }
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_AUTHOR = "extra_author"
        private const val EXTRA_FILE_KEY = "extra_file_key"
        private const val EXTRA_IS_DIRECT_PATH = "extra_is_direct_path"
        private const val EXTRA_COVER_PATH = "extra_cover_path"
        private const val EXTRA_SCRATCHPAD_TEXT = "extra_scratchpad_text"

        fun launchForBook(
            context: Context,
            title: String,
            author: String,
            fileKey: String,
            isDirectPath: Boolean,
            coverPath: String?
        ) {
            val intent = Intent(context, ExportChaptersActivity::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_AUTHOR, author)
                putExtra(EXTRA_FILE_KEY, fileKey)
                putExtra(EXTRA_IS_DIRECT_PATH, isDirectPath)
                putExtra(EXTRA_COVER_PATH, coverPath)
            }
            context.startActivity(intent)
        }

        fun launchForScratchpad(context: Context, title: String, text: String) {
            val intent = Intent(context, ExportChaptersActivity::class.java).apply {
                putExtra(EXTRA_TITLE, title.ifBlank { "Quick Read" })
                putExtra(EXTRA_AUTHOR, "Paste & Speak")
                putExtra(EXTRA_SCRATCHPAD_TEXT, text)
            }
            context.startActivity(intent)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ExportChaptersScreen(
    draftViewModel: ExportChaptersDraftViewModel,
    sourceTitle: String,
    fileKey: String,
    isDirectPath: Boolean,
    coverPath: String?,
    scratchpadText: String?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val prefsRepo = app.preferencesRepository
    val scope = rememberCoroutineScope()

    val savedFolders by prefsRepo.savedExportFolders.collectAsStateWithLifecycle(initialValue = emptyList())
    val exportProgress by ExportStateHolder.state.collectAsStateWithLifecycle()
    val ttsState by TtsStateHolder.state.collectAsStateWithLifecycle()
    val draft by draftViewModel.state.collectAsStateWithLifecycle()
    val previewState by draftViewModel.previewState.collectAsStateWithLifecycle()

    val chapters = draft.chapters
    val isLoading = draft.isLoading
    val rangeSelectMode = draft.rangeSelectMode
    val rangeAnchorPos = draft.rangeAnchorPos
    val step = draft.step
    val selectedFolderUri = draft.selectedFolderUri
    val selectedFolderName = draft.selectedFolderName
    val syncWithEpub = draft.syncWithEpub
    val metaTitle = draft.metaTitle
    val metaAuthor = draft.metaAuthor
    val metaAlbum = draft.metaAlbum
    val metaNarrator = draft.metaNarrator
    val metaYear = draft.metaYear
    val metaGenre = draft.metaGenre
    val includeCoverArt = draft.includeCoverArt
    val customCoverUri = draft.customCoverDisplayUri

    var editingChapterPos by remember { mutableIntStateOf(-1) }
    // The title the rename dialog opens with. The dialog owns the draft while it is
    // open, so nothing writes this during editing.
    var editChapterInitialTitle by remember { mutableStateOf("") }
    var showVoicePicker by remember { mutableStateOf(false) }
    var showReviewChapters by remember { mutableStateOf(false) }
    var openFolderError by remember { mutableStateOf<String?>(null) }
    var revokedFolderWarning by remember { mutableStateOf<String?>(null) }
    var showSavedFilesDialog by remember { mutableStateOf(false) }
    var exportTourReplay by remember { mutableIntStateOf(0) }
    var previewTriggeredCount by remember { mutableIntStateOf(0) }
    var voicePickerCompletedCount by remember { mutableIntStateOf(0) }
    var folderPickCount by remember { mutableIntStateOf(0) }
    var exportStartedCount by remember { mutableIntStateOf(0) }

    val tourActivation = rememberTourActivation(
        tourId = FeatureTourId.EXPORT_AUDIO,
        replayRequest = exportTourReplay
    )
    val tourRegistry = rememberSpotlightTargetRegistry()
    val hasEpubSource = fileKey.isNotBlank()
    val currentTourSnapshot = remember(
        step,
        draft.selectedCount,
        hasEpubSource,
        previewTriggeredCount,
        voicePickerCompletedCount,
        selectedFolderUri,
        selectedFolderName,
        folderPickCount,
        syncWithEpub,
        exportStartedCount
    ) {
        ExportAudioTourSnapshot(
            wizardStep = step,
            selectedChapterCount = draft.selectedCount,
            hasEpubSource = hasEpubSource,
            previewTriggeredCount = previewTriggeredCount,
            voicePickerCompletedCount = voicePickerCompletedCount,
            folderUri = selectedFolderUri,
            folderName = selectedFolderName,
            folderPickCount = folderPickCount,
            syncWithEpub = syncWithEpub,
            exportStartedCount = exportStartedCount
        )
    }
    var tourPhase by remember {
        mutableStateOf(ExportAudioTourDriver.initialPhase(currentTourSnapshot))
    }
    var prevTourSnapshot by remember { mutableStateOf(currentTourSnapshot) }

    LaunchedEffect(tourActivation.startGeneration) {
        if (tourActivation.startGeneration > 0) {
            tourPhase = ExportAudioTourDriver.initialPhase(currentTourSnapshot)
            prevTourSnapshot = currentTourSnapshot
        }
    }

    LaunchedEffect(currentTourSnapshot, tourActivation.isActive) {
        if (tourActivation.isActive) {
            val next = ExportAudioTourDriver.reconcile(tourPhase, prevTourSnapshot, currentTourSnapshot)
            tourPhase = next
        }
        prevTourSnapshot = currentTourSnapshot
    }

    val isOwnedRun = draft.ownedRunId != null &&
        exportProgress.runId == draft.ownedRunId &&
        exportProgress.sourceKey == draft.sourceKey
    val isOwnedRunRunning = isOwnedRun && exportProgress.isRunning
    val isOtherRunRunning = exportProgress.isRunning && !isOwnedRun
    val ownedSavedCount = if (exportProgress.savedChaptersCount > 0) {
        exportProgress.savedChaptersCount
    } else {
        exportProgress.exportedFilesCount
    }
    val ownedOutputTargetUri = exportProgress.outputFolderUri
        ?: exportProgress.baseFolderTreeUri
        ?: draft.ownedRunTargetUri
    val ownedOutputTargetLabel = exportProgress.outputFolderName.ifBlank {
        draft.ownedRunTargetName.orEmpty().ifBlank { "previous folder" }
    }
    val isOwnedRootOnly = ExportDestinationOpener.isLikelyProviderRootOnly(ownedOutputTargetUri)
    val ownedTerminalRunId = if (isOwnedRun &&
        (exportProgress.isCompleted || exportProgress.isCancelled || exportProgress.errorMessage != null) &&
        exportProgress.runId.isNotBlank()
    ) {
        exportProgress.runId
    } else {
        null
    }
    val hasActiveTerminalRun = ownedTerminalRunId != null && ownedTerminalRunId != draft.dismissedRunId
    val showOwnedTerminalCard = hasActiveTerminalRun && draft.ownedRunMatchesSelectedDestination
    val showPreviousDestinationTerminalCard = hasActiveTerminalRun && !draft.ownedRunMatchesSelectedDestination
    val ownedTerminalLedger = if (hasActiveTerminalRun) exportProgress.runLedger else null
    val persistedLedgers by remember(app) { ExportRunStore.getInstance(app).ledgers }
        .collectAsStateWithLifecycle()
    val ownedRetryMode = persistedLedgers.firstOrNull { it.runId == ownedTerminalLedger?.runId }
        ?.let { ExportRetryPlanner.availableActions(it, persistedLedgers).firstOrNull()?.mode }
    val persistedRecoverableLedger = remember(
        persistedLedgers,
        draft.sourceKey,
        draft.selectedFolderUri,
        hasActiveTerminalRun,
        isOwnedRunRunning,
        isOtherRunRunning,
        draft.dismissedRunId
    ) {
        if (hasActiveTerminalRun || isOwnedRunRunning || isOtherRunRunning) {
            null
        } else {
            persistedLedgers.firstOrNull {
                !it.isActive &&
                    it.sourceKey == draft.sourceKey &&
                    it.matchesRecoveryDestination(draft.selectedFolderUri) &&
                    it.runId != draft.dismissedRunId &&
                    ExportRetryPlanner.availableActions(it, persistedLedgers).isNotEmpty()
            }
        }
    }
    val retryCoordinator = rememberExportRetryCoordinator(
        onLaunchConfig = { config ->
            var reservationResult: ExportReservationResult =
                ExportReservationResult.RejectedInvalid("Export submission in progress.")
            draftViewModel.submitRetryConfig(config) { cfg ->
                AudioExportService.startExport(context, cfg).also { reservationResult = it }
            }
            reservationResult
        },
        onRetryError = { err -> openFolderError = err }
    )

    val liveVoiceParams = remember(
        ttsState.selectedEnginePackage,
        ttsState.selectedVoiceName,
        ttsState.selectedLocaleTag,
        ttsState.speechRate,
        ttsState.pitch,
        ttsState.multiVoiceEnabled
    ) {
        ExportVoiceParams(
            enginePackage = ttsState.selectedEnginePackage,
            voiceName = ttsState.selectedVoiceName,
            localeTag = ttsState.selectedLocaleTag,
            speechRate = ttsState.speechRate,
            pitch = ttsState.pitch,
            // The same switch the reader uses, so one toggle governs both. Chapters with no
            // saved script export in the single voice above, exactly as before.
            multiVoiceEnabled = ttsState.multiVoiceEnabled
        )
    }

    val liveVoiceLabels = remember(
        ttsState.selectedEnginePackage,
        ttsState.selectedLocaleTag,
        ttsState.selectedVoiceName,
        ttsState.availableEngines,
        ttsState.availableLanguages,
        ttsState.availableVoices
    ) {
        val selectedEngine = ttsState.availableEngines
            .firstOrNull { it.packageName == ttsState.selectedEnginePackage }
        val engineLabel = when {
            selectedEngine == null -> ttsState.selectedEnginePackage.ifBlank { "System default" }
            !selectedEngine.isEnabled -> "${selectedEngine.label} (off)"
            else -> selectedEngine.label
        }
        val languageLabel = ttsState.availableLanguages
            .firstOrNull { it.localeTag.equals(ttsState.selectedLocaleTag, ignoreCase = true) }
            ?.displayName
            ?: ttsState.selectedLocaleTag.ifBlank { "Device default" }
        val voiceLabel = ttsState.availableVoices
            .firstOrNull { it.name == ttsState.selectedVoiceName }
            ?.let { "${it.displayLocale} · ${it.name}" }
            ?: ttsState.selectedVoiceName.ifBlank { "Default voice" }
        ExportVoiceDisplayLabels(
            engineLabel = engineLabel,
            languageLabel = languageLabel,
            voiceLabel = voiceLabel
        )
    }

    LaunchedEffect(isOwnedRunRunning) {
        if (isOwnedRunRunning) {
            openFolderError = null
        }
    }

    val loadChaptersAction: suspend () -> List<SelectableExportChapter> = remember(fileKey, isDirectPath, scratchpadText, sourceTitle) {
        {
            if (scratchpadText != null) {
                val words = scratchpadText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
                listOf(
                    SelectableExportChapter(
                        index = 0,
                        originalTitle = sourceTitle,
                        exportTitle = sourceTitle,
                        href = "",
                        wordCount = words,
                        estimatedMinutes = (words / 155).coerceAtLeast(1),
                        plainTextOverride = scratchpadText,
                        isSelected = true
                    )
                )
            } else {
                val struct = EpubParser.parseBookStructure(app, fileKey, isDirectPath, sourceTitle)
                struct.chapters.map { ch ->
                    SelectableExportChapter(
                        index = ch.index,
                        originalTitle = ch.title,
                        exportTitle = ch.title,
                        href = ch.href,
                        hrefs = ch.allHrefs,
                        wordCount = ch.wordCount,
                        estimatedMinutes = ch.estimatedMinutes,
                        isSelected = true
                    )
                }
            }
        }
    }

    val pickCoverLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            draftViewModel.importCustomCover(context, uri)
        }
    }

    LaunchedEffect(draft.sourceKey) {
        val key = draft.sourceKey ?: return@LaunchedEffect
        val appContext = context.applicationContext
        val (remembered, folders) = withContext(Dispatchers.IO) {
            prefsRepo.getRememberedExportOptionsOnce() to prefsRepo.savedExportFolders.first()
        }
        val resolved = withContext(Dispatchers.IO) {
            ExportOptionsResolver.resolveAudioDefaults(
                remembered = remembered,
                savedFolders = folders,
                isFolderAccessible = { uri -> ExportOptionsResolver.isSafFolderAccessible(appContext, uri) }
            )
        }
        if (resolved.rejectedRevokedUri != null) {
            withContext(Dispatchers.IO) {
                prefsRepo.clearRevokedAudioPreferredFolder(resolved.rejectedRevokedUri)
            }
            revokedFolderWarning = "Permission for your previously used export folder was revoked. Choose a folder to continue."
        }
        draftViewModel.applyRememberedDefaultsIfFresh(key, resolved)
    }

    LaunchedEffect(draft.sourceKey) {
        draftViewModel.loadChaptersIfNeeded(loadChaptersAction)
    }

    LaunchedEffect(exportProgress.runId, exportProgress.isRunning, exportProgress.isCompleted, exportProgress.isCancelled, exportProgress.errorMessage) {
        draftViewModel.onExportStateObserved(exportProgress)
    }

    val openFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val displayName = DocumentFile.fromTreeUri(context, uri)?.name
                ?: uri.lastPathSegment
                ?: "Export Folder"
            revokedFolderWarning = null
            draftViewModel.setFolder(uri.toString(), displayName)
            folderPickCount++
            scope.launch {
                prefsRepo.addSavedExportFolder(uri.toString(), displayName)
            }
        }
    }

    val selectedCount = remember(draft.selectionVersion, chapters.size) {
        draft.selectedCount
    }
    val selectedMinutes = remember(draft.selectionVersion, chapters.size) {
        draft.selectedMinutes
    }

    val chapterPalette = ExportChapterPalette.from(MaterialTheme.colorScheme)
    val adapter = remember(draftViewModel) {
        ExportChapterAdapter(
            onTapChapter = { pos ->
                draftViewModel.tapChapter(pos)
            },
            onEditChapterName = { pos ->
                val target = draftViewModel.state.value.chapters.getOrNull(pos) ?: return@ExportChapterAdapter
                editingChapterPos = pos
                editChapterInitialTitle = target.exportTitle
            }
        )
    }

    fun launchExportNow() {
        openFolderError = null
        val started = draftViewModel.trySubmitExport(voice = liveVoiceParams) { config ->
            AudioExportService.startExport(context, config)
        }
        if (started) {
            exportStartedCount++
            val acceptedDraft = draftViewModel.state.value
            scope.launch {
                prefsRepo.updateRememberedExportOptions { cur ->
                    cur.copy(
                        audioIncludeBookCover = acceptedDraft.coverMode != ExportCoverMode.NONE,
                        audioNarrator = acceptedDraft.metaNarrator,
                        audioGenre = acceptedDraft.metaGenre,
                        audioPreferredFolderUri = acceptedDraft.selectedFolderUri,
                        audioPreferredFolderName = acceptedDraft.selectedFolderName,
                        audioFolderClearedByReset = acceptedDraft.selectedFolderUri.isBlank()
                    )
                }
            }
        }
    }

    fun openOwnedOutputFolder() {
        val result = ExportDestinationOpener.openFolder(
            context = context,
            folderUriString = ownedOutputTargetUri,
            folderLabel = ownedOutputTargetLabel
        )
        openFolderError = when (result) {
            is OpenDestinationResult.Opened -> null
            is OpenDestinationResult.Failed -> result.message
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            WizardHeader(
                step = 1,
                title = "Choose chapters",
                sourceTitle = sourceTitle,
                onBack = onBack,
                backTag = "export_back_button",
                onReplayTour = { exportTourReplay++ }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    if (isOtherRunRunning) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                                .testTag("export_other_run_banner")
                        ) {
                            Text(
                                text = "Another export is running: ${exportProgress.outputFolderName.ifBlank { "in progress" }}. View in Recent exports.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    if (isOwnedRunRunning) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = exportProgress.currentChapterTitle,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    if (exportProgress.isPaused) append("Paused · ")
                                    append("Chapter ${exportProgress.currentChapterNumber} of ${exportProgress.totalChapters} (${exportProgress.currentChapterProgressPercent}%)")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { exportProgress.currentChapterProgressPercent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { exportProgress.batchProgressPercent / 100f },
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onBack,
                                    modifier = Modifier.testTag("export_leave_running_button")
                                ) {
                                    Text("Leave export running")
                                }
                                TextButton(
                                    onClick = {
                                        if (exportProgress.isPaused) {
                                            AudioExportService.resumeExport(context)
                                        } else {
                                            AudioExportService.pauseExport(context)
                                        }
                                    },
                                    modifier = Modifier.testTag("export_pause_button")
                                ) {
                                    Icon(
                                        if (exportProgress.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                        contentDescription = if (exportProgress.isPaused) {
                                            "Resume export"
                                        } else {
                                            "Pause export"
                                        }
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (exportProgress.isPaused) "Resume" else "Pause")
                                }
                                TextButton(
                                    onClick = { AudioExportService.cancelExport(context) },
                                    modifier = Modifier.testTag("export_cancel_button")
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Cancel Export")
                                    Spacer(Modifier.width(4.dp))
                                    Text("Cancel")
                                }
                            }
                        }
                    } else {
                        if (showOwnedTerminalCard && exportProgress.isCompleted) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("export_completed_card")
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = ownedTerminalLedger?.headline?.takeIf { it.isNotBlank() }
                                                ?: "Saved $ownedSavedCount MP3 chapter(s) to ${exportProgress.outputFolderName}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    if (ownedTerminalLedger != null &&
                                        (ownedTerminalLedger.skippedChapters.isNotEmpty() || ownedTerminalLedger.priorSucceededCount > 0)
                                    ) {
                                        Spacer(Modifier.height(6.dp))
                                        ExportLedgerDetailsPanel(
                                            ledger = ownedTerminalLedger,
                                            isBusy = draft.isSubmitting || isOtherRunRunning,
                                            onRetryMode = { mode -> retryCoordinator.requestRetry(ownedTerminalLedger, mode) },
                                            showHeadline = false,
                                            compactActions = true
                                        )
                                    }
                                    if (openFolderError != null) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = openFolderError.orEmpty(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (!ownedOutputTargetUri.isNullOrBlank()) {
                                            TextButton(
                                                onClick = { openOwnedOutputFolder() },
                                                modifier = Modifier.testTag("export_open_selected_folder_button")
                                            ) {
                                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(if (isOwnedRootOnly) "Browse export location" else "Open output folder")
                                            }
                                        }
                                        if (exportProgress.savedArtifactUris.isNotEmpty()) {
                                            TextButton(
                                                onClick = { showSavedFilesDialog = true },
                                                modifier = Modifier.testTag("export_saved_files_button")
                                            ) {
                                                Text("Saved files (${exportProgress.savedArtifactUris.size})")
                                            }
                                        }
                                        TextButton(
                                            onClick = {
                                                ownedTerminalRunId?.let { draftViewModel.dismissTerminalRun(it) }
                                                openFolderError = null
                                                draftViewModel.resetForCreateAnother(loadChaptersAction)
                                            },
                                            modifier = Modifier.testTag("export_create_another_button")
                                        ) {
                                            Text("Create another")
                                        }
                                        Button(
                                            onClick = onBack,
                                            modifier = Modifier.testTag("export_done_button")
                                        ) {
                                            Text("Done")
                                        }
                                    }
                                }
                            }
                        } else if (showOwnedTerminalCard && exportProgress.isCancelled) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("export_cancelled_card")
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    if (ownedTerminalLedger != null) {
                                        ExportLedgerDetailsPanel(
                                            ledger = ownedTerminalLedger,
                                            isBusy = draft.isSubmitting || isOtherRunRunning,
                                            onRetryMode = { mode -> retryCoordinator.requestRetry(ownedTerminalLedger, mode) },
                                            showHeadline = true,
                                            compactActions = true
                                        )
                                    } else {
                                        Text(
                                            text = buildString {
                                                append("Export cancelled")
                                                if (ownedSavedCount > 0) {
                                                    append(" · $ownedSavedCount file(s) completed before cancellation")
                                                }
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (ownedTerminalLedger == null && isOwnedRun && draftViewModel.hasRetryableSubmission()) {
                                            TextButton(
                                                onClick = {
                                                    draftViewModel.retryLastSubmittedExport { config ->
                                                        AudioExportService.startExport(context, config)
                                                    }
                                                },
                                                enabled = !draft.isSubmitting && !isOtherRunRunning,
                                                modifier = Modifier.testTag("export_retry_from_start_button")
                                            ) {
                                                Text("Retry from start")
                                            }
                                        }
                                        TextButton(onClick = { ownedTerminalRunId?.let { draftViewModel.dismissTerminalRun(it) } }) {
                                            Text("Dismiss")
                                        }
                                        OutlinedButton(
                                            onClick = onBack,
                                            modifier = Modifier.testTag("export_done_button")
                                        ) {
                                            Text("Done")
                                        }
                                    }
                                }
                            }
                        } else if (showOwnedTerminalCard && exportProgress.errorMessage != null) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("export_failed_card")
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    if (ownedTerminalLedger != null) {
                                        ExportLedgerDetailsPanel(
                                            ledger = ownedTerminalLedger,
                                            isBusy = draft.isSubmitting || isOtherRunRunning,
                                            onRetryMode = { mode -> retryCoordinator.requestRetry(ownedTerminalLedger, mode) },
                                            showHeadline = true,
                                            compactActions = true
                                        )
                                    } else {
                                        Text(
                                            text = exportProgress.errorMessage.orEmpty(),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    if (openFolderError != null) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = openFolderError.orEmpty(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    if (draft.submitError != null) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = draft.submitError.orEmpty(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (!ownedOutputTargetUri.isNullOrBlank()) {
                                            TextButton(
                                                onClick = { openOwnedOutputFolder() },
                                                modifier = Modifier.testTag("export_open_selected_folder_button")
                                            ) {
                                                Text(if (isOwnedRootOnly) "Browse export location" else "Open output folder")
                                            }
                                        }
                                        if (exportProgress.savedArtifactUris.isNotEmpty()) {
                                            TextButton(
                                                onClick = { showSavedFilesDialog = true },
                                                modifier = Modifier.testTag("export_saved_files_button")
                                            ) {
                                                Text("Saved files (${exportProgress.savedArtifactUris.size})")
                                            }
                                        }
                                        if (ownedTerminalLedger == null && isOwnedRun && draftViewModel.hasRetryableSubmission()) {
                                            TextButton(
                                                onClick = {
                                                    draftViewModel.retryLastSubmittedExport { config ->
                                                        AudioExportService.startExport(context, config)
                                                    }
                                                },
                                                enabled = !draft.isSubmitting && !isOtherRunRunning,
                                                modifier = Modifier.testTag("export_retry_from_start_button")
                                            ) {
                                                Text("Retry from start")
                                            }
                                        }
                                        TextButton(onClick = { ownedTerminalRunId?.let { draftViewModel.dismissTerminalRun(it) } }) {
                                            Text("Dismiss")
                                        }
                                        OutlinedButton(
                                            onClick = onBack,
                                            modifier = Modifier.testTag("export_done_button")
                                        ) {
                                            Text("Done")
                                        }
                                    }
                                }
                            }
                        } else if (showPreviousDestinationTerminalCard) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("export_previous_run_card")
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    val statusText = when {
                                        exportProgress.isCompleted -> "completed ($ownedSavedCount MP3)"
                                        exportProgress.isCancelled -> "cancelled"
                                        else -> "failed"
                                    }
                                    Text(
                                        text = "Previous export $statusText in $ownedOutputTargetLabel — current draft targets ${selectedFolderName.ifBlank { "another folder" }}.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (openFolderError != null) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = openFolderError.orEmpty(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (!ownedOutputTargetUri.isNullOrBlank()) {
                                            TextButton(
                                                onClick = { openOwnedOutputFolder() },
                                                modifier = Modifier.testTag("export_open_previous_folder_button")
                                            ) {
                                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Open $ownedOutputTargetLabel")
                                            }
                                        }
                                        if (ownedTerminalLedger != null && ownedRetryMode != null &&
                                            (exportProgress.isCancelled || exportProgress.errorMessage != null)) {
                                            TextButton(
                                                onClick = { retryCoordinator.requestRetry(ownedTerminalLedger, ownedRetryMode) },
                                                enabled = !draft.isSubmitting && !isOtherRunRunning
                                            ) {
                                                Text("Retry in $ownedOutputTargetLabel")
                                            }
                                        }
                                        TextButton(onClick = { ownedTerminalRunId?.let { draftViewModel.dismissTerminalRun(it) } }) {
                                            Text("Dismiss")
                                        }
                                    }
                                }
                            }
                        } else if (persistedRecoverableLedger != null) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("export_persisted_incomplete_card")
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    ExportLedgerDetailsPanel(
                                        ledger = persistedRecoverableLedger,
                                        isBusy = draft.isSubmitting || isOtherRunRunning,
                                        onRetryMode = { mode -> retryCoordinator.requestRetry(persistedRecoverableLedger, mode) },
                                        showHeadline = true,
                                        compactActions = true
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        TextButton(onClick = { draftViewModel.dismissTerminalRun(persistedRecoverableLedger.runId) }) {
                                            Text("Dismiss")
                                        }
                                    }
                                }
                            }
                        }

                        // Column, not a SpaceBetween Row: at font scale 2.0 the Row left the
                        // button a sliver of width and it collapsed to one character per line
                        // (8J, bug 4).
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "$selectedCount of ${chapters.size} selected",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Est. ~$selectedMinutes min audio",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = { draftViewModel.setStep(2) },
                                shape = MaterialTheme.shapes.small,
                                enabled = draft.canProceedFromChapters,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .tourTarget(tourRegistry, "export_choose_output_button")
                                    .testTag("export_choose_output_button")
                            ) {
                                Icon(Icons.Default.AudioFile, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Next: Choose a voice", maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Selection Toolbar Controls: Select All, Deselect All, Shift / Range Select
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .tourTarget(tourRegistry, "export_chapter_selectors")
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    // FlowRow, not Row: Select all / Deselect all / Select a range do not fit
                    // one line at font scale 2.0, and overflowing pushed the row below out
                    // from under the toolbar (8J, bug 8).
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TextButton(
                            onClick = { draftViewModel.selectAll() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("select_all_chapters_button")
                        ) {
                            Icon(Icons.Default.SelectAll, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Select all", style = MaterialTheme.typography.labelLarge)
                        }

                        TextButton(
                            onClick = { draftViewModel.deselectAll() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("deselect_all_chapters_button")
                        ) {
                            Icon(Icons.Default.Deselect, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Deselect all", style = MaterialTheme.typography.labelLarge)
                        }

                        LexiChoiceChip(
                            selected = rangeSelectMode,
                            onClick = { draftViewModel.toggleRangeSelectMode() },
                            label = "Select a range",
                            icon = Icons.Default.SwapVert,
                            role = Role.Checkbox,
                            modifier = Modifier.testTag("range_select_toggle_button")
                        )
                    }

                    // FlowRow: "Deselect first 4" and "Over 12 hours of audio" do not fit
                    // one line at font scale 2.0, and a plain Row clipped the second one
                    // (9.3, bug 6).
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TextButton(
                            onClick = {
                                // Front matter is not reliably identifiable from titles, so
                                // this is the plan's fallback: deselect the first four.
                                draftViewModel.deselectFirstN(4)
                            },
                            modifier = Modifier.testTag("deselect_front_matter_button")
                        ) {
                            Text("Deselect first 4", style = MaterialTheme.typography.labelMedium)
                        }
                        if (selectedMinutes > 720) {
                            Text(
                                text = "Over 12 hours of audio",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("long_export_warning")
                            )
                        }
                    }

                    Text(
                        text = if (rangeSelectMode) {
                            if (rangeAnchorPos >= 0) {
                                "Start at Chapter ${rangeAnchorPos + 1} — tap the last chapter in the range"
                            } else {
                                "Select a range is on: tap the first chapter, scroll, then tap the last"
                            }
                        } else {
                            "Tip: press and hold a chapter, then drag to select several."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (rangeSelectMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                    )
                }
            }

            HorizontalDivider()

            if (draft.needsReconciliation && draft.reconciliationMessage != null) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("export_reconciliation_banner")
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = draft.reconciliationMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            onClick = { draftViewModel.confirmReconciliation() },
                            modifier = Modifier.testTag("export_confirm_reconciliation_button")
                        ) {
                            Text("Confirm selection")
                        }
                    }
                }
            }

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Parsing EPUB chapters...", style = MaterialTheme.typography.bodyLarge)
                }
            } else if (draft.loadError != null && chapters.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = draft.loadError.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = { draftViewModel.reloadChapters(loadChaptersAction) },
                            modifier = Modifier.testTag("export_retry_load_button")
                        ) {
                            Text("Retry")
                        }
                    }
                }
            } else {
                // Genuine RecyclerView with DragSelectTouchListener (OnItemTouchListener)
                AndroidView(
                    // weight, not fillMaxSize: inside this Column the list must take what the
                    // toolbar left, not the whole screen height (9.3, bug 6).
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("export_chapters_recyclerview"),
                    factory = { ctx ->
                        RecyclerView(ctx).apply {
                            layoutManager = LinearLayoutManager(ctx)
                            this.adapter = adapter
                            itemAnimator = null
                            addOnItemTouchListener(
                                DragSelectTouchListener(
                                    context = ctx,
                                    onRangeSelectionChanged = { startPos, endPos, targetState ->
                                        draftViewModel.applyDragRange(startPos, endPos, targetState)
                                    },
                                    getCurrentSelectedState = { pos ->
                                        draftViewModel.state.value.chapters.getOrNull(pos)?.isSelected ?: false
                                    }
                                )
                            )
                        }
                    },
                    update = { _ ->
                        adapter.submitChapters(chapters, chapterPalette)
                    }
                )
            }
        }
    }

    if (editingChapterPos in chapters.indices) {
        // Shared chapter rename dialog used by the export wizard.
        ChapterTitleDialog(
            initialValue = editChapterInitialTitle,
            onDismiss = { editingChapterPos = -1 },
            onSave = { trimmed ->
                draftViewModel.renameChapter(editingChapterPos, trimmed)
            }
        )
    }

    // Step 4 of 4 — Review & create (8.12). Derived strictly from the same validated
    // ExportBatchConfig snapshot submitted by launchExportNow().
    if (step == 4) {
        val reviewSnapshot = remember(draft, liveVoiceParams, liveVoiceLabels) {
            ExportReviewSnapshotBuilder.build(
                draft = draft,
                voice = liveVoiceParams,
                voiceLabels = liveVoiceLabels
            )
        }

        WizardStep(
            step = 4,
            title = "Review & create",
            onBack = { draftViewModel.setStep(3) },
            onReplayTour = { exportTourReplay++ },
            footer = {
                Button(
                    shape = MaterialTheme.shapes.small,
                    onClick = { launchExportNow() },
                    enabled = draft.canSubmit && reviewSnapshot != null && !isOwnedRunRunning && !isOtherRunRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .tourTarget(tourRegistry, "start_batch_export_button")
                        .testTag("start_batch_export_button")
                ) {
                    Text(
                        when {
                            draft.isSubmitting -> "Starting export..."
                            isOwnedRunRunning -> "Export in progress..."
                            isOtherRunRunning -> "Another export is running"
                            else -> "Start export"
                        }
                    )
                }
            }
        ) {
            if (reviewSnapshot != null) {
                val cfg = reviewSnapshot.config
                val meta = cfg.m4aMetadata
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tourTarget(tourRegistry, "export_review_summary")
                ) {
                WizardSectionTitle("Chapters")
                ReviewRow("Book", cfg.sourceTitle)
                ReviewRow(
                    "Chapters",
                    buildString {
                        append("${reviewSnapshot.chapterItems.size} of ${reviewSnapshot.totalAvailableChapters} selected")
                        if (reviewSnapshot.renamedCount > 0) {
                            append(" · ${reviewSnapshot.renamedCount} renamed")
                        }
                        append(" · ~${reviewSnapshot.estimatedMinutes} min")
                    }
                )
                ReviewRow("Selection", reviewSnapshot.compactRangesLabel)
                TextButton(
                    onClick = { showReviewChapters = !showReviewChapters },
                    modifier = Modifier.testTag("review_toggle_chapter_list")
                ) {
                    Text(
                        if (showReviewChapters) "Hide selected chapters"
                        else "Show all ${reviewSnapshot.chapterItems.size} selected chapters"
                    )
                }
                if (showReviewChapters) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .testTag("review_chapter_list")
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            reviewSnapshot.chapterItems.forEach { item ->
                                val label = buildString {
                                    append("#${item.displayNumber} · ${item.exportTitle}")
                                    if (item.isRenamed) append(" (was \"${item.originalTitle}\")")
                                    if (item.fragmentCount > 1) append(" · ${item.fragmentCount} parts")
                                    append(" · ~${item.estimatedMinutes}m")
                                }
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                WizardSectionTitle("Narration")
                ReviewRow("Engine", reviewSnapshot.engineLabel)
                ReviewRow("Language", reviewSnapshot.languageLabel)
                ReviewRow("Voice", reviewSnapshot.voiceLabel)
                ReviewRow("Speed / pitch", "${reviewSnapshot.speedLabel} · pitch ${reviewSnapshot.pitchLabel}")
                ReviewRow("Character voices", reviewSnapshot.characterVoicesLabel)

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                WizardSectionTitle("Output")
                ReviewRow("Format", reviewSnapshot.formatLabel)
                ReviewRow("Read-along sync", reviewSnapshot.syncLabel)
                ReviewRow("Base folder", reviewSnapshot.baseFolderLabel)
                ReviewRow("Planned output", reviewSnapshot.plannedOutputLabel)

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                WizardSectionTitle("Metadata")
                ReviewRow("Title", meta.title.ifBlank { cfg.sourceTitle })
                ReviewRow("Author", meta.author.ifBlank { "Unknown Author" })
                ReviewRow("Series / album", meta.album.ifBlank { "Not set" })
                ReviewRow("Narrator", meta.narrator.ifBlank { "Not set" })
                ReviewRow("Year / genre", "${meta.year.ifBlank { "Not set" }} · ${meta.genre.ifBlank { "Not set" }}")

                val coverPreview = reviewSnapshot.coverPreviewModel?.let { pathOrUri ->
                    if (reviewSnapshot.coverMode == ExportCoverMode.CUSTOM_IMAGE) {
                        Uri.parse(pathOrUri)
                    } else {
                        File(pathOrUri).takeIf { it.exists() }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Cover",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(110.dp)
                    )
                    if (coverPreview != null) {
                        AsyncImage(
                            model = coverPreview,
                            contentDescription = "Selected audiobook cover preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 36.dp, height = 50.dp)
                                .clip(RoundedCornerShape(6.dp))
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        text = reviewSnapshot.coverLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }

                ReviewRow("Estimated size", reviewSnapshot.sizeEstimateLabel)
                Text(
                    text = reviewSnapshot.sizeNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
                }
            } else {
                Text(
                    text = when {
                        draft.selectedCount == 0 -> "Select at least one chapter before reviewing."
                        draft.needsReconciliation -> draft.reconciliationMessage
                            ?: "Confirm your chapter selection before reviewing."
                        draft.selectedFolderUri.isBlank() -> "Choose an output folder before reviewing."
                        draft.isCopyingCover -> "Wait for the chosen cover image to finish loading."
                        draft.customCoverError != null -> draft.customCoverError.orEmpty()
                        else -> "Complete the required export options before starting."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("review_incomplete_warning")
                )
            }

            if (draft.coverMode == ExportCoverMode.CUSTOM_IMAGE && draft.customCoverError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = draft.customCoverError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("review_cover_error")
                )
            }
            if (draft.submitError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = draft.submitError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(Modifier.height(16.dp))

            if (ttsState.isPlaying) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("review_tts_warning")
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Read aloud is playing. Exporting at the same time can degrade the audio. Pause read aloud first, or tap Start export below to start anyway.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            onClick = {
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_PAUSE)
                            },
                            modifier = Modifier.testTag("review_pause_tts_button")
                        ) {
                            Text("Pause read aloud first")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (isOtherRunRunning) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .testTag("review_other_run_banner")
                ) {
                    Text(
                        text = "Another export is running: ${exportProgress.outputFolderName.ifBlank { "in progress" }}. View in Recent exports.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (isOwnedRunRunning) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .testTag("review_running_card")
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = exportProgress.currentChapterTitle.ifBlank { "Exporting MP3 chapters..." },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                if (exportProgress.isPaused) append("Paused · ")
                                append("Chapter ${exportProgress.currentChapterNumber} of ${exportProgress.totalChapters} (${exportProgress.currentChapterProgressPercent}%)")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { exportProgress.currentChapterProgressPercent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { exportProgress.batchProgressPercent / 100f },
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OutlinedButton(
                                onClick = onBack,
                                modifier = Modifier.testTag("review_leave_running_button")
                            ) {
                                Text("Leave export running")
                            }
                            TextButton(
                                onClick = {
                                    if (exportProgress.isPaused) AudioExportService.resumeExport(context)
                                    else AudioExportService.pauseExport(context)
                                },
                                modifier = Modifier.testTag("review_pause_export_button")
                            ) {
                                Text(if (exportProgress.isPaused) "Resume" else "Pause")
                            }
                            TextButton(
                                onClick = { AudioExportService.cancelExport(context) },
                                modifier = Modifier.testTag("review_cancel_export_button")
                            ) {
                                Text("Cancel")
                            }
                        }
                    }
                }
            } else if (showOwnedTerminalCard && exportProgress.isCompleted) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .testTag("review_completed_card")
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = ownedTerminalLedger?.headline?.takeIf { it.isNotBlank() }
                                ?: "Saved $ownedSavedCount MP3 chapter(s) to ${exportProgress.outputFolderName}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        if (ownedTerminalLedger != null &&
                            (ownedTerminalLedger.skippedChapters.isNotEmpty() || ownedTerminalLedger.priorSucceededCount > 0)
                        ) {
                            Spacer(Modifier.height(6.dp))
                            ExportLedgerDetailsPanel(
                                ledger = ownedTerminalLedger,
                                isBusy = draft.isSubmitting || isOtherRunRunning,
                                onRetryMode = { mode -> retryCoordinator.requestRetry(ownedTerminalLedger, mode) },
                                showHeadline = false
                            )
                        }
                        if (openFolderError != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = openFolderError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (!ownedOutputTargetUri.isNullOrBlank()) {
                                TextButton(
                                    onClick = { openOwnedOutputFolder() },
                                    modifier = Modifier.testTag("review_open_output_folder_button")
                                ) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isOwnedRootOnly) "Browse export location" else "Open output folder")
                                }
                            }
                            if (exportProgress.savedArtifactUris.isNotEmpty()) {
                                TextButton(onClick = { showSavedFilesDialog = true }) {
                                    Text("Saved files (${exportProgress.savedArtifactUris.size})")
                                }
                            }
                            TextButton(
                                onClick = {
                                    ownedTerminalRunId?.let { draftViewModel.dismissTerminalRun(it) }
                                    openFolderError = null
                                    draftViewModel.resetForCreateAnother(loadChaptersAction)
                                }
                            ) {
                                Text("Create another")
                            }
                            Button(
                                onClick = onBack,
                                modifier = Modifier.testTag("review_done_button")
                            ) {
                                Text("Done")
                            }
                        }
                    }
                }
            } else if (showOwnedTerminalCard && (exportProgress.isCancelled || exportProgress.errorMessage != null)) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (exportProgress.isCancelled) {
                            MaterialTheme.colorScheme.surfaceVariant
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .testTag("review_terminal_error_card")
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (ownedTerminalLedger != null) {
                            ExportLedgerDetailsPanel(
                                ledger = ownedTerminalLedger,
                                isBusy = draft.isSubmitting || isOtherRunRunning,
                                onRetryMode = { mode -> retryCoordinator.requestRetry(ownedTerminalLedger, mode) },
                                showHeadline = true
                            )
                        } else {
                            Text(
                                text = if (exportProgress.isCancelled) {
                                    buildString {
                                        append("Export cancelled")
                                        if (ownedSavedCount > 0) append(" · $ownedSavedCount file(s) saved before cancellation")
                                    }
                                } else {
                                    exportProgress.errorMessage.orEmpty()
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (exportProgress.isCancelled) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                }
                            )
                        }
                        if (openFolderError != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = openFolderError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (!ownedOutputTargetUri.isNullOrBlank()) {
                                TextButton(
                                    onClick = { openOwnedOutputFolder() },
                                    modifier = Modifier.testTag("review_open_output_folder_button")
                                ) {
                                    Text(if (isOwnedRootOnly) "Browse export location" else "Open output folder")
                                }
                            }
                            if (exportProgress.savedArtifactUris.isNotEmpty()) {
                                TextButton(onClick = { showSavedFilesDialog = true }) {
                                    Text("Saved files (${exportProgress.savedArtifactUris.size})")
                                }
                            }
                            if (ownedTerminalLedger == null && isOwnedRun && draftViewModel.hasRetryableSubmission()) {
                                TextButton(
                                    onClick = {
                                        draftViewModel.retryLastSubmittedExport { config ->
                                            AudioExportService.startExport(context, config)
                                        }
                                    },
                                    enabled = !draft.isSubmitting && !isOtherRunRunning
                                ) {
                                    Text("Retry from start")
                                }
                            }
                            TextButton(onClick = { ownedTerminalRunId?.let { draftViewModel.dismissTerminalRun(it) } }) {
                                Text("Dismiss")
                            }
                            OutlinedButton(
                                onClick = onBack,
                                modifier = Modifier.testTag("review_done_button")
                            ) {
                                Text("Done")
                            }
                        }
                    }
                }
            } else if (showPreviousDestinationTerminalCard) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .testTag("review_previous_run_card")
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        val statusText = when {
                            exportProgress.isCompleted -> "completed ($ownedSavedCount MP3)"
                            exportProgress.isCancelled -> "cancelled"
                            else -> "failed"
                        }
                        Text(
                            text = "Previous export $statusText in $ownedOutputTargetLabel — current draft targets ${selectedFolderName.ifBlank { "another folder" }}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (openFolderError != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = openFolderError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (!ownedOutputTargetUri.isNullOrBlank()) {
                                TextButton(
                                    onClick = { openOwnedOutputFolder() },
                                    modifier = Modifier.testTag("review_open_previous_folder_button")
                                ) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Open $ownedOutputTargetLabel")
                                }
                            }
                            if (ownedTerminalLedger != null && ownedRetryMode != null &&
                                (exportProgress.isCancelled || exportProgress.errorMessage != null)) {
                                TextButton(
                                    onClick = { retryCoordinator.requestRetry(ownedTerminalLedger, ownedRetryMode) },
                                    enabled = !draft.isSubmitting && !isOtherRunRunning
                                ) {
                                    Text("Retry in $ownedOutputTargetLabel")
                                }
                            }
                            TextButton(onClick = { ownedTerminalRunId?.let { draftViewModel.dismissTerminalRun(it) } }) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            } else if (persistedRecoverableLedger != null) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .testTag("review_persisted_incomplete_card")
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        ExportLedgerDetailsPanel(
                            ledger = persistedRecoverableLedger,
                            isBusy = draft.isSubmitting || isOtherRunRunning,
                            onRetryMode = { mode -> retryCoordinator.requestRetry(persistedRecoverableLedger, mode) },
                            showHeadline = true
                        )
                        TextButton(onClick = { draftViewModel.dismissTerminalRun(persistedRecoverableLedger.runId) }) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }
    }

    // Step 2 of 4 — Choose a voice (8.12). Engine, language and voice open the app's own
    // picker sheet, so the heading is true; speed and pitch are edited inline.
    if (step == 2) {
        WizardStep(
            step = 2,
            title = "Choose a voice",
            onBack = { draftViewModel.setStep(1) },
            onReplayTour = { exportTourReplay++ },
            footer = {
                Button(
                    shape = MaterialTheme.shapes.small,
                    onClick = { draftViewModel.setStep(3) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .tourTarget(tourRegistry, "create_next")
                        .testTag("create_next")
                ) {
                    Text("Next: Output & details")
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .tourTarget(tourRegistry, "create_voice_controls")
            ) {
                WizardSectionTitle("Narrator")
                ReviewRow("Engine", liveVoiceLabels.engineLabel)
                ReviewRow("Language", liveVoiceLabels.languageLabel)
                ReviewRow("Voice", liveVoiceLabels.voiceLabel)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showVoicePicker = true },
                    // Lock narration choice while an export is writing audio.
                    enabled = !exportProgress.isRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_change_voice")
                ) {
                    Text("Change engine, language or voice")
                }

                Spacer(Modifier.height(12.dp))
                WizardSectionTitle("Voice delivery")
                Text(
                    text = "Speed · " + String.format(Locale.US, "%.2f", ttsState.speechRate) + "×",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = ttsState.speechRate.coerceIn(0.5f, 3f),
                    onValueChange = { rate ->
                        TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_RATE) {
                            putExtra(TtsPlaybackService.EXTRA_FLOAT, rate)
                        }
                    },
                    valueRange = 0.5f..3f,
                    modifier = Modifier.testTag("create_speed_slider")
                )

                Text(
                    text = "Pitch · " + String.format(Locale.US, "%.2f", ttsState.pitch),
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = ttsState.pitch.coerceIn(0.5f, 2f),
                    onValueChange = { pitch ->
                        TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_PITCH) {
                            putExtra(TtsPlaybackService.EXTRA_FLOAT, pitch)
                        }
                    },
                    valueRange = 0.5f..2f,
                    modifier = Modifier.testTag("create_pitch_slider")
                )
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    previewTriggeredCount++
                    draftViewModel.prepareAndSpeakPreview(
                        sentenceLoader = { chapter ->
                            if (chapter.plainTextOverride != null) {
                                EpubParser.parsePlainTextToChapter(
                                    chapter.exportTitle,
                                    chapter.plainTextOverride
                                ).sentences.map { it.text }
                            } else {
                                val summary = EpubChapterSummary(
                                    index = chapter.index,
                                    title = chapter.originalTitle,
                                    href = chapter.href,
                                    hrefs = chapter.hrefs
                                )
                                val loaded = EpubParser.loadChapterContent(
                                    context = app,
                                    fileKey = fileKey,
                                    isDirectPath = isDirectPath,
                                    chapterIndex = chapter.index,
                                    chapterHref = chapter.href,
                                    chapterTitle = chapter.originalTitle,
                                    continuationHrefs = summary.continuationHrefs
                                )
                                loaded.sentences.map { it.text }
                            }
                        },
                        onSpeakSample = { sample ->
                            TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TEST_SPEAK) {
                                putExtra(TtsPlaybackService.EXTRA_TEXT, sample)
                            }
                        }
                    )
                },
                enabled = selectedCount > 0 && !previewState.isLoading && !isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .tourTarget(tourRegistry, "create_voice_preview")
                    .testTag("create_voice_preview")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (previewState.isLoading) "Loading preview…" else "Preview first selected chapter")
            }
            if (previewState.errorMessage != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = previewState.errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("create_voice_preview_error")
                )
            } else if (previewState.previewText != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = buildString {
                        append("Previewing \"${previewState.previewChapterTitle.orEmpty()}\": ")
                        append(previewState.previewText.orEmpty())
                        if (previewState.wasTruncated) append(" (shortened for preview)")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("create_voice_preview_text")
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Previews the first selected chapter using the base narrator voice, speed, and pitch above (not character voices). Starting a preview pauses active read aloud.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // The same picker the reader uses, so there is one implementation of engine,
    // language and voice selection.
    if (showVoicePicker) {
        com.example.ui.components.TtsControlsModalSheet(
            ttsState = ttsState,
            onDismiss = {
                showVoicePicker = false
                voicePickerCompletedCount++
            },
            voiceOnly = true
        )
    }

    // Step 3 of 4 — Output & details: the old Output sheet as a full step.
    if (step == 3) {
        WizardStep(
            step = 3,
            title = "Output & details",
            onBack = { draftViewModel.setStep(2) },
            onReplayTour = { exportTourReplay++ },
            footer = {
                Button(
                    shape = MaterialTheme.shapes.small,
                    onClick = { draftViewModel.setStep(4) },
                    enabled = draft.canProceedFromOutput,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .tourTarget(tourRegistry, "export_next_review_button")
                        .testTag("export_next_review_button")
                ) {
                    Text("Next: Review")
                }
                if (!draft.canProceedFromOutput) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = when {
                            selectedCount == 0 -> "Select at least one chapter to continue."
                            draft.needsReconciliation -> draft.reconciliationMessage
                                ?: "Confirm your chapter selection to continue."
                            selectedFolderUri.isBlank() -> "Choose a folder to save into."
                            draft.isCopyingCover -> "Wait for the chosen cover image to finish loading."
                            draft.customCoverError != null -> draft.customCoverError.orEmpty()
                            else -> "Choose a valid cover image or switch to the book's cover."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        ) {
            if (ttsState.isPlaying || ttsState.isActive) {
                Spacer(Modifier.height(10.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("export_tts_active_warning_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = "Live TTS is ${if (ttsState.isPlaying) "playing" else "active"}. Exporting audio uses the same TTS engine — avoid running TTS playback while exporting so exported audio isn't degraded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .tourTarget(tourRegistry, "export_folder_picker")
            ) {
                if (revokedFolderWarning != null) {
                    Text(
                        text = revokedFolderWarning.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .testTag("export_revoked_folder_warning")
                    )
                }
                // 1-Tap Previously Saved Folders
                if (savedFolders.isNotEmpty()) {
                    Text(
                        text = "Saved folders",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(6.dp))
                    savedFolders.forEach { folder: SavedExportFolder ->
                        LexiChoiceRow(
                            title = folder.displayName,
                            selected = selectedFolderUri == folder.uri,
                            enabled = !isOwnedRunRunning,
                            icon = Icons.Default.FolderOpen,
                            onClick = {
                                revokedFolderWarning = null
                                draftViewModel.setFolder(folder.uri, folder.displayName)
                                folderPickCount++
                            },
                            modifier = Modifier.padding(vertical = 3.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }

                OutlinedButton(
                    onClick = { openFolderLauncher.launch(null) },
                    enabled = !isOwnedRunRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pick_new_export_folder_button")
                ) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (selectedFolderName.isBlank()) "Choose Output Folder (SAF)"
                        else "Change Folder ($selectedFolderName)"
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(14.dp))

            // MP3 chapter export options (M4B creation retired in F01).
            if (fileKey.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tourTarget(tourRegistry, "export_read_along_sync")
                        .testTag("export_read_along_sync_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Read-along sync",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Saves a sync map for sentence highlighting during read-along.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LexiSelectionSwitch(
                        checked = syncWithEpub,
                        onCheckedChange = { draftViewModel.setSyncWithEpub(it) },
                        modifier = Modifier.testTag("export_read_along_sync_switch")
                    )
                }
                Spacer(Modifier.height(12.dp))
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .tourTarget(tourRegistry, "export_audiobook_details")
            ) {
            WizardSectionTitle("Audiobook details")
            Text(
                text = "Written into each MP3's tags.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))

            // Cover art preview + PickVisualMedia selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val coverModel: Any? = when (draft.coverMode) {
                    ExportCoverMode.NONE -> null
                    ExportCoverMode.CUSTOM_IMAGE -> customCoverUri?.let { Uri.parse(it) }
                    ExportCoverMode.BOOK_COVER -> coverPath?.let { File(it).takeIf { f -> f.exists() } }
                }
                if (coverModel != null) {
                    AsyncImage(
                        model = coverModel,
                        contentDescription = "Audiobook Cover Preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 56.dp, height = 78.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Use a cover image", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 8.dp))
                        LexiSelectionSwitch(
                            checked = includeCoverArt,
                            onCheckedChange = { draftViewModel.setIncludeCover(it) }
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                pickCoverLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.testTag("pick_m4b_cover_button")
                        ) {
                            Text(
                                if (draft.coverMode == ExportCoverMode.CUSTOM_IMAGE) "Change Cover" else "Choose Image"
                            )
                        }
                        if (draft.coverMode == ExportCoverMode.CUSTOM_IMAGE) {
                            TextButton(onClick = { draftViewModel.useBookCover() }) {
                                Text("Use the book's cover")
                            }
                        }
                    }
                    if (draft.coverMode == ExportCoverMode.CUSTOM_IMAGE && draft.isCopyingCover) {
                        Text(
                            text = "Saving chosen image for export...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (draft.coverMode == ExportCoverMode.CUSTOM_IMAGE && draft.customCoverError != null) {
                        Text(
                            text = draft.customCoverError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("export_cover_error_text")
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = metaTitle,
                onValueChange = { draftViewModel.setMetaTitle(it) },
                label = { Text("Audiobook Title") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = metaAuthor,
                    onValueChange = { draftViewModel.setMetaAuthor(it) },
                    label = { Text("Author") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = metaNarrator,
                    onValueChange = { draftViewModel.setMetaNarrator(it) },
                    label = { Text("Narrator") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = metaAlbum,
                onValueChange = { draftViewModel.setMetaAlbum(it) },
                label = { Text("Series") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = metaYear,
                    onValueChange = { draftViewModel.setMetaYear(it) },
                    label = { Text("Year") },
                    singleLine = true,
                    modifier = Modifier.weight(0.4f)
                )
                OutlinedTextField(
                    value = metaGenre,
                    onValueChange = { draftViewModel.setMetaGenre(it) },
                    label = { Text("Genre") },
                    singleLine = true,
                    modifier = Modifier.weight(0.6f)
                )
            }
            Spacer(Modifier.height(10.dp))
            TextButton(
                onClick = {
                    revokedFolderWarning = null
                    draftViewModel.resetOutputOptionsToDefaults()
                    scope.launch { prefsRepo.resetAudioExportOptions() }
                },
                enabled = !isOwnedRunRunning,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("export_reset_defaults_button")
            ) {
                Text("Reset output options to defaults")
            }
            }
        }
    }

    if (showSavedFilesDialog && exportProgress.savedArtifactUris.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showSavedFilesDialog = false },
            title = { Text("Saved MP3 files (${exportProgress.savedArtifactUris.size})") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    exportProgress.savedArtifactUris.forEachIndexed { idx, uriStr ->
                        val label = runCatching {
                            DocumentFile.fromSingleUri(context, Uri.parse(uriStr))?.name
                        }.getOrNull() ?: Uri.parse(uriStr).lastPathSegment?.substringAfterLast('/') ?: "Chapter ${idx + 1}.mp3"
                        TextButton(
                            onClick = {
                                val res = ExportDestinationOpener.openSingleFile(
                                    context = context,
                                    fileUriString = uriStr,
                                    mimeType = "audio/mpeg"
                                )
                                openFolderError = when (res) {
                                    is OpenDestinationResult.Opened -> null
                                    is OpenDestinationResult.Failed -> res.message
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSavedFilesDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    val tourStep = ExportAudioTourDriver.stepModel(tourPhase, currentTourSnapshot)
    FeatureTourSpotlightOverlay(
        tourId = FeatureTourId.EXPORT_AUDIO,
        visible = tourActivation.isActive && !showVoicePicker && !showSavedFilesDialog && editingChapterPos < 0,
        step = tourStep,
        registry = tourRegistry,
        onNextStep = {
            tourPhase = ExportAudioTourDriver.nextPhase(tourPhase, currentTourSnapshot)
        },
        onBackStep = {
            val (prevPhase, targetWizardStep) = ExportAudioTourDriver.backPhase(tourPhase, currentTourSnapshot)
            tourPhase = prevPhase
            if (targetWizardStep != null) {
                draftViewModel.setStep(targetWizardStep)
            }
        },
        onSkip = { tourActivation.completeAndDismiss() },
        onContinueWithSettings = { tourActivation.completeAndDismiss() },
        onStartOver = {
            val defaultFolder = savedFolders.firstOrNull()
            draftViewModel.resetDraftForTourStartOver(
                defaultFolderUri = defaultFolder?.uri.orEmpty(),
                defaultFolderName = defaultFolder?.displayName.orEmpty()
            )
            tourPhase = ExportAudioTourPhase.CHAPTER_SELECTORS
        }
    )
    }
}

/** Fixed step heading and progress track, shared by all four pages. */
@Composable
private fun WizardHeader(
    step: Int,
    title: String,
    onBack: () -> Unit,
    sourceTitle: String? = null,
    backTag: String = "create_back",
    onReplayTour: (() -> Unit)? = null
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().statusBarsPadding().testTag(if (step == 1) "chapter_step_header" else "create_step_header")) {
            Row(
                Modifier.fillMaxWidth().padding(end = 8.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag(backTag)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Step $step of 4",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (sourceTitle != null) Text(
                        sourceTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onReplayTour != null) {
                    FeatureTourReplayButton(
                        tourId = FeatureTourId.EXPORT_AUDIO,
                        onClick = onReplayTour
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                repeat(4) { index ->
                    Box(
                        Modifier.weight(1f).height(4.dp).clip(MaterialTheme.shapes.extraSmall)
                            .background(if (index < step) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant)
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun WizardStep(
    step: Int,
    title: String,
    onBack: () -> Unit,
    onReplayTour: (() -> Unit)? = null,
    footer: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { WizardHeader(step, title, onBack, onReplayTour = onReplayTour) },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.navigationBarsPadding()) {
                    HorizontalDivider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), content = footer)
                }
            }
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            content = content
        )
    }
}

@Composable
private fun WizardSectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(6.dp))
}

/** One read-only label/value pair on the review step. */
@Composable
private fun ReviewRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.36f).padding(end = 8.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.64f)
        )
    }
}
