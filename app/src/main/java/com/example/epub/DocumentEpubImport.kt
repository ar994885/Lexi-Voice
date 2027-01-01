package com.example.epub

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Manual non-EPUB imports are converted to an independent, app-owned EPUB.
 * The input URI is never altered or deleted. Device-wide scans remain EPUB-only.
 */
internal object DocumentEpubImport {
    private const val MAX_SOURCE = 32 * 1024 * 1024
    private const val MAX_TEXT = 32 * 1024 * 1024
    private const val MAX_CHAPTERS = 10_000
    private const val MAX_EPUB_TEXT_CHARS = 48 * 1024 * 1024
    enum class Format { EPUB, TXT, FB2, MOBI }
    data class Chapter(val title: String, val body: String)
    data class Book(val title: String, val author: String, val chapters: List<Chapter>)

    fun format(name: String, mime: String?): Format {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            ext == "epub" -> Format.EPUB
            ext == "txt" -> Format.TXT
            ext == "fb2" -> Format.FB2
            ext == "mobi" -> Format.MOBI
            mime == "text/plain" -> Format.TXT
            mime == "application/x-fictionbook+xml" || mime == "application/fb2+xml" || mime == "application/x-fictionbook" -> Format.FB2
            mime == "application/x-mobipocket-ebook" || mime == "application/vnd.amazon.mobi8-ebook" -> Format.MOBI
            else -> Format.EPUB // preserve existing validation of generic/opaque EPUBs
        }
    }

    fun prepare(context: Context, uri: Uri, mimeHint: String? = null): Uri {
        val resolver = context.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "Imported"
        val type = format(name, mimeHint ?: runCatching { resolver.getType(uri) }.getOrNull())
        if (type == Format.EPUB) return uri
        val bytes = resolver.openInputStream(uri)?.use(::boundedRead) ?: throw IOException("File is unavailable")
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        val directory = File(context.filesDir, "converted_books")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create converted-book storage")
        val target = File(directory, "${type.name.lowercase()}-$digest.epub")
        // A previous, complete copy can be reused only if it remains readable.
        val validExisting = target.isFile &&
            EpubParser.indexEpubForLibrary(context, target.absolutePath, true, target.name) is EpubParser.EpubIndexResult.Valid
        if (!validExisting) {
            val book = decode(type, name, bytes)
            val temporary = File.createTempFile("convert-", ".tmp", directory)
            try {
                temporary.outputStream().buffered().use { writeEpub(book, "urn:sha256:$digest", it) }
                val indexed = EpubParser.indexEpubForLibrary(context, temporary.absolutePath, true, "${book.title}.epub")
                if (indexed !is EpubParser.EpubIndexResult.Valid) throw IOException("Converted EPUB did not pass validation")
                // Same-directory atomic renewal; never modify the external source document.
                if (!temporary.renameTo(target)) throw IOException("Could not save converted EPUB")
            } finally {
                temporary.delete()
            }
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
    }

    private fun boundedRead(input: InputStream): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val block = ByteArray(8192)
        while (true) {
            val n = input.read(block)
            if (n < 0) break
            if (output.size() > MAX_SOURCE - n) throw IOException("Document exceeds the 32 MiB import limit")
            output.write(block, 0, n)
        }
        return output.toByteArray()
    }

    internal fun decode(type: Format, fileName: String, bytes: ByteArray): Book {
        require(bytes.isNotEmpty() && bytes.size <= MAX_SOURCE) { "Document is empty or exceeds 32 MiB" }
        val fallback = fileName.substringBeforeLast('.').ifBlank { "Imported book" }
        return when (type) {
            Format.TXT -> plainText(fallback, decodeText(bytes))
            Format.FB2 -> fb2(fallback, decodeText(bytes))
            Format.MOBI -> mobi(fallback, bytes)
            Format.EPUB -> error("Existing EPUBs do not need conversion")
        }.also {
            require(it.chapters.size in 1..MAX_CHAPTERS) { "No readable chapters or too many chapters" }
            require(it.chapters.sumOf { item -> item.body.length.toLong() } <= MAX_EPUB_TEXT_CHARS) {
                "Converted document exceeds the text output limit"
            }
        }
    }

    private fun decodeText(bytes: ByteArray): String {
        val (encoding, start) = when {
            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> Charsets.UTF_16LE to 2
            bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> Charsets.UTF_16BE to 2
            bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte() -> Charsets.UTF_8 to 3
            else -> Charsets.UTF_8 to 0
        }
        val text = try {
            encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw IOException("Unsupported text encoding; use UTF-8 or UTF-16 with a byte-order mark", e)
        }
        require(!text.contains('\u0000')) { "Not a supported text document" }
        return text
    }

    private fun xml(text: String): String = buildString {
        for (c in text) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> if (c >= ' ' || c == '\n' || c == '\r' || c == '\t') append(c)
        }
    }

    // Only safe structural/inline elements; no active HTML, stylesheet, href or image fetch.
    // Never use supplied markup verbatim. Unknown wrappers retain their readable descendants.
    private fun safeMarkup(node: Node, depth: Int = 0): String {
        require(depth < 128) { "Document markup nesting exceeds limit" }
        if (node is TextNode) return xml(node.wholeText)
        if (node !is Element) return ""
        val tag = node.tagName().substringAfter(':').lowercase()
        if (tag in setOf("script", "style", "binary", "head", "iframe", "object", "svg")) return ""
        if (tag in setOf("image", "img")) return xml(node.attr("alt"))
        if (tag == "br" || tag == "empty-line") return "<br/>"
        val name = when (tag) {
            "emphasis" -> "em"
            "strikethrough" -> "s"
            "subtitle" -> "h2"
            "v" -> "p"
            "cite" -> "blockquote"
            in setOf("p","div","h1","h2","h3","h4","h5","h6","blockquote","ul","ol","li",
                "em","i","b","strong","s","u","sup","sub","pre","code","table","thead","tbody","tr","th","td") -> tag
            else -> null
        }
        val body = node.childNodes().joinToString("") { safeMarkup(it, depth+1) }
        return if (name == null) body else "<$name>$body</$name>"
    }

    private fun plainText(title: String, text: String): Book {
        val chapters = mutableListOf<Chapter>()
        val body = StringBuilder()
        var chapterTitle = title
        fun flush() {
            if (body.isNotBlank()) {
                require(chapters.size < MAX_CHAPTERS) { "Too many chapters" }
                chapters += Chapter(chapterTitle, body.toString())
                body.setLength(0)
            }
        }
        val heading = Regex("(?i)^\\s*(chapter|volume|part|book)\\s+(?:[0-9]+|[ivxlcdm]+)\\b.*$")
        text.lineSequence().forEach { line ->
            if (heading.matches(line) && line.length < 240) {
                flush()
                chapterTitle = line.trim()
                body.append("<h1>").append(xml(chapterTitle)).append("</h1>")
            } else if (line.isNotBlank()) {
                body.append("<p>").append(xml(line)).append("</p>")
            }
            // Bound WebView-sized chapter payloads for large TXT novels without headings.
            if (body.length > 200_000) { flush(); chapterTitle = "Part ${chapters.size + 1}" }
        }
        flush()
        return Book(title, "Unknown", chapters)
    }

    // No XML entity resolution / network loading in Jsoup XML parser. Refuse DTDs anyway.
    private fun fb2(fallback: String, text: String): Book {
        require(!Regex("(?i)<!DOCTYPE|<!ENTITY").containsMatchIn(text)) { "FB2 DTDs/entities are unsupported" }
        val doc = Jsoup.parse(text, "", Parser.xmlParser())
        val root = doc.children().firstOrNull { it.tagName().substringAfter(':').equals("FictionBook", true) }
            ?: throw IOException("Not a FictionBook document")
        val titleInfo = root.getElementsByTag("title-info").firstOrNull()
        val title = titleInfo?.getElementsByTag("book-title")?.firstOrNull()?.text()?.ifBlank { fallback } ?: fallback
        val author = titleInfo?.getElementsByTag("author")?.joinToString(", ") { it.text() }?.ifBlank { "Unknown" } ?: "Unknown"
        val chapters = mutableListOf<Chapter>()
        fun emit(el: Element, fallbackTitle: String, depth: Int = 0) {
            require(depth < 128) { "FB2 section nesting exceeds limit" }
            val heading = el.children().firstOrNull { it.tagName() == "title" }?.text()?.ifBlank { fallbackTitle } ?: fallbackTitle
            val body = StringBuilder()
            fun flush() {
                if (body.isNotBlank()) {
                    require(chapters.size < MAX_CHAPTERS) { "Too many chapters" }
                    chapters += Chapter(heading, body.toString())
                    body.setLength(0)
                }
            }
            el.children().forEach { child ->
                if (child.tagName() == "section") { flush(); emit(child, heading, depth + 1) }
                else if (child.tagName() == "title") body.append("<h1>").append(xml(child.text())).append("</h1>")
                else if (child.tagName() == "empty-line") body.append("<p>&#160;</p>")
                else if (child.tagName() != "binary" && child.tagName() != "image" && child.text().isNotBlank()) {
                    // Retain readable content, but discard external references and active markup.
                    body.append(safeMarkup(child))
                }
                if (body.length > 200_000) flush()
            }
            flush()
        }
        root.children().filter { it.tagName() == "body" }.forEach { emit(it, title) }
        return Book(title, author, chapters)
    }

    private fun mobi(fallback: String, bytes: ByteArray): Book {
        fun u16(pos: Int): Int {
            require(pos >= 0 && pos <= bytes.size - 2) { "Truncated MOBI" }
            return ((bytes[pos].toInt() and 255) shl 8) or (bytes[pos+1].toInt() and 255)
        }
        fun u32(pos: Int): Long = (u16(pos).toLong() shl 16) or u16(pos+2).toLong()
        fun int(pos: Int): Int = u32(pos).also { require(it <= Int.MAX_VALUE) { "MOBI offset is invalid" } }.toInt()
        require(bytes.size >= 86 && String(bytes, 60, 8, Charsets.US_ASCII) == "BOOKMOBI") { "Unsupported MOBI container" }
        val count = u16(76)
        require(count > 1 && count <= (bytes.size - 78) / 8) { "MOBI record directory is invalid" }
        val offsets = (0 until count).map { int(78 + 8 * it) } + bytes.size
        require(offsets.first() >= 78 + count * 8 && offsets.zipWithNext().all { (a,b) -> a < b && b <= bytes.size }) { "MOBI offsets are invalid" }
        val h = offsets[0]
        require(offsets[1] - h >= 40 && String(bytes,h+16,4,Charsets.US_ASCII) == "MOBI") { "MOBI header is invalid" }
        val compression = u16(h)
        val textLength = int(h+4)
        val records = u16(h+8)
        require(u16(h+12) == 0) { "DRM/encrypted MOBI is not supported" }
        require(compression == 1 || compression == 2) { "Only uncompressed and PalmDOC MOBI are supported" }
        require(textLength in 1..MAX_TEXT && records in 1 until count) { "Invalid MOBI text size" }
        val headerLength = int(h+20)
        require(headerLength >= 24 && h.toLong() + 16 + headerLength <= offsets[1]) { "Invalid MOBI header length" }
        val encoding = when (int(h+28)) {
            65001 -> Charsets.UTF_8
            1252 -> charset("windows-1252")
            else -> throw IOException("Unsupported MOBI text encoding")
        }
        val version = int(h+36)
        require(version < 8) { "KF8/AZW3 MOBI is not supported" }
        // Offsets here are relative to record 0; headerLength counts only
        // the MOBI header after the 16-byte PalmDOC preamble. The two-byte
        // flags at record offset 0xF2 therefore fit in a 0xE4-byte header.
        // Classic v5/v6 files commonly have 0xE4 or 0xE8 byte headers.
        // Earlier versions do not define this field.
        val extras = if (version >= 5 && headerLength >= 0xe4 && h+0xf4 <= offsets[1]) u16(h+0xf2) else 0
        val output = java.io.ByteArrayOutputStream()
        for (i in 1..records) {
            val start = offsets[i]
            var end = offsets[i+1]
            // MOBI extra-record data is stored as backwards varints (bit 0 = multibyte overlap).
            var flags = extras ushr 1
            while (flags != 0) {
                if (flags and 1 != 0) {
                    var value = 0
                    var shift = 0
                    var found = false
                    for (j in 1..4) {
                        require(end-j >= start) { "Truncated MOBI trailing data" }
                        val b = bytes[end-j].toInt() and 255
                        value = value or ((b and 127) shl shift)
                        shift += 7
                        if (b and 128 != 0) { found = true; break }
                    }
                    require(found && value in 1..(end-start)) { "Invalid MOBI trailing data" }
                    end -= value
                }
                flags = flags ushr 1
            }
            if (extras and 1 != 0) {
                require(end > start) { "Truncated MOBI overlap" }
                val tail = (bytes[end-1].toInt() and 3) + 1
                require(tail <= end-start) { "Invalid MOBI overlap" }
                end -= tail
            }
            val record = bytes.copyOfRange(start, end)
            val remaining = MAX_TEXT - output.size()
            val decoded = if (compression == 2) palmDoc(record, minOf(remaining, 65_536)) else record
            require(decoded.size <= remaining) { "Expanded MOBI exceeds text limit" }
            output.write(decoded)
        }
        val raw = output.toByteArray()
        require(raw.size >= textLength) { "MOBI text is truncated" }
        val html = encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw,0,textLength)).toString()
        val doc = Jsoup.parse(html)
        val title = doc.title().ifBlank { fallback }
        val chapterList = mutableListOf<Chapter>()
        var body = StringBuilder()
        var heading = title
        fun flush() {
            if (body.isNotBlank()) { require(chapterList.size < MAX_CHAPTERS) { "Too many chapters" }; chapterList += Chapter(heading, body.toString()); body = StringBuilder() }
        }
        fun visit(node: Node, depth: Int = 0) {
            require(depth < 128) { "MOBI markup nesting exceeds limit" }
            if (node is Element) {
                val tag = node.tagName().lowercase()
                if (tag in setOf("div", "section", "article", "body")) {
                    node.childNodes().forEach { visit(it, depth+1) }
                    return
                }
                if (tag.matches(Regex("h[1-6]"))) {
                    flush()
                    heading = node.text().ifBlank { title }
                } else if (tag == "mbp:pagebreak") {
                    flush()
                    return
                }
            }
            val safe = safeMarkup(node, depth)
            if (safe.isNotBlank()) {
                if (node is TextNode) body.append("<p>").append(safe).append("</p>") else body.append(safe)
            }
            if (body.length > 200_000) flush()
        }
        doc.body().childNodes().forEach { visit(it) }
        flush()
        return if (chapterList.isEmpty()) plainText(title, doc.body().wholeText()) else Book(title, "Unknown", chapterList)
    }

    internal fun palmDoc(input: ByteArray, limit: Int): ByteArray {
        require(limit in 0..MAX_TEXT)
        val out = ByteArray(limit)
        var i = 0
        var n = 0
        fun add(value: Byte) {
            require(n < out.size) { "PalmDOC record exceeds limit" }
            out[n] = value
            n += 1
        }
        while (i < input.size) {
            val b = input[i].toInt() and 255
            i += 1
            when (b) {
                in 1..8 -> { require(i+b <= input.size) { "Truncated PalmDOC literal" }; repeat(b) { add(input[i]); i += 1 } }
                in 0x80..0xbf -> {
                    require(i < input.size) { "Truncated PalmDOC back-reference" }
                    val pair = (b shl 8) or (input[i].toInt() and 255)
                    i += 1
                    val distance = (pair ushr 3) and 0x7ff
                    require(distance in 1..n) { "Invalid PalmDOC back-reference" }
                    repeat((pair and 7)+3) { add(out[n-distance]) }
                }
                in 0xc0..0xff -> { add(32.toByte()); add((b xor 0x80).toByte()) }
                else -> add(b.toByte())
            }
        }
        return out.copyOf(n)
    }

    internal fun writeEpub(book: Book, identifier: String, stream: OutputStream) {
        val ns = "http://www.w3.org/1999/xhtml"
        ZipOutputStream(stream).use { zip ->
            fun entry(name: String, text: String, stored: Boolean = false) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                val item = ZipEntry(name)
                if (stored) {
                    item.method = ZipEntry.STORED
                    item.size = bytes.size.toLong()
                    item.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(item)
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("mimetype","application/epub+zip",true)
            entry("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            val manifest = StringBuilder()
            val spine = StringBuilder()
            val nav = StringBuilder()
            book.chapters.forEachIndexed { i, chapter ->
                val id = "ch${i+1}"
                val name = "$id.xhtml"
                manifest.append("""<item id="$id" href="$name" media-type="application/xhtml+xml"/>""")
                spine.append("""<itemref idref="$id"/>""")
                nav.append("""<li><a href="$name">${xml(chapter.title)}</a></li>""")
                entry("OEBPS/$name", """<?xml version="1.0" encoding="UTF-8"?><html xmlns="$ns"><head><title>${xml(chapter.title)}</title></head><body>${chapter.body}</body></html>""")
            }
            entry("OEBPS/nav.xhtml", """<?xml version="1.0"?><html xmlns="$ns" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><h1>Contents</h1><ol>$nav</ol></nav></body></html>""")
            entry("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">${xml(identifier)}</dc:identifier><dc:title>${xml(book.title)}</dc:title><dc:creator>${xml(book.author)}</dc:creator><dc:language>und</dc:language><meta property="dcterms:modified">2020-01-01T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest><spine>$spine</spine></package>""")
        }
    }
}
