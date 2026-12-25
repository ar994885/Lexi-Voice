package com.example.attribution

import com.example.epub.ReaderSentence
import com.example.tts.AssignmentSource
import com.example.tts.SentenceSpeakerAssignment
import org.junit.Assert.*
import org.junit.Test

class CloneMergeCompatibilityTest {
    @Test fun legacyHashReadsOnlyMatchingAutomaticScripts() {
        val text = listOf(ReaderSentence(0, 0, 0, 5, "Hello"))
        val newHash = ChapterScriptSupport.computeChapterContentFingerprint(text)
        val legacyHash = ChapterScriptSupport.computeLegacyChapterFingerprint(text)
        // SHA-256 of "0:Hello\n", truncated to the original test-cast width.
        assertEquals("0442e2c120f5eaf1490aaec5a21dbdce", legacyHash)
        assertTrue(ChapterScriptSupport.matchesStoredContent(legacyHash, newHash, legacyHash,
            """[{"i":0,"s":"Alice"}]"""))
        assertFalse(ChapterScriptSupport.matchesStoredContent(legacyHash, newHash, legacyHash,
            """[{"i":0,"s":"Alice","src":"AI_VERIFIED"}]"""))
        val edited = text.map { it.copy(text = "Hallo") }
        assertFalse(ChapterScriptSupport.matchesStoredContent(legacyHash,
            ChapterScriptSupport.computeChapterContentFingerprint(edited),
            ChapterScriptSupport.computeLegacyChapterFingerprint(edited), """[{"i":0,"s":"Alice"}]"""))
    }

    @Test fun automaticVerificationUpgradesEvenIfSpeakerAlreadyMatchesAndKeepsOtherLines() {
        val baseline = mapOf(
            0 to SentenceSpeakerAssignment(0, "Alice"),
            1 to SentenceSpeakerAssignment(1, "Narrator")
        )
        val preview = ChapterScriptSharePack.parseAndValidate(
            rawText = """{"chapterIndex":0,"chapterContentHash":"abc","lines":[{"quoteId":0,"speaker":"Alice"}]}""",
            expectedChapterIndex = 0,
            expectedContentHash = "abc",
            currentCast = listOf(CharacterProfile(canonicalName = "Alice")),
            chapterQuotes = listOf(QuoteExportEntry(quoteId = 0, paragraphIndex = 0,
                quoteText = "Hello", preContext = "", postContext = "", speaker = "Alice", sentenceIndices = listOf(0))),
            currentAssignments = baseline
        ) as ChapterScriptSharePack.ImportResult.Ready
        assertEquals(baseline, preview.baselineAssignments)
        val next = ChapterScriptSharePack.applyUpdates(preview.baselineAssignments, preview)
        assertEquals(AssignmentSource.AI_VERIFIED, next[0]?.source)
        assertEquals(baseline[1], next[1])
    }

    @Test fun verifiedReferencesProtectBothAiAndUserApprovedSpeakers() {
        val entries = mapOf(
            0 to SentenceSpeakerAssignment(0, "Alice", source = AssignmentSource.AI_VERIFIED),
            1 to SentenceSpeakerAssignment(1, "Bob", source = AssignmentSource.USER_APPROVED),
            2 to SentenceSpeakerAssignment(2, "Chaos")
        )
        assertEquals(setOf(NameLexicon.key("Alice"), NameLexicon.key("Bob")),
            ChapterScriptSupport.collectVerifiedSpeakerKeys(
                listOf(ChapterScriptSupport.serializeAssignmentsJson(entries))))
    }
}
