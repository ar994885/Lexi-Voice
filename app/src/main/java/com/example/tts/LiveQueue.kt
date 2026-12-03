package com.example.tts

/**
 * The voice configuration a sentence is spoken with. Two consecutive sentences with
 * equal keys can be queued into one engine queue without a flush; any difference in
 * these five values means the engine has to be reconfigured, which flushes the queue.
 *
 * Compared on the *effective* values — resolved engine, resolved voice name, resolved
 * language tag, effective rate and effective pitch — not on the user's raw settings,
 * because a character's rate offset or a pool fallback changes what is actually used.
 */
data class VoiceKey(
    val engine: String?,
    val voice: String?,
    val language: String?,
    val rate: Float,
    val pitch: Float
) {
    fun sameAs(other: VoiceKey?): Boolean {
        if (other == null) return false
        return engine.orEmpty() == other.engine.orEmpty() &&
            voice.orEmpty() == other.voice.orEmpty() &&
            language.orEmpty() == other.language.orEmpty() &&
            kotlin.math.abs(rate - other.rate) < 0.001f &&
            kotlin.math.abs(pitch - other.pitch) < 0.001f
    }
}

/** One utterance handed to the engine, kept so a late callback can be traced back. */
data class QueuedUtterance(
    val utteranceId: String,
    val sentenceIndex: Int,
    val voiceKey: VoiceKey
)

/**
 * Tracks what the engine has been given but has not finished yet.
 *
 * The queue is deliberately dumb: it knows order, depth and which utterance is
 * actually speaking. It does not speak, and it holds no Android types, so the window
 * arithmetic that used to be untestable is unit-tested directly.
 *
 * Depth 4 / low water 2 is the decision recorded in the brief: keep four utterances
 * outstanding, refill as soon as fewer than two remain, so the engine always has work
 * in hand before the current sentence ends.
 */
class LiveUtteranceQueue(
    private val depth: Int = QUEUE_DEPTH,
    private val lowWater: Int = QUEUE_LOW_WATER
) {
    private val submitted = ArrayList<QueuedUtterance>(depth)
    private var activeId: String? = null

    /** The run's voice configuration; null until the first sentence of a run is queued. */
    var runKey: VoiceKey? = null
        private set

    /** Number of utterances the engine has accepted and not finished. */
    fun outstanding(): Int = submitted.size

    fun isActive(id: String): Boolean = activeId == id

    fun active(): QueuedUtterance? = activeId?.let { id -> submitted.firstOrNull { it.utteranceId == id } }

    fun hasRoom(): Boolean = submitted.size < depth

    fun needsRefill(): Boolean = submitted.size < lowWater

    /** True when the next submission must flush: nothing of this run is in the engine. */
    fun flushRequired(): Boolean = submitted.isEmpty()

    fun beginRun(key: VoiceKey) {
        runKey = key
    }

    fun accept(utterance: QueuedUtterance): Boolean {
        if (submitted.size >= depth) return false
        submitted.add(utterance)
        return true
    }

    fun markStarted(id: String): QueuedUtterance? {
        val record = submitted.firstOrNull { it.utteranceId == id } ?: return null
        activeId = id
        return record
    }

    fun markFinished(id: String): QueuedUtterance? {
        val index = submitted.indexOfFirst { it.utteranceId == id }
        if (index < 0) return null
        val record = submitted.removeAt(index)
        if (activeId == id) activeId = null
        return record
    }

    /** Forget everything. Used on pause, seek, stop, chapter change and run reset. */
    fun reset() {
        submitted.clear()
        activeId = null
        runKey = null
    }

    /** The sentence the engine is speaking right now, if any. */
    fun activeSentenceIndex(): Int? = active()?.sentenceIndex

    fun snapshot(): List<QueuedUtterance> = submitted.toList()

    companion object {
        const val QUEUE_DEPTH = 4
        const val QUEUE_LOW_WATER = 2
    }
}
