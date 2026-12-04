package com.example.audiobook

import com.example.tts.WordSegmentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Synced Read-Along: the display blocks and the word mapping behind the glow.
 *
 * Both are pure, so the interesting cases are checkable without a device: that no text is
 * lost, that no block exceeds the line cap, that a break lands on a sentence end rather
 * than inside a number or a title, and that a word is only lit when the offsets provably
 * point at it.
 *
 * Fit is injected: [measure] stands in for the renderer at a fixed characters-per-line.
 * What this cannot show is the real Compose wrapping or what the glow looks like — those
 * are phone checks.
 */
class ReadAlongGlowTest {

    /** Characters to a rendered line, so overflow and block counts are real numbers. */
    private fun measure(charsPerLine: Int): (String) -> Int = { text ->
        if (text.isEmpty()) 0 else (text.length + charsPerLine - 1) / charsPerLine
    }

    private fun split(text: String, charsPerLine: Int, maxLines: Int = 10): List<ReadAlongBlock> =
        ReadAlongBlockSplitter.split(0, text, maxLines, measure(charsPerLine))

    private fun assertPartition(text: String, blocks: List<ReadAlongBlock>, maxLines: Int, charsPerLine: Int) {
        assertTrue("blocks must not be empty for non-empty text", blocks.isNotEmpty())
        assertEquals("first block starts at 0", 0, blocks.first().charStart)
        assertEquals("last block ends at the paragraph end", text.length, blocks.last().charEnd)
        blocks.forEachIndexed { i, block ->
            assertEquals("block text is the paragraph slice", text.substring(block.charStart, block.charEnd), block.text)
            if (i > 0) assertEquals("blocks are contiguous", blocks[i - 1].charEnd, block.charStart)
            assertTrue(
                "block $i is ${measure(charsPerLine)(block.text)} lines, over the cap",
                measure(charsPerLine)(block.text) <= maxLines
            )
        }
        assertEquals("no text lost or duplicated", text, blocks.joinToString("") { it.text })
    }

    // ---------------------------------------------------------------- splitting

    @Test
    fun `a short paragraph stays one block`() {
        val text = "One short paragraph. It fits."
        val blocks = split(text, charsPerLine = 40)
        assertEquals(1, blocks.size)
        assertEquals(text, blocks[0].text)
        assertEquals(0, blocks[0].charStart)
        assertEquals(text.length, blocks[0].charEnd)
    }

    @Test
    fun `a paragraph of exactly ten lines is not split`() {
        // 10 lines at 20 characters a line.
        val text = "x".repeat(200)
        val blocks = split(text, charsPerLine = 20)
        assertEquals(1, blocks.size)
        assertEquals(10, measure(20)(text))
    }

    @Test
    fun `a paragraph of eleven lines is split`() {
        val text = (0 until 40).joinToString(" ") { "word$it" }
        assertTrue("fixture must be over ten lines", measure(20)(text) > 10)
        val blocks = split(text, charsPerLine = 20)
        assertTrue("expected a split", blocks.size > 1)
        assertPartition(text, blocks, maxLines = 10, charsPerLine = 20)
    }

    @Test
    fun `a long paragraph splits into blocks that all fit`() {
        val text = (0 until 200).joinToString(" ") { "token$it" }
        val blocks = split(text, charsPerLine = 32)
        assertTrue(blocks.size > 5)
        assertPartition(text, blocks, maxLines = 10, charsPerLine = 32)
    }

    @Test
    fun `a break lands on a sentence end`() {
        val text = "First sentence is here. Second sentence follows on. Third one closes it out."
        val blocks = split(text, charsPerLine = 20, maxLines = 3)
        assertTrue(blocks.size > 1)
        assertTrue(
            "expected a sentence break, got <${blocks.first().text}>",
            blocks.first().text.trimEnd().endsWith(".")
        )
        assertPartition(text, blocks, maxLines = 3, charsPerLine = 20)
    }

    @Test
    fun `a closing bracket stays with the sentence it closes`() {
        val text = "The note ends here.] And the next sentence carries on for a while."
        val blocks = split(text, charsPerLine = 18, maxLines = 2)
        assertTrue(blocks.size > 1)
        assertTrue(
            "closing bracket must stay with the sentence, got <${blocks.first().text}>",
            blocks.first().text.trimEnd().endsWith(".]")
        )
    }

