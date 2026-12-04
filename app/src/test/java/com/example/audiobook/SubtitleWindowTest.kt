package com.example.audiobook

import com.example.tts.WordSegmentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audiobook subtitle box's window.
 *
 * Fit is injected, so every case here states a real, checkable property — which sentences
 * are covered, what the box's text is, that a boundary crossing does not rebuild or
 * re-measure the window — without pretending to lay out text. The measurement itself is
 * Compose's, taken over exactly the string asserted here.
 */
class SubtitleWindowTest {

    /** A stand-in for the box: [charsPerLine] characters to a line, so overflow is real. */
    private fun measurer(charsPerLine: Int): (String) -> Int = { text ->
        if (text.isEmpty()) 0 else (text.length + charsPerLine - 1) / charsPerLine
    }

    /** A sentence of exactly [length] characters, with no spaces to break the arithmetic. */
    private fun block(index: Int, length: Int = 30): String =
        "s$index".padEnd(length, 'x')

    private fun sentences(vararg texts: String, startIndex: Int = 0): List<SubtitleSentence> =
        texts.mapIndexed { i, t -> SubtitleSentence(startIndex + i, t) }

    private fun blocks(count: Int, length: Int = 30): List<SubtitleSentence> =
        (0 until count).map { SubtitleSentence(it, block(it, length)) }

    private fun select(
        sentences: List<SubtitleSentence>,
        active: Int,
        maxLines: Int = 5,
        wordStart: Int? = null,
        previous: SubtitleWindow? = null,
        charsPerLine: Int = 40,
        paragraphIndex: Int = 0
    ): SubtitleWindow? = SubtitleWindowSelector.select(
        paragraphIndex = paragraphIndex,
        sentences = sentences,
        activeSentenceIndex = active,
        maxLines = maxLines,
        activeWordCharStart = wordStart,
        previous = previous,
        measureLines = measurer(charsPerLine)
    )

    @Test
    fun `one sentence paragraph shows that sentence`() {
        val s = sentences("Only one sentence here.")
        val w = select(s, active = 0)
        assertNotNull(w)
        assertEquals(1, w!!.pieces.size)
        assertEquals(0, w.activePieceIndex)
        assertFalse(w.oversize)
        assertEquals("Only one sentence here.", w.text)
        assertEquals(listOf(0), w.coveredSentenceIndices)
    }

    @Test
    fun `three sentence paragraph widens to the whole paragraph when it fits`() {
        val s = sentences("First one.", "Second one.", "Third one.")
        val w = select(s, active = 1, charsPerLine = 40)!!
        assertEquals(3, w.pieces.size)
        assertEquals(1, w.activePieceIndex)
        assertEquals("First one. Second one. Third one.", w.text)
        assertTrue(w.pieces[1].isActive)
        assertFalse(w.pieces[0].isActive)
        assertFalse(w.pieces[2].isActive)
    }

    @Test
    fun `ten sentence paragraph stops at the line cap`() {
        val s = blocks(10)
        val w = select(s, active = 5, charsPerLine = 30, maxLines = 5)!!
        assertTrue(w.pieces.size < s.size)
        assertTrue(measurer(30)(w.text) <= 5)
        assertTrue(w.coveredSentenceIndices.contains(5))
        assertTrue(w.pieces[w.activePieceIndex].isActive)
        assertEquals(5, w.pieces[w.activePieceIndex].sentenceIndex)
    }

    @Test
    fun `active first sentence prefers forward context`() {
        val s = blocks(4)
        val w = select(s, active = 0, charsPerLine = 40, maxLines = 2)!!
        assertEquals(listOf(0, 1), w.coveredSentenceIndices)
        assertEquals("${block(0)} ${block(1)}", w.text)
    }

    @Test
    fun `active last sentence takes backward context when forward is exhausted`() {
        val s = blocks(4)
        val w = select(s, active = 3, charsPerLine = 40, maxLines = 2)!!
        assertEquals(listOf(2, 3), w.coveredSentenceIndices)
        assertEquals(1, w.activePieceIndex)
    }

    @Test
    fun `active middle sentence expands both ways inside the cap`() {
        val s = blocks(5)
        val w = select(s, active = 2, charsPerLine = 40, maxLines = 3)!!
        assertTrue(measurer(40)(w.text) <= 3)
        assertTrue(w.coveredSentenceIndices.contains(2))
        assertEquals(3, w.pieces.size)
    }

    @Test
    fun `window is kept while the active sentence stays inside it`() {
        val s = blocks(3)
        var measured = 0
        val measure: (String) -> Int = { text ->
            measured++
            measurer(40)(text)
        }
        val first = SubtitleWindowSelector.select(
            paragraphIndex = 0,
            sentences = s,
            activeSentenceIndex = 0,
            maxLines = 5,
            measureLines = measure
        )!!
        assertEquals(3, first.pieces.size)
        val measurementsAfterFirst = measured

        val second = SubtitleWindowSelector.select(
            paragraphIndex = 0,
            sentences = s,
            activeSentenceIndex = 1,
            maxLines = 5,
            previous = first,
            measureLines = measure
        )!!
        // Same window, same text, no measurement — but the accent has moved.
        assertEquals(first.text, second.text)
        assertEquals(measurementsAfterFirst, measured)
        assertEquals(1, second.activePieceIndex)
        assertTrue(second.pieces[1].isActive)
        assertFalse(second.pieces[0].isActive)
    }

