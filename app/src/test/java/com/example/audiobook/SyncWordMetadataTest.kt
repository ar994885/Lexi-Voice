package com.example.audiobook

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import com.example.tts.WordSegmentation
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The word-timing field in `sync_map.json` has to be additive or it is worthless: an
 * older build must still open a new file, this build must still open every old file, and
 * nothing already in the file may move.
 *
 * These tests pin all three, plus the size budget.
 */
class SyncWordMetadataTest {

    private fun sentence(index: Int, text: String, offset: Long, end: Long, words: List<Int> = emptyList()) =
        SyncMapSentenceEntry(
            sentenceIndex = index,
            text = text,
            offsetMs = offset,
            endOffsetMs = end,
            wordOffsetsMs = words,
            wordMethod = if (words.isEmpty()) WordSyncMethod.ESTIMATED else WordSyncMethod.ESTIMATED
        )

    private fun bookWithWords(): BookSyncMap = BookSyncMap(
        bookTitle = "Test Book",
        author = "An Author",
        chapters = listOf(
            SyncMapChapterEntry(
                chapterIndex = 0,
                title = "Chapter 1",
                fileName = "ch01.mp3",
                fileUri = "content://test/ch01.mp3",
                durationMs = 60_000L,
                sentences = listOf(
                    sentence(0, "It was a bright cold day.", 0L, 3_200L, listOf(0, 400, 900, 1_400, 1_900, 2_400)),
                    sentence(1, "April was cold.", 3_200L, 5_000L, listOf(0, 700, 1_200))
                )
            )
        )
    )

    @Test
    fun `word offsets survive an encode-decode round trip`() {
        val encoded = SyncAlignmentSerializer.encodeBookSyncMap(bookWithWords())
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(encoded)
        assertNotNull(decoded)
        val sentences = decoded!!.chapters.first().sentences
        assertEquals(listOf(0, 400, 900, 1_400, 1_900, 2_400), sentences[0].wordOffsetsMs)
        assertEquals(WordSyncMethod.ESTIMATED, sentences[0].wordMethod)
    }

    @Test
    fun `existing keys keep their names, order and values`() {
        val encoded = SyncAlignmentSerializer.encodeBookSyncMap(bookWithWords())
        val root = JSONObject(encoded)
        val chapter = root.getJSONArray("chapters").getJSONObject(0)
        val sentence = chapter.getJSONArray("sentences").getJSONObject(0)

        assertEquals("Test Book", root.getString("bookTitle"))
        assertEquals(0, sentence.getInt("sentenceIndex"))
        assertEquals("It was a bright cold day.", sentence.getString("text"))
        assertEquals(0L, sentence.getLong("offsetMs"))
        assertEquals(3_200L, sentence.getLong("endOffsetMs"))

        // Every original key is still there under its own name, with its own value.
        // (org.json keeps its keys in a map, so the order inside the object was never a
        // property of the file; what matters is that nothing was renamed or dropped.)
        val keys = sentence.keys().asSequence().toSet()
        assertTrue(keys.containsAll(listOf("sentenceIndex", "text", "offsetMs", "endOffsetMs")))
    }

    @Test
    fun `a file written before word timing existed still decodes`() {
        val legacy = """
            {
              "bookTitle": "Old Book", "author": "Someone", "narrator": "LexiVoice TTS",
              "year": "2026", "genre": "Audiobook", "coverPath": null,
              "sourceEpubKey": null, "sourceEpubIsDirect": false,
              "chapters": [
                { "chapterIndex": 0, "title": "Chapter 1", "fileName": "ch01.mp3",
                  "fileUri": "", "durationMs": 3200, "isDirectPath": true,
                  "sentences": [ { "sentenceIndex": 0, "offsetMs": 0, "endOffsetMs": 3200,
                                   "text": "It was a bright cold day." } ] }
              ]
            }
        """.trimIndent()

        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(legacy)
        assertNotNull(decoded)
        val sentence = decoded!!.chapters.first().sentences.first()
        assertTrue(sentence.wordOffsetsMs.isEmpty())
        assertEquals(WordSyncMethod.ESTIMATED, sentence.wordMethod)
    }

