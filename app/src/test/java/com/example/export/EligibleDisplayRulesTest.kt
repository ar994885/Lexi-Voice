package com.example.export

import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.data.repo.PronunciationRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class EligibleDisplayRulesTest {

    private fun rule(
        id: Long,
        find: String,
        scope: PronunciationScope = PronunciationScope.GLOBAL,
        bookId: Long? = null,
        enabled: Boolean = true,
        audio: Boolean = true,
        display: Boolean = false
    ) = PronunciationRuleEntity(
        id = id,
        findText = find,
        replaceWith = "rep",
        scope = scope,
        bookId = bookId,
        matchCase = false,
        wholeWordOnly = false,
        isEnabled = enabled,
        applyToAudio = audio,
        applyToReaderText = display
    )

    @Test
    fun countsOnlyEnabledDisplayNonBlankMatchingScopeRules() {
        val rules = listOf(
            // Eligible global display rule
            rule(1, "foo", scope = PronunciationScope.GLOBAL, enabled = true, audio = false, display = true),
            // Eligible book-scoped display rule for book 42
            rule(2, "bar", scope = PronunciationScope.BOOK, bookId = 42L, enabled = true, audio = true, display = true),
            // Speech-only (must NOT count)
            rule(3, "baz", scope = PronunciationScope.GLOBAL, enabled = true, audio = true, display = false),
            // Disabled display rule (must NOT count)
            rule(4, "qux", scope = PronunciationScope.GLOBAL, enabled = false, audio = false, display = true),
            // Blank findText (must NOT count)
            rule(5, "   ", scope = PronunciationScope.GLOBAL, enabled = true, audio = false, display = true),
            // Other book scope (must NOT count)
            rule(6, "other", scope = PronunciationScope.BOOK, bookId = 99L, enabled = true, audio = false, display = true)
        )

        assertEquals(2, PronunciationRepository.countEligibleForEpubDisplayExport(rules, bookId = 42L))
        assertEquals(1, PronunciationRepository.countEligibleForEpubDisplayExport(rules, bookId = 7L))
    }

    @Test
    fun returnsZeroWhenOnlySpeechOrDisabledRulesExist() {
        val rules = listOf(
            rule(1, "hello", enabled = true, audio = true, display = false),
            rule(2, "world", enabled = false, audio = true, display = true)
        )
        assertEquals(0, PronunciationRepository.countEligibleForEpubDisplayExport(rules, bookId = 1L))
    }

    private fun term(
        id: Long,
        bookId: Long?,
        scope: PronunciationScope = PronunciationScope.BOOK,
        kind: String = "TERM",
        termScope: String = "BOOK",
        chapterKey: String = "ch1.xhtml",
        occurrenceIndex: Int = 0,
        startOffset: Int = 0,
        endOffset: Int = 5,
        enabled: Boolean = true
    ) = PronunciationRuleEntity(
        id = id,
        findText = "old",
        replaceWith = "new",
        scope = scope,
        bookId = bookId,
        matchCase = true,
        wholeWordOnly = false,
        isEnabled = enabled,
        applyToAudio = false,
        applyToReaderText = true,
        kind = kind,
        termScope = termScope,
        chapterKey = chapterKey,
        occurrenceIndex = occurrenceIndex,
        startOffset = startOffset,
        endOffset = endOffset
    )

    @Test
    fun countsBookEditedTermsAndBuildsPerBookMap() {
        val rules = listOf(
            term(1, bookId = 10L, enabled = true),
            term(2, bookId = 10L, enabled = false), // Disabled edited terms still count
            term(3, bookId = 20L, enabled = true),
            term(4, bookId = 10L, kind = "TTS"), // Pronunciation rule, not edited term
            term(5, bookId = null, scope = PronunciationScope.GLOBAL), // Global rule excluded
            term(6, bookId = 10L, scope = PronunciationScope.GLOBAL), // Wrong scope excluded
            term(7, bookId = 0L, scope = PronunciationScope.BOOK) // Invalid bookId excluded
        )

        assertEquals(true, PronunciationRepository.isBookEditedTerm(rules[0], 10L))
        assertEquals(false, PronunciationRepository.isBookEditedTerm(rules[2], 10L))
        assertEquals(false, PronunciationRepository.isBookEditedTerm(rules[3], 10L))
        assertEquals(false, PronunciationRepository.isBookEditedTerm(rules[4], 10L))
        assertEquals(false, PronunciationRepository.isBookEditedTerm(rules[5], 10L))

        assertEquals(2, PronunciationRepository.countBookEditedTerms(rules, 10L))
        assertEquals(1, PronunciationRepository.countBookEditedTerms(rules, 20L))
        assertEquals(0, PronunciationRepository.countBookEditedTerms(rules, 30L))
        assertEquals(mapOf(10L to 2, 20L to 1), PronunciationRepository.buildBookEditedTermCounts(rules))
    }

    @Test
    fun detectsLocationOverlapForBookEditedTerms() {
        val existingRange = term(1, bookId = 10L, termScope = "RANGE", chapterKey = "c1.xhtml", occurrenceIndex = 1, startOffset = 10, endOffset = 20, enabled = true)
        val existingPara = term(2, bookId = 10L, termScope = "PARAGRAPH", chapterKey = "c2.xhtml", occurrenceIndex = 0, startOffset = 0, endOffset = 0, enabled = true)
        val disabledRange = term(3, bookId = 10L, termScope = "RANGE", chapterKey = "c1.xhtml", occurrenceIndex = 1, startOffset = 30, endOffset = 40, enabled = false)
        val all = listOf(existingRange, existingPara, disabledRange)

        // Overlapping range in same chapter & occurrence
        assertEquals(true, PronunciationRepository.hasLocationOverlap(99L, "RANGE", "c1.xhtml", 1, 15, 25, all))
        // Touching boundary is non-overlapping
        assertEquals(false, PronunciationRepository.hasLocationOverlap(99L, "RANGE", "c1.xhtml", 1, 20, 25, all))
        // Editing the same rule ignores itself
        assertEquals(false, PronunciationRepository.hasLocationOverlap(1L, "RANGE", "c1.xhtml", 1, 10, 20, all))
        // Paragraph overlaps any range in same chapter & occurrence
        assertEquals(true, PronunciationRepository.hasLocationOverlap(99L, "PARAGRAPH", "c1.xhtml", 1, 0, 0, all))
        assertEquals(true, PronunciationRepository.hasLocationOverlap(99L, "RANGE", "c2.xhtml", 0, 5, 8, all))
        // Disabled rule does not block overlap
        assertEquals(false, PronunciationRepository.hasLocationOverlap(99L, "RANGE", "c1.xhtml", 1, 32, 36, all))
        // Different occurrence or chapter does not overlap
        assertEquals(false, PronunciationRepository.hasLocationOverlap(99L, "RANGE", "c1.xhtml", 2, 12, 18, all))
        assertEquals(false, PronunciationRepository.hasLocationOverlap(99L, "RANGE", "c3.xhtml", 1, 12, 18, all))
        // Broad BOOK scope never conflicts with location edits
        assertEquals(false, PronunciationRepository.hasLocationOverlap(99L, "BOOK", "c1.xhtml", 1, 10, 20, all))
    }
}
