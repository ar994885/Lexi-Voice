package com.example.epub

import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * Some publishers add a hair space inside the raised first letter of a word
 * (e.g. <span class="initial">T&#x200A;</span>he). It is a visual gap, not
 * a spoken word boundary. Do not strip other Unicode or ordinary spaces.
 */
internal object DecorativeInitialSpacing {
    const val HAIR_SPACE = '\u200A'
    const val SPEECH_GAP = "data-lexi-speech-initial-gap"

    fun nodes(root: Element): Set<TextNode> = buildSet {
        for (initial in root.select("p > span.initial")) {
            val previous = initial.previousSibling()
            // Only a paragraph-leading initial, and only a single letter +
            // hair space. An article or one-letter word followed by real
            // whitespace is NOT a split word.
            if (previous != null && (previous !is TextNode ||
                    previous.wholeText.any { !it.isWhitespace() && it !in "\"‘“'«‹「『（([" } ||
                    previous.previousSibling() != null)) continue
            val text = initial.childNodes().singleOrNull() as? TextNode ?: continue
            val raw = text.wholeText
            if (raw.length < 2 || raw.last() != HAIR_SPACE) continue
            val letter = raw.dropLast(1)
            if (letter.codePointCount(0, letter.length) != 1 ||
                !Character.isLetter(letter.codePointAt(0))) continue
            val following = initial.nextSibling() as? TextNode ?: continue
            val continuation = following.wholeText
            if (continuation.isEmpty() || !Character.isLetter(continuation.codePointAt(0))) continue
            add(text)
        }
    }

    /** Use on a detached copy only. The publisher DOM and saved edit coordinates
     * are kept unchanged for rendering/selection. */
    fun stripFromPrivateParsedCopy(root: Element) {
        for (node in nodes(root)) node.text(node.wholeText.dropLast(1))
    }

    fun stripInCopy(root: Element): Element = root.clone().also(::stripFromPrivateParsedCopy)

    fun cleanChunk(chunk: String, chunkStart: Int, gapOffsets: List<Int>): String {
        if (gapOffsets.isEmpty()) return chunk
        val local = gapOffsets.filter { it >= chunkStart && it < chunkStart + chunk.length }
        if (local.isEmpty()) return chunk
        return buildString(chunk.length) {
            for (i in chunk.indices) {
                if (chunk[i] != HAIR_SPACE || chunkStart + i !in local) append(chunk[i])
            }
        }
    }
}
