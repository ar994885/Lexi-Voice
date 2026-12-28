package com.example.export

import android.content.Context
import android.net.Uri
import com.example.audiobook.CanonicalMediaIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

/** One finding from a validation run. */
data class EpubIssue(
    val severity: Severity,
    val message: String
) {
    enum class Severity { ERROR, WARNING }
}

data class EpubValidationReport(
    val errors: List<EpubIssue>,
    val warnings: List<EpubIssue>,
    /** Archive entry count when measured (built-in checker), or null when unavailable (official EPUBCheck). */
    val checkedEntries: Int? = null,
    /** Which checker produced this: EPUBCheck's version, or the built-in one. */
    val engine: String = "built-in structural checker",
    /** Optional explicit validity flag reported by an external engine (e.g. EPUBCheck). */
    val reportedValid: Boolean? = null
) {
    val isClean: Boolean get() = errors.isEmpty() && reportedValid != false

    fun summary(): String = when {
        errors.isEmpty() && reportedValid == false -> "Validation reported invalid file (${warnings.size} warning(s))"
        errors.isEmpty() && warnings.isEmpty() -> {
            val count = checkedEntries
            if (count != null) "No problems found in $count entries"
            else "No problems reported by $engine"
        }
        errors.isEmpty() -> "${warnings.size} warning(s), no errors"
        else -> "${errors.size} error(s), ${warnings.size} warning(s)"
    }
}

/**
 * Structural checks on an EPUB, done on-device and offline.
 *
 * This is not EPUBCheck: EPUBCheck is a Java SE tool that needs a full JVM and the
 * W3C schemas, neither of which exists on Android. What is here is the subset of
 * its rules that actually catches a broken repack — the mistakes an editor or an
 * export can introduce: a misplaced mimetype, a manifest pointing at files that
 * are not in the archive, a spine idref that names no item, an XHTML document that
 * is not well-formed, a missing nav or NCX.
 */
object EpubValidator {

    private const val NS_CONTAINER = "urn:oasis:names:tc:opendocument:xmlns:container"
    private const val NS_OPF = "http://www.idpf.org/2007/opf"
    private const val NS_DC = "http://purl.org/dc/elements/1.1/"

    internal var documentBuilderFactoryProvider: () -> DocumentBuilderFactory = {
        DocumentBuilderFactory.newInstance()
    }

    private class XmlParserConfigurationException(message: String, cause: Throwable) :
        Exception(message, cause)

