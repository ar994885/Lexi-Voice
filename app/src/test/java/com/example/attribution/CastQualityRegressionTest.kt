package com.example.attribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the five defect shapes found by reviewing five real books
 * (see `cast-review-5-books.md`). Each test is one shape, with the input that produced it.
 *
 * The shapes:
 *  1. A word glued to the front of a name — `Despite Ji-won`, `Several Pujis`.
 *  2. A plural or possessive left on the end — `Dang Seo-rins` beside `Dang Seo-rin`.
 *  3. Mention counts above what the text can support — one line counted three times.
 *  4. Non-persons — `Japan`, `Kyoto`, `Twelve` — carrying speaking-character archetypes.
 *  5. A real character held at low confidence although the text mentions them constantly.
 */
class CastQualityRegressionTest {

    private val engine = SpeakerAttributionEngine()

    private fun analyze(
        vararg paragraphs: String,
        existingCast: List<CharacterProfile> = emptyList()
    ) = engine.analyzeParagraphs(
        paragraphs = paragraphs.mapIndexed { index, text -> ParagraphNode(index, text) },
        existingCast = existingCast
    )

    private fun ChapterAttributionResult.profile(name: String): CharacterProfile? =
        characters.firstOrNull { it.canonicalName.equals(name, ignoreCase = true) }

    private fun ChapterAttributionResult.candidateNames(): List<String> =
        candidates.map { it.canonicalName }

    // -------------------------------------------------------------------------------------
    // Shape 1: a word glued to the front of the name
    // -------------------------------------------------------------------------------------

    @Test
    fun `a sentence-initial adverb is not part of the name`() {
        // "Despite Ji-won's warning" is a sentence opening, not a character called
        // "Despite Ji-won". The adverb is dropped and the real name survives.
        assertEquals("Ji-won", NameLexicon.normalizeCandidateName("Despite Ji-won"))
        assertEquals("Ji-won", NameLexicon.normalizeCandidateName("Despite Ji-won's"))
        assertEquals("Puji", NameLexicon.normalizeCandidateName("Several Puji"))
        assertEquals("Yuri", NameLexicon.normalizeCandidateName("Another Yuri"))
        // A real name that merely starts with a capital is untouched.
        assertEquals("Marcus", NameLexicon.normalizeCandidateName("Marcus"))
        assertEquals("Lin Feng", NameLexicon.normalizeCandidateName("Lin Feng"))
    }

    @Test
    fun `a glued adverb does not create a second character`() {
        val result = analyze(
            "Despite Ji-won's warning, the door stayed shut.",
            "\u201CJi-won is right,\u201D the captain said.",
            "Ji-won nodded slowly.",
            "Despite Ji-won's protests, they went in.",
            "\u201CWe go now,\u201D Ji-won said."
        )
        val names = result.characters.map { it.canonicalName }
        assertFalse("no entry may begin with a sentence adverb: $names", names.any { it.startsWith("Despite ") })
        assertTrue("the real character is still there: $names", names.any { it.equals("Ji-won", ignoreCase = true) })
    }

    // -------------------------------------------------------------------------------------
    // Shape 2: a plural or possessive left on the end
    // -------------------------------------------------------------------------------------

    @Test
    fun `a possessive-s plural merges into the singular character`() {
        val result = analyze(
            "Dang Seo-rin walked to the window and looked out.",
            "\u201CWe should go,\u201D Dang Seo-rin said.",
            "Dang Seo-rins coat was still wet from the rain.",
            "\u201CNot yet,\u201D Dang Seo-rin said."
        )
        val names = result.characters.map { it.canonicalName }
        assertTrue("the character is in the cast: $names", names.any { it.equals("Dang Seo-rin", ignoreCase = true) })
        assertFalse("the plural variant is not a character of its own: $names", names.any { it.equals("Dang Seo-rins", ignoreCase = true) })
        assertEquals(
            "both spellings are one entry, with one mention count",
            1,
            result.characters.count { it.canonicalName.contains("Seo-rin", ignoreCase = true) }
        )
    }

