package com.example.tts

import com.example.data.db.PronunciationRuleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one thing §5 of the brief is really about: live reading and exported audio must not
 * start sounding different for the same book because a rule was applied on one side only.
 *
 * Both now go through [SpokenTextBuilder]. These tests pin what each side gets:
 *
 *  - live (sanitize = true)  — rules, then brackets stripped and whitespace collapsed;
 *  - export (sanitize = false) — rules only, byte-for-byte what it produced before.
 *
 * Export deliberately keeps its old output. It has never stripped brackets, and changing
 * that would alter the audio of every book already exported.
 */
class SpokenTextParityTest {

    private fun rule(
        find: String,
        replace: String,
        wholeWord: Boolean = true,
        matchCase: Boolean = false,
        audio: Boolean = true,
        reader: Boolean = false,
        scope: com.example.data.db.PronunciationScope = com.example.data.db.PronunciationScope.GLOBAL,
        bookId: Long? = null
    ) = PronunciationRuleEntity(
        findText = find,
        replaceWith = replace,
        scope = scope,
        bookId = bookId,
        matchCase = matchCase,
        wholeWordOnly = wholeWord,
        applyToAudio = audio,
        applyToReaderText = reader
    )

    @Test
    fun `export output is exactly what the rules produce, with no sanitising`() {
        val text = "He said [St. John] was late,  and Mr. Potter agreed."
        val rules = listOf(rule("St. John", "Sinjin"), rule("Mr.", "Mister"))

        val shared = SpokenTextBuilder.build(
            display = text,
            rules = PronunciationProcessor.mappingRulesFor(rules, null),
            buildMap = false,
            sanitize = false
        ).text

        val legacy = PronunciationProcessor.applyAudioRules(
            rawText = text,
            rules = rules,
            bookId = null
        )

        assertEquals(legacy, shared)
        // And the brackets are still there: export has never removed them.
        assertTrue(shared.contains("["))
        assertTrue(shared.contains("  "))
    }

    @Test
    fun `live output strips brackets and collapses whitespace`() {
        val text = "He said [St. John] was late,  and Mr. Potter agreed."
        val rules = listOf(rule("St. John", "Sinjin"), rule("Mr.", "Mister"))

        val live = SpokenTextBuilder.build(
            display = text,
            rules = PronunciationProcessor.mappingRulesFor(rules, null)
        ).text

        assertEquals("He said Sinjin was late, and Mister Potter agreed.", live)
        assertTrue(!live.contains("["))
        assertTrue(!live.contains("  "))
    }

    @Test
    fun `rules that only apply to reader text never reach the engine`() {
        val text = "The harbour was quiet."
        val rules = listOf(rule("harbour", "harbor", audio = false, reader = true))

        val live = SpokenTextBuilder.build(text, PronunciationProcessor.mappingRulesFor(rules, null)).text
        val export = SpokenTextBuilder.build(
            text,
            PronunciationProcessor.mappingRulesFor(rules, null),
            sanitize = false
        ).text

        assertEquals(text, live)
        assertEquals(text, export)
    }

    @Test
    fun `book scoped rules apply only to their own book`() {
        val text = "Sirius spoke."
        val rules = listOf(
            rule("Sirius", "Sigh-rus", scope = com.example.data.db.PronunciationScope.BOOK, bookId = 7L)
        )

        val ownBook = SpokenTextBuilder.build(
            text,
            PronunciationProcessor.mappingRulesFor(rules, 7L),
            sanitize = false
        ).text
        val otherBook = SpokenTextBuilder.build(
            text,
            PronunciationProcessor.mappingRulesFor(rules, 8L),
            sanitize = false
        ).text

        assertEquals("Sigh-rus spoke.", ownBook)
        assertEquals(text, otherBook)
    }

    @Test
    fun `rule order is preserved, so a later rule can rewrite an earlier substitution`() {
        val text = "Mr. Smith."
        // Lower id first, exactly as the processor orders them.
        val rules = listOf(
            rule("Mr.", "Mister"),
            rule("Mister Smith", "the gentleman")
        )
        val out = SpokenTextBuilder.build(
            text,
            PronunciationProcessor.mappingRulesFor(rules, null),
            sanitize = false
        ).text
        assertEquals("the gentleman.", out)
    }

    @Test
    fun `whole word and case settings are honoured the same way as before`() {
        val text = "cat concatenate CAT"
        val rules = listOf(rule("cat", "dog", wholeWord = true, matchCase = false))
        val out = SpokenTextBuilder.build(
            text,
            PronunciationProcessor.mappingRulesFor(rules, null),
            sanitize = false
        ).text
        assertEquals("dog concatenate dog", out)
    }

    @Test
    fun `a disabled rule is ignored on both paths`() {
        val text = "Hello there."
        val disabled = PronunciationRuleEntity(
            findText = "Hello",
            replaceWith = "Goodbye",
            isEnabled = false
        )
        val live = SpokenTextBuilder.build(text, PronunciationProcessor.mappingRulesFor(listOf(disabled), null)).text
        val export = SpokenTextBuilder.build(
            text,
            PronunciationProcessor.mappingRulesFor(listOf(disabled), null),
            sanitize = false
        ).text
        assertEquals(text, live)
        assertEquals(text, export)
    }

    @Test
    fun `live text and export text agree wherever sanitising changes nothing`() {
        // No brackets, no double spaces: the two paths must produce the same bytes, which
        // is the case that matters for "the book sounds the same read aloud or exported".
        val text = "It was a bright cold day in April, and the clocks were striking thirteen."
        val rules = listOf(rule("April", "AY-pril", wholeWord = true, matchCase = true))

        val live = SpokenTextBuilder.build(text, PronunciationProcessor.mappingRulesFor(rules, null)).text
        val export = SpokenTextBuilder.build(
            text,
            PronunciationProcessor.mappingRulesFor(rules, null),
            sanitize = false
        ).text

        assertEquals(export, live)
    }
}
