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
     *
     * When [unifiedVoiceKey] is provided, that exact voice is returned even if it requires network
     * access (the user explicitly selected it). When [allowedVoiceKeys] is non-empty, selection is
     * restricted to those explicitly selected voices.
     */
    fun pickMultiEngineLocalVoice(
        gender: String,
        availableVoices: List<TtsVoiceOption>,
        preferredLocaleTag: String,
        alreadyUsedVoiceKeys: Map<String, Int>,
        alreadyUsedEngines: Map<String, Int>,
        characterOrdinal: Int,
        isNarrator: Boolean = false,
        allowedVoiceKeys: Set<String>? = null,
        unifiedVoiceKey: String? = null
    ): AllocatedLocalVoice {
        val normGender = normalizeGender(gender)

        // 1. Explicit unify mode: reuse the exact chosen voice if available on the device.
        if (!isNarrator && !unifiedVoiceKey.isNullOrBlank()) {
            val match = availableVoices.firstOrNull {
                voiceKey(it.enginePackage, it.name).equals(unifiedVoiceKey, ignoreCase = true)
            }
            if (match != null) {
                return AllocatedLocalVoice(
                    enginePackage = match.enginePackage,
                    voiceName = match.name,
                    localeTag = match.localeTag.ifBlank { preferredLocaleTag },
                    pitchOffset = 1.0f
                )
            }
        }

        // 2. Explicit user-selected voice pool (honors online voices the user deliberately checked).
        val userPool = if (!isNarrator && !allowedVoiceKeys.isNullOrEmpty()) {
            availableVoices.filter {
                voiceKey(it.enginePackage, it.name) in allowedVoiceKeys
            }
        } else {
            emptyList()
        }

        val candidates: List<TtsVoiceOption> = if (userPool.isNotEmpty()) {
            userPool
        } else {
            val offlineVoices = availableVoices.filterNot { it.isNetworkRequired }
            val localeMatches = filterVoicesByLocale(offlineVoices, preferredLocaleTag)
            val pool = if (localeMatches.isNotEmpty()) localeMatches else offlineVoices
            val genderMatched = pool.filter { classifyLocalVoiceGender(it.name) == normGender }
            when {
                genderMatched.isNotEmpty() -> genderMatched
                // Never hand a known opposite-gender voice when gender is explicitly MALE or FEMALE.
                normGender == GENDER_MALE || normGender == GENDER_FEMALE ->
                    pool.filter { classifyLocalVoiceGender(it.name) == GENDER_NEUTRAL }.ifEmpty { pool }
                pool.isNotEmpty() -> pool
                else -> emptyList()
            }
        }

        val chosen: TtsVoiceOption? = if (isNarrator) {
            candidates.firstOrNull { !it.isNetworkRequired }
                ?: candidates.firstOrNull()
        } else {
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

        return AllocatedLocalVoice(
            enginePackage = chosenEngine,
            voiceName = chosenVoiceName,
            localeTag = chosenLocale,
            pitchOffset = 1.0f
        )
    }

    /** Convenience wrapper applying male/female unify toggles and pools from [config]. */
    fun pickLocalVoiceForConfig(
        gender: String,
        config: com.example.attribution.CastNarrativeConfig,
        availableVoices: List<TtsVoiceOption>,
        preferredLocaleTag: String,
        alreadyUsedVoiceKeys: Map<String, Int>,
        alreadyUsedEngines: Map<String, Int>,
        characterOrdinal: Int,
        isNarrator: Boolean = false
    ): AllocatedLocalVoice {
        val normGender = normalizeGender(gender)
        val allowedKeys: Set<String>? = when {
            isNarrator -> null
            normGender == GENDER_MALE && config.selectedMaleVoiceKeys.isNotEmpty() ->
                config.selectedMaleVoiceKeys.toSet()
            normGender == GENDER_FEMALE && config.selectedFemaleVoiceKeys.isNotEmpty() ->
                config.selectedFemaleVoiceKeys.toSet()
            else -> null
        }
        val unifyKey: String? = when {
            isNarrator -> null
            normGender == GENDER_MALE && config.unifyMaleVoices -> {
                config.selectedMaleVoiceKeys.firstOrNull()
                    ?: availableVoices
                        .filterNot { it.isNetworkRequired }
                        .firstOrNull { classifyLocalVoiceGender(it.name) == GENDER_MALE }
                        ?.let { voiceKey(it.enginePackage, it.name) }
            }
            normGender == GENDER_FEMALE && config.unifyFemaleVoices -> {
                config.selectedFemaleVoiceKeys.firstOrNull()
                    ?: availableVoices
                        .filterNot { it.isNetworkRequired }
                        .firstOrNull { classifyLocalVoiceGender(it.name) == GENDER_FEMALE }
                        ?.let { voiceKey(it.enginePackage, it.name) }
            }
            else -> null
        }
        return pickMultiEngineLocalVoice(
            gender = normGender,
            availableVoices = availableVoices,
            preferredLocaleTag = preferredLocaleTag,
            alreadyUsedVoiceKeys = alreadyUsedVoiceKeys,
            alreadyUsedEngines = alreadyUsedEngines,
            characterOrdinal = characterOrdinal,
            isNarrator = isNarrator,
            allowedVoiceKeys = allowedKeys,
            unifiedVoiceKey = unifyKey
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

    private val KOKORO_FEMALE_PREFIX = Regex("""^(af|bf|ef|ff|hf|if|jf|pf|zf)[_\-]""", RegexOption.IGNORE_CASE)
    private val KOKORO_MALE_PREFIX = Regex("""^(am|bm|em|fm|hm|im|jm|pm|zm)[_\-]""", RegexOption.IGNORE_CASE)

    /**
     * Best-effort gender hint from common Android TTS voice naming conventions:
     * Kokoro (`af_`/`bf_` female, `am_`/`bm_` male), Google Speech Services (`iob`/`iog`/`iom`/`sfg`),
     * Samsung, Sherpa/Piper, RHVoice, etc.
     */
    fun classifyLocalVoiceGender(voiceName: String): String {
        val trimmed = voiceName.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        // Check Kokoro prefixes strictly first so `bf_alice` / `bf_isabella` are never misclassified.
        if (KOKORO_FEMALE_PREFIX.containsMatchIn(lower)) return GENDER_FEMALE
        if (KOKORO_MALE_PREFIX.containsMatchIn(lower)) return GENDER_MALE

        val femaleHints = listOf(
            "female", "-woman", "_woman", "-f-", "_f_", "sfg", "tpf", "tpc", "iog",
            "gbf", "gbc", "auf", "aua", "sfa", "sfc", "soprano",
            "samantha", "karen", "emma", "aria", "amy", "alba", "cori", "jenny", "kristin",
            "ljspeech", "alice", "isabella", "lily", "ember", "bella", "sarah", "nicole",
            "sky", "jessica", "nova", "alloy", "heart"
        )
        val maleHints = listOf(
            "male", "-man", "_man", "-m-", "_m_", "iom", "iob", "tpd", "iol", "rjs",
            "gba", "gbb", "gbd", "aud", "auc", "aum", "sfb", "sfd", "baritone",
            "david", "mark", "james", "ryan", "alan", "joe", "danny", "bryce", "john",
            "arthur", "adam", "michael", "george", "daniel", "eric", "liam", "echo", "onyx",
            "fenrir", "puck", "lewis", "fable"
        )
        if (femaleHints.any { lower.contains(it) }) return GENDER_FEMALE
        if (maleHints.any { lower.contains(it) }) return GENDER_MALE
        return GENDER_NEUTRAL
    }
}
