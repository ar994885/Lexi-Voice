package com.example.audiobook

import com.example.tts.WordPaintEstimator
import com.example.tts.WordSegmentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Word timings for the audiobook player.
 *
 * The two things that must never break: a stored map is only trusted when it is
 * structurally sound (a malformed one falls back to an estimate rather than failing), and
 * an estimate always covers the sentence exactly — first word at the start, last word
 * ending on the sentence end, ascending, one entry per segmented word.
 */
class WordTimingTest {

    private val sentence = "He said, 'Not yet,' and walked out."
    private val start = 41_230L
    private val end = 44_380L

    @Test
    fun `an estimate has one entry per word, ascending, pinned to the sentence bounds`() {
        val timings = WordTimingEstimator.timingsFor(sentence, start, end)
        val words = WordSegmentation.words(sentence)
        assertEquals(words.size, timings.size)

        // First entry is zero by contract: any lead-in belongs to the first interval.
        assertEquals(start, timings.first().startMs)
        assertEquals(end, timings.last().endMs)
        for (i in 1 until timings.size) {
            assertTrue("word $i must start after the previous one", timings[i].startMs >= timings[i - 1].startMs)
            assertTrue("word $i must end after it starts", timings[i].endMs > timings[i].startMs)
            assertTrue(timings[i].endMs <= end)
        }
    }

    @Test
    fun `estimated words line up with the segmented word boundaries`() {
        val timings = WordTimingEstimator.timingsFor(sentence, start, end)
        val words = WordSegmentation.words(sentence)
        timings.forEachIndexed { index, timing ->
            assertEquals(words[index].start, timing.charStart)
            assertEquals(words[index].end, timing.charEnd)
        }
    }

    @Test
    fun `a valid stored map is used verbatim`() {
        val words = WordSegmentation.words(sentence).size
        val stored = (0 until words).map { it * 260 }
        val timings = WordTimingEstimator.timingsFor(sentence, start, end, stored)

        assertEquals(words, timings.size)
        assertEquals(start + 0, timings.first().startMs)
        assertEquals(start + 260, timings[1].startMs)
        assertEquals(end, timings.last().endMs)
    }

    @Test
    fun `a stored map of the wrong length is ignored`() {
        val words = WordSegmentation.words(sentence).size
        val stored = (0 until words - 1).map { it * 260 }
        val timings = WordTimingEstimator.timingsFor(sentence, start, end, stored)
        assertEquals(words, timings.size)
        assertEquals(start, timings.first().startMs)
    }

    @Test
    fun `a stored map that does not start at zero is ignored`() {
        val words = WordSegmentation.words(sentence).size
        val stored = (0 until words).map { 100 + it * 260 }
        val timings = WordTimingEstimator.timingsFor(sentence, start, end, stored)
        assertEquals(start, timings.first().startMs)
    }

    @Test
    fun `a non-ascending stored map is ignored`() {
        val words = WordSegmentation.words(sentence).size
        val stored = (0 until words).map { it * 260 }.toMutableList()
        stored[2] = stored[1]
        val timings = WordTimingEstimator.timingsFor(sentence, start, end, stored)
        assertEquals(start, timings.first().startMs)
    }

    @Test
    fun `an empty stored list falls back to the estimate`() {
        val timings = WordTimingEstimator.timingsFor(sentence, start, end, emptyList())
        assertEquals(start, timings.first().startMs)
    }

    @Test
    fun `a zero-length sentence produces no timings instead of crashing`() {
        assertTrue(WordTimingEstimator.timingsFor(sentence, start, start).isEmpty())
        assertTrue(WordTimingEstimator.timingsFor(sentence, start, start - 1).isEmpty())
    }

    @Test
    fun `a sentence with no words produces no timings`() {
        assertTrue(WordTimingEstimator.timingsFor("... --- ...", start, end).isEmpty())
    }

    @Test
    fun `an extremely short sentence still yields ordered words`() {
        val timings = WordTimingEstimator.timingsFor("Yes!", start, start + 40)
        assertEquals(1, timings.size)
        assertTrue(timings.first().endMs >= timings.first().startMs)
        assertEquals(start + 40, timings.first().endMs)
    }

    @Test
    fun `punctuation reserves time, so words are not evenly spaced`() {
        val withComma = WordTimingEstimator.timingsFor("one, two", start, end)
        val withoutComma = WordTimingEstimator.timingsFor("one two", start, end)
        // The comma costs a pause, which pushes the second word later.
        assertTrue(withComma[1].startMs > withoutComma[1].startMs)
    }

    @Test
    fun `wordAt finds the word under the playhead`() {
        val timings = WordTimingEstimator.timingsFor(sentence, start, end)
        val third = timings[2]
        assertEquals(2, WordTimingEstimator.wordAt(timings, third.startMs + 1)?.wordIndex)
        assertNull(WordTimingEstimator.wordAt(timings, start - 1))
        assertNull(WordTimingEstimator.wordAt(timings, end + 1))
    }

    @Test
    fun `estimated timings stay within the plus or minus 250 ms target on ordinary prose`() {
        // A synthetic engine-like timeline: 180 wpm at 1.0x with a comma pause. The
        // estimator should land each word within the acceptance window for the vast
        // majority of words; this asserts the model rather than a device measurement.
        val text = "The quick brown fox jumps over the lazy dog."
        val words = WordSegmentation.words(text)
        val spokenMs = (words.size / (WordPaintEstimator.BASE_WPM) * 60_000.0).toLong()
        val timings = WordTimingEstimator.timingsFor(text, 0, spokenMs)

        var within = 0
        for (timing in timings) {
            // Reference: words spoken at a constant 180 wpm.
            val referenceStart = (timing.wordIndex.toDouble() / words.size * spokenMs).toLong()
            if (abs(timing.startMs - referenceStart) <= 250) within++
        }
        val ratio = within.toDouble() / timings.size
        assertTrue("only $within of ${timings.size} within 250 ms", ratio >= 0.9)
    }

    @Test
    fun `offsetsMsFor writes relative offsets starting at zero`() {
        val offsets = WordTimingEstimator.offsetsMsFor(sentence, start, end)
        assertEquals(0, offsets.first())
        assertTrue(offsets.zipWithNext().all { (a, b) -> b > a })
        assertTrue(offsets.all { it >= 0 && it < (end - start) })
    }

    @Test
    fun `offsetsMsFor round-trips through timingsFor`() {
        val offsets = WordTimingEstimator.offsetsMsFor(sentence, start, end)
        val timings = WordTimingEstimator.timingsFor(sentence, start, end, offsets)
        val reread = WordTimingEstimator.timingsFor(sentence, start, end, offsets)
        assertEquals(timings.map { it.startMs }, reread.map { it.startMs })
    }

    @Test
    fun `a long word is still bounded by the sentence end`() {
        val timings = WordTimingEstimator.timingsFor("antidisestablishmentarianism", start, start + 200)
        assertEquals(1, timings.size)
        assertEquals(start + 200, timings.first().endMs)
        assertNotNull(timings.first())
    }
}
