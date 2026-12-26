package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.example.LexiVoiceApplication
import com.example.audiobook.SyncAlignmentSerializer
import com.example.data.db.AudiobookEntity
import com.example.export.M4aMetadataConfig
import com.example.export.M4bBuilderDraftLogic
import com.example.export.M4bBuilderDraftViewModel
import com.example.export.M4bCompileChapterItem
import com.example.export.M4bCompileProgressState
import com.example.export.M4bCompileRequest
import com.example.export.M4bCompileService
import com.example.export.M4bCompileStateHolder
import com.example.export.M4bCoverMode
import com.example.export.M4bSourceKind
import com.example.ui.AudiobooksViewModel
import com.example.ui.components.ChapterTitleDialog
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiPrimaryButton
import com.example.ui.components.LexiScreenScaffold
import com.example.ui.components.LexiSecondaryButton
import com.example.ui.components.LexiSectionHeader
import com.example.ui.components.LexiStepHeader
import java.io.File
import com.example.util.sortedNaturallyBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * S14 — Build from audio files, section 8.14.
 *
 * Four steps in the same shape as S13: Add audio, Order, Details, Build. The compile
 * call is the one that already existed — this screen is the flow around it, so
 * [M4bCompileRequest] is constructed exactly as the dialog used to construct it.
 *
 * The status card is not tied to a step: a build started on step 4 keeps reporting
 * progress while the user walks back through the earlier steps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun M4bBuilderScreen(
    viewModel: AudiobooksViewModel,
    onBack: () -> Unit,
    onOpenPlayer: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val scope = rememberCoroutineScope()

    val audiobooks by viewModel.audiobooks.collectAsStateWithLifecycle()
    val compileState by M4bCompileStateHolder.state.collectAsStateWithLifecycle()
    val savedFolders by app.preferencesRepository.savedExportFolders.collectAsStateWithLifecycle(emptyList())

    // "Continue from an export" (S14). Derived from indexed folder audiobooks, in the
    // order observeAllAudiobooks already returns — played first, newest within each
    // group — so a folder cannot sit in a different position here than in Listen.
    // Music and system-sound folders are removed by AudiobookRepository's scan, so this
    // list and Listen cannot disagree about the same folder.
    val continueRows = remember(audiobooks) {
        audiobooks.filter { audiobook ->
            if (!audiobook.isFolderAudiobook) return@filter false
            // chapterCount is coerceAtLeast(1) everywhere, so count the real files.
            val files = SyncAlignmentSerializer.decodeChapterFiles(audiobook.chapterFilesJson)
            if (files.size <= 1) return@filter false
            !app.audiobookRepository.isFolderProvablyGone(audiobook.fileUri)
        }.take(3)
    }

    val mp3FolderBooks = remember(audiobooks) {
        audiobooks.filter { it.isFolderAudiobook }
    }

    // ---- Lifecycle-safe wizard draft (in-memory ViewModel; avoids oversized Bundles
    // and keeps sourceAudiobook identity, cover mode, and destination intact across rotation).
    val draftVm: M4bBuilderDraftViewModel = viewModel()
    draftVm.ensureCachePruned(context.cacheDir)
    val draft by draftVm.state.collectAsStateWithLifecycle()

    LaunchedEffect(draft.step, draft.sourceKind, draft.sourceAudiobookId, draft.destFolderUri, draft.coverMode) {
        if (draft.step >= 3 && draft.sourceKind != M4bSourceKind.NONE) {
            draftVm.revalidate(
                context = context,
                lookupAudiobookById = app.audiobookRepository::getAudiobookById
            )
        }
    }

    // Loads a picked source into the wizard. Preserves exact sourceKind so a deleted
    // linked audiobook blocks Build instead of silently falling through to raw semantics.
    fun applySeed(seed: CompileDialogSeed, sourceKind: M4bSourceKind, targetStep: Int) {
        val displayLabel = if (seed.targetFolderUri.isNotBlank()) {
            savedFolders.firstOrNull { it.uri == seed.targetFolderUri }?.displayName
                ?: if (sourceKind == M4bSourceKind.RAW_SAF_FOLDER) {
                    runCatching { DocumentFile.fromTreeUri(context, Uri.parse(seed.targetFolderUri))?.name }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Selected Folder"
                } else {
                    "Same Book Folder"
                }
        } else {
            ""
        }
        draftVm.applySeed(
            sourceKind = sourceKind,
            sourceAudiobook = seed.sourceAudiobook,
            chapters = seed.chapters,
            initialTitle = seed.initialTitle,
            initialAuthor = seed.initialAuthor,
            initialNarrator = seed.initialNarrator,
            initialYear = seed.initialYear,
            coverPath = seed.coverPath,
            targetFolderUri = seed.targetFolderUri,
            isDirectFolder = seed.isDirectFolder,
            needsFolderPick = seed.needsFolderPick,
            displayLabel = displayLabel,
            targetStep = targetStep
        )
    }

    val pickMp3FilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val items = withContext(Dispatchers.IO) {
                    uris.mapIndexed { idx, uri ->
                        runCatching {
                            context.contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        val doc = DocumentFile.fromSingleUri(context, uri)
                        val name = doc?.name ?: "Chapter_${idx + 1}.mp3"
                        val retriever = MediaMetadataRetriever()
                        var title = name.removeSuffix(".mp3").removeSuffix(".MP3")
                        var dur = 0L
                        runCatching {
                            retriever.setDataSource(context, uri)
                            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                                ?.takeIf { it.isNotBlank() } ?: title
                            dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull() ?: 0L
                        }
                        runCatching { retriever.release() }
                        M4bCompileChapterItem(
                            chapterIndex = idx,
                            title = title,
                            fileName = name,
                            uriString = uri.toString(),
                            isDirectPath = false,
                            durationMs = dur
                        )
                    }.sortedNaturallyBy { it.fileName }
                }
                val defaultTree = savedFolders.firstOrNull()?.uri.orEmpty()
                applySeed(
                    CompileDialogSeed(
                        sourceAudiobook = null,
                        initialTitle = items.firstOrNull()?.title?.substringBefore(" - ")?.ifBlank { "Custom Audiobook" }
                            ?: "Custom Audiobook",
                        initialAuthor = "Unknown Author",
                        initialNarrator = "Audiobook",
                        initialYear = "2026",
                        coverPath = null,
                        targetFolderUri = defaultTree,
                        isDirectFolder = false,
                        needsFolderPick = defaultTree.isBlank(),
                        chapters = items
                    ),
                    targetStep = 2,
                    sourceKind = M4bSourceKind.RAW_PICKED_FILES
                )
            }
        }
    }

    val pickMp3FolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            scope.launch {
                val seed = withContext(Dispatchers.IO) {
                    buildSeedFromSafTree(context, treeUri)
                }
                if (seed != null && seed.chapters.isNotEmpty()) {
                    applySeed(seed, sourceKind = M4bSourceKind.RAW_SAF_FOLDER, targetStep = 2)
                }
            }
        }
    }

    val pickCoverLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val displayName = queryBuilderDisplayName(context, uri)
            draftVm.importCustomCover(context, uri, displayName)
        }
    }

    val pickOutputFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val label = DocumentFile.fromTreeUri(context, uri)?.name ?: "Selected Folder"
            draftVm.setOutputFolder(uri.toString(), isDirect = false, displayLabel = label)
        }
    }

    val selectedCount = draft.selectedCount
    val customCoverFile = draft.customCoverTempPath
        ?.let { File(it) }
        ?.takeIf { draft.coverMode == M4bCoverMode.CUSTOM && it.isFile }
    val coverModel: Any? = when (draft.coverMode) {
        M4bCoverMode.NONE -> null
        M4bCoverMode.CUSTOM -> customCoverFile
        M4bCoverMode.ORIGINAL -> draft.sourceCoverPath?.let { File(it).takeIf { f -> f.isFile } }
    }
    val eligibility = remember(draft, compileState.isRunning) {
        M4bBuilderDraftLogic.validateSubmitEligibility(draft, compileState.isRunning)
    }
    val canBuild = eligibility.canBuild

    LexiScreenScaffold(
        title = "Build from audio files",
        // One arrow, in the step header: it walks back a step and, from step 1, leaves the
        // flow. Two arrows a line apart did the same job twice (8J, bug 7).
        onBack = null,
        modifier = modifier.testTag("studio_build_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // What the scaffold paid is consumed here, so the step header's own inset
                // resolves to zero beneath the app bar instead of stacking a second gap
                // (9.1, bug 1).
                .consumeWindowInsets(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            LexiStepHeader(
                step = draft.step,
                totalSteps = 4,
                testTag = "builder_step_header",
                title = when (draft.step) {
                    1 -> "Add audio"
                    2 -> "Order"
                    3 -> "Details"
                    else -> "Build"
                },
                onBack = { if (draft.step > 1) draftVm.setStep(draft.step - 1) else onBack() }
            )

            Spacer(Modifier.height(8.dp))

            // Ungated: a running build reports here whichever step is showing.
            if (compileState.isRunning || compileState.isCompleted ||
                compileState.isCancelled || compileState.errorMessage != null
            ) {
                M4bCompileStatusCard(
                    state = compileState,
                    onOpenPlayer = onOpenPlayer,
                    onCancel = { M4bCompileService.cancelCompile(context) }
                )
                Spacer(Modifier.height(12.dp))
            }

            when (draft.step) {
                1 -> {
                    if (draft.chapters.isNotEmpty()) {
                        LexiCard(modifier = Modifier.testTag("builder_added_summary")) {
                            Text(
                                text = "${draft.chapters.size} audio file(s) ready",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = draft.sourceIdentityLabel + " · Next you can reorder them and choose what the audiobook is called.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    LexiCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Build,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Add audio files", style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Pick chapter files or a whole folder. LexiVoice merges them into one chaptered .m4b with cover art and chapter markers.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { pickMp3FolderLauncher.launch(null) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("builder_pick_mp3_folder_button")
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pick Folder")
                            }
                            OutlinedButton(
                                onClick = { pickMp3FilesLauncher.launch(arrayOf("audio/mpeg", "audio/*")) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("builder_pick_mp3_files_button")
                            ) {
                                Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pick MP3s")
                            }
                        }
                    }

                    if (continueRows.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        LexiSectionHeader(
                            title = "Continue from an export",
                            modifier = Modifier.testTag("continue_section_header")
                        )
                        Spacer(Modifier.height(8.dp))
                        continueRows.forEach { audiobook ->
                            val fileCount = remember(audiobook.chapterFilesJson) {
                                SyncAlignmentSerializer.decodeChapterFiles(audiobook.chapterFilesJson).size
                            }
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("continue_row_${audiobook.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = audiobook.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "$fileCount chapters · " + if (audiobook.sourceEpubKey != null) {
                                                "Continue from an export"
                                            } else {
                                                "Continue building"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            applySeed(
                                                seed = seedFromAudiobookEntity(audiobook),
                                                sourceKind = M4bSourceKind.LINKED_AUDIOBOOK,
                                                targetStep = 2
                                            )
                                        },
                                        modifier = Modifier.testTag("continue_build_${audiobook.id}")
                                    ) {
                                        Text("Build")
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    LexiSectionHeader(
                        title = "Exported MP3 book folders (${mp3FolderBooks.size})",
                        modifier = Modifier.testTag("builder_folder_list_header")
                    )
                    Spacer(Modifier.height(8.dp))
                    if (mp3FolderBooks.isEmpty()) {
                        LexiCard {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Default.LibraryMusic,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(36.dp)
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "No multi-chapter MP3 folders indexed yet. Export chapters from any EPUB or pick an MP3 folder above.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        mp3FolderBooks.forEach { book ->
                            Card(
                                onClick = {
                                    applySeed(
                                        seed = seedFromAudiobookEntity(book),
                                        sourceKind = M4bSourceKind.LINKED_AUDIOBOOK,
                                        targetStep = 2
                                    )
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("builder_folder_card_${book.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    BookCoverImage(
                                        coverPath = book.coverPath,
                                        title = book.title,
                                        modifier = Modifier
                                            .size(width = 52.dp, height = 72.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = book.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${book.author} • ${book.chapterCount} MP3 chapters • ${formatDuration(book.durationMs)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            applySeed(
                                                seed = seedFromAudiobookEntity(book),
                                                sourceKind = M4bSourceKind.LINKED_AUDIOBOOK,
                                                targetStep = 2
                                            )
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Text("Compile")
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    if (draft.chapters.isEmpty()) {
                        BuilderBlockedMessage(
                            text = "Add at least one audio file to continue.",
                            testTag = "builder_blocked_no_audio"
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    LexiPrimaryButton(
                        text = "Next: Order",
                        onClick = { draftVm.setStep(2) },
                        enabled = draft.chapters.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("builder_next_step")
                    )
                }

                2 -> {
                    BuilderLazyChaptersStep(
                        chapters = draft.chapters,
                        onToggle = draftVm::toggleChapter,
                        onMove = draftVm::moveChapter,
                        onRename = draftVm::renameChapter,
                        onSelectAll = { draftVm.setAllChaptersSelected(true) },
                        onSelectNone = { draftVm.setAllChaptersSelected(false) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("builder_chapters_list")
                    )
                    Spacer(Modifier.height(16.dp))
                    if (selectedCount == 0) {
                        BuilderBlockedMessage(
                            text = "Select at least one chapter to build.",
                            testTag = "builder_blocked_no_chapters"
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    LexiPrimaryButton(
                        text = "Next: Details",
                        onClick = { draftVm.setStep(3) },
                        enabled = selectedCount > 0,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("builder_next_step")
                    )
                }

                3 -> {
                    BuilderDetailsStep(
                        coverModel = coverModel,
                        includeCover = draft.includeCover,
                        onIncludeCoverChange = draftVm::setIncludeCover,
                        onChooseCover = {
                            pickCoverLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        bookTitle = draft.bookTitle,
                        onBookTitleChange = draftVm::updateTitle,
                        author = draft.author,
                        onAuthorChange = draftVm::updateAuthor,
                        year = draft.year,
                        onYearChange = draftVm::updateYear,
                        narrator = draft.narrator,
                        onNarratorChange = draftVm::updateNarrator,
                        deleteSourceMp3s = draft.deleteSourceMp3s,
                        onDeleteSourceMp3sChange = draftVm::setDeleteSourceMp3s,
                        showOutputFolder = draft.needsFolderPick || draft.destFolderUri.isBlank(),
                        offerOutputFolder = true,
                        outputLabel = draft.destDisplayLabel,
                        onPickOutputFolder = { pickOutputFolderLauncher.launch(null) },
                        customCoverError = draft.customCoverError,
                        isCopyingCover = draft.isCopyingCover,
                        hasCustomCover = draft.coverMode == M4bCoverMode.CUSTOM,
                        onClearCustomCover = draftVm::clearCustomCover,
                        deleteSourcesEnabled = eligibility.canDeleteSources,
                        deleteSourcesDisabledReason = if (!eligibility.canDeleteSources) {
                            "Source deletion is disabled until source and output folder are validated."
                        } else null,
                        destValidationError = draft.destValidationError,
                        modifier = Modifier.testTag("builder_details_step")
                    )
                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Build",
                        onClick = { draftVm.setStep(4) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("builder_next_step")
                    )
                }

                else -> {
                    if (draft.sourceValidationError != null) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("builder_source_error")
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "Source needs attention",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = draft.sourceValidationError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                TextButton(
                                    onClick = { draftVm.setStep(1) },
                                    modifier = Modifier.testTag("builder_reselect_source")
                                ) {
                                    Text("Re-select source")
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    LexiCard(modifier = Modifier.testTag("builder_build_summary")) {
                        Text(
                            text = "Ready to build",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(8.dp))
                        BuilderSummaryRow(
                            "Source",
                            draft.sourceIdentityLabel
                        )
                        BuilderSummaryRow("Title", draft.bookTitle.trim().ifBlank { "Audiobook" })
                        BuilderSummaryRow("Author", draft.author.trim().ifBlank { "Unknown Author" })
                        BuilderSummaryRow("Narrator", draft.narrator.trim().ifBlank { "LexiVoice" })
                        BuilderSummaryRow("Year", draft.year.trim().ifBlank { "Not set" })
                        BuilderSummaryRow("Chapters", "$selectedCount of ${draft.chapters.size}")
                        BuilderSummaryRow(
                            "Cover",
                            when (draft.coverMode) {
                                M4bCoverMode.NONE -> "None"
                                M4bCoverMode.CUSTOM -> draft.customCoverDisplayName ?: "Custom image"
                                M4bCoverMode.ORIGINAL -> if (coverModel != null) "Original cover" else "None (embedded if present)"
                            }
                        )
                        BuilderSummaryRow(
                            "Output folder",
                            draft.destDisplayLabel.ifBlank {
                                if (draft.destFolderUri.isBlank()) "Not chosen" else "Selected folder"
                            }
                        )
                        if (draft.deleteSourceMp3s && eligibility.canDeleteSources) {
                            BuilderSummaryRow("Source files", "Deleted after the .m4b is registered")
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    if (selectedCount == 0) {
                        BuilderBlockedMessage(
                            text = "Select at least one chapter to build.",
                            testTag = "builder_blocked_no_chapters"
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (draft.destFolderUri.isBlank() || draft.destValidationError != null) {
                        BuilderBlockedMessage(
                            text = draft.destValidationError ?: "Choose an output folder to build.",
                            testTag = if (draft.destValidationError != null) "builder_dest_error" else "builder_blocked_no_folder"
                        )
                        Spacer(Modifier.height(8.dp))
                        LexiSecondaryButton(
                            text = "Choose output folder",
                            onClick = { pickOutputFolderLauncher.launch(null) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("builder_choose_output_folder")
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (draft.customCoverError != null) {
                        BuilderBlockedMessage(
                            text = draft.customCoverError.orEmpty(),
                            testTag = "builder_cover_error"
                        )
                        Spacer(Modifier.height(8.dp))
                        LexiSecondaryButton(
                            text = "Keep original cover",
                            onClick = draftVm::clearCustomCover,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("builder_keep_original_cover")
                        )
                        Spacer(Modifier.height(8.dp))
                    }

                    LexiPrimaryButton(
                        text = when {
                            compileState.isRunning -> "Building…"
                            draft.isValidatingSource || draft.isValidatingDestination -> "Checking…"
                            else -> "Build M4B"
                        },
                        onClick = {
                            draftVm.revalidate(
                                context = context,
                                lookupAudiobookById = app.audiobookRepository::getAudiobookById
                            ) { verified ->
                                val request = M4bBuilderDraftLogic.assembleCompileRequest(
                                    state = verified,
                                    resolvedSource = verified.sourceAudiobook
                                ) ?: return@revalidate
                                if (verified.coverMode == M4bCoverMode.CUSTOM) {
                                    draftVm.markTempCoverSubmitted(verified.customCoverTempPath)
                                }
                                M4bCompileService.startCompile(context, request)
                            }
                        },
                        enabled = canBuild,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("builder_build_m4b_button")
                    )

                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "The source files are only removed if you explicitly checked that option and the .m4b finishes registering.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * The build card, shown above the step content on every step.
 *
 * While a build runs it carries Cancel: a 448-chapter merge is long, and until now the
 * only way out of a mis-started build was to force-stop the app. Cancelling keeps the
 * chapter selection, so step 4 is immediately ready to start again.
 */
@Composable
private fun M4bCompileStatusCard(
    state: M4bCompileProgressState,
    onOpenPlayer: (Long) -> Unit,
    onCancel: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            // A deliberate stop is not a failure: no red, no "Build Error".
            containerColor = when {
                state.isCancelled -> MaterialTheme.colorScheme.surfaceContainer
                state.errorMessage != null -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.primaryContainer
            }
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("m4b_compile_status_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = when {
                    state.isCancelled -> "Build cancelled"
                    state.isRunning -> "Building M4B Audiobook..."
                    state.isCompleted -> "M4B Ready: ${state.createdFileName}"
                    else -> "Build Error"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = state.errorMessage ?: state.statusText,
                style = MaterialTheme.typography.bodySmall
            )
            if (state.isCancelled) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { M4bCompileStateHolder.reset() },
                        modifier = Modifier.testTag("m4b_cancel_dismiss_button")
                    ) {
                        Text("Dismiss")
                    }
                }
            } else if (state.isRunning) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("m4b_cancel_build_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cancel build")
                }
            } else if (state.isCompleted && state.createdAudiobookId > 0L) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val id = state.createdAudiobookId
                            M4bCompileStateHolder.reset()
                            onOpenPlayer(id)
                        }
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Listen Now")
                    }
                    TextButton(onClick = { M4bCompileStateHolder.reset() }) {
                        Text("Dismiss")
                    }
                }
            }
        }
    }
}

/** One-line "name: value" row for the step 4 summary. */
@Composable
private fun BuilderSummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(110.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
    }
}

/** A gate the user cannot pass yet, with the reason. */
@Composable
private fun BuilderBlockedMessage(text: String, testTag: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag(testTag)
    )
}

/**
 * Chapter list: selection, order, rename and per-file duration.
 *
 * Takes the [SnapshotStateList] itself, not a `List`, so the dialog and the step screen
 * mutate one list and neither has to copy it back. Order changes go through [onMove],
 * selection through [onToggle], a rename through [onRename] — a move that lands out of
 * range is ignored by the caller, so the up button on the first row and the down button
 * on the last are inert.
 *
 * The rename dialog is owned here rather than by each caller, because both callers
 * (S14 step 2 and Listen's compile dialog) need the same pencil on the same row. The
 * dialog itself is [ChapterTitleDialog], shared with the chapter export wizard, so the
 * M4B TOC and the exported MP3 file names are renamed by one control.
 */
@Composable
internal fun BuilderChaptersStep(
    chapters: SnapshotStateList<M4bCompileChapterItem>,
    onToggle: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRename: (Int, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var editingIndex by remember { mutableIntStateOf(-1) }
    val selectedCount = chapters.count { it.isSelected }
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "Chapters ($selectedCount of ${chapters.size} selected)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(4.dp))
        chapters.forEachIndexed { idx, ch ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle(idx) }
                    .padding(vertical = 2.dp)
            ) {
                Checkbox(
                    checked = ch.isSelected,
                    onCheckedChange = { onToggle(idx) }
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ch.title,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (ch.durationMs > 0L) {
                        Text(
                            text = formatDuration(ch.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { editingIndex = idx },
                    modifier = Modifier.testTag("builder_chapter_rename_$idx")
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = "Rename chapter",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = { onMove(idx, idx - 1) },
                    enabled = idx > 0
                ) {
                    Icon(
                        Icons.Default.ArrowUpward,
                        contentDescription = "Move up",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = { onMove(idx, idx + 1) },
                    enabled = idx < chapters.lastIndex
                ) {
                    Icon(
                        Icons.Default.ArrowDownward,
                        contentDescription = "Move down",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }

    if (editingIndex in chapters.indices) {
        ChapterTitleDialog(
            initialValue = chapters[editingIndex].title,
            dialogTitle = "Rename chapter",
            onDismiss = { editingIndex = -1 },
            onSave = { title ->
                // Read the index before onDismiss clears it; ChapterTitleDialog saves
                // first and dismisses second.
                val idx = editingIndex
                if (idx in chapters.indices) onRename(idx, title)
            }
        )
    }
}

@Composable
private fun BuilderLazyChaptersStep(
    chapters: List<M4bCompileChapterItem>,
    onToggle: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRename: (Int, String) -> Unit,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingIndex by remember { mutableIntStateOf(-1) }
    val selectedCount = chapters.count { it.isSelected }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Chapters ($selectedCount of ${chapters.size} selected)",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onSelectAll, enabled = selectedCount < chapters.size) {
                Text("All")
            }
            TextButton(onClick = onSelectNone, enabled = selectedCount > 0) {
                Text("None")
            }
        }
        Spacer(Modifier.height(4.dp))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
        ) {
            itemsIndexed(
                items = chapters,
                key = { idx, item -> "${idx}_${item.uriString}" }
            ) { idx, ch ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggle(idx) }
                        .padding(vertical = 2.dp)
                ) {
                    Checkbox(
                        checked = ch.isSelected,
                        onCheckedChange = { onToggle(idx) }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ch.title,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (ch.durationMs > 0L) {
                            Text(
                                text = formatDuration(ch.durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = { editingIndex = idx },
                        modifier = Modifier.testTag("builder_chapter_rename_$idx")
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Rename chapter",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { onMove(idx, idx - 1) },
                        enabled = idx > 0
                    ) {
                        Icon(
                            Icons.Default.ArrowUpward,
                            contentDescription = "Move up",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { onMove(idx, idx + 1) },
                        enabled = idx < chapters.lastIndex
                    ) {
                        Icon(
                            Icons.Default.ArrowDownward,
                            contentDescription = "Move down",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }

    if (editingIndex in chapters.indices) {
        ChapterTitleDialog(
            initialValue = chapters[editingIndex].title,
            dialogTitle = "Rename chapter",
            onDismiss = { editingIndex = -1 },
            onSave = { title ->
                val idx = editingIndex
                if (idx in chapters.indices) onRename(idx, title)
            }
        )
    }
}

/** "Delete the source files after building" — one implementation for the dialog and step 3. */
@Composable
internal fun BuilderDeleteSourcesRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    disabledReason: String? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .testTag("delete_source_mp3_checkbox_row")
    ) {
        Checkbox(
            checked = checked && enabled,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
        Column {
            Text(
                text = "Delete the source files after building",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = disabledReason ?: "Frees storage once .m4b is registered",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Cover, title, author, year, narrator, output folder and (optionally) the delete-source
 * switch. State stays with the caller: the dialog seeds it from [CompileDialogSeed] once,
 * the step screen edits it across steps.
 *
 * [offerOutputFolder] shows the chosen folder with a Change action even when a folder is
 * already set. The dialog passes false, because it only ever offered the picker when it
 * had no folder to write into.
 */
@Composable
internal fun BuilderDetailsStep(
    coverModel: Any?,
    includeCover: Boolean,
    onIncludeCoverChange: (Boolean) -> Unit,
    onChooseCover: () -> Unit,
    bookTitle: String,
    onBookTitleChange: (String) -> Unit,
    author: String,
    onAuthorChange: (String) -> Unit,
    year: String,
    onYearChange: (String) -> Unit,
    narrator: String,
    onNarratorChange: (String) -> Unit,
    deleteSourceMp3s: Boolean,
    onDeleteSourceMp3sChange: (Boolean) -> Unit,
    showOutputFolder: Boolean,
    outputLabel: String,
    onPickOutputFolder: () -> Unit,
    modifier: Modifier = Modifier,
    offerOutputFolder: Boolean = false,
    includeDeleteSources: Boolean = true,
    customCoverError: String? = null,
    isCopyingCover: Boolean = false,
    hasCustomCover: Boolean = false,
    onClearCustomCover: (() -> Unit)? = null,
    deleteSourcesEnabled: Boolean = true,
    deleteSourcesDisabledReason: String? = null,
    destValidationError: String? = null
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (coverModel != null) {
                AsyncImage(
                    model = coverModel,
                    contentDescription = "Cover preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 48.dp, height = 66.dp)
                        .clip(RoundedCornerShape(6.dp))
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Include Cover", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = includeCover,
                        onCheckedChange = onIncludeCoverChange,
                        modifier = Modifier.testTag("builder_include_cover")
                    )
                }
                OutlinedButton(
                    onClick = onChooseCover,
                    enabled = !isCopyingCover,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("builder_choose_cover")
                ) {
                    Text(
                        text = if (isCopyingCover) "Loading Cover…" else if (hasCustomCover) "Change Cover Image" else "Choose Cover Image",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (hasCustomCover && onClearCustomCover != null) {
                    TextButton(
                        onClick = onClearCustomCover,
                        modifier = Modifier.testTag("builder_keep_original_cover")
                    ) {
                        Text("Keep Original Cover")
                    }
                }
                if (customCoverError != null) {
                    Text(
                        text = customCoverError,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("builder_cover_error")
                    )
                }
            }
        }

        OutlinedTextField(
            value = bookTitle,
            onValueChange = onBookTitleChange,
            label = { Text("Book Title") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("builder_title")
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = author,
                onValueChange = onAuthorChange,
                label = { Text("Author") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("builder_author")
            )
            OutlinedTextField(
                value = year,
                onValueChange = onYearChange,
                label = { Text("Year") },
                singleLine = true,
                modifier = Modifier
                    .weight(0.55f)
                    .testTag("builder_year")
            )
        }
        OutlinedTextField(
            value = narrator,
            onValueChange = onNarratorChange,
            label = { Text("Narrator") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("builder_narrator")
        )

        if (showOutputFolder) {
            OutlinedButton(
                onClick = onPickOutputFolder,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("builder_output_folder")
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (outputLabel.isBlank()) "Select Output Folder"
                    else "Output: $outputLabel"
                )
            }
        } else if (offerOutputFolder) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("builder_output_folder")
            ) {
                Text(
                    text = "Output: ${outputLabel.ifBlank { "Selected Folder" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onPickOutputFolder) {
                    Text("Change")
                }
            }
        }

        if (destValidationError != null) {
            Text(
                text = destValidationError,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("builder_dest_error")
            )
        }

        if (includeDeleteSources) {
            HorizontalDivider()
            BuilderDeleteSourcesRow(
                checked = deleteSourceMp3s,
                onCheckedChange = onDeleteSourceMp3sChange,
                enabled = deleteSourcesEnabled,
                disabledReason = deleteSourcesDisabledReason
            )
        }
    }
}

private fun queryBuilderDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.getOrNull()
}

/**
 * The one place a compile request is assembled.
 *
 * Both entry points call it: the step-4 button in this screen and the confirm button of
 * [CompileMp3sToM4bDialog], which Listen still opens from an audiobook card. They differ
 * only in where their values come from, so the request itself — the metadata defaults,
 * the keepMp3Files inversion, the album/title pairing — cannot drift between them.
 */
private fun buildCompileRequest(
    chapters: List<M4bCompileChapterItem>,
    title: String,
    author: String,
    narrator: String,
    year: String,
    includeCover: Boolean,
    coverOverrideUri: String?,
    coverPath: String?,
    deleteSourceMp3s: Boolean,
    sourceAudiobook: AudiobookEntity?,
    targetFolderUri: String,
    isDirectFolder: Boolean
): M4bCompileRequest = M4bCompileRequest(
    sourceAudiobook = sourceAudiobook,
    targetFolderUri = targetFolderUri,
    isDirectFolder = isDirectFolder,
    chapters = chapters,
    metadata = M4aMetadataConfig(
        enabled = true,
        keepMp3Files = !deleteSourceMp3s,
        syncWithEpub = true,
        title = title.trim().ifBlank { "Audiobook" },
        author = author.trim().ifBlank { "Unknown Author" },
        album = title.trim(),
        narrator = narrator.trim().ifBlank { "LexiVoice" },
        year = year.trim(),
        genre = "Audiobook",
        includeCover = includeCover,
        coverOverrideUri = coverOverrideUri
    ),
    coverPath = coverPath,
    deleteSourceMp3s = deleteSourceMp3s
)

data class CompileDialogSeed(
    val sourceAudiobook: AudiobookEntity?,
    val initialTitle: String,
    val initialAuthor: String,
    val initialNarrator: String,
    val initialYear: String,
    val coverPath: String?,
    val targetFolderUri: String,
    val isDirectFolder: Boolean,
    val needsFolderPick: Boolean,
    val chapters: List<M4bCompileChapterItem>
)

fun seedFromAudiobookEntity(entity: AudiobookEntity): CompileDialogSeed {
    val files = SyncAlignmentSerializer.decodeChapterFiles(entity.chapterFilesJson)
    val items = files.map { f ->
        M4bCompileChapterItem(
            chapterIndex = f.chapterIndex,
            title = f.title,
            fileName = f.fileName,
            uriString = f.fileUri,
            isDirectPath = f.isDirectPath,
            durationMs = f.durationMs,
            isSelected = true
        )
    }
    return CompileDialogSeed(
        sourceAudiobook = entity,
        initialTitle = entity.title,
        initialAuthor = entity.author,
        initialNarrator = entity.narrator,
        initialYear = entity.year.ifBlank { "2026" },
        coverPath = entity.coverPath,
        targetFolderUri = entity.folderUri.orEmpty(),
        isDirectFolder = entity.isDirectPath,
        needsFolderPick = entity.folderUri.isNullOrBlank(),
        chapters = items
    )
}

private fun buildSeedFromSafTree(context: android.content.Context, treeUri: Uri): CompileDialogSeed? {
    val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return null
    val docFiles = rootDoc.listFiles()
    val mp3Docs = docFiles
        .filter { it.isFile && (it.name?.endsWith(".mp3", ignoreCase = true) == true) }
        .sortedNaturallyBy { it.name.orEmpty() }

    if (mp3Docs.isEmpty()) return null

    val syncDoc = docFiles.firstOrNull { it.isFile && it.name.equals("sync_map.json", ignoreCase = true) }
    val syncMap = syncDoc?.let { doc ->
        runCatching {
            context.contentResolver.openInputStream(doc.uri)?.bufferedReader()?.use {
                SyncAlignmentSerializer.decodeBookSyncMap(it.readText())
            }
        }.getOrNull()
    }
    val syncByName = syncMap?.chapters.orEmpty().associateBy { it.fileName }

    val chapters = mp3Docs.mapIndexed { idx, doc ->
        val name = doc.name ?: "Chapter_${idx + 1}.mp3"
        val prev = syncByName[name]
        val retriever = MediaMetadataRetriever()
        var title = prev?.title ?: name.removeSuffix(".mp3").removeSuffix(".MP3")
        var dur = prev?.durationMs ?: 0L
        if (dur <= 0L) {
            runCatching {
                retriever.setDataSource(context, doc.uri)
                if (prev == null) {
                    title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.takeIf { it.isNotBlank() } ?: title
                }
                dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            }
            runCatching { retriever.release() }
        }
        M4bCompileChapterItem(
            chapterIndex = prev?.chapterIndex ?: idx,
            title = title,
            fileName = name,
            uriString = doc.uri.toString(),
            isDirectPath = false,
            durationMs = dur,
            isSelected = true
        )
    }

    return CompileDialogSeed(
        sourceAudiobook = null,
        initialTitle = syncMap?.bookTitle ?: (rootDoc.name ?: "Audiobook"),
        initialAuthor = syncMap?.author ?: "Unknown Author",
        initialNarrator = syncMap?.narrator ?: "Audiobook",
        initialYear = syncMap?.year ?: "2026",
        coverPath = syncMap?.coverPath,
        targetFolderUri = rootDoc.uri.toString(),
        isDirectFolder = false,
        needsFolderPick = false,
        chapters = chapters
    )
}

/**
 * The compile dialog, still opened by Listen's "Build audiobook" action on an audiobook
 * card. It is now assembled from [BuilderDetailsStep], [BuilderChaptersStep] and
 * [BuilderDeleteSourcesRow] — the same pieces S14's steps use — so the two entry points
 * cannot drift apart. Its layout, order and confirm behaviour are unchanged.
 */
@Composable
fun CompileMp3sToM4bDialog(
    seed: CompileDialogSeed,
    savedExportFolders: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onConfirmCompile: (M4bCompileRequest) -> Unit
) {
    val context = LocalContext.current
    val chapters = remember(seed) { mutableStateListOf(*seed.chapters.toTypedArray()) }
    var bookTitle by remember(seed) { mutableStateOf(seed.initialTitle) }
    var author by remember(seed) { mutableStateOf(seed.initialAuthor) }
    var narrator by remember(seed) { mutableStateOf(seed.initialNarrator) }
    var year by remember(seed) { mutableStateOf(seed.initialYear) }
    var includeCover by remember { mutableStateOf(true) }
    var customCoverUri by remember { mutableStateOf<String?>(null) }
    var deleteSourceMp3s by remember { mutableStateOf(false) }
    var destFolderUri by remember(seed) { mutableStateOf(seed.targetFolderUri) }
    var destIsDirect by remember(seed) { mutableStateOf(seed.isDirectFolder) }
    var destDisplayLabel by remember(seed) {
        mutableStateOf(
            if (seed.targetFolderUri.isNotBlank()) {
                savedExportFolders.firstOrNull { it.first == seed.targetFolderUri }?.second
                    ?: "Same Book Folder"
            } else {
                ""
            }
        )
    }

    val pickCoverLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            customCoverUri = uri.toString()
            includeCover = true
        }
    }

    val pickOutputFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            destFolderUri = uri.toString()
            destIsDirect = false
            destDisplayLabel = DocumentFile.fromTreeUri(context, uri)?.name ?: "Selected Folder"
        }
    }

    val selectedCount = chapters.count { it.isSelected }
    val seedCover = seed.coverPath
    val customCover = customCoverUri
    val coverModel: Any? = when {
        !includeCover -> null
        customCover != null -> Uri.parse(customCover)
        seedCover != null -> File(seedCover).takeIf { it.exists() }
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Build audiobook") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BuilderDetailsStep(
                    coverModel = coverModel,
                    includeCover = includeCover,
                    onIncludeCoverChange = { includeCover = it },
                    onChooseCover = {
                        pickCoverLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    bookTitle = bookTitle,
                    onBookTitleChange = { bookTitle = it },
                    author = author,
                    onAuthorChange = { author = it },
                    year = year,
                    onYearChange = { year = it },
                    narrator = narrator,
                    onNarratorChange = { narrator = it },
                    deleteSourceMp3s = deleteSourceMp3s,
                    onDeleteSourceMp3sChange = { deleteSourceMp3s = it },
                    showOutputFolder = seed.needsFolderPick || destFolderUri.isBlank(),
                    outputLabel = destDisplayLabel,
                    onPickOutputFolder = { pickOutputFolderLauncher.launch(null) },
                    includeDeleteSources = false
                )

                HorizontalDivider()

                BuilderChaptersStep(
                    chapters = chapters,
                    onToggle = { idx ->
                        if (idx in chapters.indices) {
                            chapters[idx] = chapters[idx].copy(isSelected = !chapters[idx].isSelected)
                        }
                    },
                    onMove = { from, to ->
                        if (from in chapters.indices && to in chapters.indices && from != to) {
                            val moved = chapters.removeAt(from)
                            chapters.add(to, moved)
                        }
                    },
                    onRename = { idx, title ->
                        if (idx in chapters.indices) {
                            chapters[idx] = chapters[idx].copy(title = title)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .verticalScroll(rememberScrollState())
                )

                HorizontalDivider()

                BuilderDeleteSourcesRow(
                    checked = deleteSourceMp3s,
                    onCheckedChange = { deleteSourceMp3s = it }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chosen = chapters.filter { it.isSelected }
                    if (chosen.isEmpty() || destFolderUri.isBlank()) return@Button
                    onConfirmCompile(
                        buildCompileRequest(
                            chapters = chosen,
                            title = bookTitle,
                            author = author,
                            narrator = narrator,
                            year = year,
                            includeCover = includeCover,
                            coverOverrideUri = customCoverUri,
                            coverPath = seed.coverPath,
                            deleteSourceMp3s = deleteSourceMp3s,
                            sourceAudiobook = seed.sourceAudiobook,
                            targetFolderUri = destFolderUri,
                            isDirectFolder = destIsDirect
                        )
                    )
                },
                enabled = selectedCount > 0 && destFolderUri.isNotBlank(),
                modifier = Modifier.testTag("confirm_compile_m4b_button")
            ) {
                Text("Build M4B")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