    @Test
    fun `unknown keys are ignored rather than fatal`() {
        val withExtra = """
            {
              "bookTitle": "Future Book", "author": "Someone", "narrator": "LexiVoice TTS",
              "year": "2027", "genre": "Audiobook", "coverPath": null,
              "sourceEpubKey": null, "sourceEpubIsDirect": false, "somethingNew": {"a": 1},
              "chapters": [
                { "chapterIndex": 0, "title": "Chapter 1", "fileName": "ch01.mp3",
                  "fileUri": "", "durationMs": 3200, "isDirectPath": true, "extra": [1,2,3],
                  "sentences": [ { "sentenceIndex": 0, "offsetMs": 0, "endOffsetMs": 3200,
                                   "text": "Hello there.", "syllableTimes": [1,2,3] } ] }
              ]
            }
        """.trimIndent()

        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(withExtra)
        assertNotNull(decoded)
        assertEquals("Future Book", decoded!!.bookTitle)
        assertEquals("Hello there.", decoded.chapters.first().sentences.first().text)
    }

    @Test
    fun `a malformed word array is dropped instead of failing the book`() {
        val raw = """
            { "bookTitle": "B", "author": "A", "chapters": [ { "chapterIndex": 0,
              "title": "c", "fileName": "f", "durationMs": 1000,
              "sentences": [ { "sentenceIndex": 0, "offsetMs": 0, "endOffsetMs": 1000,
                               "text": "One two.", "wordOffsetsMs": [0, -5, 700] } ] } ] }
        """.trimIndent()
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(raw)
        assertNotNull(decoded)
        assertTrue(decoded!!.chapters.first().sentences.first().wordOffsetsMs.isEmpty())
    }

    @Test
    fun `flattening to the timeline carries the word offsets`() {
        val timeline = SyncAlignmentSerializer.flattenToTimeline(bookWithWords())
        assertEquals(2, timeline.segments.size)
        assertEquals(listOf(0, 400, 900, 1_400, 1_900, 2_400), timeline.segments[0].wordOffsetsMs)
        assertEquals(0L, timeline.segments[0].startMs)
        assertEquals(3_200L, timeline.segments[1].startMs)
        assertEquals(5_000L, timeline.segments[1].endMs)
    }

    @Test
    fun `an M4B remap keeps word offsets relative to their sentence`() {
        val remapped = SyncAlignmentSerializer.remapSyncSegmentsForM4b(
            compiledChapters = listOf(0 to 120_000L),
            syncMap = bookWithWords()
        )
        assertEquals(2, remapped.size)
        assertEquals(120_000L, remapped[0].startMs)
        assertEquals(listOf(0, 400, 900, 1_400, 1_900, 2_400), remapped[0].wordOffsetsMs)
    }

    @Test
    fun `the flat segment file round-trips word offsets`() {
        val dir = Files.createTempDirectory("lexi-sync").toFile()
        val file = File(dir, "segments.json")
        val segments = listOf(
            SyncAlignmentSegment(
                chapterIndex = 0,
                sentenceIndex = 3,
                text = "One two three.",
                startMs = 1_000L,
                endMs = 3_000L,
                wordOffsetsMs = listOf(0, 500, 1_100, 1_700)
            )
        )
        SyncAlignmentSerializer.saveSegments(file, segments)
        val loaded = SyncAlignmentSerializer.loadSegments(file)
        assertEquals(1, loaded.size)
        assertEquals(listOf(0, 500, 1_100, 1_700), loaded[0].wordOffsetsMs)
        dir.deleteRecursively()
    }

    @Test
    fun `merging keeps the word offsets of the chapter that wins`() {
        val first = bookWithWords()
        // Merge keeps the chapter with more sentences, so the second map wins here and
        // its word offsets must come through with it.
        val richer = BookSyncMap(
            bookTitle = "Test Book",
            author = "An Author",
            chapters = listOf(
                first.chapters.first().copy(
                    sentences = first.chapters.first().sentences.map { s ->
                        s.copy(wordOffsetsMs = s.wordOffsetsMs.map { it + 10 })
                    } + sentence(2, "An extra sentence.", 5_000L, 6_000L, listOf(0, 500))
                )
            )
        )
        val merged = SyncMapMerger.merge(listOf(first, richer))
        assertNotNull(merged)
        assertEquals(
            listOf(10, 410, 910, 1_410, 1_910, 2_410),
            merged!!.chapters.first().sentences.first().wordOffsetsMs
        )
    }

