package com.example.audiobook

/**
 * One displayed block of a Synced Read-Along paragraph.
 *
 * [charStart]..[charEnd] are offsets into the paragraph's own text, so a block is a view
 * of the paragraph and never a replacement for it: the paragraph keeps its identity, its
 * sentences, its selection target and its audio timings. Blocks exist only because a
 * paragraph taller than the screen is unreadable in a scrolling list.
 */
data class ReadAlongBlock(
    val paragraphIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val text: String
) {
    /** True when [offset] falls inside this block's range. */
    fun contains(offset: Int): Boolean = offset >= charStart && offset < charEnd
}

/**
 * What the Read-Along needs in order to light the spoken word: the timed sentence, mapped
 * onto the paragraph it was parsed from.
 *
 * [sentenceText] is the parser's sentence text and [sentenceStartInParagraph] its offset in
 * the paragraph, which is what turns a word timing (relative to the sentence) into a range
 * in the paragraph the list draws. Both are validated again before anything is painted.
 */
data class ReadAlongGlowSource(
    val paragraphIndex: Int,
    val sentenceStartInParagraph: Int,
    val sentenceText: String,
    val timings: List<WordTiming>
)

/**
 * Splits a Read-Along paragraph into display blocks of at most [MAX_BLOCK_LINES] rendered
 * lines.
 *
 * Why: the list draws whole paragraphs, and a long one is taller than the screen, so the
 * paragraph being read cannot be seen whole. Splitting it into blocks of about a screenful
 * keeps the spoken text visible without changing the paragraph itself.
 *
 * The fit is measured with the caller's real renderer (same width, text style and font
 * scale) through [measureLines]; nothing here counts characters or guesses at wrapping.
 * Breaks are chosen in this order, each one at or before the last position that fits:
 *
 *  1. a sentence ending, with a closing quote, bracket or brace that follows it kept with
 *     that sentence — `.[1]`, `.[2]`, `,"[3]` all stay together;
 *  2. a clause break (`,` `;` `:`) or the end of a parenthetical or bracketed phrase;
 *  3. the last word boundary;
 *  4. only if the text has no whitespace at all, a hard cut.
 *
 * Decimal points (`3.14`), abbreviations (`Mr.`, `e.g.`, `Fig.`) and initials (`J.`) are
 * not treated as sentence endings, so a split never lands inside a number or a title.
 *
 * Text is never dropped, duplicated or ellipsised: the blocks partition the paragraph
 * exactly, and `blocks.joinToString("") { it.text } == text`.
 */
object ReadAlongBlockSplitter {

    /** The most rendered lines one block may occupy. */
    const val MAX_BLOCK_LINES = 10

    /**
     * @param measureLines rendered line count for a candidate text at the real width,
     *   style and font scale — the same measurement the renderer produces
     */
    fun split(
        paragraphIndex: Int,
        text: String,
        maxLines: Int = MAX_BLOCK_LINES,
        measureLines: (String) -> Int
    ): List<ReadAlongBlock> {
        if (text.isEmpty()) return emptyList()
        val whole = ReadAlongBlock(paragraphIndex, 0, text.length, text)
        if (maxLines <= 0 || measureLines(text) <= maxLines) return listOf(whole)

        val blocks = ArrayList<ReadAlongBlock>()
        var start = 0
        while (start < text.length) {
            if (measureLines(text.substring(start)) <= maxLines) {
                blocks.add(ReadAlongBlock(paragraphIndex, start, text.length, text.substring(start)))
                break
            }
            val hardEnd = largestFittingEnd(text, start, maxLines, measureLines)
            var cut = if (hardEnd > start) chooseBreak(text, start, hardEnd) else start
            // The chosen break must still fit: absorbing a closing bracket and the spaces
            // after it can add a line at the very edge of the block.
            if (cut <= start || measureLines(text.substring(start, cut)) > maxLines) {
                cut = lastWordBoundary(text, start, if (hardEnd > start) hardEnd else start + 1)
            }
            if (cut <= start) cut = if (hardEnd > start) hardEnd else start + 1
            if (cut >= text.length) {
                blocks.add(ReadAlongBlock(paragraphIndex, start, text.length, text.substring(start)))
                break
            }
            blocks.add(ReadAlongBlock(paragraphIndex, start, cut, text.substring(start, cut)))
            start = cut
        }
        return blocks
    }

