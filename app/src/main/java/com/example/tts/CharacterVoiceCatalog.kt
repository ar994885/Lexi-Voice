package com.example.tts

import java.util.Locale

data class AllocatedLocalVoice(
    val enginePackage: String,
    val voiceName: String,
    val localeTag: String,
    val pitchOffset: Float
)

/**
 * Local multi-voice allocation: gender and archetype to a voice from the engines
 * installed on the phone, plus the colour a character is drawn with.
 * Ensures every character in a book receives a gender-appropriate, distinct voice
 * spread across installed TTS speech engines and locales with consistent color identity.
 */
object CharacterVoiceCatalog {
    const val GENDER_MALE = "MALE"
    const val GENDER_FEMALE = "FEMALE"
    const val GENDER_NEUTRAL = "NEUTRAL"
    const val NARRATOR_NAME = "Narrator"

    val characterColors: List<String> = listOf(
        "#C96528", // Warm Literary Amber (Narrator default)
        "#2A6F68", // Editorial Teal
        "#4F5D95", // Slate Indigo
        "#B35C44", // Terracotta
        "#4D7A5A", // Sage Forest
        "#7D4E7B", // Muted Plum
        "#5B6B7C", // Steel Slate
        "#A47E2C"  // Burnished Ochre
    )

    fun normalizeGender(raw: String?): String {
        return when (raw?.trim()?.uppercase(Locale.ROOT)) {
            "M", "MALE", "MAN", "BOY", "HE", "HIM" -> GENDER_MALE
            "F", "FEMALE", "WOMAN", "GIRL", "SHE", "HER" -> GENDER_FEMALE
            else -> GENDER_NEUTRAL
        }
    }

    fun pickColorHex(index: Int, isNarrator: Boolean = false): String {
        if (isNarrator) return characterColors.first()
        val nonNarrator = characterColors.drop(1)
        return nonNarrator[index.coerceAtLeast(0) % nonNarrator.size]
    }

    /**
     * Allocates a distinct local Android TTS voice across all installed engines and locales,
     * preferring gender-matched voices and spreading characters across different speech
     * engines when multiple engines are installed on the device.
     */
    fun pickMultiEngineLocalVoice(
        gender: String,
        availableVoices: List<TtsVoiceOption>,
        preferredLocaleTag: String,
        alreadyUsedVoiceKeys: Map<String, Int>,
        alreadyUsedEngines: Map<String, Int>,
        characterOrdinal: Int,
        isNarrator: Boolean = false
    ): AllocatedLocalVoice {
        val normGender = normalizeGender(gender)
        // Second gate on the same rule: even if a caller hands us a list that still holds a
        // network-required voice, it cannot be assigned.
        val offlineVoices = availableVoices.filterNot { it.isNetworkRequired }
        val localeMatches = filterVoicesByLocale(offlineVoices, preferredLocaleTag)
        val pool = if (localeMatches.isNotEmpty()) localeMatches else offlineVoices

        val genderMatched = pool.filter { classifyLocalVoiceGender(it.name) == normGender }
        val candidates = when {
            genderMatched.isNotEmpty() -> genderMatched
            pool.isNotEmpty() -> pool
            else -> emptyList()
        }

        val chosen: TtsVoiceOption? = if (isNarrator) {
            candidates.firstOrNull { !it.isNetworkRequired }
                ?: candidates.firstOrNull()
        } else {
            // Sort by least-used voice key, then least-used engine package, then offline availability
            candidates.sortedWith(
                compareBy<TtsVoiceOption> { v ->
                    alreadyUsedVoiceKeys[voiceKey(v.enginePackage, v.name)] ?: 0
                }.thenBy { v ->
                    alreadyUsedEngines[v.enginePackage] ?: 0
                }.thenBy { v ->
                    if (v.isNetworkRequired) 1 else 0
                }
            ).firstOrNull()
        }

        val chosenVoiceName = chosen?.name.orEmpty()
        val chosenEngine = chosen?.enginePackage.orEmpty()
        val chosenLocale = chosen?.localeTag?.ifBlank { preferredLocaleTag } ?: preferredLocaleTag
        val key = voiceKey(chosenEngine, chosenVoiceName)
        val usageCount = if (chosenVoiceName.isNotBlank()) (alreadyUsedVoiceKeys[key] ?: 0) else characterOrdinal

        val pitchOffset = when {
            isNarrator -> 1.0f
            normGender == GENDER_MALE -> {
                val offsets = floatArrayOf(0.88f, 0.80f, 0.94f, 0.74f, 0.91f)
                offsets[(usageCount + characterOrdinal).coerceAtLeast(0) % offsets.size]
            }
            normGender == GENDER_FEMALE -> {
                val offsets = floatArrayOf(1.12f, 1.20f, 1.06f, 1.26f, 1.16f)
                offsets[(usageCount + characterOrdinal).coerceAtLeast(0) % offsets.size]
            }
            else -> {
                val offsets = floatArrayOf(1.0f, 0.95f, 1.05f, 0.92f)
                offsets[(usageCount + characterOrdinal).coerceAtLeast(0) % offsets.size]
            }
        }

        return AllocatedLocalVoice(
            enginePackage = chosenEngine,
            voiceName = chosenVoiceName,
            localeTag = chosenLocale,
            pitchOffset = pitchOffset
        )
    }

