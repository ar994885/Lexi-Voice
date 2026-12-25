package com.example.attribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioural tests for the deterministic attribution engine.
 *
 * These run on the plain JVM: the whole `attribution` package is pure Kotlin, so the cases below
 * need no Android, no Robolectric and no device. Each test names the spec case it covers.
 */
class SpeakerAttributionTest {

    private val engine = SpeakerAttributionEngine()

    private fun analyze(vararg paragraphs: String, config: CastNarrativeConfig = CastNarrativeConfig()) =
        engine.analyzeParagraphs(
            paragraphs = paragraphs.mapIndexed { index, text -> ParagraphNode(index, text) },
            narrativeConfig = config
        )

    private fun ChapterAttributionResult.dialogue() = segments.filter { it.isDialogue }

    private fun ChapterAttributionResult.speakerOf(quoteText: String): String? =
        segments.firstOrNull { it.isDialogue && it.text.contains(quoteText, ignoreCase = true) }?.speaker

    private fun ChapterAttributionResult.genderOf(name: String): Gender? =
        characters.firstOrNull { it.canonicalName.equals(name, ignoreCase = true) }?.gender

    // ---------------------------------------------------------------------------------------
    // Spec case 1: untagged ping-pong corrected by a future anchor tag through the decoder
    // ---------------------------------------------------------------------------------------

    @Test
    fun `untagged ping-pong is resolved backwards from a later anchor tag`() {
        val result = analyze(
            "Elena set the cup down between them.",
            "\u201CWhere were you last night?\u201D",
            "\u201CAt the docks.\u201D",
            "\u201CYou should have told me.\u201D",
            "\u201CI know,\u201D Marcus said."
        )

        // The anchor is fixed by Pass 1 at confidence 1.0.
        assertEquals("Marcus", result.speakerOf("I know"))
        // The three untagged turns alternate backwards from it: A-B-A-B.
        assertEquals("Elena", result.speakerOf("Where were you"))
        assertEquals("Marcus", result.speakerOf("At the docks"))
        assertEquals("Elena", result.speakerOf("You should have told"))

        val decoded = result.dialogue().filter { it.method == AttributionMethod.VITERBI_HMM }
        assertEquals(3, decoded.size)
        assertTrue("decoder confidences should be honest probabilities", decoded.all { it.confidence in 0.5f..0.95f })
    }

    // ---------------------------------------------------------------------------------------
    // Spec case 2: the vocative trap
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a character addressed inside the quote is never its speaker`() {
        val result = analyze(
            "\u201CListen to me, Marcus,\u201D Elena whispered."
        )

        assertEquals("Elena", result.speakerOf("Listen to me"))
        assertFalse(
            "Marcus is being addressed, not speaking",
            result.dialogue().any { it.speaker.equals("Marcus", ignoreCase = true) }
        )
    }

    @Test
    fun `vocative exclusion also blocks the decoder when the quote is untagged`() {
        // Nobody is named outside the quotes, so only the vocative and the pool can decide.
        val result = analyze(
            "Marcus folded his arms.",
            "\u201CYou are late, Elena.\u201D",
            "\u201CThe road was long,\u201D Marcus said."
        )

        assertEquals("Marcus", result.speakerOf("You are late"))
        assertEquals("Marcus", result.speakerOf("The road was long"))
    }

    // ---------------------------------------------------------------------------------------
    // Spec case 3: split quotes
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a split quote keeps one speaker across both halves`() {
        val result = analyze(
            "Marcus grabbed her arm.",
            "\u201CRun,\u201D he shouted, \u201Cbefore it's too late!\u201D"
        )

        val halves = result.dialogue()
        assertEquals("a split quote is two dialogue segments", 2, halves.size)
        assertEquals("Marcus", halves[0].speaker)
        assertEquals("Marcus", halves[1].speaker)
        assertEquals(AttributionMethod.HOBBS_PRONOUN, halves[0].method)
    }

    // ---------------------------------------------------------------------------------------
    // Spec case 4: xianxia / fantasy honorifics and pronoun resolution
    // ---------------------------------------------------------------------------------------

    @Test
    fun `xianxia honorifics drive gender and the decoder uses it`() {
        val result = analyze(
            "Senior Sister Mei folded her arms and waited.",
            "\u201CYou are late again.\u201D",
            "\u201CThe road was long,\u201D Young Master Chen said."
        )

        assertEquals(Gender.FEMALE, result.genderOf("Senior Sister Mei"))
        assertEquals(Gender.MALE, result.genderOf("Young Master Chen"))

        assertEquals("Young Master Chen", result.speakerOf("The road was long"))
        assertEquals("Senior Sister Mei", result.speakerOf("You are late again"))
    }

