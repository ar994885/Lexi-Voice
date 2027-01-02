package com.example.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audiobook.FolderScopeType
import com.example.data.db.BookCharacterEntity
import com.example.data.db.BookEntity
import com.example.data.db.FolderScopeEntity
import com.example.data.db.LexiDatabase
import com.example.data.db.ShelfEntity
import com.example.data.prefs.AppColorTheme
import com.example.data.prefs.AppThemeMode
import com.example.data.prefs.AppUiDensity
import com.example.data.prefs.PreferencesRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AutoBackupRoundTripRobolectricTest {

    @Test
    fun fullPortableV3Backup_roundTripsAppPrefsShelvesExclusionsAndCharacterCasts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db1 = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries().build()
        val db2 = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val prefs1 = PreferencesRepository(context)
            prefs1.setAppThemeMode(AppThemeMode.DARK)
            prefs1.setAppColorTheme(AppColorTheme.MATERIAL_YOU)
            prefs1.setAppUiDensity(AppUiDensity.COMFORTABLE)

            val shelfId = db1.shelfDao().insertShelf(ShelfEntity(name = "Favorites"))
            val bookId = db1.bookDao().insertBookIgnore(
                BookEntity(
                    title = "Sample Novel",
                    author = "Author A",
                    fileKey = "content://books/sample.epub",
                    folderKey = "content://books",
                    isDirectPath = false,
                    fileSizeBytes = 12_345L,
                    chapterCount = 10,
                    shelfId = shelfId,
                    currentChapterIndex = 2,
                    progressPercent = 0.25f,
                    isFinished = true
                )
            )
            db1.folderScopeDao().insertScopeIgnore(
                FolderScopeEntity(
                    canonicalFolderKey = "music_dir",
                    rawUriOrPath = "content://tree/music",
                    scope = FolderScopeType.AUDIO_EXCLUDED.name,
                    displayName = "Music",
                    isDirectPath = false,
                    provenance = "USER"
                )
            )
            db1.characterVoiceDao().upsertCharacter(
                BookCharacterEntity(
                    bookId = bookId,
                    canonicalName = "Elena",
                    gender = "FEMALE",
                    localVoiceName = "voice_elena",
                    pitchOffset = 1.1f,
                    rateOffset = 0.95f,
                    isUserCustomized = true
                )
            )

            val repo1 = BackupSyncRepository(context, db1, prefs1)
            val jsonStr = repo1.exportToJsonString(includeFullPortableState = true)
            val root = JSONObject(jsonStr)
            assertEquals(3, root.getInt("version"))
            assertFalse(root.getJSONObject("backupManifest").getBoolean("includesMediaFiles"))
            assertFalse(root.getJSONObject("backupManifest").getBoolean("includesOsGrants"))
            assertFalse(root.getJSONObject("backupManifest").getBoolean("includesSecrets"))

            // Reset app prefs on target side to verify restore actually writes them back.
            prefs1.setAppThemeMode(AppThemeMode.LIGHT)
            prefs1.setAppColorTheme(AppColorTheme.CLASSIC_ORANGE)
            prefs1.setAppUiDensity(AppUiDensity.COMPACT)

            // Seed the matching EPUB identity into db2 (restore never fabricates missing books).
            val bookId2 = db2.bookDao().insertBookIgnore(
                BookEntity(
                    title = "Sample Novel",
                    author = "Author A",
                    fileKey = "content://books/sample.epub",
                    folderKey = "content://books",
                    isDirectPath = false,
                    fileSizeBytes = 12_345L,
                    chapterCount = 10
                )
            )

            val repo2 = BackupSyncRepository(context, db2, prefs1)
            val summary = repo2.importFromJsonString(jsonStr, restoreReaderOptions = true, strictBookIdentity = true)

            assertTrue(summary.restoredAppPreferences)
            assertEquals(1, summary.restoredShelves)
            assertEquals(1, summary.restoredAudioExclusions)
            assertEquals(1, summary.restoredCharacterVoices)
            assertEquals(1, summary.restoredReadingPositions)
            assertEquals(0, summary.unmatchedBookIdentities)

            assertEquals(AppThemeMode.DARK, prefs1.appThemeMode.first())
            assertEquals(AppColorTheme.MATERIAL_YOU, prefs1.appColorTheme.first())
            assertEquals(AppUiDensity.COMFORTABLE, prefs1.appUiDensity.first())

            val restoredBook = db2.bookDao().getAllBooksOnce().single()
            assertTrue(restoredBook.isFinished)
            assertTrue(restoredBook.shelfId > 0L)
            assertEquals("Favorites", db2.shelfDao().getAllShelvesOnce().single().name)
            assertEquals("Music", db2.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_EXCLUDED.name).single().displayName)
            val restoredChar = db2.characterVoiceDao().getCharactersForBook(bookId2).single()
            assertEquals("Elena", restoredChar.canonicalName)
            assertEquals("voice_elena", restoredChar.localVoiceName)
        } finally {
            db1.close()
            db2.close()
        }
    }

    @Test
    fun legacyV2Backup_stillImportsCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val prefs = PreferencesRepository(context)
            val repo = BackupSyncRepository(context, db, prefs)
            val v2Json = JSONObject()
                .put("version", 2)
                .put("exportedAt", 1_700_000_000_000L)
                .put("pronunciationRules", JSONArray().put(
                    JSONObject()
                        .put("findText", "Dao")
                        .put("replaceWith", "Dow")
                        .put("scope", "GLOBAL")
                ))
                .put("bookmarks", JSONArray())
                .toString()
            val summary = repo.importFromJsonString(v2Json, restoreReaderOptions = false)
            assertEquals(1, summary.addedRules)
            assertFalse(summary.restoredAppPreferences)
            assertEquals(0, summary.restoredShelves)
        } finally {
            db.close()
        }
    }
}
