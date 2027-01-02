package com.example.ui

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.PreferencesRepository
import com.example.ui.components.ChapterShareFormat
import com.example.ui.components.ReaderEditedTermsSheet
import com.example.ui.components.TextSelectionActionBar
import com.example.ui.components.buildChapterShareDocument
import com.example.ui.components.resolveCompatibleShareApps
import com.example.ui.components.writeTempChapterShareFile
import com.example.ui.theme.LexiVoiceTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class Phase3RobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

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
    fun appMotionPreferences_persistAndRoundTripPortableBackup() = runBlocking {
        assertEquals(AppMotionMode.FULL, prefsRepo.appMotionMode.first())
        assertTrue(prefsRepo.touchVibrationEnabled.first())

        prefsRepo.setAppMotionMode(AppMotionMode.REDUCED)
        prefsRepo.setTouchVibrationEnabled(false)

        val exported = prefsRepo.exportPortableAppPreferencesJson()
        assertEquals("REDUCED", exported.getString("appMotionMode"))
        assertFalse(exported.getBoolean("appTouchVibration"))

        prefsRepo.clearAllForTest()
        assertEquals(AppMotionMode.FULL, prefsRepo.appMotionMode.first())

        prefsRepo.restorePortableAppPreferencesJson(exported)
        assertEquals(AppMotionMode.REDUCED, prefsRepo.appMotionMode.first())
        assertFalse(prefsRepo.touchVibrationEnabled.first())
    }

    @Test
    fun chapterShareTempFile_isConfinedToCacheShareAndAppsFallbackSafely() {
        val doc = buildChapterShareDocument(
            bookTitle = "Test Book",
            chapterTitle = "Chapter 1",
            paragraphs = emptyList(),
            sentences = emptyList(),
            plainText = "Body text here.",
            format = ChapterShareFormat.MD
        )
        val file = writeTempChapterShareFile(context, doc)
        assertTrue(file.exists())
        assertEquals(File(context.cacheDir, "share").canonicalPath, file.parentFile?.canonicalPath)
        assertTrue(file.readText().contains("Body text here."))

        // Under Robolectric with no AI apps installed, resolveCompatibleShareApps returns safely.
        val apps = resolveCompatibleShareApps(context, doc.format.mimeType)
        assertTrue(apps.isEmpty() || apps.all { it.packageName != context.packageName })
    }

    @Test
    fun textSelectionOverflow_removesHighlightOptionsAndExposesPronunciationAndShareChapter() {
        var pronunciationClicked = false
        var shareChapterClicked = false
        composeRule.setContent {
            LexiVoiceTheme {
                TextSelectionActionBar(
                    selectedText = "hello",
                    canReadFromHere = true,
                    onHighlightColor = {},
                    onReadAloudFromHere = {},
                    onDefineSelection = {},
                    onAddPronunciationRule = { pronunciationClicked = true },
                    onShareChapter = { shareChapterClicked = true },
                    onDismiss = {}
                )
            }
        }
        // Top color swatch strip stays present
        composeRule.onNodeWithTag("highlight_color_yellow").assertIsDisplayed()

        // Open three-dot overflow
        composeRule.onNodeWithTag("selection_more_button").performClick()

        // Highlight options must NOT be inside the three-dot overflow menu
        assertEquals(0, composeRule.onAllNodesWithTag("selection_more_highlight_yellow").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("selection_more_highlight_green").fetchSemanticsNodes().size)

        // New Pronunciation rule and Share chap. options MUST be present and fire callbacks
        composeRule.onNodeWithTag("selection_more_pronunciation_rule").assertIsDisplayed().performClick()
        assertTrue(pronunciationClicked)

        composeRule.onNodeWithTag("selection_more_button").performClick()
        composeRule.onNodeWithTag("selection_more_share_chapter").assertIsDisplayed().performClick()
        assertTrue(shareChapterClicked)
    }

    @Test
    @Config(qualifiers = "w411dp-h915dp")
    fun editedTermsSheet_zeroTermsShowsEmptyStateWithAddTermAndBack() {
        var backClicked = false
        composeRule.setContent {
            LexiVoiceTheme {
                ReaderEditedTermsSheet(
                    terms = emptyList(),
                    onSave = {},
                    onDelete = {},
                    onEnabled = { _, _ -> },
                    onExportCopy = {},
                    onDismiss = { backClicked = true },
                    showExportCopyAction = false,
                    initialTab = 1
                )
            }
        }
        composeRule.onNodeWithText("No terms edited yet").assertIsDisplayed()
        composeRule.onNodeWithTag("edited_terms_empty_add_button").assertIsDisplayed()
        composeRule.onNodeWithTag("edited_terms_empty_back_button").assertIsDisplayed().performClick()
        assertTrue(backClicked)
    }
}
