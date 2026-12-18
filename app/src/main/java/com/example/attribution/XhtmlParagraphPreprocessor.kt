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

    fun parseXhtml(rawXhtml: String): List<ParagraphNode> {
        if (rawXhtml.isBlank()) return emptyList()
        val xmlNodes = runCatching { parseStrictlySafeXml(rawXhtml) }.getOrNull()
        if (!xmlNodes.isNullOrEmpty()) return xmlNodes
        return parseHtmlFallback(rawXhtml)
    }

    fun fromSentences(sentences: List<ReaderSentence>): List<ParagraphNode> {
        if (sentences.isEmpty()) return emptyList()
        val grouped = sentences.groupBy { it.paragraphIndex }.toSortedMap()
        val nodes = mutableListOf<ParagraphNode>()
        var idx = 0
        for ((_, paraSentences) in grouped) {
            val joined = cleanWhitespace(paraSentences.joinToString(" ") { it.text })
            if (joined.isEmpty()) continue
            val isBreak = isSceneBreakText(joined)
            nodes.add(ParagraphNode(index = idx++, rawText = if (isBreak) "" else joined, isSceneBreak = isBreak))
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
