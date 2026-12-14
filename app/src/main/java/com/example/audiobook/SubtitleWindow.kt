package com.example.audiobook

import com.example.tts.WordSegmentation

/**
 * One sentence of the paragraph the audiobook subtitle box is showing.
 *
 * [sentenceIndex] is the sync/parser sentence identity, not a position: the window is
 * built from sentences that came out of one chapter, and their timings are looked up by
 * that identity so a reordered or re-exported list cannot light the wrong words.
 */
data class SubtitleSentence(
    val sentenceIndex: Int,
    val text: String
)

/**
 * One displayed slice of the window.
 *
 * [charStart] is the offset of [text] inside the sentence's own text, which is what makes
 * a word timing (relative to the sentence) land on the right characters of a slice.
 */
data class SubtitlePiece(
    val sentenceIndex: Int,
    val text: String,
    val charStart: Int,
    val isActive: Boolean
)

/**
 * What the subtitle box shows: a contiguous run of whole sentences from one paragraph,
 * with the active sentence flagged, or — when one sentence alone is taller than the box —
 * a contiguous measured slice of that sentence around the spoken word.
 *
 * Pure data. No Compose, no Android, so the selection can be tested directly.
 */
data class SubtitleWindow(
    val paragraphIndex: Int,
    val pieces: List<SubtitlePiece>,
    val activePieceIndex: Int,
    val activeSentenceIndex: Int,
    /** True when the active sentence does not fit whole and only a slice of it shows. */
    val oversize: Boolean,
    /** Sentence identities covered, ascending. Hysteresis uses this. */
    val coveredSentenceIndices: List<Int>
) {
    /** Exactly what is drawn, in order. The fit measurement is taken over this string. */
    val text: String get() = pieces.joinToString(" ") { it.text }

    val activePiece: SubtitlePiece?
        get() = pieces.getOrNull(activePieceIndex)
}

/**
 * Picks the paragraph window for the subtitle box.
 *
 * The rules are the ones the brief sets out, and they are all deterministic:
 *
 *  - start from the active sentence and expand to whole neighbouring sentences of the
 *    same paragraph while the window still fits, preferring forward context when only
 *    one side fits;
 *  - keep the window while the active sentence stays inside it, so a sentence boundary
 *    does not rebuild and re-cross-fade the box;
 *  - recompute on a paragraph change, a seek outside the window, or a change of the
 *    measured width/style (the caller's cache key);
 *  - when a single sentence cannot fit, show a contiguous measured word slice of that
 *    sentence containing the spoken word, and move the slice only at its boundaries.
 *
 * Fit is an injected predicate returning the number of laid-out lines a candidate text
 * occupies at the box's real content width, font scale and style. Nothing here counts
 * characters or guesses at wrapping.
 */
object SubtitleWindowSelector {

    /**
     * @param sentences the whole paragraph's sentences, in reading order
     * @param activeSentenceIndex identity of the sentence being spoken
     * @param activeWordCharStart offset of the spoken word inside the active sentence,
     *   or null when no word timing is usable
     * @param previous the window currently on screen, for hysteresis
     * @param measureLines laid-out line count for a candidate text at the real width
     */
    fun select(
        paragraphIndex: Int,
        sentences: List<SubtitleSentence>,
        activeSentenceIndex: Int,
        maxLines: Int,
        activeWordCharStart: Int? = null,
        previous: SubtitleWindow? = null,
        measureLines: (String) -> Int
    ): SubtitleWindow? {
        val activePos = sentences.indexOfFirst { it.sentenceIndex == activeSentenceIndex }
        if (activePos < 0) return null
        if (maxLines <= 0) return null

        // Hysteresis: the box does not rebuild while the active sentence is still inside
        // the window it already shows. The active sentence itself still moves — only the
        // window around it is kept, and nothing is re-measured.
        if (previous != null &&
            previous.paragraphIndex == paragraphIndex &&
            !previous.oversize &&
            activeSentenceIndex in previous.coveredSentenceIndices
        ) {
            val pos = previous.pieces.indexOfFirst { it.sentenceIndex == activeSentenceIndex }
            if (pos >= 0) {
                return previous.copy(
                    pieces = previous.pieces.mapIndexed { index, piece ->
                        piece.copy(isActive = index == pos)
                    },
                    activePieceIndex = pos,
                    activeSentenceIndex = activeSentenceIndex
                )
            }
        }
        if (previous != null &&
            previous.paragraphIndex == paragraphIndex &&
            previous.oversize &&
            previous.activeSentenceIndex == activeSentenceIndex &&
            sliceHoldsWord(previous, activeWordCharStart)
        ) {
            return previous
        }

        val activeText = sentences[activePos].text
        if (activeText.isEmpty()) return null

        if (measureLines(activeText) > maxLines) {
            return oversizeWindow(
                paragraphIndex = paragraphIndex,
                sentence = sentences[activePos],
                maxLines = maxLines,
                activeWordCharStart = activeWordCharStart,
                measureLines = measureLines
            )
        }

        var lo = activePos
        var hi = activePos
        while (true) {
            var expanded = false
            if (hi + 1 < sentences.size) {
                val candidate = joinText(sentences, lo, hi + 1)
                if (measureLines(candidate) <= maxLines) {
                    hi++
                    expanded = true
                }
            }
            if (!expanded && lo - 1 >= 0) {
                val candidate = joinText(sentences, lo - 1, hi)
                if (measureLines(candidate) <= maxLines) {
                    lo--
                    expanded = true
                }
            }
            if (!expanded) break
        }

        val pieces = (lo..hi).map { pos ->
            SubtitlePiece(
                sentenceIndex = sentences[pos].sentenceIndex,
                text = sentences[pos].text,
                charStart = 0,
                isActive = pos == activePos
            )
        }
        return SubtitleWindow(
            paragraphIndex = paragraphIndex,
            pieces = pieces,
            activePieceIndex = activePos - lo,
            activeSentenceIndex = activeSentenceIndex,
            oversize = false,
            coveredSentenceIndices = pieces.map { it.sentenceIndex }
        )
    }

