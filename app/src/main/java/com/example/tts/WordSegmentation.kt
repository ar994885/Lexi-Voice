package com.example.tts

/**
 * Word boundaries inside a sentence, in the same UTF-16 offsets the reader uses.
 *
 * This is the one segmentation contract in the app. The reader's JavaScript never
 * segments anything itself: it receives explicit offsets, so a paint range cannot land
 * on a different word in Kotlin than in the WebView. The audiobook word timings
 * (WordTiming) use this too, so a sentence lights the same words on screen and in the
 * player.
 *
 * `Intl.Segmenter` was the preferred source on the JS side, but its idea of a word and
 * ICU's do not always agree (Thai, Khmer, CJK runs), and two segmenters that disagree
 * produce karaoke that drifts against the audio. One contract, one answer.
 */
object WordSegmentation {

    /**
     * Letters, numbers and combining marks. Deliberately includes scripts without
     * spaces (CJK, Thai, Khmer) so a whole run becomes one "word" rather than nothing
     * at all, which is what the old word-boundary regex did.
     */
    private val WORD = Regex("[\\p{L}\\p{N}\\p{M}]+")

    data class WordSpan(val start: Int, val end: Int) {
        init {
            require(end >= start) { "word span must not be inverted" }
        }

        val length: Int get() = end - start
    }

    fun words(text: String): List<WordSpan> =
        WORD.findAll(text).map { WordSpan(it.range.first, it.range.last + 1) }.toList()

    /**
     * The word containing [offset], or the nearest word to it.
     *
     * An engine range that lands on punctuation ("—", "'") paints the word it touches
     * instead of nothing, which is what makes ranges over quotes and dashes look sane.
     */
    fun wordAt(words: List<WordSpan>, offset: Int): WordSpan? {
        if (words.isEmpty()) return null
        var low = 0
        var high = words.lastIndex
        var best: WordSpan? = null
        while (low <= high) {
            val mid = (low + high) ushr 1
            val word = words[mid]
            when {
                offset < word.start -> high = mid - 1
                offset >= word.end -> low = mid + 1
                else -> return word
            }
            if (best == null) best = word
        }
        // Not inside any word: return the closest one so a punctuation-only range still
        // paints something sensible.
        return words.minByOrNull { w ->
            when {
                offset < w.start -> w.start - offset
                offset >= w.end -> offset - w.end
                else -> 0
            }
        } ?: best
    }

    /** Every word touched by [start]..[end). */
    fun wordsInRange(words: List<WordSpan>, start: Int, end: Int): List<WordSpan> {
        if (words.isEmpty()) return emptyList()
        val from = start.coerceAtLeast(0)
        val to = end.coerceAtLeast(from + 1)
        return words.filter { it.end > from && it.start < to }
    }
}
