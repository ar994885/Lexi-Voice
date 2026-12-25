package com.example.attribution

import com.example.epub.ReaderSentence
import com.example.tts.AssignmentSource
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.SentenceSpeakerAssignment
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/**
 * Shared provenance, hashing, serialization, and merge rules for chapter speaker scripts.
 *
 * Two invariants keep verified data safe:
 *  1. [computeChapterContentFingerprint] hashes strictly the chapter's canonical sentence text
 *     and structure — **never** [ATTRIBUTION_PIPELINE_VERSION]. Pipeline upgrades re-analyze
 *     `AUTO` lines while preserving verified lines, whereas genuinely edited chapter text refuses
 *     to reuse old verified lines by sentence index alone.
 *  2. Precedence is strictly `USER_APPROVED > AI_VERIFIED > AUTO`.
 */
object ChapterScriptSupport {

    /**
     * Bump whenever attribution heuristics or offset alignment change so cached whole-book scans
     * and auto-generated scripts know to re-run, without changing individual chapter text hashes.
     */
    const val ATTRIBUTION_PIPELINE_VERSION = "v3_test_cast_offsets_prov"

    /** Pure chapter-text fingerprint independent of attribution pipeline version. */
    fun computeChapterContentFingerprint(sentences: List<ReaderSentence>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        sentences.forEach { s ->
            digest.update(s.globalIndex.toString().toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(s.paragraphIndex.toString().toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(s.text.toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Read compatibility for test-cast and older builds (their exact 32-character hash).
     * The legacy hash does not describe paragraph structure: only legacy AUTO rows may use it.
     * New writes always use the full structured fingerprint.
     */
    fun computeLegacyChapterFingerprint(sentences: List<ReaderSentence>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        sentences.forEach { sentence ->
            digest.update(sentence.globalIndex.toString().toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(sentence.text.toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    fun matchesStoredContent(
        storedHash: String,
        expectedHash: String,
        legacyHash: String?,
        assignmentsJson: String
    ): Boolean = storedHash == expectedHash ||
        (legacyHash != null && storedHash == legacyHash &&
            !hasVerifiedAssignments(assignmentsJson))

    /** Strips invisible zero-width formatting characters while keeping regular spacing intact. */
    fun stripZeroWidthChars(text: String): String =
        text.replace(ZERO_WIDTH_REGEX, "")

    /** Backward-compatible JSON parser accepting legacy `{i,s,c}` and new `{i,s,c,src,m}`. */
    fun parseAssignmentsJson(raw: String): Map<Int, SentenceSpeakerAssignment> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val arr = JSONArray(raw)
            val out = linkedMapOf<Int, SentenceSpeakerAssignment>()
            for (idx in 0 until arr.length()) {
                val obj = arr.optJSONObject(idx) ?: continue
                val i = obj.optInt("i", -1)
                val s = obj.optString("s", "").trim()
                val c = obj.optString("c", "").trim()
                val src = parseSource(obj.optString("src", ""))
                val mixed = obj.optBoolean("m", false)
                if (i >= 0 && s.isNotBlank()) {
                    out[i] = SentenceSpeakerAssignment(
                        sentenceIndex = i,
                        speakerName = s,
                        deliveryCue = c,
                        source = src,
                        isMixed = mixed
                    )
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    /** Backward-compatible JSON serializer emitting optional `src` and `m` only when non-default. */
    fun serializeAssignmentsJson(assignments: Map<Int, SentenceSpeakerAssignment>): String {
        val arr = JSONArray()
        assignments.values.sortedBy { it.sentenceIndex }.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("i", item.sentenceIndex)
                    put("s", item.speakerName)
                    if (item.deliveryCue.isNotBlank()) put("c", item.deliveryCue)
                    if (item.source != AssignmentSource.AUTO) put("src", item.source.name)
                    if (item.isMixed) put("m", true)
                }
            )
        }
        return arr.toString()
    }

    /**
     * Merges [incoming] assignments with [existing] assignments while protecting verified work.
     *
     * - If [existingContentHash] is blank or differs from [incomingContentHash], chapter text
     *   changed and old verified lines MUST NOT be reused by sentence index alone.
     * - When both hashes match, precedence is strictly `USER_APPROVED > AI_VERIFIED > AUTO`.
     * - Optional [aliasRemap] updates speaker canonical names when aliases were explicitly merged,
     *   preserving provenance.
     */
    fun mergeAssignmentsPreservingProvenance(
        existing: Map<Int, SentenceSpeakerAssignment>,
        existingContentHash: String,
        incoming: Map<Int, SentenceSpeakerAssignment>,
        incomingContentHash: String,
        allowAiToOverrideUserApproved: Boolean = false,
        aliasRemap: Map<String, String> = emptyMap()
    ): Map<Int, SentenceSpeakerAssignment> {
        val sameContent = existing.isNotEmpty() &&
            existingContentHash.isNotBlank() &&
            incomingContentHash.isNotBlank() &&
            existingContentHash == incomingContentHash

        if (!sameContent) {
            return incoming.mapValues { (_, v) -> remapAssignment(v, aliasRemap) }
        }

        val allKeys = (existing.keys + incoming.keys).toSortedSet()
        val merged = linkedMapOf<Int, SentenceSpeakerAssignment>()
        for (idx in allKeys) {
            val prev = existing[idx]?.let { remapAssignment(it, aliasRemap) }
            val next = incoming[idx]?.let { remapAssignment(it, aliasRemap) }
            val chosen = when {
                prev == null -> next
                next == null -> if (prev.source != AssignmentSource.AUTO) prev else null
                prev.source == AssignmentSource.USER_APPROVED -> {
                    when (next.source) {
                        AssignmentSource.USER_APPROVED -> next
                        AssignmentSource.AI_VERIFIED -> if (allowAiToOverrideUserApproved) next else prev
                        AssignmentSource.AUTO -> prev
                    }
                }
                prev.source == AssignmentSource.AI_VERIFIED -> {
                    if (next.source == AssignmentSource.AUTO) prev else next
                }
                else -> next
            }
            if (chosen != null) merged[idx] = chosen
        }
        return merged
    }

    /**
     * Collects normalized speaker keys referenced by verified lines across scripts so
     * cast removals and whole-book reconciliation never silently delete a protected character.
     */
    fun collectVerifiedSpeakerKeys(scriptsJson: Iterable<String>): Set<String> {
        val protected = mutableSetOf<String>()
        for (raw in scriptsJson) {
            val map = parseAssignmentsJson(raw)
            for (assignment in map.values) {
                if (assignment.source != AssignmentSource.AUTO) {
                    val key = NameLexicon.key(assignment.speakerName)
                    if (key.isNotEmpty() &&
                        key != NameLexicon.key(CharacterVoiceCatalog.NARRATOR_NAME)
                    ) {
                        protected.add(key)
                    }
                }
            }
        }
        return protected
    }

    /** True when [rawJson] holds at least one `USER_APPROVED` or `AI_VERIFIED` assignment. */
    fun hasVerifiedAssignments(rawJson: String): Boolean {
        val parsed = parseAssignmentsJson(rawJson)
        return parsed.values.any { it.source != AssignmentSource.AUTO }
    }

    fun parseSource(raw: String): AssignmentSource = when (raw.trim().uppercase(Locale.ROOT)) {
        "USER_APPROVED", "USER" -> AssignmentSource.USER_APPROVED
        "AI_VERIFIED", "AI" -> AssignmentSource.AI_VERIFIED
        else -> AssignmentSource.AUTO
    }

    private fun remapAssignment(
        assignment: SentenceSpeakerAssignment,
        aliasRemap: Map<String, String>
    ): SentenceSpeakerAssignment {
        if (aliasRemap.isEmpty()) return assignment
        val mapped = aliasRemap[NameLexicon.key(assignment.speakerName)] ?: return assignment
        return assignment.copy(speakerName = mapped)
    }

    private val ZERO_WIDTH_REGEX = Regex("""[\u200B\u200C\u200D\uFEFF\u00AD\u2060]""")
}