    /**
     * The largest end offset whose block still fits. Wrapped line count grows with the
     * text, so a binary search is exact here and costs a handful of measurements instead
     * of one per character.
     */
    private fun largestFittingEnd(
        text: String,
        start: Int,
        maxLines: Int,
        measureLines: (String) -> Int
    ): Int {
        var low = start + 1
        var high = text.length
        var best = start
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (measureLines(text.substring(start, mid)) <= maxLines) {
                best = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return best
    }

    private fun chooseBreak(text: String, start: Int, hardEnd: Int): Int {
        // 1. A sentence ending, nearest the boundary.
        for (i in hardEnd - 1 downTo start + 1) {
            val c = text[i]
            if ((c == '!' || c == '?' || c == '\u2026') ||
                (c == '.' && isSentencePeriod(text, i))
            ) {
                return skipSpaces(text, closingEnd(text, i + 1))
            }
        }
        // 2. A clause break, or the end of a parenthetical or bracketed phrase.
        for (i in hardEnd - 1 downTo start + 1) {
            val c = text[i]
            if (c == ',' || c == ';' || c == ':' || c == ')' || c == ']' || c == '}') {
                return skipSpaces(text, closingEnd(text, i + 1))
            }
        }
        // 3. The last word boundary.
        return lastWordBoundary(text, start, hardEnd)
    }

    /** Past any closing quote, bracket or brace that belongs to the sentence just ended. */
    private fun closingEnd(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] in CLOSERS) i++
        return i
    }

    private fun skipSpaces(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] == ' ') i++
        return i
    }

    /** Just past the last space at or before [hardEnd], so a word is never cut in half. */
    private fun lastWordBoundary(text: String, start: Int, hardEnd: Int): Int {
        var i = hardEnd.coerceAtMost(text.length)
        while (i > start && !text[i - 1].isWhitespace()) i--
        return if (i > start) i else start
    }

    /**
     * A `.` ends a sentence unless it sits inside a number, after an abbreviation, after a
     * single initial, or is followed by a lowercase letter or a digit.
     */
    private fun isSentencePeriod(text: String, index: Int): Boolean {
        if (index > 0 && index + 1 < text.length &&
            text[index - 1].isDigit() && text[index + 1].isDigit()
        ) {
            return false
        }
        var wordStart = index
        while (wordStart > 0 && (text[wordStart - 1].isLetterOrDigit())) wordStart--
        val word = text.substring(wordStart, index).lowercase()
        if (word.length == 1) return false // "J. R. R." — an initial, not an ending
        if (word in ABBREVIATIONS) return false
        var next = index + 1
        while (next < text.length && text[next] == ' ') next++
        if (next < text.length && (text[next].isLowerCase() || text[next].isDigit())) return false
        return true
    }

    private val CLOSERS = charArrayOf('"', '\'', ')', ']', '}', '\u2019', '\u201D', '\u00BB')

    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "eg", "ie",
        "no", "fig", "figs", "approx", "inc", "ltd", "co", "corp", "vol", "vols", "ch",
        "pp", "cf", "al", "ed", "eds", "rev", "gen", "col", "capt", "lt", "sgt", "mt",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
        "am", "pm", "dept", "est", "min", "max", "sec", "hr", "vs"
    )
}

/**
 * Turns the spoken word into a character range inside the paragraph the Read-Along draws.
 *
 * The chain is: sync segment → reconciled parser sentence ([sentenceStartInParagraph] and
 * [sentenceText]) → word timing inside that sentence → offset inside the paragraph. Every
 * hop is checked against the text actually on screen, and anything that does not line up
 * returns null, which leaves the paragraph highlight intact and paints no word. A wrong
 * word is worse than no word.
 *
 * Deliberately no "find the first occurrence of this word" and no raw-index fallback: both
 * pick the wrong place in a paragraph that repeats a word, and both would light a word the
 * narrator has not reached.
 */
object ReadAlongWordMapper {

    /**
     * The range of the word being spoken at [clockMs], as offsets into [paragraphText],
     * or null when the mapping cannot be trusted.
     */
    fun wordRange(
        paragraphText: String,
        sentenceStartInParagraph: Int,
        sentenceText: String,
        timings: List<WordTiming>,
        clockMs: Long
    ): IntRange? {
        if (sentenceText.isEmpty() || timings.isEmpty()) return null
        if (sentenceStartInParagraph < 0) return null
        val sentenceEnd = sentenceStartInParagraph + sentenceText.length
        if (sentenceEnd > paragraphText.length) return null
        // The sentence must be exactly where the parser said it is.
        if (paragraphText.substring(sentenceStartInParagraph, sentenceEnd) != sentenceText) return null

        val timing = WordTimingEstimator.wordAt(timings, clockMs) ?: return null
        if (timing.charStart < 0 || timing.charEnd > sentenceText.length) return null
        if (timing.charEnd <= timing.charStart) return null

        val start = sentenceStartInParagraph + timing.charStart
        val stop = sentenceStartInParagraph + timing.charEnd
        if (stop > paragraphText.length) return null
        // And the characters at that offset must be the word the timing names.
        if (paragraphText.substring(start, stop) != sentenceText.substring(timing.charStart, timing.charEnd)) {
            return null
        }
        return start until stop
    }
}
