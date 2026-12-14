package com.example.attribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whole-book accumulation, the way the repository drives it.
 *
 * The repository analyses chapter by chapter through the same per-chapter pipeline
 * "Analyze Chapter" uses, handing the cast built so far to the next chapter as
 * `existingCast`. These tests drive the engine exactly that way, so the rules that decide
 * what a whole-book scan adds are exercised without Android, Room or a real EPUB.
 */
class WholeBookCastTest {

    private val engine = SpeakerAttributionEngine()

    /** Mirrors `CharacterVoiceRepository.analyzeWholeBook`: one call per chapter, cast carried forward. */
    private fun scanBook(chapters: List<List<String>>, initialCast: List<CharacterProfile> = emptyList()): List<ChapterAttributionResult> {
        val results = mutableListOf<ChapterAttributionResult>()
        var cast = initialCast
        chapters.forEachIndexed { chapterIndex, paragraphs ->
            val result = engine.analyzeParagraphs(
                paragraphs = paragraphs.mapIndexed { index, text -> ParagraphNode(index, text) },
                existingCast = cast
            )
            results.add(result)
            cast = result.characters
            // A chapter that contributes nothing must not drop the cast it inherited.
            assertTrue("chapter $chapterIndex kept the cast", cast.size >= result.characters.size)
        }
        return results
    }

    private fun ChapterAttributionResult.names() = characters.map { it.canonicalName }

    private fun ChapterAttributionResult.candidateNames() = candidates.map { it.canonicalName }

    /** The union the repository stores with the scan record. */
    private fun unionCandidates(results: List<ChapterAttributionResult>): List<String> =
        results.flatMap { it.candidateNames() }.distinct()

    // ---------------------------------------------------------------------------------------
    // Book-wide reconciliation (the pass that decides the cast from every chapter at once)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a stale entry is dropped and the reader's edits survive`() {
        val savedCast = listOf(
            // Promoted by an earlier, weaker scan. It never speaks anywhere in this book.
            CharacterProfile(
                canonicalName = "Chaos",
                gender = Gender.NEUTRAL,
                confidence = 0.5f,
                mentionCount = 4
            ),
            // A character the reader has edited by hand: their gender and voice are decisions.
            CharacterProfile(
                canonicalName = "Chen Yuan",
                gender = Gender.FEMALE,
                confidence = 0.99f,
                mentionCount = 9,
                assignedVoiceId = "v-9",
                assignedEnginePackage = "com.example.tts",
                assignedLocaleTag = "en-IN",
                colorHex = "#abcdef"
            )
        )

        val chapters = listOf(
            ChapterCastEvidence(
                chapterIndex = 0,
                characters = listOf(
                    CharacterProfile("Chen Yuan", gender = Gender.MALE, confidence = 0.8f, mentionCount = 3)
                ),
                speakingNames = setOf("Chen Yuan")
            ),
            ChapterCastEvidence(
                chapterIndex = 1,
                characters = listOf(
                    CharacterProfile("Chen Yuan", gender = Gender.MALE, confidence = 0.9f, mentionCount = 5)
                ),
                candidates = listOf(
                    CastCandidate(
                        canonicalName = "White Talent",
                        mentionCount = 2,
                        triggerLine = "The White Talent had not arrived."
                    )
                ),
                speakingNames = setOf("Chen Yuan")
            )
        )

        val result = CastReconciler.reconcile(
            chapters = chapters,
            savedCast = savedCast,
            userOwnedNames = setOf("Chen Yuan"),
            ignoredNames = emptySet()
        )

        assertEquals(listOf("Chaos"), result.droppedNames)
        assertTrue(result.profiles.none { it.canonicalName == "Chaos" })

        val chen = result.profiles.single { it.canonicalName == "Chen Yuan" }
        assertEquals("the reader's gender beats the engine's", Gender.FEMALE, chen.gender)
        assertEquals("v-9", chen.assignedVoiceId)
        assertEquals("com.example.tts", chen.assignedEnginePackage)
        assertEquals("en-IN", chen.assignedLocaleTag)
        assertEquals("#abcdef", chen.colorHex)