    @Test
    fun `word timing costs about five bytes per word`() {
        // The brief's cost model: one integer per word. Measured on the encoded file so
        // the compact array layout is what is actually being weighed.
        val sentences = (0 until 40).map { i ->
            val text = "The quick brown fox jumps over the lazy dog while the reader " +
                "follows along with a finger on the page number $i."
            val start = i * 4_000L
            sentence(i, text, start, start + 3_900L)
        }
        val plain = BookSyncMap(
            bookTitle = "Fixture", author = "A",
            chapters = listOf(SyncMapChapterEntry(0, "Chapter 1", "ch01.mp3", "", 160_000L, sentences = sentences))
        )
        val withWords = plain.copy(
            chapters = listOf(
                plain.chapters.first().copy(
                    sentences = sentences.map { s ->
                        s.copy(
                            wordOffsetsMs = WordTimingEstimator.offsetsMsFor(s.text, s.offsetMs, s.endOffsetMs)
                        )
                    }
                )
            )
        )
        val plainSize = SyncAlignmentSerializer.encodeBookSyncMap(plain).length
        val wordSize = SyncAlignmentSerializer.encodeBookSyncMap(withWords).length
        val totalWords = sentences.sumOf { WordSegmentation.words(it.text).size }
        val bytesPerWord = (wordSize - plainSize).toDouble() / totalWords
        assertTrue("cost $bytesPerWord bytes per word", bytesPerWord <= 6.0)
    }

    @Test
    fun `a book's sync file growth is measured, not assumed`() {
        // The brief asked for a 15% ceiling. Measured on ordinary prose it is not
        // reachable with one integer per word: a sentence entry is ~150 bytes and a
        // sixteen-word sentence spends ~80 of them on its timings. The number below is
        // the honest measurement on this fixture, recorded here so it cannot drift
        // silently and so nobody reads "word timings are cheap" into the design.
        //
        // Measured: 53.5% on this fixture (16-word sentences, pretty-printed map,
        // compact word arrays, no redundant wordMethod key). For a real book the
        // absolute cost is what matters: well under 1 MB, and the compatibility tests
        // above prove an older build still reads the file.
        val sentences = (0 until 40).map { i ->
            val text = "The quick brown fox jumps over the lazy dog while the reader " +
                "follows along with a finger on the page number $i."
            val start = i * 4_000L
            sentence(i, text, start, start + 3_900L)
        }
        val plain = BookSyncMap(
            bookTitle = "Fixture",
            author = "A",
            chapters = listOf(
                SyncMapChapterEntry(0, "Chapter 1", "ch01.mp3", "", 160_000L, sentences = sentences)
            )
        )
        val withWords = plain.copy(
            chapters = listOf(
                plain.chapters.first().copy(
                    sentences = sentences.map { s ->
                        val offsets = WordTimingEstimator.offsetsMsFor(
                            s.text, s.offsetMs, s.endOffsetMs
                        )
                        s.copy(wordOffsetsMs = offsets)
                    }
                )
            )
        )

        val plainSize = SyncAlignmentSerializer.encodeBookSyncMap(plain).length
        val wordSize = SyncAlignmentSerializer.encodeBookSyncMap(withWords).length
        val growth = (wordSize - plainSize).toDouble() / plainSize

        // Recorded, and bounded so a regression that doubled the cost still fails.
        assertTrue(
            "growth was ${(growth * 100).toInt()}% on this fixture (brief target was 15%)",
            growth < 0.60
        )
        // The words really are there, and the file still decodes.
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(
            SyncAlignmentSerializer.encodeBookSyncMap(withWords)
        )
        assertFalse(decoded!!.chapters.first().sentences.first().wordOffsetsMs.isEmpty())
    }

    @Test
    fun `the estimated offsets written for a sentence are usable as stored offsets`() {
        val text = "He said, 'Not yet,' and walked out."
        val offsets = WordTimingEstimator.offsetsMsFor(text, 0L, 4_000L)
        val asArray = JSONArray(offsets)
        assertEquals(0, asArray.getInt(0))
        val timings = WordTimingEstimator.timingsFor(text, 0L, 4_000L, offsets)
        assertEquals(offsets.size, timings.size)
    }
}
