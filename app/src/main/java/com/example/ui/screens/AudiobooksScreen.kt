package com.example.ui.screens

import com.example.ui.theme.chromeSpace

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.audiobook.M4bPlayerStateHolder
import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.repo.AudiobookRepository
import com.example.export.M4bCompileProgressState
import com.example.export.M4bCompileService
import com.example.export.M4bCompileStateHolder
import com.example.overlay.FloatingOverlayController
import com.example.overlay.FloatingOverlayState
import com.example.overlay.UnifiedOverlaySource
import com.example.ui.AudiobooksViewModel
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiScreenScaffold
import com.example.ui.components.LexiSectionHeader
import java.util.Locale

internal fun shouldShowLegacyNowPlayingBanner(
    overlay: FloatingOverlayState,
    activePlaybackActive: Boolean,
    activePlaybackAudiobookId: Long
): Boolean {
    if (!activePlaybackActive || activePlaybackAudiobookId <= 0L) return false
    val coveredByMiniBar = overlay.activeSource == UnifiedOverlaySource.AUDIOBOOK &&
        overlay.audiobookId == activePlaybackAudiobookId
    return !coveredByMiniBar
}

/** How S8 orders the two lists. Presentation only — the repository order is untouched. */
private enum class ListenSort(val label: String) {
    RECENT("Recently played"),
    TITLE("Title"),
    DURATION("Longest first")
}

/**
 * S8 — Listen, section 8.8.
 *
 * Two sections (audiobooks, folder audiobooks), a Continue listening card when something
 * has been played, and Quick Listen at the bottom. Every action the old screen offered is
 * still here: import .M4B (app bar + FAB), find audiobooks on device (overflow), open,
 * remove, the read-along badge and the compile-to-M4B shortcut on folder rows.
 *
 * Sorting is client-side over the list the repository already returns; no query changes.
 */
