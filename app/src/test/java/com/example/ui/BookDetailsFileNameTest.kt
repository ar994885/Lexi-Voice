package com.example.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.BookEntity
import com.example.data.db.ReaderBookProfile
import com.example.ui.screens.FILENAME_UNAVAILABLE
import com.example.ui.screens.resolveBookDisplayFileName
import com.example.ui.screens.resolveBookDisplayFileNameSync
import com.example.ui.theme.LexiVoiceTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class MockDocumentProvider : ContentProvider() {
    companion object {
        val files = mutableMapOf<Uri, String>()
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val name = files[uri] ?: return null
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
            addRow(arrayOf(name))
        }
    }

    override fun getType(uri: Uri): String = "application/epub+zip"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w411dp-h915dp")
class BookDetailsFileNameTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MockDocumentProvider.files.clear()
        Robolectric.setupContentProvider(
            MockDocumentProvider::class.java,
            "com.android.providers.media.documents"
        )
        Robolectric.setupContentProvider(
            MockDocumentProvider::class.java,
            "media"
        )
    }

    @After
    fun tearDown() {
        MockDocumentProvider.files.clear()
    }

    @Test
    fun resolveBookDisplayFileName_contentUri_resolvesActualFilenameUsingOpenableColumns() = runBlocking {
        val uriStr = "content://com.android.providers.media.documents/document/document%3A34116"
        val expected = "The_Novels_Extra_Corrected.epub"
        MockDocumentProvider.files[Uri.parse(uriStr)] = expected

        val syncResolved = resolveBookDisplayFileNameSync(context, uriStr, isDirectPath = false)
        assertEquals(expected, syncResolved)

        val asyncResolved = resolveBookDisplayFileName(context, uriStr, isDirectPath = false)
        assertEquals(expected, asyncResolved)
    }

    @Test
    fun resolveBookDisplayFileName_directPath_extractsActualFilenameAndPreservesExtension() = runBlocking {
        val path = "/storage/emulated/0/Download/The_Novels_Extra_Corrected.epub"
        val expected = "The_Novels_Extra_Corrected.epub"

        val syncResolved = resolveBookDisplayFileNameSync(context, path, isDirectPath = true)
        assertEquals(expected, syncResolved)

        val asyncResolved = resolveBookDisplayFileName(context, path, isDirectPath = true)
        assertEquals(expected, asyncResolved)
    }

    @Test
    fun resolveBookDisplayFileName_directPathFileUri_extractsActualFilename() = runBlocking {
        val fileUri = "file:///storage/emulated/0/Download/The_Novels_Extra_Corrected.epub"
        val expected = "The_Novels_Extra_Corrected.epub"

        val resolved = resolveBookDisplayFileNameSync(context, fileUri, isDirectPath = true)
        assertEquals(expected, resolved)
    }

    @Test
    fun resolveBookDisplayFileName_contentUri_whenMetadataUnavailable_returnsFilenameUnavailable() = runBlocking {
        // Query will return null since this URI is not registered in MockDocumentProvider.
        val unresolvableUri = "content://com.android.providers.media.documents/document/document%3A34116"
        val bookTitle = "The Novel's Extra"

        val resolved = resolveBookDisplayFileName(context, unresolvableUri, isDirectPath = false)
        assertEquals(FILENAME_UNAVAILABLE, resolved)
        assertNotEquals("34116", resolved)
        assertNotEquals("document%3A34116", resolved)
        assertNotEquals(bookTitle, resolved)
    }

    @Test
    fun resolveBookDisplayFileName_blankOrRootPath_returnsFilenameUnavailable() {
        assertEquals(FILENAME_UNAVAILABLE, resolveBookDisplayFileNameSync(context, "", isDirectPath = true))
        assertEquals(FILENAME_UNAVAILABLE, resolveBookDisplayFileNameSync(context, "   ", isDirectPath = false))
        assertEquals(FILENAME_UNAVAILABLE, resolveBookDisplayFileNameSync(context, "/", isDirectPath = true))
    }

    @Test
    fun bookDetailsFileRow_contentUri_displaysResolvedFilename() {
        val uriStr = "content://com.android.providers.media.documents/document/document%3A34116"
        val expected = "The_Novels_Extra_Corrected.epub"
        MockDocumentProvider.files[Uri.parse(uriStr)] = expected

        val testBook = BookEntity(
            id = 101L,
            fileKey = uriStr,
            folderKey = "single_imports",
            isDirectPath = false,
            title = "The Novel's Extra",
            author = "Jee Gab Song",
            language = "en",
            chapterCount = 400
        )

        composeRule.setContent {
            LexiVoiceTheme {
                com.example.ui.screens.BookContent(
                    book = testBook,
                    readerProfile = ReaderBookProfile(testBook.id),
                    onFavorite = {},
                    onRate = {},
                    onOrganization = { _, _, _ -> },
                    linkedAudiobook = null,
                    bookmarkCount = 0,
                    ruleCounts = 0 to 0,
                    editedTermsCount = 0,
                    exportMenuOpen = false,
                    onExportMenuOpenChange = {},
                    onOpenReader = {},
                    onOpenAudiobook = {},
                    onCreateAudiobook = {},
                    onExportEditedBook = {},
                    onOpenBookFolders = {},
                    onOpenPronunciationRules = {},
                    onOpenEditedTerms = {},
                    onOpenBookmarks = {},
                    shelfName = null,
                    onAddToShelf = {},
                    onToggleFinished = {},
                    onToggleHidden = {},
                    onDelete = {},
                    contentPadding = PaddingValues(0.dp)
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("book_row_details").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("book_detail_file_value")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(expected)
    }

    @Test
    fun bookDetailsFileRow_whenMetadataUnavailable_showsFilenameUnavailableAndNeverInternalIdOrTitle() {
        val unresolvableUri = "content://com.android.providers.media.documents/document/document%3A34116"
        val testBook = BookEntity(
            id = 102L,
            fileKey = unresolvableUri,
            folderKey = "single_imports",
            isDirectPath = false,
            title = "The Novel's Extra",
            author = "Jee Gab Song",
            language = "en",
            chapterCount = 400
        )

        composeRule.setContent {
            LexiVoiceTheme {
                com.example.ui.screens.BookContent(
                    book = testBook,
                    readerProfile = ReaderBookProfile(testBook.id),
                    onFavorite = {},
                    onRate = {},
                    onOrganization = { _, _, _ -> },
                    linkedAudiobook = null,
                    bookmarkCount = 0,
                    ruleCounts = 0 to 0,
                    editedTermsCount = 0,
                    exportMenuOpen = false,
                    onExportMenuOpenChange = {},
                    onOpenReader = {},
                    onOpenAudiobook = {},
                    onCreateAudiobook = {},
                    onExportEditedBook = {},
                    onOpenBookFolders = {},
                    onOpenPronunciationRules = {},
                    onOpenEditedTerms = {},
                    onOpenBookmarks = {},
                    shelfName = null,
                    onAddToShelf = {},
                    onToggleFinished = {},
                    onToggleHidden = {},
                    onDelete = {},
                    contentPadding = PaddingValues(0.dp)
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("book_row_details").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("book_detail_file_value")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(FILENAME_UNAVAILABLE)
    }

    @Test
    fun bookDetailsFileRow_directPath_showsActualFilenamePreservingExtension() {
        val directPath = "/storage/emulated/0/Download/The_Novels_Extra_Corrected.epub"
        val expected = "The_Novels_Extra_Corrected.epub"
        val testBook = BookEntity(
            id = 103L,
            fileKey = directPath,
            folderKey = "downloads",
            isDirectPath = true,
            title = "The Novel's Extra",
            author = "Jee Gab Song",
            language = "en",
            chapterCount = 400
        )

        composeRule.setContent {
            LexiVoiceTheme {
                com.example.ui.screens.BookContent(
                    book = testBook,
                    readerProfile = ReaderBookProfile(testBook.id),
                    onFavorite = {},
                    onRate = {},
                    onOrganization = { _, _, _ -> },
                    linkedAudiobook = null,
                    bookmarkCount = 0,
                    ruleCounts = 0 to 0,
                    editedTermsCount = 0,
                    exportMenuOpen = false,
                    onExportMenuOpenChange = {},
                    onOpenReader = {},
                    onOpenAudiobook = {},
                    onCreateAudiobook = {},
                    onExportEditedBook = {},
                    onOpenBookFolders = {},
                    onOpenPronunciationRules = {},
                    onOpenEditedTerms = {},
                    onOpenBookmarks = {},
                    shelfName = null,
                    onAddToShelf = {},
                    onToggleFinished = {},
                    onToggleHidden = {},
                    onDelete = {},
                    contentPadding = PaddingValues(0.dp)
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("book_row_details").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("book_detail_file_value")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(expected)
    }
}
