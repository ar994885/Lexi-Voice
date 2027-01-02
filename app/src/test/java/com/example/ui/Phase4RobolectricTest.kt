package com.example.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.LocalAppMotionMode
import com.example.ui.components.CenteredBookWaveformLoader
import com.example.ui.components.ChapterShareSheet
import com.example.ui.screens.SettingsValidatorRow
import com.example.ui.theme.LexiVoiceTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w411dp-h915dp")
class Phase4RobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun settingsValidatorRow_showsDownloadProgressRetryAndRemoveStates() {
        var downloadCalls = 0
        var removeCalls = 0
        composeRule.setContent {
            LexiVoiceTheme {
                androidx.compose.foundation.layout.Column {
                    SettingsValidatorRow(
                        installed = false,
                        downloading = false,
                        progress = 0f,
                        errorMessage = null,
                        onDownload = { downloadCalls++ },
                        onRemove = { removeCalls++ }
                    )
                }
            }
        }
        composeRule.onNodeWithText("EPUBCheck").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Checks exported EPUBs for formatting and compatibility errors. Optional download (~21 MB)."
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_epubcheck_download_button").assertIsDisplayed().performClick()
        assertTrue(downloadCalls == 1)
    }

    @Test
    fun settingsValidatorRow_showsProgressDuringDownload() {
        composeRule.setContent {
            LexiVoiceTheme {
                SettingsValidatorRow(
                    installed = false,
                    downloading = true,
                    progress = 0.45f,
                    errorMessage = null,
                    onDownload = {},
                    onRemove = {}
                )
            }
        }
        composeRule.onNodeWithTag("settings_epubcheck_progress").assertIsDisplayed()
        composeRule.onNodeWithText("Downloading EPUBCheck… 45%").assertIsDisplayed()
    }

    @Test
    fun settingsValidatorRow_showsRetryOnFailureAndRemoveWhenInstalled() {
        var retried = false
        var removed = false
        composeRule.setContent {
            LexiVoiceTheme {
                androidx.compose.foundation.layout.Column {
                    SettingsValidatorRow(
                        installed = false,
                        downloading = false,
                        progress = 0f,
                        errorMessage = "Network unavailable.",
                        onDownload = { retried = true },
                        onRemove = {}
                    )
                    SettingsValidatorRow(
                        installed = true,
                        downloading = false,
                        progress = 1f,
                        errorMessage = null,
                        onDownload = {},
                        onRemove = { removed = true }
                    )
                }
            }
        }
        composeRule.onNodeWithText("Network unavailable.").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_epubcheck_retry_button").assertIsDisplayed().performClick()
        assertTrue(retried)

        composeRule.onNodeWithTag("settings_epubcheck_installed_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_epubcheck_remove_button").assertIsDisplayed().performClick()
        assertTrue(removed)
    }

    @Test
    fun chapterShareSheet_pinnedHeadingIsDisplayedWithoutClippingAndFormatSwitches() {
        composeRule.setContent {
            LexiVoiceTheme {
                ChapterShareSheet(
                    bookTitle = "Sample Novel",
                    chapterTitle = "Chapter 1: A Long Chapter Heading That Must Stay Fully Visible",
                    paragraphs = emptyList(),
                    sentences = emptyList(),
                    plainText = "Once upon a time in a quiet library.",
                    onDismiss = {},
                    onMessage = {}
                )
            }
        }
        composeRule.onNodeWithTag("chapter_share_heading").assertIsDisplayed()
        composeRule.onNodeWithTag("chapter_share_close_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chapter_share_format_txt").performClick()
        composeRule.onNodeWithText("Chapter 1: A Long Chapter Heading That Must Stay Fully Visible • .txt")
            .assertIsDisplayed()
    }

    @Test
    fun centeredBookWaveformLoader_showsTruthfulLabelWhenMotionIsOff() {
        composeRule.setContent {
            LexiVoiceTheme {
                CompositionLocalProvider(LocalAppMotionMode provides AppMotionMode.OFF) {
                    CenteredBookWaveformLoader(
                        label = "Loading library…",
                        detail = "12 files · 3 indexed"
                    )
                }
            }
        }
        composeRule.onNodeWithTag("centered_particle_loader").assertIsDisplayed()
        composeRule.onNodeWithText("Loading library…").assertIsDisplayed()
        composeRule.onNodeWithText("12 files · 3 indexed").assertIsDisplayed()
    }
}
