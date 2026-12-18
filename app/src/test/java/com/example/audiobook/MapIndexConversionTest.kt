package com.example.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [MapIndexConversion] and for the map keys it reads. Pure Kotlin, no Android
 * dependencies, so this runs on the JVM: ./gradlew testStandardDebugUnitTest
 *
 * The case these exist for: the three per-volume maps in the wild carry `chapterIndex`
 * 0..98 / 0..99 / 0..99 because each was built against its own volume's EPUB. The book here
 * is the whole novel, so playing volume 2 wrote "chapter 0" into a book whose chapter 99 was
 * on screen. The offset has to reach the number that is written, and it has to reach it once.
 */
class MapIndexConversionTest {

    private fun sentence(index: Int) = SyncMapSentenceEntry(
        sentenceIndex = index,
        text = "sentence $index",
        offsetMs = index * 1000L,
        endOffsetMs = index * 1000L + 900L
    )

    private fun chapter(index: Int, sentenceCount: Int = 3) = SyncMapChapterEntry(
        chapterIndex = index,
        title = "Chapter $index",
        fileName = "Vol 2.m4b",
        fileUri = "/storage/0000-0000/Audiobooks/Book/Volume 2/Vol 2.m4b",
        durationMs = 60_000L,
        isDirectPath = true,
        sentences = (0 until sentenceCount).map { sentence(it) }
    )

    private fun volumeTwoMap(
        chapterOffset: Int = 99,
        sentenceOffset: Int = 0
    ) = BookSyncMap(
        bookTitle = "I'm an Infinite Regressor but I've got stories to tell",
        author = "Sinnoa",
        chapterOffset = chapterOffset,
        sentenceOffset = sentenceOffset,
        chapters = (0..2).map { chapter(it) }
    )

    @Test
    fun `a map chapter lands on the book chapter the offset names`() {
        assertEquals(99, MapIndexConversion.chapterToBook(0, 99))
        assertEquals(149, MapIndexConversion.chapterToBook(50, 99))
        assertEquals(0, MapIndexConversion.chapterToBook(0, 0))
    }

    @Test
    fun `book chapter converts back to the map chapter`() {
        assertEquals(0, MapIndexConversion.chapterToMap(99, 99))
        assertEquals(50, MapIndexConversion.chapterToMap(149, 99))
        // Round trip: what the player writes and what it reads back agree.
        for (mapIndex in 0..98) {
            val book = MapIndexConversion.chapterToBook(mapIndex, 99)
            assertEquals(mapIndex, MapIndexConversion.chapterToMap(book, 99))
        }
    }

    @Test
    fun `a sentence offset applies to the first chapter only`() {
        // Chapter 0 is split across two volumes, so volume 2's map starts part-way through it:
        // its sentence 10 is the book's sentence 50 (10 + the 40 the split skipped).
        assertEquals(50, MapIndexConversion.sentenceToBook(0, 10, 99, 40))
        assertEquals(40, MapIndexConversion.sentenceToBook(0, 0, 99, 40))
        // Every later chapter starts at its own sentence 0 and must not be shifted.
        assertEquals(10, MapIndexConversion.sentenceToBook(1, 10, 99, 40))
        assertEquals(10, MapIndexConversion.sentenceToBook(2, 10, 99, 40))
    }

    @Test
    fun `a whole-book map is left exactly as it was`() {
        val map = volumeTwoMap(chapterOffset = 0)

        assertTrue(MapIndexConversion.isIdentity(map))
        assertSame(map, MapIndexConversion.toBookSpace(map))
    }

    @Test
    fun `a volume-relative map is renumbered into the book's chapters`() {
        val shifted = MapIndexConversion.toBookSpace(volumeTwoMap())

        assertEquals(listOf(99, 100, 101), shifted.chapters.map { it.chapterIndex })
        // The offset is spent: the numbers are book numbers now, and a second pass would
        // shift them twice.
        assertEquals(0, shifted.chapterOffset)
        assertEquals(0, shifted.sentenceOffset)
    }

    @Test
    fun `applying the conversion twice is the same as applying it once`() {
        val once = MapIndexConversion.toBookSpace(volumeTwoMap())
        val twice = MapIndexConversion.toBookSpace(once)

        assertEquals(once.chapters.map { it.chapterIndex }, twice.chapters.map { it.chapterIndex })
        assertSame(once, twice)
    }

