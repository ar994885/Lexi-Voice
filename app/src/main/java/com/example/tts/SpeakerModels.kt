package com.example.tts

/**
 * Provenance level of one sentence's speaker assignment.
 *
 * Precedence order is strictly `USER_APPROVED > AI_VERIFIED > AUTO`.
 */
enum class AssignmentSource {
    AUTO,
    AI_VERIFIED,
    USER_APPROVED
}

/**
 * One sentence of a chapter, and who is speaking it.
 *
 * [deliveryCue] is a short tone word the attribution engine picked up from the dialogue
 * tag ("whispered", "snapped").
 *
 * [source] tracks whether the assignment came from offline heuristics ([AssignmentSource.AUTO]),
 * an imported AI chapter reply ([AssignmentSource.AI_VERIFIED]), or direct user approval
 * ([AssignmentSource.USER_APPROVED]).
 *
 * [isMixed] is true when the sentence mixes narration with dialogue or contains two distinct
 * speakers, so the caller never attributes the entire sentence to just the first speaker.
 */
data class SentenceSpeakerAssignment(
    val sentenceIndex: Int,
    val speakerName: String,
    val deliveryCue: String = "",
    val source: AssignmentSource = AssignmentSource.AUTO,
    val isMixed: Boolean = false
)
