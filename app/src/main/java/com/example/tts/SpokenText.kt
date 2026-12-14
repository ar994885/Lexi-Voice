package com.example.tts

/**
 * One span of the string handed to the speech engine, and the span of the sentence as
 * it is displayed that it came from.
 *
 * A TTS engine reports word positions against the string it was given. That string is
 * not the string on screen: whitespace is collapsed, brackets are stripped, and
 * pronunciation rules substitute whole phrases ("St. John" becomes "Sinjin"). So a
 * spoken offset means nothing on screen until it is mapped back through a list of
 * these segments. The map is produced by the same pass that produces the spoken
 * string, which is the only way the two can never drift apart.
 *
 * Offsets are UTF-16 code units, the same units the reader's DOM ranges use.
 */
data class SpokenSegment(
    val spokenStart: Int,
    val spokenEnd: Int,
    val displayStart: Int,
    val displayEnd: Int,
    val kind: Kind
) {
    enum class Kind {
        /** Same characters in both strings. */
        KEPT,

        /** A run of whitespace, or a stripped bracket, became one space. */
        COLLAPSED,

        /** A pronunciation rule replaced this span. */
        REPLACED
    }
}

/**
 * The string to speak, plus the map back to the displayed sentence.
 *
 * [mapped] is false when the map could not be built consistently. Callers must then
 * fall back to whole-sentence highlighting rather than painting a wrong word.
 */
data class SpokenText(
    val text: String,
    val segments: List<SpokenSegment>,
    val mapped: Boolean = true
) {
    /**
     * Display range for a spoken range, or null when it cannot be resolved.
     *
     * A range that starts inside a substituted word maps to the whole original match,
     * so "Sinjin" paints "St. John" rather than half of it.
     */
    fun displayRange(spokenStart: Int, spokenEnd: Int): IntRange? {
        if (!mapped || segments.isEmpty()) return null
        if (spokenStart < 0 || spokenEnd <= spokenStart) return null
        if (spokenStart >= text.length) return null

        val clampedEnd = spokenEnd.coerceAtMost(text.length)
        val first = segmentAt(spokenStart) ?: return null
        val last = segmentAt(clampedEnd - 1) ?: return null

        val displayStart = when (first.kind) {
            SpokenSegment.Kind.KEPT -> first.displayStart + (spokenStart - first.spokenStart)
            else -> first.displayStart
        }
        val displayEnd = when (last.kind) {
            SpokenSegment.Kind.KEPT -> last.displayStart + (clampedEnd - last.spokenStart)
            else -> last.displayEnd
        }
        if (displayEnd <= displayStart) return null
        return displayStart until displayEnd
    }

    /** Display range covering a whole substituted span, used for word expansion. */
    fun displayEndFor(spokenOffset: Int): Int? = segmentAt(spokenOffset)?.displayEnd

    fun displayStartFor(spokenOffset: Int): Int? {
        val seg = segmentAt(spokenOffset) ?: return null
        return when (seg.kind) {
            SpokenSegment.Kind.KEPT -> seg.displayStart + (spokenOffset - seg.spokenStart)
            else -> seg.displayStart
        }
    }

    private fun segmentAt(spokenOffset: Int): SpokenSegment? {
        var low = 0
        var high = segments.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val seg = segments[mid]
            when {
                spokenOffset < seg.spokenStart -> high = mid - 1
                spokenOffset >= seg.spokenEnd -> low = mid + 1
                else -> return seg
            }
        }
        return null
    }

    companion object {
        /** A spoken string with no mapping at all: used when only the audio matters. */
        fun unmapped(text: String): SpokenText = SpokenText(text, emptyList(), mapped = false)
    }
}

/**
 * Builds the spoken string and its display map in one pass.
 *
 * The spoken string must come out byte-for-byte identical to what the app produced
 * before this existed — pronunciation rules applied in order, then brackets stripped,
 * then whitespace collapsed and trimmed — because live playback and exported audio
 * both consume it. Only the bookkeeping is new.
 */
object SpokenTextBuilder {

    /** Brackets these books use. These engines voice a lone bracket as a stray vowel. */
    private val UNSPOKEN: Set<Char> =
        "[]{}()（）［］【】《》〈〉「」『』｛｝〔〕〖〗〘〙〚〛".toSet()

    private val WHITESPACE = Regex("\\s+")