    @Test
    fun `zero-width characters and non-breaking hyphens do not split a name`() {
        assertEquals("Xiao Hei", NameLexicon.foldForNames("Xiao\u200B Hei"))
        assertEquals("Ji-won", NameLexicon.foldForNames("Ji\u2011won"))
        // A Cyrillic lookalike inside an otherwise Latin word is folded to the Latin letter.
        assertEquals("Xiao Hei", NameLexicon.foldForNames("Xiao H\u0435i"))
        // Text with no Latin letters is left alone: this is not a homoglyph copy.
        assertEquals("\u0416\u0435\u043d\u044f", NameLexicon.foldForNames("\u0416\u0435\u043d\u044f"))
    }

    @Test
    fun `a plural variant is merged into its singular whatever the rank`() {
        val collector = CharacterEvidenceCollector()
        collector.registerName("Vera", "Vera sat down by the fire.", listOf("Vera"), 0)
        collector.registerName("Veras", "Veras coat was wet from the rain.", listOf("Veras"), 1)
        val evidence = mutableMapOf<String, CharacterEvidence>()
        collector.evidenceMap().forEach { (k, v) -> evidence[k] = v }

        val lookup = BayesianGenderClassifier().buildAliasCanonicalMap(evidence, emptyMap())

        assertEquals("Vera", lookup[NameLexicon.key("Veras")])
    }

    @Test
    fun `a name that ends in s is only cut when the singular is a real candidate`() {
        val collector = CharacterEvidenceCollector()
        collector.registerName("Reyes", "Reyes lit a cigarette.", listOf("Reyes"), 0)
        collector.registerName("Moss", "Moss watched the door.", listOf("Moss"), 1)
        val evidence = mutableMapOf<String, CharacterEvidence>()
        collector.evidenceMap().forEach { (k, v) -> evidence[k] = v }

        val lookup = BayesianGenderClassifier().buildAliasCanonicalMap(evidence, emptyMap())

        // No `Reye` and no `Mos` in this book, so neither name is trimmed to one.
        assertEquals("Reyes", lookup[NameLexicon.key("Reyes")])
        assertEquals("Moss", lookup[NameLexicon.key("Moss")])
    }

    // -------------------------------------------------------------------------------------
    // Shape 3: mention counts above what the text can support
    // -------------------------------------------------------------------------------------

    @Test
    fun `a mention is counted once, not once per pass`() {
        val result = analyze(
            "Lin Feng walked into the hall.",
            "\u201CGet out,\u201D Lin Feng said.",
            "Lin Feng waited."
        )
        val profile = result.profile("Lin Feng")
        assertNotNull("Lin Feng is in the cast", profile)
        // The name occurs three times in the chapter text and nowhere else.
        assertEquals("mentions must match the text", 3, profile!!.mentionCount)
    }

    @Test
    fun `a speaker resolved from a pronoun does not add a mention`() {
        val result = analyze(
            "Elena set the cup down.",
            "\u201CWhere were you?\u201D",
            "\u201CAt the docks,\u201D Marcus said."
        )
        val marcus = result.profile("Marcus")
        assertNotNull(marcus)
        assertEquals("Marcus is named once in the text", 1, marcus!!.mentionCount)
    }

    @Test
    fun `the stored count is not inflated by an earlier chapter's total`() {
        val existing = listOf(
            CharacterProfile(canonicalName = "Lin Feng", gender = Gender.MALE, mentionCount = 900)
        )
        val result = analyze(
            "Lin Feng walked into the hall.",
            "\u201CGet out,\u201D Lin Feng said."
        , existingCast = existing)
        val profile = result.profile("Lin Feng")
        assertNotNull(profile)
        assertEquals("this chapter's mentions only", 2, profile!!.mentionCount)
    }

    // -------------------------------------------------------------------------------------
    // Shape 4: non-persons
    // -------------------------------------------------------------------------------------

