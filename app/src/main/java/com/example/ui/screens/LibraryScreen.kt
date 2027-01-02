package com.example.ui.screens

import com.example.ui.theme.chromeSpace
import com.example.ui.theme.chromeAppBarHeight

import android.content.Intent
import android.widget.Toast
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.FileProvider
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.epub.EpubParser
import com.example.data.db.BookEntity
import com.example.data.db.LibrarySortOption
import com.example.data.db.ShelfEntity
import com.example.ui.LibraryViewModel
import com.example.ui.components.readerLibraryBackdrop
import com.example.ui.components.DelayedCenteredParticleLoader
import com.example.ui.components.LexiBookCard
import com.example.ui.components.LexiBookRow
import com.example.ui.components.LexiChip
import com.example.ui.components.LexiEmptyState
import com.example.ui.components.LexiPullToRefreshBox
import com.example.data.repo.WholeBookCastStateHolder
import com.example.ui.components.LexiProgressRow
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * S1 — Library (home), section 8.1.
 *
 * Phase 2 restructures the screen and nothing else: every LibraryViewModel call the old
 * screen made is still made here, with the same arguments, and every dialog it owned
 * (create shelf, long-press actions, shelf picker, duplicate import, delete) is kept
 * verbatim. What changed is the surface: one app bar, one search field, one filter and
 * sort bar, the three chip rows gone into a single filter sheet, Continue reading above
 * the grid, and one "Your books" section instead of "Recent Books" plus "All Books".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenBook: (Long) -> Unit,
    onNavigateToFolders: () -> Unit,
    onOpenBookDetails: (Long) -> Unit = {},
    onOpenAudiobook: (Long) -> Unit = {},
    onCreateAudiobook: (BookEntity) -> Unit = {},
    onExportEditedBook: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // The whole-book character scan is started from this screen and observed here, so the
    // reader can be left alone while it runs.
    val wholeBookScan by WholeBookCastStateHolder.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val books by viewModel.libraryBooks.collectAsStateWithLifecycle()
    val recentBooks by viewModel.recentBooks.collectAsStateWithLifecycle()
    val audiobooks by viewModel.audiobooks.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val shelves by viewModel.shelves.collectAsStateWithLifecycle()
    val distinctLanguages by viewModel.distinctLanguages.collectAsStateWithLifecycle()
    val totalCount by viewModel.totalBookCount.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedFolder by viewModel.selectedFolderFilter.collectAsStateWithLifecycle()
    val selectedShelfId by viewModel.selectedShelfId.collectAsStateWithLifecycle()
    val progressFilter by viewModel.progressFilter.collectAsStateWithLifecycle()
    val languageFilter by viewModel.languageFilter.collectAsStateWithLifecycle()
    val showHidden by viewModel.showHidden.collectAsStateWithLifecycle()
    val favoritesOnly by viewModel.favoritesOnly.collectAsStateWithLifecycle()
    val sortOption by viewModel.sortOption.collectAsStateWithLifecycle()
    val isGridView by viewModel.isGridView.collectAsStateWithLifecycle()
    val gridColumns by viewModel.gridColumns.collectAsStateWithLifecycle()
    val showLibraryFolders by viewModel.showLibraryFolders.collectAsStateWithLifecycle()
    val libraryTexture by viewModel.libraryTexture.collectAsStateWithLifecycle()
    val hasLoadedLibrary by viewModel.hasLoadedLibrary.collectAsStateWithLifecycle()
    val scanProgress by viewModel.scanProgress.collectAsStateWithLifecycle()
    // Global library count, not the current search/filter results. In a hidden
    // books view, a displayed book still means the compact actions are useful.
    val hasBooks = totalCount > 0 || books.isNotEmpty() || recentBooks.isNotEmpty()
    val continueBook = latestOpenedLibraryBook(recentBooks)

    var showSearch by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showAddMenu by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    // Set when the picked file is already indexed from a folder the user added.
    var pendingDuplicateUri by remember { mutableStateOf<Uri?>(null) }
    var duplicateTitle by remember { mutableStateOf("") }
    var duplicateFolder by remember { mutableStateOf("") }
    var showNewShelfDialog by remember { mutableStateOf(false) }
    var newShelfName by remember { mutableStateOf("") }
    var selectedBookForAction by remember { mutableStateOf<BookEntity?>(null) }
    var bookToDeleteConfirm by remember { mutableStateOf<BookEntity?>(null) }
    var showShelfPickerForBook by remember { mutableStateOf<BookEntity?>(null) }
    var shelfToDelete by remember { mutableStateOf<ShelfEntity?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Draft filters: the sheet edits these, and only Apply pushes them into the
    // ViewModel, so the list never jumps under the user's finger (8.1).
    var draftProgress by remember { mutableStateOf<String?>(null) }
    var draftShelfId by remember { mutableStateOf<Long?>(null) }
    var draftFolder by remember { mutableStateOf<String?>(null) }
    var draftLanguage by remember { mutableStateOf<String?>(null) }
    var draftShowHidden by remember { mutableStateOf(false) }
    var draftFavoritesOnly by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.addSafFolder(uri)
    }

    val singleEpubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.findImportDuplicate(uri) { existing ->
                if (existing == null) {
                    viewModel.importSingleEpub(
                        uri = uri,
                        onRejected = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                    ) { bookId ->
                        onOpenBook(bookId)
                    }
                } else {
                    duplicateTitle = existing.title
                    duplicateFolder = existing.parentFolderName.ifBlank { "a watched folder" }
                    pendingDuplicateUri = uri
                }
            }
        }
    }

    val isUnfiltered = searchQuery.isBlank() &&
        selectedFolder == null &&
        selectedShelfId == null &&
        progressFilter == null &&
        languageFilter == null &&
        !showHidden && !favoritesOnly

    val activeFilterCount = listOfNotNull(
        progressFilter,
        selectedShelfId,
        selectedFolder,
        languageFilter,
        true.takeIf { showHidden },
        true.takeIf { favoritesOnly }
    ).size

    fun openFilters() {
        draftProgress = progressFilter
        draftShelfId = selectedShelfId
        draftFolder = selectedFolder
        draftLanguage = languageFilter
        draftShowHidden = showHidden
        draftFavoritesOnly = favoritesOnly
        showFilterSheet = true
    }

    fun applyFilters() {
        viewModel.setProgressFilter(draftProgress)
        viewModel.setShelfFilter(draftShelfId)
        viewModel.setFolderFilter(draftFolder)
        viewModel.setLanguageFilter(draftLanguage)
        viewModel.setShowHidden(draftShowHidden)
        viewModel.setFavoritesOnly(draftFavoritesOnly)
        showFilterSheet = false
    }

    fun clearAllFilters() {
        viewModel.setSearchQuery("")
        viewModel.setProgressFilter(null)
        viewModel.setShelfFilter(null)
        viewModel.setFolderFilter(null)
        viewModel.setLanguageFilter(null)
        viewModel.setShowHidden(false)
        viewModel.setFavoritesOnly(false)
    }

    Scaffold(
        modifier = modifier.readerLibraryBackdrop(libraryTexture),
        containerColor = if(libraryTexture.enabled) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                expandedHeight = chromeAppBarHeight(),
                title = {
                    Text(
                        text = stringResource(R.string.library_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                actions = {
                    IconButton(
                        onClick = {
                            showSearch = !showSearch
                            if (!showSearch) viewModel.setSearchQuery("")
                        }
                    ) {
                        Icon(
                            imageVector = if (showSearch) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = stringResource(R.string.cd_search)
                        )
                    }
                    if (hasBooks) {
                        IconButton(
                            onClick = { showAddMenu = true },
                            modifier = Modifier.testTag("add_folder_fab")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = stringResource(R.string.library_add_books)
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { showOverflow = true }) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.cd_more_options)
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_refresh)) },
                                leadingIcon = {
                                    Icon(Icons.Default.Sync, contentDescription = null)
                                },
                                onClick = {
                                    showOverflow = false
                                    viewModel.scanDeviceForEpubs()
                                    viewModel.syncNow()
                                },
                                modifier = Modifier.testTag("sync_library_button")
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_find_device)) },
                                leadingIcon = {
                                    Icon(Icons.Default.Search, contentDescription = null)
                                },
                                onClick = {
                                    showOverflow = false
                                    viewModel.scanDeviceForEpubs()
                                },
                                modifier = Modifier.testTag("scan_device_epubs_chip")
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_book_folders)) },
                                leadingIcon = {
                                    Icon(Icons.Default.Folder, contentDescription = null)
                                },
                                onClick = {
                                    showOverflow = false
                                    onNavigateToFolders()
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (isGridView) R.string.library_view_list
                                            else R.string.library_view_grid
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isGridView) {
                                            Icons.AutoMirrored.Filled.ViewList
                                        } else {
                                            Icons.Default.GridView
                                        },
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    viewModel.toggleGridView()
                                    showOverflow = false
                                },
                                modifier = Modifier.testTag("toggle_grid_list_button")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "List view",
                                        fontWeight = if (!isGridView) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    if (isGridView) viewModel.toggleGridView()
                                    showOverflow = false
                                },
                                modifier = Modifier.testTag("view_mode_list")
                            )
                            HorizontalDivider()
                            (2..5).forEach { cols ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Grid · $cols columns",
                                            fontWeight = if (isGridView && gridColumns == cols) {
                                                FontWeight.Bold
                                            } else {
                                                FontWeight.Normal
                                            }
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Default.GridView, contentDescription = null)
                                    },
                                    trailingIcon = if (isGridView && gridColumns == cols) {
                                        { Icon(Icons.Default.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        if (!isGridView) viewModel.toggleGridView()
                                        viewModel.setGridColumns(cols)
                                        showOverflow = false
                                    },
                                    modifier = Modifier.testTag("view_mode_grid_$cols")
                                )
                            }
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            if (hasBooks) {
                LibraryContinueAction(continueBook, onOpenBook)
            } else {
                ExtendedFloatingActionButton(
                    onClick = { showAddMenu = true },
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.library_add_books)) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = MaterialTheme.shapes.medium,
                    elevation = androidx.compose.material3.FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                    modifier = Modifier.testTag("add_folder_fab")
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedVisibility(visible = showSearch || searchQuery.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { viewModel.setSearchQuery(it) },
                    placeholder = { Text(stringResource(R.string.library_search_placeholder)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("library_search_input")
                )
            }

            AnimatedVisibility(visible = wholeBookScan.isRunning) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("library_character_scan_progress")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Finding the characters in ${wholeBookScan.bookTitle}",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    if (wholeBookScan.phaseLabel.isNotBlank()) {
                                        append(wholeBookScan.phaseLabel)
                                        append(" · ")
                                    }
                                    append(wholeBookScan.progressLabel)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        TextButton(
                            onClick = { viewModel.cancelWholeBookScan() },
                            modifier = Modifier.testTag("library_character_scan_cancel")
                        ) { Text("Cancel") }
                    }
                }
            }

            AnimatedVisibility(visible = scanProgress.isScanning) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("library_scan_progress")
                ) {
                    LexiProgressRow(
                        label = stringResource(R.string.library_scanning),
                        caption = buildString {
                            append("${scanProgress.scannedFiles} files · ${scanProgress.newlyIndexed} indexed")
                            if (scanProgress.currentFolderName.isNotBlank()) {
                                append(" · ")
                                append(scanProgress.currentFolderName)
                            }
                        },
                        fraction = null
                    )
                }
            }

            if (recentBooks.isNotEmpty() && isUnfiltered) {
                ContinueReadingSection(
                    recentBooks = recentBooks.take(6),
                    onOpenBook = onOpenBook,
                    onLongPressBook = { selectedBookForAction = it }
                )
            }

            FilterSortBar(
                activeFilterCount = activeFilterCount,
                sortLabel = sortOption.label,
                onOpenFilters = { openFilters() },
                onOpenSort = { showSortMenu = true },
                sortMenu = {
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }
                    ) {
                        LibrarySortOption.entries.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = option.label,
                                        fontWeight = if (option == sortOption) {
                                            FontWeight.Bold
                                        } else {
                                            FontWeight.Normal
                                        }
                                    )
                                },
                                trailingIcon = if (option == sortOption) {
                                    { Icon(Icons.Default.Check, contentDescription = null) }
                                } else {
                                    null
                                },
                                onClick = {
                                    viewModel.setSortOption(option)
                                    showSortMenu = false
                                }
                            )
                        }
                    }
                }
            )

            if (activeFilterCount > 0 || searchQuery.isNotBlank()) {
                ActiveFilterRow(
                    progressFilter = progressFilter,
                    shelfName = shelves.firstOrNull { it.id == selectedShelfId }?.name,
                    folderName = folders.firstOrNull { it.uriOrPath == selectedFolder }?.displayName,
                    languageFilter = languageFilter,
                    showHidden = showHidden,
                    favoritesOnly = favoritesOnly,
                    onClearFavorites = { viewModel.setFavoritesOnly(false) },
                    searchQuery = searchQuery,
                    onClearProgress = { viewModel.setProgressFilter(null) },
                    onClearShelf = { viewModel.setShelfFilter(null) },
                    onClearFolder = { viewModel.setFolderFilter(null) },
                    onClearLanguage = { viewModel.setLanguageFilter(null) },
                    onClearHidden = { viewModel.setShowHidden(false) },
                    onClearSearch = { viewModel.setSearchQuery("") }
                )
            }

            if (books.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.library_your_books),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = stringResource(R.string.library_book_count, books.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            LexiPullToRefreshBox(
                isRefreshing = scanProgress.isScanning,
                onRefresh = {
                    viewModel.scanDeviceForEpubs()
                    viewModel.syncNow()
                },
                modifier = Modifier.weight(1f)
            ) {
                if (!hasLoadedLibrary || (books.isEmpty() && scanProgress.isScanning)) {
                    val scanDetail = if (scanProgress.isScanning) {
                        buildString {
                            append("${scanProgress.scannedFiles} files · ${scanProgress.newlyIndexed} indexed")
                            if (scanProgress.currentFolderName.isNotBlank()) {
                                append(" · ")
                                append(scanProgress.currentFolderName)
                            }
                        }
                    } else null
                    DelayedCenteredParticleLoader(
                        isLoading = true,
                        label = if (scanProgress.isScanning) stringResource(R.string.library_scanning) else "Loading library…",
                        detail = scanDetail,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (books.isEmpty() && !scanProgress.isScanning) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isUnfiltered && totalCount == 0) {
                            EmptyLibrary(
                                onAddBooks = { showAddMenu = true },
                                onOpenFolders = onNavigateToFolders
                            )
                        } else {
                            val trimmedQuery = searchQuery.trim()
                            val noMatchBody = buildLibraryNoMatchBody(trimmedQuery, activeFilterCount)
                            val hasQuery = trimmedQuery.isNotBlank()
                            val hasFilters = activeFilterCount > 0
                            LexiEmptyState(
                                icon = Icons.Default.Search,
                                title = stringResource(R.string.library_no_match_title),
                                body = noMatchBody,
                                primaryLabel = if (hasQuery) "Clear search" else stringResource(R.string.library_clear_filters),
                                onPrimary = if (hasQuery) {
                                    { viewModel.setSearchQuery("") }
                                } else {
                                    { clearAllFilters() }
                                },
                                secondaryLabel = if (hasQuery && hasFilters) {
                                    stringResource(R.string.library_clear_filters)
                                } else {
                                    null
                                },
                                onSecondary = if (hasQuery && hasFilters) {
                                    { clearAllFilters() }
                                } else {
                                    null
                                }
                            )
                        }
                    }
                } else if (isGridView) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridColumns.coerceIn(2, 5)),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(chromeSpace(10,14)),
                        verticalArrangement = Arrangement.spacedBy(chromeSpace(12,18)),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(books, key = { it.id }) { book ->
                            Box(modifier = Modifier.testTag("book_card_${book.id}")) {
                                LexiBookCard(
                                    title = book.title,
                                    author = book.author,
                                    progressPercent = book.progressPercent,
                                    isFinished = book.isFinished,
                                    compact = gridColumns >= 4,
                                    cover = { coverModifier ->
                                        BookCoverImage(
                                            coverPath = book.coverPath,
                                            title = book.title,
                                            isFinished = false,
                                            modifier = coverModifier
                                        )
                                    },
                                    onClick = { onOpenBook(book.id) },
                                    onLongClick = { selectedBookForAction = book },
                                    modifier = Modifier.testTag("library_book_card_${book.id}")
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(books, key = { it.id }) { book ->
                            Box(modifier = Modifier.testTag("book_list_card_${book.id}")) {
                                LexiBookRow(
                                    title = book.title,
                                    author = book.author,
                                    progressPercent = book.progressPercent,
                                    isFinished = book.isFinished,
                                    cover = { coverModifier ->
                                        BookCoverImage(
                                            coverPath = book.coverPath,
                                            title = book.title,
                                            isFinished = false,
                                            modifier = coverModifier
                                        )
                                    },
                                    onClick = { onOpenBook(book.id) },
                                    onLongClick = { selectedBookForAction = book },
                                    modifier = Modifier.testTag("library_book_card_${book.id}")
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Add books: exactly two ways in (8.1).
    if (showAddMenu) {
        ModalBottomSheet(
            onDismissRequest = { showAddMenu = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
                    .testTag("library_add_menu")
            ) {
                Text(
                    text = stringResource(R.string.library_add_books),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.library_add_import)) },
                    supportingContent = { Text("EPUB or text conversion from UTF-8/UTF-16 TXT and FB2, or classic DRM-free MOBI. Converted books retain text and basic formatting, not illustrations or complex styling.") },
                    leadingContent = {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                    },
                    modifier = Modifier
                        .clickable {
                            showAddMenu = false
                            singleEpubLauncher.launch(arrayOf("*/*"))
                        }
                        .testTag("library_add_open_epub")
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.library_add_folder)) },
                    supportingContent = { Text("Every EPUB in a folder, kept in sync.") },
                    leadingContent = {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = null)
                    },
                    modifier = Modifier
                        .clickable {
                            showAddMenu = false
                            folderPickerLauncher.launch(null)
                        }
                        .testTag("library_add_folder")
                )
            }
        }
    }

    // One filter sheet replaces the three chip rows (8.1).
    if (showFilterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
                    .testTag("filter_sheet")
            ) {
                Text(
                    text = stringResource(R.string.library_filters_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                FilterSectionTitle(stringResource(R.string.library_progress_section))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val progressItems = listOf(
                        null to stringResource(R.string.library_all_progress),
                        "NOT_STARTED" to stringResource(R.string.library_progress_not_started),
                        "IN_PROGRESS" to stringResource(R.string.library_progress_in_progress),
                        "FINISHED" to stringResource(R.string.book_finished)
                    )
                    progressItems.forEach { (code, label) ->
                        LexiChip(
                            selected = draftProgress == code,
                            label = label,
                            onClick = { draftProgress = code },
                            modifier = Modifier.testTag("filter_progress_${code ?: "all"}")
                        )
                    }
                }

                FilterSectionTitle(stringResource(R.string.library_shelf_section))
                FilterRadioRow(
                    label = stringResource(R.string.library_all_books),
                    selected = draftShelfId == null,
                    onClick = { draftShelfId = null },
                    rowTag = "shelf_all_books",
                    controlTag = "filter_shelf_all"
                )
                shelves.forEach { shelf: ShelfEntity ->
                    FilterRadioRow(
                        label = shelf.name,
                        selected = draftShelfId == shelf.id,
                        onClick = { draftShelfId = shelf.id },
                        controlTag = "filter_shelf_${shelf.id}",
                        trailing = {
                            IconButton(
                                onClick = { shelfToDelete = shelf },
                                modifier = Modifier.testTag("shelf_delete_${shelf.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Delete shelf ${shelf.name}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    )
                }
                TextButton(
                    onClick = { showNewShelfDialog = true },
                    modifier = Modifier.testTag("new_shelf_button")
                ) {
                    Text(stringResource(R.string.library_new_shelf))
                }

                if (showLibraryFolders && folders.isNotEmpty()) {
                    FilterSectionTitle(stringResource(R.string.library_folder_section))
                    FilterRadioRow(
                        label = stringResource(R.string.library_all_folders),
                        selected = draftFolder == null,
                        onClick = { draftFolder = null },
                        controlTag = "filter_folder_all"
                    )
                    folders.forEach { folder ->
                        FilterRadioRow(
                            label = "${folder.displayName} (${folder.bookCount})",
                            selected = draftFolder == folder.uriOrPath,
                            onClick = { draftFolder = folder.uriOrPath },
                            controlTag = "filter_folder_${folder.uriOrPath}"
                        )
                    }
                }

                if (distinctLanguages.isNotEmpty()) {
                    FilterSectionTitle(stringResource(R.string.library_language_section))
                    FilterRadioRow(
                        label = stringResource(R.string.library_all_languages),
                        selected = draftLanguage == null,
                        onClick = { draftLanguage = null },
                        controlTag = "filter_language_chip"
                    )
                    distinctLanguages.forEach { lang ->
                        FilterRadioRow(
                            label = lang.uppercase(),
                            selected = draftLanguage == lang,
                            onClick = { draftLanguage = lang },
                            controlTag = "filter_language_$lang"
                        )
                    }
                }

                Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text("Favorites only",style=MaterialTheme.typography.bodyLarge,modifier=Modifier.weight(1f))
                    Switch(checked=draftFavoritesOnly,onCheckedChange={draftFavoritesOnly=it},modifier=Modifier.testTag("filter_favorites"))
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.library_hidden_switch),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = draftShowHidden,
                        onCheckedChange = { draftShowHidden = it },
                        modifier = Modifier.testTag("filter_hidden_chip")
                    )
                }

                Spacer(Modifier.height(16.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(
                        onClick = {
                            draftProgress = null
                            draftShelfId = null
                            draftFolder = null
                            draftLanguage = null
                            draftShowHidden = false
                            draftFavoritesOnly = false
                        },
                        modifier = Modifier.testTag("filter_clear_all")
                    ) {
                        Text(stringResource(R.string.library_clear_all))
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { applyFilters() },
                        modifier = Modifier.testTag("filter_apply")
                    ) {
                        Text(stringResource(R.string.library_show_books))
                    }
                }
            }
        }
    }

    // Create Shelf Dialog
    if (showNewShelfDialog) {
        AlertDialog(
            onDismissRequest = {
                showNewShelfDialog = false
                newShelfName = ""
            },
            title = { Text("Create New Shelf") },
            text = {
                OutlinedTextField(
                    value = newShelfName,
                    onValueChange = { newShelfName = it },
                    label = { Text("Shelf Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("new_shelf_name_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createShelf(newShelfName)
                        newShelfName = ""
                        showNewShelfDialog = false
                    },
                    enabled = newShelfName.isNotBlank(),
                    modifier = Modifier.testTag("confirm_create_shelf_button")
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showNewShelfDialog = false
                        newShelfName = ""
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // Book Long-Press Action Sheet
    val actionBook = selectedBookForAction
    if (actionBook != null) {
        ModalBottomSheet(
            onDismissRequest = { selectedBookForAction = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Text(
                        text = actionBook.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(actionBook.author)
                            if (actionBook.language.isNotBlank()) append(" • ${actionBook.language.uppercase()}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                // The hub for one book, then the actions that also live there (8.4).
                ListItem(
                    headlineContent = { Text("Book details") },
                    supportingContent = { Text("Cover, progress, rules and book actions") },
                    leadingContent = { Icon(Icons.Default.Info, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            val id = actionBook.id
                            selectedBookForAction = null
                            onOpenBookDetails(id)
                        }
                        .testTag("book_action_open_details")
                )

                ListItem(
                    headlineContent = { Text("Read") },
                    supportingContent = { Text("Open at your last position") },
                    leadingContent = {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                    },
                    modifier = Modifier
                        .clickable {
                            val id = actionBook.id
                            selectedBookForAction = null
                            onOpenBook(id)
                        }
                        .testTag("book_action_read")
                )

                // Shares the EPUB itself, not a link and not the edited copy: the file the reader
                // imported, copied into the share cache so the FileProvider can hand it out.
                ListItem(
                    headlineContent = { Text("Share book file") },
                    supportingContent = { Text("Send the EPUB to another app or device") },
                    leadingContent = { Icon(Icons.Default.Share, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            val book = actionBook
                            selectedBookForAction = null
                            scope.launch {
                                val file = withContext(Dispatchers.IO) {
                                    EpubParser.copyBookForSharing(
                                        context = context,
                                        fileKey = book.fileKey,
                                        isDirectPath = book.isDirectPath,
                                        title = book.title
                                    )
                                }
                                if (file == null) {
                                    Toast.makeText(
                                        context,
                                        "This book's file could not be read.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                } else {
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file
                                    )
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/epub+zip"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, book.title)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share book"))
                                }
                            }
                        }
                        .testTag("book_action_share_file")
                )

                // Analysis is an explicit action, never a side effect of opening the menu:
                // this row only starts the scan when it is tapped, and only for this book.
                ListItem(
                    headlineContent = { Text("Analyse characters in book") },
                    supportingContent = {
                        Text(
                            when {
                                wholeBookScan.isRunning && wholeBookScan.bookId == actionBook.id ->
                                    "Analysing · ${wholeBookScan.progressLabel}"
                                else ->
                                    "Find who speaks, in every chapter. Nothing is scanned until you tap this."
                            }
                        )
                    },
                    leadingContent = {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null)
                    },
                    modifier = Modifier
                        .clickable {
                            selectedBookForAction = null
                            viewModel.startWholeBookScan(actionBook)
                        }
                        .testTag("book_action_analyse_characters")
                )

                val linkedAudiobook = audiobooks.firstOrNull { it.sourceEpubKey == actionBook.fileKey }
                ListItem(
                    headlineContent = {
                        Text(if (linkedAudiobook != null) "Listen" else "Create audiobook")
                    },
                    supportingContent = {
                        Text(
                            if (linkedAudiobook != null) {
                                "Open the audiobook for this book"
                            } else {
                                "Turn this book into MP3 chapters"
                            }
                        )
                    },
                    leadingContent = { Icon(Icons.Default.Headphones, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            selectedBookForAction = null
                            if (linkedAudiobook != null) {
                                onOpenAudiobook(linkedAudiobook.id)
                            } else {
                                onCreateAudiobook(actionBook)
                            }
                        }
                        .testTag("book_action_play_or_create")
                )

                ListItem(
                    headlineContent = { Text("Export edited book") },
                    supportingContent = { Text("Save a copy with your rules applied") },
                    leadingContent = {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                    },
                    modifier = Modifier
                        .clickable {
                            val id = actionBook.id
                            selectedBookForAction = null
                            onExportEditedBook(id)
                        }
                        .testTag("book_action_export_edited_epub")
                )

                ListItem(
                    headlineContent = { Text("Add to shelf") },
                    supportingContent = {
                        val currentShelf = shelves.firstOrNull { it.id == actionBook.shelfId }?.name ?: "None"
                        Text("Current shelf: $currentShelf")
                    },
                    leadingContent = { Icon(Icons.Default.Bookmarks, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            showShelfPickerForBook = actionBook
                            selectedBookForAction = null
                        }
                        .testTag("book_action_add_to_shelf")
                )

                val isMarkedDone = actionBook.isFinished || actionBook.progressPercent >= 0.99f
                ListItem(
                    headlineContent = {
                        Text(if (isMarkedDone) "Mark as unread" else "Mark as finished")
                    },
                    leadingContent = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                    modifier = Modifier
                        .clickable {
                            viewModel.setBookFinished(actionBook.id, !isMarkedDone)
                            selectedBookForAction = null
                        }
                        .testTag("book_action_toggle_finished")
                )

                ListItem(
                    headlineContent = {
                        Text(if (actionBook.isHidden) "Show in library" else "Hide from library")
                    },
                    leadingContent = {
                        Icon(
                            if (actionBook.isHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier
                        .clickable {
                            viewModel.setBookHidden(actionBook.id, !actionBook.isHidden)
                            selectedBookForAction = null
                        }
                        .testTag("book_action_toggle_hidden")
                )

                ListItem(
                    headlineContent = {
                        Text("Delete book", color = MaterialTheme.colorScheme.error)
                    },
                    leadingContent = {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    modifier = Modifier
                        .clickable {
                            bookToDeleteConfirm = actionBook
                            selectedBookForAction = null
                        }
                        .testTag("book_action_delete")
                )
            }
        }
    }

    // Shelf Assignment Dialog
    val shelfTargetBook = showShelfPickerForBook
    if (shelfTargetBook != null) {
        AlertDialog(
            onDismissRequest = { showShelfPickerForBook = null },
            title = { Text("Select Shelf") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ListItem(
                        headlineContent = { Text("No Shelf (All Books Only)") },
                        trailingContent = if (shelfTargetBook.shelfId == 0L) {
                            { Icon(Icons.Default.Check, contentDescription = null) }
                        } else {
                            null
                        },
                        modifier = Modifier.clickable {
                            viewModel.assignBookToShelf(shelfTargetBook.id, 0L)
                            showShelfPickerForBook = null
                        }
                    )
                    shelves.forEach { shelf: ShelfEntity ->
                        ListItem(
                            headlineContent = { Text(shelf.name) },
                            trailingContent = if (shelfTargetBook.shelfId == shelf.id) {
                                { Icon(Icons.Default.Check, contentDescription = null) }
                            } else {
                                null
                            },
                            modifier = Modifier.clickable {
                                viewModel.assignBookToShelf(shelfTargetBook.id, shelf.id)
                                showShelfPickerForBook = null
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showShelfPickerForBook = null
                        showNewShelfDialog = true
                    }
                ) {
                    Text("+ New Shelf")
                }
            },
            dismissButton = {
                TextButton(onClick = { showShelfPickerForBook = null }) {
                    Text("Close")
                }
            }
        )
    }

    // Importing a file that a watched folder already indexed. The user decides:
    // a second copy, or a refresh of what is there.
    val duplicateUri = pendingDuplicateUri
    if (duplicateUri != null) {
        AlertDialog(
            onDismissRequest = { pendingDuplicateUri = null },
            title = { Text("Already in your library") },
            text = {
                Text(
                    "\"$duplicateTitle\" is already indexed from \"$duplicateFolder\".\n\n" +
                        "Adding it again puts a second copy in your library. If you only wanted " +
                        "to pick up changes to that file, refresh the library instead."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDuplicateUri = null
                        viewModel.importSingleEpub(
                            uri = duplicateUri,
                            allowIntentionalDuplicate = true,
                            onRejected = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                        ) { bookId -> onOpenBook(bookId) }
                    },
                    modifier = Modifier.testTag("duplicate_import_add_anyway")
                ) { Text("Add anyway") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            pendingDuplicateUri = null
                            viewModel.syncNow()
                        },
                        modifier = Modifier.testTag("duplicate_import_refresh")
                    ) { Text("Refresh library") }
                    TextButton(
                        onClick = { pendingDuplicateUri = null },
                        modifier = Modifier.testTag("duplicate_import_cancel")
                    ) { Text("Cancel") }
                }
            }
        )
    }

    // Deleting a shelf never deletes books; say so, because that is the fear (8.2).
    val delShelf = shelfToDelete
    if (delShelf != null) {
        AlertDialog(
            onDismissRequest = { shelfToDelete = null },
            title = { Text("Delete \"${delShelf.name}\"?") },
            text = { Text("The books on this shelf stay in your library.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (draftShelfId == delShelf.id) draftShelfId = null
                        viewModel.deleteShelf(delShelf.id)
                        shelfToDelete = null
                    },
                    modifier = Modifier.testTag("shelf_delete_confirm")
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { shelfToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete Book Confirmation Dialog (Two Choices: Remove from Library vs Delete EPUB File)
    val delBook = bookToDeleteConfirm
    if (delBook != null) {
        AlertDialog(
            onDismissRequest = { bookToDeleteConfirm = null },
            icon = {
                Icon(
                    Icons.Default.DeleteForever,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Delete \"${delBook.title}\"?") },
            text = {
                Text(
                    "Choose whether to only remove this book from the LexiVoice library index, or also permanently delete the EPUB file from storage."
                )
            },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            viewModel.deleteBook(delBook, deleteFilePermanently = true)
                            bookToDeleteConfirm = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("delete_book_permanently_button")
                    ) {
                        Text("Delete the file from this device")
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.deleteBook(delBook, deleteFilePermanently = false)
                            bookToDeleteConfirm = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("remove_book_from_library_button")
                    ) {
                        Text("Remove from library")
                    }
                    TextButton(
                        onClick = { bookToDeleteConfirm = null },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cancel_delete_book_button")
                    ) {
                        Text("Cancel")
                    }
                }
            },
            // The two choices are full-width buttons stacked in the confirm slot, so
            // a dismiss button in the dialog's own row would be laid out beside them
            // and drawn on top of the second one. Cancel is the third button instead.
            dismissButton = null
        )
    }
}

/** Keep the ordinary open-book route so persisted viewport/speech state remains authoritative. */
@Composable
internal fun LibraryContinueAction(continueBook: BookEntity?, onContinue: (Long) -> Unit) {
    Column(horizontalAlignment = Alignment.End) {
        if (continueBook == null) {
            Text(
                text = stringResource(R.string.library_continue_empty_hint),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("library_continue_hint")
            )
        }
        Button(
            onClick = { continueBook?.let { onContinue(it.id) } },
            enabled = continueBook != null,
            shape = MaterialTheme.shapes.medium,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            modifier = Modifier.heightIn(min = 56.dp).testTag("library_continue_button")
        ) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.library_continue))
        }
    }
}

/** The quick Continue action follows the global EPUB reading history, never a search result.
 * Keep the existing hidden/alias-hidden exclusion and don't promote unopened books. */
internal fun latestOpenedLibraryBook(recentBooks: List<BookEntity>): BookEntity? =
    recentBooks.asSequence()
        .filter { it.lastOpenedAt > 0 && !it.isHidden && !it.isAliasHidden }
        .maxWithOrNull(compareBy<BookEntity> { it.lastOpenedAt }.thenBy { it.id })

/** Continue reading: up to six books, hidden entirely when nothing has been opened. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueReadingSection(
    recentBooks: List<BookEntity>,
    onOpenBook: (Long) -> Unit,
    onLongPressBook: (BookEntity) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("library_continue_section")
    ) {
        Text(
            text = stringResource(R.string.library_continue_reading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(chromeSpace(8,12)),
            modifier = Modifier.padding(bottom = chromeSpace(6,12))
        ) {
            items(recentBooks, key = { "recent_${it.id}" }) { book ->
                Row(
                    modifier = Modifier
                        .width(chromeSpace(214,248))
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .combinedClickable(
                            onClick = { onOpenBook(book.id) },
                            onLongClick = { onLongPressBook(book) }
                        )
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BookCoverImage(
                        coverPath = book.coverPath,
                        title = book.title,
                        isFinished = book.isFinished,
                        modifier = Modifier
                            .width(chromeSpace(54,64))
                            .aspectRatio(0.72f)
                            .clip(MaterialTheme.shapes.extraSmall)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${(book.progressPercent * 100f).roundToInt()}% · Ch ${book.currentChapterIndex + 1}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { book.progressPercent.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/** One row: Filters, Sort, and nothing else permanently on screen (8.1). */
@Composable
private fun FilterSortBar(
    activeFilterCount: Int,
    sortLabel: String,
    onOpenFilters: () -> Unit,
    onOpenSort: () -> Unit,
    sortMenu: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LexiChip(
            selected = activeFilterCount > 0,
            label = if (activeFilterCount > 0) {
                stringResource(R.string.library_filters_count, activeFilterCount)
            } else {
                stringResource(R.string.library_filters)
            },
            onClick = onOpenFilters,
            leadingIcon = Icons.Default.Tune,
            modifier = Modifier.testTag("library_filters_button")
        )
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.testTag("sort_library_button")
            ) {
                LexiChip(
                    selected = false,
                    label = sortLabel,
                    onClick = onOpenSort,
                    leadingIcon = Icons.AutoMirrored.Filled.Sort,
                    modifier = Modifier.testTag("library_sort_button")
                )
            }
            sortMenu()
        }
    }
}

/** Applied filters, one line, each removable, so the list never hides its own cause. */
@Composable
private fun ActiveFilterRow(
    progressFilter: String?,
    shelfName: String?,
    folderName: String?,
    languageFilter: String?,
    showHidden: Boolean,
    favoritesOnly: Boolean,
    onClearFavorites: () -> Unit,
    searchQuery: String,
    onClearProgress: () -> Unit,
    onClearShelf: () -> Unit,
    onClearFolder: () -> Unit,
    onClearLanguage: () -> Unit,
    onClearHidden: () -> Unit,
    onClearSearch: () -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(vertical = 2.dp)
    ) {
        if (searchQuery.isNotBlank()) {
            item {
                RemovableFilterChip(label = "\"$searchQuery\"", onRemove = onClearSearch)
            }
        }
        if (progressFilter != null) {
            item {
                RemovableFilterChip(
                    label = when (progressFilter) {
                        "NOT_STARTED" -> stringResource(R.string.library_progress_not_started)
                        "IN_PROGRESS" -> stringResource(R.string.library_progress_in_progress)
                        "FINISHED" -> stringResource(R.string.book_finished)
                        else -> progressFilter
                    },
                    onRemove = onClearProgress
                )
            }
        }
        if (shelfName != null) {
            item { RemovableFilterChip(label = shelfName, onRemove = onClearShelf) }
        }
        if (folderName != null) {
            item { RemovableFilterChip(label = folderName, onRemove = onClearFolder) }
        }
        if (languageFilter != null) {
            item {
                RemovableFilterChip(
                    label = languageFilter.uppercase(),
                    onRemove = onClearLanguage
                )
            }
        }
        if (favoritesOnly) item { RemovableFilterChip(label="Favorites",onRemove=onClearFavorites) }
        if (showHidden) {
            item {
                RemovableFilterChip(
                    label = stringResource(R.string.library_hidden_switch),
                    onRemove = onClearHidden
                )
            }
        }
    }
}

@Composable
private fun RemovableFilterChip(label: String, onRemove: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(onClick = onRemove)
                .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Remove filter",
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun FilterSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
    )
}

@Composable
private fun FilterRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    controlTag: String,
    rowTag: String? = null,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (rowTag != null) Modifier.testTag(rowTag) else Modifier)
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp)
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            modifier = Modifier.testTag(controlTag)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            trailing()
        }
    }
}

