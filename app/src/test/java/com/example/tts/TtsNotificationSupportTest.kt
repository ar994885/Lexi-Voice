package com.example.tts

import com.example.ui.screens.SETTINGS_SEARCH_CATALOG
import com.example.ui.screens.SettingsGroupId
import com.example.ui.screens.SettingsRowId
import com.example.ui.screens.SettingsSearchCapabilities
import com.example.ui.screens.filterSettingsRows
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TtsNotificationSupportTest {
    @Test fun teardownPolicyPreservesActivePlaybackAndClearsPausedOrIdle() {
        assertFalse(TtsTeardownPolicy.shouldTeardownOnTaskRemoved(isPlaying = true, isActive = true))
        assertTrue(TtsTeardownPolicy.shouldTeardownOnTaskRemoved(isPlaying = false, isActive = true))
        assertTrue(TtsTeardownPolicy.shouldTeardownOnTaskRemoved(isPlaying = false, isActive = false))

        assertFalse(TtsTeardownPolicy.shouldTeardownOnDismissPaused(isPlaying = true))
        assertTrue(TtsTeardownPolicy.shouldTeardownOnDismissPaused(isPlaying = false))
    }

    @Test fun coverPolicyGuardsActiveBookAndRejectsStaleOrScratchpad() {
        assertTrue(
            TtsNotificationCoverPolicy.shouldResolveBookCover(
                preferenceEnabled = true,
                isActive = true,
                sourceType = TtsSourceType.BOOK,
                bookId = 42L
            )
        )
        assertFalse(
            TtsNotificationCoverPolicy.shouldResolveBookCover(
                preferenceEnabled = false,
                isActive = true,
                sourceType = TtsSourceType.BOOK,
                bookId = 42L
            )
        )
        assertFalse(
            TtsNotificationCoverPolicy.shouldResolveBookCover(
                preferenceEnabled = true,
                isActive = true,
                sourceType = TtsSourceType.SCRATCHPAD,
                bookId = 42L
            )
        )
        assertFalse(
            TtsNotificationCoverPolicy.shouldResolveBookCover(
                preferenceEnabled = true,
                isActive = false,
                sourceType = TtsSourceType.BOOK,
                bookId = 42L
            )
        )
        assertFalse(
            TtsNotificationCoverPolicy.shouldResolveBookCover(
                preferenceEnabled = true,
                isActive = true,
                sourceType = TtsSourceType.BOOK,
                bookId = -1L
            )
        )

        val stateBookB = TtsPlaybackState(
            isActive = true,
            isPlaying = true,
            sourceType = TtsSourceType.BOOK,
            bookId = 99L
        )
        // Late cover load from book A (42) must NOT overwrite book B (99).
        assertFalse(
            TtsNotificationCoverPolicy.shouldApplyLoadedCover(
                requestedBookId = 42L,
                activePreferenceEnabled = true,
                isTearingDown = false,
                currentState = stateBookB
            )
        )
        assertTrue(
            TtsNotificationCoverPolicy.shouldApplyLoadedCover(
                requestedBookId = 99L,
                activePreferenceEnabled = true,
                isTearingDown = false,
                currentState = stateBookB
            )
        )
        assertFalse(
            TtsNotificationCoverPolicy.shouldApplyLoadedCover(
                requestedBookId = 99L,
                activePreferenceEnabled = false,
                isTearingDown = false,
                currentState = stateBookB
            )
        )
        assertFalse(
            TtsNotificationCoverPolicy.shouldApplyLoadedCover(
                requestedBookId = 99L,
                activePreferenceEnabled = true,
                isTearingDown = true,
                currentState = stateBookB
            )
        )
    }

    @Test fun coverDownsamplingAndMissingFileFallbackAreSafe() {
        assertEquals(1, TtsNotificationCoverPolicy.computeInSampleSize(400, 300, 512))
        assertEquals(2, TtsNotificationCoverPolicy.computeInSampleSize(1000, 800, 512))
        assertEquals(4, TtsNotificationCoverPolicy.computeInSampleSize(2000, 1500, 512))
        assertEquals(1, TtsNotificationCoverPolicy.computeInSampleSize(0, -1, 512))

        assertNull(TtsNotificationCoverPolicy.decodeDownsampledCoverBitmap(null))
        assertNull(TtsNotificationCoverPolicy.decodeDownsampledCoverBitmap(""))
        val missing = File(System.getProperty("java.io.tmpdir"), "nonexistent_cover_${System.nanoTime()}.jpg")
        assertNull(TtsNotificationCoverPolicy.decodeDownsampledCoverBitmap(missing.absolutePath))
    }

    @Test fun settingsSearchFindsTtsNotificationCoverByAliases() {
        val caps = SettingsSearchCapabilities(
            hasAllFilesScan = false,
            epubCheckEnabled = false,
            inAppUpdaterEnabled = false,
            hasSavedExportFolders = false
        )
        val entry = SETTINGS_SEARCH_CATALOG.firstOrNull { it.id == SettingsRowId.TTS_NOTIFICATION_COVER }
        assertNotNull(entry)
        assertEquals(SettingsGroupId.PLAYBACK, entry!!.group)

        for (query in listOf("notification", "cover", "artwork", "lock screen", "tts")) {
            val matched = filterSettingsRows(query, caps)
            assertTrue("Expected query '$query' to match TTS_NOTIFICATION_COVER", SettingsRowId.TTS_NOTIFICATION_COVER in matched)
        }
    }

    @Test fun staleTransportActionsRejectedAndValidPausedResumeAllowed() {
        assertTrue(
            TtsTeardownPolicy.canHandleTransportAction(
                isActive = true,
                isPlaying = false,
                isTearingDown = false,
                stoppedCleanly = false
            )
        )
        assertTrue(
            TtsTeardownPolicy.canHandleTransportAction(
                isActive = true,
                isPlaying = true,
                isTearingDown = false,
                stoppedCleanly = false
            )
        )
        assertFalse(
            TtsTeardownPolicy.canHandleTransportAction(
                isActive = true,
                isPlaying = false,
                isTearingDown = true,
                stoppedCleanly = false
            )
        )
        assertFalse(
            TtsTeardownPolicy.canHandleTransportAction(
                isActive = true,
                isPlaying = false,
                isTearingDown = false,
                stoppedCleanly = true
            )
        )
        assertFalse(
            TtsTeardownPolicy.canHandleTransportAction(
                isActive = false,
                isPlaying = false,
                isTearingDown = false,
                stoppedCleanly = false
            )
        )
    }

    @Test fun pausedBookAFlushNeverOverwritesNewlyOpenedBookB() {
        val pausedBookA = TtsPlaybackState(
            isActive = true,
            isPlaying = false,
            sourceType = TtsSourceType.BOOK,
            bookId = 101L,
            chapterIndex = 4,
            chapterCount = 20,
            sentenceIndex = 37
        )
        val openedBookBContent = TtsSessionContent(
            bookId = 202L,
            bookTitle = "Book B",
            bookAuthor = "Author B",
            fileKey = "/books/b.epub",
            isDirectPath = true,
            chapters = emptyList(),
            currentChapterIndex = 0,
            paragraphs = emptyList(),
            sentences = emptyList()
        )
        val target = TtsTeardownPolicy.resolveProgressFlushTarget(pausedBookA, openedBookBContent)
        assertNotNull(target)
        assertEquals(101L, target!!.bookId)
        assertEquals(4, target.chapterIndex)
        assertEquals(37, target.sentenceIndex)
        assertEquals(20, target.totalChapters)

        // Inactive or scratchpad state never writes book progress.
        assertNull(
            TtsTeardownPolicy.resolveProgressFlushTarget(
                pausedBookA.copy(isActive = false),
                openedBookBContent
            )
        )
        assertNull(
            TtsTeardownPolicy.resolveProgressFlushTarget(
                pausedBookA.copy(sourceType = TtsSourceType.SCRATCHPAD),
                openedBookBContent
            )
        )
    }
}
