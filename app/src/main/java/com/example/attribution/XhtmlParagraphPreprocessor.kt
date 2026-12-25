package com.example.attribution

import com.example.epub.ReaderSentence
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/**
 * XXE-disabled XHTML DOM pre-processor that segments chapter markup into clean
 * ordered [ParagraphNode] blocks with explicit scene-break boundaries so
 * dialogue attribution state resets cleanly across scenes.
 */
object XhtmlParagraphPreprocessor {

    private val IGNORED_TAGS = setOf("head", "nav", "script", "style", "noscript", "svg", "title")
    private val BLOCK_TAGS = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6",
        "blockquote", "li", "pre", "dt", "dd", "article", "header", "footer"
    )
    private val CONTAINER_TAGS = setOf("html", "body", "div", "section", "main", "aside")
    private val INLINE_TAGS = setOf(
        "em", "i", "strong", "b", "span", "a", "u", "s", "small", "sub", "sup", "cite", "q", "mark", "ruby", "rb", "rt", "rp"
    )
    private val SCENE_BREAK_TEXT_REGEX = Regex(
        """^(\*\s*){3,}$|^(-\s*){3,}$|^(—\s*){2,}$|^(~\s*){3,}$|^(\#\s*){1,}$|^(✦|✧|❖|❧|•|\*|-|—|=){3,}$"""
    )
    private val HTML_ENTITIES = mapOf(
        "&nbsp;" to " ",
        "&#160;" to " ",
        "&amp;" to "&",
        "&lt;" to "<",
        "&gt;" to ">",
        "&quot;" to "\"",
        "&apos;" to "'",
        "&#39;" to "'",
        "&ldquo;" to "\u201C",
        "&rdquo;" to "\u201D",
        "&lsquo;" to "\u2018",
        "&rsquo;" to "\u2019",
        "&mdash;" to "\u2014",
        "&ndash;" to "\u2013",
        "&hellip;" to "..."
    )

    data class AlignedSentenceSpan(
        val sentence: ReaderSentence,
        val startOffset: Int,
        val endOffset: Int
    )

    data class AlignedParagraphSet(
        val paragraphs: List<ParagraphNode>,
        val sentenceSpansByParagraph: Map<Int, List<AlignedSentenceSpan>>
    )

    fun parseXhtml(rawXhtml: String): List<ParagraphNode> {
        if (rawXhtml.isBlank()) return emptyList()
        val xmlNodes = runCatching { parseStrictlySafeXml(rawXhtml) }.getOrNull()
        if (!xmlNodes.isNullOrEmpty()) return xmlNodes
        return parseHtmlFallback(rawXhtml)
    }

    /**
     * Builds ordered [ParagraphNode] blocks directly from the reader's [sentences], preserving
     * each sentence's real [ReaderSentence.paragraphIndex] and exact `[startOffset, endOffset)`
     * spans (honoring [ReaderSentence.startInParagraph] / [ReaderSentence.endInParagraph] when
     * consistent after zero-width normalization), while injecting synthetic scene-break nodes
     * (`index = -1, isSceneBreak = true`) wherever [rawXhtml] has `<hr/>`, blank separators,
     * or separator lines between paragraphs.
     */
    fun fromReaderSentencesWithSceneBreaks(
        sentences: List<ReaderSentence>,
        rawXhtml: String?
    ): AlignedParagraphSet {
        if (sentences.isEmpty()) return AlignedParagraphSet(emptyList(), emptyMap())

        val grouped = sentences.groupBy { it.paragraphIndex }.toSortedMap()
        val sceneBreakBeforeParagraphs = if (!rawXhtml.isNullOrBlank()) {
            detectSceneBreakParagraphs(rawXhtml, grouped)
        } else {
            emptySet()
        }

        val paragraphs = mutableListOf<ParagraphNode>()
        val spansByPara = linkedMapOf<Int, List<AlignedSentenceSpan>>()

        for ((realParaIndex, rawParaSentences) in grouped) {
            val ordered = rawParaSentences.sortedBy { it.globalIndex }
            val sb = StringBuilder()
            val spans = mutableListOf<AlignedSentenceSpan>()
            var lastEnd = 0
            for ((idx, sentence) in ordered.withIndex()) {
                val clean = NameLexicon.foldForNames(ChapterScriptSupport.stripZeroWidthChars(sentence.text))
                val targetStart = ChapterScriptSupport.stripZeroWidthChars(sentence.text).let {
                    if (idx == 0 && sentence.startInParagraph == 0) 0
                    else if (sentence.startInParagraph >= lastEnd && sentence.startInParagraph - lastEnd <= 4) {
                        sentence.startInParagraph
                    } else {
                        if (sb.isNotEmpty()) lastEnd + 1 else 0
                    }
                }
                while (sb.length < targetStart) sb.append(' ')
                val startOffset = sb.length
                sb.append(clean)
                val endOffset = sb.length
                spans.add(AlignedSentenceSpan(sentence = sentence, startOffset = startOffset, endOffset = endOffset))
                lastEnd = endOffset
            }

            val joined = sb.toString()
            if (joined.isBlank()) {
                if (paragraphs.lastOrNull()?.isSceneBreak == false) {
                    paragraphs.add(ParagraphNode(index = -1, rawText = "", isSceneBreak = true))
                }
                continue
            }

            if (realParaIndex in sceneBreakBeforeParagraphs && paragraphs.lastOrNull()?.isSceneBreak == false) {
                paragraphs.add(ParagraphNode(index = -1, rawText = "", isSceneBreak = true))
            }

            if (isSceneBreakText(joined)) {
                if (paragraphs.lastOrNull()?.isSceneBreak == false) {
                    paragraphs.add(ParagraphNode(index = -1, rawText = "", isSceneBreak = true))
                }
            } else {
                paragraphs.add(ParagraphNode(index = realParaIndex, rawText = joined, isSceneBreak = false))
                spansByPara[realParaIndex] = spans
            }
        }
        return AlignedParagraphSet(paragraphs, spansByPara)
    }

    private fun detectSceneBreakParagraphs(
        rawXhtml: String,
        grouped: Map<Int, List<ReaderSentence>>
    ): Set<Int> {
        val xhtmlNodes = parseXhtml(rawXhtml)
        if (xhtmlNodes.none { it.isSceneBreak }) return emptySet()

        val breakBefore = mutableSetOf<Int>()
        val paraEntries = grouped.entries.toList()
        var pCursor = 0
        var pendingBreak = false

        fun normForMatch(s: String): String =
            NameLexicon.foldForNames(ChapterScriptSupport.stripZeroWidthChars(s))
                .replace('\u00A0', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
                .lowercase(Locale.ROOT)

        for (node in xhtmlNodes) {
            if (node.isSceneBreak) {
                pendingBreak = true
                continue
            }
            val nodeKey = normForMatch(node.rawText)
            if (nodeKey.isEmpty()) continue
            var foundIdx = -1
            val searchLimit = minOf(paraEntries.size, pCursor + 6)
            for (k in pCursor until searchLimit) {
                val paraKey = normForMatch(paraEntries[k].value.joinToString(" ") { it.text })
                if (paraKey.isEmpty()) continue
                if (paraKey == nodeKey ||
                    (nodeKey.length >= 12 && paraKey.contains(nodeKey.take(12))) ||
                    (paraKey.length >= 12 && nodeKey.contains(paraKey.take(12)))
                ) {
                    foundIdx = k
                    break
                }
            }
            if (foundIdx >= 0) {
                if (pendingBreak) {
                    breakBefore.add(paraEntries[foundIdx].key)
                    pendingBreak = false
                }
                pCursor = foundIdx + 1
            }
        }
        return breakBefore
    }

    fun fromSentences(sentences: List<ReaderSentence>): List<ParagraphNode> {
        if (sentences.isEmpty()) return emptyList()
        val grouped = sentences.groupBy { it.paragraphIndex }.toSortedMap()
        val nodes = mutableListOf<ParagraphNode>()
        for ((paraIndex, paraSentences) in grouped) {
            val joined = cleanWhitespace(paraSentences.joinToString(" ") { it.text })
            if (joined.isEmpty()) continue
            val isBreak = isSceneBreakText(joined)
            nodes.add(
                ParagraphNode(
                    index = if (isBreak) -1 else paraIndex,
                    rawText = if (isBreak) "" else joined,
                    isSceneBreak = isBreak
                )
            )
        }
        return nodes
    }

    fun isSceneBreakText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return SCENE_BREAK_TEXT_REGEX.matches(trimmed)
    }

    private fun parseStrictlySafeXml(rawXml: String): List<ParagraphNode> {
        val sanitized = normalizeNamedHtmlEntitiesForXml(rawXml)
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            isXIncludeAware = false
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val builder = factory.newDocumentBuilder()
        // Suppress default stderr XML parser noise on malformed EPUB HTML
        builder.setErrorHandler(null)
        // Strip DOCTYPE declaration if present so disallow-doctype-decl never rejects valid XHTML1.1
        val withoutDoctype = sanitized.replace(Regex("""<!DOCTYPE[^>]*>""", RegexOption.IGNORE_CASE), "")
        val doc: Document = builder.parse(InputSource(StringReader(withoutDoctype)))
        val root = doc.documentElement ?: return emptyList()

        val result = mutableListOf<ParagraphNode>()
        var consecutiveEmpty = 0

        fun emitParagraph(raw: String) {
            val cleaned = cleanWhitespace(raw)
            if (cleaned.isEmpty()) {
                consecutiveEmpty++
                if (consecutiveEmpty == 2 && result.lastOrNull()?.isSceneBreak == false) {
                    result.add(ParagraphNode(index = result.size, rawText = "", isSceneBreak = true))
                }
                return
            }
            consecutiveEmpty = 0
            if (isSceneBreakText(cleaned)) {
                if (result.lastOrNull()?.isSceneBreak == false) {
                    result.add(ParagraphNode(index = result.size, rawText = "", isSceneBreak = true))
                }
            } else {
                result.add(ParagraphNode(index = result.size, rawText = cleaned, isSceneBreak = false))
            }
        }

        fun emitSceneBreak() {
            consecutiveEmpty = 0
            if (result.lastOrNull()?.isSceneBreak == false) {
                result.add(ParagraphNode(index = result.size, rawText = "", isSceneBreak = true))
            }
        }

        fun collectInlineText(node: Node, out: StringBuilder) {
            when (node.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    out.append(node.nodeValue.orEmpty())
                }
                Node.ELEMENT_NODE -> {
                    val el = node as Element
                    val tag = el.tagName.lowercase(Locale.ROOT)
                    if (tag in IGNORED_TAGS) return
                    if (tag == "br") {
                        out.append(' ')
                        return
                    }
                    val kids = el.childNodes
                    for (i in 0 until kids.length) {
                        collectInlineText(kids.item(i), out)
                    }
                }
            }
        }

        fun walk(node: Node) {
            if (node.nodeType != Node.ELEMENT_NODE) return
            val el = node as Element
            val tag = el.tagName.lowercase(Locale.ROOT)
            if (tag in IGNORED_TAGS) return
            if (tag == "hr") {
                emitSceneBreak()
                return
            }
            if (tag in BLOCK_TAGS) {
                val sb = StringBuilder()
                collectInlineText(el, sb)
                emitParagraph(sb.toString())
                return
            }
            if (tag in CONTAINER_TAGS || tag !in INLINE_TAGS) {
                val inlineBuf = StringBuilder()
                val kids = el.childNodes
                for (i in 0 until kids.length) {
                    val child = kids.item(i)
                    when (child.nodeType) {
                        Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                            inlineBuf.append(child.nodeValue.orEmpty())
                        }
                        Node.ELEMENT_NODE -> {
                            val childEl = child as Element
                            val childTag = childEl.tagName.lowercase(Locale.ROOT)
                            if (childTag in INLINE_TAGS || childTag == "br") {
                                collectInlineText(childEl, inlineBuf)
                            } else {
                                if (inlineBuf.isNotEmpty()) {
                                    emitParagraph(inlineBuf.toString())
                                    inlineBuf.setLength(0)
                                }
                                walk(childEl)
                            }
                        }
                    }
                }
                if (inlineBuf.isNotEmpty()) {
                    emitParagraph(inlineBuf.toString())
                }
            }
        }

        walk(root)
        return result
    }

    private fun parseHtmlFallback(rawHtml: String): List<ParagraphNode> {
        var cleaned = rawHtml
            .replace(Regex("""<(head|nav|script|style|noscript|svg)\b[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n")
            .replace(Regex("""<hr\b[^>]*/?>""", RegexOption.IGNORE_CASE), "\n<SCENE_BREAK/>\n")
            .replace(Regex("""</?(p|div|h[1-6]|blockquote|li|section|article|tr)\b[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<[^>]+>"""), "")
        cleaned = decodeEntities(cleaned)

        val lines = cleaned.split('\n')
        val out = mutableListOf<ParagraphNode>()
        var blankRun = 0
        for (line in lines) {
            val trimmed = cleanWhitespace(line)
            if (trimmed == "<SCENE_BREAK/>" || isSceneBreakText(trimmed)) {
                blankRun = 0
                if (out.lastOrNull()?.isSceneBreak == false) {
                    out.add(ParagraphNode(index = out.size, rawText = "", isSceneBreak = true))
                }
                continue
            }
            if (trimmed.isEmpty()) {
                blankRun++
                if (blankRun >= 2 && out.lastOrNull()?.isSceneBreak == false) {
                    out.add(ParagraphNode(index = out.size, rawText = "", isSceneBreak = true))
                }
                continue
            }
            blankRun = 0
            out.add(ParagraphNode(index = out.size, rawText = trimmed, isSceneBreak = false))
        }
        return out
    }

    private fun normalizeNamedHtmlEntitiesForXml(raw: String): String {
        var s = raw
        HTML_ENTITIES.forEach { (entity, replacement) ->
            if (entity != "&amp;" && entity != "&lt;" && entity != "&gt;" && entity != "&quot;" && entity != "&apos;") {
                s = s.replace(entity, replacement, ignoreCase = true)
            }
        }
        return s
    }

    private fun decodeEntities(raw: String): String {
        var s = raw
        HTML_ENTITIES.forEach { (entity, replacement) ->
            s = s.replace(entity, replacement, ignoreCase = true)
        }
        s = Regex("""&#(\d+);""").replace(s) { m ->
            val code = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            code.toChar().toString()
        }
        s = Regex("""&#x([0-9a-fA-F]+);""").replace(s) { m ->
            val code = m.groupValues[1].toIntOrNull(16) ?: return@replace m.value
            code.toChar().toString()
        }
        return s
    }

    /**
     * Collapses whitespace and folds the characters that split one name into two.
     *
     * This is the single funnel every paragraph passes through, whichever parser produced it, so
     * it is the one place where the book's text can be normalised before any name is read:
     * zero-width characters, the non-breaking hyphen and Cyrillic or Greek lookalikes all make
     * one character look like two, each with its own voice and half its lines. See
     * [NameLexicon.foldForNames] for what is folded and why en and em dashes are not.
     */
    private fun cleanWhitespace(text: String): String {
        return NameLexicon.foldForNames(text.replace('\u00A0', ' '))
            .replace(Regex("[\\t\\r\\n ]+"), " ")
            .trim()
    }
}
