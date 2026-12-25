package com.example.attribution

import com.example.tts.CharacterVoiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechAllocatorTest {

    private val engine = SpeakerAttributionEngine()

    private fun paras(vararg texts: String): List<ParagraphNode> =
        texts.mapIndexed { idx, text -> ParagraphNode(index = idx, rawText = text) }

    @Test
    fun nonSpeechClassifier_identifiesPlaceholdersPanelsTitlesAndTerms() {
        assertEquals(
            "empty_or_placeholder",
            NonSpeechClassifier.classifyNonSpeech("", "", "\"\"")
        )
        assertEquals(
            "empty_or_placeholder",
            NonSpeechClassifier.classifyNonSpeech("...", "", "\"...\"")
        )
        assertEquals(
            "bracketed_notice",
            NonSpeechClassifier.classifyNonSpeech("[System: +10 Points]", "", "\"[System: +10 Points]\"")
        )
        assertEquals(
            "panel_system",
            NonSpeechClassifier.classifyNonSpeech("Skill: Fireball 1/10", "", "\"Skill: Fireball 1/10\"")
        )
        assertEquals(
            "term_reference",
            NonSpeechClassifier.classifyNonSpeech("qi", "He felt the so-called", "He felt the so-called \"qi\" flow.")
        )
        assertEquals(
            "title",
            NonSpeechClassifier.classifyNonSpeech(
                "Five Animals Fist",
                "He opened the book",
                "He opened the book \"Five Animals Fist\" slowly."
            )
        )
        assertNull(
            NonSpeechClassifier.classifyNonSpeech(
                "Wait for me!",
                "Elena called out,",
                "Elena called out, \"Wait for me!\""
            )
        )
        // Spoken delivery cue inside parens is not stripped as a bracketed notice unless fully wrapped.
        assertNull(
            NonSpeechClassifier.classifyNonSpeech(
                "(whispering) Don't move.",
                "",
                "\"(whispering) Don't move.\""
            )
        )
    }

    @Test
    fun innerThoughtClassifier_separatesThoughtsFromMutteringToSelf() {
        assertTrue(NonSpeechClassifier.isInnerThought("", "he thought inwardly.", "thought"))
        assertTrue(NonSpeechClassifier.isInnerThought("In her heart,", "", ""))
        assertFalse(NonSpeechClassifier.isInnerThought("", "he muttered to himself.", "muttered"))
        assertFalse(NonSpeechClassifier.isInnerThought("", "she whispered to herself.", "whispered"))
        assertFalse(NonSpeechClassifier.isInnerThought("", "he said aloud.", "said"))
    }

    @Test
    fun nonSpeechQuotes_stayWithNarratorAndPreserveSurroundingPingPong() {
        val result = engine.analyzeParagraphs(
            paras(
                "\"Are you ready?\" Lin Xiao asked.",
                "\"Yes,\" Elder Chen replied.",
                "\"[System: +10 Points]\"",
                "He picked up the book \"Five Animals Fist\" and felt the so-called \"qi\" stir.",
                "\"Then let's begin.\""
            )
        )

        val narratorSegments = result.segments.filter { !it.isDialogue }
        assertTrue(
            "System notice must stay in narration",
            narratorSegments.any { it.text.contains("System: +10 Points") && it.speaker == CharacterVoiceCatalog.NARRATOR_NAME }
        )
        assertTrue(
            "Book title must stay in narration",
            narratorSegments.any { it.text.contains("Five Animals Fist") }
        )
        assertTrue(
            "Term reference must stay in narration",
            narratorSegments.any { it.text.contains("qi") }
        )

        val dialogue = result.segments.filter { it.isDialogue }
        assertEquals(3, dialogue.size)
        assertEquals("Lin Xiao", dialogue[0].speaker)
        assertEquals("Elder Chen", dialogue[1].speaker)
        assertEquals("Lin Xiao", dialogue[2].speaker)
    }

    @Test
    fun colonIntroducedSpeech_attributesToLeadingActiveSubject() {
        val result = engine.analyzeParagraphs(
            paras(
                "Lin Xiao smiled coldly: \"Stand down.\"",
                "Elder Chen looked at Lin Xiao: \"You dare?\""
            )
        )
        val dialogue = result.segments.filter { it.isDialogue }
        assertEquals(2, dialogue.size)
        assertEquals("Lin Xiao", dialogue[0].speaker)
        assertEquals("Elder Chen", dialogue[1].speaker)
    }

    @Test
    fun selfIntroduction_attributesToKnownCharacter() {
        val existing = listOf(
            CharacterProfile(canonicalName = "Elena", gender = Gender.FEMALE, mentionCount = 5),
            CharacterProfile(canonicalName = "Marcus", gender = Gender.MALE, mentionCount = 5)
        )
        val result = engine.analyzeParagraphs(
            paragraphs = paras("\"I am Elena.\""),
            existingCast = existing
        )
        val dialogue = result.segments.filter { it.isDialogue }
        assertEquals(1, dialogue.size)
        assertEquals("Elena", dialogue[0].speaker)
    }

    @Test
    fun nextParagraphSpeechLeadIn_resolvesUntaggedQuote() {
        val result = engine.analyzeParagraphs(
            paras(
                "\"Don't touch the seal.\"",
                "As Elder Chen spoke, the lantern flickered violently."
            )
        )
        val dialogue = result.segments.filter { it.isDialogue }
        assertEquals(1, dialogue.size)
        assertEquals("Elder Chen", dialogue[0].speaker)
    }

    @Test
    fun innerThought_doesNotFlipSpokenDialogueAlternation() {
        val result = engine.analyzeParagraphs(
            paras(
                "\"First move,\" Lin Xiao said.",
                "\"Counter,\" Elder Chen replied.",
                "\"That boy hides something,\" Mo Yan thought inwardly.",
                "\"Your turn.\""
            )
        )
        val dialogue = result.segments.filter { it.isDialogue }
        assertEquals(4, dialogue.size)
        assertEquals("Lin Xiao", dialogue[0].speaker)
        assertEquals("Elder Chen", dialogue[1].speaker)
        assertEquals("Mo Yan", dialogue[2].speaker)
        // Spoken ping-pong continues A -> B -> A instead of flipping off Mo Yan's silent thought.
        assertEquals("Lin Xiao", dialogue[3].speaker)
    }

    @Test
    fun viterbiDecoder_abstainsWhenUnanchoredAndAmbiguous() {
        val decoder = ViterbiSpeakerDecoder()
        val candidates = listOf("Alice", "Bob", "Carol")
        val turns = listOf(
            ViterbiSpeakerDecoder.Turn(paragraphIndex = 0),
            ViterbiSpeakerDecoder.Turn(paragraphIndex = 1)
        )
        val decoded = decoder.decode(candidates, turns) { Gender.UNKNOWN }
        assertTrue(decoded.speakers.all { it == null })
        assertTrue(decoded.confidences.all { it < 0.56f })
    }

    @Test
    fun viterbiDecoder_preservesPingPongWithAnchor() {
        val decoder = ViterbiSpeakerDecoder()
        val candidates = listOf("Alice", "Bob")
        val turns = listOf(
            ViterbiSpeakerDecoder.Turn(
                paragraphIndex = 0,
                lockedSpeaker = "Alice",
                lockedConfidence = 1.0f,
                mentionedNames = setOf("Alice", "Bob")
            ),
            ViterbiSpeakerDecoder.Turn(paragraphIndex = 1),
            ViterbiSpeakerDecoder.Turn(paragraphIndex = 2)
        )
        val decoded = decoder.decode(candidates, turns) { Gender.UNKNOWN }
        assertEquals(listOf("Alice", "Bob", "Alice"), decoded.speakers)
        assertTrue(decoded.confidences.all { it >= 0.56f })
    }

    @Test
    fun unanchoredThreeCharacterScene_fallsBackToNarratorInsteadOfGuessing() {
        val existing = listOf(
            CharacterProfile(canonicalName = "Alice", gender = Gender.FEMALE, mentionCount = 20),
            CharacterProfile(canonicalName = "Bob", gender = Gender.MALE, mentionCount = 5),
            CharacterProfile(canonicalName = "Carol", gender = Gender.FEMALE, mentionCount = 3)
        )
        val result = engine.analyzeParagraphs(
            paragraphs = paras(
                "Alice, Bob, and Carol waited in the silent hall.",
                "\"Strange weather.\""
            ),
            existingCast = existing
        )
        val dialogue = result.segments.filter { it.isDialogue }
        assertEquals(1, dialogue.size)
        assertEquals(CharacterVoiceCatalog.NARRATOR_NAME, dialogue[0].speaker)
        assertFalse(dialogue[0].method == AttributionMethod.VITERBI_HMM)
    }

    @Test
    fun proximityAudit_helperFindsSoleActiveBeatAndIgnoresAmbiguity() {
        val extractor = DialogueSieveExtractor()
        val singleBeat = QuoteExtraction(
            quoteId = 0,
            paragraphIndex = 0,
            sceneId = 0,
            orderInParagraph = 0,
            quoteText = "Watch out!",
            preContext = "Elder Chen stepped forward.",
            postContext = "",
            fullParagraphText = "Elder Chen stepped forward. \"Watch out!\""
        )
        assertEquals("Elder Chen", extractor.findSoleActiveBeatSpeaker(singleBeat, emptyMap()))

        val ambiguous = QuoteExtraction(
            quoteId = 1,
            paragraphIndex = 0,
            sceneId = 0,
            orderInParagraph = 0,
            quoteText = "Wait.",
            preContext = "Elder Chen stepped forward.",
            postContext = "Lin Xiao nodded.",
            fullParagraphText = "Elder Chen stepped forward. \"Wait.\" Lin Xiao nodded."
        )
        assertNull(extractor.findSoleActiveBeatSpeaker(ambiguous, emptyMap()))
    }
}
