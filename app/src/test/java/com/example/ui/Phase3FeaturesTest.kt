package com.example.ui

import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.ReaderToolbarAction
import com.example.data.prefs.ReaderToolbarSettings
import com.example.epub.ReaderParagraph
import com.example.epub.ReaderSentence
import com.example.ui.components.ChapterShareFormat
import com.example.ui.components.ChapterSharePromptPreset
import com.example.ui.components.buildChapterShareDocument
import com.example.ui.components.buildCombinedClipboardText
import com.example.ui.components.countWords
import com.example.ui.components.escapeHtml
import com.example.ui.components.estimateTokens
import com.example.ui.components.formatShareByteSize
import com.example.ui.components.isKnownAiPackage
import com.example.ui.components.resolvePromptText
import com.example.ui.components.sanitizeShareFileName
import com.example.ui.screens.SettingsPageId
import com.example.ui.screens.SettingsRowId
import com.example.ui.screens.SettingsSearchCapabilities
import com.example.ui.screens.filterSettingsRows
import com.example.ui.screens.searchSettingsDescriptors
import com.example.ui.screens.settingsPageForRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3FeaturesTest {

    private val caps = SettingsSearchCapabilities(
        hasAllFilesScan = true,
        epubCheckEnabled = true,
        inAppUpdaterEnabled = true,
        hasSavedExportFolders = true
    )

    @Test
    fun appMotionMode_parsesSafelyAndDefaultsToFull() {
        assertEquals(AppMotionMode.FULL, AppMotionMode.fromStored(null))
        assertEquals(AppMotionMode.FULL, AppMotionMode.fromStored("unknown"))
        assertEquals(AppMotionMode.REDUCED, AppMotionMode.fromStored("reduced"))
        assertEquals(AppMotionMode.OFF, AppMotionMode.fromStored("OFF"))
    }

    @Test
    fun nestedSettings_mapsEveryNewRowToExpectedPageAndSearchesByAlias() {
        assertEquals(SettingsPageId.APPEARANCE_AND_MOTION, settingsPageForRow(SettingsRowId.APP_MOTION))
        assertEquals(SettingsPageId.APPEARANCE_AND_MOTION, settingsPageForRow(SettingsRowId.TOUCH_VIBRATION))
        assertEquals(SettingsPageId.VOICES_AND_ENGINES, settingsPageForRow(SettingsRowId.SPEECH_ENGINES))
        assertEquals(SettingsPageId.VOICES_AND_ENGINES, settingsPageForRow(SettingsRowId.VOICE_AND_ENGINE))
        assertEquals(SettingsPageId.BACKUP_AND_RESTORE, settingsPageForRow(SettingsRowId.AUTO_BACKUP))
        assertEquals(SettingsPageId.HELP_AND_TOURS, settingsPageForRow(SettingsRowId.HELP_PERMISSIONS_TOUR))
        assertEquals(SettingsPageId.HELP_AND_TOURS, settingsPageForRow(SettingsRowId.HELP_EXPORT_AUDIO_TOUR))
        assertEquals(SettingsPageId.HELP_AND_TOURS, settingsPageForRow(SettingsRowId.HELP_EXPORT_EPUB_TOUR))
        assertEquals(SettingsPageId.HELP_AND_TOURS, settingsPageForRow(SettingsRowId.HELP_EDIT_TERMS_TOUR))
        assertEquals(SettingsPageId.HELP_AND_TOURS, settingsPageForRow(SettingsRowId.HELP_PRONUNCIATION_TOUR))

        val motionHits = filterSettingsRows("animation", caps)
        assertTrue(SettingsRowId.APP_MOTION in motionHits)
        val hapticHits = filterSettingsRows("haptic", caps)
        assertTrue(SettingsRowId.TOUCH_VIBRATION in hapticHits)
        val tourHits = searchSettingsDescriptors("walkthrough", caps).map { it.id }.toSet()
        assertTrue(SettingsRowId.HELP_PERMISSIONS_TOUR in tourHits)
        assertTrue(SettingsRowId.HELP_EXPORT_AUDIO_TOUR in tourHits)
        assertTrue(SettingsRowId.HELP_EXPORT_EPUB_TOUR in tourHits)
        assertTrue(SettingsRowId.HELP_EDIT_TERMS_TOUR in tourHits)
        assertTrue(SettingsRowId.HELP_PRONUNCIATION_TOUR in tourHits)
    }

    @Test
    fun readerToolbar_shareChapterLivesInMenuOnlyByDefault() {
        val defaults = ReaderToolbarSettings()
        assertTrue(ReaderToolbarAction.SHARE_CHAPTER in defaults.menuOnly())
        assertFalse(ReaderToolbarAction.SHARE_CHAPTER in defaults.top)
        assertFalse(ReaderToolbarAction.SHARE_CHAPTER in defaults.bottom)
    }

    @Test
    fun chapterShare_escapesHtmlAndPreservesReadingOrder() {
        val paragraphs = listOf(
            ReaderParagraph(
                index = 1,
                text = "First <script>alert(1)</script> & \"quote\" 'apos'.",
                isHeading = false,
                sentences = emptyList()
            ),
            ReaderParagraph(
                index = 0,
                text = "Section Heading",
                isHeading = true,
                headingLevel = 2,
                sentences = emptyList()
            )
        )

        val htmlDoc = buildChapterShareDocument(
            bookTitle = "A & B <Book>",
            chapterTitle = "Chapter 1: \"Test\"",
            paragraphs = paragraphs,
            sentences = emptyList(),
            plainText = "",
            format = ChapterShareFormat.HTML
        )
        assertTrue(htmlDoc.body.contains("<h1>Chapter 1: &quot;Test&quot;</h1>"))
        assertTrue(htmlDoc.body.contains("<em>A &amp; B &lt;Book&gt;</em>"))
        assertTrue(htmlDoc.body.contains("<h2>Section Heading</h2>"))
        assertTrue(htmlDoc.body.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(htmlDoc.body.contains("<script>"))
        assertTrue(htmlDoc.body.indexOf("Section Heading") < htmlDoc.body.indexOf("First"))
        assertTrue(htmlDoc.fileName.endsWith(".html"))

        val mdDoc = buildChapterShareDocument(
            bookTitle = "My Book",
            chapterTitle = "Chapter One",
            paragraphs = paragraphs,
            sentences = emptyList(),
            plainText = "",
            format = ChapterShareFormat.MD
        )
        assertTrue(mdDoc.body.startsWith("# Chapter One"))
        assertTrue(mdDoc.body.contains("## Section Heading"))
        assertTrue(mdDoc.fileName.endsWith(".md"))

        val txtDoc = buildChapterShareDocument(
            bookTitle = "My Book",
            chapterTitle = "Chapter One",
            paragraphs = emptyList(),
            sentences = listOf(
                ReaderSentence(globalIndex = 2, paragraphIndex = 0, startInParagraph = 0, endInParagraph = 7, text = "Second."),
                ReaderSentence(globalIndex = 1, paragraphIndex = 0, startInParagraph = 0, endInParagraph = 6, text = "First.")
            ),
            plainText = "",
            format = ChapterShareFormat.TXT
        )
        assertTrue(txtDoc.body.indexOf("First.") < txtDoc.body.indexOf("Second."))
        assertTrue(txtDoc.fileName.endsWith(".txt"))

        val plainDoc = buildChapterShareDocument(
            bookTitle = "My Book",
            chapterTitle = "Chapter One",
            paragraphs = emptyList(),
            sentences = emptyList(),
            plainText = "Para one.\n\nPara two.",
            format = ChapterShareFormat.TEXT
        )
        assertFalse(plainDoc.format.isFileAttachment)
        assertEquals(4, plainDoc.wordCount)
        assertTrue(plainDoc.estimatedTokens > 0)
        assertTrue(plainDoc.byteSize > 0)
    }

    @Test
    fun chapterShare_presetsClipboardAndAiDetection() {
        assertEquals(7, ChapterSharePromptPreset.entries.size)
        assertEquals("", resolvePromptText(ChapterSharePromptPreset.NONE, "ignored"))
        assertEquals("My custom", resolvePromptText(ChapterSharePromptPreset.CUSTOM, "  My custom  "))
        assertTrue(resolvePromptText(ChapterSharePromptPreset.SUMMARIZE, "").isNotBlank())
        assertTrue(resolvePromptText(ChapterSharePromptPreset.RETRANSLATE, "").isNotBlank())
        assertTrue(resolvePromptText(ChapterSharePromptPreset.FIX_GRAMMAR, "").isNotBlank())
        assertTrue(resolvePromptText(ChapterSharePromptPreset.EXPLAIN, "").isNotBlank())
        assertTrue(resolvePromptText(ChapterSharePromptPreset.GLOSSARY, "").isNotBlank())

        val doc = buildChapterShareDocument("Book", "Ch 1", emptyList(), emptyList(), "Hello world", ChapterShareFormat.TEXT)
        assertEquals("Prompt!\n\n---\n\n${doc.body}", buildCombinedClipboardText(doc, "Prompt!"))
        assertEquals(doc.body, buildCombinedClipboardText(doc, "   "))

        assertTrue(isKnownAiPackage("com.openai.chatgpt"))
        assertTrue(isKnownAiPackage("com.anthropic.claude"))
        assertTrue(isKnownAiPackage("com.google.android.apps.bard"))
        assertFalse(isKnownAiPackage("com.android.messaging"))

        assertEquals("a-b-c.md", sanitizeShareFileName("A / B : C!!", "md"))
        assertEquals("chapter.html", sanitizeShareFileName("???", "html"))
        assertEquals(0, countWords("   "))
        assertEquals(0, estimateTokens(""))
        assertEquals("512 B", formatShareByteSize(512))
        assertEquals("2.0 KB", formatShareByteSize(2048))
        assertEquals("&lt;b&gt;&amp;&quot;&#39;&lt;/b&gt;", escapeHtml("<b>&\"'</b>"))
    }
}
