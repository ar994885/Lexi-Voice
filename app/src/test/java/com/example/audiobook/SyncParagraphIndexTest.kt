package com.example.audiobook

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * `paragraphIndex` is the one persistence change the fitted subtitle window needs, so it
 * has to survive every route the timing data already takes, and it must be invisible to
 * every file and build that came before it.
 *
 * Covered here: sync-map encode/decode, flatten to the folder timeline, the M4B remap, the
 * internal segment file, a map written before the field existed, an invalid value, two
 * chapters that happen to use the same paragraph id, and the timing fields that must not
 * move.
 */
class SyncParagraphIndexTest {

    private fun sentence(
        index: Int,
        text: String,
        offset: Long,
        end: Long,
        paragraph: Int = -1,
        words: List<Int> = emptyList()
    ) = SyncMapSentenceEntry(
        sentenceIndex = index,
        text = text,
        offsetMs = offset,
        endOffsetMs = end,
        wordOffsetsMs = words,
        paragraphIndex = paragraph
    )

    private fun mapWithParagraphs(): BookSyncMap = BookSyncMap(
        bookTitle = "Paragraph Book",
        author = "An Author",
        chapters = listOf(
            SyncMapChapterEntry(
                chapterIndex = 0,
                title = "One",
                fileName = "ch01.mp3",
                durationMs = 10_000L,
                sentences = listOf(
                    sentence(0, "First of one.", 0L, 2_000L, paragraph = 0, words = listOf(0, 500, 1_100)),
                    sentence(1, "Second of one.", 2_000L, 4_000L, paragraph = 0),
                    sentence(2, "New paragraph.", 4_000L, 6_000L, paragraph = 1)
                )
            ),
            SyncMapChapterEntry(
                chapterIndex = 1,
                title = "Two",
                fileName = "ch02.mp3",
                durationMs = 8_000L,
                // The same paragraph ids in a different chapter: they are only meaningful
                // inside their own chapter.
                sentences = listOf(
                    sentence(0, "First of two.", 0L, 3_000L, paragraph = 0),
                    sentence(1, "Second of two.", 3_000L, 5_000L, paragraph = 1)
                )
            )
        )
    )

    @Test
    fun `sync map round trip keeps the paragraph id`() {
        val json = SyncAlignmentSerializer.encodeBookSyncMap(mapWithParagraphs())
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(json)
        assertNotNull(decoded)
        assertEquals(listOf(0, 0, 1), decoded!!.chapters[0].sentences.map { it.paragraphIndex })
        assertEquals(listOf(0, 1), decoded.chapters[1].sentences.map { it.paragraphIndex })
        // Everything that was already stored is unchanged.
        assertEquals(listOf(0L, 2_000L, 4_000L), decoded.chapters[0].sentences.map { it.offsetMs })
        assertEquals(listOf(2_000L, 4_000L, 6_000L), decoded.chapters[0].sentences.map { it.endOffsetMs })
        assertEquals(
            listOf(0, 500, 1_100),
            decoded.chapters[0].sentences[0].wordOffsetsMs
        )
        assertEquals("First of one.", decoded.chapters[0].sentences[0].text)
    }

    @Test
    fun `flatten to the folder timeline carries the paragraph id`() {
        val timeline = SyncAlignmentSerializer.flattenToTimeline(mapWithParagraphs())
        val chapter0 = timeline.segments.filter { it.chapterIndex == 0 }
        val chapter1 = timeline.segments.filter { it.chapterIndex == 1 }
        assertEquals(listOf(0, 0, 1), chapter0.map { it.paragraphIndex })
        assertEquals(listOf(0, 1), chapter1.map { it.paragraphIndex })
        // Distinct chapters keep distinct identities even with equal paragraph ids.
        // The two chapters must stay apart in the flattened list, so assert over every
        // segment: filtering to one chapter first can only ever yield that one id.
        assertEquals(listOf(0, 1), timeline.segments.map { it.chapterIndex }.distinct())
    }

    @Test
    fun `m4b remap carries the paragraph id and keeps the timings`() {
        val remapped = SyncAlignmentSerializer.remapSyncSegmentsForM4b(
            compiledChapters = listOf(0 to 60_000L, 1 to 120_000L),
            syncMap = mapWithParagraphs()
        )
        val chapter0 = remapped.filter { it.chapterIndex == 0 }
        assertEquals(listOf(0, 0, 1), chapter0.map { it.paragraphIndex })
        assertEquals(60_000L, chapter0[0].startMs)
        assertEquals(62_000L, chapter0[0].endMs)
        assertEquals(listOf(0, 500, 1_100), chapter0[0].wordOffsetsMs)
        assertEquals(WordSyncMethod.ESTIMATED, chapter0[0].wordMethod)
        assertEquals(listOf(0, 1), remapped.filter { it.chapterIndex == 1 }.map { it.paragraphIndex })
    }

