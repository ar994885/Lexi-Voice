package com.example.data.repo

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audiobook.EpubLinkState
import com.example.audiobook.FolderScopeType
import com.example.audiobook.GrantOwnerType
import com.example.audiobook.MediaProvenance
import com.example.data.db.AudiobookEntity
import com.example.data.db.LexiDatabase
import com.example.data.db.UriGrantEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AudioFolderExclusionRepositoryTest {

    private var activeDb: LexiDatabase? = null
    private var activeDbName: String? = null
    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        activeDb?.close()
        activeDb = null
        activeDbName?.let { name ->
            ApplicationProvider.getApplicationContext<Context>().deleteDatabase(name)
        }
        activeDbName = null
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun createRepo(db: LexiDatabase): AudiobookRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return AudiobookRepository(
            context = context,
            audiobookDao = db.audiobookDao(),
            folderDao = db.folderDao(),
            identityCoordinator = MediaIdentityCoordinator(db),
            folderScopeDao = db.folderScopeDao(),
            uriGrantDao = db.uriGrantDao()
        )
    }

    private fun openInMemoryDb(): LexiDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { activeDb = it }
    }

    @Test
    fun `exclusions persist across DB reopen, deduplicate canonical aliases, and preserve shared grants`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "b4_exclusion_persistence.db"
        activeDbName = dbName
        context.deleteDatabase(dbName)

        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks%2FBlocked"
        val directPath = "/storage/emulated/0/Audiobooks/Blocked"

        val db1 = Room.databaseBuilder(context, LexiDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        activeDb = db1

        // Seed shared grant ownership from EPUB_WATCH and EXPORT_DEST on the same URI.
        db1.uriGrantDao().insertGrantIgnore(
            UriGrantEntity(safUri, GrantOwnerType.FOLDER_SCOPE.name, "EPUB_WATCH:$safUri")
        )
        db1.uriGrantDao().insertGrantIgnore(
            UriGrantEntity(safUri, GrantOwnerType.EXPORT_DEST.name, safUri)
        )

        val repo1 = createRepo(db1)
        val first = repo1.addAudioExclusion(safUri, "Blocked SAF", isDirectPath = false)
        assertFalse(first.alreadyExcluded)
        assertNotNull(first.scope)
        assertEquals("primary:audiobooks/blocked", first.scope?.canonicalFolderKey)
        assertEquals(3, db1.uriGrantDao().countOwnersForUri(safUri))

        // Re-adding the same canonical physical folder via direct path does not duplicate.
        val dup = repo1.addAudioExclusion(directPath, "Blocked Direct", isDirectPath = true)
        assertTrue(dup.alreadyExcluded)
        assertEquals(1, repo1.excludedAudioFolders.first().size)

        db1.close()
        activeDb = null

        // Reopen database (simulates cold restart).
        val db2 = Room.databaseBuilder(context, LexiDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        activeDb = db2
        val repo2 = createRepo(db2)
        val reloaded = repo2.excludedAudioFolders.first()
        assertEquals(1, reloaded.size)
        assertEquals(FolderScopeType.AUDIO_EXCLUDED.name, reloaded.first().scope)

        // Removing exclusion drops only AUDIO_EXCLUDED grant ownership; shared owners stay.
        repo2.removeAudioExclusion(safUri)
        assertTrue(repo2.excludedAudioFolders.first().isEmpty())
        val remainingOwners = db2.uriGrantDao().getOwnersForUri(safUri).map { it.ownerId }.toSet()
        assertEquals(setOf("EPUB_WATCH:$safUri", safUri), remainingOwners)
    }

    @Test
    fun `exclude KEEP_VISIBLE vs HIDE_FROM_LIBRARY preserves protected rows and restores only exclusion-hidden rows`() = runTest {
        val db = openInMemoryDb()
        val repo = createRepo(db)
        val folderPath = "/storage/emulated/0/Audiobooks/Blocked"
        val key = "primary:audiobooks/blocked/auto.m4b"

        val autoZeroId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "$folderPath/Auto.m4b",
                isDirectPath = true,
                title = "Auto",
                author = "Author",
                canonicalFileKey = key,
                canonicalFolderKey = "primary:audiobooks/blocked",
                provenance = MediaProvenance.AUTO_SCAN.name
            )
        )
        val dupAliasId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FBlocked%2FAuto.m4b",
                isDirectPath = false,
                title = "Auto Alias",
                author = "Author",
                canonicalFileKey = key,
                canonicalFolderKey = "primary:audiobooks/blocked",
                provenance = MediaProvenance.AUTO_SCAN.name,
                isAliasHidden = true,
                aliasOfId = autoZeroId
            )
        )
        val manualId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "$folderPath/Manual.m4b",
                isDirectPath = true,
                title = "Manual",
                author = "Author",
                canonicalFileKey = "primary:audiobooks/blocked/manual.m4b",
                canonicalFolderKey = "primary:audiobooks/blocked",
                provenance = MediaProvenance.MANUAL_FILE.name
            )
        )
        val linkedId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "$folderPath/Linked.m4b",
                isDirectPath = true,
                title = "Linked",
                author = "Author",
                canonicalFileKey = "primary:audiobooks/blocked/linked.m4b",
                canonicalFolderKey = "primary:audiobooks/blocked",
                provenance = MediaProvenance.AUTO_SCAN.name,
                sourceEpubKey = "/storage/emulated/0/Books/Linked.epub",
                epubLinkState = EpubLinkState.LINKED_LOCAL.name
            )
        )
        val playedId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "$folderPath/Played.m4b",
                isDirectPath = true,
                title = "Played",
                author = "Author",
                canonicalFileKey = "primary:audiobooks/blocked/played.m4b",
                canonicalFolderKey = "primary:audiobooks/blocked",
                provenance = MediaProvenance.AUTO_SCAN.name,
                lastPositionMs = 12_000L
            )
        )
        val legacyId = db.audiobookDao().insertAudiobookIgnore(
            AudiobookEntity(
                fileUri = "$folderPath/Legacy.m4b",
                isDirectPath = true,
                title = "Legacy",
                author = "Author",
                canonicalFileKey = "primary:audiobooks/blocked/legacy.m4b",
                canonicalFolderKey = "primary:audiobooks/blocked",
                provenance = MediaProvenance.LEGACY_UNKNOWN.name
            )
        )

        val preview = repo.previewAudioExclusion(folderPath)
        assertEquals(5, preview.totalMatching)
        assertEquals(1, preview.hideableAutoScanCount)
        assertEquals(4, preview.protectedCount)

        // Default KEEP_VISIBLE hides nothing.
        val keepRes = repo.addAudioExclusion(folderPath, "Blocked", isDirectPath = true)
        assertEquals(0, keepRes.hiddenCount)
        assertEquals(5, db.audiobookDao().observeAllAudiobooks().first().size)

        // HIDE_FROM_LIBRARY soft-hides only the unprotected AUTO_SCAN row; deletes zero rows.
        val hideRes = repo.addAudioExclusion(
            folderPath,
            "Blocked",
            isDirectPath = true,
            existingRowsAction = ExclusionExistingRowsAction.HIDE_FROM_LIBRARY
        )
        assertEquals(1, hideRes.hiddenCount)
        assertTrue(db.audiobookDao().getAudiobookById(autoZeroId)!!.isAliasHidden)
        assertFalse(db.audiobookDao().getAudiobookById(manualId)!!.isAliasHidden)
        assertFalse(db.audiobookDao().getAudiobookById(linkedId)!!.isAliasHidden)
        assertFalse(db.audiobookDao().getAudiobookById(playedId)!!.isAliasHidden)
        assertFalse(db.audiobookDao().getAudiobookById(legacyId)!!.isAliasHidden)
        assertEquals(6, db.audiobookDao().getAllAudiobooksOnce().size)

        // Removing exclusion restores the exclusion-hidden row, NOT the duplicate alias row.
        val restored = repo.removeAudioExclusion(folderPath)
        assertEquals(1, restored)
        assertFalse(db.audiobookDao().getAudiobookById(autoZeroId)!!.isAliasHidden)
        assertTrue(db.audiobookDao().getAudiobookById(dupAliasId)!!.isAliasHidden)
    }

    @Test
    fun `direct scan skips excluded nested folder, keeps sibling, and re-enabling restores without duplicates`() = runTest {
        val db = openInMemoryDb()
        val repo = createRepo(db)

        val root = createTempDir("b4_direct_scan_").also { tempDirs.add(it) }
        val excludedDir = File(root, "Blocked").apply { mkdirs() }
        val excludedNested = File(excludedDir, "Nested").apply { mkdirs() }
        val siblingDir = File(root, "Blockedology").apply { mkdirs() }
        File(excludedNested, "SkipMe.m4b").writeBytes(ByteArray(32))
        File(siblingDir, "KeepMe.m4b").writeBytes(ByteArray(32))

        repo.addAudioWatchFolder(
            rawUriOrPath = root.absolutePath,
            displayName = "Root",
            isDirectPath = true,
            scanAfter = false
        )
        repo.addAudioExclusion(excludedDir.absolutePath, "Blocked", isDirectPath = true)

        repo.scanFoldersForAudiobooks()
        val afterExcludedScan = db.audiobookDao().getAllAudiobooksOnce()
        assertEquals(1, afterExcludedScan.size)
        assertTrue(afterExcludedScan.first().fileUri.endsWith("KeepMe.m4b"))
        val keepId = afterExcludedScan.first().id

        // Remove exclusion and rescan: nested file is discovered once, KeepMe keeps original ID.
        repo.removeAudioExclusion(excludedDir.absolutePath)
        repo.scanFoldersForAudiobooks()
        val afterRestoreScan = db.audiobookDao().getAllAudiobooksOnce()
        assertEquals(2, afterRestoreScan.size)
        assertEquals(keepId, afterRestoreScan.first { it.fileUri.endsWith("KeepMe.m4b") }.id)
        assertTrue(afterRestoreScan.any { it.fileUri.endsWith("SkipMe.m4b") })

        // Repeated rescan yields zero duplicates.
        repo.scanFoldersForAudiobooks()
        assertEquals(2, db.audiobookDao().getAllAudiobooksOnce().size)
    }

    @Test
    fun `MediaStore and SAF auto scans ignore excluded nested folders while keeping sibling and other volume`() = runTest {
        val db = openInMemoryDb()
        val repo = createRepo(db)

        // Register fake MediaStore provider exposing primary excluded nested, primary sibling, and SD volume.
        Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java).create("media")
        // Register fake ExternalStorageProvider exposing SAF tree with Excluded/Nested and Allowed dirs.
        Robolectric.buildContentProvider(FakeExternalStorageProvider::class.java)
            .create("com.android.externalstorage.documents")

        repo.addAudioWatchFolder(
            rawUriOrPath = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks",
            displayName = "Audiobooks SAF",
            isDirectPath = false,
            scanAfter = false
        )
        repo.addAudioExclusion(
            rawUriOrPath = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks%2FMusic",
            displayName = "Music",
            isDirectPath = false
        )

        repo.scanFoldersForAudiobooks()
        val found = db.audiobookDao().getAllAudiobooksOnce()
        val foundKeys = found.mapNotNull { it.canonicalFileKey }.toSet()

        // Excluded nested paths on primary must be skipped by BOTH MediaStore and SAF.
        assertFalse(foundKeys.contains("primary:audiobooks/music/nested/blocked_ms.m4b"))
        assertFalse(foundKeys.contains("primary:audiobooks/music/nested/blocked_saf.m4b"))
        // Sibling ("musicology") and other volume ("0000-0000") must be discovered.
        assertTrue(foundKeys.contains("primary:audiobooks/musicology/sibling_ms.m4b"))
        assertTrue(foundKeys.contains("0000-0000:audiobooks/music/othervol_ms.m4b"))
        assertTrue(foundKeys.contains("primary:audiobooks/musicology/sibling_saf.m4b"))
    }

    @Test
    fun `manual import into excluded folder bypasses exclusion and survives rescan`() = runTest {
        val db = openInMemoryDb()
        val repo = createRepo(db)

        val root = createTempDir("b4_manual_bypass_").also { tempDirs.add(it) }
        val excludedDir = File(root, "Music").apply { mkdirs() }
        val mp3File = File(excludedDir, "Chapter01.mp3").apply { writeBytes(ByteArray(32)) }
        val mapFile = File(excludedDir, "sync_map.json")
        val mapJson = """
            {
              "bookTitle": "Manual In Excluded",
              "author": "Author",
              "chapters": [
                {
                  "chapterIndex": 0,
                  "title": "Ch 1",
                  "fileName": "Chapter01.mp3",
                  "fileUri": "${mp3File.absolutePath}",
                  "durationMs": 5000,
                  "isDirectPath": true,
                  "sentences": []
                }
              ]
            }
        """.trimIndent()
        mapFile.writeText(mapJson)

        repo.addAudioWatchFolder(
            rawUriOrPath = root.absolutePath,
            displayName = "Root",
            isDirectPath = true,
            scanAfter = false
        )
        repo.addAudioExclusion(excludedDir.absolutePath, "Music", isDirectPath = true)

        // Manual import with explicit no-EPUB bypasses exclusion completely.
        val result = repo.importFolderWithSyncMap(
            folderUri = excludedDir.absolutePath,
            isDirectPath = true,
            mapText = mapJson,
            mapLocation = mapFile.absolutePath,
            chosenEpubKey = "",
            chosenEpubIsDirect = false
        )
        assertTrue(result is AudiobookRepository.FolderImportResult.Imported)
        val importedId = (result as AudiobookRepository.FolderImportResult.Imported).audiobookId

        // Subsequent auto-scan must NOT delete or hide the manual row.
        repo.scanFoldersForAudiobooks()
        val row = db.audiobookDao().getAudiobookById(importedId)
        assertNotNull(row)
        assertFalse(row!!.isAliasHidden)
        assertEquals(MediaProvenance.MANUAL_FOLDER.name, row.provenance)
        assertEquals(EpubLinkState.EXPLICIT_UNLINKED.name, row.epubLinkState)
    }

    /** Minimal MediaStore provider for testing B4 filtering across primary + SD volumes. */
    class FakeMediaStoreProvider : ContentProvider() {
        override fun onCreate(): Boolean = true
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            val cols = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME
            )
            val cursor = MatrixCursor(cols)
            if (uri.toString().contains("/audio/")) {
                cursor.addRow(arrayOf(1L, "blocked_ms.m4b", 1024L, "Audiobooks/Music/Nested/", "external_primary"))
                cursor.addRow(arrayOf(2L, "sibling_ms.m4b", 1024L, "Audiobooks/Musicology/", "external_primary"))
                cursor.addRow(arrayOf(3L, "othervol_ms.m4b", 1024L, "Audiobooks/Music/", "0000-0000"))
            }
            return cursor
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    /** Minimal ExternalStorageProvider exposing Audiobooks/Music/Nested and Audiobooks/Musicology. */
    class FakeExternalStorageProvider : ContentProvider() {
        override fun onCreate(): Boolean = true
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val cursor = MatrixCursor(cols)
            val path = uri.toString()
            when {
                path.endsWith("/primary%3AAudiobooks/children") -> {
                    cursor.addRow(arrayOf("primary:Audiobooks/Music", "Music", DocumentsContract.Document.MIME_TYPE_DIR))
                    cursor.addRow(arrayOf("primary:Audiobooks/Musicology", "Musicology", DocumentsContract.Document.MIME_TYPE_DIR))
                }
                path.endsWith("/primary%3AAudiobooks%2FMusic/children") -> {
                    cursor.addRow(arrayOf("primary:Audiobooks/Music/Nested", "Nested", DocumentsContract.Document.MIME_TYPE_DIR))
                }
                path.endsWith("/primary%3AAudiobooks%2FMusic%2FNested/children") -> {
                    cursor.addRow(arrayOf("primary:Audiobooks/Music/Nested/blocked_saf.m4b", "blocked_saf.m4b", "audio/mp4"))
                }
                path.endsWith("/primary%3AAudiobooks%2FMusicology/children") -> {
                    cursor.addRow(arrayOf("primary:Audiobooks/Musicology/sibling_saf.m4b", "sibling_saf.m4b", "audio/mp4"))
                }
            }
            return cursor
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
