package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

enum class LibrarySortOption(val label: String) {
    RECENT("Recent"),
    TITLE("Title (A–Z)"),
    AUTHOR("Author (A–Z)"),
    DATE_ADDED("Date Added"),
    PROGRESS_ASC("Progress (0% → 100%)"),
    PROGRESS_DESC("Progress (100% → 0%)")
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM watched_folders ORDER BY addedAt DESC")
    fun observeFolders(): Flow<List<WatchedFolderEntity>>

    @Query("SELECT * FROM watched_folders")
    suspend fun getAllFolders(): List<WatchedFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolder(folder: WatchedFolderEntity)

    @Query("UPDATE watched_folders SET lastSyncedAt = :timestamp, bookCount = :count WHERE uriOrPath = :uriOrPath")
    suspend fun updateSyncStats(uriOrPath: String, timestamp: Long, count: Int)

    @Query("DELETE FROM watched_folders WHERE uriOrPath = :uriOrPath")
    suspend fun deleteFolder(uriOrPath: String)
}

@Dao
interface BookDao {
    @Query("SELECT * FROM books WHERE lastOpenedAt > 0 AND isHidden = 0 AND isAliasHidden = 0 ORDER BY lastOpenedAt DESC LIMIT 12")
    fun observeRecentBooks(): Flow<List<BookEntity>>

    @Query("SELECT COUNT(*) FROM books WHERE isHidden = 0 AND isAliasHidden = 0")
    fun observeTotalCount(): Flow<Int>

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    suspend fun getBookById(bookId: Long): BookEntity?

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    fun observeBookById(bookId: Long): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE fileKey = :fileKey LIMIT 1")
    suspend fun getBookByFileKey(fileKey: String): BookEntity?

    /**
     * Fallback for a key produced on another device. The path does not survive the
     * move, but the file name does.
     */
    @Query("SELECT * FROM books WHERE fileKey LIKE '%' || :fileName ORDER BY lastOpenedAt DESC LIMIT 1")
    suspend fun getBookByFileKeyEndingWith(fileName: String): BookEntity?

    /**
     * Every book whose key ends with this file name, newest first.
     *
     * The single-row query above answers "which one did the user open last", which is the
     * wrong answer when two editions of the same file name are in the library: importing a
     * map would silently attach to whichever was opened more recently.
     */
    @Query("SELECT * FROM books WHERE fileKey LIKE '%' || :fileName ORDER BY lastOpenedAt DESC")
    suspend fun getBooksByFileKeyEndingWith(fileName: String): List<BookEntity>

    @Query("SELECT * FROM books WHERE canonicalFileKey = :canonicalFileKey ORDER BY id ASC")
    suspend fun getBooksByCanonicalFileKey(canonicalFileKey: String): List<BookEntity>

    @Query("SELECT * FROM books WHERE folderKey = :folderKey")
    suspend fun getBooksForFolder(folderKey: String): List<BookEntity>

    @Query("SELECT * FROM books")
    suspend fun getAllBooksOnce(): List<BookEntity>

    @Query("SELECT * FROM books WHERE isAliasHidden = 0")
    fun observeAllVisibleBooks(): Flow<List<BookEntity>>

    @Query("SELECT COUNT(*) FROM books WHERE folderKey = :folderKey AND isAliasHidden = 0")
    suspend fun countBooksInFolder(folderKey: String): Int

