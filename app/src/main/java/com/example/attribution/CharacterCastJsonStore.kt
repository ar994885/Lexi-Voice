package com.example.attribution

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persists a per-book JSON snapshot (`character_casts/book_<id>.json`) storing
 * canonical character profiles, aliases, genders, confidence scores, mention counts,
 * assigned voice/engine/locale metadata, and narrator / first-person configuration.
 */
class CharacterCastJsonStore(private val baseDir: File) {

    private val castDir: File
        get() = File(baseDir, "character_casts").apply { if (!exists()) mkdirs() }

    private fun fileForBook(bookId: Long): File = File(castDir, "book_${bookId}_character_cast.json")

    private fun scanFileForBook(bookId: Long): File = File(castDir, "book_${bookId}_whole_book_scan.json")

    /**
     * The record that says this book was analysed from the first chapter to the last.
     *
     * Written only on completion, so its presence is the answer to "has this book been
     * analysed?" — a cancelled or crashed scan leaves no record behind.
     */
    fun loadScanRecord(bookId: Long): CastScanRecord? {
        val file = scanFileForBook(bookId)
        if (!file.exists()) return null
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val candidatesArr = root.optJSONArray("candidates") ?: JSONArray()
            val candidates = (0 until candidatesArr.length()).mapNotNull { index ->
                val entry = candidatesArr.optJSONObject(index) ?: return@mapNotNull null
                val name = entry.optString("name", "").trim()
                if (name.isEmpty()) return@mapNotNull null
                CastCandidate(
                    canonicalName = name,
                    gender = runCatching { Gender.valueOf(entry.optString("gender", "NEUTRAL")) }
                        .getOrDefault(Gender.NEUTRAL),
                    confidence = entry.optDouble("confidence", 0.5).toFloat().coerceIn(0f, 1f),
                    mentionCount = entry.optInt("mentionCount", 1).coerceAtLeast(1),
                    triggerLine = entry.optString("triggerLine", "")
                )
            }
            CastScanRecord(
                completedAt = root.optLong("completedAt", 0L),
                chapterCount = root.optInt("chapterCount", 0),
                characterCount = root.optInt("characterCount", 0),
                contentSignature = root.optString("contentSignature", ""),
                candidates = candidates
            )
        }.getOrNull()
    }

    /** Best effort: a failed write is ignored, because nothing depends on it surviving. */
    fun saveScanRecord(bookId: Long, record: CastScanRecord) {
        runCatching { saveScanRecordStrict(bookId, record) }
    }

    /**
     * The same write, but a failure propagates.
     *
     * Used from inside the whole-book save's transaction, where a file that could not be
     * written has to roll the database back rather than leave the UI and export reading two
     * different books.
     */
    fun saveScanRecordStrict(bookId: Long, record: CastScanRecord) {
        if (bookId <= 0L) return
        run {
            val root = JSONObject().apply {
                put("bookId", bookId)
                put("completedAt", record.completedAt)
                put("chapterCount", record.chapterCount)
                put("characterCount", record.characterCount)
                put("contentSignature", record.contentSignature)
                put(
                    "candidates",
                    JSONArray().apply {
                        record.candidates.forEach { candidate ->
                            put(
                                JSONObject().apply {
                                    put("name", candidate.canonicalName)
                                    put("gender", candidate.gender.name)
                                    put("confidence", candidate.confidence.toDouble())
                                    put("mentionCount", candidate.mentionCount)
                                    put("triggerLine", candidate.triggerLine)
                                }
                            )
                        }
                    }
                )
            }
            scanFileForBook(bookId).writeText(root.toString(), Charsets.UTF_8)
        }
    }

    fun clearScanRecord(bookId: Long) {
        runCatching { scanFileForBook(bookId).delete() }
    }

    fun load(bookId: Long): CharacterCast {
        val file = fileForBook(bookId)
        if (!file.exists()) return CharacterCast(bookId = bookId)
        return runCatching { parseSnapshot(file.readText(Charsets.UTF_8), bookId) }
            .getOrNull()
            ?: CharacterCast(bookId = bookId)
    }

    /**
     * Reads a snapshot written by [saveStrict].
     *
     * The `bookId` recorded inside the file is ignored on purpose: an imported cast is applied to
     * whichever book is open, so a cast exported from one device can seed the same book on another.
     * Throws on malformed JSON; callers that are guessing (an import) should wrap it in runCatching.
     */
    fun parseSnapshot(json: String, bookId: Long): CharacterCast {
        val root = JSONObject(json)
        val cfgObj = root.optJSONObject("narrativeConfig")
        val narrativeConfig = if (cfgObj != null) {
            fun readStringList(key: String): List<String> {
                val arr = cfgObj.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i, "").trim().takeIf { it.isNotEmpty() }
                }.distinct()
            }
            CastNarrativeConfig(
                narratorGender = runCatching {
                    Gender.valueOf(cfgObj.optString("narratorGender", "NEUTRAL"))
                }.getOrDefault(Gender.NEUTRAL),
                firstPersonProtagonistName = cfgObj.optString("firstPersonProtagonistName", "").trim(),
                firstPersonProtagonistGender = runCatching {
                    Gender.valueOf(cfgObj.optString("firstPersonProtagonistGender", "NEUTRAL"))
                }.getOrDefault(Gender.NEUTRAL),
                unifyMaleVoices = cfgObj.optBoolean("unifyMaleVoices", false),
                selectedMaleVoiceKeys = readStringList("selectedMaleVoiceKeys"),
                unifyFemaleVoices = cfgObj.optBoolean("unifyFemaleVoices", false),
                selectedFemaleVoiceKeys = readStringList("selectedFemaleVoiceKeys")
            )
        } else {
            CastNarrativeConfig()
        }

        val arr = root.optJSONArray("characters") ?: JSONArray()
        val chars = (0 until arr.length()).mapNotNull { idx ->
            val o = arr.optJSONObject(idx) ?: return@mapNotNull null
            val name = o.optString("canonicalName", "").trim()
            if (name.isEmpty()) return@mapNotNull null
            val aliasesArr = o.optJSONArray("aliases") ?: JSONArray()
            val aliases = (0 until aliasesArr.length()).mapNotNull { aIdx ->
                aliasesArr.optString(aIdx, "").trim().takeIf { it.isNotEmpty() }
            }
            val snippetsArr = o.optJSONArray("evidenceSnippets") ?: JSONArray()
            val snippets = (0 until snippetsArr.length()).mapNotNull { sIdx ->
                snippetsArr.optString(sIdx, "").trim().takeIf { it.isNotEmpty() }
            }.take(5)
            CharacterProfile(
                canonicalName = name,
                aliases = aliases,
                gender = runCatching { Gender.valueOf(o.optString("gender", "NEUTRAL")) }.getOrDefault(Gender.NEUTRAL),
                confidence = o.optDouble("confidence", 0.5).toFloat().coerceIn(0f, 1f),
                mentionCount = o.optInt("mentionCount", 0).coerceAtLeast(0),
                speechTagHits = o.optInt("speechTagHits", 0).coerceAtLeast(0),
                archetype = o.optString("archetype", ""),
                assignedVoiceId = o.optString("assignedVoiceId", ""),
                assignedEnginePackage = o.optString("assignedEnginePackage", ""),
                assignedLocaleTag = o.optString("assignedLocaleTag", ""),
                colorHex = o.optString("colorHex", "#C96528"),
                evidenceSnippets = snippets
            )
        }
        val ignoredArr = root.optJSONArray("ignoredNames") ?: JSONArray()
        val ignored = (0 until ignoredArr.length()).mapNotNull { idx ->
            ignoredArr.optString(idx, "").trim().takeIf { it.isNotEmpty() }
        }
        return CharacterCast(
            bookId = bookId,
            narrativeConfig = narrativeConfig,
            characters = chars,
            ignoredNames = ignored
        )
    }

    /** Best effort: a failed write is ignored. */
    fun save(cast: CharacterCast) {
        runCatching { saveStrict(cast) }
    }

    /** The same write, but a failure propagates. See [saveScanRecordStrict]. */
    fun saveStrict(cast: CharacterCast) {
        if (cast.bookId <= 0L) return
        run {
            val root = JSONObject().apply {
                put("bookId", cast.bookId)
                put("updatedAt", System.currentTimeMillis())
                put(
                    "narrativeConfig",
                    JSONObject().apply {
                        put("narratorGender", cast.narrativeConfig.narratorGender.name)
                        put("firstPersonProtagonistName", cast.narrativeConfig.firstPersonProtagonistName)
                        put("firstPersonProtagonistGender", cast.narrativeConfig.firstPersonProtagonistGender.name)
                        put("unifyMaleVoices", cast.narrativeConfig.unifyMaleVoices)
                        put("selectedMaleVoiceKeys", JSONArray(cast.narrativeConfig.selectedMaleVoiceKeys))
                        put("unifyFemaleVoices", cast.narrativeConfig.unifyFemaleVoices)
                        put("selectedFemaleVoiceKeys", JSONArray(cast.narrativeConfig.selectedFemaleVoiceKeys))
                    }
                )
                put("ignoredNames", JSONArray(cast.ignoredNames))
                val charsArr = JSONArray()
                cast.characters.forEach { profile ->
                    charsArr.put(
                        JSONObject().apply {
                            put("canonicalName", profile.canonicalName)
                            put("aliases", JSONArray(profile.aliases))
                            put("gender", profile.gender.name)
                            put("confidence", profile.confidence.toDouble())
                            put("mentionCount", profile.mentionCount)
                            if (profile.speechTagHits > 0) {
                                put("speechTagHits", profile.speechTagHits)
                            }
                            put("archetype", profile.archetype)
                            put("assignedVoiceId", profile.assignedVoiceId)
                            put("assignedEnginePackage", profile.assignedEnginePackage)
                            put("assignedLocaleTag", profile.assignedLocaleTag)
                            put("colorHex", profile.colorHex)
                            if (profile.evidenceSnippets.isNotEmpty()) {
                                put("evidenceSnippets", JSONArray(profile.evidenceSnippets.take(5)))
                            }
                        }
                    )
                }
                put("characters", charsArr)
            }
            // The first save of a book can be the first thing that ever touches this directory: a
            // fresh install, or a cast imported before any scan record was written. writeText does
            // not create the directory, and the failure was swallowed by save(), so the cast was
            // silently never stored.
            val target = fileForBook(cast.bookId)
            target.parentFile?.mkdirs()
            target.writeText(root.toString(2), Charsets.UTF_8)
        }
    }

    fun clear(bookId: Long) {
        runCatching { fileForBook(bookId).delete() }
    }

    companion object {
        /**
         * The per-book snapshot on disk. Public so the character sheet can hand the file to a
         * share intent without the repository having to be in the middle of it.
         */
        fun snapshotFile(baseDir: File, bookId: Long): File =
            File(File(baseDir, "character_casts"), "book_${bookId}_character_cast.json")
    }
}