        assertTrue(result.candidates.any { it.canonicalName == "White Talent" })
    }

    @Test
    fun `a cancelled scan produces no plan, so nothing is written`() {
        val session = WholeBookScanSession(chaptersTotal = 3)
        session.record(
            ChapterCastEvidence(
                chapterIndex = 0,
                characters = listOf(CharacterProfile("Chen Yuan", gender = Gender.MALE)),
                speakingNames = setOf("Chen Yuan")
            )
        )
        session.cancel()

        // The gate every write sits behind: null means "leave the saved result alone".
        assertNull(
            session.plan(
                savedCast = listOf(CharacterProfile("Chaos", mentionCount = 3)),
                userOwnedNames = emptySet()
            )
        )
        assertFalse(session.record(ChapterCastEvidence(chapterIndex = 1)))
        assertNull(session.plan())
    }

    @Test
    fun `a scan that never reached the last chapter produces no plan either`() {
        val session = WholeBookScanSession(chaptersTotal = 3)
        session.record(ChapterCastEvidence(chapterIndex = 0))
        session.record(ChapterCastEvidence(chapterIndex = 1))

        assertNull(session.plan())
        assertFalse(session.isCancelled)

        session.record(ChapterCastEvidence(chapterIndex = 2))
        assertNotNull(session.plan())
    }

    @Test
    fun `the final cast lets an early chapter resolve a line it could not resolve alone`() {
        // Chapter 1 names nobody. "she said" cannot be resolved from this chapter alone,
        // and it stays with the narrator.
        val firstChapter = listOf(
            "They stood apart in the doorway.",
            "\u201CNot now,\u201D she said."
        )
        // Chapter 2 is where the reader learns who these two are.
        val secondChapter = listOf(
            "Elena left without a word. She closed the door.",
            "Marcus waited by the fire. He said nothing.",
            "\u201CDon't,\u201D Marcus said.",
            "\u201CI'm sorry,\u201D Elena said."
        )

        val alone = engine.analyzeParagraphs(
            paragraphs = firstChapter.mapIndexed { index, text -> ParagraphNode(index, text) }
        )
        assertEquals(
            "with no cast, the line cannot be attributed",
            "Narrator",
            alone.segments.first { it.isDialogue }.speaker
        )

        val second = engine.analyzeParagraphs(
            paragraphs = secondChapter.mapIndexed { index, text -> ParagraphNode(index, text) }
        )
        val reconciled = CastReconciler.reconcile(
            chapters = listOf(
                ChapterCastEvidence(
                    chapterIndex = 0,
                    characters = alone.characters,
                    candidates = alone.candidates,
                    speakingNames = alone.segments.filter { it.isDialogue }
                        .map { it.speaker }.filterNot { it == "Narrator" }.toSet()
                ),
                ChapterCastEvidence(
                    chapterIndex = 1,
                    characters = second.characters,
                    candidates = second.candidates,
                    speakingNames = second.segments.filter { it.isDialogue }
                        .map { it.speaker }.filterNot { it == "Narrator" }.toSet()
                )
            ),
            savedCast = emptyList()
        )

        assertEquals(Gender.FEMALE, reconciled.profiles.first { it.canonicalName == "Elena" }.gender)
        assertEquals(Gender.MALE, reconciled.profiles.first { it.canonicalName == "Marcus" }.gender)

        // The second pass over chapter 1, against the final cast, gets it right.
        val corrected = engine.analyzeParagraphs(
            paragraphs = firstChapter.mapIndexed { index, text -> ParagraphNode(index, text) },
            existingCast = reconciled.profiles
        )
        assertEquals("Elena", corrected.segments.first { it.isDialogue }.speaker)
    }

    @Test
    fun `a whole-book scan promotes speakers and only offers the rest`() {
        val results = scanBook(
            listOf(
                listOf(
                    "Chen Yuan stepped into the courtyard.",
                    "The White Talent had not arrived.",
                    "\u201CSo late,\u201D Chen Yuan said."
                ),
                listOf(
                    "The Zhou Family and the Qi Cultivator had gathered at the Chaos Gate.",
                    "\u201CNobody move,\u201D Chen Yuan said."
                )
            )
        )

        val cast = results.last().names()
        assertTrue("the character tied to dialogue is promoted", cast.contains("Chen Yuan"))

        // Named in the narration, never given a line: offered, not voiced. The review list
        // is a property of the whole book, so it is the union across chapters.
        val candidates = unionCandidates(results)
        listOf("White Talent", "Zhou Family", "Qi Cultivator", "Chaos").forEach { name ->
            assertTrue(
                "$name must not be promoted without evidence",
                cast.none { it.equals(name, ignoreCase = true) }
            )
            assertTrue(
                "$name must still be offered for review",
                candidates.any { it.contains(name, ignoreCase = true) }
            )
        }
    }

    @Test
    fun `a second scan of unchanged content does not grow the cast`() {
        val chapters = listOf(
            listOf(
                "Chen Yuan stepped into the courtyard.",
                "\u201CThe White Talent is late,\u201D Chen Yuan said."
            ),
            listOf(
                "The Zhou Family and the Qi Cultivator had gathered at the Chaos Gate.",
                "\u201CNobody move,\u201D Chen Yuan said."
            )
        )

        val first = scanBook(chapters).last()
        val second = scanBook(chapters).last()

        assertEquals(first.names(), second.names())
        assertEquals(unionCandidates(listOf(first)), unionCandidates(listOf(second)))
    }

    @Test
    fun `a scan adds a character who speaks only in a later chapter`() {
        val results = scanBook(
            listOf(
                listOf(
                    "Chen Yuan waited.",
                    "\u201CStill nothing,\u201D Chen Yuan said."
                ),
                listOf(
                    "Elena arrived at dusk.",
                    "\u201CI found it,\u201D Elena said."
                )
            )
        )

        assertTrue(results[0].names().contains("Chen Yuan"))
        assertTrue(results[0].names().none { it.equals("Elena", ignoreCase = true) })
        assertTrue("a later speaker joins the same cast", results[1].names().contains("Elena"))
        assertTrue("and the earlier character is kept", results[1].names().contains("Chen Yuan"))
    }

    @Test
    fun `reanalysis keeps the voice and gender a reader already assigned`() {
        val assigned = CharacterProfile(
            canonicalName = "Chen Yuan",
            gender = Gender.MALE,
            confidence = 0.95f,
            mentionCount = 3,
            assignedVoiceId = "voice-7",
            assignedEnginePackage = "com.example.tts",
            assignedLocaleTag = "en-IN",
            colorHex = "#123456"
        )

        val result = engine.analyzeParagraphs(
            paragraphs = listOf(
                ParagraphNode(0, "Chen Yuan stepped into the courtyard."),
                ParagraphNode(1, "\u201CThe White Talent is late,\u201D Chen Yuan said.")
            ),
            existingCast = listOf(assigned)
        )

        val profile = result.characters.firstOrNull { it.canonicalName == "Chen Yuan" }
        assertNotNull(profile)
        assertEquals("voice-7", profile!!.assignedVoiceId)
        assertEquals("com.example.tts", profile.assignedEnginePackage)
        assertEquals("en-IN", profile.assignedLocaleTag)
        assertEquals("#123456", profile.colorHex)
    }

    @Test
    fun `a chapter with no dialogue still returns the inherited cast`() {
        val results = scanBook(
            listOf(
                listOf(
                    "Chen Yuan waited.",
                    "\u201CStill nothing,\u201D Chen Yuan said."
                ),
                listOf(
                    "The road ran east for three days.",
                    "Rain fell without stopping."
                )
            )
        )

        assertTrue("the cast survives a chapter with nothing in it", results[1].names().contains("Chen Yuan"))
    }

    @Test
    fun `an ignored name stays out of the whole-book cast`() {
        val chapters = listOf(
            listOf(
                "Chen Yuan stepped into the courtyard.",
                "The White Talent had not arrived.",
                "\u201CSo late,\u201D Chen Yuan said."
            ),
            listOf(
                "The Zhou Family had gathered at the Chaos Gate.",
                "\u201CNobody move,\u201D Chen Yuan said."
            )
        )

        var cast = emptyList<CharacterProfile>()
        val candidates = mutableListOf<CastCandidate>()
        chapters.forEach { paragraphs ->
            val result = engine.analyzeParagraphs(
                paragraphs = paragraphs.mapIndexed { index, text -> ParagraphNode(index, text) },
                existingCast = cast,
                ignoredNames = setOf("Chaos Gate", "Zhou Family")
            )
            cast = result.characters
            candidates.addAll(result.candidates)
        }

        assertTrue(candidates.none { it.canonicalName.contains("Chaos") })
        assertTrue(candidates.none { it.canonicalName.contains("Zhou") })
        assertTrue(candidates.any { it.canonicalName.contains("White Talent") })
    }
}
