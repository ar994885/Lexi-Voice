package com.example.ui.screens

import com.example.ui.theme.chromeSpace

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.R
import com.example.data.db.BookEntity
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.data.repo.PronunciationRepository
import com.example.export.SessionExportHistory
import com.example.ui.components.BookEditedTermsManagerSheet
import com.example.ui.components.BookWaveformParticleMark
import com.example.ui.components.DelayedCenteredParticleLoader
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiPullToRefreshBox
import com.example.ui.components.LexiScreenScaffold
import com.example.ui.components.LexiSectionHeader

internal fun filterStudioBooks(books: List<BookEntity>, query: String): List<BookEntity> {
    val trimmed = query.trim()
    if (trimmed.isBlank()) return books
    return books.filter { book ->
        book.title.contains(trimmed, ignoreCase = true) ||
            book.author.contains(trimmed, ignoreCase = true)
    }
}

internal fun formatStudioBookMeta(author: String, chapterCount: Int): String {
    val trimmedAuthor = author.trim()
    val chapterLabel = when {
        chapterCount == 1 -> "1 chapter"
        chapterCount > 1 -> "$chapterCount chapters"
        else -> ""
    }
    return listOf(trimmedAuthor, chapterLabel)
        .filter { it.isNotBlank() }
        .joinToString(" • ")
}

internal fun countGlobalSpeechRules(rules: List<PronunciationRuleEntity>): Int =
    rules.count { it.scope == PronunciationScope.GLOBAL && it.kind == "TTS" }

