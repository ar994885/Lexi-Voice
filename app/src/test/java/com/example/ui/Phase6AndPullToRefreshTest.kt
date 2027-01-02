package com.example.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.LexiVoiceApplication
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.LocalAppMotionMode
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.RememberedExportOptions
import com.example.ui.components.LexiPullToRefreshBox
import com.example.ui.screens.SETTINGS_SEARCH_CATALOG
import com.example.ui.screens.SettingsPageId
import com.example.ui.screens.SettingsRowId
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SettingsSearchCapabilities
import com.example.ui.screens.filterSettingsRows
import com.example.ui.screens.settingsPageForRow
import com.example.ui.theme.LexiVoiceTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w411dp-h915dp")
class Phase6AndPullToRefreshTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lexiPullToRefreshBox_settlesAndDisappearsAfterRelease_evenWhenIsRefreshingRemainsFalse() {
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
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("ptr_scroll_list")
                        ) {
                            items(12) { idx ->
                                Text(
                                    text = "Setting row $idx",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("pull_to_refresh_particle_indicator").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("ptr_scroll_list").performTouchInput {
            swipeDown(
                startY = top + 60f,
                endY = bottom - 60f,
                durationMillis = 250L
            )
        }
        // Advance clock past animateToHidden() settling duration.
        composeRule.mainClock.advanceTimeBy(1200L)
        composeRule.waitForIdle()

        assertEquals(1, refreshCalls)
        assertEquals(
            "Particle indicator must settle and disappear even when isRefreshing stays false",
            0,
            composeRule.onAllNodesWithTag("pull_to_refresh_particle_indicator").fetchSemanticsNodes().size
        )
    }

    @Test
    fun lexiPullToRefreshBox_transitionsTrueToFalseAfterNoOpOrErrorRefresh_andSettlesCleanly() {
        var isRefreshing by mutableStateOf(false)
        var refreshCalls = 0
        var simulatedFailureHandled by mutableStateOf(false)

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            LexiVoiceTheme {
                CompositionLocalProvider(LocalAppMotionMode provides AppMotionMode.REDUCED) {
                    LexiPullToRefreshBox(
                        isRefreshing = isRefreshing,
                        onRefresh = {
                            if (isRefreshing) return@LexiPullToRefreshBox
                            isRefreshing = true
                            refreshCalls++
                            scope.launch {
                                try {
                                    withFrameNanos { }
                                    delay(80L)
                                    throw IllegalStateException("Simulated refresh error")
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (_: Throwable) {
                                    simulatedFailureHandled = true
                                } finally {
                                    isRefreshing = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        testTag = "settings_pull_to_refresh"
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("ptr_async_list")
                        ) {
                            items(8) { idx ->
                                Box(Modifier.fillMaxWidth().padding(16.dp)) {
                                    Text("Row $idx")
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ptr_async_list").performTouchInput {
            swipeDown(
                startY = top + 60f,
                endY = bottom - 60f,
                durationMillis = 250L
            )
        }
        composeRule.mainClock.advanceTimeBy(1200L)
        composeRule.waitForIdle()

        assertEquals(1, refreshCalls)
        assertTrue(simulatedFailureHandled)
        assertFalse(isRefreshing)
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("pull_to_refresh_particle_indicator").fetchSemanticsNodes().size
        )
    }

    @Test
    fun lexiPullToRefreshBox_motionOff_snapsHiddenImmediatelyAfterRelease() {
        var refreshCalls = 0
        composeRule.setContent {
            LexiVoiceTheme {
                CompositionLocalProvider(LocalAppMotionMode provides AppMotionMode.OFF) {
                    LexiPullToRefreshBox(
                        isRefreshing = false,
                        onRefresh = { refreshCalls++ },
                        modifier = Modifier.fillMaxSize(),
                        testTag = "settings_pull_to_refresh"
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("ptr_off_list")
                        ) {
                            items(8) { idx ->
                                Text("Item $idx", modifier = Modifier.fillMaxWidth().padding(16.dp))
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ptr_off_list").performTouchInput {
            swipeDown(startY = top + 60f, endY = bottom - 60f, durationMillis = 200L)
        }
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.waitForIdle()

        assertEquals(1, refreshCalls)
        assertEquals(0, composeRule.onAllNodesWithTag("pull_to_refresh_particle_indicator").fetchSemanticsNodes().size)
    }

    @Test
    fun settingsSearchCatalog_indexesRememberedExportDefaultsWithoutRegressingExistingQueries() {
        assertEquals(SettingsPageId.EXPORT_DEFAULTS, settingsPageForRow(SettingsRowId.REMEMBERED_EXPORT_DEFAULTS))
        assertTrue(SETTINGS_SEARCH_CATALOG.any { it.id == SettingsRowId.REMEMBERED_EXPORT_DEFAULTS })

        val caps = SettingsSearchCapabilities(
            hasAllFilesScan = true,
            epubCheckEnabled = true,
            inAppUpdaterEnabled = true,
            hasSavedExportFolders = true
        )
        assertTrue(SettingsRowId.REMEMBERED_EXPORT_DEFAULTS in filterSettingsRows("export options", caps))
        assertTrue(SettingsRowId.REMEMBERED_EXPORT_DEFAULTS in filterSettingsRows("reset defaults", caps))
        assertTrue(SettingsRowId.REMEMBERED_EXPORT_DEFAULTS in filterSettingsRows("narrator", caps))

        // Preserve existing exact-match search contracts.
        assertEquals(setOf(SettingsRowId.UI_DENSITY), filterSettingsRows("compact", caps))
        assertEquals(setOf(SettingsRowId.VOLUME_KEYS), filterSettingsRows("volume", caps))
        assertEquals(setOf(SettingsRowId.VALIDATOR), filterSettingsRows("validator", caps))
        assertEquals(
            setOf(SettingsRowId.BACKUP_RESTORE, SettingsRowId.AUTO_BACKUP, SettingsRowId.HELP_PERMISSIONS_TOUR),
            filterSettingsRows("backup", caps)
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = LexiVoiceApplication::class, qualifiers = "w411dp-h915dp")
class SettingsScreenPullToRefreshAndDefaultsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var prefsRepo: PreferencesRepository

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefsRepo = (context.applicationContext as LexiVoiceApplication).preferencesRepository
        prefsRepo.clearAllForTest()
    }

    @After
    fun tearDown() = runBlocking {
        prefsRepo.clearAllForTest()
    }

    @Test
    fun settingsScreen_pullToRefreshSettlesPreservesSearchAndResetsRememberedDefaults() = runBlocking {
        prefsRepo.updateRememberedExportOptions {
            RememberedExportOptions(
                audioIncludeBookCover = false,
                audioNarrator = "Custom Voice",
                audioGenre = "Drama",
                epubApplyRules = false,
                epubCheckMode = RememberedExportOptions.EPUB_CHECK_SKIP,
                epubShowMoreDetails = true,
                shareChapterFormat = RememberedExportOptions.SHARE_FORMAT_HTML
            )
        }

        composeRule.setContent {
            LexiVoiceTheme {
                SettingsScreen()
            }
        }
        composeRule.waitForIdle()

        // Enter a search query, pull to refresh, verify indicator settles AND query is preserved.
        composeRule.onNodeWithTag("settings_search").performTextInput("export")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_pull_to_refresh").performTouchInput {
            swipeDown(
                startY = top + 80f,
                endY = bottom - 80f,
                durationMillis = 250L
            )
        }
        composeRule.mainClock.advanceTimeBy(1200L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_search").assertTextContains("export")
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("pull_to_refresh_particle_indicator").fetchSemanticsNodes().size
        )

        // Clear search and navigate into Export defaults subpage.
        composeRule.onNodeWithTag("settings_search_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_nav_export_defaults").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Pull to refresh on subpage also settles cleanly and stays on the Export defaults subpage.
        composeRule.onNodeWithTag("settings_pull_to_refresh").performTouchInput {
            swipeDown(startY = top + 80f, endY = bottom - 80f, durationMillis = 250L)
        }
        composeRule.mainClock.advanceTimeBy(1200L)
        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("pull_to_refresh_particle_indicator").fetchSemanticsNodes().size
        )

        composeRule.onNodeWithTag("settings_remembered_export_defaults_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Audio: Choose during export · No cover · Custom Voice · Drama")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Share chapter: .html").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_reset_export_defaults_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        val afterReset = kotlinx.coroutines.withTimeout(3000L) {
            prefsRepo.rememberedExportOptions.first { it.audioFolderClearedByReset }
        }
        assertTrue(afterReset.audioIncludeBookCover)
        assertEquals(RememberedExportOptions.DEFAULT_AUDIO_NARRATOR, afterReset.audioNarrator)
        assertEquals(RememberedExportOptions.DEFAULT_AUDIO_GENRE, afterReset.audioGenre)
        assertTrue(afterReset.epubApplyRules)
        assertEquals(RememberedExportOptions.EPUB_CHECK_BUILTIN, afterReset.epubCheckMode)
        assertEquals(RememberedExportOptions.SHARE_FORMAT_MD, afterReset.shareChapterFormat)
        assertTrue(afterReset.audioFolderClearedByReset)
    }
}