    @Query("SELECT DISTINCT language FROM books WHERE language != '' ORDER BY language ASC")
    fun observeDistinctLanguages(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBooksIgnore(books: List<BookEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBook(book: BookEntity): Long

    @Query(
        """
        UPDATE books SET
            parentFolderName = :parentFolderName,
            title = :title,
            author = :author,
            language = :language,
            coverPath = :coverPath,
            chapterCount = :chapterCount,
            fileSizeBytes = :fileSizeBytes,
            lastModified = :lastModified
        WHERE fileKey = :fileKey
        """
    )
    suspend fun updateBookMetadata(
        fileKey: String,
        parentFolderName: String,
        title: String,
        author: String,
        language: String,
        coverPath: String?,
        chapterCount: Int,
        fileSizeBytes: Long,
        lastModified: Long
    )

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBookIgnore(book: BookEntity): Long

    @Query(
        """
        UPDATE books SET
            parentFolderName = :parentFolderName,
            title = :title,
            author = :author,
            language = :language,
            coverPath = COALESCE(:coverPath, coverPath),
            chapterCount = :chapterCount,
            fileSizeBytes = :fileSizeBytes,
            lastModified = :lastModified,
            canonicalFileKey = COALESCE(:canonicalFileKey, canonicalFileKey),
            canonicalFolderKey = COALESCE(:canonicalFolderKey, canonicalFolderKey),
            availabilityState = :availabilityState
        WHERE id = :bookId
        """
    )
    suspend fun updateBookMetadataById(
        bookId: Long,
        parentFolderName: String,
        title: String,
        author: String,
        language: String,
        coverPath: String?,
        chapterCount: Int,
        fileSizeBytes: Long,
        lastModified: Long,
        canonicalFileKey: String?,
        canonicalFolderKey: String?,
        availabilityState: String
    )

    @Query(
        """
        UPDATE books SET
            canonicalFileKey = COALESCE(:canonicalFileKey, canonicalFileKey),
            canonicalFolderKey = COALESCE(:canonicalFolderKey, canonicalFolderKey)
        WHERE id = :bookId
        """
    )
    suspend fun updateBookCanonicalKeys(
        bookId: Long,
        canonicalFileKey: String?,
        canonicalFolderKey: String?
    )

    @Query("UPDATE books SET isAliasHidden = :isAliasHidden, aliasOfId = :aliasOfId WHERE id = :bookId")
    suspend fun updateBookAliasState(bookId: Long, isAliasHidden: Boolean, aliasOfId: Long?)

    @Query("UPDATE books SET provenance = 'MANUAL_IMPORT' WHERE id = :bookId")
    suspend fun markBookManuallyImported(bookId: Long)

    @Query("UPDATE books SET availabilityState = :availabilityState WHERE id = :bookId")
    suspend fun updateBookAvailability(bookId: Long, availabilityState: String)

    @Transaction
    suspend fun upsertPreservingProgress(books: List<BookEntity>) {
        for (book in books) {
            val inserted = insertBooksIgnore(listOf(book)).firstOrNull() ?: -1L
            if (inserted == -1L) {
                updateBookMetadata(
                    fileKey = book.fileKey,
                    parentFolderName = book.parentFolderName,
                    title = book.title,
                    author = book.author,
                    language = book.language,
                    coverPath = book.coverPath,
                    chapterCount = book.chapterCount,
                    fileSizeBytes = book.fileSizeBytes,
                    lastModified = book.lastModified
                )
            }
        }
    }

    @Query(
        """
        UPDATE books SET
            currentChapterIndex = :chapterIndex,
            currentSentenceIndex = :sentenceIndex,
            scrollOffset = :scrollOffset,
            progressPercent = :progressPercent,
            lastOpenedAt = :lastOpenedAt,
            isFinished = CASE WHEN :progressPercent >= 0.99 THEN 1 ELSE isFinished END
        WHERE id = :bookId
        """
    )
    suspend fun updateReadingProgress(
        bookId: Long,
        chapterIndex: Int,
        sentenceIndex: Int,
        scrollOffset: Int,
        progressPercent: Float,
        lastOpenedAt: Long
    )

    @Query("UPDATE books SET pagedRatio = :ratio WHERE id = :bookId")
    suspend fun updatePagedRatio(bookId: Long, ratio: Float)

    /**
     * The merged chapter count, written once the reader has actually parsed the book.
     *
     * `books.chapterCount` comes from the package document's spine, so a 407-chapter novel
     * whose chapters are split over 692 documents is stored as 692 until someone parses it.
     */
    @Query("UPDATE books SET chapterCount = :chapterCount WHERE id = :bookId")
    suspend fun updateChapterCount(bookId: Long, chapterCount: Int)

    /**
     * Moves a book's saved place onto the merged chapter list, once.
     *
     * Written by ChapterIndexMigrator only, and deliberately does not touch progressPercent:
     * the migrator runs at start-up, before the reader knows anything else about the book.
     */
    @Query(
        """
        UPDATE books SET
            currentChapterIndex = :chapterIndex,
            currentSentenceIndex = :sentenceIndex,
            scrollOffset = :scrollOffset,
            pagedRatio = :pagedRatio
        WHERE id = :bookId
        """
    )
    suspend fun migrateChapterPosition(
        bookId: Long,
        chapterIndex: Int,
        sentenceIndex: Int,
        scrollOffset: Int,
        pagedRatio: Float
    )

    @Query("UPDATE books SET shelfId = :shelfId WHERE id = :bookId")
    suspend fun updateBookShelf(bookId: Long, shelfId: Long)

    @Query("UPDATE books SET isFinished = :isFinished WHERE id = :bookId")
    suspend fun updateBookFinished(bookId: Long, isFinished: Boolean)

    @Query("UPDATE books SET isHidden = :isHidden WHERE id = :bookId")
    suspend fun updateBookHidden(bookId: Long, isHidden: Boolean)

    @Query("DELETE FROM books WHERE folderKey = :folderKey AND provenance != 'MANUAL_IMPORT' AND fileKey NOT IN (:activeKeys)")
    suspend fun deleteMissingInFolder(folderKey: String, activeKeys: List<String>)

    @Query("DELETE FROM books WHERE folderKey = :folderKey")
    suspend fun deleteAllInFolder(folderKey: String)

    @Query("DELETE FROM books WHERE folderKey = :folderKey AND provenance != 'MANUAL_IMPORT'")
    suspend fun deleteAutoScannedInFolder(folderKey: String)

    /** Large scan batches still check provenance at deletion time. */
    @Query("DELETE FROM books WHERE id = :bookId AND provenance != 'MANUAL_IMPORT'")
    suspend fun deleteAutoScannedBookById(bookId: Long)

    @Query("DELETE FROM books WHERE id = :bookId")
    suspend fun deleteBookById(bookId: Long)

    @RawQuery(observedEntities = [BookEntity::class])
    fun observeFilteredBooks(query: SupportSQLiteQuery): Flow<List<BookEntity>>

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

    fun observeLibraryBooks(
        searchQuery: String = "",
        folderFilter: String? = null,
        shelfId: Long? = null,
        progressFilter: String? = null,
        languageFilter: String? = null,
        showHidden: Boolean = false,
        sortOption: LibrarySortOption = LibrarySortOption.RECENT
    ): Flow<List<BookEntity>> {
        val args = mutableListOf<Any>()
        val whereClauses = mutableListOf<String>()

        if (showHidden) {
            whereClauses += "isHidden = 1 AND isAliasHidden = 0"
        } else {
            whereClauses += "isHidden = 0 AND isAliasHidden = 0"
        }

        if (!folderFilter.isNullOrBlank()) {
            whereClauses += "folderKey = ?"
            args += folderFilter
        }

        if (shelfId != null) {
            whereClauses += "shelfId = ?"
            args += shelfId
        }

        if (!languageFilter.isNullOrBlank()) {
            whereClauses += "language = ?"
            args += languageFilter
        }

        when (progressFilter) {
            "NOT_STARTED" -> whereClauses += "progressPercent = 0.0 AND isFinished = 0"
            "IN_PROGRESS" -> whereClauses += "progressPercent > 0.0 AND progressPercent < 0.99 AND isFinished = 0"
            "FINISHED" -> whereClauses += "(isFinished = 1 OR progressPercent >= 0.99)"
        }

        val trimmed = searchQuery.trim()
        if (trimmed.isNotEmpty()) {
            whereClauses += "(title LIKE ? OR author LIKE ?)"
            val pattern = "%$trimmed%"
            args += pattern
            args += pattern
        }

        val whereSql = if (whereClauses.isEmpty()) "" else "WHERE ${whereClauses.joinToString(" AND ")}"
        val orderSql = when (sortOption) {
            LibrarySortOption.RECENT -> "ORDER BY CASE WHEN lastOpenedAt > 0 THEN 0 ELSE 1 END, lastOpenedAt DESC, addedAt DESC"
            LibrarySortOption.TITLE -> "ORDER BY title COLLATE NOCASE ASC"
            LibrarySortOption.AUTHOR -> "ORDER BY author COLLATE NOCASE ASC, title COLLATE NOCASE ASC"
            LibrarySortOption.DATE_ADDED -> "ORDER BY addedAt DESC"
            LibrarySortOption.PROGRESS_ASC -> "ORDER BY progressPercent ASC, title COLLATE NOCASE ASC"
            LibrarySortOption.PROGRESS_DESC -> "ORDER BY progressPercent DESC, title COLLATE NOCASE ASC"
        }

        val sql = "SELECT * FROM books $whereSql $orderSql"
        return observeFilteredBooks(SimpleSQLiteQuery(sql, args.toTypedArray()))
    }
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY chapterIndex ASC, sentenceIndex ASC")
    fun observeBookmarksForBook(bookId: Long): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeAllBookmarks(): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    suspend fun getAllBookmarksOnce(): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: BookmarkEntity): Long

    @Query("UPDATE bookmarks SET note = :note, noteImage = :noteImage, highlightAll = :highlightAll WHERE id = :id")
    suspend fun updateBookmarkNote(id: Long, note: String, noteImage: String, highlightAll: Boolean)

    @Query("SELECT * FROM bookmarks WHERE id = :id LIMIT 1")
    suspend fun getBookmarkById(id: Long): BookmarkEntity?

    /**
     * A bookmark's chapter and sentence after the chapter list was merged. Written by
     * ChapterIndexMigrator; the selected text, note and offsets are left exactly as they were.
     */
    @Query("UPDATE bookmarks SET chapterIndex = :chapterIndex, sentenceIndex = :sentenceIndex WHERE id = :id")
    suspend fun migrateBookmarkPosition(id: Long, chapterIndex: Int, sentenceIndex: Int)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteBookmark(id: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE bookId = :bookId AND chapterIndex = :chapterIndex AND type = 'BOOKMARK')")
    suspend fun hasBookmarkForChapter(bookId: Long, chapterIndex: Int): Boolean

    @Query("DELETE FROM bookmarks WHERE bookId = :bookId AND chapterIndex = :chapterIndex AND type = 'BOOKMARK'")
    suspend fun deleteBookmarkForChapter(bookId: Long, chapterIndex: Int)

    @Query("DELETE FROM bookmarks WHERE bookId = :bookId AND chapterIndex = :chapterIndex AND sentenceIndex = :sentenceIndex")
    suspend fun deleteBookmarkBySentence(bookId: Long, chapterIndex: Int, sentenceIndex: Int)
}

@Dao
interface ShelfDao {
    @Query("SELECT * FROM shelves ORDER BY createdAt ASC")
    fun observeShelves(): Flow<List<ShelfEntity>>

