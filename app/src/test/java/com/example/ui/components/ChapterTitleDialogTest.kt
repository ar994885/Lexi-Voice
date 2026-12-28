package com.example.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChapterTitleDialogTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun chapterTitleDialog_usesMp3OnlyDefaultLabel_withoutM4bWording() {
        composeRule.setContent {
            ChapterTitleDialog(
                initialValue = "Chapter 1",
                onDismiss = {},
                onSave = {}
            )
        }
        composeRule.onNodeWithText("Chapter title (MP3)").assertIsDisplayed()
        composeRule.onNodeWithText("Chapter Title (MP3 & M4B TOC)").assertDoesNotExist()
    }
}
