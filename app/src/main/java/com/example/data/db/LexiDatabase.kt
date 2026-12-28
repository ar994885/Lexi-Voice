package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class LexiTypeConverters {
    @TypeConverter
    fun fromPronunciationScope(scope: PronunciationScope): String = scope.name

    @TypeConverter
    fun toPronunciationScope(value: String): PronunciationScope =
        runCatching { PronunciationScope.valueOf(value) }.getOrDefault(PronunciationScope.GLOBAL)
}

@Database(
    entities = [
        WatchedFolderEntity::class,
        BookEntity::class,
        AudiobookEntity::class,
        PronunciationRuleEntity::class,
        BookmarkEntity::class,
        ShelfEntity::class,
        BookCharacterEntity::class,
        ChapterSpeakerScriptEntity::class,
        ReaderBookProfile::class,
        MediaAliasEntity::class,
        FolderScopeEntity::class,
        UriGrantEntity::class
    ],
    version = 17,
    exportSchema = false
)
@TypeConverters(LexiTypeConverters::class)
abstract class LexiDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun folderDao(): FolderDao
    abstract fun audiobookDao(): AudiobookDao
    abstract fun pronunciationRuleDao(): PronunciationRuleDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun shelfDao(): ShelfDao
    abstract fun characterVoiceDao(): CharacterVoiceDao
    abstract fun readerBookProfileDao(): ReaderBookProfileDao
    abstract fun mediaAliasDao(): MediaAliasDao
    abstract fun folderScopeDao(): FolderScopeDao
    abstract fun uriGrantDao(): UriGrantDao

    companion object {
        @Volatile
        private var INSTANCE: LexiDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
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
                        `lastPositionMs` INTEGER NOT NULL,
                        `lastPlayedAt` INTEGER NOT NULL,
                        `addedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_audiobooks_fileUri` ON `audiobooks` (`fileUri`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobooks_lastPlayedAt` ON `audiobooks` (`lastPlayedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobooks_addedAt` ON `audiobooks` (`addedAt`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `isFolderAudiobook` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `folderUri` TEXT")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `chapterFilesJson` TEXT NOT NULL DEFAULT '[]'")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pronunciation_rules` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `findText` TEXT NOT NULL,
                        `replaceWith` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `bookId` INTEGER,
                        `matchCase` INTEGER NOT NULL,
                        `wholeWordOnly` INTEGER NOT NULL,
                        `isEnabled` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pronunciation_rules_scope` ON `pronunciation_rules` (`scope`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pronunciation_rules_bookId` ON `pronunciation_rules` (`bookId`)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `books` ADD COLUMN `shelfId` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `isHidden` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `isFinished` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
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
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_bookId` ON `bookmarks` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_book_chap_sent` ON `bookmarks` (`bookId`, `chapterIndex`, `sentenceIndex`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shelves` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `books` ADD COLUMN `parentFolderName` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `applyToAudio` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `applyToReaderText` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `bookmarks` ADD COLUMN `startOffset` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `bookmarks` ADD COLUMN `endOffset` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `bookmarks` ADD COLUMN `noteImage` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `bookmarks` ADD COLUMN `highlightAll` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `kind` TEXT NOT NULL DEFAULT 'TTS'")
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `termScope` TEXT NOT NULL DEFAULT 'BOOK'")
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `sentenceIndex` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `startOffset` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `endOffset` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `chapterKey` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `pronunciation_rules` ADD COLUMN `occurrenceIndex` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * 10 -> 11: the cast and the per-chapter scripts. Two new tables, no existing table
         * touched, so an upgrade keeps every book, bookmark and rule where it was.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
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
                        `pitchOffset` REAL NOT NULL,
                        `rateOffset` REAL NOT NULL,
                        `isUserCustomized` INTEGER NOT NULL,
                        `firstSeenChapter` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_characters_bookId` ON `book_characters` (`bookId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_book_characters_bookId_canonicalName` ON `book_characters` (`bookId`, `canonicalName`)")
                db.execSQL(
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
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_chapter_speaker_scripts_bookId_chapterIndex` ON `chapter_speaker_scripts` (`bookId`, `chapterIndex`)")
            }
        }

        /**
         * 11 -> 12: the columns the first pass left out. Additive ALTERs with defaults, so
         * rows created by 10 -> 11 stay valid.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `book_characters` ADD COLUMN `localEnginePackage` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `book_characters` ADD COLUMN `localLocaleTag` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `book_characters` ADD COLUMN `confidence` REAL NOT NULL DEFAULT 1.0")
                db.execSQL("ALTER TABLE `book_characters` ADD COLUMN `mentionCount` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // -1f means "never read in Paged mode". Additive, no backfill: an existing
                // book keeps its scroll position and simply has no paged place to restore.
                db.execSQL("ALTER TABLE `books` ADD COLUMN `pagedRatio` REAL NOT NULL DEFAULT -1.0")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 0 means "this audiobook starts at the book's first chapter", which is what
                // every row written before this was. isFinished starts false rather than being
                // inferred from duration: guessing would badge books the user never finished.
                db.execSQL(
                    "ALTER TABLE `audiobooks` ADD COLUMN `chapterOffset` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `audiobooks` ADD COLUMN `isFinished` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // No replacement table and no backfill: existing bookmark rows, notes,
                // image bytes and offsets stay exactly as before, with the old fill.
                db.execSQL("ALTER TABLE `bookmarks` ADD COLUMN `highlightStyle` TEXT NOT NULL DEFAULT 'FILL'")
            }
        }

        val MIGRATION_15_16 = object : Migration(15,16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Add an independent table only. No existing book, audio, cast, rule or
                // bookmark table is rebuilt, and no historical reading time is invented.
                db.execSQL("""CREATE TABLE IF NOT EXISTS `reader_book_profiles` (
                    `bookId` INTEGER NOT NULL PRIMARY KEY, `favorite` INTEGER NOT NULL,
                    `rating` INTEGER NOT NULL, `category` TEXT NOT NULL,
                    `series` TEXT NOT NULL, `tags` TEXT NOT NULL, `readingMillis` INTEGER NOT NULL)""")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Non-destructive additive columns only. Every pre-existing row stays
                // provenance = 'LEGACY_UNKNOWN' and isAliasHidden = 0; nothing is deleted,
                // merged, or soft-hidden during migration.
                db.execSQL("ALTER TABLE `books` ADD COLUMN `canonicalFileKey` TEXT")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `canonicalFolderKey` TEXT")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `provenance` TEXT NOT NULL DEFAULT 'LEGACY_UNKNOWN'")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `isIntentionalDuplicate` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `isAliasHidden` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `aliasOfId` INTEGER")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `availabilityState` TEXT NOT NULL DEFAULT 'AVAILABLE'")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_books_canonicalFileKey` ON `books` (`canonicalFileKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_books_canonicalFolderKey` ON `books` (`canonicalFolderKey`)")

                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `canonicalFileKey` TEXT")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `canonicalFolderKey` TEXT")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `provenance` TEXT NOT NULL DEFAULT 'LEGACY_UNKNOWN'")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `epubLinkState` TEXT NOT NULL DEFAULT 'UNSET'")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `foreignSourceEpubHint` TEXT")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `isIntentionalDuplicate` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `isAliasHidden` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `aliasOfId` INTEGER")
                db.execSQL("ALTER TABLE `audiobooks` ADD COLUMN `availabilityState` TEXT NOT NULL DEFAULT 'AVAILABLE'")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobooks_canonicalFileKey` ON `audiobooks` (`canonicalFileKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobooks_canonicalFolderKey` ON `audiobooks` (`canonicalFolderKey`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `media_aliases` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `targetEntityId` INTEGER NOT NULL,
                        `canonicalKey` TEXT,
                        `rawUri` TEXT NOT NULL,
                        `routeType` TEXT NOT NULL,
                        `isDirectPath` INTEGER NOT NULL,
                        `isReadable` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_media_aliases_mediaType_rawUri` ON `media_aliases` (`mediaType`, `rawUri`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_aliases_mediaType_canonicalKey` ON `media_aliases` (`mediaType`, `canonicalKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_aliases_targetEntityId` ON `media_aliases` (`targetEntityId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `folder_scopes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `canonicalFolderKey` TEXT,
                        `rawUriOrPath` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `isDirectPath` INTEGER NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        `lastSyncedAt` INTEGER NOT NULL,
                        `cachedItemCount` INTEGER NOT NULL,
                        `provenance` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_folder_scopes_scope_rawUriOrPath` ON `folder_scopes` (`scope`, `rawUriOrPath`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_scopes_scope_canonicalFolderKey` ON `folder_scopes` (`scope`, `canonicalFolderKey`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `uri_grants` (
                        `treeOrDocUri` TEXT NOT NULL,
                        `ownerType` TEXT NOT NULL,
                        `ownerId` TEXT NOT NULL,
                        PRIMARY KEY(`treeOrDocUri`, `ownerType`, `ownerId`)
                    )
                    """.trimIndent()
                )

                // SQLite-only grandfathering: preserve every legacy watched_folders row in both
                // independent scopes so prior discovery permissions are never lost. DataStore
                // savedExportFolders are mirrored idempotently AFTER Room opens.
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `folder_scopes`
                        (`canonicalFolderKey`, `rawUriOrPath`, `scope`, `displayName`, `isDirectPath`, `addedAt`, `lastSyncedAt`, `cachedItemCount`, `provenance`)
                    SELECT NULL, `uriOrPath`, 'EPUB_WATCH', `displayName`, `isDirectPath`, `addedAt`, `lastSyncedAt`, `bookCount`, 'MIGRATED_LEGACY'
                    FROM `watched_folders`
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `folder_scopes`
                        (`canonicalFolderKey`, `rawUriOrPath`, `scope`, `displayName`, `isDirectPath`, `addedAt`, `lastSyncedAt`, `cachedItemCount`, `provenance`)
                    SELECT NULL, `uriOrPath`, 'AUDIO_WATCH', `displayName`, `isDirectPath`, `addedAt`, `lastSyncedAt`, 0, 'MIGRATED_LEGACY'
                    FROM `watched_folders`
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `uri_grants` (`treeOrDocUri`, `ownerType`, `ownerId`)
                    SELECT `uriOrPath`, 'FOLDER_SCOPE', 'EPUB_WATCH:' || `uriOrPath`
                    FROM `watched_folders`
                    WHERE `uriOrPath` LIKE 'content://%'
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `uri_grants` (`treeOrDocUri`, `ownerType`, `ownerId`)
                    SELECT `uriOrPath`, 'FOLDER_SCOPE', 'AUDIO_WATCH:' || `uriOrPath`
                    FROM `watched_folders`
                    WHERE `uriOrPath` LIKE 'content://%'
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `media_aliases`
                        (`mediaType`, `targetEntityId`, `canonicalKey`, `rawUri`, `routeType`, `isDirectPath`, `isReadable`, `lastSeenAt`)
                    SELECT 'EPUB', `id`, NULL, `fileKey`,
                        CASE
                            WHEN `isDirectPath` = 1 THEN 'DIRECT_PATH'
                            WHEN `fileKey` LIKE 'content://media/%/audio/%' THEN 'MEDIASTORE_AUDIO'
                            WHEN `fileKey` LIKE 'content://media/%/file%' THEN 'MEDIASTORE_FILES'
                            WHEN `fileKey` LIKE 'content://%/document/%' THEN 'SAF_DOC'
                            WHEN `fileKey` LIKE 'content://%/tree/%' THEN 'SAF_TREE'
                            ELSE 'UNKNOWN'
                        END,
                        `isDirectPath`, 1, CASE WHEN `lastOpenedAt` > 0 THEN `lastOpenedAt` ELSE `addedAt` END
                    FROM `books`
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `media_aliases`
                        (`mediaType`, `targetEntityId`, `canonicalKey`, `rawUri`, `routeType`, `isDirectPath`, `isReadable`, `lastSeenAt`)
                    SELECT
                        CASE WHEN `isFolderAudiobook` = 1 THEN 'AUDIO_FOLDER' ELSE 'AUDIO_FILE' END,
                        `id`, NULL, `fileUri`,
                        CASE
                            WHEN `isDirectPath` = 1 THEN 'DIRECT_PATH'
                            WHEN `fileUri` LIKE 'content://media/%/audio/%' THEN 'MEDIASTORE_AUDIO'
                            WHEN `fileUri` LIKE 'content://media/%/file%' THEN 'MEDIASTORE_FILES'
                            WHEN `fileUri` LIKE 'content://%/document/%' THEN 'SAF_DOC'
                            WHEN `fileUri` LIKE 'content://%/tree/%' THEN 'SAF_TREE'
                            ELSE 'UNKNOWN'
                        END,
                        `isDirectPath`, 1, CASE WHEN `lastPlayedAt` > 0 THEN `lastPlayedAt` ELSE `addedAt` END
                    FROM `audiobooks`
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `uri_grants` (`treeOrDocUri`, `ownerType`, `ownerId`)
                    SELECT `fileKey`, 'BOOK_ROW', CAST(`id` AS TEXT)
                    FROM `books`
                    WHERE `fileKey` LIKE 'content://%'
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `uri_grants` (`treeOrDocUri`, `ownerType`, `ownerId`)
                    SELECT CASE WHEN `isFolderAudiobook` = 1 AND `folderUri` IS NOT NULL THEN `folderUri` ELSE `fileUri` END,
                        'AUDIOBOOK_ROW', CAST(`id` AS TEXT)
                    FROM `audiobooks`
                    WHERE (`isFolderAudiobook` = 1 AND `folderUri` LIKE 'content://%') OR `fileUri` LIKE 'content://%'
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): LexiDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LexiDatabase::class.java,
                    "lexivoice_library.db"
                )
                    .addMigrations(
                        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                        MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9,
                        MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
                        MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