    @Query("SELECT * FROM shelves ORDER BY createdAt ASC")
    suspend fun getAllShelvesOnce(): List<ShelfEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShelf(shelf: ShelfEntity): Long

    @Query("DELETE FROM shelves WHERE id = :id")
    suspend fun deleteShelf(id: Long)
}

@Dao
interface AudiobookDao {
    @Query("SELECT * FROM audiobooks WHERE isAliasHidden = 0 ORDER BY CASE WHEN lastPlayedAt > 0 THEN 0 ELSE 1 END, lastPlayedAt DESC, addedAt DESC")
    fun observeAllAudiobooks(): Flow<List<AudiobookEntity>>

    @Query("SELECT * FROM audiobooks WHERE id = :id LIMIT 1")
    suspend fun getAudiobookById(id: Long): AudiobookEntity?

    @Query("SELECT * FROM audiobooks")
    suspend fun getAllAudiobooksOnce(): List<AudiobookEntity>

    @Query("SELECT * FROM audiobooks WHERE id = :id LIMIT 1")
    fun observeAudiobookById(id: Long): Flow<AudiobookEntity?>

    @Query("SELECT * FROM audiobooks WHERE fileUri = :fileUri LIMIT 1")
    suspend fun getAudiobookByUri(fileUri: String): AudiobookEntity?

