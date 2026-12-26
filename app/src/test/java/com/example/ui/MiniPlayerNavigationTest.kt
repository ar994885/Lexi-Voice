package com.example.ui

import com.example.overlay.FloatingOverlayState
import com.example.overlay.UnifiedOverlaySource
import com.example.ui.components.MiniPlayerOpenAction
import com.example.ui.components.resolveMiniPlayerOpenAction
import com.example.ui.screens.shouldShowLegacyNowPlayingBanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerNavigationTest {

    @Test
    fun resolveOpenAction_bookTts_returnsExactChapterAndSentence() {
        val state = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.TTS,
            bookId = 42L,
            chapterIndex = 7,
            sentenceIndex = 19,
            isPlaying = false
        )

        assertEquals(
            MiniPlayerOpenAction.OpenReader(bookId = 42L, chapterIndex = 7, sentenceIndex = 19),
            resolveMiniPlayerOpenAction(state)
        )
    }

    @Test
    fun resolveOpenAction_bookTts_clampsNegativeIndicesToZero() {
        val state = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.TTS,
            bookId = 9L,
            chapterIndex = -2,
            sentenceIndex = -5
        )

        assertEquals(
            MiniPlayerOpenAction.OpenReader(bookId = 9L, chapterIndex = 0, sentenceIndex = 0),
            resolveMiniPlayerOpenAction(state)
        )
    }

    @Test
    fun resolveOpenAction_scratchpadTts_returnsQuickListen() {
        val state = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.TTS,
            bookId = -1L,
            chapterIndex = 0,
            sentenceIndex = 3,
            subtitleText = "My clip"
        )

        assertEquals(MiniPlayerOpenAction.OpenQuickListen, resolveMiniPlayerOpenAction(state))
    }

    @Test
    fun resolveOpenAction_audiobook_requiresPositiveAudiobookId() {
        val valid = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.AUDIOBOOK,
            audiobookId = 15L
        )
        val invalid = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.AUDIOBOOK,
            audiobookId = 0L
        )

        assertEquals(MiniPlayerOpenAction.OpenAudiobook(15L), resolveMiniPlayerOpenAction(valid))
        assertEquals(MiniPlayerOpenAction.None, resolveMiniPlayerOpenAction(invalid))
    }

    @Test
    fun resolveOpenAction_none_returnsNone() {
        val state = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.NONE,
            bookId = 42L,
            audiobookId = 15L
        )

        assertEquals(MiniPlayerOpenAction.None, resolveMiniPlayerOpenAction(state))
    }

    @Test
    fun legacyNowPlayingBanner_hiddenOnlyWhenMiniBarShowsSameAudiobook() {
        val sameAudiobook = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.AUDIOBOOK,
            audiobookId = 12L
        )
        val otherAudiobook = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.AUDIOBOOK,
            audiobookId = 99L
        )
        val ttsActive = FloatingOverlayState(
            activeSource = UnifiedOverlaySource.TTS,
            bookId = 42L
        )
        val noneActive = FloatingOverlayState(activeSource = UnifiedOverlaySource.NONE)

        assertFalse(shouldShowLegacyNowPlayingBanner(sameAudiobook, activePlaybackActive = true, activePlaybackAudiobookId = 12L))
        assertTrue(shouldShowLegacyNowPlayingBanner(otherAudiobook, activePlaybackActive = true, activePlaybackAudiobookId = 12L))
        assertTrue(shouldShowLegacyNowPlayingBanner(ttsActive, activePlaybackActive = true, activePlaybackAudiobookId = 12L))
        assertTrue(shouldShowLegacyNowPlayingBanner(noneActive, activePlaybackActive = true, activePlaybackAudiobookId = 12L))
        assertFalse(shouldShowLegacyNowPlayingBanner(ttsActive, activePlaybackActive = false, activePlaybackAudiobookId = 12L))
        assertFalse(shouldShowLegacyNowPlayingBanner(ttsActive, activePlaybackActive = true, activePlaybackAudiobookId = 0L))
    }
}