    /**
     * @param buildMap whether to record the map back to the screen. Export passes false:
     *   it has no screen, and the map costs memory on every chunk of a long book.
     * @param sanitize whether to strip brackets and collapse whitespace. Live playback
     *   does; export does not, and must not start doing so here — every already-exported
     *   file would sound different. Both still go through this one function, so rule
     *   application cannot drift between them.
     */
    fun build(
        display: String,
        rules: List<MappingRule>,
        buildMap: Boolean = true,
        sanitize: Boolean = true
    ): SpokenText {
        if (display.isEmpty()) {
            return SpokenText("", emptyList(), mapped = buildMap)
        }

        // 1. Pronunciation rules, applied in order, exactly like the chained
        //    substitutions the engine used to receive.
        var pieces = mutableListOf<Piece>(Piece(0, display.length, display, SpokenSegment.Kind.KEPT))
        for (rule in rules) {
            pieces = applyRule(pieces, rule)
        }

        // 2. Brackets and whitespace, which is what sanitizeForSpeech did.
        if (sanitize) {
            pieces = sanitize(pieces)
        }

        // 3. Offsets and validation.
        val builder = StringBuilder()
        val segments = ArrayList<SpokenSegment>(pieces.size)
        for (piece in pieces) {
            val start = builder.length
            builder.append(piece.text)
            segments.add(
                SpokenSegment(
                    spokenStart = start,
                    spokenEnd = builder.length,
                    displayStart = piece.displayStart,
                    displayEnd = piece.displayEnd,
                    kind = piece.kind
                )
            )
        }
        val text = builder.toString()
        val consistent = buildMap && isConsistent(text, segments, display.length)
        return SpokenText(text, if (consistent) segments else emptyList(), mapped = consistent)
    }

    private fun isConsistent(text: String, segments: List<SpokenSegment>, displayLength: Int): Boolean {
        if (segments.isEmpty()) return text.isEmpty()
        var cursor = 0
        for (seg in segments) {
            if (seg.spokenStart != cursor) return false
            if (seg.spokenEnd < seg.spokenStart) return false
            if (seg.displayStart < 0 || seg.displayEnd > displayLength) return false
            if (seg.displayEnd < seg.displayStart) return false
            if (seg.kind == SpokenSegment.Kind.KEPT &&
                seg.spokenEnd - seg.spokenStart != seg.displayEnd - seg.displayStart
            ) {
                return false
            }
            cursor = seg.spokenEnd
        }
        return cursor == text.length
    }

    private fun applyRule(pieces: List<Piece>, rule: MappingRule): MutableList<Piece> {
        val text = buildString { pieces.forEach { append(it.text) } }
        if (text.isEmpty()) return pieces.toMutableList()

        val matches = rule.regex.findAll(text).toList()
        if (matches.isEmpty()) return pieces.toMutableList()

        val out = mutableListOf<Piece>()
        var cursor = 0
        for (match in matches) {
            val start = match.range.first
            val end = match.range.last + 1
            if (start > cursor) {
                slice(pieces, cursor, start)?.let { out.addAll(it) }
            }
            val displayRange = displayRangeFor(pieces, start, end)
            out.add(
                Piece(
                    displayStart = displayRange.first,
                    displayEnd = displayRange.second,
                    text = rule.replacement,
                    kind = SpokenSegment.Kind.REPLACED
                )
            )
            cursor = end
        }
        if (cursor < text.length) {
            slice(pieces, cursor, text.length)?.let { out.addAll(it) }
        }
        return out
    }

    /** Pieces covering [from]..[to) of the current spoken text, with display offsets intact. */
    private fun slice(pieces: List<Piece>, from: Int, to: Int): List<Piece>? {
        if (to <= from) return emptyList()
        val out = ArrayList<Piece>(2)
        var cursor = 0
        for (piece in pieces) {
            val pieceStart = cursor
            val pieceEnd = cursor + piece.text.length
            cursor = pieceEnd
            if (pieceEnd <= from || pieceStart >= to) continue
            val localFrom = (from - pieceStart).coerceIn(0, piece.text.length)
            val localTo = (to - pieceStart).coerceIn(0, piece.text.length)
            if (localTo <= localFrom) continue
            val text = piece.text.substring(localFrom, localTo)
            if (piece.kind == SpokenSegment.Kind.KEPT) {
                out.add(
                    Piece(
                        displayStart = piece.displayStart + localFrom,
                        displayEnd = piece.displayStart + localTo,
                        text = text,
                        kind = piece.kind
                    )
                )
            } else {
                // A substituted or collapsed span cannot be split meaningfully; keep the
                // whole original range so the paint stays on the right words.
                out.add(piece)
            }
        }
        return out
    }