    /** True when [wordStart] sits inside the slice the oversize window is already showing. */
    fun sliceHoldsWord(window: SubtitleWindow, wordStart: Int?): Boolean {
        val piece = window.activePiece ?: return false
        if (wordStart == null) return true
        return wordStart >= piece.charStart && wordStart < piece.charStart + piece.text.length
    }

    /**
     * A single sentence taller than the box.
     *
     * Its words are split into consecutive slices that each fit, and the slice holding the
     * spoken word is shown. The last words of the sentence are therefore always reachable:
     * the final slice exists even when the sentence never fits whole. Nothing is
     * ellipsised away for good and nothing about playback changes.
     */
    private fun oversizeWindow(
        paragraphIndex: Int,
        sentence: SubtitleSentence,
        maxLines: Int,
        activeWordCharStart: Int?,
        measureLines: (String) -> Int
    ): SubtitleWindow {
        val words = WordSegmentation.words(sentence.text)
        if (words.isEmpty()) {
            return SubtitleWindow(
                paragraphIndex = paragraphIndex,
                pieces = listOf(
                    SubtitlePiece(sentence.sentenceIndex, sentence.text, 0, isActive = true)
                ),
                activePieceIndex = 0,
                activeSentenceIndex = sentence.sentenceIndex,
                oversize = true,
                coveredSentenceIndices = listOf(sentence.sentenceIndex)
            )
        }

        val slices = mutableListOf<IntRange>()
        var first = 0
        while (first < words.size) {
            var last = first
            var fit = first
            while (last < words.size) {
                val from = words[first].start
                // Punctuation and the space after the last word of a slice stay with it,
                // so a comma or a closing quote is never dropped between slices.
                val to = words.getOrNull(last + 1)?.start ?: sentence.text.length
                val candidate = sentence.text.substring(from, to)
                if (measureLines(candidate) <= maxLines) {
                    fit = last
                } else if (last > first) {
                    break
                } else {
                    // One word taller than the box: show it alone rather than nothing.
                    fit = first
                    break
                }
                last++
            }
            slices.add(first..fit)
            first = fit + 1
        }

        val target = activeWordCharStart
        val chosen = if (target == null) {
            slices.first()
        } else {
            slices.lastOrNull { words[it.first].start <= target } ?: slices.first()
        }
        val from = words[chosen.first].start
        val to = words.getOrNull(chosen.last + 1)?.start ?: sentence.text.length
        return SubtitleWindow(
            paragraphIndex = paragraphIndex,
            pieces = listOf(
                SubtitlePiece(
                    sentenceIndex = sentence.sentenceIndex,
                    text = sentence.text.substring(from, to),
                    charStart = from,
                    isActive = true
                )
            ),
            activePieceIndex = 0,
            activeSentenceIndex = sentence.sentenceIndex,
            oversize = true,
            coveredSentenceIndices = listOf(sentence.sentenceIndex)
        )
    }

    /** The candidate window text, joined exactly as the box joins its pieces. */
    fun joinText(sentences: List<SubtitleSentence>, lo: Int, hi: Int): String =
        (lo..hi).joinToString(" ") { sentences[it].text }
}

/**
 * Keeps the last window so the box does not rebuild — and does not re-measure — while the
 * spoken word advances inside it.
 *
 * Deliberately not a Compose `remember` on the word offset: keying the window on every
 * word would run a text measurement fifteen times a second. Here the measurement only
 * runs when the cache key changes or when a slice boundary is crossed.
 */
class SubtitleWindowCache {

    private var key: Any? = null
    private var cached: SubtitleWindow? = null

    fun window(
        key: Any,
        paragraphIndex: Int,
        sentences: List<SubtitleSentence>,
        activeSentenceIndex: Int,
        maxLines: Int,
        activeWordCharStart: Int?,
        measureLines: (String) -> Int
    ): SubtitleWindow? {
        if (key != this.key) {
            this.key = key
            cached = null
        }
        val next = SubtitleWindowSelector.select(
            paragraphIndex = paragraphIndex,
            sentences = sentences,
            activeSentenceIndex = activeSentenceIndex,
            maxLines = maxLines,
            activeWordCharStart = activeWordCharStart,
            previous = cached,
            measureLines = measureLines
        )
        cached = next
        return next
    }
}
