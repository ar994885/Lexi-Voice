package com.example.tts

/**
 * One sentence of a chapter, and who is speaking it.
 *
 * [deliveryCue] is a short tone word the attribution engine picked up from the dialogue
 * tag ("whispered", "snapped"). Nothing on the local path reads it — an Android voice has
 * no tone parameter — but it is stored with the script because it is cheap to keep and it
 * is the one thing a future expressive engine would need.
 */
data class SentenceSpeakerAssignment(
    val sentenceIndex: Int,
    val speakerName: String,
    val deliveryCue: String = ""
)