    @Query("SELECT * FROM audiobooks WHERE canonicalFileKey = :canonicalFileKey ORDER BY id ASC")
    suspend fun getAudiobooksByCanonicalFileKey(canonicalFileKey: String): List<AudiobookEntity>

    @Query("SELECT * FROM audiobooks WHERE canonicalFolderKey = :canonicalFolderKey AND isFolderAudiobook = 1 ORDER BY id ASC")
    suspend fun getFolderAudiobooksByCanonicalFolderKey(canonicalFolderKey: String): List<AudiobookEntity>

    @Query("SELECT * FROM audiobooks WHERE sourceEpubKey = :fileKey AND isAliasHidden = 0 ORDER BY lastPlayedAt DESC, addedAt DESC")
    fun observeAudiobooksBySourceEpubKey(fileKey: String): Flow<List<AudiobookEntity>>

    @Query("SELECT * FROM audiobooks WHERE sourceEpubKey = :fileKey AND isAliasHidden = 0 ORDER BY lastPlayedAt DESC, addedAt DESC LIMIT 1")
    suspend fun getLatestAudiobookForEpub(fileKey: String): AudiobookEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAudiobookIgnore(entity: AudiobookEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAudiobook(entity: AudiobookEntity): Long

    @Query(
        """
        UPDATE audiobooks SET
            isDirectPath = :isDirectPath,
            title = :title,
            author = :author,
            narrator = :narrator,
            year = :year,
            genre = :genre,
            coverPath = :coverPath,
            durationMs = :durationMs,
            chapterCount = :chapterCount,
            chaptersJson = :chaptersJson,
            sourceEpubKey = :sourceEpubKey,
            sourceEpubIsDirect = :sourceEpubIsDirect,
            syncJsonPath = :syncJsonPath,
            isFolderAudiobook = :isFolderAudiobook,
            folderUri = :folderUri,
            chapterFilesJson = :chapterFilesJson
        WHERE id = :id
        """
    )
    suspend fun updateAudiobookContent(
        id: Long,
        isDirectPath: Boolean,
        title: String,
        author: String,
        narrator: String,
        year: String,
        genre: String,
        coverPath: String?,
        durationMs: Long,
        chapterCount: Int,
        chaptersJson: String,
        sourceEpubKey: String?,
        sourceEpubIsDirect: Boolean,
        syncJsonPath: String?,
        isFolderAudiobook: Boolean,
        folderUri: String?,
        chapterFilesJson: String
    )

    @Transaction
    suspend fun upsertAudiobookPreservingProgress(entity: AudiobookEntity): Long {
        val existing = getAudiobookByUri(entity.fileUri)
        return if (existing != null) {
            updateAudiobookContent(
                id = existing.id,
                isDirectPath = entity.isDirectPath,
                title = entity.title,
                author = entity.author,
                narrator = entity.narrator,
                year = entity.year,
                genre = entity.genre,
                coverPath = entity.coverPath ?: existing.coverPath,
                durationMs = entity.durationMs,
                chapterCount = entity.chapterCount,
                chaptersJson = entity.chaptersJson,
                sourceEpubKey = entity.sourceEpubKey ?: existing.sourceEpubKey,
                sourceEpubIsDirect = if (entity.sourceEpubKey != null) entity.sourceEpubIsDirect else existing.sourceEpubIsDirect,
                syncJsonPath = entity.syncJsonPath ?: existing.syncJsonPath,
                isFolderAudiobook = entity.isFolderAudiobook,
                folderUri = entity.folderUri ?: existing.folderUri,
                chapterFilesJson = entity.chapterFilesJson
            )
            existing.id
        } else {
            upsertAudiobook(entity)
        }
    }

    @Query("UPDATE audiobooks SET lastPositionMs = :positionMs, lastPlayedAt = :playedAt WHERE id = :id")
    suspend fun updatePlaybackProgress(id: Long, positionMs: Long, playedAt: Long)

    /**
     * Drops a link whose sync map could not be remapped onto the merged chapter list.
     *
     * The audio files and the map stay where they are; clearing the link is what makes the
     * player say "sync needs re-linking" instead of jumping to a chapter that moved.
     */
    @Query("UPDATE audiobooks SET sourceEpubKey = NULL, sourceEpubIsDirect = 0 WHERE id = :id")
    suspend fun clearSourceEpubLink(id: Long)

    /**
     * The book chapter this audiobook starts at.
     *
     * Written by the import that knows it, never by [updateAudiobookContent]: a re-import or a
     * folder rescan that leaves the field alone must not reset it to 0.
     */
    @Query("UPDATE audiobooks SET chapterOffset = :chapterOffset WHERE id = :id")
    suspend fun updateChapterOffset(id: Long, chapterOffset: Int)

    @Query("UPDATE audiobooks SET isFinished = :finished WHERE id = :id")
    suspend fun updateAudiobookFinished(id: Long, finished: Boolean)

    /** Points the player at a timing file, replacing whatever it read before. */
    @Query("UPDATE audiobooks SET syncJsonPath = :path WHERE id = :id")
    suspend fun updateSyncJsonPath(id: Long, path: String?)

    @Query("SELECT * FROM audiobooks WHERE sourceEpubKey = :fileKey")
    suspend fun getAudiobooksBySourceEpubKeyOnce(fileKey: String): List<AudiobookEntity>

    /**
     * Drops the flattened timeline path, so the player stops reading sentence timings that
     * belong to a map this audiobook no longer has.
     */
    @Query("UPDATE audiobooks SET syncJsonPath = NULL WHERE id = :id")
    suspend fun clearSyncJsonPath(id: Long)

    @Query(
        """
        UPDATE audiobooks SET
            canonicalFileKey = COALESCE(:canonicalFileKey, canonicalFileKey),
            canonicalFolderKey = COALESCE(:canonicalFolderKey, canonicalFolderKey)
        WHERE id = :id
        """
    )
    suspend fun updateAudiobookCanonicalKeys(
        id: Long,
        canonicalFileKey: String?,
        canonicalFolderKey: String?
    )

    @Query(
        """
        UPDATE audiobooks SET
            epubLinkState = :linkState,
            foreignSourceEpubHint = :foreignHint
        WHERE id = :id
        """
    )
    suspend fun updateAudiobookLinkState(id: Long, linkState: String, foreignHint: String?)

    @Query("UPDATE audiobooks SET provenance = :provenance WHERE id = :id")
    suspend fun updateAudiobookProvenance(id: Long, provenance: String)

    @Query("UPDATE audiobooks SET availabilityState = :availabilityState WHERE id = :id")
    suspend fun updateAudiobookAvailability(id: Long, availabilityState: String)

    @Query("UPDATE audiobooks SET isAliasHidden = :isAliasHidden, aliasOfId = :aliasOfId WHERE id = :id")
    suspend fun updateAudiobookAliasState(id: Long, isAliasHidden: Boolean, aliasOfId: Long?)

    @Query("DELETE FROM audiobooks WHERE id = :id")
    suspend fun deleteAudiobook(id: Long)
}

@Dao
interface MediaAliasDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAliasIgnore(alias: MediaAliasEntity): Long