/** Empty library: the whole screen, not a card behind the chips (8.1). */
@Composable
private fun EmptyLibrary(
    onAddBooks: () -> Unit,
    onOpenFolders: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("library_empty_state"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.MenuBook,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(36.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.library_empty_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onAddBooks,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("empty_add_folder_button")
        ) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.library_add_books))
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onOpenFolders,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.Folder, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.library_book_folders))
        }
    }
}

@Composable
fun BookCoverImage(
    coverPath: String?,
    title: String,
    isFinished: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coverFile = remember(coverPath) {
        coverPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
    }
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (coverFile != null) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(coverFile)
                    .crossfade(true)
                    .build(),
                contentDescription = "$title cover",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Image(
                painter = painterResource(id = R.drawable.img_default_cover),
                contentDescription = "$title default cover",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Text(
                text = title.take(28),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f),
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(8.dp)
            )
        }
        if (isFinished) {
            Surface(
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Finished",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(3.dp)
                        .size(16.dp)
                )
            }
        }
    }
}

internal fun buildLibraryNoMatchBody(searchQuery: String, activeFilterCount: Int): String {
    val trimmed = searchQuery.trim()
    val filterWord = if (activeFilterCount == 1) "filter" else "filters"
    return when {
        trimmed.isNotBlank() && activeFilterCount > 0 ->
            "No books match \"$trimmed\" with $activeFilterCount active $filterWord."
        trimmed.isNotBlank() ->
            "No books match \"$trimmed\"."
        activeFilterCount > 0 ->
            "No books match the $activeFilterCount active $filterWord."
        else ->
            "Clear a filter to see more books."
    }
}
