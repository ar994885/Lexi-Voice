package com.example.audiobook

import com.example.tts.SleepTimerMode
import com.example.tts.TtsEngineCatalog
import com.example.tts.TtsEngineOption
import com.example.tts.TtsLanguageOption
import com.example.tts.TtsPlaybackState
import com.example.tts.TtsSourceType
import com.example.tts.TtsVoiceOption
import com.example.ui.screens.resolveQuickListenDockState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Pure JVM regression tests for Phase C pure policies:
 * - C1: M4bArtworkPolicy cover validation & generation fencing
 * - C2: MapTranscriptBuilder capability separation, grouping, seek timestamps & glow resolution
 * - C4: TtsPlaybackState cleanup & Quick Listen dock state resolution
 */
class PhaseCPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- C1: M4bArtworkPolicy ---

    @Test
    fun c1_validateCoverPath_rejectsNullBlankLiteralNullMissingAndEmpty() {
        val emptyFile = tempFolder.newFile("empty.jpg")
        assertEquals(0L, emptyFile.length())
        val missingPath = File(tempFolder.root, "does_not_exist.jpg").absolutePath

        val validFile = tempFolder.newFile("valid.jpg")
        validFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))

        assertNull(M4bArtworkPolicy.validateCoverPath(null))
        assertNull(M4bArtworkPolicy.validateCoverPath(""))
        assertNull(M4bArtworkPolicy.validateCoverPath("   "))
        assertNull(M4bArtworkPolicy.validateCoverPath("null"))
        assertNull(M4bArtworkPolicy.validateCoverPath(" null "))
        assertNull(M4bArtworkPolicy.validateCoverPath(missingPath))
        assertNull(M4bArtworkPolicy.validateCoverPath(emptyFile.absolutePath))

        assertEquals(validFile.absolutePath, M4bArtworkPolicy.validateCoverPath(validFile.absolutePath))
        assertEquals(validFile.absolutePath, M4bArtworkPolicy.validateCoverPath("  ${validFile.absolutePath}  "))
    }

    @Test
    fun c1_shouldApplyDecodedArtwork_fencesByGenerationAndBookId() {
        // Matching generation and positive bookId succeeds.
        assertTrue(
            M4bArtworkPolicy.shouldApplyDecodedArtwork(
                requestedGeneration = 4L,
                currentGeneration = 4L,
                requestedBookId = 102L,
                currentBookId = 102L
            )
        )

        // A -> B -> C -> B fast-switch: earlier B (gen 1) must NOT overwrite later B (gen 4).
        assertFalse(
            M4bArtworkPolicy.shouldApplyDecodedArtwork(
                requestedGeneration = 1L,
                currentGeneration = 4L,
                requestedBookId = 101L,
                currentBookId = 101L
            )
        )

        // Same generation but wrong bookId rejected.
        assertFalse(
            M4bArtworkPolicy.shouldApplyDecodedArtwork(
                requestedGeneration = 4L,
                currentGeneration = 4L,
                requestedBookId = 101L,
                currentBookId = 102L
            )
        )

        // Unloaded / cleared session (bookId <= 0) always rejected.
        assertFalse(
            M4bArtworkPolicy.shouldApplyDecodedArtwork(
                requestedGeneration = 4L,
                currentGeneration = 4L,
                requestedBookId = 0L,
                currentBookId = 0L
            )
        )
    }

    // --- C2: MapTranscriptBuilder ---

    @Test
    fun c2_classifyCapabilities_separatesEpubTranscriptAndTimings() {
        val timingOnlySeg = SyncAlignmentSegment(
            chapterIndex = 0,
            sentenceIndex = 0,
            text = "   ",
            startMs = 0L,
            endMs = 1500L
        )
        val textSeg = SyncAlignmentSegment(
            chapterIndex = 0,
            sentenceIndex = 0,
            text = "It was a bright cold day in April.",
            startMs = 0L,
            endMs = 2500L
        )

        val empty = MapTranscriptBuilder.classifyCapabilities(
            hasReadableLocalEpub = false,
            segments = emptyList()
        )
        assertFalse(empty.hasReadableLocalEpub)
        assertFalse(empty.hasTranscript)
        assertFalse(empty.hasSyncTimings)
        assertFalse(empty.canShowReadAlong)
        assertFalse(empty.hasSyncedEpub)

        val timingOnly = MapTranscriptBuilder.classifyCapabilities(
            hasReadableLocalEpub = false,
            segments = listOf(timingOnlySeg)
        )
        assertFalse(timingOnly.hasReadableLocalEpub)
        assertFalse(timingOnly.hasTranscript)
        assertTrue(timingOnly.hasSyncTimings)
        assertFalse(timingOnly.canShowReadAlong)

        val mapOnly = MapTranscriptBuilder.classifyCapabilities(
            hasReadableLocalEpub = false,
            segments = listOf(textSeg)
        )
        assertFalse(mapOnly.hasReadableLocalEpub)
        assertTrue(mapOnly.hasTranscript)
        assertTrue(mapOnly.hasSyncTimings)
        assertTrue(mapOnly.canShowReadAlong)
        assertFalse(mapOnly.hasSyncedEpub)

        val fullSyncedEpub = MapTranscriptBuilder.classifyCapabilities(
            hasReadableLocalEpub = true,
            segments = listOf(textSeg)
        )
        assertTrue(fullSyncedEpub.hasReadableLocalEpub)
        assertTrue(fullSyncedEpub.hasTranscript)
        assertTrue(fullSyncedEpub.hasSyncTimings)
        assertTrue(fullSyncedEpub.canShowReadAlong)
        assertTrue(fullSyncedEpub.hasSyncedEpub)
    }

    @Test
    fun c2_buildChapterTranscript_groupsByParagraphIndexAndPreservesSeekTimestamps() {
        val segs = listOf(
            SyncAlignmentSegment(0, 0, "First sentence.", 100L, 1100L, paragraphIndex = 0),
            SyncAlignmentSegment(0, 1, "Second sentence.", 1200L, 2200L, paragraphIndex = 0),
            SyncAlignmentSegment(0, 2, "   ", 2300L, 2600L, paragraphIndex = 0), // blank skipped
            SyncAlignmentSegment(0, 3, "Next paragraph starts here.", 3000L, 4500L, paragraphIndex = 1),
            SyncAlignmentSegment(1, 0, "Different chapter.", 5000L, 6000L, paragraphIndex = 0)
        )

        val result = MapTranscriptBuilder.buildChapterTranscript(0, "Chapter One", segs)
        assertNotNull(result)
        result!!

        assertEquals(2, result.payload.paragraphs.size)
        assertEquals("First sentence. Second sentence.", result.payload.paragraphs[0].text)
        assertEquals("Next paragraph starts here.", result.payload.paragraphs[1].text)
        assertEquals(100L, result.paragraphStartMs[0])
        assertEquals(3000L, result.paragraphStartMs[1])
        assertEquals(3, result.payload.sentences.size)
        assertEquals(0, MapTranscriptBuilder.findActiveParagraphIndex(result, 1))
        assertEquals(1, MapTranscriptBuilder.findActiveParagraphIndex(result, 3))
        assertEquals(-1, MapTranscriptBuilder.findActiveParagraphIndex(result, 99))
    }

    @Test
    fun c2_buildChapterTranscript_legacyWithoutParagraphIndexUsesBoundedBlocks() {
        val segs = (0..5).map { i ->
            SyncAlignmentSegment(
                chapterIndex = 0,
                sentenceIndex = i,
                text = "Short line $i.",
                startMs = i * 1000L,
                endMs = (i + 1) * 1000L,
                paragraphIndex = -1
            )
        }
        val result = MapTranscriptBuilder.buildChapterTranscript(0, "", segs)!!
        // 6 short sentences -> 4 in block 0, 2 in block 1.
        assertEquals(2, result.payload.paragraphs.size)
        assertEquals(4, result.payload.paragraphs[0].sentences.size)
        assertEquals(2, result.payload.paragraphs[1].sentences.size)
        assertEquals(0L, result.paragraphStartMs[0])
        assertEquals(4000L, result.paragraphStartMs[1])
        assertEquals("Chapter 1", result.payload.chapterTitle)

        // Long sentences must split before exceeding ~420 characters.
        val longText = "Word ".repeat(60).trim() + "."
        val longSegs = (0..2).map { i ->
            SyncAlignmentSegment(0, i, longText, i * 2000L, (i + 1) * 2000L, paragraphIndex = -1)
        }
        val longResult = MapTranscriptBuilder.buildChapterTranscript(0, "Long", longSegs)!!
        assertEquals(3, longResult.payload.paragraphs.size)
    }

    @Test
    fun c2_resolveGlowSource_matchesExactCharacterSliceAndHandlesTimingOnlyGracefully() {
        assertNull(
            MapTranscriptBuilder.buildChapterTranscript(
                0,
                "Empty",
                listOf(SyncAlignmentSegment(0, 0, "  ", 0L, 1000L))
            )
        )

        val segs = listOf(
            SyncAlignmentSegment(0, 10, "Alpha beta.", 0L, 1000L, paragraphIndex = 2),
            SyncAlignmentSegment(0, 11, "Gamma delta.", 1000L, 2000L, paragraphIndex = 2)
        )
        val transcript = MapTranscriptBuilder.buildChapterTranscript(0, "Glow", segs)!!
        val timings = listOf(
            WordTiming(wordIndex = 0, charStart = 0, charEnd = 5, startMs = 0L, endMs = 500L),
            WordTiming(wordIndex = 1, charStart = 6, charEnd = 12, startMs = 500L, endMs = 1000L)
        )

        val glow = MapTranscriptBuilder.resolveGlowSource(transcript, 11, timings)
        assertNotNull(glow)
        glow!!
        assertEquals(0, glow.paragraphIndex)
        assertEquals("Gamma delta.", glow.sentenceText)
        val paraText = transcript.payload.paragraphs[glow.paragraphIndex].text
        assertEquals(
            glow.sentenceText,
            paraText.substring(
                glow.sentenceStartInParagraph,
                glow.sentenceStartInParagraph + glow.sentenceText.length
            )
        )
        assertNull(MapTranscriptBuilder.resolveGlowSource(transcript, 11, emptyList()))
        assertNull(MapTranscriptBuilder.resolveGlowSource(transcript, 99, timings))
    }

    // --- C4: Quick Listen & inactive TTS session clearing ---

    @Test
    fun c4_clearedForInactiveSession_clearsSessionFieldsAndPreservesPreferences() {
        val populated = TtsPlaybackState(
            isActive = true,
            isPlaying = true,
            isEngineReady = true,
            sourceType = TtsSourceType.BOOK,
            bookId = 42L,
            bookTitle = "Dune",
            bookAuthor = "Frank Herbert",
            fileKey = "epub_key_42",
            isDirectPath = true,
            chapterIndex = 5,
            chapterCount = 20,
            chapterTitle = "Chapter 6",
            sentenceIndex = 12,
            totalSentencesInChapter = 80,
            currentParagraphIndex = 3,
            currentParagraphText = "Some paragraph text.",
            currentSentenceText = "Some sentence text.",
            speechRate = 1.35f,
            pitch = 0.92f,
            selectedEnginePackage = "com.example.tts",
            selectedVoiceName = "en-us-x-sfg",
            selectedLocaleTag = "en-US",
            availableEngines = listOf(TtsEngineOption("com.example.tts", "Example TTS")),
            availableLanguages = listOf(TtsLanguageOption("en-US", "English (US)", 1)),
            availableVoices = listOf(TtsVoiceOption("en-us-x-sfg", "en-US", "English (US)", false)),
            sleepTimerMode = SleepTimerMode.MINUTES,
            sleepRemainingMs = 300_000L,
            floatingPopupVisible = true,
            floatingPopupTemporarilyHidden = true,
            statusMessage = "Reading",
            ttsErrorMessage = "Transient error",
            missingVoiceData = true,
            multiVoiceEnabled = true,
            activeSpeakerName = "Paul",
            activeSpeakerGender = "male",
            activeSpeakerVoiceLabel = "Voice A",
            isAnalyzingChapter = true,
            multiVoiceErrorMessage = "Speaker issue",
            allMultiEngineVoices = listOf(TtsVoiceOption("en-us-x-sfg", "en-US", "English (US)", false)),
            multiEngineCatalogs = listOf(TtsEngineCatalog("com.example.tts", "Example TTS", voiceCount = 1)),
            disabledEngines = setOf("com.disabled.tts")
        )

        val cleared = populated.clearedForInactiveSession()

        // Session fields cleared
        assertFalse(cleared.isActive)
        assertFalse(cleared.isPlaying)
        assertEquals(TtsSourceType.NONE, cleared.sourceType)
        assertEquals(-1L, cleared.bookId)
        assertEquals("", cleared.bookTitle)
        assertEquals("", cleared.bookAuthor)
        assertEquals("", cleared.fileKey)
        assertFalse(cleared.isDirectPath)
        assertEquals(0, cleared.chapterIndex)
        assertEquals(0, cleared.chapterCount)
        assertEquals("", cleared.chapterTitle)
        assertEquals(0, cleared.sentenceIndex)
        assertEquals(0, cleared.totalSentencesInChapter)
        assertEquals(0, cleared.currentParagraphIndex)
        assertEquals("", cleared.currentParagraphText)
        assertEquals("", cleared.currentSentenceText)
        assertEquals(SleepTimerMode.OFF, cleared.sleepTimerMode)
        assertEquals(0L, cleared.sleepRemainingMs)
        assertFalse(cleared.floatingPopupVisible)
        assertFalse(cleared.floatingPopupTemporarilyHidden)
        assertEquals("", cleared.statusMessage)
        assertEquals("", cleared.ttsErrorMessage)
        assertFalse(cleared.missingVoiceData)
        assertEquals("", cleared.activeSpeakerName)
        assertEquals("", cleared.activeSpeakerGender)
        assertEquals("", cleared.activeSpeakerVoiceLabel)
        assertFalse(cleared.isAnalyzingChapter)
        assertEquals("", cleared.multiVoiceErrorMessage)

        // Engine / voice / user preferences preserved
        assertTrue(cleared.isEngineReady)
        assertEquals(1.35f, cleared.speechRate, 0.0001f)
        assertEquals(0.92f, cleared.pitch, 0.0001f)
        assertEquals("com.example.tts", cleared.selectedEnginePackage)
        assertEquals("en-us-x-sfg", cleared.selectedVoiceName)
        assertEquals("en-US", cleared.selectedLocaleTag)
        assertEquals(1, cleared.availableEngines.size)
        assertEquals(1, cleared.availableLanguages.size)
        assertEquals(1, cleared.availableVoices.size)
        assertTrue(cleared.multiVoiceEnabled)
        assertEquals(1, cleared.allMultiEngineVoices.size)
        assertEquals(1, cleared.multiEngineCatalogs.size)
        assertEquals(setOf("com.disabled.tts"), cleared.disabledEngines)
    }

    @Test
    fun c4_resolveQuickListenDockState_isolatesStaleBookAndPreservesActiveSessions() {
        val staleStoppedBook = TtsPlaybackState(
            isActive = false,
            isPlaying = false,
            sourceType = TtsSourceType.BOOK,
            bookId = 7L,
            bookTitle = "Old Book",
            chapterTitle = "Old Chapter",
            sentenceIndex = 4,
            totalSentencesInChapter = 50,
            speechRate = 1.25f
        )

        val inactiveDock = resolveQuickListenDockState(staleStoppedBook, "My Clip")
        assertFalse(inactiveDock.isActive)
        assertEquals(TtsSourceType.NONE, inactiveDock.sourceType)
        assertEquals("My Clip", inactiveDock.bookTitle)
        assertEquals(0, inactiveDock.totalSentencesInChapter)
        assertEquals(0, inactiveDock.sentenceIndex)
        assertEquals(1.25f, inactiveDock.speechRate, 0.0001f)

        val blankTitleDock = resolveQuickListenDockState(staleStoppedBook, "   ")
        assertEquals("Ready to Speak", blankTitleDock.bookTitle)

        val activeBook = staleStoppedBook.copy(isActive = true, isPlaying = true)
        assertEquals(activeBook, resolveQuickListenDockState(activeBook, "My Clip"))

        val activeScratchpad = staleStoppedBook.copy(
            isActive = true,
            isPlaying = true,
            sourceType = TtsSourceType.SCRATCHPAD,
            bookTitle = "Pasted Article"
        )
        assertEquals(activeScratchpad, resolveQuickListenDockState(activeScratchpad, "My Clip"))
    }
}