    @Query(
        """
        UPDATE media_aliases SET
            targetEntityId = :targetEntityId,
            canonicalKey = COALESCE(:canonicalKey, canonicalKey),
            routeType = :routeType,
            isDirectPath = :isDirectPath,
            isReadable = :isReadable,
            lastSeenAt = :lastSeenAt
        WHERE mediaType = :mediaType AND rawUri = :rawUri
        """
    )
    suspend fun updateAlias(
        mediaType: String,
        rawUri: String,
        targetEntityId: Long,
        canonicalKey: String?,
        routeType: String,
        isDirectPath: Boolean,
        isReadable: Boolean,
        lastSeenAt: Long
    )

    @Transaction
    suspend fun upsertAlias(alias: MediaAliasEntity) {
        val inserted = insertAliasIgnore(alias)
        if (inserted == -1L) {
            updateAlias(
                mediaType = alias.mediaType,
                rawUri = alias.rawUri,
                targetEntityId = alias.targetEntityId,
                canonicalKey = alias.canonicalKey,
                routeType = alias.routeType,
                isDirectPath = alias.isDirectPath,
                isReadable = alias.isReadable,
                lastSeenAt = alias.lastSeenAt
            )
        }
    }

    @Query("SELECT * FROM media_aliases WHERE mediaType = :mediaType AND rawUri = :rawUri LIMIT 1")
    suspend fun findByRawUri(mediaType: String, rawUri: String): MediaAliasEntity?