    @Test
    fun `a closing quote stays with the sentence it closes`() {
        val text = "She said it.\u201D Then the paragraph continues for several more words."
        val blocks = split(text, charsPerLine = 18, maxLines = 2)
        assertTrue(blocks.size > 1)
        assertTrue(
            "closing quote must stay with the sentence, got <${blocks.first().text}>",
            blocks.first().text.trimEnd().endsWith(".\u201D")
        )
    }

    @Test
    fun `a closing brace stays with the sentence it closes`() {
        val text = "The inserted block ends here.} And the paragraph carries on afterwards."
        val blocks = split(text, charsPerLine = 18, maxLines = 2)
        assertTrue(blocks.size > 1)
        assertTrue(
            "closing brace must stay with the sentence, got <${blocks.first().text}>",
            blocks.first().text.trimEnd().endsWith(".}")
        )
    }

    @Test
    fun `with no punctuation the break is at a bracket, then a word boundary`() {
        val text = "one two three (four five six) seven eight nine ten eleven twelve"
        val blocks = split(text, charsPerLine = 16, maxLines = 2)
        assertPartition(text, blocks, maxLines = 2, charsPerLine = 16)
        blocks.dropLast(1).forEach { block ->
            assertTrue(
                "block must end at whitespace or a bracket: <${block.text}>",
                block.text.last().isWhitespace() || block.text.last() == ')'
            )
        }
    }

    @Test
    fun `a decimal point is not a sentence end`() {
        val text = "Pi is about 3.14159 and it keeps going on and on without any stop."
        val blocks = split(text, charsPerLine = 18, maxLines = 2)
        assertPartition(text, blocks, maxLines = 2, charsPerLine = 18)
        blocks.dropLast(1).forEach { block ->
            assertFalse(
                "split inside a decimal: <${block.text}>",
                block.text.trimEnd().endsWith("3.") || block.text.trimEnd().endsWith(".")
            )
        }
    }

    @Test
    fun `an abbreviation is not a sentence end`() {
        val text = "Mr. Smith arrived early and waited by the door for a very long time."
        val blocks = split(text, charsPerLine = 18, maxLines = 2)
        assertPartition(text, blocks, maxLines = 2, charsPerLine = 18)
        assertFalse(
            "split after an abbreviation: <${blocks.first().text}>",
            blocks.first().text.trimEnd().endsWith("Mr.")
        )
    }

    @Test
    fun `text with no punctuation splits on a word boundary`() {
        val text = (0 until 60).joinToString(" ") { "plain$it" }
        val blocks = split(text, charsPerLine = 24, maxLines = 3)
        assertPartition(text, blocks, maxLines = 3, charsPerLine = 24)
        blocks.dropLast(1).forEach { block ->
            assertTrue(
                "block must end at a word boundary: <${block.text}>",
                block.text.last().isWhitespace()
            )
        }
    }

    @Test
    fun `a single unbroken word is still partitioned`() {
        val text = "y".repeat(300)
        val blocks = split(text, charsPerLine = 20, maxLines = 2)
        assertPartition(text, blocks, maxLines = 2, charsPerLine = 20)
    }

    @Test
    fun `a narrower column produces more blocks`() {
        val text = (0 until 80).joinToString(" ") { "word$it" }
        val wide = split(text, charsPerLine = 60)
        val narrow = split(text, charsPerLine = 20)
        assertTrue("narrower must not produce fewer blocks", narrow.size >= wide.size)
        assertPartition(text, narrow, maxLines = 10, charsPerLine = 20)
    }

    @Test
    fun `random paragraphs always partition within the cap`() {
        val random = java.util.Random(20261204L)
        val words = listOf(
            "the", "river", "3.14", "Mr.", "went", "on", "and", "on,",
            "\"quoted.\"", "[note.]", "end.", "however,", "it", "was", "e.g."
        )
        repeat(40) {
            val charsPerLine = 12 + random.nextInt(30)
            val count = 20 + random.nextInt(120)
            val text = (0 until count).joinToString(" ") { words[random.nextInt(words.size)] }
            val blocks = split(text, charsPerLine = charsPerLine)
            assertPartition(text, blocks, maxLines = 10, charsPerLine = charsPerLine)
        }
    }

    @Test
    fun `empty text yields no blocks`() {
        assertTrue(split("", charsPerLine = 20).isEmpty())
    }

    @Test
    fun `blocks keep the paragraph identity`() {
        val text = (0 until 100).joinToString(" ") { "word$it" }
        val blocks = ReadAlongBlockSplitter.split(7, text, 10, measure(24))
        assertTrue(blocks.size > 1)
        assertTrue(blocks.all { it.paragraphIndex == 7 })
    }

