package com.example.data.repo

import com.example.data.db.PronunciationRuleDao
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.epub.ReaderParagraphEdits
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

class PronunciationRepository(
    private val dao: PronunciationRuleDao,
    private val onDataChanged: () -> Unit = {}
) {
    fun observeAllRules(): Flow<List<PronunciationRuleEntity>> = dao.observeAllRules()

    fun observeRulesForBook(bookId: Long): Flow<List<PronunciationRuleEntity>> = dao.observeRulesForBook(bookId)

    suspend fun getEnabledRulesForPlayback(bookId: Long?): List<PronunciationRuleEntity> =
        dao.getEnabledRulesForPlayback(bookId)

    /** The reader now applies location edits to untouched source before broad rules. */
    suspend fun getEnabledRulesForReaderDisplay(bookId: Long?): List<PronunciationRuleEntity> =
        dao.getEnabledRulesForReaderDisplay(bookId)

    suspend fun getRulesForExport(bookId: Long?): List<PronunciationRuleEntity> =
        dao.getEnabledRulesForReaderDisplay(bookId)

    fun observeTermRulesForBook(bookId: Long): Flow<List<PronunciationRuleEntity>> =
        dao.observeTermRulesForBook(bookId)

    companion object {
        /**
         * Single predicate shared between edited EPUB export setup/review counts and
         * `EpubExporter` filtering (F06): enabled, applies to reader display text, non-blank
         * search text, and scoped globally or to [bookId].
         */
        fun isEligibleForEpubDisplayExport(rule: PronunciationRuleEntity, bookId: Long): Boolean =
            rule.isEnabled &&
                rule.applyToReaderText &&
                rule.findText.isNotBlank() &&
                (rule.scope == PronunciationScope.GLOBAL ||
                    (rule.scope == PronunciationScope.BOOK && rule.bookId == bookId))

        fun countEligibleForEpubDisplayExport(rules: List<PronunciationRuleEntity>, bookId: Long): Int =
            rules.count { isEligibleForEpubDisplayExport(it, bookId) }

        /** True only for book-scoped visual text correction rows belonging to [bookId]. */
        fun isBookEditedTerm(rule: PronunciationRuleEntity, bookId: Long): Boolean =
            bookId > 0L &&
                rule.kind == "TERM" &&
                rule.scope == PronunciationScope.BOOK &&
                rule.bookId == bookId

        /** Total stored TERM rows (enabled + disabled) for [bookId]. */
        fun countBookEditedTerms(rules: List<PronunciationRuleEntity>, bookId: Long): Int =
            rules.count { isBookEditedTerm(it, bookId) }

        /** Single-pass per-book edited-term counts for Studio's book picker. */
        fun buildBookEditedTermCounts(rules: List<PronunciationRuleEntity>): Map<Long, Int> {
            val counts = HashMap<Long, Int>()
            for (rule in rules) {
                val bid = rule.bookId ?: continue
                if (rule.kind == "TERM" && rule.scope == PronunciationScope.BOOK && bid > 0L) {
                    counts[bid] = (counts[bid] ?: 0) + 1
                }
            }
            return counts
        }

        internal fun hasLocationOverlap(
            candidateId: Long,
            candidateScope: String,
            chapterKey: String,
            occurrenceIndex: Int,
            startOffset: Int,
            endOffset: Int,
            existingBookTerms: List<PronunciationRuleEntity>
        ): Boolean {
            if (candidateScope != ReaderParagraphEdits.SCOPE && candidateScope != ReaderParagraphEdits.RANGE_SCOPE) {
                return false
            }
            return existingBookTerms.any { other ->
                other.id != candidateId &&
                    other.isEnabled &&
                    ReaderParagraphEdits.isLocationRule(other) &&
                    other.chapterKey == chapterKey &&
                    other.occurrenceIndex == occurrenceIndex &&
                    (candidateScope == ReaderParagraphEdits.SCOPE ||
                        other.termScope == ReaderParagraphEdits.SCOPE ||
                        (other.startOffset < endOffset && startOffset < other.endOffset))
            }
        }
    }

    suspend fun saveRule(
        id: Long = 0L,
        findText: String,
        replaceWith: String,
        scope: PronunciationScope,
        bookId: Long?,
        matchCase: Boolean,
        wholeWordOnly: Boolean,
        isEnabled: Boolean = true,
        applyToAudio: Boolean = true,
        applyToReaderText: Boolean = false,
        kind: String = "TTS",
        termScope: String = "BOOK",
        sentenceIndex: Int = 0,
        startOffset: Int = 0,
        endOffset: Int = 0,
        chapterKey: String = "",
        occurrenceIndex: Int = 0
    ): Long {
        val normalizedBookId = if (scope == PronunciationScope.BOOK) bookId?.takeIf { it > 0L } else null
        val entity = PronunciationRuleEntity(
            id = id,
            findText = findText.trim(),
            replaceWith = if(kind=="TERM"&&termScope=="RANGE")replaceWith else replaceWith.trim(),
            scope = scope,
            bookId = normalizedBookId,
            matchCase = matchCase,
            wholeWordOnly = wholeWordOnly,
            isEnabled = isEnabled,
            applyToAudio = applyToAudio,
            applyToReaderText = applyToReaderText,
            kind = kind,
            termScope = termScope,
            sentenceIndex = sentenceIndex,
            startOffset = startOffset,
            endOffset = endOffset,
            chapterKey = chapterKey,
            occurrenceIndex = occurrenceIndex
        )
        val resultId = if (id > 0L) {
            dao.updateRule(entity)
            id
        } else {
            dao.insertRule(entity)
        }
        onDataChanged()
        return resultId
    }

    /**
     * Writes an existing rule back unchanged apart from the fields the caller edited.
     * Used by the per-rule Spoken / Shown switches on S15, which flip one flag at a time
     * and must not go through the editor dialog to do it.
     */
    suspend fun saveRuleFrom(entity: PronunciationRuleEntity) {
        dao.updateRule(entity)
        onDataChanged()
    }

    suspend fun setRuleEnabled(id: Long, enabled: Boolean) {
        dao.setRuleEnabled(id, enabled)
        onDataChanged()
    }

    suspend fun deleteRule(id: Long) {
        dao.deleteRule(id)
        onDataChanged()
    }

    /**
     * Single validated book-scoped write path shared by Reader, Studio, and Book Details.
     * Rejects foreign/stale rule IDs, preserves existing location anchors, and prevents
     * creating artificial location-anchored rules outside Reader.
     */
    suspend fun saveEditedTermForBook(
        bookId: Long,
        id: Long,
        original: String,
        replacement: String,
        termScope: String,
        matchCase: Boolean = false,
        sentenceIndex: Int = 0,
        startOffset: Int = 0,
        endOffset: Int = 0,
        chapterKey: String = "",
        occurrenceIndex: Int = 0,
        enabled: Boolean = true,
        wholeWordOnly: Boolean = true,
        allowNewLocationAnchor: Boolean = false
    ): Boolean {
        if (bookId <= 0L) return false
        val existingBookTerms = dao.observeTermRulesForBook(bookId).first()
        val existing = if (id > 0L) {
            existingBookTerms.firstOrNull { it.id == id && isBookEditedTerm(it, bookId) }
                ?: return false // reject foreign, stale, or non-TERM rule IDs
        } else null

        val effectiveScope = existing?.termScope ?: termScope
        if (effectiveScope !in setOf("BOOK", "WORD", ReaderParagraphEdits.RANGE_SCOPE, ReaderParagraphEdits.SCOPE)) {
            return false
        }
        if (existing == null && effectiveScope != "BOOK" && !allowNewLocationAnchor) {
            return false
        }

        val isParagraph = effectiveScope == ReaderParagraphEdits.SCOPE
        val isRange = effectiveScope == ReaderParagraphEdits.RANGE_SCOPE
        val isWord = effectiveScope == "WORD"

        val effChapterKey = existing?.chapterKey ?: chapterKey
        val effSentenceIndex = existing?.sentenceIndex ?: sentenceIndex
        val effStartOffset = existing?.startOffset ?: startOffset
        val effEndOffset = existing?.endOffset ?: endOffset
        val effOccurrenceIndex = existing?.occurrenceIndex ?: occurrenceIndex
        val effOriginal = if (existing != null && (isParagraph || isRange || isWord)) {
            existing.findText
        } else {
            original
        }

        if (effOriginal.isBlank()) return false
        if (replacement.length > ReaderParagraphEdits.MAX_LENGTH) return false
        if (isRange && (effChapterKey.isBlank() || effOccurrenceIndex < 0 ||
                effOriginal.length > ReaderParagraphEdits.MAX_LENGTH ||
                !ReaderParagraphEdits.validRange(effOriginal, effStartOffset, effEndOffset))
        ) return false
        if (isParagraph && (effChapterKey.isBlank() || effOccurrenceIndex < 0 || replacement.isBlank())) {
            return false
        }

        val underlying = if (isParagraph || isRange || isWord || existing != null) {
            effOriginal
        } else {
            val bookDisplayRules = runCatching { getRulesForExport(bookId) }.getOrDefault(emptyList())
            bookDisplayRules.firstOrNull {
                it.kind == "TERM" && it.termScope == "BOOK" && it.isEnabled &&
                    it.replaceWith.equals(effOriginal.trim(), ignoreCase = true)
            }?.findText ?: effOriginal
        }

        if (isParagraph && existing == null && existingBookTerms.any {
                it.termScope == ReaderParagraphEdits.SCOPE &&
                    it.chapterKey == effChapterKey &&
                    it.occurrenceIndex == effOccurrenceIndex
            }
        ) return false

        if (enabled && hasLocationOverlap(
                candidateId = id,
                candidateScope = effectiveScope,
                chapterKey = effChapterKey,
                occurrenceIndex = effOccurrenceIndex,
                startOffset = effStartOffset,
                endOffset = effEndOffset,
                existingBookTerms = existingBookTerms
            )
        ) return false

        saveRule(
            id = id,
            findText = underlying,
            replaceWith = replacement,
            scope = PronunciationScope.BOOK,
            bookId = bookId,
            matchCase = if (isParagraph || isRange) true else matchCase,
            wholeWordOnly = if (isParagraph || isRange) false else wholeWordOnly,
            isEnabled = enabled,
            applyToAudio = false,
            applyToReaderText = true,
            kind = "TERM",
            termScope = effectiveScope,
            sentenceIndex = effSentenceIndex,
            startOffset = effStartOffset,
            endOffset = effEndOffset,
            chapterKey = effChapterKey,
            occurrenceIndex = effOccurrenceIndex
        )
        return true
    }

    suspend fun setEditedTermEnabledForBook(bookId: Long, id: Long, enabled: Boolean): Boolean {
        if (bookId <= 0L || id <= 0L) return false
        val rows = dao.observeTermRulesForBook(bookId).first()
        val rule = rows.firstOrNull { it.id == id && isBookEditedTerm(it, bookId) } ?: return false
        if (enabled && hasLocationOverlap(
                candidateId = id,
                candidateScope = rule.termScope,
                chapterKey = rule.chapterKey,
                occurrenceIndex = rule.occurrenceIndex,
                startOffset = rule.startOffset,
                endOffset = rule.endOffset,
                existingBookTerms = rows
            )
        ) return false
        setRuleEnabled(id, enabled)
        return true
    }

    suspend fun deleteEditedTermForBook(bookId: Long, id: Long): Boolean {
        if (bookId <= 0L || id <= 0L) return false
        val rows = dao.observeTermRulesForBook(bookId).first()
        if (rows.none { it.id == id && isBookEditedTerm(it, bookId) }) return false
        deleteRule(id)
        return true
    }
}