    suspend fun validate(context: Context, uri: Uri): EpubValidationReport = withContext(Dispatchers.IO) {
        runCatching {
            val temp = File.createTempFile("lexi-validate", ".epub", context.cacheDir)
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                } ?: return@runCatching EpubValidationReport(
                    errors = listOf(EpubIssue(EpubIssue.Severity.ERROR, "Could not read the exported file")),
                    warnings = emptyList(),
                    checkedEntries = 0
                )
                validateFile(temp)
            } finally {
                runCatching { temp.delete() }
            }
        }.getOrElse { t ->
            EpubValidationReport(
                errors = listOf(EpubIssue(EpubIssue.Severity.ERROR, "Validation failed: ${t.message}")),
                warnings = emptyList(),
                checkedEntries = 0
            )
        }
    }

    fun validateFile(file: File): EpubValidationReport {
        val errors = mutableListOf<EpubIssue>()
        val warnings = mutableListOf<EpubIssue>()
        val entries = mutableMapOf<String, ByteArray>()
        val names = mutableListOf<String>()
        var mimetypeMethod = -1
        var firstEntryName = ""

        ZipInputStream(file.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            var index = 0
            while (entry != null) {
                if (index == 0) firstEntryName = entry.name
                if (entry.name == "mimetype") mimetypeMethod = entry.method
                if (names.contains(entry.name)) {
                    errors += EpubIssue(EpubIssue.Severity.ERROR, "Duplicate archive entry: ${entry.name}")
                }
                names += entry.name
                if (!entry.isDirectory) {
                    // Keep only the small structural files in memory.
                    val keep = entry.name.equals("mimetype") ||
                        entry.name == "META-INF/container.xml" ||
                        entry.name.endsWith(".opf", true) ||
                        entry.name.endsWith(".xhtml", true) ||
                        entry.name.endsWith(".html", true) ||
                        entry.name.endsWith(".htm", true) ||
                        entry.name.endsWith(".ncx", true)
                    if (keep) {
                        entries[entry.name] = zis.readBytes()
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
                index++
            }
        }

        if (firstEntryName != "mimetype") {
            errors += EpubIssue(
                EpubIssue.Severity.ERROR,
                "First archive entry is \"$firstEntryName\"; the EPUB spec requires \"mimetype\" first"
            )
        }
        if (mimetypeMethod != 0) {
            errors += EpubIssue(
                EpubIssue.Severity.ERROR,
                "mimetype is compressed; it must be stored uncompressed"
            )
        }
        val mimetypeText = entries["mimetype"]?.toString(Charsets.UTF_8)?.trim()
        if (mimetypeText != "application/epub+zip") {
            errors += EpubIssue(
                EpubIssue.Severity.ERROR,
                "mimetype reads \"${mimetypeText ?: "missing"}\", expected application/epub+zip"
            )
        }

        val container = entries["META-INF/container.xml"]
        if (container == null) {
            errors += EpubIssue(EpubIssue.Severity.ERROR, "META-INF/container.xml is missing")
            return EpubValidationReport(errors, warnings, names.size)
        }

        val containerDoc = runCatching { parseXml(container) }.getOrElse { t ->
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            val prefix = if (t is XmlParserConfigurationException) {
                "META-INF/container.xml could not be parsed (XML parser error)"
            } else {
                "META-INF/container.xml is not well-formed XML"
            }
            errors += EpubIssue(EpubIssue.Severity.ERROR, "$prefix: $detail")
            return EpubValidationReport(errors, warnings, names.size)
        }

        val rootfiles = elementsByLocalName(containerDoc, "rootfile", NS_CONTAINER)
        val rawOpfPath = rootfiles.firstOrNull()
            ?.getAttribute("full-path")
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        if (rawOpfPath == null) {
            errors += EpubIssue(EpubIssue.Severity.ERROR, "container.xml names no rootfile")
            return EpubValidationReport(errors, warnings, names.size)
        }
        val opfPath = resolve("", rawOpfPath)

        val opfBytes = entries[opfPath]
        if (opfBytes == null) {
            errors += EpubIssue(EpubIssue.Severity.ERROR, "The OPF named in container.xml ($opfPath) is not in the archive")
            return EpubValidationReport(errors, warnings, names.size)
        }

        val opfDir = opfPath.substringBeforeLast('/', "")
        val opfDoc = runCatching { parseXml(opfBytes) }.getOrElse { t ->
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            val prefix = if (t is XmlParserConfigurationException) {
                "OPF could not be parsed (XML parser error)"
            } else {
                "OPF is not well-formed XML"
            }
            errors += EpubIssue(EpubIssue.Severity.ERROR, "$prefix: $detail")
            return EpubValidationReport(errors, warnings, names.size)
        }

        val metadata = elementsByLocalName(opfDoc, "metadata", NS_OPF).firstOrNull()
        val title = metadata?.let { md ->
            elementsByLocalName(md, "title", NS_DC).firstOrNull()?.textContent?.trim()
        }
        if (title.isNullOrBlank()) {
            warnings += EpubIssue(EpubIssue.Severity.WARNING, "No dc:title in the OPF")
        }

        val uniqueIdAttr = opfDoc.documentElement?.getAttribute("unique-identifier")
        if (uniqueIdAttr.isNullOrBlank()) {
            warnings += EpubIssue(EpubIssue.Severity.WARNING, "package element has no unique-identifier attribute")
        }

        val manifestItems = elementsByLocalName(opfDoc, "item", NS_OPF)
        val ids = mutableSetOf<String>()
        val manifestHrefs = mutableSetOf<String>()
        var navFound = false
        for (item in manifestItems) {
            val id = item.getAttribute("id")
            val href = item.getAttribute("href")
            val properties = item.getAttribute("properties")
            if (id.isNotBlank() && !ids.add(id)) {
                errors += EpubIssue(EpubIssue.Severity.ERROR, "Duplicate manifest id \"$id\"")
            }
            if (href.isNotBlank()) {
                val resolved = resolve(opfDir, href)
                manifestHrefs += resolved
                if (!names.contains(resolved)) {
                    errors += EpubIssue(EpubIssue.Severity.ERROR, "Manifest item \"$id\" points at a missing file: $resolved")
                }
            }
            if (properties.split(Regex("\\s+")).any { it.equals("nav", true) }) navFound = true
        }

        val spineItems = elementsByLocalName(opfDoc, "itemref", NS_OPF)
        if (spineItems.isEmpty()) {
            errors += EpubIssue(EpubIssue.Severity.ERROR, "Spine is empty")
        }
        for (ref in spineItems) {
            val idref = ref.getAttribute("idref")
            if (idref.isNotBlank() && idref !in ids) {
                errors += EpubIssue(EpubIssue.Severity.ERROR, "Spine references \"$idref\", which is not in the manifest")
            }
        }

        val isEpub3 = opfDoc.documentElement?.getAttribute("version")?.startsWith("3") == true
        val hasNcx = names.any { it.endsWith(".ncx", true) }
        if (isEpub3 && !navFound) {
            errors += EpubIssue(EpubIssue.Severity.ERROR, "EPUB 3 book has no nav document in the manifest")
        }
        if (!isEpub3 && !hasNcx) {
            warnings += EpubIssue(EpubIssue.Severity.WARNING, "EPUB 2 book has no NCX")
        }

        // Well-formedness of the content documents, which is where a bad edit shows up.
        for ((name, bytes) in entries) {
            if (!(name.endsWith(".xhtml", true) || name.endsWith(".html", true) || name.endsWith(".htm", true))) continue
            runCatching { parseXml(bytes) }.onFailure {
                errors += EpubIssue(EpubIssue.Severity.ERROR, "Not well-formed XML: $name")
            }
        }

        return EpubValidationReport(errors, warnings, names.size)
    }

    /**
     * Namespace-aware element lookup that accepts both default/prefixed matching
     * namespace URIs and un-namespaced legacy documents.
     */
    private fun elementsByLocalName(node: Node, localName: String, expectedNamespace: String): List<Element> {
        val doc = if (node is Document) node else node.ownerDocument ?: return emptyList()
        val scope = if (node is Document) doc.documentElement ?: return emptyList() else node as? Element ?: return emptyList()
        val out = mutableListOf<Element>()
        fun walk(current: Node) {
            if (current.nodeType == Node.ELEMENT_NODE) {
                val el = current as Element
                val elLocal = el.localName ?: el.nodeName.substringAfter(':')
                val elNs = el.namespaceURI
                val matchesName = elLocal == localName
                val matchesNs = elNs.isNullOrBlank() || elNs == expectedNamespace
                if (matchesName && matchesNs) {
                    out += el
                }
            }
            var child = current.firstChild
            while (child != null) {
                walk(child)
                child = child.nextSibling
            }
        }
        walk(scope)
        return out
    }

    /**
     * Parses a document for well-formedness with namespace awareness enabled and
     * external entity resolution disabled (F05).
     */
    private fun parseXml(bytes: ByteArray): Document {
        val rawText = String(bytes, Charsets.UTF_8)
        if (EXTERNAL_ENTITY_DECL.containsMatchIn(rawText)) {
            throw IllegalArgumentException("External entity declarations are forbidden")
        }
        val factory = try {
            documentBuilderFactoryProvider().apply {
                isNamespaceAware = true
                // Android's DocumentBuilderFactoryImpl throws UnsupportedOperationException
                // ("Unknown version 0.0") on isXIncludeAware / isExpandEntityReferences and some Xerces flags.
                runCatching { isExpandEntityReferences = false }
                runCatching { isXIncludeAware = false }
                setOptionalFeature(this, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                setOptionalFeature(this, "http://xml.org/sax/features/external-general-entities", false)
                setOptionalFeature(this, "http://xml.org/sax/features/external-parameter-entities", false)
            }
        } catch (t: Throwable) {
            throw XmlParserConfigurationException(
                t.message ?: t.javaClass.simpleName,
                t
            )
        }
        val builder = try {
            factory.newDocumentBuilder()
        } catch (e: ParserConfigurationException) {
            throw XmlParserConfigurationException(
                e.message ?: e.javaClass.simpleName,
                e
            )
        }
        builder.setEntityResolver { _, _ ->
            org.xml.sax.InputSource(java.io.StringReader(""))
        }
        return builder.parse(ByteArrayInputStream(substituteHtmlEntities(bytes)))
    }

    private fun setOptionalFeature(factory: DocumentBuilderFactory, name: String, value: Boolean) {
        runCatching { factory.setFeature(name, value) }
    }

    private val EXTERNAL_ENTITY_DECL = Regex(
        """<!ENTITY\b[^>]*\b(?:SYSTEM|PUBLIC)\b""",
        RegexOption.IGNORE_CASE
    )

    private val HTML_ENTITIES = mapOf(
        "nbsp" to "\u00A0", "mdash" to "\u2014", "ndash" to "\u2013",
        "hellip" to "\u2026", "lsquo" to "\u2018", "rsquo" to "\u2019",
        "ldquo" to "\u201C", "rdquo" to "\u201D", "sbquo" to "\u201A",
        "bdquo" to "\u201E", "dagger" to "\u2020", "Dagger" to "\u2021",
        "bull" to "\u2022", "prime" to "\u2032", "Prime" to "\u2033",
        "trade" to "\u2122", "copy" to "\u00A9", "reg" to "\u00AE",
        "deg" to "\u00B0", "plusmn" to "\u00B1", "frac12" to "\u00BD",
        "frac14" to "\u00BC", "frac34" to "\u00BE", "times" to "\u00D7",
        "divide" to "\u00F7", "laquo" to "\u00AB", "raquo" to "\u00BB",
        "euro" to "\u20AC", "pound" to "\u00A3", "yen" to "\u00A5",
        "cent" to "\u00A2", "sect" to "\u00A7", "para" to "\u00B6",
        "middot" to "\u00B7", "ensp" to "\u2002", "emsp" to "\u2003",
        "thinsp" to "\u2009", "zwnj" to "\u200C", "zwj" to "\u200D",
        "shy" to "\u00AD", "acute" to "\u00B4", "micro" to "\u00B5",
        "aacute" to "\u00E1", "eacute" to "\u00E9", "iacute" to "\u00ED",
        "oacute" to "\u00F3", "uacute" to "\u00FA", "agrave" to "\u00E0",
        "egrave" to "\u00E8", "igrave" to "\u00EC", "ograve" to "\u00F2",
        "ugrave" to "\u00F9", "ccedil" to "\u00E7", "ntilde" to "\u00F1",
        "uuml" to "\u00FC", "ouml" to "\u00F6", "auml" to "\u00E4",
        "szlig" to "\u00DF", "aring" to "\u00E5", "oslash" to "\u00F8",
        "aelig" to "\u00E6"
    )

    private fun substituteHtmlEntities(bytes: ByteArray): ByteArray {
        var text = String(bytes, Charsets.UTF_8)
        if (text.startsWith("\uFEFF")) text = text.substring(1)
        if (!text.contains('&')) return bytes
        val pattern = Regex("&([A-Za-z][A-Za-z0-9]{1,31});")
        val replaced = pattern.replace(text) { match ->
            val name = match.groupValues[1]
            when (name) {
                "amp", "lt", "gt", "quot", "apos" -> match.value
                else -> HTML_ENTITIES[name] ?: match.value
            }
        }
        return replaced.toByteArray(Charsets.UTF_8)
    }

    /** Resolves an href against the OPF folder and normalises ./ and ../ segments. */
    private fun resolve(dir: String, href: String): String {
        val clean = href.substringBefore('#').substringBefore('?')
        val decoded = CanonicalMediaIdentity.percentDecode(clean)
        val joined = if (decoded.startsWith("/") || dir.isEmpty()) decoded else "$dir/$decoded"
        val out = ArrayDeque<String>()
        for (part in joined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeLast()
                else -> out.addLast(part)
            }
        }
        return out.joinToString("/")
    }
}
