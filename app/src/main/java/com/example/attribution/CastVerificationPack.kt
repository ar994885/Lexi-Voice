package com.example.attribution

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Universal zero-API "Share to AI" Verification Pack builder and diff-checked importer.
 *
 * Designed so readers can verify or refine a book's cast using **any** AI (ChatGPT, Claude,
 * Gemini, OpenRouter, Sarvam, or local models) without API keys or network permissions in the app.
 *
 * Importing an AI reply **never** overwrites the cast blindly: [parseAndDiff] validates the JSON
 * schema, strips markdown fences, protects `Narrator` and user-edited rows, rejects colliding
 * aliases, and groups every proposed edit for explicit user review.
 */
object CastVerificationPack {

    data class GenderChange(
        val canonicalName: String,
        val fromGender: Gender,
        val toGender: Gender,
        val reason: String = ""
    )

    data class AliasMerge(
        val duplicateName: String,
        val targetCanonical: String,
        val reason: String = ""
    )

    data class AliasAddition(
        val canonicalName: String,
        val newAliases: List<String>,
        val reason: String = ""
    )

    data class ProposedRemoval(
        val canonicalName: String,
        val reason: String = ""
    )

    data class ProposedAddition(
        val canonicalName: String,
        val aliases: List<String>,
        val gender: Gender,
        val reason: String = ""
    )

    sealed interface DiffResult {
        data class Ready(
            val genderUpdates: List<GenderChange>,
            val aliasMerges: List<AliasMerge>,
            val aliasAdditions: List<AliasAddition> = emptyList(),
            val proposedRemovals: List<ProposedRemoval>,
            val newAdditions: List<ProposedAddition>,
            val unchangedCount: Int,
            val lockedSkippedCount: Int,
            val rawParsedCount: Int
        ) : DiffResult {
            val hasAnyChange: Boolean
                get() = genderUpdates.isNotEmpty() ||
                    aliasMerges.isNotEmpty() ||
                    aliasAdditions.isNotEmpty() ||
                    proposedRemovals.isNotEmpty() ||
                    newAdditions.isNotEmpty()
        }

        data class Invalid(val error: String) : DiffResult
    }

    /**
     * Generates a compact, copy/share-ready prompt + structured JSON payload containing the draft
     * cast and up to 5 real context snippets per character (never uploading the whole novel).
     */
    fun buildShareText(
        bookTitle: String,
        characters: List<CharacterProfile>,
        candidates: List<CastCandidate> = emptyList()
    ): String {
        val payload = buildVerificationJson(bookTitle, characters, candidates).toString(2)
        return buildString {
            appendLine("You are reviewing an automatically generated character cast list for the book:")
            appendLine("Title: ${bookTitle.ifBlank { "Untitled book" }}")
            appendLine()
            appendLine("TASK:")
            appendLine("1. Refine ONLY the cast list below using the provided evidence snippets and your reading context.")
            appendLine("2. Fix wrong genders (MALE, FEMALE, or NEUTRAL).")
            appendLine("3. Merge duplicate entries of the SAME person using `merges` (never merge two relatives or people who only share a surname or title).")
            appendLine("4. Flag non-characters (places, factions, generic roles like \"Imperial Guard\" or \"Old Man\") in `removeNames`.")
            appendLine("5. Only add missing major characters inside `additions` when clearly supported by evidence.")
            appendLine("6. Never include the Narrator. Never assign the same alias to two different characters.")
            appendLine()
            appendLine("Return ONLY valid JSON matching this schema:")
            appendLine(
                """
                {
                  "characters": [
                    { "canonicalName": "...", "aliases": ["..."], "gender": "MALE|FEMALE|NEUTRAL", "reason": "..." }
                  ],
                  "merges": [
                    { "duplicateName": "...", "targetCanonical": "...", "reason": "..." }
                  ],
                  "removeNames": [
                    { "name": "...", "reason": "..." }
                  ],
                  "additions": [
                    { "canonicalName": "...", "aliases": ["..."], "gender": "MALE|FEMALE|NEUTRAL", "reason": "..." }
                  ]
                }
                """.trimIndent()
            )
            appendLine()
            appendLine("DRAFT CAST & EVIDENCE:")
            append(payload)
        }
    }