    @Test
    fun `the first chapter's sentences shift by the sentence offset`() {
        val shifted = MapIndexConversion.toBookSpace(volumeTwoMap(sentenceOffset = 40))

        assertEquals(listOf(40, 41, 42), shifted.chapters[0].sentences.map { it.sentenceIndex })
        assertEquals(listOf(0, 1, 2), shifted.chapters[1].sentences.map { it.sentenceIndex })
    }

    @Test
    fun `the timeline the player reads carries book chapter numbers`() {
        val shifted = MapIndexConversion.toBookSpace(volumeTwoMap())
        val timeline = SyncAlignmentSerializer.flattenToTimeline(shifted)

        // The segments are what read-along matches against the EPUB, so they are the numbers
        // that matter: the player never sees the map itself.
        assertEquals(listOf(99, 100, 101), timeline.segments.map { it.chapterIndex }.distinct())
        assertEquals(3, timeline.chapterFiles.size)
        assertEquals(180_000L, timeline.totalDurationMs)
    }

    @Test
    fun `sentences and durations survive the conversion`() {
        val original = volumeTwoMap()
        val shifted = MapIndexConversion.toBookSpace(original)

        assertEquals(original.chapters.size, shifted.chapters.size)
        assertEquals(
            original.chapters.map { it.sentences.map { s -> s.text } },
            shifted.chapters.map { it.sentences.map { s -> s.text } }
        )
        assertEquals(
            original.chapters.map { it.durationMs },
            shifted.chapters.map { it.durationMs }
        )
    }

    @Test
    fun `a map written before offsets existed reads as zero`() {
        val json = """
            {"bookTitle":"Book","author":"Author","chapters":[
              {"chapterIndex":0,"title":"One","fileName":"a.m4b","fileUri":"/a.m4b","durationMs":1000}
            ]}
        """.trimIndent()

        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(json)

        assertEquals(0, decoded?.chapterOffset)
        assertEquals(0, decoded?.sentenceOffset)
        assertTrue(MapIndexConversion.isIdentity(decoded!!))
    }

    @Test
    fun `the offsets survive a write and a read`() {
        val json = SyncAlignmentSerializer.encodeBookSyncMap(volumeTwoMap(sentenceOffset = 40))
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(json)

        assertEquals(99, decoded?.chapterOffset)
        assertEquals(40, decoded?.sentenceOffset)
    }

    @Test
    fun `a whole-book map is written without the offset keys`() {
        val json = SyncAlignmentSerializer.encodeBookSyncMap(volumeTwoMap(chapterOffset = 0))

        assertFalse(json.contains("chapterOffset"))
        assertFalse(json.contains("sentenceOffset"))
    }

    @Test
    fun `merging two volumes that both start at local chapter zero keeps them apart`() {
        // Volume 1's map starts at 0 and Volume 2's map also starts at 0, but belongs at 99.
        // Merging them as they are would collide chapter 0 with chapter 0; carrying one
        // offset onto the result would move volume 1's chapters to where volume 2's belong.
        val volumeOne = volumeTwoMap(chapterOffset = 0).copy(
            chapters = (0..2).map { chapter(it) }
        )
        val volumeTwo = volumeTwoMap(chapterOffset = 99)

        val merged = SyncMapMerger.merge(listOf(volumeOne, volumeTwo))

        assertEquals(
            listOf(0, 1, 2, 99, 100, 101),
            merged?.chapters?.map { it.chapterIndex }
        )
        // Book numbers now, so the merged map is whole-book and carries no offset of its own.
        assertEquals(0, merged?.chapterOffset)
        assertEquals(0, merged?.sentenceOffset)
    }

    @Test
    fun `merging normalizes each map separately`() {
        // Three volumes at 0, 99 and 199: each keeps its own place, none inherits another's.
        val merged = SyncMapMerger.merge(
            listOf(
                volumeTwoMap(chapterOffset = 0),
                volumeTwoMap(chapterOffset = 99),
                volumeTwoMap(chapterOffset = 199)
            )
        )

        assertEquals(
            listOf(0, 1, 2, 99, 100, 101, 199, 200, 201),
            merged?.chapters?.map { it.chapterIndex }
        )
    }

    @Test
    fun `the same file in two maps of the same chapter is still one entry`() {
        // Volume-relative maps repeat file names; the key is chapterIndex plus fileName, and
        // after normalization the chapters are distinct, so nothing is merged away.
        val merged = SyncMapMerger.merge(
            listOf(volumeTwoMap(chapterOffset = 0), volumeTwoMap(chapterOffset = 99))
        )

        assertEquals(6, merged?.chapters?.size)
    }
}
