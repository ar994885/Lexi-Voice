package com.example.ui.screens

import com.example.ui.theme.chromeSpace

import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.documentfile.provider.DocumentFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.ShelfEntity
import com.example.audiobook.VolumeProgressRules
import com.example.ui.LibraryViewModel
import com.example.ui.components.BookEditedTermsManagerSheet
import com.example.ui.components.DelayedCenteredParticleLoader
import com.example.ui.components.LexiEmptyState
import com.example.ui.components.LexiPrimaryButton
import com.example.ui.components.LexiScreenScaffold
import com.example.ui.components.LexiSettingRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

/**
 * S4 — Book, section 8.4.
 *
 * One book and everything that can be done with it. Every action here is backed by a
 * repository call that already existed; nothing new is stored. The screen is reached
 * from the Library long-press sheet and from the reader's More menu.
 *
 * [initialAction] carries the Studio tile that sent the user here ("create" or
 * "export-epub"), so the two Studio tiles stop behaving identically (8.4, Phase 5).
 */
@Composable
fun BookScreen(
    bookId: Long,
    viewModel: LibraryViewModel,
    onBack: () -> Unit,
    onOpenReader: (Long) -> Unit,
    onOpenAudiobook: (Long) -> Unit,
    onCreateAudiobook: (BookEntity) -> Unit,
    onExportEditedBook: (BookEntity) -> Unit,
    onOpenBookFolders: () -> Unit = {},
    onOpenPronunciationRules:(Long)->Unit,
    onOpenBookmarks:(Long)->Unit,
    initialAction: String? = null,
    onActionConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val bookFlow = remember(bookId) { viewModel.observeBook(bookId) }
    val bookState = bookFlow.collectAsStateWithLifecycle(initialValue = null)
    val book = bookState.value
    val localProfile by remember(bookId) { viewModel.observeReaderBookProfile(bookId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val audiobooks by viewModel.audiobooks.collectAsStateWithLifecycle()
    val shelves by viewModel.shelves.collectAsStateWithLifecycle()
    val bookmarkCount by remember(bookId) { viewModel.observeBookmarkCount(bookId) }
        .collectAsStateWithLifecycle(initialValue = 0)
    val ruleCounts by remember(bookId) { viewModel.observePronunciationCounts(bookId) }
        .collectAsStateWithLifecycle(initialValue = 0 to 0)
    val editedTermsCount by remember(bookId) { viewModel.observeEditedTermCount(bookId) }
        .collectAsStateWithLifecycle(initialValue = 0)

    // A null book means "still loading" or "gone". Room always emits once for this
    // query — null when there is no row — so the first emission is the signal, with no
    // timeout and no false "not available" flash on a cold start with a large library.
    var settled by remember(bookId) { mutableStateOf(false) }
    LaunchedEffect(bookId) {
        bookFlow.first()
        settled = true
    }

    var exportMenuOpen by remember { mutableStateOf(false) }
    var showShelfPicker by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showEditedTermsSheet by remember { mutableStateOf(false) }

    // A book can have one audiobook per volume. Take the one whose chapter range holds the
    // chapter the book is open at, falling back to the one played most recently — not simply
    // the first, which opened volume 1 of a book sitting at chapter 103.
    val linkedAudiobook = remember(audiobooks, book?.fileKey, book?.currentChapterIndex) {
        val key = book?.fileKey
        if (key.isNullOrBlank()) {
            null
        } else {
            val linked = audiobooks.filter { it.sourceEpubKey == key }
            val chosen = VolumeProgressRules.activeVolume(
                volumes = linked.map {
                    VolumeProgressRules.VolumeRef(
                        id = it.id,
                        chapterOffset = it.chapterOffset,
                        chapterCount = it.chapterCount,
                        lastPlayedAt = it.lastPlayedAt,
                        isFinished = it.isFinished
                    )
                },
                bookChapterIndex = book?.currentChapterIndex ?: 0
            )
            linked.firstOrNull { it.id == chosen?.id }
        }
    }

    // A Studio tile asked for a specific workflow: run it once the book is loaded.
    LaunchedEffect(initialAction, book?.id) {
        val current = book ?: return@LaunchedEffect
        when (initialAction) {
            "create" -> {
                onCreateAudiobook(current)
                onActionConsumed()
            }
            "export-epub" -> {
                onExportEditedBook(current)
                onActionConsumed()
            }
        }
    }

    LexiScreenScaffold(
        title = book?.title.orEmpty(),
        onBack = onBack,
        backContentDescription = stringResource(R.string.cd_back),
        modifier = Modifier.testTag("book_screen")
    ) { innerPadding ->
        val current = book
        when {
            current != null -> BookContent(
                book = current,
                readerProfile = localProfile ?: com.example.data.db.ReaderBookProfile(current.id),
                onFavorite = { viewModel.setReaderFavorite(current.id,it) },
                onRate = { viewModel.setReaderRating(current.id,it) },
                onOrganization = { category,series,tags -> viewModel.setReaderOrganization(current.id,category,series,tags) },
                linkedAudiobook = linkedAudiobook,
                bookmarkCount = bookmarkCount,
                ruleCounts = ruleCounts,
                editedTermsCount = editedTermsCount,
                exportMenuOpen = exportMenuOpen,
                onExportMenuOpenChange = { exportMenuOpen = it },
                onOpenReader = onOpenReader,
                onOpenAudiobook = onOpenAudiobook,
                onCreateAudiobook = onCreateAudiobook,
                onExportEditedBook = onExportEditedBook,
                onOpenBookFolders = onOpenBookFolders,
                onOpenPronunciationRules=onOpenPronunciationRules,
                onOpenEditedTerms = { showEditedTermsSheet = true },
                onOpenBookmarks=onOpenBookmarks,
                shelfName = shelves.firstOrNull { it.id == book.shelfId }?.name,
                onAddToShelf = { showShelfPicker = true },
                onToggleFinished = {
                    viewModel.setBookFinished(current.id, !current.isFinished)
                },
                onToggleHidden = {
                    viewModel.setBookHidden(current.id, !current.isHidden)
                },
                onDelete = { showDeleteConfirm = true },
                contentPadding = innerPadding
            )

            book == null && settled -> LexiEmptyState(
                icon = Icons.AutoMirrored.Filled.MenuBook,
                title = "Book not available",
                body = "This book is no longer in your library. It may have been removed, or its file may have moved.",
                primaryLabel = "Find it again",
                onPrimary = onOpenBookFolders,
                secondaryLabel = stringResource(R.string.cd_back),
                onSecondary = onBack,
                modifier = Modifier.padding(innerPadding)
            )

            else -> DelayedCenteredParticleLoader(
                isLoading = true,
                label = "Loading book details…",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
    }

    // Shelf picker (8.4 management row).
    if (showShelfPicker && book != null) {
        AlertDialog(
            onDismissRequest = { showShelfPicker = false },
            title = { Text("Add to shelf") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ListItem(
                        headlineContent = { Text("No shelf") },
                        trailingContent = if (book.shelfId == 0L) {
                            { Text("Current") }
                        } else {
                            null
                        },
                        modifier = Modifier.clickable {
                            viewModel.assignBookToShelf(book.id, 0L)
                            showShelfPicker = false
                        }
                    )
                    shelves.forEach { shelf: ShelfEntity ->
                        ListItem(
                            headlineContent = { Text(shelf.name) },
                            trailingContent = if (book.shelfId == shelf.id) {
                                { Text("Current") }
                            } else {
                                null
                            },
                            modifier = Modifier.clickable {
                                viewModel.assignBookToShelf(book.id, shelf.id)
                                showShelfPicker = false
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showShelfPicker = false }) { Text("Close") }
            }
        )
    }

    // Deleting a book: the same two consequences the Library dialog states.
    if (showDeleteConfirm && book != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete \"${book.title}\"?") },
            text = {
                Text(
                    "Remove from library keeps the EPUB file on this device. Delete file " +
                        "removes it permanently."
                )
            },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            viewModel.deleteBook(book, deleteFilePermanently = true)
                            showDeleteConfirm = false
                            onBack()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("book_delete_file")
                    ) {
                        Text("Delete file from this device")
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.deleteBook(book, deleteFilePermanently = false)
                            showDeleteConfirm = false
                            onBack()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("book_remove_from_library")
                    ) {
                        Text("Remove from library")
                    }
                    TextButton(
                        onClick = { showDeleteConfirm = false },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Cancel")
                    }
                }
            },
            dismissButton = null
        )
    }

    if (showEditedTermsSheet && book != null) {
        BookEditedTermsManagerSheet(
            bookId = book.id,
            onExportCopy = { onExportEditedBook(book) },
            onDismiss = { showEditedTermsSheet = false }
        )
    }
}

