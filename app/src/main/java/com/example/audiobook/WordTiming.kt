package com.example.audiobook

import com.example.tts.WordSegmentation

/**
 * One spoken word inside a sentence, in absolute timeline milliseconds.
 *
 * Character offsets index the sentence's own text, so the player can lay the sentence
 * out word by word without storing the words anywhere.
 */
data class WordTiming(
    val wordIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * A linked legacy export may contain the decorative space that the current
 * parser removes. Only remap when the parser explicitly identified that
 * exact gap AND deleting precisely one hair/ordinary space produces the
 * entire current sentence. The media, sync map and absolute times are
 * untouched. Map-only playback keeps its original text and timings.
 */
internal fun remapLegacyDecorativeInitialTimings(
    rawText: String,
    correctedText: String,
    gapOffset: Int?,
    timings: List<WordTiming>
): List<WordTiming> {
    if (gapOffset == null || rawText == correctedText) return timings
    if (gapOffset !in rawText.indices || rawText[gapOffset] !in setOf('\u200A', ' ') ||
        rawText.removeRange(gapOffset, gapOffset + 1) != correctedText) return emptyList()
    fun correctedOffset(offset: Int) = if (offset > gapOffset) offset - 1 else offset
    return timings.mapNotNull { timing ->
        if (timing.charStart < 0 || timing.charEnd > rawText.length ||
            timing.charEnd <= timing.charStart) return@mapNotNull null
        val start = correctedOffset(timing.charStart)
        val end = correctedOffset(timing.charEnd)
        if (end <= start) null else timing.copy(charStart = start, charEnd = end)
    }
}

/**
 * Word timings for the audiobook player.
 *
 * `sync_map.json` only ever carried sentence times, which is why the M4B player could
 * centre a sentence but not light a word. The engine's `onRangeStart` cannot help here
 * either: it fires for live `speak()` only, and playing a rendered M4B is just audio.
 * So word times are *written down* at export, and computed at read time for every file
 * that predates them.
 *
 * Everything here is pure Kotlin so the distribution can be tested without a device.
 */
object WordTimingEstimator {

    /** Silence reserved at each end of a sentence before words are distributed. */
    const val LEAD_IN_MS = 60L
    const val LEAD_OUT_MS = 60L

    /** A word followed by one of these holds a pause the audio already contains. */
    const val PAUSE_COMMA_MS = 90L
    const val TERMINATOR_PAUSE_MS = 250L

    private const val COMMA_CHARS = ",;:"
    private const val TERMINATOR_CHARS = ".!?…"

    /**
     * Timings for one sentence.
     *
     * [storedOffsets] are the relative offsets written at export (or by a future
     * aligner). They are used only when they are structurally valid — ascending, first
     * entry zero, one entry per segmented word, inside the sentence — otherwise the
     * weighted estimate is used. A malformed map must never stop a book playing.
     */
    fun timingsFor(
        text: String,
        startMs: Long,
        endMs: Long,
        storedOffsets: List<Int>? = null
    ): List<WordTiming> {
        val words = WordSegmentation.words(text)
        if (words.isEmpty()) return emptyList()
        val durationMs = endMs - startMs
        if (durationMs <= 0L) return emptyList()

        storedToTimings(words, startMs, endMs, storedOffsets)?.let { return it }
        return estimate(words, text, startMs, endMs)
    }

    private fun storedToTimings(
        words: List<WordSegmentation.WordSpan>,
        startMs: Long,
        endMs: Long,
        offsets: List<Int>?
    ): List<WordTiming>? {
        if (offsets == null || offsets.size != words.size) return null
        if (offsets.first() != 0) return null
        val duration = (endMs - startMs).coerceAtLeast(0L)
        for (i in offsets.indices) {
            if (offsets[i] < 0) return null
            if (offsets[i].toLong() >= duration) return null
            if (i > 0 && offsets[i] <= offsets[i - 1]) return null
        }
        return words.mapIndexed { index, word ->
            val from = startMs + offsets[index]
            val to = if (index == words.lastIndex) endMs else startMs + offsets[index + 1]
            WordTiming(index, word.start, word.end, from, to)
        }
    }

    private fun estimate(
        words: List<WordSegmentation.WordSpan>,
        text: String,
        startMs: Long,
        endMs: Long
    ): List<WordTiming> {
        val duration = endMs - startMs
        // No lead-in offset is added to the first word: the stored map's first entry must
        // be zero, and a first entry of zero means any lead-in is part of the first
        // interval. Only the tail is reserved, so the last word cannot overrun the
        // sentence end.
        val leadOut = LEAD_OUT_MS.coerceAtMost(duration / 8)

        val weights = DoubleArray(words.size)
        val pauses = LongArray(words.size)
        var pauseTotal = 0L
        for (i in words.indices) {
            val word = words[i]
            val token = text.substring(word.start, word.end)
            var weight = token.codePointCount(0, token.length).toDouble() + 1.0
            // Digits and acronyms are spoken letter by letter or digit by digit and take
            // longer than their character count suggests.
            if (token.any { it.isDigit() } || (token.length in 2..6 && token.all { it.isUpperCase() })) {
                weight *= 1.4
            }
            // The first word after a full stop carries the release of that stop.
            if (i > 0 && startsAfterTerminator(text, words[i - 1].end, word.start)) {
                weight *= 1.15
            }
            weights[i] = weight

            val nextChar = text.getOrNull(word.end)
            if (nextChar != null) {
                when {
                    nextChar in COMMA_CHARS -> {
                        pauses[i] = PAUSE_COMMA_MS
                        pauseTotal += PAUSE_COMMA_MS
                    }
                    nextChar in TERMINATOR_CHARS && i != words.lastIndex -> {
                        pauses[i] = TERMINATOR_PAUSE_MS
                        pauseTotal += TERMINATOR_PAUSE_MS
                    }
                }
            }
        }

        val weightTotal = weights.sum().takeIf { it > 0.0 } ?: words.size.toDouble()
        var distributable = duration - leadOut - pauseTotal
        // A very short sentence cannot pay for its own punctuation. Drop the pause
        // reserve rather than producing words that end before they start.
        if (distributable < words.size * MIN_WORD_MS) {
            distributable = (duration - leadOut).coerceAtLeast(words.size.toLong() * 1L)
            pauses.fill(0L)
        }

        val timings = ArrayList<WordTiming>(words.size)
        var cursor = startMs
        for (i in words.indices) {
            val span = (distributable * (weights[i] / weightTotal)).toLong().coerceAtLeast(1L)
            val wordStart = cursor
            val wordEnd = (wordStart + span).coerceAtMost(endMs)
            timings.add(WordTiming(i, words[i].start, words[i].end, wordStart, wordEnd))
            cursor = wordEnd + pauses[i]
            if (cursor >= endMs) cursor = endMs
        }
        // Pin the last word to the sentence end so the karaoke cannot end early.
        if (timings.isNotEmpty()) {
            val last = timings.last()
            timings[timings.lastIndex] = last.copy(endMs = endMs)
        }
        return timings
    }

    private fun startsAfterTerminator(text: String, previousEnd: Int, currentStart: Int): Boolean {
        for (i in previousEnd until currentStart) {
            if (text[i] in TERMINATOR_CHARS) return true
        }
        return false
    }

    /** Offsets relative to the sentence start, for writing into `sync_map.json`. */
    fun offsetsMsFor(
        text: String,
        startMs: Long,
        endMs: Long,
        storedOffsets: List<Int>? = null
    ): List<Int> {
        val timings = timingsFor(text, startMs, endMs, storedOffsets)
        return timings.map { (it.startMs - startMs).toInt().coerceAtLeast(0) }
    }

    /** The word speaking at [positionMs], or null outside the sentence. */
    fun wordAt(timings: List<WordTiming>, positionMs: Long): WordTiming? {
        if (timings.isEmpty()) return null
        var low = 0
        var high = timings.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val timing = timings[mid]
            when {
                positionMs < timing.startMs -> high = mid - 1
                positionMs >= timing.endMs -> low = mid + 1
                else -> return timing
            }
        }
        return null
    }

    private const val MIN_WORD_MS = 40L
}
