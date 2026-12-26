package com.example.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportReviewModelsTest {

    private fun chapter(
        index: Int,
        title: String = "Chapter ${index + 1}",
        href: String = "ch_${index + 1}.xhtml",
        hrefs: List<String> = listOf(href),
        minutes: Int = 4,
        selected: Boolean = true
    ) = SelectableExportChapter(
        index = index,
        originalTitle = title,
        exportTitle = title,
        href = href,
        hrefs = hrefs,
        wordCount = minutes * 155,
        estimatedMinutes = minutes,
        isSelected = selected
    )

    private fun voice(multiVoice: Boolean = true) = ExportVoiceParams(
        enginePackage = "com.example.tts",
        voiceName = "en-us-x-test",
        localeTag = "en-US",
        speechRate = 1.25f,
        pitch = 0.9f,
        multiVoiceEnabled = multiVoice
    )

    private fun labels(engine: String = "Example TTS") = ExportVoiceDisplayLabels(
        engineLabel = engine,
        languageLabel = "English (US)",
        voiceLabel = "en-US · en-us-x-test"
    )

    @Test
    fun previewHelper_picksFirstTwoNonBlankSentencesAndHandlesSingleOrEmpty() {
        val two = ExportPreviewHelper.buildPreviewSample(
            listOf("   ", "", "First   distinctive sentence.", "Second line here.", "Third ignored.")
        )
        assertTrue(two is PreviewSampleResult.Ready)
        two as PreviewSampleResult.Ready
        assertEquals("First distinctive sentence. Second line here.", two.text)
        assertEquals(2, two.sentenceCount)
        assertFalse(two.wasTruncated)

        val single = ExportPreviewHelper.buildPreviewSample(listOf("Only one sentence."))
        assertTrue(single is PreviewSampleResult.Ready)
        single as PreviewSampleResult.Ready
        assertEquals("Only one sentence.", single.text)
        assertEquals(1, single.sentenceCount)
        assertFalse(single.wasTruncated)

        val empty = ExportPreviewHelper.buildPreviewSample(listOf("", "   \n\t  "))
        assertTrue(empty is PreviewSampleResult.Empty)
    }

    @Test
    fun previewHelper_truncatesLongSampleExplicitlyAtWordBoundary() {
        val longSentence = List(120) { "word$it" }.joinToString(" ") + "."
        val result = ExportPreviewHelper.buildPreviewSample(listOf(longSentence), maxChars = 120)
        assertTrue(result is PreviewSampleResult.Ready)
        result as PreviewSampleResult.Ready
        assertTrue(result.wasTruncated)
        assertTrue(result.text.endsWith("…"))
        assertTrue(result.text.length <= 120)
    }

    @Test
    fun rangeFormatter_formatsNonContiguousSelectionLosslessly() {
        assertEquals("None", ExportChapterRangeFormatter.formatOneBasedRanges(emptyList()))
        assertEquals("2, 7–9, 50", ExportChapterRangeFormatter.formatOneBasedRanges(listOf(49, 7, 1, 6, 8, 6)))
        assertEquals("1–3", ExportChapterRangeFormatter.formatOneBasedRanges(listOf(0, 1, 2)))
        assertEquals("5", ExportChapterRangeFormatter.formatOneBasedRanges(listOf(4)))
    }

    @Test
    fun sizeEstimator_matchesFixedBitrateDecimalMath() {
        assertEquals(72.0, ExportSizeEstimator.estimateAudioPayloadMb(100, combineM4b = false, keepMp3s = true), 0.0001)
        assertEquals(48.0, ExportSizeEstimator.estimateAudioPayloadMb(100, combineM4b = true, keepMp3s = false), 0.0001)
        assertEquals(120.0, ExportSizeEstimator.estimateAudioPayloadMb(100, combineM4b = true, keepMp3s = true), 0.0001)
        assertEquals("72 MB", ExportSizeEstimator.formatDecimalSize(72.0))
        assertEquals("1.08 GB", ExportSizeEstimator.formatDecimalSize(1080.0))
        assertEquals("0 MB", ExportSizeEstimator.formatDecimalSize(0.0))
        assertEquals(0.0, ExportSizeEstimator.estimateAudioPayloadMb(-5, combineM4b = false, keepMp3s = false), 0.0001)
        assertTrue(ExportSizeEstimator.formatPayloadNote(combineM4b = true, keepMp3s = true).contains("96 kbps"))
        assertTrue(ExportSizeEstimator.formatPayloadNote(combineM4b = true, keepMp3s = true).contains("64 kbps"))
    }

    @Test
    fun sanitizePlannedExportName_mirrorsServiceSanitization() {
        assertEquals("Book_Title_Part 1", sanitizePlannedExportName("  Book:Title/Part   1  "))
        assertEquals("Chapter", sanitizePlannedExportName("   "))
        assertEquals(80, sanitizePlannedExportName("a".repeat(120)).length)
    }

    @Test
    fun reviewSnapshot_matchesSubmittedConfigAndReflectsLiveVoiceState() {
        val key = ExportDraftSourceKey.forEpub("book-review", isDirectPath = true)
        var draft = ExportDraftReducer.initialize(key, "Epic: Volume 1", "Author A", "/covers/epic.jpg")
        draft = ExportDraftReducer.applyLoadedChapters(
            draft,
            (0 until 60).map { idx ->
                if (idx == 6) {
                    chapter(idx, href = "ch7_a.xhtml", hrefs = listOf("ch7_a.xhtml", "ch7_b.xhtml"), minutes = 10)
                } else {
                    chapter(idx, minutes = 10)
                }
            }
        )
        draft = ExportDraftReducer.deselectAll(draft)
        listOf(1, 6, 7, 8, 49).forEach { draft = ExportDraftReducer.tapChapter(draft, it) }
        draft = ExportDraftReducer.renameChapter(draft, 6, "Chapter Seven Custom")
        draft = draft.copy(
            selectedFolderUri = "content://tree/exports",
            selectedFolderName = "Exports",
            combineM4b = true,
            keepMp3s = true,
            syncWithEpub = true,
            metaTitle = "Epic: Volume 1",
            metaAuthor = "Author A",
            metaAlbum = "Epic Series",
            metaNarrator = "Narrator B",
            metaYear = "2026",
            metaGenre = "Fantasy",
            coverMode = ExportCoverMode.BOOK_COVER
        )

        val snapshot = ExportReviewSnapshotBuilder.build(draft, voice(multiVoice = true), labels("Example TTS (off)"))
        assertNotNull(snapshot)
        snapshot!!
        assertEquals("2, 7–9, 50", snapshot.compactRangesLabel)
        assertEquals(1, snapshot.renamedCount)
        assertEquals(50, snapshot.estimatedMinutes)
        assertEquals("MP3 chapters + chaptered M4B", snapshot.formatLabel)
        assertEquals("Example TTS (off)", snapshot.engineLabel)
        assertEquals("1.25×", snapshot.speedLabel)
        assertEquals("0.90", snapshot.pitchLabel)
        assertTrue(snapshot.characterVoicesLabel.contains("saved scripts only"))
        assertTrue(snapshot.plannedOutputLabel.contains("Exports/Epic_ Volume 1/"))
        assertTrue(snapshot.sizeEstimateLabel.contains("~60 MB"))
        assertEquals(listOf(1, 6, 7, 8, 49), snapshot.config.chapters.map { it.index })
        assertEquals(listOf("ch7_a.xhtml", "ch7_b.xhtml"), snapshot.config.chapters[1].hrefs)
        assertEquals(2, snapshot.chapterItems[1].fragmentCount)
        assertTrue(snapshot.chapterItems[1].isRenamed)

        // Switching live voice toggle off updates snapshot without stale freeze.
        val singleVoiceSnapshot = ExportReviewSnapshotBuilder.build(draft, voice(multiVoice = false), labels())
        assertEquals("Off (single narrator voice)", singleVoiceSnapshot!!.characterVoicesLabel)

        // Invalid draft returns null.
        val invalid = ExportDraftReducer.deselectAll(draft)
        assertNull(ExportReviewSnapshotBuilder.build(invalid, voice(), labels()))
    }

    @Test
    fun reviewSnapshot_scratchpadReportsSyncUnavailableAndBaseVoice() {
        val key = ExportDraftSourceKey.forScratchpad("Quick Note", "Hello world. Second sentence.")
        var draft = ExportDraftReducer.initialize(key, "Quick Note", "Paste & Speak", null)
        draft = ExportDraftReducer.applyLoadedChapters(draft, listOf(chapter(0, title = "Quick Note", href = "")))
        draft = draft.copy(
            selectedFolderUri = "content://tree/out",
            selectedFolderName = "Out",
            coverMode = ExportCoverMode.NONE
        )

        val snapshot = ExportReviewSnapshotBuilder.build(draft, voice(multiVoice = true), labels())
        assertNotNull(snapshot)
        assertEquals("Not available for Quick Read text", snapshot!!.syncLabel)
        assertEquals("On (Quick Read uses base narrator voice)", snapshot.characterVoicesLabel)
        assertEquals("None", snapshot.coverLabel)
        assertNull(snapshot.coverPreviewModel)
    }
}