@Composable
fun AudiobooksScreen(
    viewModel: AudiobooksViewModel,
    books: List<BookEntity>,
    onOpenPlayer: (Long) -> Unit,
    onOpenQuickListen: () -> Unit,
    onOpenStudio: () -> Unit,
    onOpenBookDetails: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val audiobooks by viewModel.audiobooks.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val folderImport by viewModel.folderImport.collectAsStateWithLifecycle()
    val activePlayback by M4bPlayerStateHolder.state.collectAsStateWithLifecycle()
    val overlayState by FloatingOverlayController.state.collectAsStateWithLifecycle()
    val compileState by M4bCompileStateHolder.state.collectAsStateWithLifecycle()
    val savedFolders by app.preferencesRepository.savedExportFolders.collectAsStateWithLifecycle(emptyList())

    var compileDialogSeed by remember { mutableStateOf<CompileDialogSeed?>(null) }
    // A second volume of the book that is already playing: opening it moves the reading
    // position, so the user is told what will happen before it happens.
    var pendingVolumeSwitch by remember { mutableStateOf<PendingVolumeSwitch?>(null) }
    var sort by remember { mutableStateOf(ListenSort.RECENT) }
    var overflowOpen by remember { mutableStateOf(false) }

    val openM4bLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importM4bUri(uri) { id ->
                onOpenPlayer(id)
            }
        }
    }

    // A folder that already holds a sync_map.json plus the audio it names: the map decides
    // the chapters, the folder decides where the files are. Nothing is written unless every
    // path in the map resolves, so a moved folder fails loudly instead of playing silence.
    val openSyncFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.importFolderWithSyncMap(uri)
        }
    }

    fun sorted(books: List<AudiobookEntity>): List<AudiobookEntity> = when (sort) {
        ListenSort.RECENT -> books
        ListenSort.TITLE -> books.sortedBy { it.title.lowercase(Locale.ROOT) }
        ListenSort.DURATION -> books.sortedByDescending { it.durationMs }
    }

    /**
     * Opens an audiobook, asking first when it would switch volumes of the book that is playing.
     */
    fun openAudiobook(id: Long) {
        val target = audiobooks.firstOrNull { it.id == id }
        val playing = activePlayback.takeIf { it.isActive && it.audiobookId > 0L }
        val playingRow = playing?.let { p -> audiobooks.firstOrNull { it.id == p.audiobookId } }
        val sameBook = target != null && playingRow != null &&
            !target.sourceEpubKey.isNullOrBlank() &&
            target.sourceEpubKey == playingRow.sourceEpubKey
        if (sameBook && playing?.audiobookId != id) {
            pendingVolumeSwitch = PendingVolumeSwitch(
                targetId = id,
                targetTitle = target.title,
                targetChapter = target.chapterOffset,
                playingTitle = playingRow.title
            )
            return
        }
        onOpenPlayer(id)
    }

    val singleBooks = sorted(audiobooks.filter { !it.isFolderAudiobook })
    val folderBooks = sorted(audiobooks.filter { it.isFolderAudiobook })

    // The one to resume: played at some point, most recently played first. The repository
    // already orders played before unplayed, but lastPlayedAt is the real answer.
    val continueListening = remember(audiobooks) {
        audiobooks
            .filter { it.lastPositionMs > 0L && !it.isFolderProvablyGoneSafely(app) }
            .maxByOrNull { it.lastPlayedAt }
    }

    fun bookIdFor(audiobook: AudiobookEntity): Long? {
        val key = audiobook.sourceEpubKey ?: return null
        return books.firstOrNull { it.fileKey == key }?.id
    }

    LexiScreenScaffold(
        title = "Listen",
        modifier = modifier.testTag("listen_screen"),
        actions = {
            IconButton(
                onClick = { openM4bLauncher.launch(arrayOf("audio/*", "application/octet-stream", "*/*")) },
                modifier = Modifier.testTag("import_m4b_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = "Import an .M4B file")
            }
            IconButton(
                onClick = { overflowOpen = true },
                modifier = Modifier.testTag("listen_overflow_button")
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = "More")
            }
            DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Find audiobooks on device") },
                    leadingIcon = { Icon(Icons.Default.Sync, contentDescription = null) },
                    onClick = {
                        overflowOpen = false
                        viewModel.scanFoldersForM4b()
                    },
                    modifier = Modifier.testTag("scan_m4b_button")
                )
                DropdownMenuItem(
                    text = { Text("Import folder + sync map") },
                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                    onClick = {
                        overflowOpen = false
                        openSyncFolderLauncher.launch(null)
                    },
                    modifier = Modifier.testTag("import_sync_folder_button")
                )
                ListenSort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(if (option == sort) "✓ ${option.label}" else option.label) },
                        onClick = {
                            sort = option
                            overflowOpen = false
                        },
                        modifier = Modifier.testTag("listen_sort_${option.name.lowercase(Locale.ROOT)}")
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (isScanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            pendingVolumeSwitch?.let { pending ->
                AlertDialog(
                    onDismissRequest = { pendingVolumeSwitch = null },
                    title = { Text("Switch volume?") },
                    text = {
                        Text(
                            "\"${pending.playingTitle}\" is playing. Opening " +
                                "\"${pending.targetTitle}\" moves your reading position to " +
                                "chapter ${pending.targetChapter + 1} of the book, where that " +
                                "volume starts. The volume you are listening to keeps its own " +
                                "place."
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val id = pending.targetId
                                pendingVolumeSwitch = null
                                onOpenPlayer(id)
                            }
                        ) { Text("Switch") }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingVolumeSwitch = null }) { Text("Cancel") }
                    },
                    modifier = Modifier.testTag("volume_switch_dialog")
                )
            }

            folderImport?.let { state ->
                FolderImportDialog(
                    state = state,
                    onDismiss = { viewModel.dismissFolderImport() },
                    onChoose = { candidate -> viewModel.chooseEpubForFolderImport(candidate) },
                    onOpenPlayer = onOpenPlayer
                )
            }

            if (compileState.isRunning || compileState.isCompleted ||
                compileState.isCancelled || compileState.errorMessage != null
            ) {
                CompileStatusStrip(
                    state = compileState,
                    onOpenPlayer = onOpenPlayer
                )
            }

            // Hide when the docked mini player already displays this exact audiobook; keep
            // it when another source (such as active TTS) occupies the mini player so Listen
            // never loses the only return path to a paused audiobook.
            if (shouldShowLegacyNowPlayingBanner(
                    overlay = overlayState,
                    activePlaybackActive = activePlayback.isActive,
                    activePlaybackAudiobookId = activePlayback.audiobookId
                )
            ) {
                Surface(
                    onClick = { onOpenPlayer(activePlayback.audiobookId) },
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("now_playing_m4b_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Headphones,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (activePlayback.isPlaying) "Now playing" else "Paused",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = activePlayback.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = "Open the player",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            if (audiobooks.isEmpty()) {
                ListenEmptyState(
                    onImport = { openM4bLauncher.launch(arrayOf("audio/*", "*/*")) },
                    onScan = { viewModel.scanFoldersForM4b() },
                    onCreateFromBook = onOpenStudio,
                    onOpenQuickListen = onOpenQuickListen
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = chromeSpace(8,16), end = chromeSpace(8,16), top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(chromeSpace(6,12)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (continueListening != null) {
                        item {
                            ContinueListeningCard(
                                audiobook = continueListening,
                                isPlaying = activePlayback.isActive &&
                                    activePlayback.audiobookId == continueListening.id &&
                                    activePlayback.isPlaying,
                                onPlay = { onOpenPlayer(continueListening.id) }
                            )
                        }
                    }

                    if (singleBooks.isNotEmpty()) {
                        item {
                            LexiSectionHeader(
                                title = "Audiobooks (${singleBooks.size})",
                                modifier = Modifier.testTag("listen_section_audiobooks")
                            )
                        }
                        items(singleBooks, key = { "single_${it.id}" }) { book ->
                            AudiobookRow(
                                audiobook = book,
                                linkedBookId = bookIdFor(book),
                                onClick = { openAudiobook(book.id) },
                                onCompileToM4b = null,
                                onOpenBookDetails = onOpenBookDetails,
                                onDelete = { viewModel.deleteAudiobook(book.id) }
                            )
                        }
                    }

                    if (folderBooks.isEmpty() && singleBooks.isNotEmpty()) {
                        // The section is otherwise silent when it has nothing, which reads
                        // as "this screen is finished" rather than "nothing here yet".
                        item {
                            Column(modifier = Modifier.testTag("listen_folder_section_empty")) {
                                LexiSectionHeader(title = "Folder audiobooks (0)")
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "No folder audiobooks yet. Create an audiobook from a book and it appears here.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (folderBooks.isNotEmpty()) {
                        item {
                            LexiSectionHeader(
                                title = "Folder audiobooks (${folderBooks.size})",
                                modifier = Modifier.testTag("listen_section_folder_audiobooks")
                            )
                        }
                        items(folderBooks, key = { "folder_${it.id}" }) { book ->
                            AudiobookRow(
                                audiobook = book,
                                linkedBookId = bookIdFor(book),
                                onClick = { openAudiobook(book.id) },
                                onCompileToM4b = { compileDialogSeed = seedFromAudiobookEntity(book) },
                                onOpenBookDetails = onOpenBookDetails,
                                onDelete = { viewModel.deleteAudiobook(book.id) }
                            )
                        }
                    }

                    item {
                        Spacer(Modifier.height(4.dp))
                        QuickListenRow(onClick = onOpenQuickListen)
                    }
                }
            }
        }
    }

    compileDialogSeed?.let { seed ->
        CompileMp3sToM4bDialog(
            seed = seed,
            savedExportFolders = savedFolders.map { it.uri to it.displayName },
            onDismiss = { compileDialogSeed = null },
            onConfirmCompile = { request ->
                compileDialogSeed = null
                M4bCompileService.startCompile(context, request)
            }
        )
    }
}

/**
 * True when the folder behind a folder audiobook is provably gone. Wraps the repository
 * check in a runCatching so a lookup failure hides the card rather than crashing Listen.
 */
private fun AudiobookEntity.isFolderProvablyGoneSafely(app: LexiVoiceApplication): Boolean =
    runCatching { app.audiobookRepository.isFolderProvablyGone(fileUri) }.getOrDefault(false)

/** The resume card: cover, title, where you are, one big Play. */
@Composable
private fun ContinueListeningCard(
    audiobook: AudiobookEntity,
    isPlaying: Boolean,
    onPlay: () -> Unit
) {
    val progress = if (audiobook.durationMs > 0L) {
        (audiobook.lastPositionMs.toFloat() / audiobook.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    LexiCard(modifier = Modifier.testTag("listen_continue_card")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BookCoverImage(
                coverPath = audiobook.coverPath,
                title = audiobook.title,
                modifier = Modifier
                    .width(chromeSpace(44,56))
                    .height(chromeSpace(61,78))
                    .clip(RoundedCornerShape(8.dp))
            )
            Spacer(Modifier.width(chromeSpace(8,12)))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isPlaying) "Now playing" else "Continue listening",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = audiobook.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${formatDuration(audiobook.lastPositionMs)} of ${formatDuration(audiobook.durationMs)} · ${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = onPlay,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("listen_continue_play")
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "Continue listening",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            }
        }
    }
}

/**
 * One audiobook row: cover, title, author, "12h 40m · 41%", the Read-along and Generated
 * badges, and a per-row overflow. The compile shortcut stays a chip on folder rows —
 * it is the one action a folder audiobook needs that a single file does not.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudiobookRow(
    audiobook: AudiobookEntity,
    linkedBookId: Long?,
    onClick: () -> Unit,
    onCompileToM4b: (() -> Unit)?,
    onOpenBookDetails: (Long) -> Unit,
    onDelete: () -> Unit
) {
    val hasSync = !audiobook.syncJsonPath.isNullOrBlank() && !audiobook.sourceEpubKey.isNullOrBlank()
    val progress = if (audiobook.durationMs > 0L) {
        (audiobook.lastPositionMs.toFloat() / audiobook.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    var menuOpen by remember { mutableStateOf(false) }

    LexiCard(
        modifier = Modifier.testTag("audiobook_card_${audiobook.id}"),
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BookCoverImage(
                coverPath = audiobook.coverPath,
                title = audiobook.title,
                modifier = Modifier
                    .width(chromeSpace(44,56))
                    .height(chromeSpace(61,78))
                    .clip(RoundedCornerShape(8.dp))
            )
            Spacer(Modifier.width(chromeSpace(8,12)))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = audiobook.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = audiobook.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(formatDuration(audiobook.durationMs))
                        append(" · ")
                        append((progress * 100).toInt())
                        append('%')
                        // What is left, not just how long the book is: the number people
                        // actually plan around.
                        val remainingMs = (audiobook.durationMs - audiobook.lastPositionMs).coerceAtLeast(0L)
                        if (audiobook.lastPositionMs > 0L && remainingMs > 0L) {
                            append(" · ")
                            append(formatDuration(remainingMs))
                            append(" left")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (audiobook.isFinished) {
                        AssistChip(
                            onClick = onClick,
                            label = { Text("Finished") },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            modifier = Modifier.testTag("audiobook_finished_${audiobook.id}")
                        )
                    }
                    if (hasSync) {
                        AssistChip(
                            onClick = onClick,
                            leadingIcon = {
                                Icon(
                                    Icons.Default.AutoStories,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            label = { Text("Read-along", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("audiobook_read_along_badge_${audiobook.id}")
                        )
                    }
                    if (!audiobook.sourceEpubKey.isNullOrBlank()) {
                        AssistChip(
                            onClick = onClick,
                            leadingIcon = {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            label = { Text("Generated", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    if (onCompileToM4b != null) {
                        AssistChip(
                            onClick = onCompileToM4b,
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Build,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            label = { Text("Build audiobook", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("compile_mp3_folder_m4b_${audiobook.id}")
                        )
                    }
                }
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag("audiobook_overflow_${audiobook.id}")
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "More actions",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (linkedBookId != null) {
                        DropdownMenuItem(
                            text = { Text("Open book details") },
                            leadingIcon = { Icon(Icons.Default.AutoStories, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onOpenBookDetails(linkedBookId)
                            },
                            modifier = Modifier.testTag("audiobook_open_book_${audiobook.id}")
                        )
                    }
                    if (onCompileToM4b != null) {
                        DropdownMenuItem(
                            text = { Text("Build audiobook") },
                            leadingIcon = { Icon(Icons.Default.Build, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onCompileToM4b()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Remove from list") },
                        leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("audiobook_remove_${audiobook.id}")
                    )
                }
            }
        }
    }
}

/** The compile progress strip. Cancellable, like S14's card. */
@Composable
private fun CompileStatusStrip(
    state: M4bCompileProgressState,
    onOpenPlayer: (Long) -> Unit
) {
    val context = LocalContext.current
    Surface(
        color = when {
            state.isCancelled -> MaterialTheme.colorScheme.surfaceVariant
            state.errorMessage != null -> MaterialTheme.colorScheme.errorContainer
            state.isCompleted -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("listen_compile_status_strip")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (state.isCompleted) Icons.Default.CheckCircle else Icons.Default.Build,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when {
                        state.isCancelled -> "Build cancelled"
                        else -> state.errorMessage ?: state.statusText
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                if (state.isCompleted && state.createdAudiobookId > 0L) {
                    TextButton(
                        onClick = {
                            val id = state.createdAudiobookId
                            M4bCompileStateHolder.reset()
                            onOpenPlayer(id)
                        }
                    ) {
                        Text("Open M4B")
                    }
                } else if (state.isRunning) {
                    TextButton(onClick = { M4bCompileService.cancelCompile(context) }) {
                        Text("Cancel build")
                    }
                } else {
                    TextButton(onClick = { M4bCompileStateHolder.reset() }) {
                        Text("Dismiss")
                    }
                }
            }
            if (state.isRunning) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun QuickListenRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    LexiCard(
        modifier = modifier.testTag("listen_quick_listen_row"),
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.AutoStories,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(chromeSpace(8,12)))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Quick Listen",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "Paste text and listen immediately",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Empty state: create, scan, import, or jump straight to Quick Listen. */
@Composable
private fun ListenEmptyState(
    onImport: () -> Unit,
    onScan: () -> Unit,
    onCreateFromBook: () -> Unit,
    onOpenQuickListen: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Default.Headphones,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "No audiobooks yet",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Create one from a book, or let LexiVoice find the ones already on this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onCreateFromBook,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("listen_empty_create")
                ) {
                    Text("Create one from a book")
                }
                OutlinedButton(
                    onClick = onScan,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("listen_empty_scan")
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Find audiobooks")
                }
            }
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onImport, modifier = Modifier.testTag("listen_empty_import")) {
                Text("Import an .M4B file")
            }
            Spacer(Modifier.height(20.dp))
            QuickListenRow(
                onClick = onOpenQuickListen,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** A volume switch that needs confirming, because another volume of the book is playing. */
private data class PendingVolumeSwitch(
    val targetId: Long,
    val targetTitle: String,
    val targetChapter: Int,
    val playingTitle: String
)

/**
 * The one dialog the folder import needs: it is working, it refused the folder, it linked,
 * or it cannot tell which book the map belongs to and must ask rather than guess.
 */
@Composable
private fun FolderImportDialog(
    state: AudiobooksViewModel.FolderImportState,
    onDismiss: () -> Unit,
    onChoose: (AudiobookRepository.EpubCandidate?) -> Unit,
    onOpenPlayer: (Long) -> Unit
) {
    when (state) {
        is AudiobooksViewModel.FolderImportState.Busy -> AlertDialog(
            onDismissRequest = { },
            title = { Text("Importing folder") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(chromeSpace(8,12)))
                    Text("Checking every audio file the map names…")
                }
            },
            confirmButton = { },
            modifier = Modifier.testTag("folder_import_busy")
        )

        is AudiobooksViewModel.FolderImportState.Message -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Import") },
            text = { Text(state.text) },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("OK") }
            },
            modifier = Modifier.testTag("folder_import_message")
        )

        is AudiobooksViewModel.FolderImportState.Imported -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Imported") },
            text = { Text(state.text) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDismiss()
                        onOpenPlayer(state.audiobookId)
                    }
                ) { Text("Open") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("Later") }
            },
            modifier = Modifier.testTag("folder_import_done")
        )

        is AudiobooksViewModel.FolderImportState.ChooseBook -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Which book is this?") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        if (state.candidates.isEmpty()) {
                            "There are no books in your library yet, so there is nothing to " +
                                "link this to. You can import it without one — it still plays, " +
                                "and you can link a book later."
                        } else {
                            "The map's EPUB is not on this device, so read-along has nothing " +
                                "to link to yet. Pick the book it belongs to."
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                    state.candidates.forEach { candidate ->
                        TextButton(
                            onClick = { onChoose(candidate) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "${candidate.title} — ${candidate.author}",
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Start,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onChoose(null) }) {
                    Text("Import without a book")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            },
            modifier = Modifier.testTag("folder_import_choose_book")
        )
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