    /** Builds the compact JSON payload representing the draft cast and candidate evidence. */
    fun buildVerificationJson(
        bookTitle: String,
        characters: List<CharacterProfile>,
        candidates: List<CastCandidate> = emptyList()
    ): JSONObject {
        val nonNarrator = characters
            .filterNot { it.canonicalName.equals(CharacterVoiceCatalogNames.NARRATOR, ignoreCase = true) }
            .sortedByDescending { it.mentionCount }

        return JSONObject().apply {
            put("format", "lexivoice_verification_pack_v1")
            put("bookTitle", bookTitle)
            put(
                "characters",
                JSONArray().apply {
                    nonNarrator.forEach { ch ->
                        put(
                            JSONObject().apply {
                                put("canonicalName", ch.canonicalName)
                                put("aliases", JSONArray(ch.aliases))
                                put("gender", ch.gender.name)
                                put("confidence", ((ch.confidence * 100).toInt() / 100.0))
                                put("mentionCount", ch.mentionCount)
                                put("speechTagHits", ch.speechTagHits)
                                if (ch.evidenceSnippets.isNotEmpty()) {
                                    put("evidenceSnippets", JSONArray(ch.evidenceSnippets.take(5)))
                                }
                            }
                        )
                    }
                }
            )
            if (candidates.isNotEmpty()) {
                put(
                    "possibleCharacters",
                    JSONArray().apply {
                        candidates.take(25).forEach { cand ->
                            put(
                                JSONObject().apply {
                                    put("name", cand.canonicalName)
                                    put("mentionCount", cand.mentionCount)
                                    put("gender", cand.gender.name)
                                    if (cand.triggerLine.isNotBlank()) {
                                        put("triggerLine", cand.triggerLine.take(200))
                                    }
                                }
                            )
                        }
                    }
                )
            }
        }
    }

