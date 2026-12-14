package com.example.tts

/**
 * Paced word timings for engines that never report `onRangeStart`.
 *
 * Many installed engines report nothing at all, so a word paint driven only by callbacks
 * would never paint on those devices. This models how long the sentence should take and
 * hands out one word at a time while it is spoken.
 *
 * The model is the one recorded in the brief: words at 180 wpm scaled by the effective
 * rate, a pause for each comma and each sentence terminator inside the sentence, and the
 * remaining time distributed across words by length. It is an estimate — it converges on
 * the real pace only because the ticker is cancelled the moment a real range arrives.
 *
 * Pure Kotlin: no Android, no clocks. Times are relative to the sentence start.
 */
object WordPaintEstimator {

    const val BASE_WPM = 180.0
    const val COMMA_PAUSE_MS = 120L
    const val TERMINATOR_PAUSE_MS = 250L

    private const val COMMA_CHARS = ",;:"
    private const val TERMINATOR_CHARS = ".!?…"

    /**
     * Start/end pairs for each word, relative to the sentence start, in word order.
     *
     * Empty when there is nothing to paint.
     */
    fun intervals(
        text: String,
        words: List<WordSegmentation.WordSpan>,
        rate: Float
    ): List<Pair<Long, Long>> {
        if (words.isEmpty()) return emptyList()
        val effectiveRate = rate.takeIf { it > 0.05f } ?: 1f

        val spokenMs = (words.size / (BASE_WPM * effectiveRate) * 60_000.0).toLong()
        val pauses = LongArray(words.size)
        var pauseTotal = 0L
        for (i in words.indices) {
            val next = text.getOrNull(words[i].end) ?: continue
            val pause = when {
                next in COMMA_CHARS -> COMMA_PAUSE_MS
                next in TERMINATOR_CHARS && i != words.lastIndex -> TERMINATOR_PAUSE_MS
                else -> 0L
            }
            pauses[i] = pause
            pauseTotal += pause
        }

        val total = (spokenMs + pauseTotal).coerceAtLeast(words.size.toLong())
        val distributable = (total - pauseTotal).coerceAtLeast(words.size.toLong())

        val weights = words.map { word ->
            val token = text.substring(word.start.coerceAtLeast(0), word.end.coerceAtMost(text.length))
            (token.codePointCount(0, token.length) + 1).toDouble()
        }
        val weightTotal = weights.sum().takeIf { it > 0.0 } ?: words.size.toDouble()

        val out = ArrayList<Pair<Long, Long>>(words.size)
        var cursor = 0L
        for (i in words.indices) {
            val span = (distributable * (weights[i] / weightTotal)).toLong().coerceAtLeast(1L)
            val start = cursor
            val end = start + span
            out.add(start to end)
            cursor = end + pauses[i]
        }
        return out
    }
}
