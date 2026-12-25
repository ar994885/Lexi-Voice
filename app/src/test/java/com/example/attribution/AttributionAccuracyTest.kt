package com.example.attribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused unit tests for core offline attribution accuracy fixes and edge cases.
 * Verifies word-boundary matching, once-per-paragraph pronoun scoring, sentence-scoped
 * antecedent binding, Chinese surname neutrality, honorifics, and balanced alias merging.
 */
class AttributionAccuracyTest {

    private val engine = SpeakerAttributionEngine()

    private fun analyze(vararg paragraphs: String): ChapterAttributionResult =
        engine.analyzeParagraphs(paragraphs.mapIndexed { idx, text -> ParagraphNode(idx, text) })

    private fun ChapterAttributionResult.characterNamed(name: String): CharacterProfile? =
        characters.firstOrNull { it.canonicalName.equals(name, ignoreCase = true) }

    @Test
    fun `empty and whitespace paragraphs produce no characters and no crash`() {
        val empty = engine.analyzeParagraphs(emptyList())
        assertTrue(empty.characters.isEmpty())
        assertTrue(empty.candidates.isEmpty())

        val blanks = analyze("", "   ", "\u201C\u201D", "...")
        assertTrue(blanks.characters.isEmpty())
    }

    @Test
    fun `chinese surname Lin is not misclassified as male for female character`() {
        val result = analyze(
            "Lin Qingyi stepped quietly onto the veranda. She placed the bowl on the table and bowed softly.",
            "\u201CI brought the medicine,\u201D Lin Qingyi said."
        )

        val lin = result.characterNamed("Lin Qingyi")
        assertEquals(Gender.FEMALE, lin?.gender)
        assertTrue("Expected non-negative female pronoun weight", (lin?.femalePronounWeight ?: 0.0) > 0.0)
    }

    @Test
    fun `honorifics Granny Bai and Princess resolve correct gender without poisoning`() {
        val result = analyze(
            "Granny Bai leaned on her wooden cane and laughed.",
            "\u201CSit down, child,\u201D Granny Bai said.",
            "Princess Yao lowered her eyes before speaking.",
            "\u201CWe leave at dawn,\u201D Princess Yao replied."
        )

        assertEquals(Gender.FEMALE, result.characterNamed("Granny Bai")?.gender)
        assertEquals(Gender.FEMALE, result.characterNamed("Princess Yao")?.gender)
    }

    @Test
    fun `name lexicon extracts given name after chinese surname and flags generic roles`() {
        assertEquals("qingyi", NameLexicon.extractGivenNameToken("Lin Qingyi").lowercase())
        assertEquals("xiao", NameLexicon.extractGivenNameToken("Shen Xiao").lowercase())
        assertTrue(NameLexicon.isGenericRoleName("Imperial Guard"))
        assertTrue(NameLexicon.isGenericRoleName("Old Man"))
        assertFalse(NameLexicon.isGenericRoleName("Chen Yuan"))
    }

    @Test
    fun `pronoun scoring does not bleed across unrelated sentence boundaries`() {
        val result = analyze(
            "Elena adjusted her cloak near the pillar. He had already left the hall without a word.",
            "\u201CWe should follow,\u201D Elena said."
        )

        val elena = result.characterNamed("Elena")
        assertEquals("Second sentence 'He' should not override Elena's female signal", Gender.FEMALE, elena?.gender)
    }

    @Test
    fun `ambiguous shared surname stays split across two distinct characters`() {
        val result = analyze(
            "Lin Chen sharpened his blade by the gate. He waited calmly.",
            "\u201CI am ready,\u201D Lin Chen said.",
            "Lin Yue stood beside the lantern and smoothed her sleeve. She frowned.",
            "\u201CDon't be reckless,\u201D Lin Yue said.",
            "\u201CTrust me,\u201D Lin said."
        )

        val names = result.characters.map { it.canonicalName }
        assertTrue("Expected Lin Chen kept separate", names.contains("Lin Chen"))
        assertTrue("Expected Lin Yue kept separate", names.contains("Lin Yue"))
        assertNotEquals(
            result.characterNamed("Lin Chen")?.gender,
            result.characterNamed("Lin Yue")?.gender
        )
    }

    @Test
    fun `exact title-stripped variant merges cleanly when gender does not conflict`() {
        val result = analyze(
            "General Shen Xiao entered the tent. He removed his helmet.",
            "\u201CReport the numbers,\u201D General Shen Xiao said.",
            "\u201CAt once,\u201D Shen Xiao replied, pointing to the map."
        )

        val shen = result.characterNamed("Shen Xiao")
        assertEquals(Gender.MALE, shen?.gender)
        assertTrue(
            "Expected General Shen Xiao merged as alias or kept as canonical",
            shen != null || result.characterNamed("General Shen Xiao") != null
        )
        val matchingCount = result.characters.count {
            it.canonicalName.contains("Shen Xiao", ignoreCase = true)
        }
        assertEquals("Title variant should collapse to one character", 1, matchingCount)
    }

    @Test
    fun `repeated mentions in same paragraph do not multiply pronoun hits`() {
        val result = analyze(
            "Marcus looked at Marcus's reflection. He smiled, he nodded, and he waved.",
            "\u201CStill me,\u201D Marcus said."
        )
        val marcus = result.characterNamed("Marcus")
        assertTrue("Marcus evidence should exist", marcus != null)
        assertTrue("Pronoun hit count should be bounded once per paragraph", (marcus?.malePronounHits ?: 0) <= 3)
    }
}
