package com.example.attribution

import com.example.tts.AssignmentSource
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.SentenceSpeakerAssignment
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Zero-API chapter-level Share-for-AI prompt builder and strict integrity-checked importer.
 *
 * Every exported prompt embeds the chapter's pure [contentHash] (independent of pipeline version),
 * [chapterIndex], cast names/aliases, and stable `quoteId`s. On import:
 *  - Mismatched `chapterContentHash` is rejected outright.
 *  - Duplicate/conflicting `quoteId` entries and ambiguous aliases are rejected and reported.
 *  - Partial valid replies apply only verified lines (`AI_VERIFIED`) and leave unanswered lines
 *    untouched.
 *  - `USER_APPROVED` sentences are never silently overwritten.
 */
object ChapterScriptSharePack {

    data class LineUpdate(
        val quoteId: Int,
        val speakerName: String,
        val sentenceIndices: List<Int>,
        val previousSpeaker: String,
        val conflictsWithUserApproved: Boolean
    )

    sealed interface ImportResult {
        data class Ready(
            val chapterIndex: Int,
            val contentHash: String,
            val validUpdates: List<LineUpdate>,
            val unansweredCount: Int,
            val unchangedCount: Int,
            val mixedSkippedCount: Int,
            val duplicateConflicts: List<Int>,
            val ambiguousAliases: List<String>,
            val unknownSpeakers: List<String>,
            val userApprovedConflictsCount: Int,
            // Local preview only; never written to the share pack.
            val baselineAssignments: Map<Int, SentenceSpeakerAssignment> = emptyMap(),
            val previewBookId: Long? = null,
            val previewStoredHash: String? = null,
            val previewStoredJson: String? = null
        ) : ImportResult {
            val hasApplicableUpdates: Boolean get() = validUpdates.isNotEmpty()
        }

        data class Invalid(val error: String) : ImportResult
    }

    fun buildShareText(
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        contentHash: String,
        characters: List<CharacterProfile>,
        quotes: List<QuoteExportEntry>
    ): String {
        val payload = buildJsonPayload(
            bookTitle = bookTitle,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            contentHash = contentHash,
            characters = characters,
            quotes = quotes
        ).toString(2)

        return buildString {
            appendLine("You are verifying dialogue speaker assignments for one chapter of:")
            appendLine("Book: ${bookTitle.ifBlank { "Untitled book" }}")
            appendLine("Chapter ${chapterIndex + 1}: ${chapterTitle.ifBlank { "Chapter ${chapterIndex + 1}" }}")
            appendLine()
            appendLine("RULES:")
            appendLine("1. Keep `chapterContentHash` and `chapterIndex` EXACTLY as given below.")
            appendLine("2. Assign each `quoteId` to a canonical speaker from `cast` (or \"Narrator\" for non-speech).")
            appendLine("3. You may return a partial list if you only want to fix uncertain lines.")
            appendLine("4. Never duplicate a `quoteId` with conflicting speakers.")
            appendLine("5. Return ONLY valid JSON matching:")
            appendLine(
                """
                {
                  "chapterIndex": $chapterIndex,
                  "chapterContentHash": "$contentHash",
                  "lines": [
                    { "quoteId": 0, "speaker": "Canonical Name" }
                  ]
                }
                """.trimIndent()
            )
            appendLine()
            appendLine("CHAPTER QUOTES & CAST:")
            append(payload)
        }
    }