@Composable
internal fun BookContent(
    book: BookEntity,
    readerProfile: com.example.data.db.ReaderBookProfile,
    onFavorite:(Boolean)->Unit,
    onRate:(Int)->Unit,
    onOrganization:(String,String,String)->Unit,
    linkedAudiobook: AudiobookEntity?,
    bookmarkCount: Int,
    ruleCounts: Pair<Int, Int>,
    editedTermsCount: Int,
    exportMenuOpen: Boolean,
    onExportMenuOpenChange: (Boolean) -> Unit,
    onOpenReader: (Long) -> Unit,
    onOpenAudiobook: (Long) -> Unit,
    onCreateAudiobook: (BookEntity) -> Unit,
    onExportEditedBook: (BookEntity) -> Unit,
    onOpenBookFolders: () -> Unit,
    onOpenPronunciationRules:(Long)->Unit,
    onOpenEditedTerms: () -> Unit,
    onOpenBookmarks:(Long)->Unit,
    shelfName: String?,
    onAddToShelf: () -> Unit,
    onToggleFinished: () -> Unit,
    onToggleHidden: () -> Unit,
    onDelete: () -> Unit,
    contentPadding: PaddingValues
) {
    val context = LocalContext.current
    var resolvedFileName by remember(book.fileKey, book.isDirectPath) {
        mutableStateOf(
            if (book.isDirectPath && !book.fileKey.startsWith("content://", ignoreCase = true)) {
                resolveBookDisplayFileNameSync(context, book.fileKey, isDirectPath = true)
            } else {
                FILENAME_UNAVAILABLE
            }
        )
    }
    LaunchedEffect(book.fileKey, book.isDirectPath) {
        resolvedFileName = resolveBookDisplayFileName(context, book.fileKey, book.isDirectPath)
    }
    val percent = (book.progressPercent * 100f).roundToInt().coerceIn(0, 100)
    val chapter = (book.currentChapterIndex + 1).coerceAtMost(book.chapterCount.coerceAtLeast(1))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(chromeSpace(10,16))
    ) {
        // 1. Header
        Row {
            BookCoverImage(
                coverPath = book.coverPath,
                title = book.title,
                isFinished = book.isFinished,
                modifier = Modifier
                    .width(chromeSpace(92,112))
                    .height(chromeSpace(138,168))
                    .clip(MaterialTheme.shapes.extraSmall)
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = book.author,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        R.string.book_meta,
                        book.chapterCount,
                        Formatter.formatShortFileSize(context, book.fileSizeBytes)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (book.language.isNotBlank()) Text("Language: ${book.language.uppercase(Locale.ROOT)}",
                    style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(chromeSpace(8,16)))

        // One primary reading action. Secondary production and listening actions stay
        // in a full-width list, so long labels do not compete for thirds of a phone.
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.book_progress, percent, chapter, book.chapterCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { book.progressPercent.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().testTag("book_primary_read")) {
                LexiPrimaryButton(
                    text = if (percent == 0) stringResource(R.string.book_read) else "Continue reading",
                    onClick = { onOpenReader(book.id) },
                    icon = Icons.AutoMirrored.Filled.MenuBook,
                    modifier = Modifier.fillMaxWidth().testTag("book_continue_reading")
                )
            }
        }

        Spacer(Modifier.height(chromeSpace(8,16)))

        if (linkedAudiobook != null) {
            Box(modifier = Modifier.testTag("book_audiobook_card")) {
                LexiSettingRow(
                    title = stringResource(R.string.book_listen),
                    explanation = "${formatBookDuration(linkedAudiobook.durationMs)} · ${audiobookPercent(linkedAudiobook)}% listened",
                    icon = Icons.Filled.Headphones,
                    showChevron = true,
                    onClick = { onOpenAudiobook(linkedAudiobook.id) },
                    modifier = Modifier.testTag("book_primary_listen")
                )
            }
        } else {
            LexiSettingRow(
                title = stringResource(R.string.book_create_audiobook),
                icon = Icons.Filled.Headphones,
                showChevron = true,
                onClick = { onCreateAudiobook(book) },
                modifier = Modifier.testTag("book_primary_create")
            )
        }
        HorizontalDivider()
        Box(modifier = Modifier.fillMaxWidth()) {
            LexiSettingRow(
                title = stringResource(R.string.book_export),
                icon = Icons.Filled.FileDownload,
                showChevron = true,
                onClick = { onExportMenuOpenChange(true) },
                modifier = Modifier.testTag("book_primary_export")
            )
            DropdownMenu(
                expanded = exportMenuOpen,
                onDismissRequest = { onExportMenuOpenChange(false) }
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.book_create_audiobook)) },
                    onClick = {
                        onExportMenuOpenChange(false)
                        onCreateAudiobook(book)
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.book_export_edited)) },
                    onClick = {
                        onExportMenuOpenChange(false)
                        onExportEditedBook(book)
                    }
                )
            }
        }

        Spacer(Modifier.height(chromeSpace(8,16)))
        HorizontalDivider()

        com.example.ui.components.ReaderBookProfileCard(readerProfile,onFavorite,onRate,onOrganization)
        Spacer(Modifier.height(chromeSpace(8,16)))

        // 4. Book sections, each with a real count
        LexiSettingRow(
            title = "Pronunciation rules (${ruleCounts.first})",
            explanation = "${ruleCounts.second} for this book",
            icon = Icons.Filled.RecordVoiceOver,
            showChevron = true,
            onClick = { onOpenPronunciationRules(book.id) },
            modifier = Modifier.testTag("book_row_rules")
        )
        LexiSettingRow(
            title = "Edited terms ($editedTermsCount)",
            explanation = "Saved text corrections for this book.",
            icon = Icons.Filled.EditNote,
            showChevron = true,
            onClick = onOpenEditedTerms,
            modifier = Modifier.testTag("book_row_edited_terms")
        )
        LexiSettingRow(
            title = "Bookmarks & highlights ($bookmarkCount)",
            explanation = "Saved places and highlighted passages",
            icon = Icons.Filled.Bookmarks,
            showChevron = true,
            onClick = { onOpenBookmarks(book.id) },
            modifier = Modifier.testTag("book_row_highlights")
        )
        LexiSettingRow(
            title = "Read-along audiobook",
            explanation = linkedAudiobook?.let {
                "${formatBookDuration(it.durationMs)} · synced"
            } ?: "None yet · Create audiobook",
            icon = Icons.Filled.Headphones,
            showChevron = linkedAudiobook != null,
            onClick = linkedAudiobook?.let { { onOpenAudiobook(it.id) } }
        )
        // A row that says "Title, author, cover, language" and does nothing is worse
        // than no row, so this one opens and shows the values themselves.
        var detailsOpen by remember { mutableStateOf(false) }
        LexiSettingRow(
            title = "Book details",
            explanation = if (detailsOpen) {
                "Language, file, size and when it was added"
            } else {
                "Language, file, size and date added"
            },
            icon = Icons.AutoMirrored.Filled.MenuBook,
            showChevron = true,
            onClick = { detailsOpen = !detailsOpen },
            modifier = Modifier.testTag("book_row_details")
        )
        if (detailsOpen) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 50.dp, end = 16.dp, bottom = 8.dp)
            ) {
                BookDetailLine("Language", book.language.ifBlank { "Not set" })
                BookDetailLine(
                    "File",
                    resolvedFileName
                )
                BookDetailLine(
                    "Size",
                    Formatter.formatShortFileSize(context, book.fileSizeBytes)
                )
                BookDetailLine(
                    "Added",
                    SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(book.addedAt))
                )
            }
        }
        LexiSettingRow(
            title = "Book folder",
            explanation = book.parentFolderName.ifBlank { "Not from a watched folder" },
            icon = Icons.Filled.Folder,
            onClick = onOpenBookFolders
        )

        Spacer(Modifier.height(8.dp))
        HorizontalDivider()

        // 5. Management rows, last and muted
        LexiSettingRow(
            title = "Add to shelf",
            explanation = shelfName ?: "No shelf",
            icon = Icons.Filled.Bookmarks,
            onClick = onAddToShelf,
            modifier = Modifier.testTag("book_manage_shelf")
        )
        LexiSettingRow(
            title = if (book.isFinished) "Mark as unread" else "Mark as finished",
            icon = Icons.Filled.CheckCircle,
            onClick = onToggleFinished,
            modifier = Modifier.testTag("book_manage_finished")
        )
        LexiSettingRow(
            title = if (book.isHidden) "Show in library" else "Hide from library",
            icon = if (book.isHidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
            onClick = onToggleHidden,
            modifier = Modifier.testTag("book_manage_hidden")
        )
        LexiSettingRow(
            title = "Delete book",
            icon = Icons.Filled.DeleteOutline,
            titleColor = MaterialTheme.colorScheme.error,
            onClick = onDelete,
            modifier = Modifier.testTag("book_delete")
        )

        Spacer(Modifier.height(24.dp))
    }
}