    fun pickLocalVoiceAndPitch(
        gender: String,
        availableVoices: List<TtsVoiceOption>,
        localeTag: String,
        alreadyUsedLocalVoices: Map<String, Int>,
        characterOrdinal: Int,
        isNarrator: Boolean = false
    ): Pair<String, Float> {
        val allocated = pickMultiEngineLocalVoice(
            gender = gender,
            availableVoices = availableVoices,
            preferredLocaleTag = localeTag,
            alreadyUsedVoiceKeys = alreadyUsedLocalVoices,
            alreadyUsedEngines = emptyMap(),
            characterOrdinal = characterOrdinal,
            isNarrator = isNarrator
        )
        return allocated.voiceName to allocated.pitchOffset
    }

    fun voiceKey(enginePackage: String, voiceName: String): String =
        "${enginePackage.trim()}::${voiceName.trim()}"

    fun filterVoicesByLocale(voices: List<TtsVoiceOption>, localeTag: String): List<TtsVoiceOption> {
        if (localeTag.isBlank()) return voices
        val exact = voices.filter { it.localeTag.equals(localeTag, ignoreCase = true) }
        if (exact.isNotEmpty()) return exact
        val baseLang = localeTag.substringBefore('-').substringBefore('_')
        return voices.filter { it.localeTag.startsWith(baseLang, ignoreCase = true) }
    }

    /**
     * Best-effort gender hint from common Android TTS voice naming conventions
     * (Google Speech Services codes like iob/iog/iom/sfg/tpf/tpd/rjs, Samsung, Sherpa/Piper, RHVoice, etc.).
     */
    fun classifyLocalVoiceGender(voiceName: String): String {
        val lower = voiceName.lowercase(Locale.ROOT)
        val maleHints = listOf(
            "male", "-man", "_man", "-m-", "_m_", "iom", "iob", "tpd", "iol", "rjs",
            "gba", "gbb", "gbd", "aud", "auc", "aum", "sfb", "sfd", "baritone",
            "david", "mark", "james", "ryan", "alan", "joe", "danny", "bryce", "john", "arthur"
        )
        val femaleHints = listOf(
            "female", "-woman", "_woman", "-f-", "_f_", "sfg", "tpf", "tpc", "iog",
            "gbf", "gbc", "auf", "aua", "sfa", "sfc", "soprano",
            "samantha", "karen", "emma", "aria", "amy", "alba", "cori", "jenny", "kristin", "ljspeech"
        )
        if (femaleHints.any { lower.contains(it) }) return GENDER_FEMALE
        if (maleHints.any { lower.contains(it) }) return GENDER_MALE
        return GENDER_NEUTRAL
    }

}
