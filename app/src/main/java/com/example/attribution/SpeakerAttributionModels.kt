package com.example.attribution

import com.example.tts.SentenceSpeakerAssignment

enum class Gender {
    MALE,
    FEMALE,
    NEUTRAL,
    UNKNOWN
}

enum class AttributionMethod {
    EXPLICIT_REGEX,
    ACTION_BEAT,
    HOBBS_PRONOUN,
    VITERBI_HMM,
    FIRST_PERSON,
    NARRATOR
}

data class ParagraphNode(
    val index: Int,
    val rawText: String,
    val isSceneBreak: Boolean = false
)

data class DialogueSegment(
    val paragraphIndex: Int,
    val quoteIndex: Int,
    val sentenceIndices: List<Int> = emptyList(),
    val speaker: String,
    val gender: Gender,
    val confidence: Float,
    val text: String,
    val isDialogue: Boolean,
    val method: AttributionMethod
)

data class CharacterProfile(
    val canonicalName: String,
    val aliases: List<String> = emptyList(),
    val gender: Gender = Gender.NEUTRAL,
    val confidence: Float = 0.5f,
    val mentionCount: Int = 0,
    val archetype: String = "",
    val assignedVoiceId: String = "",
    val assignedEnginePackage: String = "",
    val assignedLocaleTag: String = "",
    val colorHex: String = "#C96528"
)

data class CastNarrativeConfig(
    val narratorGender: Gender = Gender.NEUTRAL,
    val firstPersonProtagonistName: String = "",
    val firstPersonProtagonistGender: Gender = Gender.NEUTRAL
)

data class CharacterCast(
    val bookId: Long,
    val narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
    val characters: List<CharacterProfile> = emptyList()
)

data class ChapterAttributionResult(
    val segments: List<DialogueSegment>,
    val sentenceSpeakers: Map<Int, SentenceSpeakerAssignment>,
    val characters: List<CharacterProfile>
)