    fun buildJsonPayload(
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        contentHash: String,
        characters: List<CharacterProfile>,
        quotes: List<QuoteExportEntry>
    ): JSONObject = JSONObject().apply {
        put("format", "lexivoice_chapter_script_pack_v1")
        put("bookTitle", bookTitle)
        put("chapterIndex", chapterIndex)
        put("chapterTitle", chapterTitle)
        put("chapterContentHash", contentHash)
        put(
            "cast",
            JSONArray().apply {
                characters
                    .filterNot { it.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) }
                    .sortedByDescending { it.mentionCount }
                    .forEach { ch ->
                        put(
                            JSONObject().apply {
                                put("canonicalName", ch.canonicalName)
                                if (ch.aliases.isNotEmpty()) put("aliases", JSONArray(ch.aliases))
                                put("gender", ch.gender.name)
                            }
                        )
                    }
            }
        )
        put(
            "quotes",
            JSONArray().apply {
                quotes.forEach { q ->
                    put(
                        JSONObject().apply {
                            put("quoteId", q.quoteId)
                            put("paragraphIndex", q.paragraphIndex)
                            put("currentSpeaker", q.speaker)
                            if (q.preContext.isNotBlank()) put("before", q.preContext)
                            put("text", q.quoteText)
                            if (q.postContext.isNotBlank()) put("after", q.postContext)
                            if (q.isMixed) put("mixedSentence", true)
                        }
                    )
                }
            }
        )
    }

    fun parseAndValidate(
        rawText: String,
        expectedChapterIndex: Int,
        expectedContentHash: String,
        currentCast: List<CharacterProfile>,
        chapterQuotes: List<QuoteExportEntry>,
        currentAssignments: Map<Int, SentenceSpeakerAssignment>
    ): ImportResult {
        val jsonText = extractJsonObject(rawText)
            ?: return ImportResult.Invalid("No valid JSON object found in that text or file.")
        val root = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return ImportResult.Invalid("The JSON could not be parsed. Make sure it is complete and valid.")

        val receivedHash = root.optString("chapterContentHash", "")
            .ifBlank { root.optString("contentHash", "") }
            .trim()
        if (receivedHash.isEmpty()) {
            return ImportResult.Invalid("Missing required \"chapterContentHash\". Re-export this chapter first.")
        }
        if (receivedHash != expectedContentHash) {
            return ImportResult.Invalid(
                "This reply belongs to a different chapter or outdated chapter text (hash mismatch)."
            )
        }

        if (root.has("chapterIndex") && root.optInt("chapterIndex", expectedChapterIndex) != expectedChapterIndex) {
            return ImportResult.Invalid(
                "Chapter index mismatch (expected chapter ${expectedChapterIndex + 1})."
            )
        }

        val linesArr = root.optJSONArray("lines")
            ?: root.optJSONArray("quotes")
            ?: root.optJSONArray("assignments")
            ?: return ImportResult.Invalid("Missing required \"lines\" array in JSON.")

        // Build alias lookup while tracking any ambiguous aliases owned by 2+ characters.
        val aliasOwners = linkedMapOf<String, MutableSet<String>>()
        val canonicalByKey = linkedMapOf<String, String>()
        canonicalByKey[NameLexicon.key(CharacterVoiceCatalog.NARRATOR_NAME)] = CharacterVoiceCatalog.NARRATOR_NAME
        aliasOwners.getOrPut(NameLexicon.key(CharacterVoiceCatalog.NARRATOR_NAME)) { linkedSetOf() }
            .add(NameLexicon.key(CharacterVoiceCatalog.NARRATOR_NAME))

        for (ch in currentCast) {
            val canon = ch.canonicalName.trim()
            if (canon.isEmpty()) continue
            val canonKey = NameLexicon.key(canon)
            canonicalByKey[canonKey] = canon
            aliasOwners.getOrPut(canonKey) { linkedSetOf() }.add(canonKey)
            ch.aliases.forEach { alias ->
                val aKey = NameLexicon.key(alias)
                if (aKey.isNotEmpty()) aliasOwners.getOrPut(aKey) { linkedSetOf() }.add(canonKey)
            }
        }

        val quoteById = chapterQuotes.associateBy { it.quoteId }
        val entriesByQuote = linkedMapOf<Int, MutableList<String>>()
        val ambiguousAliases = linkedSetOf<String>()
        val unknownSpeakers = linkedSetOf<String>()

        for (i in 0 until linesArr.length()) {
            val obj = linesArr.optJSONObject(i) ?: continue
            val qId = when {
                obj.has("quoteId") -> obj.optInt("quoteId", -1)
                obj.has("id") -> obj.optInt("id", -1)
                else -> -1
            }
            val rawSpeaker = obj.optString("speaker", "")
                .ifBlank { obj.optString("speakerName", "") }
                .trim()
            if (qId < 0 || rawSpeaker.isEmpty()) continue
            val sKey = NameLexicon.key(rawSpeaker)
            val owners = aliasOwners[sKey]
            when {
                owners == null || owners.isEmpty() -> {
                    unknownSpeakers.add(rawSpeaker)
                    continue
                }
                owners.size > 1 -> {
                    ambiguousAliases.add(rawSpeaker)
                    continue
                }
                else -> {
                    val canon = canonicalByKey[owners.first()] ?: continue
                    entriesByQuote.getOrPut(qId) { mutableListOf() }.add(canon)
                }
            }
        }

        val duplicateConflicts = mutableListOf<Int>()
        val validUpdates = mutableListOf<LineUpdate>()
        var unchanged = 0
        var mixedSkipped = 0
        var userApprovedConflicts = 0

        for ((qId, speakers) in entriesByQuote) {
            val quote = quoteById[qId] ?: continue
            val distinct = speakers.distinctBy { NameLexicon.key(it) }
            if (distinct.size > 1) {
                duplicateConflicts.add(qId)
                continue
            }
            if (quote.isMixed || quote.sentenceIndices.isEmpty()) {
                mixedSkipped++
                continue
            }
            val targetSpeaker = distinct.first()
            val hasUserApprovedConflict = quote.sentenceIndices.any { idx ->
                val current = currentAssignments[idx]
                current?.source == AssignmentSource.USER_APPROVED &&
                    !current.speakerName.equals(targetSpeaker, ignoreCase = true)
            }
            val currentAllMatch = quote.sentenceIndices.all { idx ->
                val cur = currentAssignments[idx]
                cur != null && !cur.isMixed && cur.speakerName.equals(targetSpeaker, ignoreCase = true)
            }
            if (currentAllMatch && quote.sentenceIndices.all {
                    currentAssignments[it]?.source != AssignmentSource.AUTO
                }
            ) {
                unchanged++
                continue
            }
            // Same speaker but AUTO is still a meaningful verification upgrade.
            if (hasUserApprovedConflict) userApprovedConflicts++
            validUpdates.add(
                LineUpdate(
                    quoteId = qId,
                    speakerName = targetSpeaker,
                    sentenceIndices = quote.sentenceIndices,
                    previousSpeaker = quote.speaker,
                    conflictsWithUserApproved = hasUserApprovedConflict
                )
            )
        }

        val answeredIds = entriesByQuote.keys
        val unansweredCount = chapterQuotes.count { it.quoteId !in answeredIds }

        return ImportResult.Ready(
            chapterIndex = expectedChapterIndex,
            contentHash = expectedContentHash,
            validUpdates = validUpdates,
            unansweredCount = unansweredCount,
            unchangedCount = unchanged,
            mixedSkippedCount = mixedSkipped,
            duplicateConflicts = duplicateConflicts,
            ambiguousAliases = ambiguousAliases.toList(),
            unknownSpeakers = unknownSpeakers.toList(),
            userApprovedConflictsCount = userApprovedConflicts,
            baselineAssignments = currentAssignments.toMap()
        )
    }

    /** Applies a validated [ImportResult.Ready] onto [currentAssignments], honoring `USER_APPROVED` precedence. */
    fun applyUpdates(
        currentAssignments: Map<Int, SentenceSpeakerAssignment>,
        result: ImportResult.Ready,
        replaceUserApproved: Boolean = false
    ): Map<Int, SentenceSpeakerAssignment> {
        val next = currentAssignments.toMutableMap()
        for (update in result.validUpdates) {
            if (update.conflictsWithUserApproved && !replaceUserApproved) continue
            for (sIdx in update.sentenceIndices) {
                val prev = next[sIdx]
                if (prev?.isMixed == true) continue
                if (prev?.source == AssignmentSource.USER_APPROVED && !replaceUserApproved) continue
                next[sIdx] = SentenceSpeakerAssignment(
                    sentenceIndex = sIdx,
                    speakerName = update.speakerName,
                    deliveryCue = prev?.deliveryCue.orEmpty(),
                    source = AssignmentSource.AI_VERIFIED,
                    isMixed = false
                )
            }
        }
        return next
    }

    private fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return trimmed.substring(start, end + 1)
    }
}
