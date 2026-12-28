package com.example.data.repo

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.example.audiobook.CanonicalMediaIdentity
import com.example.audiobook.FolderScopeType
import com.example.audiobook.GrantOwnerType
import com.example.audiobook.MediaAliasType
import com.example.audiobook.MediaAvailabilityState
import com.example.audiobook.MediaProvenance
import com.example.data.db.BookDao
import com.example.data.db.BookEntity
import com.example.data.db.FolderDao
import com.example.data.db.FolderScopeDao
import com.example.data.db.FolderScopeEntity
import com.example.data.db.LibrarySortOption
import com.example.data.db.MediaAliasDao
import com.example.data.db.UriGrantDao
import com.example.data.db.UriGrantEntity
import com.example.data.db.WatchedFolderEntity
import com.example.util.NaturalOrder
import com.example.util.sortedNaturallyBy
import com.example.epub.EpubParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

internal data class FolderTraversalResult(
    val completed: Boolean,
    val unavailableCount: Int = 0,
    val errorMessage: String? = null
)

internal object LibraryScanGuard {
    /**
     * Only delete missing rows from a watched folder when traversal completed cleanly across
     * every directory in scope and no unreadable entries were encountered.
     */
    fun shouldPruneMissing(
        traversal: FolderTraversalResult,
        activeKeysCount: Int,
        skippedInvalidCount: Int,
        unavailableCount: Int
    ): Boolean {
        if (!traversal.completed) return false
        if (traversal.unavailableCount > 0 || unavailableCount > 0) return false
        // Empty-folder wipe requires zero invalid/skipped files too.
        if (activeKeysCount == 0 && skippedInvalidCount > 0) return false
        return true
    }

    /**
     * Narrow heuristic for pre-F07 placeholder rows so they get revalidated without scanning
     * the entire healthy library. A valid 1-chapter book passes revalidation cleanly.
     */
    fun isSuspectFallbackRow(book: BookEntity): Boolean =
        book.chapterCount <= 1 &&
            book.coverPath == null &&
            book.language.isBlank() &&
            book.author.equals("Unknown Author", ignoreCase = true)

    fun traverseDirectTree(
        root: File,
        onEpubFound: (File) -> Unit
    ): FolderTraversalResult {
        if (!root.exists() || !root.isDirectory || !root.canRead()) {
            return FolderTraversalResult(
                completed = false,
                unavailableCount = 1,
                errorMessage = "Folder is unreadable or unavailable."
            )
        }
        val queue = ArrayDeque<File>()
        queue.add(root)
        var completed = true
        var unavailable = 0

        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            val children = try {
                dir.listFiles()
            } catch (_: SecurityException) {
                null
            }
            if (children == null) {
                completed = false
                unavailable++
                continue
            }
            for (child in children) {
                if (child.name.startsWith(".")) continue
                if (child.isDirectory) {
                    if (!child.canRead()) {
                        completed = false
                        unavailable++
                    } else {
                        queue.addLast(child)
                    }
                } else if (child.isFile && child.name.endsWith(".epub", ignoreCase = true)) {
                    onEpubFound(child)
                }
            }
        }
        return FolderTraversalResult(completed = completed, unavailableCount = unavailable)
    }
}

data class ScanProgressState(
    val isScanning: Boolean = false,
    val scannedFiles: Int = 0,
    val newlyIndexed: Int = 0,
    val skippedInvalid: Int = 0,
    val unavailableCount: Int = 0,
    val currentFolderName: String = "",
    val currentFileName: String = "",
    val lastSummaryMessage: String? = null
)

sealed class SingleImportResult {
    data class Imported(val book: BookEntity) : SingleImportResult()
    data class Rejected(val reason: String) : SingleImportResult()
    data class Unavailable(val reason: String) : SingleImportResult()
}