/**
 * S11 — Studio (landing).
 *
 * The two primary workflow tiles route into the MP3 audiobook creation wizard and edited EPUB
 * export. Below them sit a global speech-only Pronunciation rules shortcut and the session-only
 * Recent exports strip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(
    books: List<BookEntity>,
    onOpenBook: (Long, String) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenRecentExports: () -> Unit = {},
    onOpenPlayer: (Long) -> Unit = {},
    onOpenPronunciationRules: () -> Unit = {},
    onExportEditedBook: (Long) -> Unit = {},
    isLoadingBooks: Boolean = false,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {}
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val activeTasks by app.sessionExportObserver.activeTasks.collectAsStateWithLifecycle()
    // Session-only, like S19: the strip must not imply a history the app does not keep.
    val recentExports by SessionExportHistory.entries.collectAsStateWithLifecycle()
    val allRules by app.pronunciationRepository.observeAllRules()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val globalSpeechRuleCount = remember(allRules) { countGlobalSpeechRules(allRules) }
    val editedTermCounts = remember(allRules) { PronunciationRepository.buildBookEditedTermCounts(allRules) }
    var pickerOpen by remember { mutableStateOf(false) }
    // Which tile opened the picker. Carried into Book details for create/export-epub, or opens
    // the shared Edited terms manager directly over Studio for "edited-terms".
    var pendingAction by remember { mutableStateOf("create") }
    var managingEditedTermsBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LexiScreenScaffold(title = stringResource(R.string.studio_title)) { innerPadding ->
        LexiPullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            testTag = "studio_pull_to_refresh"
        ) {
            if (isLoadingBooks && books.isEmpty()) {
                DelayedCenteredParticleLoader(
                    isLoading = true,
                    label = "Loading Studio…",
                    modifier = Modifier.fillMaxSize()
                )
            } else LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = chromeSpace(10,16), end = chromeSpace(10,16), top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(chromeSpace(3,8))
            ) {
            item {
                StudioTile(
                    icon = Icons.Filled.Headphones,
                    title = stringResource(R.string.studio_tile_create_title),
                    body = stringResource(R.string.studio_tile_create_body),
                    testTag = "studio_tile_create",
                    onClick = {
                        pendingAction = "create"
                        pickerOpen = true
                    }
                )
            }
            item {
                StudioTile(
                    icon = Icons.Filled.Edit,
                    title = stringResource(R.string.studio_tile_export_title),
                    body = stringResource(R.string.studio_tile_export_body),
                    testTag = "studio_tile_export_epub",
                    onClick = {
                        pendingAction = "export-epub"
                        pickerOpen = true
                    }
                )
            }
            item {
                val rulesBody = when {
                    globalSpeechRuleCount == 1 -> "1 global speech-only rule for TTS & audio export"
                    globalSpeechRuleCount > 1 -> "$globalSpeechRuleCount global speech-only rules for TTS & audio export"
                    else -> "Global speech-only rules for TTS & audio export"
                }
                StudioTile(
                    icon = Icons.Filled.Spellcheck,
                    title = "Pronunciation rules",
                    body = rulesBody,
                    testTag = "studio_pronunciation_rules_link",
                    onClick = onOpenPronunciationRules
                )
            }
            item {
                StudioTile(
                    icon = Icons.Filled.EditNote,
                    title = "Edited terms",
                    body = "Review and manage book text corrections.",
                    testTag = "studio_edited_terms_link",
                    onClick = {
                        pendingAction = "edited-terms"
                        pickerOpen = true
                    }
                )
            }
            item {
                Spacer(Modifier.height(8.dp))
                LexiSectionHeader(
                    title = stringResource(R.string.studio_recent_title),
                    modifier = Modifier.testTag("studio_recent_section"),
                    trailing = {
                        TextButton(
                            onClick = onOpenRecentExports,
                            modifier = Modifier.testTag("studio_recent_see_all")
                        ) {
                            Text("See all")
                        }
                    }
                )
                Text(
                    text = "Last 10 MP3 exports & this session",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("studio_recent_scope")
                )
            }
            if (activeTasks.isNotEmpty()) {
                item {
                    val primary = activeTasks.first()
                    LexiCard(
                        onClick = onOpenRecentExports,
                        modifier = Modifier.testTag("studio_active_export_banner")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BookWaveformParticleMark(size = 32.dp, active = true)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (activeTasks.size == 1) {
                                        "${primary.phase.label}: ${primary.title}"
                                    } else {
                                        "${activeTasks.size} exports active"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val detail = primary.progressPercent?.let { "$it%" }
                                    ?: primary.statusDetail
                                if (detail.isNotBlank()) {
                                    Text(
                                        text = detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "View active exports"
                            )
                        }
                    }
                }
            }
            if (recentExports.isEmpty() && activeTasks.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.studio_recent_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(recentExports.take(3), key = { "recent_${it.id}" }) { record ->
                    ExportRecordCard(
                        record = record,
                        onOpenPlayer = onOpenPlayer,
                        modifier = Modifier.testTag("studio_recent_row_${record.id}")
                    )
                }
            }
        }
        }
    }

    if (pickerOpen) {
        val isEditedTermsPicker = pendingAction == "edited-terms"
        ModalBottomSheet(
            onDismissRequest = { pickerOpen = false },
            sheetState = sheetState
        ) {
            StudioBookPicker(
                books = books,
                showEditedTermsCounts = isEditedTermsPicker,
                editedTermCounts = editedTermCounts,
                onOpenBook = { bookId ->
                    pickerOpen = false
                    if (isEditedTermsPicker) {
                        managingEditedTermsBookId = bookId
                    } else {
                        onOpenBook(bookId, pendingAction)
                    }
                },
                onOpenLibrary = {
                    pickerOpen = false
                    onOpenLibrary()
                }
            )
        }
    }

    managingEditedTermsBookId?.let { targetBookId ->
        BookEditedTermsManagerSheet(
            bookId = targetBookId,
            onExportCopy = { id ->
                managingEditedTermsBookId = null
                onExportEditedBook(id)
            },
            onDismiss = { managingEditedTermsBookId = null }
        )
    }
}

@Composable
private fun StudioTile(
    icon: ImageVector,
    title: String,
    body: String,
    testTag: String,
    onClick: () -> Unit
) {
    LexiCard(
        modifier = Modifier.testTag(testTag),
        onClick = onClick,
        flat = true
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(chromeSpace(8,12)))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun StudioBookPicker(
    books: List<BookEntity>,
    showEditedTermsCounts: Boolean = false,
    editedTermCounts: Map<Long, Int> = emptyMap(),
    onOpenBook: (Long) -> Unit,
    onOpenLibrary: () -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredBooks = remember(books, searchQuery) {
        filterStudioBooks(books, searchQuery)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp)
    ) {
        Text(
            text = stringResource(R.string.studio_pick_book_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(8.dp))
        if (books.isEmpty()) {
            Text(
                text = stringResource(R.string.studio_pick_book_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("studio_picker_empty_library")
            )
            Spacer(Modifier.height(12.dp))
            Box(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    onClick = onOpenLibrary,
                    modifier = Modifier.testTag("studio_picker_go_library")
                ) {
                    Text(stringResource(R.string.studio_pick_book_library))
                }
            }
        } else {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.testTag("studio_picker_search_clear")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
                placeholder = { Text("Search title or author") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("studio_picker_search")
            )
            Spacer(Modifier.height(8.dp))
            if (filteredBooks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp)
                        .testTag("studio_picker_search_empty"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "No books match \"${searchQuery.trim()}\".",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier.testTag("studio_picker_search_empty_clear")
                    ) {
                        Text("Clear search")
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(items = filteredBooks, key = { it.id }) { book ->
                        val meta = remember(book.author, book.chapterCount, showEditedTermsCounts, editedTermCounts[book.id]) {
                            if (showEditedTermsCounts) {
                                val count = editedTermCounts[book.id] ?: 0
                                listOf(book.author.trim(), "Edited terms ($count)")
                                    .filter { it.isNotBlank() }
                                    .joinToString(" • ")
                            } else {
                                formatStudioBookMeta(book.author, book.chapterCount)
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenBook(book.id) }
                                .padding(vertical = 8.dp)
                                .testTag("studio_picker_book_${book.id}")
                        ) {
                            BookCoverImage(
                                coverPath = book.coverPath,
                                title = book.title,
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(60.dp)
                                    .clip(RoundedCornerShape(6.dp))
                            )
                            Spacer(Modifier.width(chromeSpace(8,12)))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = book.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (meta.isNotBlank()) {
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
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
