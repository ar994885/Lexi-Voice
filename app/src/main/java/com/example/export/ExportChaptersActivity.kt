package com.example.export

import com.example.data.prefs.AppUiDensity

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.compose.AsyncImage
import com.example.LexiVoiceApplication
import com.example.data.prefs.SavedExportFolder
import com.example.epub.EpubParser
import com.example.epub.allHrefs
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsStateHolder
import com.example.ui.components.ChapterTitleDialog
import com.example.ui.theme.LexiVoiceTheme
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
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

        setContent {
            val uiDensity by (application as LexiVoiceApplication).preferencesRepository.appUiDensity
                .collectAsStateWithLifecycle(initialValue = AppUiDensity.COMPACT)
            LexiVoiceTheme(uiDensity = uiDensity) {
                // This is a separate Activity, so nothing mounted in the main NavHost can
                // draw here — which used to make this the one screen with no way to pause
                // playback (Phase 11A, bug 3). It hosts the same popup component, reading
                // the same controller state, so there is still exactly one player.
                Box(modifier = Modifier.fillMaxSize()) {
                    ExportChaptersScreen(
                        sourceTitle = bookTitle,
                        sourceAuthor = bookAuthor,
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
    sourceTitle: String,
    sourceAuthor: String,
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

    val chapters = remember { mutableStateListOf<SelectableExportChapter>() }
    var isLoading by remember { mutableStateOf(true) }
    var rangeSelectMode by remember { mutableStateOf(false) }
    var rangeAnchorPos by remember { mutableIntStateOf(-1) }
    var selectionVersion by remember { mutableIntStateOf(0) }
    var editingChapterPos by remember { mutableIntStateOf(-1) }
    // The title the rename dialog opens with. The dialog owns the draft while it is
    // open, so nothing writes this during editing.
    var editChapterInitialTitle by remember { mutableStateOf("") }
    // S12 is a numbered workflow, so the state is the step, not a sheet flag.
    // 2 = chapters, 4 = output & details, 5 = review. 1 and 3 arrive in 5C.
    var step by rememberSaveable { mutableIntStateOf(1) }
    var showVoicePicker by remember { mutableStateOf(false) }

    // Advanced M4B Audiobook & Folder state
    var selectedFolderUri by rememberSaveable { mutableStateOf("") }
    var selectedFolderName by rememberSaveable { mutableStateOf("") }
    var combineM4b by rememberSaveable { mutableStateOf(false) }
    var keepMp3s by rememberSaveable { mutableStateOf(true) }
    var syncWithEpub by rememberSaveable { mutableStateOf(fileKey.isNotBlank()) }
    var metaTitle by rememberSaveable { mutableStateOf(sourceTitle) }
    var metaAuthor by rememberSaveable { mutableStateOf(sourceAuthor) }
    var metaAlbum by rememberSaveable { mutableStateOf(sourceTitle) }
    var metaNarrator by rememberSaveable { mutableStateOf("LexiVoice TTS") }
    var metaYear by rememberSaveable { mutableStateOf("2026") }
    var metaGenre by rememberSaveable { mutableStateOf("Audiobook") }
    var includeCoverArt by rememberSaveable { mutableStateOf(true) }
    var customCoverUri by remember { mutableStateOf<String?>(null) }

    val pickCoverLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            customCoverUri = uri.toString()
            includeCoverArt = true
        }
    }

    LaunchedEffect(savedFolders) {
        if (selectedFolderUri.isBlank() && savedFolders.isNotEmpty()) {
            selectedFolderUri = savedFolders.first().uri
            selectedFolderName = savedFolders.first().displayName
        }
    }

    LaunchedEffect(fileKey, scratchpadText) {
        isLoading = true
        val loaded = withContext(Dispatchers.IO) {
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
                val struct = EpubParser.parseBookStructure(context, fileKey, isDirectPath, sourceTitle)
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
        chapters.clear()
        chapters.addAll(loaded)
        selectionVersion++
        isLoading = false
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
            selectedFolderUri = uri.toString()
            selectedFolderName = displayName
            scope.launch {
                prefsRepo.addSavedExportFolder(uri.toString(), displayName)
            }
        }
    }

    val selectedCount = remember(selectionVersion, chapters.size) {
        chapters.count { it.isSelected }
    }
    val selectedMinutes = remember(selectionVersion, chapters.size) {
        chapters.filter { it.isSelected }.sumOf { it.estimatedMinutes }
    }

    val adapter = remember {
        ExportChapterAdapter(
            onTapChapter = { pos ->
                if (pos !in chapters.indices) return@ExportChapterAdapter
                if (rangeSelectMode) {
                    if (rangeAnchorPos !in chapters.indices) {
                        rangeAnchorPos = pos
                        chapters[pos] = chapters[pos].copy(isSelected = true)
                    } else {
                        val minIdx = minOf(rangeAnchorPos, pos)
                        val maxIdx = maxOf(rangeAnchorPos, pos)
                        for (i in minIdx..maxIdx) {
                            chapters[i] = chapters[i].copy(isSelected = true)
                        }
                        rangeAnchorPos = -1
                    }
                } else {
                    chapters[pos] = chapters[pos].copy(isSelected = !chapters[pos].isSelected)
                }
                selectionVersion++
            },
            onEditChapterName = { pos ->
                if (pos in chapters.indices) {
                    editingChapterPos = pos
                    editChapterInitialTitle = chapters[pos].exportTitle
                }
            }
        )
    }


    fun launchExportNow() {
        val chosen = chapters.filter { it.isSelected }
        if (chosen.isEmpty() || selectedFolderUri.isBlank()) return
        val config = ExportBatchConfig(
            sourceTitle = sourceTitle,
            bookFileKey = fileKey,
            isDirectPath = isDirectPath,
            coverPath = coverPath,
            outputTreeUri = selectedFolderUri,
            outputFolderName = selectedFolderName.ifBlank { "Export Folder" },
            chapters = chosen.map {
                ExportChapterRequest(
                    index = it.index,
                    originalTitle = it.originalTitle,
                    exportTitle = it.exportTitle,
                    href = it.href,
                    hrefs = it.hrefs,
                    wordCount = it.wordCount,
                    estimatedMinutes = it.estimatedMinutes,
                    plainTextOverride = it.plainTextOverride
                )
            },
            m4aMetadata = M4aMetadataConfig(
                enabled = combineM4b,
                keepMp3Files = keepMp3s,
                syncWithEpub = syncWithEpub,
                title = metaTitle,
                author = metaAuthor,
                album = metaAlbum,
                narrator = metaNarrator,
                year = metaYear,
                genre = metaGenre,
                includeCover = includeCoverArt,
                coverOverrideUri = customCoverUri
            ),
            enginePackage = ttsState.selectedEnginePackage,
            voiceName = ttsState.selectedVoiceName,
            localeTag = ttsState.selectedLocaleTag,
            speechRate = ttsState.speechRate,
            pitch = ttsState.pitch,
            // The same switch the reader uses, so one toggle governs both. Chapters with no
            // saved script export in the single voice above, exactly as before.
            multiVoiceEnabled = ttsState.multiVoiceEnabled
        )
        AudioExportService.startExport(context, config)
        step = 1
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.statusBarsPadding(),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("export_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "Create audiobook",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Step 1 of 4 · Choose chapters · $sourceTitle",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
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
                    if (exportProgress.isRunning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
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
                    } else {
                        if (exportProgress.isCompleted) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = buildString {
                                            append("Saved ${exportProgress.exportedFilesCount} file(s) to ${exportProgress.outputFolderName}")
                                            exportProgress.m4aCreatedName?.let { append(" • $it") }
                                        },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        } else if (exportProgress.errorMessage != null) {
                            Text(
                                text = exportProgress.errorMessage.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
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
                                onClick = { step = 2 },
                                enabled = selectedCount > 0 && !isLoading,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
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
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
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
                        OutlinedButton(
                            onClick = {
                                for (i in chapters.indices) chapters[i] = chapters[i].copy(isSelected = true)
                                selectionVersion++
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("select_all_chapters_button")
                        ) {
                            Icon(Icons.Default.SelectAll, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Select All", style = MaterialTheme.typography.labelLarge)
                        }

                        OutlinedButton(
                            onClick = {
                                for (i in chapters.indices) chapters[i] = chapters[i].copy(isSelected = false)
                                rangeAnchorPos = -1
                                selectionVersion++
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("deselect_all_chapters_button")
                        ) {
                            Icon(Icons.Default.Deselect, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Deselect All", style = MaterialTheme.typography.labelLarge)
                        }

                        FilterChip(
                            selected = rangeSelectMode,
                            onClick = {
                                rangeSelectMode = !rangeSelectMode
                                rangeAnchorPos = -1
                            },
                            label = { Text("Select a range") },
                            leadingIcon = {
                                Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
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
                                chapters.forEachIndexed { pos, chapter ->
                                    if (pos < 4 && chapter.isSelected) {
                                        chapters[pos] = chapter.copy(isSelected = false)
                                    }
                                }
                                selectionVersion++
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

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Parsing EPUB chapters...", style = MaterialTheme.typography.bodyLarge)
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
                                        val minIdx = minOf(startPos, endPos).coerceIn(0, chapters.lastIndex)
                                        val maxIdx = maxOf(startPos, endPos).coerceIn(0, chapters.lastIndex)
                                        for (i in minIdx..maxIdx) {
                                            if (chapters[i].isSelected != targetState) {
                                                chapters[i] = chapters[i].copy(isSelected = targetState)
                                            }
                                        }
                                        selectionVersion++
                                    },
                                    getCurrentSelectedState = { pos ->
                                        chapters.getOrNull(pos)?.isSelected ?: false
                                    }
                                )
                            )
                        }
                    },
                    update = { _ ->
                        adapter.submitChapters(chapters.toList())
                    }
                )
            }
        }
    }

    if (editingChapterPos in chapters.indices) {
        // Shared with Build from audio files (S14 step 2): both rename the same field,
        // so both use the same dialog. Wording, blank-title rule and Save/Cancel are
        // unchanged from the inline copy this replaced.
        ChapterTitleDialog(
            initialValue = editChapterInitialTitle,
            onDismiss = { editingChapterPos = -1 },
            onSave = { trimmed ->
                chapters[editingChapterPos] = chapters[editingChapterPos].copy(exportTitle = trimmed)
                selectionVersion++
            }
        )
    }

    // Step 4 of 4 — Review & create (8.12).
    if (step == 4) {
        val chosen = chapters.filter { it.isSelected }
        val minutes = chosen.sumOf { it.estimatedMinutes }
        // Three formats, three real sizes: keeping the MP3s alongside the M4B writes
        // both, so the estimate has to add them up.
        val perMinuteMb = when {
            combineM4b && keepMp3s -> 1.20
            combineM4b -> 0.48
            else -> 0.72
        }
        val sizeMb = minutes * perMinuteMb
        val sizeLabel = if (sizeMb >= 1024) {
            String.format(Locale.US, "%.1f GB", sizeMb / 1024)
        } else {
            String.format(Locale.US, "%.0f MB", sizeMb)
        }
        val formatLabel = if (combineM4b) {
            if (keepMp3s) "MP3 chapters + chaptered M4B" else "Chaptered M4B"
        } else {
            "MP3 chapters"
        }

        Surface(
            color = MaterialTheme.colorScheme.background,
            // These step screens are siblings of the Scaffold, not its content, so they
            // cover the app bar and start at y=0. The inset the bar would have paid is
            // paid here instead (8J, bug 2).
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                StepHeaderBar(
                    step = 4,
                    title = "Review & create",
                    onBack = { step = 3 },
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = "Review & create",
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(Modifier.height(12.dp))

                ReviewRow("Book", sourceTitle)
                ReviewRow(
                    "Chapters",
                    "${chosen.size} of ${chapters.size} selected · ~$minutes min"
                )
                ReviewRow("Format", formatLabel)
                ReviewRow("Save to", selectedFolderName.ifBlank { "Not chosen" })
                ReviewRow("Details", "$metaTitle · $metaAuthor · $metaNarrator")
                ReviewRow(
                    "Cover",
                    when {
                        !includeCoverArt -> "None"
                        customCoverUri != null -> "Chosen image"
                        else -> "The book's cover"
                    }
                )
                ReviewRow(
                    "Estimated size",
                    "~$sizeLabel · ${chosen.size} chapters · $minutes min"
                )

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
                                text = "Read aloud is playing. Exporting at the same time can degrade the audio.",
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

                Button(
                    onClick = { launchExportNow() },
                    enabled = chosen.isNotEmpty() && selectedFolderUri.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("start_batch_export_button")
                ) {
                    Text("Start export")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { step = 3 },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Back to edit")
                }
            }
        }
    }

    // Step 2 of 4 — Choose a voice (8.12). Engine, language and voice open the app's own
    // picker sheet, so the heading is true; speed and pitch are edited inline.
    if (step == 2) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            // These step screens are siblings of the Scaffold, not its content, so they
            // cover the app bar and start at y=0. The inset the bar would have paid is
            // paid here instead (8J, bug 2).
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                StepHeaderBar(
                    step = 2,
                    title = "Choose a voice",
                    onBack = { step = 1 },
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = "Choose a voice",
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(Modifier.height(12.dp))

                ReviewRow("Engine", ttsState.selectedEnginePackage.ifBlank { "System default" })
                ReviewRow("Language", ttsState.selectedLocaleTag.ifBlank { "Device default" })
                ReviewRow("Voice", ttsState.selectedVoiceName.ifBlank { "Default voice" })
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showVoicePicker = true },
                    // The sheet carries play/pause and a sleep timer as well as the
                    // pickers, so it stays closed while an export is writing audio.
                    enabled = !exportProgress.isRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_change_voice")
                ) {
                    Text("Change engine, language or voice")
                }

                Spacer(Modifier.height(12.dp))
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

                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        val sample = chapters.firstOrNull { it.isSelected }
                            ?.plainTextOverride
                            ?.take(400)
                            ?.takeIf { it.isNotBlank() }
                            ?: "This is a preview of the voice LexiVoice will use for your audiobook."
                        TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TEST_SPEAK) {
                            putExtra(TtsPlaybackService.EXTRA_TEXT, sample)
                        }
                    },
                    modifier = Modifier.testTag("create_voice_preview")
                ) {
                    Text("Preview")
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Export uses the same engine. Playing read aloud while exporting degrades the audio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = { step = 3 },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("create_next")
                ) {
                    Text("Next: Output & details")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { step = 1 },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Back to chapters")
                }
            }
        }
    }

    // The same picker the reader uses, so there is one implementation of engine,
    // language and voice selection.
    if (showVoicePicker) {
        com.example.ui.components.TtsControlsModalSheet(
            ttsState = ttsState,
            onDismiss = { showVoicePicker = false }
        )
    }

    // Step 3 of 4 — Output & details: the old Output sheet as a full step.
    if (step == 3) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            // These step screens are siblings of the Scaffold, not its content, so they
            // cover the app bar and start at y=0. The inset the bar would have paid is
            // paid here instead (8J, bug 2).
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                StepHeaderBar(
                    step = 3,
                    title = "Output & details",
                    onBack = { step = 2 },
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = "Output & details",
                    style = MaterialTheme.typography.titleLarge
                )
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

                // 1-Tap Previously Saved Folders
                if (savedFolders.isNotEmpty()) {
                    Text(
                        text = "Previously Saved Folders",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(6.dp))
                    savedFolders.forEach { folder: SavedExportFolder ->
                        val isChosen = selectedFolderUri == folder.uri
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isChosen) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                }
                            ),
                            border = if (isChosen) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clickable {
                                    selectedFolderUri = folder.uri
                                    selectedFolderName = folder.displayName
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = folder.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isChosen) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                OutlinedButton(
                    onClick = { openFolderLauncher.launch(null) },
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

                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(14.dp))

                // Advanced M4B Audiobook Section
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Default.LibraryMusic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "One M4B file with chapters",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Builds AAC .m4b with exact chapter timestamps ($selectedCount ch) & synced text highlight",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = combineM4b,
                        onCheckedChange = { combineM4b = it },
                        modifier = Modifier.testTag("toggle_combine_m4b")
                    )
                }

                if (fileKey.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Keep text and audio in step",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Stores sync_map.json in <Book Title>/ so MP3 folders & M4B highlight sentences",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = syncWithEpub, onCheckedChange = { syncWithEpub = it })
                    }
                }

                if (combineM4b) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Also keep the MP3 files",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Switch(checked = keepMp3s, onCheckedChange = { keepMp3s = it })
                    }
                }

                // F8a: details and cover are part of every export, not only M4B. The
                // service already honours coverOverrideUri for MP3 (APIC frame), so this
                // is a layout change only.
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Audiobook Details & Cover Art",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Text(
                    text = if (combineM4b) {
                        "Written into the M4B and into each MP3's tags."
                    } else {
                        "Written into each MP3's tags."
                    },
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
                        val coverModel: Any? = when {
                            !includeCoverArt -> null
                            customCoverUri != null -> Uri.parse(customCoverUri)
                            coverPath != null -> File(coverPath).takeIf { it.exists() }
                            else -> null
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
                                Text("Use a cover image", style = MaterialTheme.typography.bodyMedium)
                                Switch(checked = includeCoverArt, onCheckedChange = { includeCoverArt = it })
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        pickCoverLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    modifier = Modifier.testTag("pick_m4b_cover_button")
                                ) {
                                    Text(if (customCoverUri != null) "Change Cover" else "Choose Image")
                                }
                                if (customCoverUri != null) {
                                    TextButton(onClick = { customCoverUri = null }) {
                                        Text("Use the book's cover")
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = metaTitle,
                        onValueChange = { metaTitle = it },
                        label = { Text("Audiobook Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = metaAuthor,
                            onValueChange = { metaAuthor = it },
                            label = { Text("Author") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = metaNarrator,
                            onValueChange = { metaNarrator = it },
                            label = { Text("Narrator") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = metaAlbum,
                        onValueChange = { metaAlbum = it },
                        label = { Text("Series") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = metaYear,
                            onValueChange = { metaYear = it },
                            label = { Text("Year") },
                            singleLine = true,
                            modifier = Modifier.weight(0.4f)
                        )
                        OutlinedTextField(
                            value = metaGenre,
                            onValueChange = { metaGenre = it },
                            label = { Text("Genre") },
                            singleLine = true,
                            modifier = Modifier.weight(0.6f)
                        )
                    }

                Spacer(Modifier.height(18.dp))

                Button(
                    onClick = { step = 4 },
                    enabled = selectedFolderUri.isNotBlank() && selectedCount > 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("export_next_review_button")
                ) {
                    Text("Next: Review")
                }
                if (selectedFolderUri.isBlank() || selectedCount == 0) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (selectedCount == 0) {
                            "Select at least one chapter to continue."
                        } else {
                            "Choose a folder to save into."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                        }
        }
    }
}

/** "Step 3 of 4" with the step name and a back arrow to the previous step. */
@Composable
private fun StepHeaderBar(
    step: Int,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("create_step_header"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("create_back")) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back to the previous step"
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Step $step of 4",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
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
            modifier = Modifier.width(110.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}