    // ----------------------------------------------------------------- mapping

    private fun timings(text: String) = WordTimingEstimator.timingsFor(text, 0L, 10_000L, null)

    @Test
    fun `the spoken word maps to its own characters in the paragraph`() {
        val sentence = "Hello world."
        val paragraph = "Hello world. Second sentence here."
        val t = timings(sentence)
        val second = t[1]
        val range = ReadAlongWordMapper.wordRange(
            paragraphText = paragraph,
            sentenceStartInParagraph = 0,
            sentenceText = sentence,
            timings = t,
            clockMs = second.startMs
        )
        assertNotNull(range)
        assertEquals("world", paragraph.substring(range!!.first, range.last + 1))
    }

    @Test
    fun `a repeated word lights the second occurrence, not the first`() {
        val sentence = "the cat and the dog"
        val t = timings(sentence)
        val words = WordSegmentation.words(sentence)
        val secondThe = t[3] // "the" at index 3
        val range = ReadAlongWordMapper.wordRange(sentence, 0, sentence, t, secondThe.startMs)!!
        assertEquals("the", sentence.substring(range.first, range.last + 1))
        assertEquals("second 'the'", words[3].start, range.first)
        assertTrue("must not point at the first 'the'", range.first != words[0].start)
    }

    @Test
    fun `the mapping is offset by the sentence start inside the paragraph`() {
        val first = "A first sentence. "
        val sentence = "Then the second one."
        val paragraph = first + sentence + " And a third."
        val t = timings(sentence)
        val range = ReadAlongWordMapper.wordRange(
            paragraphText = paragraph,
            sentenceStartInParagraph = first.length,
            sentenceText = sentence,
            timings = t,
            clockMs = t[1].startMs
        )!!
        assertEquals("the", paragraph.substring(range.first, range.last + 1))
        assertTrue(range.first > first.length)
    }

    @Test
    fun `a sentence that does not match the displayed text paints nothing`() {
        val paragraph = "Completely different words appear here."
        val range = ReadAlongWordMapper.wordRange(
            paragraphText = paragraph,
            sentenceStartInParagraph = 0,
            sentenceText = "Hello world.",
            timings = timings("Hello world."),
            clockMs = 100L
        )
        assertNull("mismatched text must not be painted", range)
    }

    @Test
    fun `a backward seek lights the earlier word, not the one before it`() {
        val sentence = "one two three four five"
        val t = timings(sentence)
        val forward = ReadAlongWordMapper.wordRange(sentence, 0, sentence, t, t[3].startMs)!!
        val backward = ReadAlongWordMapper.wordRange(sentence, 0, sentence, t, t[1].startMs)!!
        // Words are one, two, three, four, five: index 3 is "four", index 1 is "two".
        assertEquals("four", sentence.substring(forward.first, forward.last + 1))
        assertEquals("two", sentence.substring(backward.first, backward.last + 1))
        assertTrue("the earlier word sits further left", backward.first < forward.first)
    }

    @Test
    fun `a clock outside the sentence paints nothing`() {
        val sentence = "Hello world."
        val t = timings(sentence)
        assertNull(ReadAlongWordMapper.wordRange(sentence, 0, sentence, t, -5_000L))
        assertNull(ReadAlongWordMapper.wordRange(sentence, 0, sentence, t, 60_000L))
    }

    @Test
    fun `missing or impossible inputs paint nothing`() {
        val sentence = "Hello world."
        assertNull(ReadAlongWordMapper.wordRange(sentence, 0, sentence, emptyList(), 1_000L))
        assertNull(ReadAlongWordMapper.wordRange(sentence, -1, sentence, timings(sentence), 1_000L))
        assertNull(ReadAlongWordMapper.wordRange("short", 0, sentence, timings(sentence), 1_000L))
    }

    @Test
    fun `a word that falls in a later block still maps`() {
        val text = "Alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu."
        val blocks = split(text, charsPerLine = 16, maxLines = 1)
        assertTrue("expected several blocks", blocks.size > 2)
        val t = timings(text)
        val lastWordIndex = WordSegmentation.words(text).lastIndex
        val range = ReadAlongWordMapper.wordRange(text, 0, text, t, t[lastWordIndex].startMs)!!
        val block = blocks.first { it.contains(range.first) }
        assertEquals(
            "the word must sit inside the block that contains it",
            text.substring(range.first, range.last + 1),
            block.text.substring(range.first - block.charStart, range.last + 1 - block.charStart)
        )
    }
}