    /**
     * Display range covering [from]..[to) of the current spoken text.
     *
     * Inside a KEPT piece the offset carries over one-for-one; a substituted or collapsed
     * piece contributes its whole original range, because it cannot be split.
     */
    private fun displayRangeFor(pieces: List<Piece>, from: Int, to: Int): Pair<Int, Int> {
        var cursor = 0
        var start = -1
        var end = -1
        for (piece in pieces) {
            val pieceStart = cursor
            val pieceEnd = cursor + piece.text.length
            cursor = pieceEnd
            if (pieceEnd <= from || pieceStart >= to) continue
            val localFrom = (from - pieceStart).coerceIn(0, piece.text.length)
            val localTo = (to - pieceStart).coerceIn(0, piece.text.length)
            val pieceRangeStart: Int
            val pieceRangeEnd: Int
            if (piece.kind == SpokenSegment.Kind.KEPT) {
                pieceRangeStart = piece.displayStart + localFrom
                pieceRangeEnd = piece.displayStart + localTo
            } else {
                pieceRangeStart = piece.displayStart
                pieceRangeEnd = piece.displayEnd
            }
            if (start < 0 || pieceRangeStart < start) start = pieceRangeStart
            if (pieceRangeEnd > end) end = pieceRangeEnd
        }
        if (start < 0) return 0 to 0
        return start to end.coerceAtLeast(start)
    }

    private fun sanitize(pieces: List<Piece>): MutableList<Piece> {
        // Per-character display range, so a stripped bracket or a collapsed run keeps
        // the screen range it replaced.
        val charDisplayStart = ArrayList<Int>(128)
        val charDisplayEnd = ArrayList<Int>(128)
        val charKind = ArrayList<SpokenSegment.Kind>(128)
        val chars = StringBuilder()
        for (piece in pieces) {
            for (i in piece.text.indices) {
                chars.append(piece.text[i])
                charKind.add(piece.kind)
                if (piece.kind == SpokenSegment.Kind.KEPT) {
                    charDisplayStart.add(piece.displayStart + i)
                    charDisplayEnd.add(piece.displayStart + i + 1)
                } else {
                    charDisplayStart.add(piece.displayStart)
                    charDisplayEnd.add(piece.displayEnd)
                }
            }
        }

        val out = ArrayList<Piece>()
        var i = 0
        val n = chars.length
        while (i < n) {
            val ch = chars[i]
            if (isAsciiWhitespace(ch) || ch in UNSPOKEN) {
                val runStart = i
                while (i < n && (isAsciiWhitespace(chars[i]) || chars[i] in UNSPOKEN)) i++
                out.add(
                    Piece(
                        displayStart = charDisplayStart[runStart],
                        displayEnd = charDisplayEnd[i - 1],
                        text = " ",
                        kind = SpokenSegment.Kind.COLLAPSED
                    )
                )
            } else {
                out.add(
                    Piece(
                        displayStart = charDisplayStart[i],
                        displayEnd = charDisplayEnd[i],
                        text = ch.toString(),
                        kind = charKind[i]
                    )
                )
                i++
            }
        }

        // Merge adjacent KEPT characters back into runs; one piece per letter is
        // needless work for the painter and the binary search.
        val merged = ArrayList<Piece>(out.size)
        for (piece in out) {
            val last = merged.lastOrNull()
            val sameKeptRun = last != null &&
                last.kind == SpokenSegment.Kind.KEPT &&
                piece.kind == SpokenSegment.Kind.KEPT &&
                last.displayEnd == piece.displayStart
            val sameSubstitution = last != null &&
                last.kind == SpokenSegment.Kind.REPLACED &&
                piece.kind == SpokenSegment.Kind.REPLACED &&
                last.displayStart == piece.displayStart &&
                last.displayEnd == piece.displayEnd
            if (sameKeptRun || sameSubstitution) {
                merged[merged.lastIndex] = last.copy(text = last.text + piece.text, displayEnd = piece.displayEnd)
            } else {
                merged.add(piece)
            }
        }

        // Trim, exactly as sanitizeForSpeech did: trim() drops leading and trailing
        // Unicode whitespace, while the collapse above only folds ASCII whitespace.
        fun isTrimmedSpace(piece: Piece): Boolean =
            piece.kind == SpokenSegment.Kind.COLLAPSED && piece.text == " " ||
                (piece.kind == SpokenSegment.Kind.KEPT && piece.text.length == 1 && piece.text[0].isWhitespace())

        while (merged.isNotEmpty() && isTrimmedSpace(merged.first())) {
            merged.removeAt(0)
        }
        while (merged.isNotEmpty() && isTrimmedSpace(merged.last())) {
            merged.removeAt(merged.lastIndex)
        }
        return merged
    }

    private fun isAsciiWhitespace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\u000B' || ch == '\u000C' || ch == '\r'

    /** The old whitespace regex, kept for the legacy path and for parity tests. */
    fun legacySanitize(text: String): String {
        if (text.isEmpty()) return text
        val builder = StringBuilder(text.length)
        for (ch in text) {
            if (ch in UNSPOKEN) builder.append(' ') else builder.append(ch)
        }
        return builder.toString().replace(WHITESPACE, " ").trim()
    }

    private data class Piece(
        val displayStart: Int,
        val displayEnd: Int,
        val text: String,
        val kind: SpokenSegment.Kind
    )
}

/** A pronunciation rule already compiled into a regex, in application order. */
data class MappingRule(val regex: Regex, val replacement: String)