    @Test
    fun `internal segment file round trip keeps the paragraph id`() {
        val dir = Files.createTempDirectory("lexi-segments").toFile()
        try {
            val file = File(dir, "sync_segments.json")
            val segments = SyncAlignmentSerializer.flattenToTimeline(mapWithParagraphs()).segments
            SyncAlignmentSerializer.saveSegments(file, segments)
            val loaded = SyncAlignmentSerializer.loadSegments(file)
            assertEquals(segments.size, loaded.size)
            assertEquals(segments.map { it.paragraphIndex }, loaded.map { it.paragraphIndex })
            assertEquals(segments.map { it.startMs }, loaded.map { it.startMs })
            assertEquals(segments.map { it.endMs }, loaded.map { it.endMs })
            assertEquals(segments.map { it.text }, loaded.map { it.text })
            assertEquals(segments[0].wordOffsetsMs, loaded[0].wordOffsetsMs)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a map written before the field existed decodes as unknown`() {
        val legacy = """
            {
              "bookTitle": "Old Book",
              "author": "An Author",
              "chapters": [
                {
                  "chapterIndex": 0,
                  "title": "One",
                  "fileName": "ch01.mp3",
                  "durationMs": 5000,
                  "sentences": [
                    { "sentenceIndex": 0, "text": "Old sentence.", "offsetMs": 0, "endOffsetMs": 2000 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(legacy)
        assertNotNull(decoded)
        assertEquals(-1, decoded!!.chapters[0].sentences[0].paragraphIndex)
        // And an old file still flattens and plays.
        val timeline = SyncAlignmentSerializer.flattenToTimeline(decoded)
        assertEquals(1, timeline.segments.size)
        assertEquals(-1, timeline.segments[0].paragraphIndex)
    }

    @Test
    fun `an invalid paragraph id is unknown, not paragraph zero`() {
        val raw = """
            {
              "bookTitle": "Odd Book",
              "author": "An Author",
              "chapters": [
                {
                  "chapterIndex": 0,
                  "title": "One",
                  "fileName": "ch01.mp3",
                  "durationMs": 5000,
                  "sentences": [
                    { "sentenceIndex": 0, "text": "A.", "offsetMs": 0, "endOffsetMs": 1000,
                      "paragraphIndex": -5 },
                    { "sentenceIndex": 1, "text": "B.", "offsetMs": 1000, "endOffsetMs": 2000,
                      "paragraphIndex": "not a number" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(raw)
        assertNotNull(decoded)
        assertEquals(listOf(-1, -1), decoded!!.chapters[0].sentences.map { it.paragraphIndex })
    }

    @Test
    fun `unknown paragraph ids are not written back`() {
        val json = SyncAlignmentSerializer.encodeBookSyncMap(
            BookSyncMap(
                bookTitle = "B",
                author = "A",
                chapters = listOf(
                    SyncMapChapterEntry(
                        chapterIndex = 0,
                        title = "One",
                        fileName = "ch01.mp3",
                        durationMs = 1_000L,
                        sentences = listOf(sentence(0, "Text.", 0L, 1_000L, paragraph = -1))
                    )
                )
            )
        )
        assertFalse(json.contains("paragraphIndex"))
        assertNull(JSONObject(json).getJSONArray("chapters").getJSONObject(0)
            .getJSONArray("sentences").getJSONObject(0).opt("paragraphIndex"))
    }

    @Test
    fun `a loaded segment file without the field is still usable`() {
        val dir = Files.createTempDirectory("lexi-legacy-segments").toFile()
        try {
            val file = File(dir, "sync_segments.json")
            file.writeText(
                """
                [
                  { "chapterIndex": 0, "sentenceIndex": 0, "text": "Old.", "startMs": 0, "endMs": 1000 }
                ]
                """.trimIndent()
            )
            val loaded = SyncAlignmentSerializer.loadSegments(file)
            assertEquals(1, loaded.size)
            assertEquals(-1, loaded[0].paragraphIndex)
            assertEquals(0L, loaded[0].startMs)
            assertEquals(1_000L, loaded[0].endMs)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `merging sibling maps keeps the winning chapter entry and its paragraph ids`() {
        val merged = SyncMapMerger.merge(listOf(mapWithParagraphs()))
        assertNotNull(merged)
        assertEquals(listOf(0, 0, 1), merged!!.chapters[0].sentences.map { it.paragraphIndex })
        assertTrue(SyncMapMerger.isUpToDate(merged, merged))
    }
}
