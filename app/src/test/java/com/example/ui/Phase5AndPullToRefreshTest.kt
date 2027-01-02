package com.example.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.LocalAppMotionMode
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderOptionsBackup
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.typographyDiffersFrom
import com.example.ui.components.EffectiveReaderRenderer
import com.example.ui.components.LexiPullToRefreshBox
import com.example.ui.components.ReaderAxisState
import com.example.ui.components.ReaderControlSheet
import com.example.ui.components.ReaderDocumentAxis
import com.example.ui.components.ReaderTypographySheet
import com.example.ui.components.ReadingModeSection
import com.example.ui.screens.SETTINGS_SEARCH_CATALOG
import com.example.ui.screens.SettingsPageId
import com.example.ui.screens.SettingsRowId
import com.example.ui.screens.SettingsSearchCapabilities
import com.example.ui.screens.filterSettingsRows
import com.example.ui.screens.settingsPageForRow
import com.example.ui.theme.LexiVoiceTheme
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w411dp-h915dp")
class Phase5AndPullToRefreshTest {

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
    fun horizontalForVerticalChapters_defaultsTruePersistsAndBackupRoundTrips() = runBlocking {
        val initial = prefsRepo.readerSettings.first()
        assertTrue(initial.horizontalForVerticalChapters)

        prefsRepo.updateReaderSettings { it.copy(horizontalForVerticalChapters = false) }
        val updated = prefsRepo.readerSettings.first()
        assertFalse(updated.horizontalForVerticalChapters)
        assertTrue(updated.typographyDiffersFrom(initial))

        val encoded = ReaderOptionsBackup.encodeGlobal(updated)
        assertFalse(encoded.getBoolean("horizontalVerticalChapters"))

        val restored = ReaderOptionsBackup.decodeGlobal(encoded, ReaderSettings(), emptySet())
        assertFalse(restored.horizontalForVerticalChapters)

        // Legacy backup without the field preserves caller's current value rather than clobbering.
        val legacyJson = JSONObject(encoded.toString()).apply { remove("horizontalVerticalChapters") }
        assertTrue(ReaderOptionsBackup.decodeGlobal(legacyJson, ReaderSettings(horizontalForVerticalChapters = true), emptySet()).horizontalForVerticalChapters)
        assertFalse(ReaderOptionsBackup.decodeGlobal(legacyJson, ReaderSettings(horizontalForVerticalChapters = false), emptySet()).horizontalForVerticalChapters)
    }

    @Test
    fun readerAxisState_tracksNaturalVerticalOverrideRevertAndRtl() {
        val overriddenFlow = ReaderAxisState.resolve(
            preferredMode = ReaderMode.SCROLL,
            axis = ReaderDocumentAxis.HORIZONTAL_LTR,
            naturalAxis = ReaderDocumentAxis.VERTICAL_RL,
            horizontalOverrideActive = true,
            isFixedLayout = false
        )
        assertTrue(overriddenFlow.isNaturalVerticalChapter)
        assertTrue(overriddenFlow.horizontalOverrideActive)
        assertFalse(overriddenFlow.isTemporaryCompatibility)
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_FLOW, overriddenFlow.renderer)
        assertNull(overriddenFlow.compatibilityLabel)

        val revertedVertical = ReaderAxisState.resolve(
            preferredMode = ReaderMode.PAGED,
            axis = ReaderDocumentAxis.VERTICAL_RL,
            naturalAxis = ReaderDocumentAxis.VERTICAL_RL,
            horizontalOverrideActive = false,
            isFixedLayout = false
        )
        assertTrue(revertedVertical.isNaturalVerticalChapter)
        assertFalse(revertedVertical.horizontalOverrideActive)
        assertTrue(revertedVertical.isTemporaryCompatibility)
        assertTrue(revertedVertical.isLogicalScrollerX)
        assertEquals("Vertical RTL", revertedVertical.compatibilityLabel)