    @Query("SELECT * FROM media_aliases WHERE mediaType = :mediaType AND canonicalKey = :canonicalKey ORDER BY lastSeenAt DESC")
    suspend fun findByCanonicalKey(mediaType: String, canonicalKey: String): List<MediaAliasEntity>

    @Query("SELECT * FROM media_aliases WHERE mediaType = :mediaType AND targetEntityId = :targetEntityId")
    suspend fun findForTarget(mediaType: String, targetEntityId: Long): List<MediaAliasEntity>

    @Query("SELECT * FROM media_aliases")
    suspend fun getAllAliasesOnce(): List<MediaAliasEntity>

    @Query("UPDATE media_aliases SET canonicalKey = :canonicalKey WHERE id = :id")
    suspend fun updateCanonicalKey(id: Long, canonicalKey: String?)

    @Query("DELETE FROM media_aliases WHERE mediaType = :mediaType AND targetEntityId = :targetEntityId")
    suspend fun deleteForTarget(mediaType: String, targetEntityId: Long)
}

@Dao
interface FolderScopeDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertScopeIgnore(scope: FolderScopeEntity): Long

    @Query("SELECT * FROM folder_scopes WHERE scope = :scope ORDER BY addedAt DESC")
    fun observeScopesByType(scope: String): Flow<List<FolderScopeEntity>>