    @Test
    fun `honorific titles are stripped before alias matching`() {
        assertEquals("Mei", NameLexicon.stripLeadingHonorific("Senior Sister Mei"))
        assertEquals("Chen", NameLexicon.stripLeadingHonorific("Young Master Chen"))
        assertEquals("Lin", NameLexicon.stripLeadingHonorific("Elder Lin"))
        assertEquals("Senior Sister", NameLexicon.extractLeadingHonorific("Senior Sister Mei"))
        assertNull(NameLexicon.extractLeadingHonorific("Mei"))
    }

    // ---------------------------------------------------------------------------------------
    // Pass 5: alias clustering
    // ---------------------------------------------------------------------------------------

    @Test
    fun `aliases of one character collapse onto a single canonical profile`() {
        val result = analyze(
            "Lin Feng stepped into the hall.",
            "Elder Lin said nothing at all.",
            "\u201CWhere is he?\u201D Lin asked."
        )

        val lin = result.characters.filter {
            it.canonicalName.contains("Lin", ignoreCase = true)
        }
        assertEquals("Elder Lin, Lin and Lin Feng are one character", 1, lin.size)
        val profile = lin.single()
        assertEquals("Lin Feng", profile.canonicalName)
        assertTrue(profile.aliases.any { it.contains("Elder Lin") })
        assertTrue(profile.aliases.any { it.equals("Lin", ignoreCase = true) })
    }

    @Test
    fun `a gender conflict blocks an alias merge`() {
        val classifier = BayesianGenderClassifier()
        val collector = CharacterEvidenceCollector()
        collector.registerName("Mei", "Mei nodded and she smiled.")
        collector.registerName("Chen", "Chen nodded and he smiled.")

        val evidence = collector.evidenceMap().toMutableMap()
        val decisions = classifier.classifyAll(evidence, emptyMap(), CastNarrativeConfig())
        val aliasMap = classifier.buildAliasCanonicalMap(evidence, decisions)

        // Two unrelated names must not be merged into one another.
        assertEquals("Mei", aliasMap[NameLexicon.key("Mei")])
        assertEquals("Chen", aliasMap[NameLexicon.key("Chen")])
    }

    // ---------------------------------------------------------------------------------------
    // Pass 4: gender scoring
    // ---------------------------------------------------------------------------------------

    @Test
    fun `narrative pronouns decide gender over a name ending`() {
        val collector = CharacterEvidenceCollector()
        // "Andrea" ends in -a but the narration says he.
        collector.registerName("Andrea", "Andrea lifted the crate. He carried it outside and he set it down.")
        val classifier = BayesianGenderClassifier()
        val decision = classifier.classify(collector.evidenceFor("Andrea")!!, null)

        assertEquals(Gender.MALE, decision.gender)
        assertTrue("pronoun evidence must be present", decision.hasPronounEvidence)
        assertTrue("pronoun log-odds must dominate", decision.pronounLogOdds < 0)
    }

    @Test
    fun `pronouns inside quotation marks are ignored`() {
        val collector = CharacterEvidenceCollector()
        // Every gendered pronoun here is spoken, so none of it is evidence about Marcus.
        collector.registerName(
            "Marcus",
            "Marcus frowned. \u201CShe told me he would come, and she was right,\u201D he said."
        )
        val classifier = BayesianGenderClassifier()
        val decision = classifier.classify(collector.evidenceFor("Marcus")!!, null)

        assertEquals("only the narration's own pronoun counts", Gender.MALE, decision.gender)
        assertEquals(0.0, collector.evidenceFor("Marcus")!!.femalePronounWeight, 1e-9)
    }

    @Test
    fun `a closer pronoun outweighs a distant one`() {
        val near = CharacterEvidenceCollector()
        near.registerName("Aria", "Aria smiled and she laughed.")

        val far = CharacterEvidenceCollector()
        far.registerName(
            "Aria",
            "Aria stood at the far end of the long hall, past the pillars and the statues and the " +
                "cold braziers, and somewhere beyond all of it she was still waiting."
        )

        val classifier = BayesianGenderClassifier()
        val nearScore = classifier.classify(near.evidenceFor("Aria")!!, null).pronounLogOdds
        val farScore = classifier.classify(far.evidenceFor("Aria")!!, null).pronounLogOdds

        assertEquals(Gender.FEMALE, classifier.classify(near.evidenceFor("Aria")!!, null).gender)
        assertTrue("the near pronoun must score higher", nearScore > farScore)
    }

    @Test
    fun `morphology is only a fallback when nothing stronger exists`() {
        val classifier = BayesianGenderClassifier()
        val bare = CharacterEvidence("Rosalinda")
        val decision = classifier.classify(bare, null)

        assertEquals(0.0, decision.pronounLogOdds, 1e-9)
        assertEquals(0.0, decision.honorificLogOdds, 1e-9)
        // A name ending alone is not enough to cross the decision threshold.
        assertEquals(Gender.NEUTRAL, decision.gender)
        assertTrue(decision.morphologyLogOdds > 0.0)
    }

