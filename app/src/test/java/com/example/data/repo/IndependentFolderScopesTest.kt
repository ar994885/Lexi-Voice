package com.example.data.repo

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audiobook.FolderScopeType
import com.example.audiobook.MediaProvenance
import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.LexiDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IndependentFolderScopesTest {

    private var activeDb: LexiDatabase? = null
    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        activeDb?.close()
        activeDb = null
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun openDb(): LexiDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { activeDb = it }
    }

    private fun createLibraryRepo(db: LexiDatabase): LibraryRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return LibraryRepository(
            context = context,
            bookDao = db.bookDao(),
            folderDao = db.folderDao(),
            identityCoordinator = MediaIdentityCoordinator(db),
            mediaAliasDao = db.mediaAliasDao(),
            folderScopeDao = db.folderScopeDao(),
            uriGrantDao = db.uriGrantDao()
        )
    }

    private fun createAudioRepo(db: LexiDatabase, libRepo: LibraryRepository): AudiobookRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return AudiobookRepository(
            context = context,
            audiobookDao = db.audiobookDao(),
            folderDao = db.folderDao(),
            libraryRepository = libRepo,
            identityCoordinator = MediaIdentityCoordinator(db),
            folderScopeDao = db.folderScopeDao(),
            uriGrantDao = db.uriGrantDao()
        )
    }

    @Test
    fun `manually imported EPUB retains its key progress and proven alternate routes after scope removal`() = runTest {
        val db = openDb()
        val libRepo = createLibraryRepo(db)
        val coordinator = MediaIdentityCoordinator(db)
        val parent = "content://com.android.externalstorage.documents/tree/primary%3AQA3"
        val child = "content://com.android.externalstorage.documents/tree/primary%3AQA3%2FExternal"
        val picker = "content://com.android.externalstorage.documents/document/primary%3AQA3%2FExternal%2FNew.epub"
        val parentRoute = "$parent/document/primary%3AQA3%2FExternal%2FNew.epub"
        val childRoute = "$child/document/primary%3AQA3%2FExternal%2FNew.epub"

        val entity = BookEntity(fileKey = picker, folderKey = "Imported", isDirectPath = false,
            title = "Verify8", author = "QA", chapterCount = 3)
        val imported = coordinator.claimAndUpsertBook(entity, provenance = MediaProvenance.MANUAL_IMPORT)
        val id = imported.bookId
        db.bookDao().updateReadingProgress(id, 0, 10, 100, .33f, 999L)
        coordinator.claimAndUpsertBook(entity.copy(fileKey = parentRoute, folderKey = parent),
            provenance = MediaProvenance.AUTO_SCAN)
        coordinator.claimAndUpsertBook(entity.copy(fileKey = childRoute, folderKey = child),
            provenance = MediaProvenance.AUTO_SCAN)
        libRepo.removeFolder(parent)
        libRepo.removeFolder(child)

        val retained = db.bookDao().getBookById(id)!!
        assertEquals(picker, retained.fileKey)
        assertEquals(MediaProvenance.MANUAL_IMPORT.name, retained.provenance)
        assertEquals(10, retained.currentSentenceIndex)
        assertEquals(.33f, retained.progressPercent, .001f)
        assertEquals(setOf(parentRoute, childRoute), libRepo.getAlternateEpubReadUris(picker).toSet())
        assertEquals(1, db.bookDao().getAllBooksOnce().size)

        // Exact reimport of a scanned row is also a manual claim, not a disposable scan.
        val exact = "content://com.android.externalstorage.documents/document/primary%3AQA3%2FAnother.epub"
        val scanned = coordinator.claimAndUpsertBook(entity.copy(fileKey = exact, folderKey = parent),
            provenance = MediaProvenance.AUTO_SCAN)
        coordinator.claimAndUpsertBook(entity.copy(fileKey = exact, folderKey = "Imported"),
            provenance = MediaProvenance.MANUAL_IMPORT)
        libRepo.removeFolder(parent)
        assertEquals(MediaProvenance.MANUAL_IMPORT.name, db.bookDao().getBookById(scanned.bookId)!!.provenance)
    }

    @Test
    fun `adding and removing shared SAF folder keeps EPUB_WATCH and AUDIO_WATCH completely independent`() = runTest {
        val db = openDb()
        val libRepo = createLibraryRepo(db)
        val audioRepo = createAudioRepo(db, libRepo)

        val sharedSafUri = "content://com.android.externalstorage.documents/tree/primary%3ASharedMedia"

        // 1. Adding EPUB folder creates ONLY EPUB_WATCH + its grant, never AUDIO_WATCH.
        libRepo.addSafFolderAndScan(Uri.parse(sharedSafUri))
        assertEquals(1, libRepo.epubFolderScopes.first().size)
        assertEquals(0, audioRepo.audioWatchFolders.first().size)
        assertEquals(
            setOf("EPUB_WATCH:$sharedSafUri"),
            db.uriGrantDao().getOwnersForUri(sharedSafUri).map { it.ownerId }.toSet()
        )

        // 2. Adding the same folder in Audio folders adds AUDIO_WATCH + second independent grant owner.
        audioRepo.addAudioWatchFolder(
            rawUriOrPath = sharedSafUri,
            displayName = "SharedMedia",
            isDirectPath = false,
            scanAfter = false
        )
        assertEquals(1, libRepo.epubFolderScopes.first().size)
        assertEquals(1, audioRepo.audioWatchFolders.first().size)
        assertEquals(
            setOf("EPUB_WATCH:$sharedSafUri", "AUDIO_WATCH:$sharedSafUri"),
            db.uriGrantDao().getOwnersForUri(sharedSafUri).map { it.ownerId }.toSet()
        )

        // Seed auto-scanned EPUB, manual EPUB, and auto-scanned audiobook inside the shared folder.
        db.bookDao().upsertBook(
            BookEntity(
                fileKey = "$sharedSafUri/auto.epub",
                folderKey = sharedSafUri,
                isDirectPath = false,
                title = "Auto Book",
                author = "A",
                canonicalFileKey = "primary:sharedmedia/auto.epub",
                canonicalFolderKey = "primary:sharedmedia",
                provenance = MediaProvenance.AUTO_SCAN.name
            )
        )
        db.bookDao().upsertBook(
            BookEntity(
                fileKey = "$sharedSafUri/manual.epub",
                folderKey = sharedSafUri,
                isDirectPath = false,
                title = "Manual Book",
                author = "A",
                canonicalFileKey = "primary:sharedmedia/manual.epub",
                canonicalFolderKey = "primary:sharedmedia",
                provenance = MediaProvenance.MANUAL_IMPORT.name
            )
        )
        db.audiobookDao().upsertAudiobook(
            AudiobookEntity(
                title = "Shared Audio",
                author = "B",
                fileUri = "folder://$sharedSafUri/book1",
                durationMs = 120_000L,
                isDirectPath = false,
                isFolderAudiobook = true,
                folderUri = "$sharedSafUri/book1",
                canonicalFolderKey = "primary:sharedmedia/book1",
                provenance = MediaProvenance.AUTO_SCAN.name
            )
        )

        // 3. Removing Book folders entry removes only EPUB_WATCH + auto-scanned EPUB; keeps manual EPUB,
        //    AUDIO_WATCH, audiobook, and AUDIO_WATCH grant owner.
        libRepo.removeFolder(sharedSafUri)
        assertEquals(0, libRepo.epubFolderScopes.first().size)
        assertEquals(1, audioRepo.audioWatchFolders.first().size)
        val remainingBooks = db.bookDao().getAllBooksOnce()
        assertEquals(1, remainingBooks.size)
        assertEquals("Manual Book", remainingBooks.single().title)
        assertEquals(1, db.audiobookDao().getAllAudiobooksOnce().size)
        assertEquals(
            setOf("AUDIO_WATCH:$sharedSafUri"),
            db.uriGrantDao().getOwnersForUri(sharedSafUri).map { it.ownerId }.toSet()
        )

        // 4. Re-add EPUB_WATCH, then remove AUDIO_WATCH -> EPUB_WATCH and its grant remain intact.
        libRepo.addSafFolderAndScan(Uri.parse(sharedSafUri))
        assertEquals(1, libRepo.epubFolderScopes.first().size)
        assertEquals(1, audioRepo.audioWatchFolders.first().size)

        audioRepo.removeAudioWatchFolder(sharedSafUri)
        assertEquals(1, libRepo.epubFolderScopes.first().size)
        assertEquals(0, audioRepo.audioWatchFolders.first().size)
        assertEquals(
            setOf("EPUB_WATCH:$sharedSafUri"),
            db.uriGrantDao().getOwnersForUri(sharedSafUri).map { it.ownerId }.toSet()
        )
        assertEquals(1, db.bookDao().getAllBooksOnce().size)
        assertEquals(1, db.audiobookDao().getAllAudiobooksOnce().size)
    }

    @Test
    fun `adding audio watch folder never creates EPUB_WATCH and audio exclusion never removes EPUB_WATCH`() = runTest {
        val db = openDb()
        val libRepo = createLibraryRepo(db)
        val audioRepo = createAudioRepo(db, libRepo)

        val dir = File(
            ApplicationProvider.getApplicationContext<Context>().cacheDir,
            "b5_shared_${System.nanoTime()}"
        ).apply { mkdirs() }
        tempDirs.add(dir)

        val scope = audioRepo.addAudioWatchFolder(
            rawUriOrPath = dir.absolutePath,
            displayName = dir.name,
            isDirectPath = true,
            scanAfter = false
        )
        assertNotNull(scope)
        assertEquals(FolderScopeType.AUDIO_WATCH.name, scope?.scope)
        assertTrue(libRepo.epubFolderScopes.first().isEmpty())

        // Add the same folder to EPUB_WATCH, then exclude it from automatic audio scanning.
        libRepo.addDirectFolderAndScan(dir)
        assertEquals(1, libRepo.epubFolderScopes.first().size)
        db.bookDao().upsertBook(
            BookEntity(
                fileKey = "${dir.absolutePath}/keep.epub",
                folderKey = dir.absolutePath,
                isDirectPath = true,
                title = "Keep EPUB",
                author = "Author",
                provenance = MediaProvenance.AUTO_SCAN.name
            )
        )

        val exclusion = audioRepo.addAudioExclusion(
            rawUriOrPath = dir.absolutePath,
            displayName = dir.name,
            isDirectPath = true,
            existingRowsAction = ExclusionExistingRowsAction.HIDE_FROM_LIBRARY
        )
        assertNotNull(exclusion.scope)
        assertEquals(1, audioRepo.excludedAudioFolders.first().size)
        // EPUB_WATCH and its EPUB books are completely unaffected.
        assertEquals(1, libRepo.epubFolderScopes.first().size)
        assertEquals(1, libRepo.allVisibleBooks.first().size)
        assertEquals("Keep EPUB", libRepo.allVisibleBooks.first().single().title)
    }
    @Test
    fun bulkRemovalClearsOnlyWatchMembershipAndKeepsExistingBooksAudioAndExclusions() = runTest {
        val db = openDb()
        val lib = createLibraryRepo(db)
        val audio = createAudioRepo(db, lib)
        val roots = listOf("SharedMedia", "OtherMedia").map {
            "content://com.android.externalstorage.documents/tree/primary%3A$it"
        }
        for (root in roots) {
            lib.addSafFolderAndScan(Uri.parse(root))
            audio.addAudioWatchFolder(root, "Shared", false, scanAfter = false)
            audio.addAudioExclusion(root, "Excluded", false, ExclusionExistingRowsAction.KEEP_VISIBLE)
        }
        val root = roots.first()
        val book = BookEntity(
            fileKey = "$root/keep.epub", folderKey = root, isDirectPath = false,
            title = "Keep this EPUB", author = "A", provenance = MediaProvenance.AUTO_SCAN.name
        )
        db.bookDao().upsertBook(book)
        val audiobook = AudiobookEntity(
            title = "Keep audio", author = "A", fileUri = "$root/keep.mp3", isDirectPath = false,
            durationMs = 60_000L, lastPositionMs = 17_000L, provenance = MediaProvenance.MANUAL_FILE.name
        )
        db.audiobookDao().upsertAudiobook(audiobook)
        val oldBooks = db.bookDao().getAllBooksOnce()
        val oldAudio = db.audiobookDao().getAllAudiobooksOnce()
        lib.removeAllBookWatchFolders()
        assertTrue(db.folderDao().getAllFolders().isEmpty())
        assertTrue(db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.EPUB_WATCH.name).isEmpty())
        assertEquals(2, db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_WATCH.name).size)
        assertEquals(2, db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_EXCLUDED.name).size)
        audio.removeAllAudioWatchFolders()
        assertTrue(db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_WATCH.name).isEmpty())
        assertEquals(2, db.folderScopeDao().getScopesByTypeOnce(FolderScopeType.AUDIO_EXCLUDED.name).size)
        assertEquals(oldBooks, db.bookDao().getAllBooksOnce())
        assertEquals(oldAudio, db.audiobookDao().getAllAudiobooksOnce())
        for (uri in roots) {
            assertEquals(setOf("AUDIO_EXCLUDED:$uri"), db.uriGrantDao().getOwnersForUri(uri).map { it.ownerId }.toSet())
        }
    }

}