    @Test
    fun `a place name used in prepositional phrases is not a character`() {
        // The last line is the shape the review found: a bad attribution hands the place a line,
        // which is how `Japan`, `Kyoto` and `Sinuiju` reached the cast carrying a speaking
        // archetype. One speech verb does not outweigh four prepositional uses.
        val result = analyze(
            "They sailed to Japan in the spring.",
            "In Japan, the snow never melts.",
            "The road to Japan was long and cold.",
            "\u201CWe leave for Japan tomorrow,\u201D Kenji said.",
            "\u201CWe will win,\u201D Japan said."
        )
        val names = result.characters.map { it.canonicalName }
        assertFalse("a place is not a speaker: $names", names.any { it.equals("Japan", ignoreCase = true) })
        assertTrue("the person who speaks is: $names", names.any { it.equals("Kenji", ignoreCase = true) })
        assertTrue(
            "the place is offered for review instead of vanishing",
            result.candidates.any { it.canonicalName.equals("Japan", ignoreCase = true) }
        )
    }

    @Test
    fun `a number word is not a character`() {
        assertTrue(
            "a bare number word names a thing, not a person",
            NameLexicon.normalizeCandidateName("Twelve") == null
        )
        assertTrue(
            "an ordinal label names a thing, not a person",
            NameLexicon.normalizeCandidateName("Number Four") == null
        )
    }

    // -------------------------------------------------------------------------------------
    // Shape 5: a well-attested character held at low confidence
    // -------------------------------------------------------------------------------------

    @Test
    fun `plenty of evidence lifts confidence above the review threshold`() {
        // No gendered pronoun and no lexicon hit, so the gender decision alone says nothing.
        // The mention count is what makes this a character, and confidence has to say so.
        val paragraphs = (1..12).map { i ->
            if (i % 4 == 0) "\u201CTake the north road,\u201D Yuri said." else "Yuri counted the wagons again."
        }
        val result = analyze(*paragraphs.toTypedArray())
        val profile = result.profile("Yuri")
        assertNotNull(profile)
        assertTrue(
            "a character mentioned ${profile!!.mentionCount} times is not a 0.5-confidence guess",
            profile.confidence >= 0.70f
        )
    }

    @Test
    fun `a single stray mention stays at low confidence`() {
        val paragraphs = arrayOf(
            "Yuri counted the wagons again.",
            "\u201CWe should go,\u201D Marcus said.",
            "Elena nodded."
        )
        val result = analyze(*paragraphs)
        val candidate = result.candidates.firstOrNull { it.canonicalName == "Yuri" }
        assertNotNull("one mention does not earn a place in the cast", candidate)
        assertTrue("one mention is not evidence", candidate!!.confidence < 0.70f)
    }

    @Test
    fun `the paragraph preprocessor folds zero-width characters before any name is read`() {
        val paragraphs = XhtmlParagraphPreprocessor.parseXhtml(
            "<html><body><p>Xiao\u200B Hei said, \u201CHi.\u201D</p></body></html>"
        )
        assertEquals("Xiao Hei said, \u201CHi.\u201D", paragraphs.first().rawText)
    }

