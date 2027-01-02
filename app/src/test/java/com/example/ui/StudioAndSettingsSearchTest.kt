package com.example.ui

import com.example.data.db.BookEntity
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.ui.screens.SettingsRowId
import com.example.ui.screens.SettingsSearchCapabilities
import com.example.ui.screens.countGlobalSpeechRules
import com.example.ui.screens.filterSettingsRows
import com.example.ui.screens.filterStudioBooks
import com.example.ui.screens.formatStudioBookMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioAndSettingsSearchTest {

    private fun makeBook(
        id: Long,
        title: String,
        author: String = "Author $id",
        chapterCount: Int = 10
    ) = BookEntity(
        id = id,
        fileKey = "file_$id",
        folderKey = "folder_main",
        isDirectPath = false,
        title = title,
        author = author,
        chapterCount = chapterCount
    )

    private val proCapsWithFolders = SettingsSearchCapabilities(
        hasAllFilesScan = true,
        epubCheckEnabled = true,
        inAppUpdaterEnabled = true,
        hasSavedExportFolders = true
    )

    private val fossCapsNoFolders = SettingsSearchCapabilities(
        hasAllFilesScan = false,
        epubCheckEnabled = false,
        inAppUpdaterEnabled = false,
        hasSavedExportFolders = false
    )

    // --- Task 07A ---

    @Test
    fun filterStudioBooks_handles250Books_caseInsensitiveTrimmedAndClear() {
        val books = (1L..250L).map { i ->
            when (i) {
                120L -> makeBook(i, "Dune Messiah", "Frank Herbert", chapterCount = 42)
                200L -> makeBook(i, "Children of Dune", "Frank Herbert", chapterCount = 55)
                else -> makeBook(i, "Novel #$i", "Writer $i", chapterCount = 12)
            }
        }

        assertEquals(250, filterStudioBooks(books, "").size)
        assertEquals(250, filterStudioBooks(books, "   ").size)

        val byTitle = filterStudioBooks(books, "  dune  ")
        assertEquals(listOf(120L, 200L), byTitle.map { it.id })

        val byAuthor = filterStudioBooks(books, "HERBERT")
        assertEquals(listOf(120L, 200L), byAuthor.map { it.id })

        val noMatch = filterStudioBooks(books, "zzzz-no-such-book")
        assertTrue(noMatch.isEmpty())
    }

    @Test
    fun formatStudioBookMeta_omitsZeroChapterCount() {
        assertEquals("Frank Herbert • 42 chapters", formatStudioBookMeta("Frank Herbert", 42))
        assertEquals("Jane Doe • 1 chapter", formatStudioBookMeta("Jane Doe", 1))
        assertEquals("Unknown Author", formatStudioBookMeta("Unknown Author", 0))
        assertEquals("7 chapters", formatStudioBookMeta("", 7))
        assertEquals("", formatStudioBookMeta("  ", 0))
    }

    @Test
    fun countGlobalSpeechRules_excludesBookScopedAndDisplayTerms() {
        val rules = listOf(
            PronunciationRuleEntity(findText = "a", replaceWith = "b", scope = PronunciationScope.GLOBAL, kind = "TTS"),
            PronunciationRuleEntity(findText = "c", replaceWith = "d", scope = PronunciationScope.GLOBAL, kind = "TTS", isEnabled = false),
            PronunciationRuleEntity(findText = "e", replaceWith = "f", scope = PronunciationScope.GLOBAL, kind = "TERM"),
            PronunciationRuleEntity(findText = "g", replaceWith = "h", scope = PronunciationScope.BOOK, bookId = 1L, kind = "TTS"),
            PronunciationRuleEntity(findText = "i", replaceWith = "j", scope = PronunciationScope.BOOK, bookId = 1L, kind = "TERM")
        )

        assertEquals(2, countGlobalSpeechRules(rules))
    }

    // --- Task 07B ---

    @Test
    fun filterSettingsRows_fontSizeAndLineSpacing_returnOnlyReaderDisplayGuide() {
        assertEquals(
            setOf(SettingsRowId.READER_DISPLAY_GUIDE),
            filterSettingsRows("font size", proCapsWithFolders)
        )
        assertEquals(
            setOf(SettingsRowId.READER_DISPLAY_GUIDE),
            filterSettingsRows("  LINE SPACING ", proCapsWithFolders)
        )
    }

    @Test
    fun filterSettingsRows_volumeMatchesVolumeKeysOnly() {
        assertEquals(
            setOf(SettingsRowId.VOLUME_KEYS),
            filterSettingsRows("volume", proCapsWithFolders)
        )
    }

    @Test
    fun filterSettingsRows_compactAndBackupMatchExactRows() {
        assertEquals(
            setOf(SettingsRowId.UI_DENSITY),
            filterSettingsRows("compact", proCapsWithFolders)
        )
        assertEquals(
            setOf(
                SettingsRowId.BACKUP_RESTORE,
                SettingsRowId.AUTO_BACKUP,
                SettingsRowId.HELP_PERMISSIONS_TOUR
            ),
            filterSettingsRows("backup", proCapsWithFolders)
        )
    }

    @Test
    fun filterSettingsRows_voiceMatchesVoiceAndEngineRows() {
        val matches = filterSettingsRows("voice", proCapsWithFolders)
        assertTrue(SettingsRowId.VOICE_AND_ENGINE in matches)
        assertTrue(SettingsRowId.SPEECH_ENGINES in matches)
        assertFalse(SettingsRowId.REWIND_SECONDS in matches)
        assertFalse(SettingsRowId.ABOUT in matches)
    }

    @Test
    fun filterSettingsRows_validatorRespectsFossCapability() {
        assertEquals(
            setOf(SettingsRowId.VALIDATOR),
            filterSettingsRows("validator", proCapsWithFolders)
        )
        assertTrue(filterSettingsRows("validator", fossCapsNoFolders).isEmpty())
    }

    @Test
    fun filterSettingsRows_folderShowsProductionEmptyGuidanceWhenNoFoldersSaved() {
        val withFolders = filterSettingsRows("folder", proCapsWithFolders)
        assertTrue(SettingsRowId.SHOW_LIBRARY_FOLDERS in withFolders)
        assertTrue(SettingsRowId.BOOK_FOLDERS in withFolders)
        assertTrue(SettingsRowId.SAVED_EXPORT_FOLDERS in withFolders)
        assertFalse(SettingsRowId.PRODUCTION_EMPTY_GUIDANCE in withFolders)

        val withoutFolders = filterSettingsRows("folder", fossCapsNoFolders)
        assertTrue(SettingsRowId.SHOW_LIBRARY_FOLDERS in withoutFolders)
        assertTrue(SettingsRowId.BOOK_FOLDERS in withoutFolders)
        assertTrue(SettingsRowId.PRODUCTION_EMPTY_GUIDANCE in withoutFolders)
        assertFalse(SettingsRowId.SAVED_EXPORT_FOLDERS in withoutFolders)
        assertFalse(SettingsRowId.PERM_ALL_FILES in withoutFolders)
    }

    @Test
    fun filterSettingsRows_blankQueryRespectsEditionFlagsAndEmptyProduction() {
        val pro = filterSettingsRows("", proCapsWithFolders)
        assertTrue(SettingsRowId.PERM_ALL_FILES in pro)
        assertTrue(SettingsRowId.VALIDATOR in pro)
        assertTrue(SettingsRowId.CHECK_UPDATES in pro)
        assertTrue(SettingsRowId.SAVED_EXPORT_FOLDERS in pro)
        assertFalse(SettingsRowId.PRODUCTION_EMPTY_GUIDANCE in pro)
        assertTrue(SettingsRowId.BOOK_FOLDERS in pro)

        val foss = filterSettingsRows("", fossCapsNoFolders)
        assertFalse(SettingsRowId.PERM_ALL_FILES in foss)
        assertFalse(SettingsRowId.VALIDATOR in foss)
        assertFalse(SettingsRowId.CHECK_UPDATES in foss)
        assertFalse(SettingsRowId.SAVED_EXPORT_FOLDERS in foss)
        assertFalse(SettingsRowId.PRODUCTION_EMPTY_GUIDANCE in foss)
        assertTrue(SettingsRowId.BOOK_FOLDERS in foss)
    }

    @Test
    fun filterSettingsRows_playbackGroupFallbackMatchesChildren() {
        assertEquals(
            setOf(
                SettingsRowId.REWIND_SECONDS,
                SettingsRowId.FORWARD_SECONDS,
                SettingsRowId.TTS_NOTIFICATION_COVER
            ),
            filterSettingsRows("playback", proCapsWithFolders)
        )
    }

    @Test
    fun filterSettingsRows_unmatchedQueryReturnsEmptySet() {
        assertTrue(filterSettingsRows("xyznonexistent", proCapsWithFolders).isEmpty())
    }
}
