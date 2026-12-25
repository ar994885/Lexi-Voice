package com.example.tts

import com.example.attribution.CastNarrativeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for voice-gender classification (including Kokoro prefixes),
 * male/female unify toggles, and explicitly selected voice pools (including online voices).
 */
class CharacterVoiceCatalogTest {

    private val voices = listOf(
        TtsVoiceOption(
            enginePackage = "com.kokoro",
            engineLabel = "Kokoro",
            name = "af_bella",
            localeTag = "en-US",
            displayLocale = "English (US)",
            isNetworkRequired = false
        ),
        TtsVoiceOption(
            enginePackage = "com.kokoro",
            engineLabel = "Kokoro",
            name = "bf_alice",
            localeTag = "en-GB",
            displayLocale = "English (UK)",
            isNetworkRequired = false
        ),
        TtsVoiceOption(
            enginePackage = "com.kokoro",
            engineLabel = "Kokoro",
            name = "am_adam",
            localeTag = "en-US",
            displayLocale = "English (US)",
            isNetworkRequired = false
        ),
        TtsVoiceOption(
            enginePackage = "com.kokoro",
            engineLabel = "Kokoro",
            name = "bm_lewis",
            localeTag = "en-GB",
            displayLocale = "English (UK)",
            isNetworkRequired = false
        ),
        TtsVoiceOption(
            enginePackage = "com.online",
            engineLabel = "Cloud TTS",
            name = "cloud_hero_male",
            localeTag = "en-US",
            displayLocale = "English (US)",
            isNetworkRequired = true
        )
    )

    @Test
    fun `kokoro prefixes classify male and female voices accurately`() {
        assertEquals(CharacterVoiceCatalog.GENDER_FEMALE, CharacterVoiceCatalog.classifyLocalVoiceGender("af_bella"))
        assertEquals(CharacterVoiceCatalog.GENDER_FEMALE, CharacterVoiceCatalog.classifyLocalVoiceGender("bf_alice"))
        assertEquals(CharacterVoiceCatalog.GENDER_MALE, CharacterVoiceCatalog.classifyLocalVoiceGender("am_adam"))
        assertEquals(CharacterVoiceCatalog.GENDER_MALE, CharacterVoiceCatalog.classifyLocalVoiceGender("bm_lewis"))
        assertEquals(CharacterVoiceCatalog.GENDER_NEUTRAL, CharacterVoiceCatalog.classifyLocalVoiceGender("custom_voice_01"))
    }

    @Test
    fun `empty available voices returns empty allocated voice safely`() {
        val allocated = CharacterVoiceCatalog.pickLocalVoiceForConfig(
            gender = CharacterVoiceCatalog.GENDER_MALE,
            config = CastNarrativeConfig(),
            availableVoices = emptyList(),
            preferredLocaleTag = "en-US",
            alreadyUsedVoiceKeys = emptyMap(),
            alreadyUsedEngines = emptyMap(),
            characterOrdinal = 0
        )
        assertEquals("", allocated.voiceName)
        assertEquals(1.0f, allocated.pitchOffset, 0.001f)
    }

    @Test
    fun `unify mode returns one consistent voice for all characters of that gender`() {
        val config = CastNarrativeConfig(
            unifyFemaleVoices = true,
            selectedFemaleVoiceKeys = listOf(CharacterVoiceCatalog.voiceKey("com.kokoro", "bf_alice"))
        )
        val first = CharacterVoiceCatalog.pickLocalVoiceForConfig(
            gender = CharacterVoiceCatalog.GENDER_FEMALE,
            config = config,
            availableVoices = voices,
            preferredLocaleTag = "en-US",
            alreadyUsedVoiceKeys = emptyMap(),
            alreadyUsedEngines = emptyMap(),
            characterOrdinal = 0
        )
        val second = CharacterVoiceCatalog.pickLocalVoiceForConfig(
            gender = CharacterVoiceCatalog.GENDER_FEMALE,
            config = config,
            availableVoices = voices,
            preferredLocaleTag = "en-US",
            alreadyUsedVoiceKeys = mapOf(CharacterVoiceCatalog.voiceKey("com.kokoro", "bf_alice") to 1),
            alreadyUsedEngines = mapOf("com.kokoro" to 1),
            characterOrdinal = 1
        )
        assertEquals("bf_alice", first.voiceName)
        assertEquals("bf_alice", second.voiceName)
    }

    @Test
    fun `explicitly selected pool honors network-required voice`() {
        val onlineKey = CharacterVoiceCatalog.voiceKey("com.online", "cloud_hero_male")
        val config = CastNarrativeConfig(
            unifyMaleVoices = false,
            selectedMaleVoiceKeys = listOf(onlineKey)
        )
        val chosen = CharacterVoiceCatalog.pickLocalVoiceForConfig(
            gender = CharacterVoiceCatalog.GENDER_MALE,
            config = config,
            availableVoices = voices,
            preferredLocaleTag = "en-US",
            alreadyUsedVoiceKeys = emptyMap(),
            alreadyUsedEngines = emptyMap(),
            characterOrdinal = 0
        )
        assertEquals("cloud_hero_male", chosen.voiceName)
        assertEquals("com.online", chosen.enginePackage)
    }

    @Test
    fun `female character does not receive known male voice when female or neutral exists`() {
        val onlyMaleAndNeutral = listOf(
            TtsVoiceOption(name = "am_adam", localeTag = "en-US", displayLocale = "English (US)", isNetworkRequired = false, enginePackage = "pkg", engineLabel = "Pkg"),
            TtsVoiceOption(name = "neutral_voice_x", localeTag = "en-US", displayLocale = "English (US)", isNetworkRequired = false, enginePackage = "pkg", engineLabel = "Pkg")
        )
        val chosen = CharacterVoiceCatalog.pickLocalVoiceForConfig(
            gender = CharacterVoiceCatalog.GENDER_FEMALE,
            config = CastNarrativeConfig(),
            availableVoices = onlyMaleAndNeutral,
            preferredLocaleTag = "en-US",
            alreadyUsedVoiceKeys = emptyMap(),
            alreadyUsedEngines = emptyMap(),
            characterOrdinal = 0
        )
        assertTrue("Expected neutral fallback rather than male voice", chosen.voiceName == "neutral_voice_x")
    }
}