class LibraryRepository(
    private val context: Context,
    private val bookDao: BookDao,
    private val folderDao: FolderDao,
    private val identityCoordinator: MediaIdentityCoordinator? = null,
    private val mediaAliasDao: MediaAliasDao? = null,
    private val folderScopeDao: FolderScopeDao? = null,
    private val uriGrantDao: UriGrantDao? = null
) {
    private val _scanProgress = MutableStateFlow(ScanProgressState())
    val scanProgress: StateFlow<ScanProgressState> = _scanProgress.asStateFlow()

    val folders: Flow<List<WatchedFolderEntity>> = folderDao.observeFolders()
    val epubFolderScopes: Flow<List<FolderScopeEntity>> =
        folderScopeDao?.observeScopesByType(FolderScopeType.EPUB_WATCH.name) ?: emptyFlow()
    val allVisibleBooks: Flow<List<BookEntity>> = bookDao.observeAllVisibleBooks()
    val recentBooks: Flow<List<BookEntity>> = bookDao.observeRecentBooks()
    val totalBookCount: Flow<Int> = bookDao.observeTotalCount()
    val distinctLanguages: Flow<List<String>> = bookDao.observeDistinctLanguages()

    fun observeLibraryBooks(
        searchQuery: String = "",
        folderFilter: String? = null,
        shelfId: Long? = null,
        progressFilter: String? = null,
        languageFilter: String? = null,
        showHidden: Boolean = false,
        sortOption: LibrarySortOption = LibrarySortOption.RECENT
    ): Flow<List<BookEntity>> = bookDao
        .observeLibraryBooks(
            searchQuery = searchQuery,
            folderFilter = folderFilter,
            shelfId = shelfId,
            progressFilter = progressFilter,
            languageFilter = languageFilter,
            showHidden = showHidden,
            sortOption = sortOption
        )
        // SQLite has no natural sort, so "Book 10" lands before "Book 2". The DAO keeps its
        // COLLATE NOCASE ordering (section 11.1: no query change) and the title/author
        // orderings are redone here with the shared comparator. Date and recency sorts are
        // left exactly as the query returned them.
        .map { books ->
            // Comparators are written out rather than built with compareBy(comparator) { }:
            // that overload needs both of its type arguments or neither, so an explicit
            // <BookEntity> silently picks the vararg overload and the selector stops
            // resolving (8J3 build fix, second attempt).
            when (sortOption) {
                LibrarySortOption.TITLE -> books.sortedNaturallyBy { it.title }
                LibrarySortOption.AUTHOR -> books.sortedWith(
                    Comparator<BookEntity> { a, b ->
                        val byAuthor = NaturalOrder.compare(a.author, b.author)
                        if (byAuthor != 0) byAuthor else NaturalOrder.compare(a.title, b.title)
                    }
                )
                // Direction matters: the two progress sorts differ only in it, and the
                // tie-break on title is natural in both.
                LibrarySortOption.PROGRESS_ASC -> books.sortedWith(
                    Comparator<BookEntity> { a, b ->
                        val byProgress = a.progressPercent.compareTo(b.progressPercent)
                        if (byProgress != 0) byProgress else NaturalOrder.compare(a.title, b.title)
                    }
                )
                LibrarySortOption.PROGRESS_DESC -> books.sortedWith(
                    Comparator<BookEntity> { a, b ->
                        val byProgress = b.progressPercent.compareTo(a.progressPercent)
                        if (byProgress != 0) byProgress else NaturalOrder.compare(a.title, b.title)
                    }
                )
                LibrarySortOption.RECENT, LibrarySortOption.DATE_ADDED -> books
            }
        }

    fun observeLibraryBooks(
        searchQuery: String,
        folderFilter: String?,
        sortOption: LibrarySortOption
    ): Flow<List<BookEntity>> = observeLibraryBooks(
        searchQuery = searchQuery,
        folderFilter = folderFilter,
        shelfId = null,
        progressFilter = null,
        languageFilter = null,
        showHidden = false,
        sortOption = sortOption
    )

    fun observeBook(bookId: Long): Flow<BookEntity?> = bookDao.observeBookById(bookId)

    /**
     * Puts every book on a shelf back to "no shelf". Uses the DAO calls that already
     * exist (read all, upsert), so no query, entity or schema changes.
     *
     * Without this, deleting a shelf left its books pointing at a row that no longer
     * exists, which made them invisible in every shelf view.
     */
    suspend fun clearShelfAssignment(shelfId: Long): Int = withContext(Dispatchers.IO) {
        val affected = bookDao.getAllBooksOnce().filter { it.shelfId == shelfId }
        affected.forEach { book ->
            bookDao.updateBookShelf(book.id, 0L)
        }
        affected.size
    }

    suspend fun getBookById(bookId: Long): BookEntity? = bookDao.getBookById(bookId)

    suspend fun getBookByFileKey(fileKey: String): BookEntity? = bookDao.getBookByFileKey(fileKey)

    /**
     * Read routes proven to point to the same EPUB by canonical claim. Keep fileKey
     * stable for audiobook links, bookmarks, export metadata and reading progress.
     * A watched-tree grant can still read a book whose original ACTION_VIEW grant
     * expired, even if its watch membership has since been removed.
     */
    suspend fun getAlternateEpubReadUris(fileKey: String): List<String> = withContext(Dispatchers.IO) {
        val book = bookDao.getBookByFileKey(fileKey) ?: return@withContext emptyList()
        val canonicalKey = book.canonicalFileKey ?: return@withContext emptyList()
        mediaAliasDao?.findForTarget(MediaAliasType.EPUB.name, book.id).orEmpty()
            .asSequence()
            .filter { it.rawUri != fileKey && (it.isDirectPath || it.rawUri.startsWith("content://")) }
            .filter { it.canonicalKey == canonicalKey }
            .sortedByDescending { it.lastSeenAt }
            .map { if (it.isDirectPath && it.rawUri.startsWith("/")) Uri.fromFile(File(it.rawUri)).toString() else it.rawUri }
            .distinct()
            .toList()
    }

    suspend fun findBookByCanonicalFileKey(canonicalFileKey: String): BookEntity? =
        bookDao.getBooksByCanonicalFileKey(canonicalFileKey)
            .firstOrNull { !it.isAliasHidden && !it.isIntentionalDuplicate }

    /**
     * Resolves a sync map's `sourceEpubKey` to a book on THIS device.
     *
     * A sync map is produced on whichever device recorded the audio, so the key it
     * carries is that device's path — `Download/Quick Share/Epub/x.epub` against
     * `Download/Epub/x.epub` here, for example. An exact match therefore almost
     * never succeeds after transferring the map, and read-along silently never
     * attaches. Fall back to the file name, which survives the move.
     */
    suspend fun getBookByFileKeyOrName(fileKey: String): BookEntity? {
        bookDao.getBookByFileKey(fileKey)?.let { return it }
        val raw = fileKey.substringAfterLast('/')
        if (raw.isBlank()) return null
        val name = runCatching { Uri.decode(raw) }.getOrDefault(raw)
        if (name.isBlank()) return null
        return runCatching { bookDao.getBookByFileKeyEndingWith(name) }.getOrNull()
    }

    /**
     * Every book whose key ends with this file name, newest first.
     *
     * Callers that must not guess use this and require exactly one; the single-row
     * [getBookByFileKeyOrName] stays for the paths that only need a best effort.
     */
    suspend fun getBooksByFileKeyEndingWith(fileName: String): List<BookEntity> {
        if (fileName.isBlank()) return emptyList()
        return runCatching { bookDao.getBooksByFileKeyEndingWith(fileName) }.getOrDefault(emptyList())
    }

    private suspend fun recordEpubWatchScope(
        rawUriOrPath: String,
        displayName: String,
        isDirectPath: Boolean,
        provenance: String,
        addedAt: Long = System.currentTimeMillis(),
        canonicalFolderKey: String? = null
    ) {
        val dao = folderScopeDao ?: return
        val canonical = canonicalFolderKey ?: CanonicalMediaIdentity.folderIdentityOf(rawUriOrPath)
        dao.insertScopeIgnore(
            FolderScopeEntity(
                canonicalFolderKey = canonical,
                rawUriOrPath = rawUriOrPath,
                scope = FolderScopeType.EPUB_WATCH.name,
                displayName = displayName,
                isDirectPath = isDirectPath,
                addedAt = addedAt,
                provenance = provenance
            )
        )
        if (rawUriOrPath.startsWith("content://")) {
            uriGrantDao?.insertGrantIgnore(
                UriGrantEntity(
                    treeOrDocUri = rawUriOrPath,
                    ownerType = GrantOwnerType.FOLDER_SCOPE.name,
                    ownerId = "${FolderScopeType.EPUB_WATCH.name}:$rawUriOrPath"
                )
            )
        }
    }

    suspend fun addSafFolderAndScan(treeUri: Uri): WatchedFolderEntity = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val displayName = doc?.name ?: treeUri.lastPathSegment ?: "Book Folder"
        val now = System.currentTimeMillis()
        val entity = WatchedFolderEntity(
            uriOrPath = treeUri.toString(),
            displayName = displayName,
            isDirectPath = false,
            addedAt = now
        )
        folderDao.upsertFolder(entity)
        recordEpubWatchScope(entity.uriOrPath, displayName, isDirectPath = false, provenance = "USER_ADDED", addedAt = now)
        syncSingleFolder(entity)
        entity
    }

    suspend fun addDirectFolderAndScan(directory: File): WatchedFolderEntity = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val entity = WatchedFolderEntity(
            uriOrPath = directory.absolutePath,
            displayName = directory.name.ifBlank { directory.absolutePath },
            isDirectPath = true,
            addedAt = now
        )
        folderDao.upsertFolder(entity)
        recordEpubWatchScope(entity.uriOrPath, entity.displayName, isDirectPath = true, provenance = "USER_ADDED", addedAt = now)
        syncSingleFolder(entity)
        entity
    }

    /**
     * The document id of a SAF URI, which is what identifies a file rather than the
     * route it was reached by. The picker hands out
     * content://authority/document/<id>; a folder scan stores
     * content://authority/tree/<tree>/document/<id> for the same file.
     */
    private fun documentIdOf(fileKey: String): String? =
        fileKey.substringAfterLast("/document/", "").takeIf { it.isNotBlank() }

    /**
     * True when this exact file is already indexed from a folder the user added.
     *
     * Deliberately exact: the document id has to match, so two different books that
     * happen to share a title and a size are never confused for one another.
     */
    suspend fun findFolderDuplicateForImport(uri: Uri): BookEntity? = withContext(Dispatchers.IO) {
        val rawUri = uri.toString()
        val canonicalKey = CanonicalMediaIdentity.fileIdentityOf(rawUri)
        if (canonicalKey != null) {
            val byCanonical = bookDao.getBooksByCanonicalFileKey(canonicalKey)
                .firstOrNull { !it.isAliasHidden }
            if (byCanonical != null) return@withContext byCanonical
            val aliasHit = mediaAliasDao?.findByCanonicalKey(MediaAliasType.EPUB.name, canonicalKey)
                ?.firstOrNull()
            if (aliasHit != null) {
                val target = bookDao.getBookById(aliasHit.targetEntityId)
                if (target != null && !target.isAliasHidden) return@withContext target
            }
        }
        val exact = bookDao.getBookByFileKey(rawUri)?.takeIf { !it.isAliasHidden }
        if (exact != null) return@withContext exact
        val pickedId = documentIdOf(rawUri) ?: return@withContext null
        bookDao.getAllBooksOnce().firstOrNull { existing ->
            !existing.isAliasHidden &&
                documentIdOf(existing.fileKey) == pickedId
        }
    }

    suspend fun importSingleEpubUriChecked(
        uri: Uri,
        allowIntentionalDuplicate: Boolean = false
    ): SingleImportResult = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromSingleUri(context, uri)
        val name = doc?.name ?: uri.lastPathSegment ?: "Imported.epub"
        val size = doc?.length() ?: 0L
        val mod = doc?.lastModified() ?: System.currentTimeMillis()
        val key = uri.toString()
        val indexResult = EpubParser.indexEpubForLibrary(
            context = context,
            fileKey = key,
            isDirectPath = false,
            fallbackFileName = name
        )
        when (indexResult) {
            is EpubParser.EpubIndexResult.Invalid -> SingleImportResult.Rejected(indexResult.reason)
            is EpubParser.EpubIndexResult.Unavailable -> SingleImportResult.Unavailable(indexResult.reason)
            is EpubParser.EpubIndexResult.Valid -> {
                val meta = indexResult.metadata
                val canonicalFile = CanonicalMediaIdentity.fileIdentityOf(key)
                val canonicalFolder = CanonicalMediaIdentity.parentFolderIdentityOfFile(canonicalFile)
                val entity = BookEntity(
                    fileKey = key,
                    folderKey = SINGLE_IMPORTS_FOLDER,
                    parentFolderName = "Imported Files",
                    isDirectPath = false,
                    title = meta.title,
                    author = meta.author,
                    language = meta.language,
                    coverPath = meta.coverPath,
                    chapterCount = meta.chapterCount,
                    fileSizeBytes = size,
                    lastModified = mod,
                    addedAt = System.currentTimeMillis(),
                    canonicalFileKey = canonicalFile,
                    canonicalFolderKey = canonicalFolder,
                    provenance = MediaProvenance.MANUAL_IMPORT.name,
                    isIntentionalDuplicate = allowIntentionalDuplicate
                )
                val stored = if (identityCoordinator != null) {
                    identityCoordinator.claimAndUpsertBook(
                        candidate = entity,
                        resolvedCanonicalFileKey = canonicalFile,
                        resolvedCanonicalFolderKey = canonicalFolder,
                        provenance = MediaProvenance.MANUAL_IMPORT,
                        allowIntentionalDuplicate = allowIntentionalDuplicate
                    ).book
                } else {
                    val existing = bookDao.getBookByFileKey(key)
                    if (existing != null) {
                        bookDao.updateBookMetadataById(
                            bookId = existing.id,
                            parentFolderName = entity.parentFolderName,
                            title = entity.title,
                            author = entity.author,
                            language = entity.language,
                            coverPath = entity.coverPath,
                            chapterCount = entity.chapterCount,
                            fileSizeBytes = entity.fileSizeBytes,
                            lastModified = entity.lastModified,
                            canonicalFileKey = canonicalFile,
                            canonicalFolderKey = canonicalFolder,
                            availabilityState = MediaAvailabilityState.AVAILABLE.name
                        )
                        bookDao.markBookManuallyImported(existing.id)
                        bookDao.getBookById(existing.id) ?: existing
                    } else {
                        val insertedId = bookDao.insertBookIgnore(entity)
                        bookDao.getBookById(insertedId) ?: bookDao.getBookByFileKey(key) ?: entity.copy(id = insertedId)
                    }
                }
                SingleImportResult.Imported(stored)
            }
        }
    }

    suspend fun importSingleEpubUri(uri: Uri): BookEntity? = when (val res = importSingleEpubUriChecked(uri)) {
        is SingleImportResult.Imported -> res.book
        is SingleImportResult.Rejected, is SingleImportResult.Unavailable -> null
    }

    /**
     * Removes only the EPUB watch membership for [uriOrPath]. Never touches AUDIO_WATCH,
     * AUDIO_EXCLUDED, audiobooks, source files, shared OS persistable URI grants, or independent
     * `MANUAL_IMPORT` book rows.
     */
    suspend fun removeFolder(uriOrPath: String) = withContext(Dispatchers.IO) {
        bookDao.deleteAutoScannedInFolder(uriOrPath)
        folderDao.deleteFolder(uriOrPath)
        folderScopeDao?.deleteScope(FolderScopeType.EPUB_WATCH.name, uriOrPath)
        uriGrantDao?.removeGrant(
            uri = uriOrPath,
            ownerType = GrantOwnerType.FOLDER_SCOPE.name,
            ownerId = "${FolderScopeType.EPUB_WATCH.name}:$uriOrPath"
        )
    }

    /** Clear only book watch memberships; previously indexed books and all user data remain. */
    suspend fun removeAllBookWatchFolders() = withContext(Dispatchers.IO) {
        val scope = FolderScopeType.EPUB_WATCH.name
        val paths = (folderDao.getAllFolders().map { it.uriOrPath } +
            folderScopeDao?.getScopesByTypeOnce(scope).orEmpty().map { it.rawUriOrPath }).distinct()
        for (path in paths) {
            folderDao.deleteFolder(path)
            folderScopeDao?.deleteScope(scope, path)
            uriGrantDao?.removeGrant(path, GrantOwnerType.FOLDER_SCOPE.name, "$scope:$path")
        }
    }

    suspend fun updateReadingProgress(
        bookId: Long,
        chapterIndex: Int,
        sentenceIndex: Int,
        scrollOffset: Int,
        totalChapters: Int,
        syncedAt: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        val safeTotal = totalChapters.coerceAtLeast(1)
        val pct = ((chapterIndex + 1).toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
        bookDao.updateReadingProgress(
            bookId = bookId,
            chapterIndex = chapterIndex,
            sentenceIndex = sentenceIndex,
            scrollOffset = scrollOffset,
            progressPercent = pct,
            lastOpenedAt = syncedAt
        )
    }

    /**
     * Where Paged mode was left, 0f..1f. Written on its own, not through
     * [updateReadingProgress], because a page turn must not touch the chapter, the sentence,
     * the scroll offset or the progress percentage.
     */
    suspend fun updatePagedRatio(bookId: Long, ratio: Float) = withContext(Dispatchers.IO) {
        bookDao.updatePagedRatio(bookId, ratio.coerceIn(0f, 1f))
    }

    /**
     * The chapter count as the reader counts it.
     *
     * Indexing can only read the package document, where a chapter split over four files counts
     * as four; once a book has actually been parsed, the merged count is the true one and every
     * "Ch 5 / 692" on the shelf should say 407.
     */
    suspend fun updateChapterCount(bookId: Long, chapterCount: Int) = withContext(Dispatchers.IO) {
        bookDao.updateChapterCount(bookId, chapterCount.coerceAtLeast(1))
    }

    suspend fun updateBookShelf(bookId: Long, shelfId: Long) = withContext(Dispatchers.IO) {
        bookDao.updateBookShelf(bookId, shelfId)
    }

    suspend fun updateBookFinished(bookId: Long, isFinished: Boolean) = withContext(Dispatchers.IO) {
        bookDao.updateBookFinished(bookId, isFinished)
    }

    suspend fun updateBookHidden(bookId: Long, isHidden: Boolean) = withContext(Dispatchers.IO) {
        bookDao.updateBookHidden(bookId, isHidden)
    }

    suspend fun deleteBook(book: BookEntity, deleteFilePermanently: Boolean) = withContext(Dispatchers.IO) {
        if (deleteFilePermanently) {
            runCatching {
                if (book.isDirectPath) {
                    File(book.fileKey).delete()
                } else {
                    DocumentFile.fromSingleUri(context, Uri.parse(book.fileKey))?.delete()
                }
            }
        }
        bookDao.deleteBookById(book.id)
    }

    /**
     * Whole-device library refresh, in order of precedence.
     *
     * 1. MediaStore — the Play-compliant path. Audiobooks are audio media and are
     *    fully visible with READ_MEDIA_AUDIO (API 33+) or READ_EXTERNAL_STORAGE
     *    (API <= 32). EPUBs are non-media documents: the platform returns them
     *    from MediaStore on API <= 32, and on API 33+ only when it chooses to
     *    expose them, so user-granted SAF folders stay the reliable route for
     *    EPUBs on modern Android.
     * 2. A legacy direct-path sweep, but only where the storage root is genuinely
     *    readable without All Files Access.
     *
     * MANAGE_EXTERNAL_STORAGE is never requested, so nothing here consults
     * Environment.isExternalStorageManager().
     */
    suspend fun scanDeviceForEpubs() = withContext(Dispatchers.IO) {
        _scanProgress.value = ScanProgressState(isScanning = true, currentFolderName = "Device storage")
        var totalSkipped = 0
        var totalUnavailable = 0
        var totalIndexed = 0
        try {
            val ms = scanMediaStoreEpubs()
            totalIndexed += ms.first
            totalSkipped += ms.second
            totalUnavailable += ms.third
            if (canReadLegacyStorage()) {
                val leg = scanLegacyDirectories()
                totalIndexed += leg.first
                totalSkipped += leg.second
                totalUnavailable += leg.third
            }
        } finally {
            _scanProgress.value = ScanProgressState(
                isScanning = false,
                newlyIndexed = totalIndexed,
                skippedInvalid = totalSkipped,
                unavailableCount = totalUnavailable,
                lastSummaryMessage = buildScanSummary(totalIndexed, totalSkipped, totalUnavailable)
            )
        }
    }

    /**
     * True only when a plain filesystem walk can actually see shared storage.
     * On API 33+ that is never the case without All Files Access or a SAF grant,
     * which is exactly why the walk is no longer the primary path.
     */
    private fun canReadLegacyStorage(): Boolean {
        // Pro edition only: All Files Access is declared in that flavour's manifest
        // and granted by the user, so the whole storage root is readable on every
        // API level. In the standard edition the permission is never declared, so
        // this is always false and the direct-path sweep simply does not run.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()
        ) {
            return true
        }
        // Legacy path: API 32 and below with the old read permission.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return false
        val root = Environment.getExternalStorageDirectory()
        if (!root.exists() || !root.canRead()) return false
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Legacy filesystem sweep for API <= 32 devices where READ_EXTERNAL_STORAGE
     * still grants a readable storage root, or Pro edition with All Files Access.
     * Uses canonical identity claiming (never loose title+size fingerprinting).
     */
    private suspend fun scanLegacyDirectories(): Triple<Int, Int, Int> {
        val root = Environment.getExternalStorageDirectory()
        val discoveredDirs = linkedMapOf<String, MutableList<File>>()
        var scanned = 0

        runCatching {
            root.walkTopDown()
                .onEnter { dir ->
                    val name = dir.name
                    !name.startsWith(".") &&
                        dir.absolutePath != File(root, "Android").absolutePath
                }
                .filter { it.isFile && it.name.endsWith(".epub", ignoreCase = true) }
                .forEach { file ->
                    scanned++
                    val parent = file.parentFile ?: root
                    discoveredDirs.getOrPut(parent.absolutePath) { mutableListOf() }.add(file)
                    if (scanned % 25 == 0) {
                        _scanProgress.value = _scanProgress.value.copy(
                            scannedFiles = scanned,
                            currentFolderName = parent.name.ifBlank { "Device storage" },
                            currentFileName = file.name
                        )
                    }
                }
        }

        if (discoveredDirs.isEmpty()) return Triple(0, 0, 0)

        var newlyIndexed = 0
        var skippedInvalid = 0
        var unavailableCount = 0
        for ((dirPath, files) in discoveredDirs) {
            val dirFile = File(dirPath)
            val folderDisplayName = dirFile.name.ifBlank { dirPath }
            val folderEntity = WatchedFolderEntity(
                uriOrPath = dirPath,
                displayName = folderDisplayName,
                isDirectPath = true,
                addedAt = System.currentTimeMillis()
            )
            folderDao.upsertFolder(folderEntity)
            val existingMap = bookDao.getBooksForFolder(dirPath).associateBy { it.fileKey }
            for (file in files) {
                val fileKey = file.absolutePath
                val size = file.length()
                val mod = file.lastModified()
                val existing = existingMap[fileKey]
                val unchanged = existing != null &&
                    existing.lastModified == mod &&
                    existing.fileSizeBytes == size &&
                    existing.parentFolderName.isNotBlank() &&
                    (existing.coverPath == null || File(existing.coverPath).exists())
                if (!unchanged) {
                    _scanProgress.value = _scanProgress.value.copy(
                        isScanning = true,
                        scannedFiles = scanned,
                        newlyIndexed = newlyIndexed,
                        skippedInvalid = skippedInvalid,
                        unavailableCount = unavailableCount,
                        currentFolderName = folderDisplayName,
                        currentFileName = file.name
                    )
                    when (
                        val indexResult = EpubParser.indexEpubForLibrary(
                            context = context,
                            fileKey = fileKey,
                            isDirectPath = true,
                            fallbackFileName = file.name
                        )
                    ) {
                        is EpubParser.EpubIndexResult.Invalid -> {
                            skippedInvalid++
                            continue
                        }
                        is EpubParser.EpubIndexResult.Unavailable -> {
                            unavailableCount++
                            continue
                        }
                        is EpubParser.EpubIndexResult.Valid -> {
                            val meta = indexResult.metadata
                            val canonicalFile = CanonicalMediaIdentity.fileIdentityOf(fileKey)
                            val canonicalFolder = CanonicalMediaIdentity.folderIdentityOf(dirPath)
                            val book = BookEntity(
                                fileKey = fileKey,
                                folderKey = dirPath,
                                parentFolderName = folderDisplayName,
                                isDirectPath = true,
                                title = meta.title,
                                author = meta.author,
                                language = meta.language,
                                coverPath = meta.coverPath,
                                chapterCount = meta.chapterCount,
                                fileSizeBytes = size,
                                lastModified = mod,
                                addedAt = existing?.addedAt ?: System.currentTimeMillis(),
                                canonicalFileKey = canonicalFile,
                                canonicalFolderKey = canonicalFolder,
                                provenance = MediaProvenance.AUTO_SCAN.name
                            )
                            val created = if (identityCoordinator != null) {
                                identityCoordinator.claimAndUpsertBook(
                                    candidate = book,
                                    resolvedCanonicalFileKey = canonicalFile,
                                    resolvedCanonicalFolderKey = canonicalFolder,
                                    provenance = MediaProvenance.AUTO_SCAN
                                ).createdNewRow
                            } else {
                                bookDao.upsertPreservingProgress(listOf(book))
                                existing == null
                            }
                            if (created) newlyIndexed++
                        }
                    }
                }
            }
            val count = bookDao.countBooksInFolder(dirPath)
            folderDao.updateSyncStats(dirPath, System.currentTimeMillis(), count)
        }
        return Triple(newlyIndexed, skippedInvalid, unavailableCount)
    }

    /**
     * Automatic whole-device EPUB discovery through MediaStore.
     *
     * Books are grouped by volume + full RELATIVE_PATH so identical paths on different
     * volumes stay distinct, and claimed through [MediaIdentityCoordinator] instead of
     * loose title+size fingerprints.
     */
    private suspend fun scanMediaStoreEpubs(): Triple<Int, Int, Int> {
        val collection = MediaStore.Files.getContentUri("external")
        val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.FileColumns.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Files.FileColumns.DATA
        }
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_MODIFIED,
                relPathCol,
                MediaStore.Files.FileColumns.VOLUME_NAME
            )
        } else {
            arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_MODIFIED,
                relPathCol
            )
        }
        val selection = "${MediaStore.Files.FileColumns.MIME_TYPE} = ? OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("application/epub+zip", "%.epub")

        val grouped = linkedMapOf<String, MutableList<MediaStoreBookCandidate>>()
        var scanned = 0

        runCatching {
            context.contentResolver
                .query(collection, projection, selection, selectionArgs, null)
                ?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                    val nameIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                    val modIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                    val pathIdx = cursor.getColumnIndex(relPathCol)
                    val volIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Files.FileColumns.VOLUME_NAME)
                    } else -1

                    while (cursor.moveToNext()) {
                        val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        if (name.isBlank() || !name.endsWith(".epub", ignoreCase = true)) continue
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) * 1000L else 0L
                        val rawPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty() else ""
                        val volumeName = if (volIdx >= 0 && !cursor.isNull(volIdx)) cursor.getString(volIdx) else null
                        val relativePath = rawPath.trim('/')
                        val canonicalFolderKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            CanonicalMediaIdentity.folderFromMediaStore(volumeName, rawPath.ifBlank { null })
                        } else {
                            null
                        }
                        val folderKey = when {
                            canonicalFolderKey != null -> "$MEDIASTORE_FOLDER_PREFIX$canonicalFolderKey"
                            !volumeName.isNullOrBlank() && relativePath.isNotBlank() ->
                                "$MEDIASTORE_FOLDER_PREFIX${CanonicalMediaIdentity.normaliseVolume(volumeName)}/$relativePath"
                            relativePath.isBlank() -> "${MEDIASTORE_FOLDER_PREFIX}Device storage"
                            else -> "$MEDIASTORE_FOLDER_PREFIX$relativePath"
                        }
                        val displayName = relativePath.substringAfterLast('/', "Device storage")
                            .ifBlank { "Device storage" }
                        val canonicalFileKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            CanonicalMediaIdentity.fromMediaStore(volumeName, rawPath.ifBlank { null }, name)
                        } else {
                            null
                        }
                        grouped.getOrPut(folderKey) { mutableListOf() }
                            .add(
                                MediaStoreBookCandidate(
                                    uri = ContentUris.withAppendedId(collection, id),
                                    displayName = name,
                                    folderDisplayName = displayName,
                                    sizeBytes = size,
                                    lastModified = mod,
                                    canonicalFileKey = canonicalFileKey,
                                    canonicalFolderKey = canonicalFolderKey
                                )
                            )
                        scanned++
                    }
                }
        }

        if (grouped.isEmpty()) return Triple(0, 0, 0)

        var newlyIndexed = 0
        var skippedInvalid = 0
        var unavailableCount = 0
        for ((folderKey, items) in grouped) {
            val folderName = items.first().folderDisplayName
            var folderHadNewOrExisting = false
            val existingMap = bookDao.getBooksForFolder(folderKey).associateBy { it.fileKey }
            for (item in items) {
                val fileKey = item.uri.toString()
                val existing = existingMap[fileKey]
                val unchanged = existing != null &&
                    existing.lastModified == item.lastModified &&
                    existing.fileSizeBytes == item.sizeBytes &&
                    existing.parentFolderName.isNotBlank() &&
                    (existing.coverPath == null || File(existing.coverPath).exists())
                if (unchanged) {
                    folderHadNewOrExisting = true
                    continue
                }

                _scanProgress.value = _scanProgress.value.copy(
                    isScanning = true,
                    scannedFiles = scanned,
                    newlyIndexed = newlyIndexed,
                    skippedInvalid = skippedInvalid,
                    unavailableCount = unavailableCount,
                    currentFolderName = folderName,
                    currentFileName = item.displayName
                )
                when (
                    val indexResult = EpubParser.indexEpubForLibrary(
                        context = context,
                        fileKey = fileKey,
                        isDirectPath = false,
                        fallbackFileName = item.displayName
                    )
                ) {
                    is EpubParser.EpubIndexResult.Invalid -> {
                        skippedInvalid++
                        continue
                    }
                    is EpubParser.EpubIndexResult.Unavailable -> {
                        unavailableCount++
                        continue
                    }
                    is EpubParser.EpubIndexResult.Valid -> {
                        val meta = indexResult.metadata
                        val book = BookEntity(
                            fileKey = fileKey,
                            folderKey = folderKey,
                            parentFolderName = folderName,
                            isDirectPath = false,
                            title = meta.title,
                            author = meta.author,
                            language = meta.language,
                            coverPath = meta.coverPath,
                            chapterCount = meta.chapterCount,
                            fileSizeBytes = item.sizeBytes,
                            lastModified = item.lastModified,
                            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
                            canonicalFileKey = item.canonicalFileKey,
                            canonicalFolderKey = item.canonicalFolderKey,
                            provenance = MediaProvenance.AUTO_SCAN.name
                        )
                        val claimResult = if (identityCoordinator != null) {
                            identityCoordinator.claimAndUpsertBook(
                                candidate = book,
                                resolvedCanonicalFileKey = item.canonicalFileKey,
                                resolvedCanonicalFolderKey = item.canonicalFolderKey,
                                provenance = MediaProvenance.AUTO_SCAN
                            )
                        } else {
                            bookDao.upsertPreservingProgress(listOf(book))
                            null
                        }
                        if (claimResult == null || claimResult.createdNewRow) {
                            newlyIndexed++
                            folderHadNewOrExisting = true
                        }
                    }
                }
            }
            val count = bookDao.countBooksInFolder(folderKey)
            if (count > 0 || folderHadNewOrExisting) {
                val now = System.currentTimeMillis()
                folderDao.upsertFolder(
                    WatchedFolderEntity(
                        uriOrPath = folderKey,
                        displayName = folderName,
                        isDirectPath = false,
                        addedAt = now
                    )
                )
                folderDao.updateSyncStats(folderKey, now, count)
                recordEpubWatchScope(
                    folderKey,
                    folderName,
                    isDirectPath = false,
                    provenance = "AUTO_SCAN",
                    addedAt = now,
                    canonicalFolderKey = items.firstOrNull()?.canonicalFolderKey
                )
                folderScopeDao?.updateSyncStats(FolderScopeType.EPUB_WATCH.name, folderKey, now, count)
            }
        }
        return Triple(newlyIndexed, skippedInvalid, unavailableCount)
    }

    /** A single EPUB row discovered through MediaStore. */
    private data class MediaStoreBookCandidate(
        val uri: Uri,
        val displayName: String,
        val folderDisplayName: String,
        val sizeBytes: Long,
        val lastModified: Long,
        val canonicalFileKey: String? = null,
        val canonicalFolderKey: String? = null
    )

    suspend fun syncAllFolders() = withContext(Dispatchers.IO) {
        val all = if (folderScopeDao != null) {
            folderScopeDao.getScopesByTypeOnce(FolderScopeType.EPUB_WATCH.name).map { scope ->
                WatchedFolderEntity(
                    uriOrPath = scope.rawUriOrPath,
                    displayName = scope.displayName,
                    isDirectPath = scope.isDirectPath,
                    addedAt = scope.addedAt,
                    lastSyncedAt = scope.lastSyncedAt,
                    bookCount = scope.cachedItemCount
                )
            }
        } else {
            folderDao.getAllFolders()
        }
        if (all.isEmpty()) return@withContext
        _scanProgress.value = ScanProgressState(isScanning = true)
        var totalIndexed = 0
        var totalSkipped = 0
        var totalUnavailable = 0
        try {
            for (folder in all) {
                val stats = syncFolderInternal(folder)
                totalIndexed += stats.first
                totalSkipped += stats.second
                totalUnavailable += stats.third
            }
        } finally {
            _scanProgress.value = ScanProgressState(
                isScanning = false,
                newlyIndexed = totalIndexed,
                skippedInvalid = totalSkipped,
                unavailableCount = totalUnavailable,
                lastSummaryMessage = buildScanSummary(totalIndexed, totalSkipped, totalUnavailable)
            )
        }
    }

    suspend fun syncSingleFolder(folder: WatchedFolderEntity) = withContext(Dispatchers.IO) {
        _scanProgress.value = ScanProgressState(isScanning = true, currentFolderName = folder.displayName)
        var totalIndexed = 0
        var totalSkipped = 0
        var totalUnavailable = 0
        try {
            val stats = syncFolderInternal(folder)
            totalIndexed = stats.first
            totalSkipped = stats.second
            totalUnavailable = stats.third
        } finally {
            _scanProgress.value = ScanProgressState(
                isScanning = false,
                newlyIndexed = totalIndexed,
                skippedInvalid = totalSkipped,
                unavailableCount = totalUnavailable,
                lastSummaryMessage = buildScanSummary(totalIndexed, totalSkipped, totalUnavailable)
            )
        }
    }

    private fun buildScanSummary(indexed: Int, skippedInvalid: Int, unavailable: Int): String? {
        if (skippedInvalid <= 0 && unavailable <= 0) return null
        return buildString {
            append("Scan finished")
            if (indexed > 0) append(": $indexed indexed")
            if (skippedInvalid > 0) append(", $skippedInvalid invalid EPUB(s) skipped")
            if (unavailable > 0) append(", $unavailable unreadable file(s) left unchanged")
        }
    }

    private suspend fun syncFolderInternal(folder: WatchedFolderEntity): Triple<Int, Int, Int> {
        val existingMap = bookDao.getBooksForFolder(folder.uriOrPath).associateBy { it.fileKey }
        val activeKeys = mutableListOf<String>()
        val batch = mutableListOf<BookEntity>()
        var scanned = 0
        var newlyIndexed = 0
        var skippedInvalid = 0
        var unavailableCount = 0

        suspend fun processDiscoveredFile(
            fileKey: String,
            fileName: String,
            size: Long,
            lastModified: Long,
            isDirectPath: Boolean
        ) {
            scanned++
            val existing = existingMap[fileKey]
            val unchanged = existing != null &&
                !LibraryScanGuard.isSuspectFallbackRow(existing) &&
                existing.lastModified == lastModified &&
                existing.fileSizeBytes == size &&
                (existing.coverPath == null || File(existing.coverPath).exists())

            if (!unchanged) {
                _scanProgress.value = _scanProgress.value.copy(
                    isScanning = true,
                    scannedFiles = scanned,
                    newlyIndexed = newlyIndexed,
                    skippedInvalid = skippedInvalid,
                    unavailableCount = unavailableCount,
                    currentFolderName = folder.displayName,
                    currentFileName = fileName
                )
                when (
                    val indexResult = EpubParser.indexEpubForLibrary(
                        context = context,
                        fileKey = fileKey,
                        isDirectPath = isDirectPath,
                        fallbackFileName = fileName
                    )
                ) {
                    is EpubParser.EpubIndexResult.Invalid -> {
                        skippedInvalid++
                        if (existing != null) {
                            activeKeys.add(fileKey)
                            // Mark proven-corrupt legacy rows hidden rather than presenting them as
                            // ordinary readable cards, while preserving user links/progress/notes.
                            if (!existing.isHidden) {
                                bookDao.updateBookHidden(existing.id, true)
                            }
                        }
                        return
                    }
                    is EpubParser.EpubIndexResult.Unavailable -> {
                        unavailableCount++
                        // Never erase an already-indexed valid book on a transient/permission error.
                        if (existing != null) activeKeys.add(fileKey)
                        return
                    }
                    is EpubParser.EpubIndexResult.Valid -> {
                        val meta = indexResult.metadata
                        val canonicalFile = CanonicalMediaIdentity.fileIdentityOf(fileKey)
                        val canonicalFolder = CanonicalMediaIdentity.parentFolderIdentityOfFile(canonicalFile)
                            ?: CanonicalMediaIdentity.folderIdentityOf(folder.uriOrPath)
                        val book = BookEntity(
                            fileKey = fileKey,
                            folderKey = folder.uriOrPath,
                            parentFolderName = folder.displayName,
                            isDirectPath = isDirectPath,
                            title = meta.title,
                            author = meta.author,
                            language = meta.language,
                            coverPath = meta.coverPath,
                            chapterCount = meta.chapterCount,
                            fileSizeBytes = size,
                            lastModified = lastModified,
                            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
                            canonicalFileKey = canonicalFile,
                            canonicalFolderKey = canonicalFolder,
                            provenance = MediaProvenance.AUTO_SCAN.name
                        )
                        if (identityCoordinator != null) {
                            val claim = identityCoordinator.claimAndUpsertBook(
                                candidate = book,
                                resolvedCanonicalFileKey = canonicalFile,
                                resolvedCanonicalFolderKey = canonicalFolder,
                                provenance = MediaProvenance.AUTO_SCAN
                            )
                            activeKeys.add(claim.book.fileKey)
                            if (claim.createdNewRow) newlyIndexed++
                        } else {
                            activeKeys.add(fileKey)
                            batch.add(book)
                            newlyIndexed++
                            if (batch.size >= 150) {
                                bookDao.upsertPreservingProgress(batch.toList())
                                batch.clear()
                            }
                        }
                    }
                }
            } else {
                activeKeys.add(fileKey)
                if (scanned % 100 == 0) {
                    _scanProgress.value = _scanProgress.value.copy(
                        isScanning = true,
                        scannedFiles = scanned,
                        newlyIndexed = newlyIndexed,
                        skippedInvalid = skippedInvalid,
                        unavailableCount = unavailableCount,
                        currentFolderName = folder.displayName,
                        currentFileName = fileName
                    )
                }
            }
        }

        val traversal: FolderTraversalResult = if (folder.isDirectPath) {
            val discoveredFiles = mutableListOf<File>()
            val result = LibraryScanGuard.traverseDirectTree(File(folder.uriOrPath)) { file ->
                discoveredFiles.add(file)
            }
            for (file in discoveredFiles) {
                currentCoroutineContext().ensureActive()
                processDiscoveredFile(
                    fileKey = file.absolutePath,
                    fileName = file.name,
                    size = file.length(),
                    lastModified = file.lastModified(),
                    isDirectPath = true
                )
            }
            result
        } else {
            val treeUri = Uri.parse(folder.uriOrPath)
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            if (rootDocId == null) {
                return Triple(0, 0, if (existingMap.isNotEmpty()) existingMap.size else 1)
            }
            traverseSafTreeFast(treeUri, rootDocId) { docUri, name, size, lastMod ->
                currentCoroutineContext().ensureActive()
                processDiscoveredFile(
                    fileKey = docUri.toString(),
                    fileName = name,
                    size = size,
                    lastModified = lastMod,
                    isDirectPath = false
                )
            }
        }

        unavailableCount += traversal.unavailableCount

        if (batch.isNotEmpty()) {
            bookDao.upsertPreservingProgress(batch.toList())
            batch.clear()
        }

        if (
            LibraryScanGuard.shouldPruneMissing(
                traversal = traversal,
                activeKeysCount = activeKeys.size,
                skippedInvalidCount = skippedInvalid,
                unavailableCount = unavailableCount
            )
        ) {
            if (activeKeys.isEmpty()) {
                bookDao.deleteAllInFolder(folder.uriOrPath)
            } else if (activeKeys.size <= 900) {
                bookDao.deleteMissingInFolder(folder.uriOrPath, activeKeys)
            } else {
                val activeSet = activeKeys.toHashSet()
                existingMap.values.filter { it.fileKey !in activeSet }.forEach {
                    bookDao.deleteBookById(it.id)
                }
            }
        }

        val count = bookDao.countBooksInFolder(folder.uriOrPath)
        val syncedAt = System.currentTimeMillis()
        folderDao.updateSyncStats(folder.uriOrPath, syncedAt, count)
        folderScopeDao?.updateSyncStats(FolderScopeType.EPUB_WATCH.name, folder.uriOrPath, syncedAt, count)
        return Triple(newlyIndexed, skippedInvalid, unavailableCount)
    }

    private suspend fun traverseSafTreeFast(
        treeUri: Uri,
        parentDocId: String,
        onEpubFound: suspend (Uri, String, Long, Long) -> Unit
    ): FolderTraversalResult {
        val queue = ArrayDeque<String>()
        queue.add(parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        var completed = true
        var unavailable = 0

        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val docId = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val cursor = try {
                context.contentResolver.query(childrenUri, projection, null, null, null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                completed = false
                unavailable++
                continue
            }
            if (cursor == null) {
                completed = false
                unavailable++
                continue
            }
            try {
                cursor.use { c ->
                    val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (idIdx < 0 || nameIdx < 0 || mimeIdx < 0) {
                        completed = false
                        unavailable++
                        return@use
                    }
                    while (c.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val childId = c.getString(idIdx) ?: continue
                        val name = c.getString(nameIdx).orEmpty()
                        val mime = c.getString(mimeIdx).orEmpty()
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!name.startsWith(".")) queue.addLast(childId)
                        } else if (name.endsWith(".epub", ignoreCase = true) ||
                            mime.equals("application/epub+zip", ignoreCase = true)
                        ) {
                            val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                            val lastMod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            onEpubFound(docUri, name, size, lastMod)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                completed = false
                unavailable++
            }
        }
        return FolderTraversalResult(completed = completed, unavailableCount = unavailable)
    }

    companion object {
        /** Folder-key prefix for books discovered through MediaStore. */
        const val MEDIASTORE_FOLDER_PREFIX = "mediastore://"
        const val SINGLE_IMPORTS_FOLDER = "single_imports"
    }
}
