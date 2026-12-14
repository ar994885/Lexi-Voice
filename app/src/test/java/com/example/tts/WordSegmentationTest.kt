package com.example.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordSegmentationTest {

    @Test
    fun `plain prose splits on spaces and punctuation`() {
        val words = WordSegmentation.words("It was a bright cold day.")
        assertEquals(listOf("It", "was", "a", "bright", "cold", "day"), words.map { "It was a bright cold day.".substring(it.start, it.end) })
    }

    @Test
    fun `an offset on punctuation snaps to the nearest word`() {
        val text = "Hello, world!"
        val words = WordSegmentation.words(text)
        val comma = text.indexOf(',')
        val word = WordSegmentation.wordAt(words, comma)
        assertNotNull(word)
        assertEquals("Hello", text.substring(word!!.start, word.end))
    }

    @Test
    fun `a range over two words returns both`() {
        val text = "alpha beta gamma"
        val words = WordSegmentation.words(text)
        val touched = WordSegmentation.wordsInRange(words, 0, 10)
        assertEquals(2, touched.size)
        assertEquals("alpha", text.substring(touched[0].start, touched[0].end))
        assertEquals("beta", text.substring(touched[1].start, touched[1].end))
    }

    @Test
    fun `a range inside one word returns one word`() {
        val text = "extraordinary claim"
        val words = WordSegmentation.words(text)
        val touched = WordSegmentation.wordsInRange(words, 2, 5)
        assertEquals(1, touched.size)
        assertEquals("extraordinary", text.substring(touched[0].start, touched[0].end))
    }

    @Test
    fun `CJK runs are treated as words rather than dropped`() {
        val text = "日本語のテキストです"
        val words = WordSegmentation.words(text)
        assertTrue(words.isNotEmpty())
        assertEquals(0, words.first().start)
    }

    @Test
    fun `Thai text produces at least one paintable span`() {
        val text = "ภาษาไทยไม่มีช่องว่าง"
        val words = WordSegmentation.words(text)
        assertTrue(words.isNotEmpty())
    }

    @Test
    fun `combining marks stay attached to their base letter`() {
        val text = "cafe\u0301 noir"
        val words = WordSegmentation.words(text)
        assertEquals(2, words.size)
        assertEquals(text.length - 5, words[0].length)
    }

    @Test
    fun `text with no words at all yields nothing to paint`() {
        assertTrue(WordSegmentation.words("... --- ...").isEmpty())
        assertTrue(WordSegmentation.words("").isEmpty())
    }

    @Test
    fun `offsets are UTF-16 code units, so surrogate pairs count as two`() {
        val text = "😀 word"
        val words = WordSegmentation.words(text)
        assertEquals(1, words.size)
        assertEquals(3, words[0].start)
    }
}