    @Test
    fun `paragraph change rebuilds the window`() {
        val first = select(blocks(2), active = 0, paragraphIndex = 0)!!
        val s2 = sentences("Cccc.", "Dddd.")
        val second = select(s2, active = 0, previous = first, paragraphIndex = 1)!!
        assertEquals("Cccc. Dddd.", second.text)
        assertEquals(1, second.paragraphIndex)
    }

    @Test
    fun `seek outside the window rebuilds it around the new sentence`() {
        val s = blocks(6)
        val first = select(s, active = 0, charsPerLine = 40, maxLines = 2)!!
        assertEquals(listOf(0, 1), first.coveredSentenceIndices)
        val afterSeek = select(s, active = 5, previous = first, charsPerLine = 40, maxLines = 2)!!
        assertTrue(afterSeek.coveredSentenceIndices.contains(5))
        assertEquals(5, afterSeek.activeSentenceIndex)
    }

    @Test
    fun `punctuation and leading whitespace survive the window text`() {
        val s = sentences("  \u201CHello there,\u201D she said.", "\u2014and left.")
        val w = select(s, active = 0, charsPerLine = 200)!!
        assertEquals("  \u201CHello there,\u201D she said. \u2014and left.", w.text)
    }

    @Test
    fun `repeated sentence text still resolves the right active sentence`() {
        val s = sentences("Same words.", "Same words.", "Same words.", startIndex = 10)
        val w = select(s, active = 12, charsPerLine = 200)!!
        assertEquals(12, w.activeSentenceIndex)
        assertEquals(2, w.activePieceIndex)
        assertEquals(listOf(10, 11, 12), w.coveredSentenceIndices)
    }

    @Test
    fun `an oversize sentence is sliced and its last words are reachable`() {
        val text = (0 until 40).joinToString(" ") { "word$it" }
        val s = sentences(text)
        val words = WordSegmentation.words(text)
        val lastWord = words.last()

        val atStart = select(s, active = 0, wordStart = 0, charsPerLine = 20, maxLines = 2)!!
        assertTrue(atStart.oversize)
        assertEquals(0, atStart.pieces[0].charStart)

        val atEnd = select(s, active = 0, wordStart = lastWord.start, charsPerLine = 20, maxLines = 2)!!
        assertTrue(atEnd.oversize)
        val slice = atEnd.pieces[0]
        assertTrue(slice.charStart <= lastWord.start)
        assertTrue(slice.charStart + slice.text.length >= lastWord.end)
        // The slice is a real substring of the sentence, at the offsets it claims.
        assertEquals(slice.text, text.substring(slice.charStart, slice.charStart + slice.text.length))
        assertTrue(measurer(20)(slice.text) <= 2)
    }

    @Test
    fun `an oversize slice holds while the word stays inside it and moves at a boundary`() {
        val text = (0 until 40).joinToString(" ") { "word$it" }
        val s = sentences(text)
        val words = WordSegmentation.words(text)
        val first = select(s, active = 0, wordStart = words[0].start, charsPerLine = 20, maxLines = 2)!!
        val inside = select(
            s,
            active = 0,
            wordStart = words[1].start,
            charsPerLine = 20,
            maxLines = 2,
            previous = first
        )!!
        assertEquals(first.pieces[0].charStart, inside.pieces[0].charStart)
        val moved = select(
            s,
            active = 0,
            wordStart = words[30].start,
            charsPerLine = 20,
            maxLines = 2,
            previous = first
        )!!
        assertFalse(first.pieces[0].charStart == moved.pieces[0].charStart)
    }

    @Test
    fun `a narrower box shows only the spoken sentence`() {
        val s = sentences("Aaaa bbbb cccc.", "Dddd eeee ffff.")
        val wide = select(s, active = 0, charsPerLine = 200, maxLines = 2)!!
        assertEquals(2, wide.pieces.size)
        val narrow = select(s, active = 0, charsPerLine = 8, maxLines = 2)!!
        assertEquals(1, narrow.pieces.size)
        assertEquals("Aaaa bbbb cccc.", narrow.text)
    }

    @Test
    fun `unknown active sentence yields no window`() {
        assertNull(select(sentences("Aaaa.", "Bbbb."), active = 99))
    }

    @Test
    fun `empty paragraph yields no window`() {
        assertNull(select(emptyList(), active = 0))
    }

    @Test
    fun `window text is exactly the joined candidate that was measured`() {
        val s = sentences("Aaaa.", "Bbbb.", "Cccc.")
        val w = select(s, active = 1, charsPerLine = 200)!!
        assertEquals(SubtitleWindowSelector.joinText(s, 0, 2), w.text)
    }

    @Test
    fun `cache key change drops the kept window`() {
        val cache = SubtitleWindowCache()
        val s = sentences("Aaaa.", "Bbbb.")
        cache.window(
            key = "a",
            paragraphIndex = 0,
            sentences = s,
            activeSentenceIndex = 0,
            maxLines = 5,
            activeWordCharStart = null,
            measureLines = measurer(200)
        )
        val kept = cache.window(
            key = "a",
            paragraphIndex = 0,
            sentences = s,
            activeSentenceIndex = 1,
            maxLines = 5,
            activeWordCharStart = null,
            measureLines = measurer(200)
        )!!
        assertEquals("Aaaa. Bbbb.", kept.text)

        val afterWidthChange = cache.window(
            key = "b",
            paragraphIndex = 0,
            sentences = s,
            activeSentenceIndex = 1,
            maxLines = 1,
            activeWordCharStart = null,
            measureLines = measurer(8)
        )!!
        assertEquals(1, afterWidthChange.pieces.size)
        assertEquals("Bbbb.", afterWidthChange.text)
    }
}