        val rtlHorizontal = ReaderAxisState.resolve(
            preferredMode = ReaderMode.PAGED,
            axis = ReaderDocumentAxis.HORIZONTAL_RTL,
            naturalAxis = ReaderDocumentAxis.HORIZONTAL_RTL,
            horizontalOverrideActive = false,
            isFixedLayout = false
        )
        assertTrue(rtlHorizontal.isRtlHorizontal)
        assertFalse(rtlHorizontal.isNaturalVerticalChapter)
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_PAGED, rtlHorizontal.renderer)
    }

    @Test
    fun settingsSearchCatalog_indexesVerticalChapterLayoutInReading() {
        assertEquals(SettingsPageId.READING, settingsPageForRow(SettingsRowId.VERTICAL_CHAPTER_LAYOUT))
        assertTrue(SETTINGS_SEARCH_CATALOG.any { it.id == SettingsRowId.VERTICAL_CHAPTER_LAYOUT })
        val caps = SettingsSearchCapabilities(
            hasAllFilesScan = true,
            epubCheckEnabled = true,
            inAppUpdaterEnabled = true,
            hasSavedExportFolders = false
        )
        assertTrue(SettingsRowId.VERTICAL_CHAPTER_LAYOUT in filterSettingsRows("vertical", caps))
        assertTrue(SettingsRowId.VERTICAL_CHAPTER_LAYOUT in filterSettingsRows("horizontal", caps))
        assertTrue(SettingsRowId.VERTICAL_CHAPTER_LAYOUT in filterSettingsRows("vertical-rl", caps))
    }

    @Test
    fun readingModeSection_verticalToggleVisibilityStatesAndFixedLayoutGuard() {
        var settings by mutableStateOf(ReaderSettings())
        var showToggle by mutableStateOf(false)
        var fixedLayout by mutableStateOf(false)

        composeRule.setContent {
            LexiVoiceTheme {
                ReadingModeSection(
                    readerSettings = settings,
                    onUpdateSettings = { transform -> settings = transform(settings) },
                    showVerticalLayoutToggle = showToggle,
                    isNaturalVerticalChapter = showToggle,
                    isFixedLayoutVertical = fixedLayout
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("vertical_chapter_horizontal_toggle").fetchSemanticsNodes().size)

        showToggle = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vertical_chapter_horizontal_toggle")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsOn()
            .performClick()
        composeRule.waitForIdle()
        assertFalse(settings.horizontalForVerticalChapters)
        composeRule.onNodeWithTag("vertical_chapter_horizontal_toggle").assertIsOff()

        fixedLayout = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vertical_chapter_horizontal_toggle")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertIsOff()
        composeRule.onNodeWithText("Fixed-layout vertical chapters keep their original layout.")
            .assertIsDisplayed()
    }

    @Test
    fun readerSheets_showVerticalToggleOnlyForNaturalVerticalChapters() {
        var isVertical by mutableStateOf(false)
        var settings by mutableStateOf(ReaderSettings())
        composeRule.setContent {
            LexiVoiceTheme {
                ReaderControlSheet(
                    readerSettings = settings,
                    onUpdateSettings = { transform -> settings = transform(settings) },
                    onDismiss = {},
                    isNaturalVerticalChapter = isVertical,
                    isFixedLayoutVertical = false
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("vertical_chapter_horizontal_toggle").fetchSemanticsNodes().size)

        isVertical = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vertical_chapter_horizontal_toggle")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsOn()
    }

    @Test
    fun readerTypographySheet_exposesVerticalToggleOnVerticalChapters() {
        composeRule.setContent {
            LexiVoiceTheme {
                ReaderTypographySheet(
                    readerSettings = ReaderSettings(),
                    onUpdateSettings = {},
                    onOpenCustomCssDialog = {},
                    onPickCustomFont = {},
                    onDismiss = {},
                    isNaturalVerticalChapter = true,
                    isFixedLayoutVertical = false
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vertical_chapter_horizontal_toggle")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsOn()
    }

    @Test
    fun lexiPullToRefreshBox_supportsScreenTagsWithoutTriggeringAtRest() {
        var refreshCalls = 0
        composeRule.setContent {
            LexiVoiceTheme {
                CompositionLocalProvider(LocalAppMotionMode provides AppMotionMode.REDUCED) {
                    LexiPullToRefreshBox(
                        isRefreshing = false,
                        onRefresh = { refreshCalls++ },
                        modifier = Modifier.fillMaxSize(),
                        testTag = "settings_pull_to_refresh"
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            Text("Settings content")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_pull_to_refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Settings content").assertIsDisplayed()
        assertEquals(0, refreshCalls)
    }
}
