package com.example.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The paced estimator that paints words on engines which report no ranges.
 *
 * It is a model, not a measurement, so what is asserted is its shape: one interval per
 * word, ordered, starting at zero, and shorter at a higher rate.
 */
class WordPaintEstimatorTest {

    @Test
    fun `one interval per word, ordered, starting at zero`() {
        val text = "It was a bright cold day in April."
        val words = WordSegmentation.words(text)
        val intervals = WordPaintEstimator.intervals(text, words, 1.0f)

        assertEquals(words.size, intervals.size)
        assertEquals(0L, intervals.first().first)
        for (i in intervals.indices) {
            assertTrue(intervals[i].second > intervals[i].first)
            if (i > 0) assertTrue(intervals[i].first >= intervals[i - 1].first)
        }
    }

    @Test
    fun `a faster rate shortens the whole sentence`() {
        val text = "The quick brown fox jumps over the lazy dog."
        val words = WordSegmentation.words(text)
        val slow = WordPaintEstimator.intervals(text, words, 0.75f)
        val fast = WordPaintEstimator.intervals(text, words, 2.0f)
        assertTrue(fast.last().second < slow.last().second)
    }

    @Test
    fun `a comma adds a pause before the next word`() {
        val withComma = WordPaintEstimator.intervals(
            "one, two",
            WordSegmentation.words("one, two"),
            1.0f
        )
        val gapWithComma = withComma[1].first - withComma[0].second

        val withoutComma = WordPaintEstimator.intervals(
            "one two",
            WordSegmentation.words("one two"),
            1.0f
        )
        val gapWithoutComma = withoutComma[1].first - withoutComma[0].second

        assertEquals(WordPaintEstimator.COMMA_PAUSE_MS, gapWithComma)
        assertTrue(gapWithoutComma < gapWithComma)
    }

    @Test
    fun `no words means no intervals`() {
        assertTrue(WordPaintEstimator.intervals("... ---", emptyList(), 1.0f).isEmpty())
    }

    @Test
    fun `a nonsensical rate falls back to 1x rather than dividing by zero`() {
        val text = "one two three"
        val words = WordSegmentation.words(text)
        val intervals = WordPaintEstimator.intervals(text, words, 0f)
        assertTrue(intervals.isNotEmpty())
        assertTrue(intervals.last().second > 0)
    }
}
