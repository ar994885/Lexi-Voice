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

    fun load(bookId: Long): CharacterCast {
        val file = fileForBook(bookId)
        if (!file.exists()) return CharacterCast(bookId = bookId)
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val cfgObj = root.optJSONObject("narrativeConfig")
            val narrativeConfig = if (cfgObj != null) {
                CastNarrativeConfig(
                    narratorGender = runCatching {
                        Gender.valueOf(cfgObj.optString("narratorGender", "NEUTRAL"))
                    }.getOrDefault(Gender.NEUTRAL),
                    firstPersonProtagonistName = cfgObj.optString("firstPersonProtagonistName", "").trim(),
                    firstPersonProtagonistGender = runCatching {
                        Gender.valueOf(cfgObj.optString("firstPersonProtagonistGender", "NEUTRAL"))
                    }.getOrDefault(Gender.NEUTRAL)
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
                CharacterProfile(
                    canonicalName = name,
                    aliases = aliases,
                    gender = runCatching { Gender.valueOf(o.optString("gender", "NEUTRAL")) }.getOrDefault(Gender.NEUTRAL),
                    confidence = o.optDouble("confidence", 0.5).toFloat().coerceIn(0f, 1f),
                    mentionCount = o.optInt("mentionCount", 0).coerceAtLeast(0),
                    archetype = o.optString("archetype", ""),
                    assignedVoiceId = o.optString("assignedVoiceId", ""),
                    assignedEnginePackage = o.optString("assignedEnginePackage", ""),
                    assignedLocaleTag = o.optString("assignedLocaleTag", ""),
                    colorHex = o.optString("colorHex", "#C96528")
                )
            }
            val ignoredArr = root.optJSONArray("ignoredNames") ?: JSONArray()
            val ignored = (0 until ignoredArr.length()).mapNotNull { idx ->
                ignoredArr.optString(idx, "").trim().takeIf { it.isNotEmpty() }
            }
            CharacterCast(
                bookId = bookId,
                narrativeConfig = narrativeConfig,
                characters = chars,
                ignoredNames = ignored
            )
        }.getOrDefault(CharacterCast(bookId = bookId))
    }

    fun save(cast: CharacterCast) {
        if (cast.bookId <= 0L) return
        runCatching {
            val root = JSONObject().apply {
                put("bookId", cast.bookId)
                put("updatedAt", System.currentTimeMillis())
                put(
                    "narrativeConfig",
                    JSONObject().apply {
                        put("narratorGender", cast.narrativeConfig.narratorGender.name)
                        put("firstPersonProtagonistName", cast.narrativeConfig.firstPersonProtagonistName)
                        put("firstPersonProtagonistGender", cast.narrativeConfig.firstPersonProtagonistGender.name)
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
                            put("archetype", profile.archetype)
                            put("assignedVoiceId", profile.assignedVoiceId)
                            put("assignedEnginePackage", profile.assignedEnginePackage)
                            put("assignedLocaleTag", profile.assignedLocaleTag)
                            put("colorHex", profile.colorHex)
                        }
                    )
                }
                put("characters", charsArr)
            }
            fileForBook(cast.bookId).writeText(root.toString(2), Charsets.UTF_8)
        }
    }

    fun clear(bookId: Long) {
        runCatching { fileForBook(bookId).delete() }
    }
}
