package com.example.epub

import org.jsoup.Jsoup
import com.example.audiobook.WordTimingEstimator
import com.example.audiobook.remapLegacyDecorativeInitialTimings
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.tts.PronunciationProcessor
import com.example.tts.SpokenTextBuilder
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class DecorativeInitialSpeechTest {
    private val body = """
        <html><body><h1>Chapter 115</h1>
        <p><span class="initial">T&#x200A;</span>he master arrived. Another word.</p>
        <p><span class="initial">A&#x200A;</span>khil spoke.</p>
        <p>“<span class="initial">H&#x200A;</span>ello there.”</p>
        <p><span class="initial">A</span> man arrived.</p>
        <p><em>Title</em> and <span>normal&#x200A;space</span>.</p>
        <p><span class="initial">I&#x200A;</span> walked.</p>
        <p>Keep <span class="initial">T&#x200A;</span>he later unchanged.</p>
        <p><span class="store">T&#x200A;</span>he other style remains.</p>
        </body></html>
    """.trimIndent()
    private val path = "EPUB/text/chapter.xhtml"

    @Test fun speechAndParagraphsJoinOnlyDecorativeOpeningInitials() {
        val payload = EpubParser.buildWebChapterPayload(0, "Chapter 115", path, body,
            paragraphEditAnchors = true, captureVisualSearchText = true)
        val text = payload.sentences.map { it.text }
        assertTrue(text.contains("The master arrived."))
        assertTrue(text.contains("Akhil spoke."))
        assertTrue(text.contains("“Hello there.”"))
        assertTrue(text.contains("A man arrived."))
        assertTrue(text.contains("Title and normal\u200Aspace."))
        assertTrue(text.contains("I\u200A walked."))
        assertTrue(text.contains("Keep T\u200Ahe later unchanged."))
        assertTrue(text.contains("T\u200Ahe other style remains."))
        assertTrue(payload.plainText.contains("The master arrived. Another word."))
        assertTrue(payload.paragraphs.any { it.text == "Akhil spoke." })
        val first = payload.sentences.first { it.text == "The master arrived." }
        assertEquals("The master arrived.".length, first.endInParagraph - first.startInParagraph)
        assertEquals("The master arrived.", payload.visualSearchText[first.globalIndex])
        assertEquals(payload.sentences.indices.toList(), payload.sentences.map { it.globalIndex })
        val rendered = Jsoup.parse(payload.htmlWithSentenceSpans)
        // User-selection coordinates and existing source markup remain original.
        assertEquals("T\u200Ahe master arrived. Another word.", rendered.select("p")[0].wholeText())
        assertEquals("T\u200A", rendered.select("p")[0].selectFirst("span.initial")!!.wholeText())
        val flags = rendered.select("[data-lexi-speech-initial-gap]")
        assertEquals(3, flags.size)
        assertEquals(listOf("T\u200A", "A\u200A", "H\u200A"), flags.map { it.wholeText() })
        assertEquals(1, payload.speechInitialGapOffsets[first.globalIndex])
        assertEquals(2, payload.speechInitialGapOffsets[payload.sentences.first { it.text == "“Hello there.”" }.globalIndex])
        val fragments = rendered.select(".lexi-s[data-idx=${first.globalIndex}]")
        assertEquals(2, fragments.size)
        assertEquals("T\u200Ahe master arrived.", fragments.joinToString("") { it.wholeText() })
        // An unrelated eligible paragraph retains its original edit anchor.
        assertTrue(payload.paragraphs.any { it.editAnchor?.original == "A man arrived." })
        assertTrue(rendered.selectFirst("em") != null)
    }

    @Test fun bothActualExportModesUseTheJoinedWords() {
        val file = File.createTempFile("lexi-initial", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val before = file.readBytes()
            EpubParser.ExportZipSession(ZipFile(file), file, false).use { session ->
                val chapter = EpubChapterSummary(0, "Chapter 115", path)
                val sync = session.loadChapter(chapter, true) as EpubParser.ExportChapterLoadResult.ReadableSentences
                val noSync = session.loadChapter(chapter, false) as EpubParser.ExportChapterLoadResult.ReadablePlainText
                assertTrue(sync.sentences.any { it.text == "Akhil spoke." })
                assertTrue(noSync.plainText.contains("The master arrived."))
                assertTrue(noSync.plainText.contains("Akhil spoke."))
                assertTrue(noSync.plainText.contains("A man arrived."))
                assertTrue(noSync.plainText.contains("normal\u200Aspace"))
            }
            assertArrayEquals(before, file.readBytes())
        } finally {
            file.delete()
        }
    }

    @Test fun legacyAudiobookTimingAndPronunciationRulesStayAligned() {
        val payload = EpubParser.buildWebChapterPayload(0, "", path, body)
        val sentence = payload.sentences.first { it.text == "Akhil spoke." }
        val gap = payload.speechInitialGapOffsets[sentence.globalIndex]
        val rules = listOf(PronunciationRuleEntity(findText = "Akhil", replaceWith = "Akeel"))
        val liveSpeech = SpokenTextBuilder.build(sentence.text,
            PronunciationProcessor.mappingRulesFor(rules), sanitize = true)
        assertTrue(liveSpeech.text.startsWith("Akeel spoke"))
        for (legacy in listOf("A\u200Akhil spoke.", "A khil spoke.")) {
            val old = WordTimingEstimator.timingsFor(legacy, 100, 2200)
            val mapped = remapLegacyDecorativeInitialTimings(legacy, sentence.text, gap, old)
            assertEquals(old.map { it.startMs to it.endMs }, mapped.map { it.startMs to it.endMs })
            assertEquals("spoke", sentence.text.substring(mapped.last().charStart, mapped.last().charEnd))
            assertTrue(mapped.all { it.charEnd <= sentence.text.length })
            assertTrue(remapLegacyDecorativeInitialTimings("Other words.", sentence.text, gap, old).isEmpty())
        }
        val fresh = WordTimingEstimator.timingsFor(sentence.text, 100, 2200)
        assertEquals(fresh, remapLegacyDecorativeInitialTimings(sentence.text, sentence.text, gap, fresh))
        assertEquals(fresh, remapLegacyDecorativeInitialTimings("Other words.", sentence.text, null, fresh))
    }

    @Test fun unrelatedLocationEditStillAppliesWithoutChangingSpeech() {
        val rule = PronunciationRuleEntity(findText = "A man arrived.", replaceWith = "Someone arrived.",
            scope = PronunciationScope.BOOK, bookId = 7, kind = "TERM", termScope = "PARAGRAPH",
            chapterKey = path, occurrenceIndex = 3, wholeWordOnly = false, applyToReaderText = true,
            applyToAudio = false)
        val payload = EpubParser.buildWebChapterPayload(0, "", path, body, listOf(rule), 7,
            paragraphEditAnchors = true)
        assertTrue(payload.sentences.any { it.text == "A man arrived." })
        assertTrue(Jsoup.parse(payload.htmlWithSentenceSpans).select("p").any { it.text() == "Someone arrived." })
    }

    @Test fun doesNotInferGapsFromUntrustedMarkersOrOtherWhitespace() {
        val raw = "<p><span class='initial'>A&nbsp;</span>khil.</p><p><span class='initial'>A </span>khil.</p>" +
            "<p><span data-lexi-speech-initial-gap='true'>A&#x200A;</span>khil.</p>"
        val payload = EpubParser.buildWebChapterPayload(0, "", path, raw)
        assertTrue(payload.sentences.none { it.text == "Akhil." })
        assertTrue(Jsoup.parse(payload.htmlWithSentenceSpans).select("[data-lexi-speech-initial-gap]").isEmpty())
    }
}
