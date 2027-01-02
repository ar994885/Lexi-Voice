package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LexiVoiceApplication
import com.example.audiobook.MediaProvenance
import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.FolderScopeEntity
import com.example.data.db.LibrarySortOption
import com.example.data.db.PronunciationScope
import com.example.data.db.ShelfEntity
import com.example.data.db.WatchedFolderEntity
import com.example.data.repo.ScanProgressState
import com.example.data.repo.WholeBookCastService
import com.example.data.repo.WholeBookCastStateHolder
import com.example.export.EpubExportResult
import com.example.export.EpubExporter
import com.example.library.FolderSyncWorker
import com.example.tts.TtsStateHolder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import com.example.data.prefs.libraryTexture
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LibraryFilterCriteria(
    val query: String,
    val folder: String?,
    val shelfId: Long?,
    val progress: String?,
    val language: String?,
    val showHidden: Boolean,
    val sort: LibrarySortOption
)

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as LexiVoiceApplication
    private val libraryRepo = app.libraryRepository
    private val prefsRepo = app.preferencesRepository
    private val shelfDao = app.database.shelfDao()
    private val readerProfileDao = app.database.readerBookProfileDao()
    fun observeReaderBookProfile(bookId:Long) = readerProfileDao.observe(bookId)
    fun setReaderFavorite(bookId:Long, favorite:Boolean) { viewModelScope.launch(Dispatchers.IO) { readerProfileDao.setFavorite(bookId,favorite) } }
    fun setReaderRating(bookId:Long, rating:Int) { viewModelScope.launch(Dispatchers.IO) { readerProfileDao.setRating(bookId,rating) } }
    fun setReaderOrganization(bookId:Long,category:String,series:String,tags:String) {
        viewModelScope.launch(Dispatchers.IO) { readerProfileDao.setOrganization(bookId,category,series,tags) }
    }
    private val _favoritesOnly=MutableStateFlow(false)
    val favoritesOnly:StateFlow<Boolean> = _favoritesOnly
    fun setFavoritesOnly(value:Boolean){_favoritesOnly.value=value}

    /**
     * Starts the whole-book character scan for one book, from the Library long-press menu.
     *
     * The work runs in [WholeBookCastService], a foreground service with a wake lock and a
     * progress notification: leaving the Library, opening another book or switching apps
     * must not abandon a scan that is minutes from finishing.
     */
    fun startWholeBookScan(book: BookEntity, forceReanalyze: Boolean = false) {
        WholeBookCastService.start(app, book, forceReanalyze)
    }

    fun cancelWholeBookScan() {
        WholeBookCastService.cancel(app)
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _selectedFolderFilter = MutableStateFlow<String?>(null)
    val selectedFolderFilter: StateFlow<String?> = _selectedFolderFilter

    private val _selectedShelfId = MutableStateFlow<Long?>(null)
    val selectedShelfId: StateFlow<Long?> = _selectedShelfId

    private val _progressFilter = MutableStateFlow<String?>(null)
    val progressFilter: StateFlow<String?> = _progressFilter

    private val _languageFilter = MutableStateFlow<String?>(null)
    val languageFilter: StateFlow<String?> = _languageFilter

    private val _showHidden = MutableStateFlow(false)
    val showHidden: StateFlow<Boolean> = _showHidden

    private val _sortOption = MutableStateFlow(LibrarySortOption.RECENT)
    val sortOption: StateFlow<LibrarySortOption> = _sortOption

    val isGridView: StateFlow<Boolean> = prefsRepo.isGridView
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val gridColumns: StateFlow<Int> = prefsRepo.libraryGridColumns
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 3)

    val libraryTexture = prefsRepo.readerSettings.map{it.themeDecor.libraryTexture()}.distinctUntilChanged()
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),com.example.data.prefs.ReaderLibraryTexture())

    val showLibraryFolders: StateFlow<Boolean> = prefsRepo.readerSettings
        .map { it.showLibraryFolders }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val shelves: StateFlow<List<ShelfEntity>> = shelfDao.observeShelves()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val distinctLanguages: StateFlow<List<String>> = libraryRepo.distinctLanguages
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folders: StateFlow<List<WatchedFolderEntity>> = libraryRepo.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Independent B5 EPUB watch scopes (`EPUB_WATCH`). */
    val epubFolderScopes: StateFlow<List<FolderScopeEntity>> = libraryRepo.epubFolderScopes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** All non-alias-hidden EPUB books for accurate per-folder accounting in Book folders. */
    val allVisibleBooks: StateFlow<List<BookEntity>> = libraryRepo.allVisibleBooks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Phase 1 — S4 reads one book by id. Read-only addition: it forwards the repository
     * flow that already exists (LibraryRepository.observeBook) and changes no existing
     * member, key or signature.
     */
    fun observeBook(bookId: Long): Flow<BookEntity?> = libraryRepo.observeBook(bookId)

    /** Audiobooks, so the folders screen can show how many each folder produced. */
    val audiobooks: StateFlow<List<AudiobookEntity>> = app.database.audiobookDao()
        .observeAllAudiobooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentBooks: StateFlow<List<BookEntity>> = libraryRepo.recentBooks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val totalBookCount: StateFlow<Int> = libraryRepo.totalBookCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val hasLoadedLibrary: StateFlow<Boolean> = libraryRepo.totalBookCount
        .map { true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val scanProgress: StateFlow<ScanProgressState> = libraryRepo.scanProgress

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val libraryBooks: StateFlow<List<BookEntity>> = combine(
        combine(_searchQuery.debounce(180), _selectedFolderFilter, _selectedShelfId) { q, f, s ->
            Triple(q, f, s)
        },
        combine(_progressFilter, _languageFilter, _showHidden, _sortOption) { p, l, h, so ->
            listOf(p, l, h, so)
        }
    ) { (query, folder, shelf), extras ->
        LibraryFilterCriteria(
            query = query,
            folder = folder,
            shelfId = shelf,
            progress = extras[0] as String?,
            language = extras[1] as String?,
            showHidden = extras[2] as Boolean,
            sort = extras[3] as LibrarySortOption
        )
    }.flatMapLatest { criteria ->
        libraryRepo.observeLibraryBooks(
            searchQuery = criteria.query,
            folderFilter = criteria.folder,
            shelfId = criteria.shelfId,
            progressFilter = criteria.progress,
            languageFilter = criteria.language,
            showHidden = criteria.showHidden,
            sortOption = criteria.sort
        )
    }.combine(_favoritesOnly.flatMapLatest { only ->
        if (only) readerProfileDao.favoriteIds().map { it.toSet() as Set<Long>? }.distinctUntilChanged()
        else kotlinx.coroutines.flow.flowOf<Set<Long>?>(null)
    }) { books, favorites -> if(favorites==null)books else books.filter { it.id in favorites } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            val prefs = app.preferencesRepository
            val onboarding = prefs.getOnboardingStateOnce()
            val hasExisting = onboarding.completedVersion >= com.example.data.prefs.ONBOARDING_SCHEMA_VERSION ||
                app.hasExistingUserData()
            if (com.example.data.prefs.shouldRunStartupBackgroundSync(onboarding, hasExisting)) {
                libraryRepo.syncAllFolders()
            }
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setFolderFilter(folderKey: String?) {
        _selectedFolderFilter.value = folderKey
    }

    fun setShelfFilter(shelfId: Long?) {
        _selectedShelfId.value = shelfId
    }

    fun setProgressFilter(filter: String?) {
        _progressFilter.value = filter
    }

    fun setLanguageFilter(lang: String?) {
        _languageFilter.value = lang
    }

    fun setShowHidden(showHidden: Boolean) {
        _showHidden.value = showHidden
    }

    fun setSortOption(option: LibrarySortOption) {
        _sortOption.value = option
    }

    fun toggleGridView() {
        viewModelScope.launch {
            prefsRepo.setGridView(!isGridView.value)
        }
    }

    fun setGridColumns(cols: Int) {
        viewModelScope.launch {
            prefsRepo.setGridColumns(cols.coerceIn(2, 5))
        }
    }

    fun createShelf(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            shelfDao.insertShelf(ShelfEntity(name = trimmed))
        }
    }

    fun deleteShelf(shelfId: Long) {
        viewModelScope.launch {
            if (_selectedShelfId.value == shelfId) {
                _selectedShelfId.value = null
            }
            // Books on this shelf stay in the library: clear the assignment first so
            // they fall back to "No shelf" rather than pointing at a deleted row.
            libraryRepo.clearShelfAssignment(shelfId)
            shelfDao.deleteShelf(shelfId)
        }
    }

    fun assignBookToShelf(bookId: Long, shelfId: Long) {
        viewModelScope.launch {
            libraryRepo.updateBookShelf(bookId, shelfId)
        }
    }

    fun setBookFinished(bookId: Long, finished: Boolean) {
        viewModelScope.launch {
            libraryRepo.updateBookFinished(bookId, finished)
        }
    }

    fun setBookHidden(bookId: Long, hidden: Boolean) {
        viewModelScope.launch {
            libraryRepo.updateBookHidden(bookId, hidden)
        }
    }

    fun deleteBook(book: BookEntity, deleteFilePermanently: Boolean) {
        viewModelScope.launch {
            libraryRepo.deleteBook(book, deleteFilePermanently)
            // Bookmarks and book-scoped rules belong to this book row. Left behind, they
            // kept counts alive for a book that no longer exists, and a re-import gets a
            // new id, so the user's highlights never came back.
            purgeBookArtifacts(listOf(book.id))
        }
    }

    /**
     * Deletes the rows that hang off a book without touching the schema: the bookmark
     * DAO and the rules repository already expose a per-item delete, so this reads with
     * the existing queries and loops them. Global rules are never touched.
     */
    private suspend fun purgeBookArtifacts(bookIds: List<Long>) {
        if (bookIds.isEmpty()) return
        val bookmarkDao = app.database.bookmarkDao()
        bookmarkDao.getAllBookmarksOnce()
            .filter { it.bookId in bookIds }
            .forEach { bookmark -> bookmarkDao.deleteBookmark(bookmark.id) }
        // One query for every book-scoped rule, then a per-item delete: a folder removal
        // can touch thousands of books, and this stays a constant number of queries.
        val rulesRepo = app.pronunciationRepository
        rulesRepo.observeAllRules().first()
            .filter { rule ->
                rule.scope == PronunciationScope.BOOK &&
                    rule.bookId?.let { id -> bookIds.contains(id) } == true
            }
            .forEach { rule -> rulesRepo.deleteRule(rule.id) }
        bookIds.toList().chunked(500).forEach { readerProfileDao.deleteProfiles(it) }
    }

    /** S4 needs the counts the Book screen shows, from queries that already exist. */
    fun observeBookmarkCount(bookId: Long): Flow<Int> =
        app.database.bookmarkDao().observeBookmarksForBook(bookId).map { it.size }

    /** Total rules that apply to this book, and how many of those are book-scoped. */
    fun observeRuleCounts(bookId: Long): Flow<Pair<Int, Int>> =
        app.pronunciationRepository.observeRulesForBook(bookId).map { rules ->
            rules.size to rules.count { it.scope == PronunciationScope.BOOK }
        }

    /** Reactive count of rules actually eligible to transform edited EPUB display text (F06). */
    fun observeEligibleExportDisplayRuleCount(bookId: Long): Flow<Int> =
        app.pronunciationRepository.observeRulesForBook(bookId).map { rules ->
            com.example.data.repo.PronunciationRepository.countEligibleForEpubDisplayExport(rules, bookId)
        }

    fun observePronunciationCounts(bookId:Long):Flow<Pair<Int,Int>> =
        app.pronunciationRepository.observeRulesForBook(bookId).map{rules->
            val spoken=rules.filter{it.kind!="TERM"&&it.applyToAudio}
            spoken.size to spoken.count{it.scope==PronunciationScope.BOOK}
        }

    /** Total stored TERM rules (enabled + disabled) belonging exclusively to [bookId]. */
    fun observeEditedTermCount(bookId: Long): Flow<Int> =
        app.pronunciationRepository.observeTermRulesForBook(bookId).map { rules ->
            com.example.data.repo.PronunciationRepository.countBookEditedTerms(rules, bookId)
        }

    fun scanDeviceForEpubs() {
        viewModelScope.launch {
            libraryRepo.scanDeviceForEpubs()
        }
    }

    fun addSafFolder(treeUri: Uri) {
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        viewModelScope.launch {
            libraryRepo.addSafFolderAndScan(treeUri)
        }
    }

    fun addDirectFolderPath(path: String) {
        val dir = File(path.trim())
        if (!dir.exists() || !dir.isDirectory) return
        viewModelScope.launch {
            libraryRepo.addDirectFolderAndScan(dir)
        }
    }

    /**
     * Runs [onResult] with the folder copy already in the library, if there is one,
     * so the screen can ask before creating a second entry for the same file.
     */
    fun findImportDuplicate(uri: Uri, onResult: (com.example.data.db.BookEntity?) -> Unit) {
        viewModelScope.launch {
            onResult(libraryRepo.findFolderDuplicateForImport(uri))
        }
    }

    fun importSingleEpub(
        uri: Uri,
        allowIntentionalDuplicate: Boolean = false,
        onRejected: (String) -> Unit = {},
        mimeTypeHint: String? = null,
        onImported: (Long) -> Unit
    ) {
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        viewModelScope.launch {
            val epubUri = try {
                withContext(Dispatchers.IO) {
                    com.example.epub.DocumentEpubImport.prepare(app, uri, mimeTypeHint)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onRejected("Could not convert document: ${e.message ?: "Unknown format error"}")
                return@launch
            }
            when (
                val result = libraryRepo.importSingleEpubUriChecked(
                    uri = epubUri,
                    allowIntentionalDuplicate = allowIntentionalDuplicate
                )
            ) {
                is com.example.data.repo.SingleImportResult.Imported -> {
                    if (result.book.id > 0L) onImported(result.book.id)
                }
                is com.example.data.repo.SingleImportResult.Rejected -> {
                    onRejected("Could not import EPUB: ${result.reason}")
                }
                is com.example.data.repo.SingleImportResult.Unavailable -> {
                    onRejected("File unavailable: ${result.reason}")
                }
            }
        }
    }

    fun removeFolder(uriOrPath: String) {
        viewModelScope.launch {
            if (_selectedFolderFilter.value == uriOrPath) {
                _selectedFolderFilter.value = null
            }
            // Removing a folder deletes only its auto-scanned books; manual imports keep their
            // rows, bookmarks, and book-scoped rules intact.
            val affectedIds = app.database.bookDao()
                .getBooksForFolder(uriOrPath)
                .filter { it.provenance != MediaProvenance.MANUAL_IMPORT.name }
                .map { it.id }
            libraryRepo.removeFolder(uriOrPath)
            purgeBookArtifacts(affectedIds)
        }
    }

    fun removeAllBookWatchFolders() {
        viewModelScope.launch {
            _selectedFolderFilter.value = null
            libraryRepo.removeAllBookWatchFolders()
        }
    }

    fun syncNow() {
        FolderSyncWorker.triggerImmediate(app)
        viewModelScope.launch {
            libraryRepo.syncAllFolders()
        }
    }

    /**
     * Phase 2 — per-row Refresh in S16. Forwards the single-folder sync that already
     * exists on the repository; no new query, no schema change.
     */
    fun syncFolder(folder: WatchedFolderEntity) {
        viewModelScope.launch {
            libraryRepo.syncSingleFolder(folder)
        }
    }

    fun syncEpubScope(scope: FolderScopeEntity) {
        val matching = folders.value.firstOrNull { it.uriOrPath == scope.rawUriOrPath }
            ?: WatchedFolderEntity(
                uriOrPath = scope.rawUriOrPath,
                displayName = scope.displayName,
                isDirectPath = scope.isDirectPath,
                addedAt = scope.addedAt,
                lastSyncedAt = scope.lastSyncedAt,
                bookCount = scope.cachedItemCount
            )
        syncFolder(matching)
    }

    fun commonStorageDirectories(): List<File> {
        val ext = Environment.getExternalStorageDirectory()
        return listOf(
            File(ext, "Books"),
            File(ext, "Download"),
            File(ext, "Documents"),
            ext
        ).distinctBy { it.absolutePath }
    }

    fun exportEditedEpubForBook(
        book: BookEntity,
        destinationUri: Uri,
        onResult: (EpubExportResult) -> Unit
    ) {
        viewModelScope.launch {
            val visualRules = withContext(Dispatchers.IO) {
                app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id)
            }
            val result = EpubExporter.exportEditedEpubToUri(
                context = app,
                sourceFileKey = book.fileKey,
                isDirectPath = book.isDirectPath,
                bookId = book.id,
                visualRules = visualRules,
                destinationUri = destinationUri
            )
            onResult(result)
        }
    }

    fun importEditedCopyToLibrary(uri: Uri, onResult: (BookEntity?) -> Unit) {
        viewModelScope.launch {
            val imported = libraryRepo.importSingleEpubUri(uri)
            onResult(imported)
        }
    }
}