    @Query("SELECT * FROM folder_scopes WHERE scope = :scope")
    suspend fun getScopesByTypeOnce(scope: String): List<FolderScopeEntity>

    @Query("SELECT * FROM folder_scopes")
    suspend fun getAllScopesOnce(): List<FolderScopeEntity>

    @Query("SELECT * FROM folder_scopes WHERE scope = :scope AND rawUriOrPath = :rawUriOrPath LIMIT 1")
    suspend fun findScope(scope: String, rawUriOrPath: String): FolderScopeEntity?

    @Query("UPDATE folder_scopes SET canonicalFolderKey = :canonicalFolderKey WHERE id = :id")
    suspend fun updateCanonicalFolderKey(id: Long, canonicalFolderKey: String?)

    @Query("UPDATE folder_scopes SET lastSyncedAt = :timestamp, cachedItemCount = :count WHERE scope = :scope AND rawUriOrPath = :rawUriOrPath")
    suspend fun updateSyncStats(scope: String, rawUriOrPath: String, timestamp: Long, count: Int)

    @Query("DELETE FROM folder_scopes WHERE scope = :scope AND rawUriOrPath = :rawUriOrPath")
    suspend fun deleteScope(scope: String, rawUriOrPath: String)
}

@Dao
interface UriGrantDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGrantIgnore(grant: UriGrantEntity)

    @Query("SELECT * FROM uri_grants WHERE treeOrDocUri = :uri")
    suspend fun getOwnersForUri(uri: String): List<UriGrantEntity>

    @Query("SELECT * FROM uri_grants")
    suspend fun getAllGrantsOnce(): List<UriGrantEntity>

    @Query("DELETE FROM uri_grants WHERE treeOrDocUri = :uri AND ownerType = :ownerType AND ownerId = :ownerId")
    suspend fun removeGrant(uri: String, ownerType: String, ownerId: String)

    @Query("SELECT COUNT(*) FROM uri_grants WHERE treeOrDocUri = :uri")
    suspend fun countOwnersForUri(uri: String): Int
}

@Dao
interface PronunciationRuleDao {
    @Query("SELECT * FROM pronunciation_rules ORDER BY CASE WHEN scope = 'BOOK' THEN 0 ELSE 1 END, id DESC")
    fun observeAllRules(): Flow<List<PronunciationRuleEntity>>

    @Query(
        """
        SELECT * FROM pronunciation_rules
        WHERE scope = 'GLOBAL' OR bookId = :bookId
        ORDER BY CASE WHEN scope = 'BOOK' THEN 0 ELSE 1 END, id DESC
        """
    )
    fun observeRulesForBook(bookId: Long): Flow<List<PronunciationRuleEntity>>

    @Query("SELECT * FROM pronunciation_rules WHERE kind = 'TERM' AND scope = 'BOOK' AND bookId = :bookId ORDER BY id DESC")
    fun observeTermRulesForBook(bookId: Long): Flow<List<PronunciationRuleEntity>>

    @Query("SELECT * FROM pronunciation_rules WHERE kind = 'TERM' AND scope = 'BOOK' AND bookId = :bookId AND isEnabled = 1")
    suspend fun getEnabledTermRulesForBook(bookId: Long): List<PronunciationRuleEntity>

