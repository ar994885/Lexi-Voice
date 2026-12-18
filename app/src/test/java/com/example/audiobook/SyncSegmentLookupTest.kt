package com.example.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for the two segment lookups. Pure Kotlin, no Android dependencies, so this runs on
 * the JVM: ./gradlew testStandardDebugUnitTest
 *
 * They answer different questions on purpose. [SyncAlignmentSerializer.findSegmentAtPosition]
 * answers "what should the subtitle box show", and showing the line that was just spoken is
 * right through an intro or a gap. [SyncAlignmentSerializer.findSegmentContaining] answers "is a
 * line being spoken right now", which is the only answer a bookmark may be written from.
 */
class SyncSegmentLookupTest {

    private fun segment(startMs: Long, endMs: Long, sentence: Int = 0) = SyncAlignmentSegment(
        chapterIndex = 0,
        sentenceIndex = sentence,
        text = "sentence $sentence",
        startMs = startMs,
        endMs = endMs
    )

    /** Three lines with gaps: 0-1s, 2-3s, 4-5s. */
    private val timeline = listOf(
        segment(0L, 1_000L, 0),
        segment(2_000L, 3_000L, 1),
        segment(4_000L, 5_000L, 2)
    )

    @Test
    fun `a position inside a line is that line`() {
        assertEquals(1, SyncAlignmentSerializer.findSegmentContaining(timeline, 2_500L)?.sentenceIndex)
    }

    @Test
    fun `a position at the very start of a line belongs to it`() {
        assertEquals(1, SyncAlignmentSerializer.findSegmentContaining(timeline, 2_000L)?.sentenceIndex)
    }

    @Test
    fun `a position at the end of a line does not belong to it`() {
        // endMs is exclusive: the next line starts at 2s, and 3s is inside no line at all.
        assertNull(SyncAlignmentSerializer.findSegmentContaining(timeline, 3_000L))
    }

    @Test
    fun `a position in a gap between lines matches nothing`() {
        // 1s to 2s is the gap. The display lookup answers with the line that just ended, which
        // is why a bookmark must not be written from it.
        assertNull(SyncAlignmentSerializer.findSegmentContaining(timeline, 1_500L))
        assertEquals(0, SyncAlignmentSerializer.findSegmentAtPosition(timeline, 1_500L)?.sentenceIndex)
    }

    @Test
    fun `a position before the first line matches nothing`() {
        val withIntro = listOf(segment(5_000L, 6_000L, 0))

        assertNull(SyncAlignmentSerializer.findSegmentContaining(withIntro, 1_000L))
        // The display lookup hands back the first line so the box is not empty during an intro.
        assertEquals(0, SyncAlignmentSerializer.findSegmentAtPosition(withIntro, 1_000L)?.sentenceIndex)
    }

    @Test
    fun `a position after the last line matches nothing`() {
        assertNull(SyncAlignmentSerializer.findSegmentContaining(timeline, 9_000L))
        assertEquals(2, SyncAlignmentSerializer.findSegmentAtPosition(timeline, 9_000L)?.sentenceIndex)
    }

    @Test
    fun `no segments matches nothing, either way`() {
        assertNull(SyncAlignmentSerializer.findSegmentContaining(emptyList(), 0L))
        assertNull(SyncAlignmentSerializer.findSegmentAtPosition(emptyList(), 0L))
    }

    @Test
    fun `every position inside a line finds that line`() {
        for (sentence in 0..2) {
            val seg = timeline[sentence]
            assertEquals(
                sentence,
                SyncAlignmentSerializer.findSegmentContaining(timeline, seg.startMs)?.sentenceIndex
            )
            assertEquals(
                sentence,
                SyncAlignmentSerializer.findSegmentContaining(timeline, seg.endMs - 1)?.sentenceIndex
            )
        }
    }
}
