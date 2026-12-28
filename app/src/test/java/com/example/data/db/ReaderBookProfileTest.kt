package com.example.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.BackupSyncRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderBookProfileTest {
    private val context:Context get()=ApplicationProvider.getApplicationContext()
    private fun sample()=BookEntity(fileKey="/local/novel.epub",folderKey="/local",isDirectPath=true,
        title="Story",author="Author",chapterCount=20,fileSizeBytes=12345,currentChapterIndex=4,currentSentenceIndex=8,progressPercent=.24f,pagedRatio=.7f)

    @Test fun profileSurvivesLegacyBookReplaceAndTimeUpdatesDoNotOverwriteRating()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LexiDatabase::class.java).allowMainThreadQueries().build()
        try {
            val id=db.bookDao().upsertBook(sample())
            val dao=db.readerBookProfileDao()
            dao.setFavorite(id,true)
            dao.setRating(id,4)
            dao.setOrganization(id," Fantasy ","Volume II","xianxia, Xianxia, cultivation")
            dao.recordReading(id,27_500)
            dao.recordReading(id,2_500)
            val old=db.bookDao().getBookById(id)!!
            db.bookDao().upsertBook(old.copy(shelfId=0L))
            val profile=dao.observe(id).first()!!
            assertEquals(30_000L,profile.readingMillis)
            assertEquals(4,profile.rating);assertTrue(profile.favorite)
            assertEquals("Fantasy",profile.category);assertEquals("xianxia, cultivation",profile.tags)
            assertEquals(listOf(id),dao.favoriteIds().first())
            dao.recordReading(id,999_999)
            dao.restoreProfile(profile.copy(readingMillis=40_000,rating=1),applyOrganization=false)
            assertEquals(90_000L,dao.observe(id).first()!!.readingMillis)
            assertEquals(4,dao.observe(id).first()!!.rating)
            dao.deleteProfiles(listOf(id))
            assertNull(dao.observe(id).first())
            assertEquals(4,db.bookDao().getBookById(id)!!.currentChapterIndex)
            dao.recordReading(999_999L,1000)
            assertNull(dao.observe(999_999L).first())
        }finally{db.close()}
        Unit
    }

    private fun downgradeV17ToV16(raw: androidx.sqlite.db.SupportSQLiteDatabase) {
        raw.execSQL("DROP TABLE IF EXISTS `media_aliases`")
        raw.execSQL("DROP TABLE IF EXISTS `folder_scopes`")
        raw.execSQL("DROP TABLE IF EXISTS `uri_grants`")
        raw.execSQL("DROP INDEX IF EXISTS `index_books_canonicalFileKey`")
        raw.execSQL("DROP INDEX IF EXISTS `index_books_canonicalFolderKey`")
        listOf(
            "canonicalFileKey",
            "canonicalFolderKey",
            "provenance",
            "isIntentionalDuplicate",
            "isAliasHidden",
            "aliasOfId",
            "availabilityState"
        ).forEach { col -> raw.execSQL("ALTER TABLE `books` DROP COLUMN `$col`") }
        raw.execSQL("DROP INDEX IF EXISTS `index_audiobooks_canonicalFileKey`")
        raw.execSQL("DROP INDEX IF EXISTS `index_audiobooks_canonicalFolderKey`")
        listOf(
            "canonicalFileKey",
            "canonicalFolderKey",
            "provenance",
            "epubLinkState",
            "foreignSourceEpubHint",
            "isIntentionalDuplicate",
            "isAliasHidden",
            "aliasOfId",
            "availabilityState"
        ).forEach { col -> raw.execSQL("ALTER TABLE `audiobooks` DROP COLUMN `$col`") }
    }

    @Test fun actualRoomMigrationFifteenToSixteenPreservesBookAndBookmark()=runBlocking {
        val name="reader-profile-migration.db"
        context.deleteDatabase(name)
        val seed=Room.databaseBuilder(context,LexiDatabase::class.java,name).allowMainThreadQueries().build()
        val id=seed.bookDao().upsertBook(sample())
        val markId=seed.bookmarkDao().insertBookmark(BookmarkEntity(bookId=id,chapterIndex=4,sentenceIndex=8,
            selectedText="Original selection",note="Keep note",colorHex="#AAFF00",type="HIGHLIGHT",highlightStyle="WAVY"))
        // Strip v17 additions and v16 table so the file matches the exact v15 shape.
        val raw=seed.openHelper.writableDatabase
        downgradeV17ToV16(raw)
        raw.execSQL("DROP TABLE reader_book_profiles")
        raw.version=15
        seed.close()
        val migrated=Room.databaseBuilder(context,LexiDatabase::class.java,name)
            .addMigrations(LexiDatabase.MIGRATION_15_16,LexiDatabase.MIGRATION_16_17).allowMainThreadQueries().build()
        try {
            assertEquals(4,migrated.bookDao().getBookById(id)!!.currentChapterIndex)
            assertEquals(8,migrated.bookDao().getBookById(id)!!.currentSentenceIndex)
            assertEquals(.7f,migrated.bookDao().getBookById(id)!!.pagedRatio,0f)
            val mark=migrated.bookmarkDao().getBookmarkById(markId)!!
            assertEquals("Keep note",mark.note);assertEquals("WAVY",mark.highlightStyle)
            assertNull(migrated.readerBookProfileDao().observe(id).first())
            migrated.readerBookProfileDao().recordReading(id,30000)
            assertEquals(30000L,migrated.readerBookProfileDao().observe(id).first()!!.readingMillis)
        }finally{migrated.close();context.deleteDatabase(name)}
        Unit
    }

    @Test fun actualRoomMigrationFourteenToSixteenPreservesOriginalReadingData()=runBlocking {
        val name="reader-profile-migration14.db"
        context.deleteDatabase(name)
        val seed=Room.databaseBuilder(context,LexiDatabase::class.java,name).allowMainThreadQueries().build()
        val id=seed.bookDao().upsertBook(sample())
        val mark=seed.bookmarkDao().insertBookmark(BookmarkEntity(bookId=id,chapterIndex=4,sentenceIndex=8,
            selectedText="Keep old highlight",note="Old note",colorHex="#FFFF00",type="HIGHLIGHT"))
        val raw=seed.openHelper.writableDatabase
        downgradeV17ToV16(raw)
        raw.execSQL("DROP TABLE reader_book_profiles")
        raw.execSQL("ALTER TABLE bookmarks DROP COLUMN highlightStyle")
        raw.version=14
        seed.close()
        val migrated=Room.databaseBuilder(context,LexiDatabase::class.java,name)
            .addMigrations(LexiDatabase.MIGRATION_14_15,LexiDatabase.MIGRATION_15_16,LexiDatabase.MIGRATION_16_17)
            .allowMainThreadQueries().build()
        try {
            val b=migrated.bookDao().getBookById(id)!!
            assertEquals(4,b.currentChapterIndex);assertEquals(8,b.currentSentenceIndex);assertEquals(.24f,b.progressPercent,0f)
            val note=migrated.bookmarkDao().getBookmarkById(mark)!!
            assertEquals("Old note",note.note);assertEquals("FILL",note.highlightStyle)
            assertNull(migrated.readerBookProfileDao().observe(id).first())
        }finally{migrated.close();context.deleteDatabase(name)}
        Unit
    }

    @Test fun explicitReaderBackupRestoresLocalStatsAndDoesNotDoubleCountOrChangeOldImport()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LexiDatabase::class.java).allowMainThreadQueries().build()
        try {
            val id=db.bookDao().upsertBook(sample())
            val dao=db.readerBookProfileDao()
            dao.recordReading(id,30_000)
            val repo=BackupSyncRepository(context,db,PreferencesRepository(context))
            val entry=JSONObject().put("book",JSONObject().put("fileKey",sample().fileKey)
                .put("title",sample().title).put("author",sample().author).put("size",sample().fileSizeBytes))
                .put("readingMillis",90_000L).put("favorite",true).put("rating",5)
                .put("category","Fantasy").put("series","V1").put("tags","mtl")
            val json=JSONObject().put("readerBookDetails",JSONArray().put(entry)).toString()
            repo.importFromJsonString(json)
            assertFalse(dao.observe(id).first()!!.favorite)
            assertEquals(30_000L,dao.observe(id).first()!!.readingMillis)
            repo.importFromJsonString(json,restoreReaderOptions=true)
            repo.importFromJsonString(json,restoreReaderOptions=true)
            assertEquals(90_000L,dao.observe(id).first()!!.readingMillis)
            assertTrue(dao.observe(id).first()!!.favorite)
            assertEquals(5,dao.observe(id).first()!!.rating)
            assertFalse(JSONObject(repo.exportToJsonString()).has("readerBookDetails"))
            val exported=JSONObject(repo.exportToJsonString(includeReaderOptions=true))
            assertEquals(1,exported.getJSONArray("readerBookDetails").length())
        }finally{db.close()}
        Unit
    }
}
