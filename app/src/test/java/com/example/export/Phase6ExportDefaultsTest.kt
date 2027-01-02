package com.example.export

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.ExportOptionsResolver
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.RememberedExportOptions
import com.example.data.prefs.ResolvedAudioExportDefaults
import com.example.data.prefs.ResolvedEpubExportDefaults
import com.example.data.prefs.SavedExportFolder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class Phase6ExportDefaultsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var prefsRepo: PreferencesRepository

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        prefsRepo = PreferencesRepository(context)
        prefsRepo.clearAllForTest()
    }

    @After
    fun tearDown() = runBlocking {
        prefsRepo.clearAllForTest()
    }

    @Test
    fun preferencesRepository_persistsPortableAndLocalDefaultsAndResetsCleanly() = runBlocking {
        val initial = prefsRepo.rememberedExportOptions.first()
        assertEquals(RememberedExportOptions(), initial)

        prefsRepo.updateRememberedExportOptions {
            it.copy(
                audioIncludeBookCover = false,
                audioNarrator = "Narrator One",
                audioGenre = "Sci-Fi",
                audioPreferredFolderUri = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks",
                audioPreferredFolderName = "Audiobooks",
                epubApplyRules = false,
                epubCheckMode = RememberedExportOptions.EPUB_CHECK_OFFICIAL,
                epubShowMoreDetails = true,
                shareChapterFormat = RememberedExportOptions.SHARE_FORMAT_TXT,
                shareChapterCopyPromptOnAttach = false
            )
        }

        val saved = prefsRepo.getRememberedExportOptionsOnce()
        assertFalse(saved.audioIncludeBookCover)
        assertEquals("Narrator One", saved.audioNarrator)
        assertEquals("Sci-Fi", saved.audioGenre)
        assertEquals("Audiobooks", saved.audioPreferredFolderName)
        assertFalse(saved.epubApplyRules)
        assertEquals(RememberedExportOptions.EPUB_CHECK_OFFICIAL, saved.epubCheckMode)
        assertTrue(saved.epubShowMoreDetails)
        assertEquals(RememberedExportOptions.SHARE_FORMAT_TXT, saved.shareChapterFormat)
        assertFalse(saved.shareChapterCopyPromptOnAttach)

        // Portable backup excludes local SAF folder URIs/grants and preserves them on restore.
        val portableJson = saved.encodePortableJson()
        assertFalse(portableJson.has("audioPreferredFolderUri"))
        assertFalse(portableJson.has("audioPreferredFolderName"))
        assertFalse(portableJson.has("audioFolderClearedByReset"))

        val incomingPortable = JSONObject().apply {
            put("audioIncludeBookCover", true)
            put("audioNarrator", "Imported Narrator")
            put("epubCheckMode", RememberedExportOptions.EPUB_CHECK_SKIP)
            put("shareChapterFormat", RememberedExportOptions.SHARE_FORMAT_HTML)
        }
        val restored = RememberedExportOptions.decodePortableJson(incomingPortable, preserveLocal = saved)
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3AAudiobooks", restored.audioPreferredFolderUri)
        assertEquals("Audiobooks", restored.audioPreferredFolderName)
        assertEquals("Imported Narrator", restored.audioNarrator)
        assertEquals(RememberedExportOptions.EPUB_CHECK_SKIP, restored.epubCheckMode)
        assertEquals(RememberedExportOptions.SHARE_FORMAT_HTML, restored.shareChapterFormat)

        // Clearing a revoked folder leaves non-folder preferences intact.
        prefsRepo.clearRevokedAudioPreferredFolder(saved.audioPreferredFolderUri)
        val afterRevokeClear = prefsRepo.getRememberedExportOptionsOnce()
        assertEquals("", afterRevokeClear.audioPreferredFolderUri)
        assertEquals("", afterRevokeClear.audioPreferredFolderName)
        assertEquals("Narrator One", afterRevokeClear.audioNarrator)

        // Reset audio export defaults only keeps EPUB/Share choices intact and marks folder cleared.
        prefsRepo.resetAudioExportOptions()
        val afterAudioReset = prefsRepo.getRememberedExportOptionsOnce()
        assertTrue(afterAudioReset.audioIncludeBookCover)
        assertEquals(RememberedExportOptions.DEFAULT_AUDIO_NARRATOR, afterAudioReset.audioNarrator)
        assertTrue(afterAudioReset.audioFolderClearedByReset)
        assertFalse(afterAudioReset.epubApplyRules)
        assertEquals(RememberedExportOptions.SHARE_FORMAT_TXT, afterAudioReset.shareChapterFormat)

        // Reset EPUB defaults keeps Share intact.
        prefsRepo.resetEpubExportOptions()
        val afterEpubReset = prefsRepo.getRememberedExportOptionsOnce()
        assertTrue(afterEpubReset.epubApplyRules)
        assertEquals(RememberedExportOptions.EPUB_CHECK_BUILTIN, afterEpubReset.epubCheckMode)
        assertFalse(afterEpubReset.epubShowMoreDetails)
        assertEquals(RememberedExportOptions.SHARE_FORMAT_TXT, afterEpubReset.shareChapterFormat)

        // Full reset restores first-use defaults everywhere.
        prefsRepo.resetAllExportOptions()
        val fullReset = prefsRepo.getRememberedExportOptionsOnce()
        assertEquals(RememberedExportOptions.SHARE_FORMAT_MD, fullReset.shareChapterFormat)
        assertTrue(fullReset.shareChapterCopyPromptOnAttach)
        assertTrue(fullReset.audioFolderClearedByReset)
    }

    @Test
    fun exportOptionsResolver_validatesSafGrantsAndEditionAndBookRuleCapability() {
        val validUri = "content://tree/valid"
        val revokedUri = "content://tree/revoked"
        val savedFolders = listOf(
            SavedExportFolder(uri = validUri, displayName = "Valid Folder", lastUsedAt = 200L),
            SavedExportFolder(uri = revokedUri, displayName = "Revoked Folder", lastUsedAt = 100L)
        )

        // Revoked preferred folder is rejected with warning signal and never pre-selected.
        val revokedResolution = ExportOptionsResolver.resolveAudioDefaults(
            remembered = RememberedExportOptions(
                audioPreferredFolderUri = revokedUri,
                audioPreferredFolderName = "Revoked Folder",
                audioIncludeBookCover = false,
                audioNarrator = "N",
                audioGenre = "G"
            ),
            savedFolders = savedFolders,
            isFolderAccessible = { it == validUri }
        )
        assertEquals("", revokedResolution.folderUri)
        assertEquals(revokedUri, revokedResolution.rejectedRevokedUri)
        assertFalse(revokedResolution.includeBookCover)

        // Reset suppresses fallback to savedFolders until user picks a folder again.
        val resetClearedResolution = ExportOptionsResolver.resolveAudioDefaults(
            remembered = RememberedExportOptions(audioFolderClearedByReset = true),
            savedFolders = savedFolders,
            isFolderAccessible = { it == validUri }
        )
        assertEquals("", resetClearedResolution.folderUri)
        assertNull(resetClearedResolution.rejectedRevokedUri)

        // Valid preferred folder resolves normally.
        val validResolution = ExportOptionsResolver.resolveAudioDefaults(
            remembered = RememberedExportOptions(audioPreferredFolderUri = validUri),
            savedFolders = savedFolders,
            isFolderAccessible = { it == validUri }
        )
        assertEquals(validUri, validResolution.folderUri)
        assertEquals("Valid Folder", validResolution.folderDisplayName)
        assertNull(validResolution.rejectedRevokedUri)

        // Edition gating: OFFICIAL EPUBCheck downgrades to BUILTIN when unsupported.
        val downgraded = ExportOptionsResolver.resolveEpubDefaults(
            remembered = RememberedExportOptions(
                epubApplyRules = true,
                epubCheckMode = RememberedExportOptions.EPUB_CHECK_OFFICIAL,
                epubShowMoreDetails = true
            ),
            epubCheckSupportedInEdition = false,
            eligibleDisplayRuleCount = 0
        )
        assertTrue(downgraded.downgradedFromOfficialCheck)
        assertEquals(RememberedExportOptions.EPUB_CHECK_BUILTIN, downgraded.checkMode)
        assertFalse(downgraded.applyRules)
        assertTrue(downgraded.showMoreDetails)

        // When book has eligible rules and edition supports EPUBCheck, both stay enabled.
        val supported = ExportOptionsResolver.resolveEpubDefaults(
            remembered = RememberedExportOptions(
                epubApplyRules = true,
                epubCheckMode = RememberedExportOptions.EPUB_CHECK_OFFICIAL
            ),
            epubCheckSupportedInEdition = true,
            eligibleDisplayRuleCount = 3
        )
        assertFalse(supported.downgradedFromOfficialCheck)
        assertEquals(RememberedExportOptions.EPUB_CHECK_OFFICIAL, supported.checkMode)
        assertTrue(supported.applyRules)
    }

    @Test
    fun exportChaptersDraftViewModel_appliesReusableDefaultsSafelyAndPreservesReadAlongSync() {
        val vm = ExportChaptersDraftViewModel()
        val bookA = ExportDraftSourceKey.forEpub("bookA.epub", isDirectPath = false)
        vm.ensureInitialized(bookA, "Book A", "Author A", null, tempFolder.root)

        val defaults = ResolvedAudioExportDefaults(
            folderUri = "content://tree/audiobooks",
            folderDisplayName = "Audiobooks",
            includeBookCover = false,
            narrator = "Studio Voice",
            genre = "Mystery"
        )
        vm.applyRememberedDefaultsIfFresh(bookA, defaults)

        val afterApply = vm.state.value
        assertEquals("content://tree/audiobooks", afterApply.selectedFolderUri)
        assertEquals("Audiobooks", afterApply.selectedFolderName)
        assertEquals(ExportCoverMode.NONE, afterApply.coverMode)
        assertEquals("Studio Voice", afterApply.metaNarrator)
        assertEquals("Mystery", afterApply.metaGenre)
        // Per-book metadata must remain isolated to Book A, and syncWithEpub MUST stay true (Phase 2).
        assertEquals("Book A", afterApply.metaTitle)
        assertEquals("Author A", afterApply.metaAuthor)
        assertTrue(afterApply.syncWithEpub)

        // In-session edits (including turning syncWithEpub off) must NOT be clobbered on duplicate apply.
        vm.setSyncWithEpub(false)
        vm.setMetaNarrator("Session Override")
        vm.applyRememberedDefaultsIfFresh(
            bookA,
            defaults.copy(narrator = "Different Narrator", includeBookCover = true)
        )
        assertFalse(vm.state.value.syncWithEpub)
        assertEquals("Session Override", vm.state.value.metaNarrator)

        // Switching to Book B starts a fresh session: syncWithEpub defaults ON again, per-book identity switches cleanly.
        val bookB = ExportDraftSourceKey.forEpub("bookB.epub", isDirectPath = false)
        vm.ensureInitialized(bookB, "Book B", "Author B", null, tempFolder.root)
        vm.applyRememberedDefaultsIfFresh(bookB, defaults)
        val bookBState = vm.state.value
        assertTrue("New EPUB export session must always default Read-along sync ON", bookBState.syncWithEpub)
        assertEquals("Book B", bookBState.metaTitle)
        assertEquals("Author B", bookBState.metaAuthor)
        assertEquals(ExportCoverMode.NONE, bookBState.coverMode)
        assertEquals("Studio Voice", bookBState.metaNarrator)

        // Scratchpad keeps syncWithEpub = false even when defaults are applied.
        val scratchpad = ExportDraftSourceKey.forScratchpad("Quick Note", "Hello world")
        vm.ensureInitialized(scratchpad, "Quick Note", "", null, tempFolder.root)
        vm.applyRememberedDefaultsIfFresh(scratchpad, defaults)
        assertFalse(vm.state.value.syncWithEpub)

        // Reset output options clears folder & restores narrator/genre/cover defaults without altering syncWithEpub.
        vm.ensureInitialized(bookB, "Book B", "Author B", null, tempFolder.root)
        vm.applyRememberedDefaultsIfFresh(bookB, defaults)
        vm.resetOutputOptionsToDefaults()
        val afterReset = vm.state.value
        assertEquals("", afterReset.selectedFolderUri)
        assertEquals("", afterReset.selectedFolderName)
        assertEquals(ExportCoverMode.BOOK_COVER, afterReset.coverMode)
        assertEquals(RememberedExportOptions.DEFAULT_AUDIO_NARRATOR, afterReset.metaNarrator)
        assertEquals(RememberedExportOptions.DEFAULT_AUDIO_GENRE, afterReset.metaGenre)
        assertTrue(afterReset.syncWithEpub)
    }

    @Test
    fun editedEpubDraftViewModel_appliesReusableDefaultsWithoutLeakingBookStateOrDestinations() {
        val vm = EditedEpubDraftViewModel()
        vm.ensureInitialized(
            bookId = 1L,
            fileKey = "k1",
            bookTitle = "First Book",
            bookAuthor = "Author One",
            bookLanguage = "en",
            cacheDir = tempFolder.root
        )
        vm.applyRememberedDefaultsIfFresh(
            bookId = 1L,
            fileKey = "k1",
            defaults = ResolvedEpubExportDefaults(
                applyRules = false,
                checkMode = RememberedExportOptions.EPUB_CHECK_SKIP,
                showMoreDetails = true
            )
        )
        vm.updateTitle("Edited First Book")
        vm.setDestination("content://doc/first.epub", "first.epub")
        vm.setStep(4)

        assertFalse(vm.state.value.applyRules)
        assertEquals(EditedEpubCheckMode.SKIP, vm.state.value.checkMode)
        assertTrue(vm.state.value.showMoreDetails)

        // Opening Book 2 must reset per-book title, destination, cover, and wizard step to Step 1.
        vm.ensureInitialized(
            bookId = 2L,
            fileKey = "k2",
            bookTitle = "Second Book",
            bookAuthor = "Author Two",
            bookLanguage = "ja",
            cacheDir = tempFolder.root
        )
        vm.applyRememberedDefaultsIfFresh(
            bookId = 2L,
            fileKey = "k2",
            defaults = ResolvedEpubExportDefaults(
                applyRules = true,
                checkMode = RememberedExportOptions.EPUB_CHECK_BUILTIN,
                showMoreDetails = true
            )
        )
        val book2 = vm.state.value
        assertEquals(1, book2.step)
        assertEquals("Second Book", book2.title)
        assertEquals("Author Two", book2.author)
        assertNull(book2.destinationUriString)
        assertEquals("", book2.destinationName)
        assertEquals(EditedEpubCoverMode.ORIGINAL, book2.coverMode)
        assertTrue(book2.applyRules)
        assertEquals(EditedEpubCheckMode.BUILTIN, book2.checkMode)
        assertTrue(book2.showMoreDetails)

        vm.resetReusableOptionsToDefaults()
        assertTrue(vm.state.value.applyRules)
        assertEquals(EditedEpubCheckMode.BUILTIN, vm.state.value.checkMode)
        assertFalse(vm.state.value.showMoreDetails)
    }
}
