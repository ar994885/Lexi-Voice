package com.example.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The spoken string and the map back to the screen must be produced by one pass, because
 * a paint that is one character out is worse than no paint at all.
 *
 * These tests pin both halves: the bytes handed to the engine (which must not change, or
 * exported audio starts sounding different from live reading) and the offsets (which are
 * new).
 */
class SpokenTextTest {

    private fun rule(find: String, replace: String, wholeWord: Boolean = false, ignoreCase: Boolean = true) =
        MappingRule(
            regex = if (wholeWord) {
                Regex("(?<![\\p{L}\\p{N}_])${Regex.escape(find)}(?![\\p{L}\\p{N}_])",
                    if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
            } else {
                Regex(Regex.escape(find), if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
            },
            replacement = replace
        )

    @Test
    fun `spoken text is identical to the legacy sanitize chain when there are no rules`() {
        val display = "  It was a bright   cold day [in April].\n\n"
        val spoken = SpokenTextBuilder.build(display, emptyList())
        assertEquals(SpokenTextBuilder.legacySanitize(display), spoken.text)
        assertTrue(spoken.mapped)
    }

    @Test
    fun `brackets become one space and runs of whitespace collapse`() {
        val spoken = SpokenTextBuilder.build("Hello (world)  {again}", emptyList())
        assertEquals("Hello world again", spoken.text)
    }

    @Test
    fun `a substituted name maps back to the whole original match`() {
        val display = "He said St. John was late."
        val spoken = SpokenTextBuilder.build(display, listOf(rule("St. John", "Sinjin")))

        assertEquals("He said Sinjin was late.", spoken.text)
        val at = spoken.text.indexOf("Sinjin")
        val displayRange = spoken.displayRange(at, at + "Sinjin".length)
        assertNotNull(displayRange)
        assertEquals("St. John", display.substring(displayRange!!.first, displayRange.last + 1))
    }

    @Test
    fun `offsets before a substitution still land on the right characters`() {
        val display = "Alpha St. John omega"
        val spoken = SpokenTextBuilder.build(display, listOf(rule("St. John", "Sinjin")))
        val alpha = spoken.text.indexOf("Alpha")
        val range = spoken.displayRange(alpha, alpha + 5)
        assertNotNull(range)
        assertEquals("Alpha", display.substring(range!!.first, range.last + 1))
    }

    @Test
    fun `offsets after a substitution are shifted by its length difference`() {
        val display = "St. John then spoke"
        val spoken = SpokenTextBuilder.build(display, listOf(rule("St. John", "Sinjin")))
        val at = spoken.text.indexOf("spoke")
        val range = spoken.displayRange(at, at + 5)
        assertNotNull(range)
        assertEquals("spoke", display.substring(range!!.first, range.last + 1))
    }

    @Test
    fun `chained rules compose, exactly like the chained regex replacements`() {
        val display = "Mr. Potter met St. John."
        val rules = listOf(rule("St. John", "Sinjin"), rule("Mr.", "Mister"))
        val spoken = SpokenTextBuilder.build(display, rules)
        assertEquals("Mister Potter met Sinjin.", spoken.text)

        val mister = spoken.text.indexOf("Mister")
        val range = spoken.displayRange(mister, mister + "Mister".length)
        assertEquals("Mr.", display.substring(range!!.first, range.last + 1))
    }

    @Test
    fun `a collapsed whitespace run maps to the whole run it replaced`() {
        val display = "one    two"
        val spoken = SpokenTextBuilder.build(display, emptyList())
        assertEquals("one two", spoken.text)
        val spaceAt = spoken.text.indexOf(' ')
        val range = spoken.displayRange(spaceAt, spaceAt + 1)
        assertNotNull(range)
        // Four spaces in the display, one space spoken: the map has to cover all four so
        // a range over the space cannot point at a single character.
        assertEquals(4, range!!.last - range.first + 1)
    }

    @Test
    fun `an unmapped build carries no segments and paints nothing`() {
        val spoken = SpokenTextBuilder.build("St. John", listOf(rule("St. John", "Sinjin")), buildMap = false)
        assertEquals("Sinjin", spoken.text)
        assertFalse(spoken.mapped)
        assertNull(spoken.displayRange(0, 3))
    }

    @Test
    fun `empty and whitespace-only sentences are handled`() {
        assertEquals("", SpokenTextBuilder.build("", emptyList()).text)
        assertEquals("", SpokenTextBuilder.build("   \n\t ", emptyList()).text)
        assertNull(SpokenTextBuilder.build("   ", emptyList()).displayRange(0, 1))
    }

    @Test
    fun `segment offsets are contiguous and cover the spoken text`() {
        val display = "A [bracketed] word, and St. John."
        val spoken = SpokenTextBuilder.build(display, listOf(rule("St. John", "Sinjin")))
        var cursor = 0
        for (segment in spoken.segments) {
            assertEquals(cursor, segment.spokenStart)
            assertTrue(segment.spokenEnd >= segment.spokenStart)
            cursor = segment.spokenEnd
        }
        assertEquals(spoken.text.length, cursor)
    }

    @Test
    fun `surrogate pairs keep their UTF-16 offsets`() {
        val display = "😀 emoji then St. John"
        val spoken = SpokenTextBuilder.build(display, listOf(rule("St. John", "Sinjin")))
        val at = spoken.text.indexOf("Sinjin")
        val range = spoken.displayRange(at, at + 6)
        assertNotNull(range)
        assertEquals("St. John", display.substring(range!!.first, range.last + 1))
    }

    @Test
    fun `rule replacement containing a dollar sign is literal`() {
        val display = "Cost A1 here"
        val spoken = SpokenTextBuilder.build(display, listOf(rule("A1", "\$one")))
        assertEquals("Cost \$one here", spoken.text)
    }
}
