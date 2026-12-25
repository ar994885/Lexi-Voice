package com.example.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [VolumeProgressRules]. Pure Kotlin, no Android dependencies, so this runs on
 * the JVM: ./gradlew testStandardDebugUnitTest
 *
 * The case these exist for: a book with five linked volumes opened whichever row came first,
 * so a book sitting at chapter 103 opened the audiobook that starts at chapter 1.
 */
class VolumeProgressRulesTest {

    private fun volume(
        id: Long,
        offset: Int,
        count: Int,
        playedAt: Long = 0L,
        finished: Boolean = false
    ) = VolumeProgressRules.VolumeRef(
        id = id,
        chapterOffset = offset,
        chapterCount = count,
        lastPlayedAt = playedAt,
        isFinished = finished
    )

    /** The real shape: 99 / 100 / 100 / 100 / 42 chapters, starting at book chapters 0/99/199/299/399. */
    private val series = listOf(
        volume(1, 0, 99, playedAt = 10L),
        volume(2, 99, 100, playedAt = 40L),
        volume(3, 199, 100, playedAt = 30L),
        volume(4, 299, 100, playedAt = 20L),
        volume(5, 399, 42, playedAt = 5L)
    )

    @Test
    fun `a chapter opens the volume that contains it`() {
        assertEquals(1L, VolumeProgressRules.activeVolume(series, 0)?.id)
        assertEquals(1L, VolumeProgressRules.activeVolume(series, 98)?.id)
        assertEquals(2L, VolumeProgressRules.activeVolume(series, 99)?.id)
        assertEquals(2L, VolumeProgressRules.activeVolume(series, 198)?.id)
        assertEquals(3L, VolumeProgressRules.activeVolume(series, 199)?.id)
        assertEquals(5L, VolumeProgressRules.activeVolume(series, 440)?.id)
    }

    @Test
    fun `a chapter past every volume falls back to the one played most recently`() {
        // Volume 2 was played last, so a chapter beyond the map still opens something useful
        // rather than nothing.
        assertEquals(2L, VolumeProgressRules.activeVolume(series, 999)?.id)
    }

    @Test
    fun `no volumes means nothing to open`() {
        assertNull(VolumeProgressRules.activeVolume(emptyList(), 0))
    }

    @Test
    fun `a whole-book audiobook is chosen whatever the chapter`() {
        val whole = listOf(volume(1, 0, 441, playedAt = 1L))

        assertEquals(1L, VolumeProgressRules.activeVolume(whole, 0)?.id)
        assertEquals(1L, VolumeProgressRules.activeVolume(whole, 440)?.id)
    }

    @Test
    fun `the end of the volume counts as the end`() {
        assertTrue(VolumeProgressRules.isAtEnd(59_000L, 60_000L))
        assertTrue(VolumeProgressRules.isAtEnd(58_500L, 60_000L))
        assertFalse(VolumeProgressRules.isAtEnd(50_000L, 60_000L))
        // A volume with no known length is never "at the end".
        assertFalse(VolumeProgressRules.isAtEnd(0L, 0L))
    }

    @Test
    fun `reaching the end marks the volume finished`() {
        assertTrue(VolumeProgressRules.finishedAfter(false, 59_500L, 60_000L))
    }

    @Test
    fun `rewinding reopens a finished volume`() {
        assertFalse(VolumeProgressRules.finishedAfter(true, 10_000L, 60_000L))
    }

    @Test
    fun `a small scrub near the end keeps the flag as it was`() {
        // Between the reopen tolerance and the end tolerance: neither finished nor reopened.
        assertTrue(VolumeProgressRules.finishedAfter(true, 55_000L, 60_000L))
        assertFalse(VolumeProgressRules.finishedAfter(false, 55_000L, 60_000L))
    }

    @Test
    fun `a volume with no duration keeps its flag`() {
        assertTrue(VolumeProgressRules.finishedAfter(true, 0L, 0L))
        assertFalse(VolumeProgressRules.finishedAfter(false, 0L, 0L))
    }

    @Test
    fun `the switch target is the volume's first chapter`() {
        assertEquals(199, VolumeProgressRules.switchTargetChapter(volume(3, 199, 100)))
    }
}