    @Query("SELECT * FROM pronunciation_rules ORDER BY CASE WHEN scope = 'BOOK' THEN 0 ELSE 1 END, id ASC")
    suspend fun getAllRulesOnce(): List<PronunciationRuleEntity>

    @Query(
        """
        SELECT * FROM pronunciation_rules
        WHERE isEnabled = 1 AND applyToAudio = 1 AND (scope = 'GLOBAL' OR (:bookId IS NOT NULL AND scope = 'BOOK' AND bookId = :bookId))
        ORDER BY CASE WHEN scope = 'BOOK' THEN 0 ELSE 1 END, id ASC
        """
    )
    suspend fun getEnabledRulesForPlayback(bookId: Long?): List<PronunciationRuleEntity>

    @Query(
        """
        SELECT * FROM pronunciation_rules
        WHERE isEnabled = 1 AND applyToReaderText = 1 AND (scope = 'GLOBAL' OR (:bookId IS NOT NULL AND scope = 'BOOK' AND bookId = :bookId))
        ORDER BY CASE WHEN scope = 'BOOK' THEN 0 ELSE 1 END, id ASC
        """
    )
    suspend fun getEnabledRulesForReaderDisplay(bookId: Long?): List<PronunciationRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRule(rule: PronunciationRuleEntity): Long

    @androidx.room.Update
    suspend fun updateRule(rule: PronunciationRuleEntity)

    @Query("UPDATE pronunciation_rules SET isEnabled = :enabled WHERE id = :id")
    suspend fun setRuleEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM pronunciation_rules WHERE id = :id")
    suspend fun deleteRule(id: Long)
}

/**
 * Cast and per-chapter script storage. Deliberately small: the repository owns the
 * decisions, this owns the SQL.
 */
@Dao
interface CharacterVoiceDao {
    @Query(
        """
        SELECT * FROM book_characters
        WHERE bookId = :bookId
        ORDER BY CASE WHEN canonicalName = 'Narrator' THEN 0 ELSE 1 END, firstSeenChapter ASC, canonicalName COLLATE NOCASE ASC
        """
    )
    fun observeCharactersForBook(bookId: Long): Flow<List<BookCharacterEntity>>

    @Query(
        """
        SELECT * FROM book_characters
        WHERE bookId = :bookId
        ORDER BY CASE WHEN canonicalName = 'Narrator' THEN 0 ELSE 1 END, firstSeenChapter ASC, canonicalName COLLATE NOCASE ASC
        """
    )
    suspend fun getCharactersForBook(bookId: Long): List<BookCharacterEntity>

    @Query("SELECT * FROM book_characters WHERE bookId = :bookId AND canonicalName = :name COLLATE NOCASE LIMIT 1")
    suspend fun getCharacterByName(bookId: Long, name: String): BookCharacterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacter(character: BookCharacterEntity): Long

    @Update
    suspend fun updateCharacter(character: BookCharacterEntity)

    @Query("DELETE FROM book_characters WHERE id = :id")
    suspend fun deleteCharacter(id: Long)

    @Query("DELETE FROM book_characters WHERE bookId = :bookId")
    suspend fun clearCharactersForBook(bookId: Long)

    @Query("SELECT * FROM chapter_speaker_scripts WHERE bookId = :bookId AND chapterIndex = :chapterIndex LIMIT 1")
    suspend fun getChapterScript(bookId: Long, chapterIndex: Int): ChapterSpeakerScriptEntity?

    /** Every analyzed chapter of a book, used to tell a character who speaks from one who never did. */
    @Query("SELECT * FROM chapter_speaker_scripts WHERE bookId = :bookId")
    suspend fun getAllChapterScripts(bookId: Long): List<ChapterSpeakerScriptEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM chapter_speaker_scripts WHERE bookId = :bookId AND chapterIndex = :chapterIndex)")
    fun observeHasChapterScript(bookId: Long, chapterIndex: Int): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChapterScript(script: ChapterSpeakerScriptEntity): Long

    @Query("DELETE FROM chapter_speaker_scripts WHERE bookId = :bookId AND chapterIndex = :chapterIndex")
    suspend fun deleteChapterScript(bookId: Long, chapterIndex: Int)

    @Query("DELETE FROM chapter_speaker_scripts WHERE bookId = :bookId")
    suspend fun clearScriptsForBook(bookId: Long)
}