    /**
     * Parses either an AI verification reply (even if wrapped in markdown fences) or a standard
     * LexiVoice cast snapshot, and computes a safe categorized diff against [currentCast].
     */
    fun parseAndDiff(
        rawText: String,
        currentCast: List<CharacterProfile>,
        userOwnedNames: Set<String> = emptySet()
    ): DiffResult {
        val parsedRoot = extractJsonRoot(rawText)
            ?: return DiffResult.Invalid("No valid JSON object or array found in that text or file.")

        val root = parsedRoot.obj
        val charactersArr = parsedRoot.topLevelArray
            ?: root?.optJSONArray("characters")
            ?: root?.optJSONArray("cast")
            ?: root?.optJSONArray("data")
        val mergesArr = root?.optJSONArray("merges")
        val removeArr = root?.optJSONArray("removeNames")
        val additionsArr = root?.optJSONArray("additions")

        if (charactersArr == null && mergesArr == null && removeArr == null && additionsArr == null) {
            return DiffResult.Invalid("Missing required \"characters\" (or \"cast\") array in JSON.")
        }

        val currentByKey = currentCast
            .filterNot { it.canonicalName.equals(CharacterVoiceCatalogNames.NARRATOR, ignoreCase = true) }
            .associateBy { NameLexicon.key(it.canonicalName) }
        val userKeys = userOwnedNames.map { NameLexicon.key(it) }.toSet()

        val genderUpdates = mutableListOf<GenderChange>()
        val aliasMerges = mutableListOf<AliasMerge>()
        val aliasAdditions = mutableListOf<AliasAddition>()
        val proposedRemovals = mutableListOf<ProposedRemoval>()
        val newAdditions = mutableListOf<ProposedAddition>()

        val seenGenderKeys = mutableSetOf<String>()
        val seenAliasKeys = mutableSetOf<String>()
        val seenMergeDups = mutableSetOf<String>()
        val seenRemovalKeys = mutableSetOf<String>()
        val seenAdditionKeys = mutableSetOf<String>()
        var unchanged = 0
        var lockedSkipped = 0
        var rawParsedCount = 0

        // 1. Check `characters` entries (gender refinements, new aliases, and unrequested additions).
        if (charactersArr != null) {
            for (i in 0 until charactersArr.length()) {
                val obj = charactersArr.optJSONObject(i) ?: continue
                val name = readFlexibleName(obj)
                if (name.isEmpty()) continue
                if (name.equals(CharacterVoiceCatalogNames.NARRATOR, ignoreCase = true)) {
                    lockedSkipped++
                    continue
                }
                rawParsedCount++
                val key = NameLexicon.key(name)
                val parsedGender = parseGender(obj.optString("gender", ""))
                val reason = obj.optString("reason", "").trim()
                val aliases = readFlexibleAliases(obj)
                    .filterNot { it.equals(name, ignoreCase = true) }
                    .distinctBy { NameLexicon.key(it) }

                val existing = currentByKey[key]
                if (existing == null) {
                    if (seenAdditionKeys.add(key)) {
                        newAdditions.add(
                            ProposedAddition(
                                canonicalName = name,
                                aliases = aliases,
                                gender = parsedGender ?: Gender.NEUTRAL,
                                reason = reason.ifBlank { "Present in imported JSON, not in app cast" }
                            )
                        )
                    }
                    continue
                }

                // Always surface genuinely new aliases even on existing characters so alias memory grows.
                val existingAliasKeys = existing.aliases.map { NameLexicon.key(it) }.toSet() +
                    NameLexicon.key(existing.canonicalName)
                val brandNewAliases = aliases.filter { NameLexicon.key(it) !in existingAliasKeys }
                var changedThisRow = false

                if (key in userKeys) {
                    if (brandNewAliases.isNotEmpty() && seenAliasKeys.add(key)) {
                        aliasAdditions.add(
                            AliasAddition(
                                canonicalName = existing.canonicalName,
                                newAliases = brandNewAliases,
                                reason = reason.ifBlank { "New alias from imported cast" }
                            )
                        )
                        changedThisRow = true
                    } else {
                        lockedSkipped++
                        continue
                    }
                } else {
                    if (parsedGender != null && parsedGender != existing.gender && seenGenderKeys.add(key)) {
                        genderUpdates.add(
                            GenderChange(
                                canonicalName = existing.canonicalName,
                                fromGender = existing.gender,
                                toGender = parsedGender,
                                reason = reason
                            )
                        )
                        changedThisRow = true
                    }
                    if (brandNewAliases.isNotEmpty() && seenAliasKeys.add(key)) {
                        aliasAdditions.add(
                            AliasAddition(
                                canonicalName = existing.canonicalName,
                                newAliases = brandNewAliases,
                                reason = reason.ifBlank { "New alias from imported cast" }
                            )
                        )
                        changedThisRow = true
                    }
                }
                if (!changedThisRow) unchanged++
            }
        }

        // 2. Check explicit `merges` (reject merging locked rows or self-merges).
        if (mergesArr != null) {
            for (i in 0 until mergesArr.length()) {
                val obj = mergesArr.optJSONObject(i) ?: continue
                val dup = obj.optString("duplicateName", "").trim()
                val target = obj.optString("targetCanonical", "").trim()
                val reason = obj.optString("reason", "").trim()
                if (dup.isEmpty() || target.isEmpty()) continue
                val dupKey = NameLexicon.key(dup)
                val targetKey = NameLexicon.key(target)
                if (dupKey == targetKey) continue
                if (dupKey == NameLexicon.key(CharacterVoiceCatalogNames.NARRATOR)) continue
                if (dupKey in userKeys) {
                    lockedSkipped++
                    continue
                }
                if (dupKey !in currentByKey || targetKey !in currentByKey) continue
                if (seenMergeDups.add(dupKey)) {
                    aliasMerges.add(
                        AliasMerge(
                            duplicateName = currentByKey.getValue(dupKey).canonicalName,
                            targetCanonical = currentByKey.getValue(targetKey).canonicalName,
                            reason = reason
                        )
                    )
                }
            }
        }

        // 3. Check explicit `removeNames` (supports both strings and `{name, reason}` objects).
        if (removeArr != null) {
            for (i in 0 until removeArr.length()) {
                val obj = removeArr.optJSONObject(i)
                val name = obj?.optString("name", "")?.trim()
                    ?: removeArr.optString(i, "").trim()
                val reason = obj?.optString("reason", "")?.trim().orEmpty()
                if (name.isEmpty()) continue
                val key = NameLexicon.key(name)
                if (key == NameLexicon.key(CharacterVoiceCatalogNames.NARRATOR) || key in userKeys) {
                    lockedSkipped++
                    continue
                }
                val existing = currentByKey[key] ?: continue
                if (seenRemovalKeys.add(key)) {
                    proposedRemovals.add(
                        ProposedRemoval(
                            canonicalName = existing.canonicalName,
                            reason = reason
                        )
                    )
                }
            }
        }

        // 4. Check explicit `additions`.
        if (additionsArr != null) {
            for (i in 0 until additionsArr.length()) {
                val obj = additionsArr.optJSONObject(i) ?: continue
                val name = obj.optString("canonicalName", "").trim()
                if (name.isEmpty()) continue
                val key = NameLexicon.key(name)
                if (key == NameLexicon.key(CharacterVoiceCatalogNames.NARRATOR) || key in currentByKey) continue
                if (seenAdditionKeys.add(key)) {
                    newAdditions.add(
                        ProposedAddition(
                            canonicalName = name,
                            aliases = readStringList(obj.optJSONArray("aliases"))
                                .filterNot { it.equals(name, ignoreCase = true) }
                                .distinctBy { NameLexicon.key(it) },
                            gender = parseGender(obj.optString("gender", "")) ?: Gender.NEUTRAL,
                            reason = obj.optString("reason", "").trim()
                        )
                    )
                }
            }
        }

        return DiffResult.Ready(
            genderUpdates = genderUpdates,
            aliasMerges = aliasMerges,
            aliasAdditions = aliasAdditions,
            proposedRemovals = proposedRemovals,
            newAdditions = newAdditions,
            unchangedCount = unchanged,
            lockedSkippedCount = lockedSkipped,
            rawParsedCount = rawParsedCount
        )
    }