    @Test
    fun `a whole-book reconcile counts each chapter once and ignores a stale saved count`() {
        val chapters = listOf(
            ChapterCastEvidence(
                chapterIndex = 0,
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Lin Feng",
                        gender = Gender.MALE,
                        confidence = 0.9f,
                        mentionCount = 2,
                        speechTagHits = 1
                    )
                ),
                speakingNames = setOf("Lin Feng")
            ),
            ChapterCastEvidence(
                chapterIndex = 1,
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Lin Feng",
                        gender = Gender.MALE,
                        confidence = 0.9f,
                        mentionCount = 3,
                        speechTagHits = 1
                    )
                ),
                speakingNames = setOf("Lin Feng")
            )
        )
        // The saved cast still carries the inflated count an earlier version wrote.
        val stale = listOf(
            CharacterProfile(
                canonicalName = "Lin Feng",
                gender = Gender.MALE,
                confidence = 0.9f,
                mentionCount = 3639
            )
        )

        val plan = CastReconciler.reconcile(chapters, savedCast = stale)

        val profile = plan.profiles.first { it.canonicalName == "Lin Feng" }
        assertEquals("2 + 3 mentions across two chapters", 5, profile.mentionCount)
    }

    // -------------------------------------------------------------------------------------
    // The cast is the authority on who speaks
    // -------------------------------------------------------------------------------------

    @Test
    fun `a line is never voiced by somebody the cast refused`() {
        // The place rule keeps `Japan` out of the cast; the decoder still hands it a line. The
        // line has to fall back to narration, or the cast list and the audiobook disagree.
        val result = analyze(
            "They sailed to Japan in the spring.",
            "In Japan, the snow never melts.",
            "The road to Japan was long and cold.",
            "\u201CWe leave for Japan tomorrow,\u201D Kenji said.",
            "\u201CWe will win,\u201D Japan said."
        )
        val speakers = result.segments.filter { it.isDialogue }.map { it.speaker }.distinct()
        assertFalse("nobody outside the cast may hold a line: $speakers", speakers.any { it.equals("Japan", ignoreCase = true) })
        assertEquals(
            "the line still reads, as narration",
            "Narrator",
            result.segments.first { it.isDialogue && it.text.contains("We will win") }.speaker
        )
    }

    @Test
    fun `every speaking line belongs to a character in the cast`() {
        val result = analyze(
            "Xia Li drew his sword.",
            "\u201CRoar!\u201D Xia Li shouted.",
            "Tiger's Roar!",
            "\u201CStand aside, Elena.\u201D",
            "\u201CNever,\u201D she said.",
            "\u201CChinese medicine has its own logic,\u201D the old doctor said.",
            "\u201CWe go,\u201D Marcus said."
        )
        val cast = result.characters.map { NameLexicon.key(it.canonicalName) }.toSet()
        val stray = result.segments
            .filter { it.isDialogue }
            .map { it.speaker }
            .filterNot { it.equals("Narrator", ignoreCase = true) }
            .filterNot { NameLexicon.key(it) in cast }
            .distinct()
        assertTrue("these speak but are not in the cast: $stray", stray.isEmpty())
    }

    @Test
    fun `a word that is only ever possessed is not a character`() {
        // `Tiger's Roar!` is a technique, not a person. It held two lines in a real chapter
        // because the decoder had nowhere else to put them.
        val result = analyze(
            "Xia Li steadied his stance.",
            "Tiger's Roar!",
            "\u201CDie!\u201D Xia Li roared.",
            "A deep roar rang out."
        )
        assertFalse(
            "a possessed noun is not a speaker: ${result.characters.map { it.canonicalName }}",
            result.characters.any { it.canonicalName.equals("Roar", ignoreCase = true) }
        )
        assertFalse(
            "and it is not offered as a speaking candidate either",
            result.candidates.any { it.canonicalName.equals("Roar", ignoreCase = true) && it.confidence >= 0.5f }
        )
    }

    // -------------------------------------------------------------------------------------
    // An alias merge must not swallow a second person
    // -------------------------------------------------------------------------------------

    @Test
    fun `two people whose names differ by a trailing s stay two people`() {
        val result = analyze(
            "\u201CHold the line,\u201D Sam said.",
            "\u201CFall back,\u201D Sams said.",
            "Sam raised a hand.",
            "Sams lowered his blade."
        )
        val names = result.characters.map { it.canonicalName }
        assertTrue("Sam is his own character: $names", names.any { it.equals("Sam", ignoreCase = true) })
        assertTrue("Sams is his own character: $names", names.any { it.equals("Sams", ignoreCase = true) })
        assertEquals(
            "each keeps his own line",
            listOf("Sam", "Sams"),
            listOf("Hold the line", "Fall back").map { text ->
                result.segments.first { it.isDialogue && it.text.contains(text) }.speaker
            }
        )
    }

    // -------------------------------------------------------------------------------------
    // The rules must not eat real names
    // -------------------------------------------------------------------------------------

    @Test
    fun `short names and title-bearing names survive the new filters`() {
        assertEquals("Li", NameLexicon.normalizeCandidateName("Li"))
        assertEquals("Elder Lin", NameLexicon.normalizeCandidateName("Elder Lin"))
        assertEquals("Chen Yuan", NameLexicon.normalizeCandidateName("Chen Yuan"))
        assertEquals("Chen Yun", NameLexicon.normalizeCandidateName("Chen Yun"))
        assertNull(NameLexicon.normalizeCandidateName("Another"))
        assertNull(NameLexicon.normalizeCandidateName("Having"))
    }
}
