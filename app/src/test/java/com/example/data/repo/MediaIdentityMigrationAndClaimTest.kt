package com.example.data.repo

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audiobook.EpubLinkState
import com.example.audiobook.FolderScopeType
import com.example.audiobook.GrantOwnerType
import com.example.audiobook.MediaAliasType
import com.example.audiobook.MediaProvenance
import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.LexiDatabase
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaIdentityMigrationAndClaimTest {

    private var activeDb: LexiDatabase? = null
    private var activeDbName: String? = null

    @After
    fun tearDown() {
        activeDb?.close()
        activeDb = null
        activeDbName?.let { name ->
            ApplicationProvider.getApplicationContext<Context>().deleteDatabase(name)
        }
        activeDbName = null
    }

    private fun openInMemoryDb(): LexiDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { activeDb = it }
    }

    private fun createV16Database(context: Context, dbName: String) {
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `watched_folders` (
                    `uriOrPath` TEXT NOT NULL,
                    `displayName` TEXT NOT NULL,
                    `isDirectPath` INTEGER NOT NULL,
                    `addedAt` INTEGER NOT NULL,
                    `lastSyncedAt` INTEGER NOT NULL,
                    `bookCount` INTEGER NOT NULL,
                    PRIMARY KEY(`uriOrPath`)
                )
                """.trimIndent()
            )
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `books` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `fileKey` TEXT NOT NULL,
                    `folderKey` TEXT NOT NULL,
                    `parentFolderName` TEXT NOT NULL DEFAULT '',
                    `isDirectPath` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `author` TEXT NOT NULL,
                    `language` TEXT NOT NULL,
                    `coverPath` TEXT,
                    `chapterCount` INTEGER NOT NULL,
                    `fileSizeBytes` INTEGER NOT NULL,
                    `lastModified` INTEGER NOT NULL,
                    `addedAt` INTEGER NOT NULL,
                    `lastOpenedAt` INTEGER NOT NULL,
                    `currentChapterIndex` INTEGER NOT NULL,
                    `currentSentenceIndex` INTEGER NOT NULL,
                    `scrollOffset` INTEGER NOT NULL,
                    `pagedRatio` REAL NOT NULL DEFAULT -1.0,
                    `progressPercent` REAL NOT NULL,
                    `shelfId` INTEGER NOT NULL DEFAULT 0,
                    `isHidden` INTEGER NOT NULL DEFAULT 0,
                    `isFinished` INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            raw.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_books_fileKey` ON `books` (`fileKey`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_folderKey` ON `books` (`folderKey`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_title` ON `books` (`title`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_author` ON `books` (`author`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_lastOpenedAt` ON `books` (`lastOpenedAt`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_addedAt` ON `books` (`addedAt`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_shelfId` ON `books` (`shelfId`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_isHidden` ON `books` (`isHidden`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_books_isFinished` ON `books` (`isFinished`)")

            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audiobooks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `fileUri` TEXT NOT NULL,
                    `isDirectPath` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `author` TEXT NOT NULL,
                    `narrator` TEXT NOT NULL,
                    `year` TEXT NOT NULL,
                    `genre` TEXT NOT NULL,
                    `coverPath` TEXT,
                    `durationMs` INTEGER NOT NULL,
                    `chapterCount` INTEGER NOT NULL,
                    `chaptersJson` TEXT NOT NULL,
                    `sourceEpubKey` TEXT,
                    `sourceEpubIsDirect` INTEGER NOT NULL,
                    `syncJsonPath` TEXT,
                    `isFolderAudiobook` INTEGER NOT NULL DEFAULT 0,
                    `folderUri` TEXT,
                    `chapterFilesJson` TEXT NOT NULL DEFAULT '[]',
                    `chapterOffset` INTEGER NOT NULL DEFAULT 0,
                    `isFinished` INTEGER NOT NULL DEFAULT 0,
                    `lastPositionMs` INTEGER NOT NULL,
                    `lastPlayedAt` INTEGER NOT NULL,
                    `addedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            raw.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_audiobooks_fileUri` ON `audiobooks` (`fileUri`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobooks_lastPlayedAt` ON `audiobooks` (`lastPlayedAt`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobooks_addedAt` ON `audiobooks` (`addedAt`)")

            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bookmarks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `bookId` INTEGER NOT NULL,
                    `chapterIndex` INTEGER NOT NULL,
                    `sentenceIndex` INTEGER NOT NULL,
                    `selectedText` TEXT NOT NULL,
                    `note` TEXT NOT NULL,
                    `colorHex` TEXT NOT NULL,
                    `type` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `startOffset` INTEGER NOT NULL DEFAULT 0,
                    `endOffset` INTEGER NOT NULL DEFAULT 0,
                    `noteImage` TEXT NOT NULL DEFAULT '',
                    `highlightAll` INTEGER NOT NULL DEFAULT 0,
                    `highlightStyle` TEXT NOT NULL DEFAULT 'FILL'
                )
                """.trimIndent()
            )
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_bookId` ON `bookmarks` (`bookId`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_bookId_chapterIndex_sentenceIndex` ON `bookmarks` (`bookId`, `chapterIndex`, `sentenceIndex`)")

            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `shelves` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `pronunciation_rules` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `findText` TEXT NOT NULL,
                    `replaceWith` TEXT NOT NULL,
                    `scope` TEXT NOT NULL,
                    `bookId` INTEGER,
                    `matchCase` INTEGER NOT NULL,
                    `wholeWordOnly` INTEGER NOT NULL,
                    `isEnabled` INTEGER NOT NULL,
                    `applyToAudio` INTEGER NOT NULL DEFAULT 1,
                    `applyToReaderText` INTEGER NOT NULL DEFAULT 0,
                    `kind` TEXT NOT NULL DEFAULT 'TTS',
                    `termScope` TEXT NOT NULL DEFAULT 'BOOK',
                    `sentenceIndex` INTEGER NOT NULL DEFAULT 0,
                    `startOffset` INTEGER NOT NULL DEFAULT 0,
                    `endOffset` INTEGER NOT NULL DEFAULT 0,
                    `chapterKey` TEXT NOT NULL DEFAULT '',
                    `occurrenceIndex` INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_pronunciation_rules_scope` ON `pronunciation_rules` (`scope`)")
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_pronunciation_rules_bookId` ON `pronunciation_rules` (`bookId`)")

            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `book_characters` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `bookId` INTEGER NOT NULL,
                    `canonicalName` TEXT NOT NULL,
                    `aliasesJson` TEXT NOT NULL,
                    `gender` TEXT NOT NULL,
                    `archetype` TEXT NOT NULL,
                    `colorHex` TEXT NOT NULL,
                    `geminiVoiceName` TEXT NOT NULL,
                    `localVoiceName` TEXT NOT NULL,
                    `localEnginePackage` TEXT NOT NULL DEFAULT '',
                    `localLocaleTag` TEXT NOT NULL DEFAULT '',
                    `pitchOffset` REAL NOT NULL,
                    `rateOffset` REAL NOT NULL,
                    `isUserCustomized` INTEGER NOT NULL,
                    `firstSeenChapter` INTEGER NOT NULL,
                    `confidence` REAL NOT NULL DEFAULT 1.0,
                    `mentionCount` INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            raw.execSQL("CREATE INDEX IF NOT EXISTS `index_book_characters_bookId` ON `book_characters` (`bookId`)")
            raw.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_book_characters_bookId_canonicalName` ON `book_characters` (`bookId`, `canonicalName`)")

            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `chapter_speaker_scripts` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `bookId` INTEGER NOT NULL,
                    `chapterIndex` INTEGER NOT NULL,
                    `contentHash` TEXT NOT NULL,
                    `assignmentsJson` TEXT NOT NULL,
                    `analyzedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            raw.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_chapter_speaker_scripts_bookId_chapterIndex` ON `chapter_speaker_scripts` (`bookId`, `chapterIndex`)")

            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `reader_book_profiles` (
                    `bookId` INTEGER NOT NULL PRIMARY KEY,
                    `favorite` INTEGER NOT NULL,
                    `rating` INTEGER NOT NULL,
                    `category` TEXT NOT NULL,
                    `series` TEXT NOT NULL,
                    `tags` TEXT NOT NULL,
                    `readingMillis` INTEGER NOT NULL
                )
                """.trimIndent()
            )

            // Seed legacy v16 rows across tables, including two zero-progress audiobooks
            // pointing to the same physical file via different routes (must NOT be soft-hidden!).
            val safFolder = "content://com.android.externalstorage.documents/tree/primary%3ABooks"
            raw.execSQL(
                "INSERT INTO watched_folders VALUES (?, 'Books SAF', 0, 1000, 2000, 3)",
                arrayOf(safFolder)
            )
            raw.execSQL(
                "INSERT INTO watched_folders VALUES ('/storage/emulated/0/Audiobooks', 'Audio Direct', 1, 1001, 2001, 2)"
            )
            raw.execSQL(
                """
                INSERT INTO books (id, fileKey, folderKey, parentFolderName, isDirectPath, title, author, language,
                    coverPath, chapterCount, fileSizeBytes, lastModified, addedAt, lastOpenedAt,
                    currentChapterIndex, currentSentenceIndex, scrollOffset, pagedRatio, progressPercent,
                    shelfId, isHidden, isFinished)
                VALUES (11, '/storage/emulated/0/Books/Dune.epub', '/storage/emulated/0/Books', 'Books', 1,
                    'Dune', 'Frank Herbert', 'en', NULL, 10, 500000, 1234, 100, 200,
                    3, 14, 420, 0.37, 0.35, 0, 0, 0)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO books (id, fileKey, folderKey, parentFolderName, isDirectPath, title, author, language,
                    coverPath, chapterCount, fileSizeBytes, lastModified, addedAt, lastOpenedAt,
                    currentChapterIndex, currentSentenceIndex, scrollOffset, pagedRatio, progressPercent,
                    shelfId, isHidden, isFinished)
                VALUES (12, 'content://media/external/file/999', 'media', 'Downloads', 0,
                    'Opaque Book', 'Anon', 'en', NULL, 5, 12345, 2234, 101, 0,
                    0, 0, 0, -1.0, 0.0, 0, 0, 0)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO audiobooks (id, fileUri, isDirectPath, title, author, narrator, year, genre,
                    coverPath, durationMs, chapterCount, chaptersJson, sourceEpubKey, sourceEpubIsDirect,
                    syncJsonPath, isFolderAudiobook, folderUri, chapterFilesJson, chapterOffset, isFinished,
                    lastPositionMs, lastPlayedAt, addedAt)
                VALUES (21, '/storage/emulated/0/Audiobooks/Dune.m4b', 1, 'Dune', 'Frank Herbert', 'Narrator', '', 'Audiobook',
                    NULL, 60000, 4, '[]', NULL, 0, NULL, 0, '/storage/emulated/0/Audiobooks', '[]', 0, 0,
                    0, 0, 100)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO audiobooks (id, fileUri, isDirectPath, title, author, narrator, year, genre,
                    coverPath, durationMs, chapterCount, chaptersJson, sourceEpubKey, sourceEpubIsDirect,
                    syncJsonPath, isFolderAudiobook, folderUri, chapterFilesJson, chapterOffset, isFinished,
                    lastPositionMs, lastPlayedAt, addedAt)
                VALUES (22, 'content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FDune.m4b', 0,
                    'Dune', 'Frank Herbert', 'Narrator', '', 'Audiobook',
                    NULL, 60000, 4, '[]', NULL, 0, NULL, 0, NULL, '[]', 0, 0,
                    0, 0, 105)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO bookmarks (id, bookId, chapterIndex, sentenceIndex, selectedText, note, colorHex, type, createdAt)
                VALUES (31, 11, 3, 14, 'Fear is the mind-killer', 'Remember', '#FFEB3B', 'HIGHLIGHT', 500)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO pronunciation_rules (id, findText, replaceWith, scope, bookId, matchCase, wholeWordOnly, isEnabled)
                VALUES (41, 'MuadDib', 'Mwah-Deeb', 'BOOK', 11, 0, 1, 1)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO book_characters (id, bookId, canonicalName, aliasesJson, gender, archetype, colorHex,
                    geminiVoiceName, localVoiceName, pitchOffset, rateOffset, isUserCustomized, firstSeenChapter)
                VALUES (51, 11, 'Paul', '[]', 'MALE', 'Hero', '#C96528', '', 'en-us', 1.0, 1.0, 1, 0)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO chapter_speaker_scripts (id, bookId, chapterIndex, contentHash, assignmentsJson, analyzedAt)
                VALUES (61, 11, 3, 'abc123', '[]', 600)
                """.trimIndent()
            )
            raw.execSQL(
                "INSERT INTO reader_book_profiles VALUES (11, 1, 5, 'Sci-Fi', 'Dune', 'classic', 90000)"
            )
            raw.version = 16
        } finally {
            raw.close()
        }
    }

    @Test
    fun `real v16 to v17 upgrade preserves all rows and repeated post-open backfill is idempotent`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "lexi_v16_upgrade_test.db"
        activeDbName = dbName
        createV16Database(context, dbName)

        // Open through Room with ONLY MIGRATION_16_17 — Room validates exact v17 schema on open!
        val db = Room.databaseBuilder(context, LexiDatabase::class.java, dbName)
            .addMigrations(LexiDatabase.MIGRATION_16_17)
            .allowMainThreadQueries()
            .build()
        activeDb = db

        val migratedBooks = db.bookDao().getAllBooksOnce()
        val migratedAudio = db.audiobookDao().getAllAudiobooksOnce()
        assertEquals(2, migratedBooks.size)
        assertEquals(2, migratedAudio.size)
        assertEquals(1, db.bookmarkDao().getAllBookmarksOnce().size)
        assertEquals(1, db.pronunciationRuleDao().getAllRulesOnce().size)
        assertEquals(1, db.characterVoiceDao().getCharactersForBook(11L).size)
        assertNotNull(db.characterVoiceDao().getChapterScript(11L, 3))
        assertEquals(1, db.readerBookProfileDao().all().size)

        // Verify book reading progress and pagedRatio preserved untouched.
        val dune = db.bookDao().getBookById(11L)!!
        assertEquals(3, dune.currentChapterIndex)
        assertEquals(14, dune.currentSentenceIndex)
        assertEquals(0.37f, dune.pagedRatio, 0.001f)
        assertEquals(MediaProvenance.LEGACY_UNKNOWN.name, dune.provenance)
        assertFalse(dune.isAliasHidden)
        assertFalse(dune.isIntentionalDuplicate)
        assertNull(dune.canonicalFileKey)

        // Both legacy audiobooks must stay LEGACY_UNKNOWN and visible (never soft-hidden at 0 progress).
        assertTrue(migratedAudio.all { it.provenance == MediaProvenance.LEGACY_UNKNOWN.name && !it.isAliasHidden })

        // Watched folders grandfathered into BOTH EPUB_WATCH & AUDIO_WATCH with scope-qualified grants.
        val scopes = db.folderScopeDao().getAllScopesOnce()
        assertEquals(4, scopes.size)
        assertEquals(2, scopes.count { it.scope == FolderScopeType.EPUB_WATCH.name })
        assertEquals(2, scopes.count { it.scope == FolderScopeType.AUDIO_WATCH.name })

        val safFolder = "content://com.android.externalstorage.documents/tree/primary%3ABooks"
        val grantOwners = db.uriGrantDao().getOwnersForUri(safFolder).map { it.ownerId }.toSet()
        assertEquals(setOf("EPUB_WATCH:$safFolder", "AUDIO_WATCH:$safFolder"), grantOwners)

        // Run post-open backfill TWICE (idempotency check; migration DDL is never re-run).
        val coordinator = MediaIdentityCoordinator(db)
        val firstPass = coordinator.runPostOpenBackfill(preferencesRepository = null)
        val aliasesAfterFirst = db.mediaAliasDao().getAllAliasesOnce().size
        val grantsAfterFirst = db.uriGrantDao().getAllGrantsOnce().size
        val scopesAfterFirst = db.folderScopeDao().getAllScopesOnce().size

        assertTrue(firstPass.booksBackfilled >= 1)
        assertTrue(firstPass.audiobooksBackfilled >= 2)
        assertTrue(firstPass.folderScopesBackfilled >= 2)

        val secondPass = coordinator.runPostOpenBackfill(preferencesRepository = null)
        assertEquals(0, secondPass.booksBackfilled)
        assertEquals(0, secondPass.audiobooksBackfilled)
        assertEquals(0, secondPass.folderScopesBackfilled)
        assertEquals(0, secondPass.aliasesBackfilled)
        assertEquals(aliasesAfterFirst, db.mediaAliasDao().getAllAliasesOnce().size)
        assertEquals(grantsAfterFirst, db.uriGrantDao().getAllGrantsOnce().size)
        assertEquals(scopesAfterFirst, db.folderScopeDao().getAllScopesOnce().size)

        // Provable keys populated; opaque MediaStore URI remains NULL (never guessed).
        assertEquals("primary:books/dune.epub", db.bookDao().getBookById(11L)!!.canonicalFileKey)
        assertNull(db.bookDao().getBookById(12L)!!.canonicalFileKey)
        assertEquals("primary:audiobooks/dune.m4b", db.audiobookDao().getAudiobookById(21L)!!.canonicalFileKey)
        assertEquals("primary:audiobooks/dune.m4b", db.audiobookDao().getAudiobookById(22L)!!.canonicalFileKey)

        // Reconcile must NOT soft-hide LEGACY_UNKNOWN zero-progress duplicates!
        val hiddenCount = coordinator.reconcileProvenAutoAudioDuplicates()
        assertEquals(0, hiddenCount)
        assertEquals(2, db.audiobookDao().observeAllAudiobooks().first().size)
    }

    @Test
    fun `claimAndUpsertBook preserves IDs on exact or canonical match and supports intentional duplicate`() = runTest {
        val db = openInMemoryDb()
        val coordinator = MediaIdentityCoordinator(db)

        val scannedUri = "content://com.android.externalstorage.documents/tree/primary%3ABooks/document/primary%3ABooks%2FDune.epub"
        val pickerUri = "content://com.android.externalstorage.documents/document/primary%3ABooks%2FDune.epub"
        val directPath = "/storage/emulated/0/Books/Dune.epub"

        val first = coordinator.claimAndUpsertBook(
            candidate = BookEntity(
                fileKey = scannedUri,
                folderKey = "primary:books",
                isDirectPath = false,
                title = "Dune",
                author = "Frank Herbert",
                chapterCount = 10
            ),
            provenance = MediaProvenance.AUTO_SCAN
        )
        assertTrue(first.createdNewRow)
        db.bookDao().updateReadingProgress(first.bookId, 4, 8, 250, 0.4f, 999L)

        // Same file via direct path merges onto original ID without resetting progress.
        val aliasClaim = coordinator.claimAndUpsertBook(
            candidate = BookEntity(
                fileKey = directPath,
                folderKey = "/storage/emulated/0/Books",
                isDirectPath = true,
                title = "Dune Updated",
                author = "Frank Herbert",
                chapterCount = 10
            ),
            provenance = MediaProvenance.MANUAL_IMPORT
        )
        assertFalse(aliasClaim.createdNewRow)
        assertTrue(aliasClaim.matchedByCanonicalAlias)
        assertEquals(first.bookId, aliasClaim.bookId)
        assertEquals(4, db.bookDao().getBookById(first.bookId)!!.currentChapterIndex)
        assertEquals(0.4f, db.bookDao().getBookById(first.bookId)!!.progressPercent, 0.001f)

        // Exact URI re-import preserves ID and progress even when allowIntentionalDuplicate = true (no REPLACE).
        val exactRetry = coordinator.claimAndUpsertBook(
            candidate = BookEntity(
                fileKey = scannedUri,
                folderKey = "primary:books",
                isDirectPath = false,
                title = "Dune Exact",
                author = "Frank Herbert",
                chapterCount = 10
            ),
            provenance = MediaProvenance.MANUAL_IMPORT,
            allowIntentionalDuplicate = true
        )
        assertFalse(exactRetry.createdNewRow)
        assertTrue(exactRetry.exactUriAlreadyExisted)
        assertEquals(first.bookId, exactRetry.bookId)
        assertEquals(4, db.bookDao().getBookById(first.bookId)!!.currentChapterIndex)

        // "Add anyway" with a distinct picker URI keeps both rows without collapsing.
        val intentional = coordinator.claimAndUpsertBook(
            candidate = BookEntity(
                fileKey = pickerUri,
                folderKey = "picker",
                isDirectPath = false,
                title = "Dune Copy",
                author = "Frank Herbert",
                chapterCount = 10
            ),
            provenance = MediaProvenance.MANUAL_IMPORT,
            allowIntentionalDuplicate = true
        )
        assertTrue(intentional.createdNewRow)
        assertNotEquals(first.bookId, intentional.bookId)
        assertTrue(intentional.book.isIntentionalDuplicate)
        assertEquals(2, db.bookDao().getAllBooksOnce().size)
    }

    @Test
    fun `claimAndUpsertAudiobook unifies single-file and folder aliases, enforces concurrent uniqueness, and keeps opaque URIs distinct`() = runTest {
        val db = openInMemoryDb()
        val coordinator = MediaIdentityCoordinator(db)

        val directM4b = "/storage/emulated/0/Audiobooks/Series/Vol 1.m4b"
        val safM4b = "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FSeries%2FVol%201.m4b"
        val mediaStoreUri = "content://media/external/audio/media/500"

        // Concurrent claims for the same physical file yield a single row.
        val results = listOf(
            async {
                coordinator.claimAndUpsertAudiobook(
                    candidate = AudiobookEntity(fileUri = directM4b, isDirectPath = true, title = "Vol 1", author = "Author"),
                    provenance = MediaProvenance.AUTO_SCAN
                )
            },
            async {
                coordinator.claimAndUpsertAudiobook(
                    candidate = AudiobookEntity(fileUri = safM4b, isDirectPath = false, title = "Vol 1", author = "Author"),
                    provenance = MediaProvenance.MANUAL_FILE
                )
            },
            async {
                coordinator.claimAndUpsertAudiobook(
                    candidate = AudiobookEntity(fileUri = mediaStoreUri, isDirectPath = false, title = "Vol 1", author = "Author"),
                    resolvedCanonicalFileKey = "primary:audiobooks/series/vol 1.m4b",
                    provenance = MediaProvenance.AUTO_SCAN
                )
            }
        ).awaitAll()

        val uniqueIds = results.map { it.audiobookId }.toSet()
        assertEquals(1, uniqueIds.size)
        val mergedId = uniqueIds.first()
        // Manual provenance must never be downgraded to AUTO_SCAN.
        assertEquals(MediaProvenance.MANUAL_FILE.name, db.audiobookDao().getAudiobookById(mergedId)!!.provenance)
        // All 3 route aliases recorded against the single canonical row.
        assertEquals(
            3,
            db.mediaAliasDao().findForTarget(MediaAliasType.AUDIO_FILE.name, mergedId).size
        )

        // Grouped MP3 folder identity unifies direct + SAF tree folder routes.
        val folderDirect = coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(
                fileUri = "folder:///storage/emulated/0/Audiobooks/Mp3Book",
                isDirectPath = true,
                isFolderAudiobook = true,
                folderUri = "/storage/emulated/0/Audiobooks/Mp3Book",
                title = "Mp3Book",
                author = "Author"
            ),
            provenance = MediaProvenance.MANUAL_FOLDER
        )
        val folderSaf = coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(
                fileUri = "folder://content://com.android.externalstorage.documents/tree/primary%3AAudiobooks%2FMp3Book",
                isDirectPath = false,
                isFolderAudiobook = true,
                folderUri = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks%2FMp3Book",
                title = "Mp3Book",
                author = "Author"
            ),
            provenance = MediaProvenance.AUTO_SCAN
        )
        assertEquals(folderDirect.audiobookId, folderSaf.audiobookId)
        assertEquals(
            MediaProvenance.MANUAL_FOLDER.name,
            db.audiobookDao().getAudiobookById(folderDirect.audiobookId)!!.provenance
        )

        // Opaque URIs with null canonical key stay distinct.
        val opaque1 = coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(fileUri = "content://media/external/audio/media/901", isDirectPath = false, title = "Same", author = "Author"),
            provenance = MediaProvenance.AUTO_SCAN
        )
        val opaque2 = coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(fileUri = "content://media/external/audio/media/902", isDirectPath = false, title = "Same", author = "Author"),
            provenance = MediaProvenance.AUTO_SCAN
        )
        assertNotEquals(opaque1.audiobookId, opaque2.audiobookId)
    }

    @Test
    fun `explicit unlink always wins and foreign hints stay separate from sourceEpubKey`() = runTest {
        val db = openInMemoryDb()
        val coordinator = MediaIdentityCoordinator(db)

        val uri = "/storage/emulated/0/Audiobooks/Linked.m4b"
        val created = coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(
                fileUri = uri,
                isDirectPath = true,
                title = "Linked",
                author = "Author",
                sourceEpubKey = null,
                epubLinkState = EpubLinkState.FOREIGN_HINT_ONLY.name,
                foreignSourceEpubHint = "/other/device/Books/Linked.epub"
            ),
            provenance = MediaProvenance.MANUAL_FILE
        )
        val initial = db.audiobookDao().getAudiobookById(created.audiobookId)!!
        assertNull(initial.sourceEpubKey)
        assertEquals(EpubLinkState.FOREIGN_HINT_ONLY.name, initial.epubLinkState)
        assertEquals("/other/device/Books/Linked.epub", initial.foreignSourceEpubHint)

        // User explicitly unlinks.
        coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(
                fileUri = uri,
                isDirectPath = true,
                title = "Linked",
                author = "Author",
                sourceEpubKey = null,
                epubLinkState = EpubLinkState.EXPLICIT_UNLINKED.name
            ),
            provenance = MediaProvenance.MANUAL_FILE,
            explicitLinkOverride = true
        )

        // Later rescan finds a local EPUB key in sync_map.json; EXPLICIT_UNLINKED must STILL win!
        coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(
                fileUri = uri,
                isDirectPath = true,
                title = "Linked",
                author = "Author",
                sourceEpubKey = "/storage/emulated/0/Books/Linked.epub",
                sourceEpubIsDirect = true,
                epubLinkState = EpubLinkState.LINKED_LOCAL.name
            ),
            provenance = MediaProvenance.AUTO_SCAN,
            explicitLinkOverride = false
        )
        val afterRescan = db.audiobookDao().getAudiobookById(created.audiobookId)!!
        assertNull(afterRescan.sourceEpubKey)
        assertEquals(EpubLinkState.EXPLICIT_UNLINKED.name, afterRescan.epubLinkState)
    }

    @Test
    fun `reconcileProvenAutoAudioDuplicates soft-hides only conflict-free AUTO_SCAN duplicates`() = runTest {
        val db = openInMemoryDb()
        val coordinator = MediaIdentityCoordinator(db)
        val key = "primary:audiobooks/dup.m4b"

        // Insert two provably AUTO_SCAN, identical-source, zero-progress rows.
        val firstId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "/storage/emulated/0/Audiobooks/Dup.m4b",
                isDirectPath = true,
                title = "Dup",
                author = "Author",
                canonicalFileKey = key,
                provenance = MediaProvenance.AUTO_SCAN.name
            )
        )
        val secondId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FDup.m4b",
                isDirectPath = false,
                title = "Dup",
                author = "Author",
                canonicalFileKey = key,
                provenance = MediaProvenance.AUTO_SCAN.name
            )
        )

        // Insert a third row with playback progress — it must remain visible (and even become representative).
        val playedId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "content://media/external/audio/media/777",
                isDirectPath = false,
                title = "Dup",
                author = "Author",
                canonicalFileKey = key,
                provenance = MediaProvenance.AUTO_SCAN.name,
                lastPositionMs = 15_000L
            )
        )

        // Insert a LEGACY_UNKNOWN zero-progress row for a different file pair — must NOT be soft-hidden.
        val legacyKey = "primary:audiobooks/legacy.m4b"
        db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "/storage/emulated/0/Audiobooks/Legacy.m4b",
                isDirectPath = true,
                title = "Legacy",
                author = "Author",
                canonicalFileKey = legacyKey,
                provenance = MediaProvenance.LEGACY_UNKNOWN.name
            )
        )
        db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FLegacy.m4b",
                isDirectPath = false,
                title = "Legacy",
                author = "Author",
                canonicalFileKey = legacyKey,
                provenance = MediaProvenance.LEGACY_UNKNOWN.name
            )
        )

        val hiddenCount = coordinator.reconcileProvenAutoAudioDuplicates()
        assertEquals(2, hiddenCount)

        val playedRow = db.audiobookDao().getAudiobookById(playedId)!!
        assertFalse(playedRow.isAliasHidden)
        assertTrue(db.audiobookDao().getAudiobookById(firstId)!!.isAliasHidden)
        assertEquals(playedId, db.audiobookDao().getAudiobookById(firstId)!!.aliasOfId)
        assertTrue(db.audiobookDao().getAudiobookById(secondId)!!.isAliasHidden)
        assertEquals(playedId, db.audiobookDao().getAudiobookById(secondId)!!.aliasOfId)

        // Visible library shows 1 played Dup + 2 untouched Legacy rows = 3 total.
        val visible = db.audiobookDao().observeAllAudiobooks().first()
        assertEquals(3, visible.size)
        // Nothing deleted from the table.
        assertEquals(5, db.audiobookDao().getAllAudiobooksOnce().size)
    }

    @Test
    fun `uri_grants retains shared ownership rows without revoking unrelated scopes`() = runTest {
        val db = openInMemoryDb()
        val uri = "content://com.android.externalstorage.documents/tree/primary%3ALibrary"
        db.uriGrantDao().insertGrantIgnore(
            com.example.data.db.UriGrantEntity(uri, GrantOwnerType.FOLDER_SCOPE.name, "EPUB_WATCH:$uri")
        )
        db.uriGrantDao().insertGrantIgnore(
            com.example.data.db.UriGrantEntity(uri, GrantOwnerType.FOLDER_SCOPE.name, "AUDIO_WATCH:$uri")
        )
        db.uriGrantDao().insertGrantIgnore(
            com.example.data.db.UriGrantEntity(uri, GrantOwnerType.EXPORT_DEST.name, uri)
        )
        assertEquals(3, db.uriGrantDao().countOwnersForUri(uri))

        db.uriGrantDao().removeGrant(uri, GrantOwnerType.FOLDER_SCOPE.name, "EPUB_WATCH:$uri")
        assertEquals(2, db.uriGrantDao().countOwnersForUri(uri))
    }

    @Test
    fun `v16 to v17 migration and backfill keep case-sensitive unverified paths and percent-plus filenames distinct`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "lexi_v16_case_pct_plus_test.db"
        activeDbName = dbName
        createV16Database(context, dbName)

        // Seed additional v16 edge-case rows before opening v17:
        // - Case-sensitive unverified custom volume books & audio folders differing only by case.
        // - Filenames with literal '+' and '%' vs space.
        val dbFile = context.getDatabasePath(dbName)
        val raw = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            // Two case-sensitive books on /mnt/CustomVol
            raw.execSQL(
                """
                INSERT INTO books (id, fileKey, folderKey, parentFolderName, isDirectPath, title, author, language,
                    coverPath, chapterCount, fileSizeBytes, lastModified, addedAt, lastOpenedAt,
                    currentChapterIndex, currentSentenceIndex, scrollOffset, pagedRatio, progressPercent,
                    shelfId, isHidden, isFinished)
                VALUES (101, '/mnt/CustomVol/Books/Read.epub', '/mnt/CustomVol/Books', 'Books', 1,
                    'Read Upper', 'Auth', 'en', NULL, 5, 1000, 10, 100, 500, 1, 2, 10, 0.2, 0.2, 0, 0, 0)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO books (id, fileKey, folderKey, parentFolderName, isDirectPath, title, author, language,
                    coverPath, chapterCount, fileSizeBytes, lastModified, addedAt, lastOpenedAt,
                    currentChapterIndex, currentSentenceIndex, scrollOffset, pagedRatio, progressPercent,
                    shelfId, isHidden, isFinished)
                VALUES (102, '/mnt/CustomVol/Books/read.epub', '/mnt/CustomVol/Books', 'Books', 1,
                    'Read Lower', 'Auth', 'en', NULL, 5, 1000, 10, 101, 600, 2, 3, 20, 0.4, 0.4, 0, 0, 0)
                """.trimIndent()
            )
            // Filenames with literal '+' and '%' vs space
            raw.execSQL(
                """
                INSERT INTO books (id, fileKey, folderKey, parentFolderName, isDirectPath, title, author, language,
                    coverPath, chapterCount, fileSizeBytes, lastModified, addedAt, lastOpenedAt,
                    currentChapterIndex, currentSentenceIndex, scrollOffset, pagedRatio, progressPercent,
                    shelfId, isHidden, isFinished)
                VALUES (103, '/storage/emulated/0/Books/A+B 100%.epub', '/storage/emulated/0/Books', 'Books', 1,
                    'A+B', 'Auth', 'en', NULL, 5, 1000, 10, 102, 700, 3, 1, 30, 0.5, 0.5, 0, 0, 0)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO books (id, fileKey, folderKey, parentFolderName, isDirectPath, title, author, language,
                    coverPath, chapterCount, fileSizeBytes, lastModified, addedAt, lastOpenedAt,
                    currentChapterIndex, currentSentenceIndex, scrollOffset, pagedRatio, progressPercent,
                    shelfId, isHidden, isFinished)
                VALUES (104, '/storage/emulated/0/Books/A B 100%.epub', '/storage/emulated/0/Books', 'Books', 1,
                    'A B', 'Auth', 'en', NULL, 5, 1000, 10, 103, 0, 0, 0, 0, -1.0, 0.0, 0, 0, 0)
                """.trimIndent()
            )

            // Case-sensitive unverified audio folder & +% audio files
            raw.execSQL(
                """
                INSERT INTO audiobooks (id, fileUri, isDirectPath, title, author, narrator, year, genre,
                    coverPath, durationMs, chapterCount, chaptersJson, sourceEpubKey, sourceEpubIsDirect,
                    syncJsonPath, isFolderAudiobook, folderUri, chapterFilesJson, chapterOffset, isFinished,
                    lastPositionMs, lastPlayedAt, addedAt)
                VALUES (201, 'folder:///mnt/CustomVol/Audio/BookA', 1, 'BookA', 'Auth', 'N', '', 'Audiobook',
                    NULL, 50000, 2, '[]', NULL, 0, NULL, 1, '/mnt/CustomVol/Audio/BookA', '[]', 0, 0, 5000, 100, 100)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO audiobooks (id, fileUri, isDirectPath, title, author, narrator, year, genre,
                    coverPath, durationMs, chapterCount, chaptersJson, sourceEpubKey, sourceEpubIsDirect,
                    syncJsonPath, isFolderAudiobook, folderUri, chapterFilesJson, chapterOffset, isFinished,
                    lastPositionMs, lastPlayedAt, addedAt)
                VALUES (202, 'folder:///mnt/CustomVol/Audio/booka', 1, 'booka', 'Auth', 'N', '', 'Audiobook',
                    NULL, 50000, 2, '[]', NULL, 0, NULL, 1, '/mnt/CustomVol/Audio/booka', '[]', 0, 0, 9000, 100, 101)
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO audiobooks (id, fileUri, isDirectPath, title, author, narrator, year, genre,
                    coverPath, durationMs, chapterCount, chaptersJson, sourceEpubKey, sourceEpubIsDirect,
                    syncJsonPath, isFolderAudiobook, folderUri, chapterFilesJson, chapterOffset, isFinished,
                    lastPositionMs, lastPlayedAt, addedAt)
                VALUES (203, '/storage/emulated/0/Audiobooks/100%+Bonus.m4b', 1, '100%+Bonus', 'Auth', 'N', '', 'Audiobook',
                    NULL, 60000, 3, '[]', NULL, 0, NULL, 0, '/storage/emulated/0/Audiobooks', '[]', 0, 0, 12000, 100, 102)
                """.trimIndent()
            )
        } finally {
            raw.close()
        }

        val db = Room.databaseBuilder(context, LexiDatabase::class.java, dbName)
            .addMigrations(LexiDatabase.MIGRATION_16_17)
            .allowMainThreadQueries()
            .build()
        activeDb = db

        val coordinator = MediaIdentityCoordinator(db)
        coordinator.runPostOpenBackfill(preferencesRepository = null)
        // Idempotent second pass
        val second = coordinator.runPostOpenBackfill(preferencesRepository = null)
        assertEquals(0, second.booksBackfilled)
        assertEquals(0, second.audiobooksBackfilled)

        val bookUpper = db.bookDao().getBookById(101L)!!
        val bookLower = db.bookDao().getBookById(102L)!!
        assertEquals("CustomVol:Books/Read.epub", bookUpper.canonicalFileKey)
        assertEquals("CustomVol:Books/read.epub", bookLower.canonicalFileKey)
        assertNotEquals(bookUpper.canonicalFileKey, bookLower.canonicalFileKey)
        assertEquals(1, bookUpper.currentChapterIndex)
        assertEquals(2, bookLower.currentChapterIndex)

        val bookPlus = db.bookDao().getBookById(103L)!!
        val bookSpace = db.bookDao().getBookById(104L)!!
        assertEquals("primary:books/a+b 100%.epub", bookPlus.canonicalFileKey)
        assertEquals("primary:books/a b 100%.epub", bookSpace.canonicalFileKey)
        assertNotEquals(bookPlus.canonicalFileKey, bookSpace.canonicalFileKey)

        // SAF alias using %2B and %25 merges onto 103 (not 104!), preserving ID & progress.
        val safPlusClaim = coordinator.claimAndUpsertBook(
            candidate = BookEntity(
                fileKey = "content://com.android.externalstorage.documents/document/primary%3ABooks%2FA%2BB%20100%25.epub",
                folderKey = "primary:books",
                isDirectPath = false,
                title = "A+B SAF",
                author = "Auth",
                chapterCount = 5
            ),
            provenance = MediaProvenance.AUTO_SCAN
        )
        assertEquals(103L, safPlusClaim.bookId)
        assertFalse(safPlusClaim.createdNewRow)
        assertTrue(safPlusClaim.matchedByCanonicalAlias)
        assertEquals(3, db.bookDao().getBookById(103L)!!.currentChapterIndex)
        assertEquals(0, db.bookDao().getBookById(104L)!!.currentChapterIndex)

        // Case-sensitive SAF claim for lower 'booka' merges ONLY with 202 (never 201).
        val safLowerAudio = coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(
                fileUri = "folder://content://com.android.externalstorage.documents/tree/CustomVol%3AAudio%2Fbooka",
                isDirectPath = false,
                isFolderAudiobook = true,
                folderUri = "content://com.android.externalstorage.documents/tree/CustomVol%3AAudio%2Fbooka",
                title = "booka",
                author = "Auth"
            ),
            provenance = MediaProvenance.AUTO_SCAN
        )
        assertEquals(202L, safLowerAudio.audiobookId)
        assertEquals(9000L, db.audiobookDao().getAudiobookById(202L)!!.lastPositionMs)
        assertEquals(5000L, db.audiobookDao().getAudiobookById(201L)!!.lastPositionMs)

        // +% audio SAF URI claim merges cleanly onto 203.
        val safPctPlusAudio = coordinator.claimAndUpsertAudiobook(
            candidate = AudiobookEntity(
                fileUri = "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2F100%25%2BBonus.m4b",
                isDirectPath = false,
                title = "100%+Bonus",
                author = "Auth"
            ),
            provenance = MediaProvenance.AUTO_SCAN
        )
        assertEquals(203L, safPctPlusAudio.audiobookId)
        assertEquals(12000L, db.audiobookDao().getAudiobookById(203L)!!.lastPositionMs)
    }

    @Test
    fun `v16 to v17 migration handles overlapping folders and retains shared uri_grants across scope removal`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "lexi_v16_overlap_grants_test.db"
        activeDbName = dbName
        createV16Database(context, dbName)

        val sharedRootSaf = "content://com.android.externalstorage.documents/tree/primary%3ALibrary"
        val nestedChildSaf = "content://com.android.externalstorage.documents/tree/primary%3ALibrary%2FSciFi"
        val siblingPrefixDirect = "/storage/emulated/0/LibraryMusic"
        val dbFile = context.getDatabasePath(dbName)
        val raw = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            raw.execSQL(
                "INSERT INTO watched_folders VALUES (?, 'Library Root', 0, 1100, 2100, 4)",
                arrayOf(sharedRootSaf)
            )
            raw.execSQL(
                "INSERT INTO watched_folders VALUES (?, 'SciFi Child', 0, 1101, 2101, 2)",
                arrayOf(nestedChildSaf)
            )
            raw.execSQL(
                "INSERT INTO watched_folders VALUES (?, 'LibraryMusic', 1, 1102, 2102, 1)",
                arrayOf(siblingPrefixDirect)
            )
        } finally {
            raw.close()
        }

        val db = Room.databaseBuilder(context, LexiDatabase::class.java, dbName)
            .addMigrations(LexiDatabase.MIGRATION_16_17)
            .allowMainThreadQueries()
            .build()
        activeDb = db

        // Simulate shared export destination & book/audiobook row grants referencing the exact sharedRootSaf.
        db.folderScopeDao().insertScopeIgnore(
            com.example.data.db.FolderScopeEntity(
                canonicalFolderKey = null,
                rawUriOrPath = sharedRootSaf,
                scope = FolderScopeType.AUDIO_EXPORT.name,
                displayName = "Library Export",
                isDirectPath = false,
                addedAt = 1200L,
                provenance = "SAVED_EXPORT"
            )
        )
        db.uriGrantDao().insertGrantIgnore(
            com.example.data.db.UriGrantEntity(sharedRootSaf, GrantOwnerType.AUDIOBOOK_ROW.name, "22")
        )

        val coordinator = MediaIdentityCoordinator(db)
        coordinator.runPostOpenBackfill(preferencesRepository = null)
        // Idempotent second run
        val second = coordinator.runPostOpenBackfill(preferencesRepository = null)
        assertEquals(0, second.folderScopesBackfilled)

        val epubScopes = db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.EPUB_WATCH.name)
        val audioScopes = db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_WATCH.name)
        val exportScopes = db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_EXPORT.name)

        // All overlapping parent, child, and sibling-prefix scopes survive with provable canonical keys.
        assertTrue(epubScopes.any { it.rawUriOrPath == sharedRootSaf && it.canonicalFolderKey == "primary:library" })
        assertTrue(epubScopes.any { it.rawUriOrPath == nestedChildSaf && it.canonicalFolderKey == "primary:library/scifi" })
        assertTrue(epubScopes.any { it.rawUriOrPath == siblingPrefixDirect && it.canonicalFolderKey == "primary:librarymusic" })
        assertTrue(audioScopes.any { it.rawUriOrPath == sharedRootSaf && it.canonicalFolderKey == "primary:library" })
        assertTrue(exportScopes.any { it.rawUriOrPath == sharedRootSaf && it.canonicalFolderKey == "primary:library" })

        // Shared grants for sharedRootSaf cover EPUB_WATCH, AUDIO_WATCH, EXPORT_DEST, and AUDIOBOOK_ROW.
        val ownersBefore = db.uriGrantDao().getOwnersForUri(sharedRootSaf).map { it.ownerType to it.ownerId }.toSet()
        assertTrue((GrantOwnerType.FOLDER_SCOPE.name to "EPUB_WATCH:$sharedRootSaf") in ownersBefore)
        assertTrue((GrantOwnerType.FOLDER_SCOPE.name to "AUDIO_WATCH:$sharedRootSaf") in ownersBefore)
        assertTrue((GrantOwnerType.EXPORT_DEST.name to sharedRootSaf) in ownersBefore)
        assertTrue((GrantOwnerType.AUDIOBOOK_ROW.name to "22") in ownersBefore)

        // Removing EPUB_WATCH scope and its grant keeps AUDIO_WATCH, EXPORT_DEST, AUDIOBOOK_ROW, and nested SciFi grants intact!
        db.folderScopeDao().deleteScope(FolderScopeType.EPUB_WATCH.name, sharedRootSaf)
        db.uriGrantDao().removeGrant(sharedRootSaf, GrantOwnerType.FOLDER_SCOPE.name, "EPUB_WATCH:$sharedRootSaf")

        assertTrue(db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_WATCH.name).any { it.rawUriOrPath == sharedRootSaf })
        assertTrue(db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_EXPORT.name).any { it.rawUriOrPath == sharedRootSaf })
        assertEquals(3, db.uriGrantDao().countOwnersForUri(sharedRootSaf))
        assertEquals(2, db.uriGrantDao().countOwnersForUri(nestedChildSaf))
    }

    @Test
    fun `postOpenBackfill resolves provable mediastore volume scopes and preserves unprovable ones`() = runTest {
        val db = openInMemoryDb()
        db.folderScopeDao().insertScopeIgnore(
            com.example.data.db.FolderScopeEntity(
                canonicalFolderKey = null,
                rawUriOrPath = "mediastore://primary:Books",
                scope = FolderScopeType.EPUB_WATCH.name,
                displayName = "Books",
                isDirectPath = false,
                provenance = "AUTO_SCAN"
            )
        )
        db.folderScopeDao().insertScopeIgnore(
            com.example.data.db.FolderScopeEntity(
                canonicalFolderKey = null,
                rawUriOrPath = "mediastore://Device storage",
                scope = FolderScopeType.EPUB_WATCH.name,
                displayName = "Device storage",
                isDirectPath = false,
                provenance = "AUTO_SCAN"
            )
        )

        val coordinator = MediaIdentityCoordinator(db)
        val report = coordinator.runPostOpenBackfill(preferencesRepository = null)
        assertEquals(1, report.folderScopesBackfilled)

        val scopes = db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.EPUB_WATCH.name)
        assertEquals(
            "primary:books",
            scopes.first { it.rawUriOrPath == "mediastore://primary:Books" }.canonicalFolderKey
        )
        assertNull(
            scopes.first { it.rawUriOrPath == "mediastore://Device storage" }.canonicalFolderKey
        )
    }
}