private fun audiobookPercent(audiobook: AudiobookEntity): Int {
    if (audiobook.durationMs <= 0L) return 0
    return ((audiobook.lastPositionMs.toFloat() / audiobook.durationMs) * 100f)
        .roundToInt()
        .coerceIn(0, 100)
}

private fun formatBookDuration(ms: Long): String {
    if (ms <= 0L) return "0m"
    val totalMinutes = ms / 60_000L
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
}

const val FILENAME_UNAVAILABLE = "Filename unavailable"

/**
 * Resolves the actual user-facing filename for a book's underlying file off the UI thread.
 *
 * For content URIs, queries [OpenableColumns.DISPLAY_NAME] via [android.content.ContentResolver] off the UI thread.
 * For direct file paths, uses the actual filename from the file path, preserving the extension.
 * If metadata is unavailable or query fails, returns "Filename unavailable" rather than an internal ID or book title.
 */
suspend fun resolveBookDisplayFileName(
    context: android.content.Context,
    fileKey: String,
    isDirectPath: Boolean
): String = withContext(Dispatchers.IO) {
    resolveBookDisplayFileNameSync(context, fileKey, isDirectPath)
}

fun resolveBookDisplayFileNameSync(
    context: android.content.Context,
    fileKey: String,
    isDirectPath: Boolean
): String {
    val cleanKey = fileKey.trim()
    if (cleanKey.isEmpty()) return FILENAME_UNAVAILABLE

    val isContentUri = cleanKey.startsWith("content://", ignoreCase = true) ||
        (!isDirectPath && runCatching { Uri.parse(cleanKey).scheme.equals("content", ignoreCase = true) }.getOrDefault(false))

    if (isContentUri) {
        val uri = runCatching { Uri.parse(cleanKey) }.getOrNull() ?: return FILENAME_UNAVAILABLE
        val fromResolver = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) {
                    cursor.getString(index)?.trim()
                } else {
                    null
                }
            }
        }.getOrNull()

        val fromDocFile = if (fromResolver.isNullOrBlank()) {
            runCatching {
                DocumentFile.fromSingleUri(context, uri)?.name?.trim()
            }.getOrNull()
        } else {
            null
        }

        val name = fromResolver?.takeIf { it.isNotBlank() }
            ?: fromDocFile?.takeIf { it.isNotBlank() }

        return if (!name.isNullOrBlank()) {
            name
        } else {
            FILENAME_UNAVAILABLE
        }
    } else {
        val directName = runCatching {
            val path = if (cleanKey.startsWith("file://", ignoreCase = true)) {
                Uri.parse(cleanKey).path ?: cleanKey.substring(7)
            } else {
                cleanKey
            }
            File(path).name.trim()
        }.getOrNull()

        return if (!directName.isNullOrBlank() && directName != "/") {
            directName
        } else {
            FILENAME_UNAVAILABLE
        }
    }
}

/** One label/value pair inside the expanded Book details row. */
@Composable
private fun BookDetailLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .testTag("book_detail_${label.lowercase()}")
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(84.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("book_detail_${label.lowercase()}_value")
        )
    }
}