    private data class ParsedJsonRoot(
        val obj: JSONObject? = null,
        val topLevelArray: JSONArray? = null
    )

    private fun extractJsonRoot(raw: String): ParsedJsonRoot? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val objStart = trimmed.indexOf('{')
        val objEnd = trimmed.lastIndexOf('}')
        val arrStart = trimmed.indexOf('[')
        val arrEnd = trimmed.lastIndexOf(']')

        // Support raw top-level JSON arrays like `[{ "name": "Lin Xiao", "aliases": [...] }]`.
        if (arrStart >= 0 && arrEnd > arrStart && (objStart < 0 || arrStart < objStart)) {
            val arr = runCatching { JSONArray(trimmed.substring(arrStart, arrEnd + 1)) }.getOrNull()
            if (arr != null) return ParsedJsonRoot(topLevelArray = arr)
        }
        if (objStart >= 0 && objEnd > objStart) {
            val obj = runCatching { JSONObject(trimmed.substring(objStart, objEnd + 1)) }.getOrNull()
            if (obj != null) return ParsedJsonRoot(obj = obj)
        }
        return null
    }

    private fun readFlexibleName(obj: JSONObject): String =
        obj.optString("canonicalName", "")
            .ifBlank { obj.optString("canonical_name", "") }
            .ifBlank { obj.optString("name", "") }
            .ifBlank { obj.optString("character", "") }
            .trim()

    private fun readFlexibleAliases(obj: JSONObject): List<String> {
        val arr = obj.optJSONArray("aliases")
            ?: obj.optJSONArray("aka")
            ?: obj.optJSONArray("alternateNames")
        if (arr != null) return readStringList(arr)
        val raw = listOf("aliases", "aka", "alternateNames")
            .firstNotNullOfOrNull { key ->
                (obj.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            }
            .orEmpty()
        if (raw.isEmpty()) return emptyList()
        return raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun parseGender(raw: String): Gender? = when (raw.trim().uppercase(Locale.ROOT)) {
        "MALE", "M", "MAN", "BOY" -> Gender.MALE
        "FEMALE", "F", "WOMAN", "GIRL" -> Gender.FEMALE
        "NEUTRAL", "UNKNOWN", "N", "OTHER" -> Gender.NEUTRAL
        else -> null
    }

    private fun readStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optString(i, "").trim().takeIf { it.isNotEmpty() }
        }
    }
}