    @Test
    fun `titles outvote a name ending`() {
        val classifier = BayesianGenderClassifier()
        val evidence = CharacterEvidence(
            rawName = "Senior Brother Andrea",
            canonicalName = "Senior Brother Andrea",
            detectedTitles = linkedSetOf("Senior Brother")
        )
        val decision = classifier.classify(evidence, null)
        assertEquals(Gender.MALE, decision.gender)
    }

    // ---------------------------------------------------------------------------------------
    // Scene breaks, first person, persistence
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a scene break stops one scene's cast from bleeding into the next`() {
        val result = engine.analyzeParagraphs(
            paragraphs = listOf(
                ParagraphNode(0, "Elena waited by the gate."),
                ParagraphNode(1, "\u201CHe is late.\u201D"),
                ParagraphNode(2, "***", isSceneBreak = true),
                ParagraphNode(3, "Marcus climbed the hill."),
                ParagraphNode(4, "\u201CShe is early.\u201D"),
                ParagraphNode(5, "\u201CI am not,\u201D Marcus said.")
            )
        )

        assertEquals("Marcus", result.speakerOf("I am not"))
        assertEquals("Elena", result.speakerOf("He is late"))
    }

    @Test
    fun `first person dialogue resolves through the configured protagonist`() {
        val result = analyze(
            "The wind rose.",
            "\u201CI am ready,\u201D I said.",
            config = CastNarrativeConfig(
                narratorGender = Gender.NEUTRAL,
                firstPersonProtagonistName = "Aria",
                firstPersonProtagonistGender = Gender.FEMALE
            )
        )

        assertEquals("Aria", result.speakerOf("I am ready"))
        assertEquals(Gender.FEMALE, result.genderOf("Aria"))
    }

    @Test
    fun `narration between two quotes is emitted once`() {
        val result = analyze(
            "Marcus turned. \u201CFirst,\u201D he said, \u201Cwe wait.\u201D"
        )

        val narration = result.segments.filter { !it.isDialogue }.map { it.text }
        assertEquals(1, narration.count { it.contains("Marcus turned", ignoreCase = true) })
        // "he said," is the bridge between the halves and is narration exactly once.
        assertEquals(1, narration.count { it.contains("he said", ignoreCase = true) })
    }

    @Test
    fun `the persisted cast survives a round trip through json`() {
        val dir = createTempDir()
        try {
            val store = CharacterCastJsonStore(dir)
            val cast = CharacterCast(
                bookId = 7L,
                narrativeConfig = CastNarrativeConfig(
                    narratorGender = Gender.FEMALE,
                    firstPersonProtagonistName = "Aria",
                    firstPersonProtagonistGender = Gender.FEMALE
                ),
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Lin Feng",
                        aliases = listOf("Elder Lin", "Lin"),
                        gender = Gender.MALE,
                        confidence = 0.91f,
                        mentionCount = 12,
                        archetype = "Elder • Speaking character",
                        assignedVoiceId = "voice-1",
                        assignedEnginePackage = "com.example.tts",
                        assignedLocaleTag = "en-IN",
                        colorHex = "#C96528"
                    )
                )
            )
            store.save(cast)
            val loaded = store.load(7L)

            assertEquals(Gender.FEMALE, loaded.narrativeConfig.narratorGender)
            assertEquals("Aria", loaded.narrativeConfig.firstPersonProtagonistName)
            assertEquals(1, loaded.characters.size)
            val profile = loaded.characters.single()
            assertEquals("Lin Feng", profile.canonicalName)
            assertEquals(Gender.MALE, profile.gender)
            assertEquals(12, profile.mentionCount)
            assertTrue(profile.aliases.contains("Elder Lin"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an existing cast gender is inherited when the chapter says nothing new`() {
        val previous = listOf(
            CharacterProfile(canonicalName = "Elena", gender = Gender.FEMALE, confidence = 0.9f, mentionCount = 4)
        )
        val result = engine.analyzeParagraphs(
            paragraphs = listOf(ParagraphNode(0, "Elena looked at the door.")),
            existingCast = previous
        )

        val elena = result.characters.firstOrNull { it.canonicalName == "Elena" }
        assertNotNull(elena)
        assertEquals(Gender.FEMALE, elena!!.gender)
    }

    // ---------------------------------------------------------------------------------------
    // XHTML path
    // ---------------------------------------------------------------------------------------

    @Test
    fun `xhtml input is preprocessed into paragraphs before attribution`() {
        val xhtml = """
            <html><body>
              <h1>Chapter One</h1>
              <p>Marcus drew his blade.</p>
              <p>&#8220;Stand aside, Elena.&#8221;</p>
              <p>&#8220;Never,&#8221; she said.</p>
            </body></html>
        """.trimIndent()

        val result = engine.analyzeChapter(rawXhtml = xhtml, sentences = emptyList())

        assertEquals("Marcus", result.speakerOf("Stand aside"))
        assertEquals("Elena", result.speakerOf("Never"))
    }

    @Test
    fun `sentence alignment keeps mixed tags as narrator without losing quote speaker`() {
        val paragraphs = listOf(
            ParagraphNode(0, "Marcus spoke. \u201CWe leave now,\u201D he said.")
        )
        val sentences = listOf(
            com.example.epub.ReaderSentence(0, 0, 0, 13, "Marcus spoke."),
            com.example.epub.ReaderSentence(1, 0, 14, 34, "\u201CWe leave now,\u201D he said.")
        )
        val result = engine.analyzeParagraphs(paragraphs = paragraphs, sentences = sentences)

        assertEquals("Marcus", result.quotes.single().speaker)
        assertEquals("Narrator", result.sentenceSpeakers[1]?.speakerName)
        assertTrue(result.sentenceSpeakers[1]?.isMixed == true)
        assertEquals("Narrator", result.sentenceSpeakers[0]?.speakerName)
    }

    // ---------------------------------------------------------------------------------------
    // Cast admission: a name in the narration is not a character who speaks
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a name that never speaks is a candidate, not a cast member`() {
        val result = analyze(
            "Chen Yuan walked through the Chaos Gate.",
            "\u201CWait,\u201D Chen Yuan said."
        )

        assertEquals(listOf("Chen Yuan"), result.characters.map { it.canonicalName })
        val chaos = result.candidates.firstOrNull { it.canonicalName.contains("Chaos") }
        assertNotNull("the place name must still be offered for review", chaos)
        assertTrue(
            "the candidate carries the line that triggered it",
            chaos!!.triggerLine.contains("Chaos", ignoreCase = true)
        )
    }

    @Test
    fun `an ignored name never comes back`() {
        val paragraphs = listOf(
            ParagraphNode(0, "Chen Yuan walked through the Chaos Gate."),
            ParagraphNode(1, "\u201CWait,\u201D Chen Yuan said.")
        )
        val first = engine.analyzeParagraphs(paragraphs = paragraphs)
        assertTrue(first.candidates.any { it.canonicalName.contains("Chaos") })

        val second = engine.analyzeParagraphs(
            paragraphs = paragraphs,
            ignoredNames = setOf("Chaos Gate")
        )
        assertTrue(second.candidates.none { it.canonicalName.contains("Chaos") })
        assertTrue(second.characters.none { it.canonicalName.contains("Chaos") })
    }

    @Test
    fun `a character who only ever speaks is promoted without any narration mention`() {
        val result = analyze(
            "\u201CGet out,\u201D Marcus said."
        )
        assertEquals(listOf("Marcus"), result.characters.map { it.canonicalName })
        assertTrue(result.candidates.none { it.canonicalName.equals("Marcus", ignoreCase = true) })
    }

    // ---------------------------------------------------------------------------------------
    // Robustness: text that is not a tidy novel
    // ---------------------------------------------------------------------------------------

    @Test
    fun `empty input produces an empty result instead of throwing`() {
        val result = engine.analyzeParagraphs(paragraphs = emptyList())
        assertTrue(result.segments.isEmpty())
        assertTrue(result.characters.isEmpty())
        assertTrue(result.sentenceSpeakers.isEmpty())
    }

    @Test
    fun `a chapter of pure narration has no dialogue and no cast`() {
        val result = analyze(
            "The road ran east for three days.",
            "Rain fell without stopping."
        )
        assertTrue(result.dialogue().isEmpty())
        assertTrue(result.characters.isEmpty())
        assertEquals(2, result.segments.size)
    }

    @Test
    fun `an unclosed quote still produces one dialogue segment`() {
        val result = analyze("\u201CMarcus, wait, I did not mean")
        assertEquals(1, result.dialogue().size)
    }

    @Test
    fun `a paragraph mixing narration and two speakers keeps reading order`() {
        val result = analyze(
            "Elena stepped forward. \u201CWe should go,\u201D she said. Marcus shook his head. " +
                "\u201CNot yet,\u201D Marcus said."
        )
        assertEquals("Elena", result.speakerOf("We should go"))
        assertEquals("Marcus", result.speakerOf("Not yet"))
        val texts = result.segments.map { it.text }
        assertTrue(
            "segments must follow the paragraph, not be reordered",
            texts.indexOfFirst { it.contains("We should go") } <
                texts.indexOfFirst { it.contains("Not yet") }
        )
    }

    private fun createTempDir(): File =
        File.createTempFile("lexivoice-cast", "").let { file ->
            file.delete()
            file.mkdirs()
            file
        }
}
