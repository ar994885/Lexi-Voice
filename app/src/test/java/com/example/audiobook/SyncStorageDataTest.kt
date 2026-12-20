package com.example.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class SyncStorageDataTest {
    @Test
    fun mixedLocalAndStorageProviderMp3EntriesRoundTripWithLongOffsets() {
        val input = listOf(
            Mp3ChapterFileMeta(0, "序章", "01 - はじめ.mp3", "/storage/a novel/01.mp3", 0L, 3_000_000_000L, 3_000_000_000L, true),
            Mp3ChapterFileMeta(1, "Chapter 1", "02 - Part 1.mp3", "content://books/tree/a%2Fb/document/02", 3_000_000_000L, 3_000_000_172L, 172L)
        )
        assertEquals(input, SyncAlignmentSerializer.decodeChapterFiles(SyncAlignmentSerializer.encodeChapterFiles(input)))
    }

    @Test
    fun malformedSyncFilesAndIncompleteEntriesDoNotHideValidMp3Tracks() {
        val json = """[null,{"fileUri":" "},{"fileUri":"content://book/3","durationMs":4200}]"""
        val expected = Mp3ChapterFileMeta(2, "Chapter 3", "Chapter 3.mp3", "content://book/3", 0, 0, 4200)
        assertEquals(listOf(expected), SyncAlignmentSerializer.decodeChapterFiles(json))
        assertEquals(emptyList<Mp3ChapterFileMeta>(), SyncAlignmentSerializer.decodeChapterFiles("[{"))
        assertNull(SyncAlignmentSerializer.decodeBookSyncMap("{"))
    }

    @Test
    fun seekingMatchesALinearOracleAcrossChapterBoundariesAndGaps() {
        val random = Random(24)
        var cursor = 3_000_000_000L
        val timeline = List(512) { index ->
            val start = cursor + random.nextInt(0, 500)
            val end = start + random.nextInt(1, 1000)
            cursor = end
            SyncAlignmentSegment(index / 32, index % 32, "Line $index", start, end)
        }
        val positions = timeline.flatMap { listOf(it.startMs - 1, it.startMs, it.endMs - 1, it.endMs) } +
            listOf(0L, Long.MAX_VALUE)
        for (position in positions) {
            val expected = timeline.lastOrNull { it.startMs <= position } ?: timeline.first()
            assertEquals("position $position", expected, SyncAlignmentSerializer.findSegmentAtPosition(timeline, position))
        }
        assertNull(SyncAlignmentSerializer.findSegmentAtPosition(emptyList(), 0))
    }
}
