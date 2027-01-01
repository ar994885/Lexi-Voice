package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.db.BookEntity
import com.example.data.prefs.ReaderFooterSettings
import com.example.data.prefs.ReaderFooterSlot
import com.example.ui.components.ReaderFooterControls
import com.example.ui.components.ReaderStatusFooter
import com.example.ui.screens.LibraryContinueAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3ComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun continueActionDisabledWithHintWhenNoBookOpened() {
        var openedId: Long? = null
        composeRule.setContent {
            LibraryContinueAction(
                continueBook = null,
                onContinue = { openedId = it }
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_continue_button").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("library_continue_hint").assertIsDisplayed()
        assertEquals(null, openedId)
    }

    @Test
    fun continueActionOpensNewestBookId() {
        var openedId: Long? = null
        val latest = BookEntity(
            id = 42L,
            fileKey = "k42",
            folderKey = "",
            isDirectPath = true,
            title = "Latest Book",
            author = "Author",
            lastOpenedAt = 123456L
        )
        composeRule.setContent {
            LibraryContinueAction(
                continueBook = latest,
                onContinue = { openedId = it }
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_continue_button").assertIsEnabled().performClick()
        assertEquals(42L, openedId)
    }

    @Test
    fun footerPickersStayActiveWhenDisabledAndResetToLeft() {
        var settings by mutableStateOf(
            ReaderFooterSettings(
                enabled = true,
                title = false,
                chapterPages = true,
                bookProgress = true
            )
        )
        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ReaderFooterControls(settings = settings) { transform ->
                    settings = transform(settings)
                }
            }
        }
        composeRule.waitForIdle()

        // Title is OFF, yet its slot picker remains active to pre-configure placement.
        composeRule.onNodeWithTag("footer_slot_title_right").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(ReaderFooterSlot.RIGHT, settings.titleSlot)
        assertEquals(false, settings.title)

        // Move enabled chapter pages to center and verify preview updates immediately.
        composeRule.onNodeWithTag("footer_slot_chapter_pages_center").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(ReaderFooterSlot.CENTER, settings.chapterPagesSlot)
        composeRule.onNodeWithTag("reader_footer_slot_center").performScrollTo().assertIsDisplayed()

        // Reset restores defaults + LEFT for all items.
        composeRule.onNodeWithTag("footer_reset_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ReaderFooterSettings(), settings)
    }

    @Test
    fun footerPhysicalEdgesDoNotFlipUnderRtlAndDoNotOverlap() {
        val settings = ReaderFooterSettings(
            enabled = true,
            title = true,
            chapterPages = true,
            bookProgress = true,
            titleSlot = ReaderFooterSlot.LEFT,
            chapterPagesSlot = ReaderFooterSlot.CENTER,
            bookProgressSlot = ReaderFooterSlot.RIGHT,
            margin = 16
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                ReaderStatusFooter(
                    settings = settings,
                    title = "Current chapter",
                    chapterIndex = 1,
                    chapterCount = 10,
                    chapterRatio = 0.5f,
                    currentPage = 2,
                    totalPages = 9,
                    pagesKnown = true,
                    background = Color.White,
                    foreground = Color.Black,
                    preview = true
                )
            }
        }
        composeRule.waitForIdle()

        val footerBounds = composeRule.onNodeWithTag("reader_running_footer").getUnclippedBoundsInRoot()
        val leftBounds = composeRule.onNodeWithTag("reader_footer_slot_left").getUnclippedBoundsInRoot()
        val centerBounds = composeRule.onNodeWithTag("reader_footer_slot_center").getUnclippedBoundsInRoot()
        val rightBounds = composeRule.onNodeWithTag("reader_footer_slot_right").getUnclippedBoundsInRoot()

        assertEquals(24.dp, footerBounds.bottom - footerBounds.top)
        assertTrue(
            "Expected left slot (${leftBounds.right}) before center (${centerBounds.left})",
            leftBounds.right <= centerBounds.left
        )
        assertTrue(
            "Expected center slot (${centerBounds.right}) before right (${rightBounds.left})",
            centerBounds.right <= rightBounds.left
        )
    }
}
