package com.example.epub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Xml
import com.example.audiobook.CanonicalMediaIdentity
import com.example.LexiVoiceApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import com.example.data.db.PronunciationRuleEntity
import com.example.tts.PronunciationProcessor
import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.BreakIterator
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

object EpubParser {

    const val ASSET_HOST = "appassets.androidplatform.net"
    const val ASSET_BASE_URL = "https://$ASSET_HOST/epub/"

    private data class OpfInfo(
        val title: String,
        val author: String,
        val language: String,
        val opfDir: String,
        val coverHref: String?,
        val ncxHref: String?,
        val navHref: String?,
        val spineEntries: List<Pair<String, String>>, // (id, fullZipPath)
        val pageProgressionDirection: String = "default"
    )

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String
    )

    data class WebChapterPayload(
        val chapterIndex: Int,
        val chapterTitle: String,
        val baseUrl: String,
        val htmlWithSentenceSpans: String,
        val sentences: List<ReaderSentence>,
        val paragraphs: List<ReaderParagraph>,
        val plainText: String,
        val visualSearchText: Map<Int,String> = emptyMap(),
        /** Removed decorative gap's index in each corrected spoken sentence.
         * Only used to map old linked-audiobook timings back to the new text. */
        val speechInitialGapOffsets: Map<Int, Int> = emptyMap()
    )

    data class ZipResourceData(
        val bytes: ByteArray,
        val mimeType: String
    )

    data class InBookSearchResult(
        val chapterIndex: Int,
        val chapterTitle: String,
        val sentenceIndex: Int,
        val snippet: String
    )

    data class EpubNoteResolution(
        val found: Boolean,
        val label: String = "",
        val bodyText: String = "",
        val isTruncated: Boolean = false,
        val isComplexMediaOrLong: Boolean = false,
        val rawHref: String = "",
        val targetAnchor: String? = null,
        val matchedChapterHref: String? = null
    )

    sealed class EpubIndexResult {
        data class Valid(val metadata: EpubIndexedMetadata) : EpubIndexResult()
        data class Invalid(val reason: String) : EpubIndexResult()
        data class Unavailable(val reason: String) : EpubIndexResult()
    }

    /**
     * Validates archive readability and package/content presence while preserving
     * imperfect EPUB2/3 and spine-recovery books (F07-A).
     */
    fun indexEpubForLibrary(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        fallbackFileName: String
    ): EpubIndexResult {
        return if (isDirectPath) {
            val file = File(fileKey)
            if (!file.exists()) {
                return EpubIndexResult.Unavailable("File could not be found.")
            }
            if (!file.canRead()) {
                return EpubIndexResult.Unavailable("Permission denied while reading this file.")
            }
            if (file.length() <= 0L) {
                return EpubIndexResult.Invalid("This file is empty.")
            }
            try {
                ZipFile(file).use { zip ->
                    indexZipForLibrary(zip, fallbackFileName) { opfDir, href ->
                        val resolved = resolvePath(opfDir, href)
                        saveCoverThumbnail(context, zip, resolved, fileKey, overwriteIfPresent = true)
                    }
                }
            } catch (_: java.util.zip.ZipException) {
                EpubIndexResult.Invalid("This file is not a valid EPUB archive.")
            } catch (e: SecurityException) {
                EpubIndexResult.Unavailable("Permission denied: ${e.message ?: "storage access required"}")
            } catch (e: Exception) {
                EpubIndexResult.Unavailable("Could not read file: ${e.message ?: e.javaClass.simpleName}")
            }
        } else {
            val uri = Uri.parse(fileKey)
            val preflight = com.example.export.StoragePreflight.preflightTempEpubStaging(context, uri)
            if (preflight is com.example.export.PreflightVerdict.Insufficient) {
                return EpubIndexResult.Unavailable(preflight.message)
            }
            val tempFile = try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: return EpubIndexResult.Unavailable("Could not open this file.")
                val out = File.createTempFile("lexi_idx_", ".epub", context.cacheDir)
                try {
                    input.use { src ->
                        out.outputStream().use { dst -> src.copyTo(dst) }
                    }
                    out
                } catch (t: Throwable) {
                    out.delete()
                    throw t
                }
            } catch (e: SecurityException) {
                return EpubIndexResult.Unavailable("Permission denied: ${e.message ?: "access revoked"}")
            } catch (e: java.io.FileNotFoundException) {
                return EpubIndexResult.Unavailable("File is no longer available.")
            } catch (e: Exception) {
                val msg = if (com.example.export.StoragePreflight.isOutOfSpaceError(e)) {
                    "Not enough temporary cache space to read this EPUB."
                } else {
                    "Could not read file: ${e.message ?: e.javaClass.simpleName}"
                }
                return EpubIndexResult.Unavailable(msg)
            }
            try {
                if (tempFile.length() <= 0L) {
                    return EpubIndexResult.Invalid("This file is empty.")
                }
                ZipFile(tempFile).use { zip ->
                    indexZipForLibrary(zip, fallbackFileName) { opfDir, href ->
                        val resolved = resolvePath(opfDir, href)
                        saveCoverThumbnail(context, zip, resolved, fileKey, overwriteIfPresent = true)
                    }
                }
            } catch (_: java.util.zip.ZipException) {
                EpubIndexResult.Invalid("This file is not a valid EPUB archive.")
            } catch (e: Exception) {
                EpubIndexResult.Unavailable("Could not read file: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                tempFile.delete()
            }
        }
    }

    internal fun indexZipForLibrary(
        zip: ZipFile,
        fallbackFileName: String,
        extractCover: (opfDir: String, coverHref: String) -> String? = { _, _ -> null }
    ): EpubIndexResult {
        val entries = zip.entries()
        if (!entries.hasMoreElements()) {
            return EpubIndexResult.Invalid("This EPUB archive is empty.")
        }
        var hasReadableDoc = false
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (!e.isDirectory) {
                val n = e.name.lowercase(Locale.ROOT)
                if (n.endsWith(".xhtml") || n.endsWith(".html") || n.endsWith(".htm")) {
                    hasReadableDoc = true
                    break
                }
            }
        }

        val (opfPath, opfEntry) = when (val inspection = inspectPackageContainer(zip)) {
            is PackageInspection.Invalid -> return EpubIndexResult.Invalid(inspection.reason)
            is PackageInspection.Absent -> {
                // Only archives genuinely missing both container.xml and .opf fall back as imperfect HTML-only books.
                return if (hasReadableDoc) {
                    EpubIndexResult.Valid(defaultMetadata(fallbackFileName))
                } else {
                    EpubIndexResult.Invalid("Archive is missing an EPUB package document and readable chapters.")
                }
            }
            is PackageInspection.Found -> inspection.opfPath to inspection.opfEntry
        }

        val opf = try {
            zip.getInputStream(opfEntry).use { parseOpf(it, opfPath) }
        } catch (e: Exception) {
            return EpubIndexResult.Invalid(
                "EPUB package document could not be parsed: ${e.message ?: e.javaClass.simpleName}"
            )
        }
        if (opf.spineEntries.none { (_, path) ->
                getZipEntryIgnoreCase(zip, path)?.isDirectory == false
            }) {
            return EpubIndexResult.Invalid("EPUB package contains no readable manifest/spine documents.")
        }

        val coverPath = opf.coverHref?.let { href ->
            runCatching { extractCover(opf.opfDir, href) }.getOrNull()
        }
        val cleanTitle = opf.title.ifBlank {
            fallbackFileName.removeSuffix(".epub").removeSuffix(".EPUB").trim().ifBlank { "Untitled Book" }
        }
        val cleanAuthor = opf.author.ifBlank { "Unknown Author" }

        return EpubIndexResult.Valid(
            EpubIndexedMetadata(
                title = cleanTitle,
                author = cleanAuthor,
                language = opf.language,
                coverPath = coverPath,
                chapterCount = opf.spineEntries.size
            )
        )
    }

    fun extractMetadataForIndexing(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        fallbackFileName: String
    ): EpubIndexedMetadata {
        return when (val result = indexEpubForLibrary(context, fileKey, isDirectPath, fallbackFileName)) {
            is EpubIndexResult.Valid -> result.metadata
            is EpubIndexResult.Invalid, is EpubIndexResult.Unavailable -> defaultMetadata(fallbackFileName)
        }
    }

    fun parseBookStructure(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        fallbackTitle: String
    ): EpubBookStructure {
        val localZipFile = resolveReadableZipFile(context, fileKey, isDirectPath)
            ?: return EpubBookStructure(fallbackTitle, "Unknown Author", "", null, emptyList())
        val shouldDelete = !isDirectPath
        return try {
            ZipFile(localZipFile).use { zip ->
                val inspection = inspectPackageContainer(zip)
                val (opfPath, opfEntry) = when (inspection) {
                    is PackageInspection.Absent -> {
                        // No container.xml or package document: read the archive as a flat list of documents.
                        return EpubBookStructure(
                            fallbackTitle, "Unknown Author", "", null, fallbackChaptersFromZip(zip)
                        )
                    }
                    is PackageInspection.Invalid -> {
                        return EpubBookStructure(fallbackTitle, "Unknown Author", "", null, emptyList())
                    }
                    is PackageInspection.Found -> inspection.opfPath to inspection.opfEntry
                }
                val opf = zip.getInputStream(opfEntry).use { parseOpf(it, opfPath) }

                val tocMap = buildTocTitleMap(zip, opf)
                val spineEntries = opf.spineEntries
                if (spineEntries.none { (_, path) -> getZipEntryIgnoreCase(zip, path)?.isDirectory == false }) {
                    return EpubBookStructure(fallbackTitle, "Unknown Author", "", null, emptyList())
                }
                // The first document the table of contents calls a chapter. Everything before it is
                // front matter (cover, information, synopsis); everything after it that the contents
                // do not list is a continuation of the chapter before it, because converters split
                // long chapters into `-part1` / `-part2` / `-scare_1` files. Both stay in the list —
                // they carry real text — but neither consumes a chapter number.
                val firstStoryIndex = spineEntries.indexOfFirst { (_, path) ->
                    CHAPTER_TITLE.containsMatchIn(tocMap[normalizePath(path)].orEmpty())
                }
                val chapters = buildChapterList(
                    zip = zip,
                    spineEntries = spineEntries,
                    tocMap = tocMap,
                    firstStoryIndex = firstStoryIndex,
                    frontMatterEnd = frontMatterCount(firstStoryIndex, spineEntries.size)
                )

                val coverPath = opf.coverHref?.let {
                    saveCoverThumbnail(context, zip, resolvePath(opf.opfDir, it), fileKey)
                }

                EpubBookStructure(
                    title = opf.title.ifBlank { fallbackTitle },
                    author = opf.author.ifBlank { "Unknown Author" },
                    language = opf.language,
                    coverPath = coverPath,
                    chapters = chapters
                )
            }
        } catch (_: Exception) {
            EpubBookStructure(fallbackTitle, "Unknown Author", "", null, emptyList())
        } finally {
            if (shouldDelete) localZipFile.delete()
        }
    }

    /**
     * One summary per real chapter: a table-of-contents entry plus every following spine
     * document that the contents do not list, up to the next entry.
     *
     * `Got_Dropped_into_a_Ghost_Story_Complete_Styled.epub` has 692 spine documents, 409
     * contents entries and 407 chapters. Counting documents made the reader say "Chapter 4 of
     * 692" on the page titled "Chapter 1 - Orientation", and made one chapter page-turn as if
     * its four fragments were four chapters.
     *
     * Documents are grouped by position, never by name: a document repeated in the spine stays
     * repeated, and a contents entry that points outside the spine cannot start a chapter.
     */
    private fun buildChapterList(
        zip: ZipFile,
        spineEntries: List<Pair<String, String>>,
        tocMap: Map<String, String>,
        firstStoryIndex: Int,
        frontMatterEnd: Int
    ): List<EpubChapterSummary> {
        // Merging needs an anchor to merge onto. With no contents at all, or contents that
        // never name a chapter, the old behaviour is the correct one: one summary per
        // document, so nothing changes for a book that has no table of contents.
        val merging = firstStoryIndex >= 0 && tocMap.isNotEmpty()

        class Draft(val title: String, val hrefs: MutableList<String>, val isFrontMatter: Boolean)

        val drafts = mutableListOf<Draft>()
        // The chapter a document with no contents entry would continue, if one is open.
        var open: Draft? = null

        spineEntries.forEachIndexed { idx, (_, path) ->
            val tocTitle = tocMap[normalizePath(path)]
            when {
                !merging -> {
                    drafts += Draft(
                        title = tocTitle ?: extractTitleFromHtmlQuick(zip, path) ?: "Chapter ${idx + 1}",
                        hrefs = mutableListOf(path),
                        isFrontMatter = false
                    )
                    open = null
                }
                idx < frontMatterEnd -> {
                    drafts += Draft(
                        title = tocTitle ?: extractTitleFromHtmlQuick(zip, path) ?: "Front Matter ${idx + 1}",
                        hrefs = mutableListOf(path),
                        isFrontMatter = true
                    )
                    // Front matter is never continued: the next story document opens a chapter.
                    open = null
                }
                tocTitle != null -> {
                    val draft = Draft(tocTitle, mutableListOf(path), isFrontMatter = false)
                    drafts += draft
                    open = draft
                }
                open != null -> open!!.hrefs += path
                else -> {
                    // A story document the contents skipped before any chapter was open. It
                    // carries real text, so it stays its own summary rather than being lost.
                    drafts += Draft(
                        title = extractTitleFromHtmlQuick(zip, path) ?: "Chapter ${idx + 1}",
                        hrefs = mutableListOf(path),
                        isFrontMatter = false
                    )
                    open = null
                }
            }
        }

        return drafts.mapIndexed { idx, draft ->
            // Approximate words from the archive's uncompressed sizes, as before, but summed
            // over the whole chapter so a split chapter is not reported as four short ones.
            val bytes = draft.hrefs.sumOf { href ->
                (getZipEntryIgnoreCase(zip, href)?.size ?: 0L).coerceAtLeast(0L)
            }
            val approxWords = (bytes / 12L).toInt().coerceAtLeast(50)
            EpubChapterSummary(
                index = idx,
                title = draft.title,
                href = draft.hrefs.first(),
                hrefs = draft.hrefs.toList(),
                wordCount = approxWords,
                estimatedMinutes = (approxWords / 155).coerceAtLeast(1),
                isFrontMatter = draft.isFrontMatter
            )
        }
    }

    /**
     * Prepares a chapter for WebView rendering with full original CSS/images preserved AND
     * every sentence wrapped in `<span class="lexi-s" data-idx="N">` for live highlighting & tapping.
     */
    /**
     * The chapter's unmodified XHTML, for the speaker-attribution pre-processor.
     *
     * The rendered payload is the wrong input for that job: by the time it reaches the
     * reader, paragraph structure has been flattened into spans and scene breaks are just
     * punctuation. Attribution needs the real tags, so it reads the file.
     */
    fun loadChapterXhtmlRaw(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        chapterHref: String,
        continuationHrefs: List<String> = emptyList()
    ): String? {
        val localZipFile = resolveReadableZipFile(context, fileKey, isDirectPath) ?: return null
        val shouldDelete = !isDirectPath
        return try {
            ZipFile(localZipFile).use { zip ->
                readChapterHtml(zip, chapterHref, continuationHrefs)
            }
        } catch (_: Exception) {
            null
        } finally {
            if (shouldDelete) localZipFile.delete()
        }
    }

    /**
     * The chapter's markup as one document: the file at [chapterHref], then the body of each
     * continuation appended to it.
     *
     * Null when the chapter's own file is missing, which every caller already treats as
     * "nothing to read". A missing *continuation* is skipped instead: losing one fragment must
     * not cost the reader the rest of the chapter.
     */
    private fun readChapterHtml(
        zip: ZipFile,
        chapterHref: String,
        continuationHrefs: List<String>,
        markParagraphSources: Boolean = false
    ): String? {
        val entry = getZipEntryIgnoreCase(zip, chapterHref) ?: return null
        val raw = runCatching {
            zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).readText()
        }.getOrNull() ?: return null
        if (continuationHrefs.isEmpty()) return raw
        return mergeContinuationBodies(zip, chapterHref, raw, continuationHrefs, markParagraphSources)
    }

    /**
     * Appends the body of every continuation document to the chapter's own document.
     *
     * The chapter keeps the first document's `<head>`, so its stylesheet and viewport apply to
     * the whole chapter, and the payload's base URL stays the first document's folder — which is
     * why a continuation's relative `src`/`href` has to be rewritten on the way in.
     */
    private fun mergeContinuationBodies(
        zip: ZipFile,
        chapterHref: String,
        chapterHtml: String,
        continuationHrefs: List<String>,
        markParagraphSources: Boolean = false
    ): String {
        val doc = Jsoup.parse(chapterHtml)
        doc.outputSettings().prettyPrint(false)
        val body = doc.body()
        val chapterDir = directoryOf(chapterHref)
        val ownHeading = normalizeHeadingText(body.selectFirst("h1, h2, h3")?.text())
        if (markParagraphSources) ReaderParagraphEdits.markSource(body,chapterHref)

        continuationHrefs.forEachIndexed { offset, path ->
            if (normalizePath(path) == normalizePath(chapterHref)) return@forEachIndexed
            val entry = getZipEntryIgnoreCase(zip, path) ?: return@forEachIndexed
            val raw = runCatching {
                zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).readText()
            }.getOrNull() ?: return@forEachIndexed

            val continuation = Jsoup.parse(raw)
            continuation.outputSettings().prettyPrint(false)
            val continuationBody = continuation.body()
            if (markParagraphSources) ReaderParagraphEdits.markSource(continuationBody,path)
            val continuationDir = directoryOf(path)

            // A relative path in the continuation resolves against *its* folder. Once the body
            // lives inside the chapter's document it resolves against the chapter's folder, so
            // rewrite it into a path that still means the same file from there.
            continuationBody.select("[src], [href], [poster]").forEach { element ->
                listOf("src", "href", "poster").forEach { attribute ->
                    if (element.hasAttr(attribute)) {
                        rebaseResourcePath(element.attr(attribute), continuationDir, chapterDir)
                            ?.let { element.attr(attribute, it) }
                    }
                }
            }

            val children = continuationBody.childNodes().toList()
            // Converters repeat the chapter heading in every fragment. Left in, the chapter
            // title appears again in the middle of its own text — and, because sentences are
            // numbered in order, shifts every sentence after it.
            val firstBlock = children.firstOrNull { node ->
                node is Element && node.text().isNotBlank()
            } as? Element
            val dropHeading = firstBlock != null &&
                firstBlock.tagName().lowercase(Locale.ROOT) in setOf("h1", "h2") &&
                ownHeading.isNotEmpty() &&
                normalizeHeadingText(firstBlock.text()) == ownHeading

            var anchorAssigned = false
            children.forEach { node ->
                if (dropHeading && node === firstBlock) return@forEach
                body.appendChild(node)
                if (!anchorAssigned && node is Element && node.text().isNotBlank()) {
                    // A contents entry can point at this fragment, and the merged chapter is one
                    // document: give the fragment an id to scroll to.
                    if (!node.hasAttr("id")) node.attr("id", continuationAnchorId(offset + 1))
                    anchorAssigned = true
                }
            }
        }

        return doc.outerHtml()
    }

    /** The folder part of a zip path, with a trailing slash, or empty at the root. */
    private fun directoryOf(path: String): String =
        path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

    private fun normalizeHeadingText(raw: String?): String =
        raw.orEmpty().replace(Regex("\\s+"), " ").trim()

    /**
     * [value] rewritten so it resolves to the same zip entry from [toDir] instead of [fromDir].
     *
     * Null when nothing has to change: an absolute URL, a `data:` payload, a bare fragment, or a
     * path that already means the same thing from both folders.
     */
    private fun rebaseResourcePath(value: String, fromDir: String, toDir: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("/")) return null
        if (trimmed.startsWith("data:", ignoreCase = true)) return null
        if (trimmed.contains("://")) return null
        val pathPart = trimmed.substringBefore('#').substringBefore('?')
        if (pathPart.isEmpty()) return null
        val fragment = trimmed.substringAfter('#', "").let { if (it.isEmpty()) "" else "#$it" }
        val resolved = normalizePath("$fromDir$pathPart")
        val relative = relativizePath(resolved, toDir)
        if (relative == pathPart) return null
        return relative + fragment
    }

    /** [target], a zip path, expressed relative to the folder [fromDir]. */
    private fun relativizePath(target: String, fromDir: String): String {
        val targetParts = target.split('/').filter { it.isNotEmpty() }
        val dirParts = fromDir.split('/').filter { it.isNotEmpty() }
        var common = 0
        while (common < dirParts.size && common < targetParts.size - 1 &&
            dirParts[common] == targetParts[common]
        ) {
            common++
        }
        val up = List(dirParts.size - common) { ".." }
        return (up + targetParts.drop(common)).joinToString("/")
    }

    fun loadChapterForWebView(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        chapterIndex: Int,
        chapterHref: String,
        chapterTitle: String,
        visualRules: List<PronunciationRuleEntity> = emptyList(),
        bookId: Long? = null,
        continuationHrefs: List<String> = emptyList(),
        enableParagraphEditing: Boolean = false
    ): WebChapterPayload {
        val localZipFile = resolveReadableZipFile(context, fileKey, isDirectPath)
            ?: return emptyWebPayload(chapterIndex, chapterTitle, chapterHref)
        val shouldDelete = !isDirectPath
        val editMetadata = enableParagraphEditing || visualRules.any(ReaderParagraphEdits::isLocationRule)
        return try {
            ZipFile(localZipFile).use { zip ->
                val rawHtml = readChapterHtml(zip, chapterHref, continuationHrefs, markParagraphSources = editMetadata)
                    ?: return emptyWebPayload(chapterIndex, chapterTitle, chapterHref)
                buildWebChapterPayload(
                    chapterIndex = chapterIndex,
                    chapterTitle = chapterTitle,
                    chapterHref = chapterHref,
                    rawHtml = rawHtml,
                    visualRules = visualRules,
                    bookId = bookId,
                    paragraphEditAnchors = editMetadata,
                    paragraphSourcesMerged = editMetadata && continuationHrefs.isNotEmpty()
                )
            }
        } catch (_: Exception) {
            emptyWebPayload(chapterIndex, chapterTitle, chapterHref)
        } finally {
            if (shouldDelete) localZipFile.delete()
        }
    }

    fun buildWebChapterPayload(
        chapterIndex: Int,
        chapterTitle: String,
        chapterHref: String,
        rawHtml: String,
        visualRules: List<PronunciationRuleEntity> = emptyList(),
        bookId: Long? = null,
        paragraphEditAnchors: Boolean = false,
        paragraphSourcesMerged: Boolean = false,
        captureVisualSearchText: Boolean = false
    ): WebChapterPayload {
        val doc = Jsoup.parse(rawHtml)
        doc.outputSettings().prettyPrint(false)

        // EPUB is untrusted input and the format permits scripted XHTML. Strip
        // everything executable from the book's markup before it is serialised
        // into the reader page, so the only script that runs in that page is
        // Lexi-Voice's own bridge below.
        doc.select("script, noscript, iframe, object, embed").remove()
        doc.allElements.forEach { el ->
            val unsafe = el.attributes().asList().filter { attr ->
                attr.key.startsWith("on", ignoreCase = true) ||
                    attr.value.trim().startsWith("javascript:", ignoreCase = true)
            }
            unsafe.forEach { el.removeAttr(it.key) }
        }

        val chapterDir = chapterHref.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val baseUrl = "$ASSET_BASE_URL$chapterDir"

        val head = doc.head()
        if (head.selectFirst("meta[name=viewport]") == null) {
            head.prependElement("meta")
                .attr("name", "viewport")
                .attr("content", "width=device-width, initial-scale=1.0, maximum-scale=3.0")
        }

        val sentences = mutableListOf<ReaderSentence>()
        val paragraphs = mutableListOf<ReaderParagraph>()
        val plainBlocks = mutableListOf<String>()
        val speechInitialGapOffsets = mutableMapOf<Int, Int>()

        var globalSentenceIdx = 0
        var paraIdx = 0

        val body = doc.body()
        if (paragraphEditAnchors && !paragraphSourcesMerged) ReaderParagraphEdits.markSource(body,chapterHref)
        body.select("[${ReaderParagraphEdits.LOCAL_MARKER}],[${ReaderParagraphEdits.EDITED}]").forEach {
            it.removeAttr(ReaderParagraphEdits.LOCAL_MARKER).removeAttr(ReaderParagraphEdits.EDITED)
        }
        val paragraphEditIndex = ReaderParagraphEdits.Index(visualRules,bookId)
        val rangeEditIndex = ReaderParagraphEdits.RangeIndex(visualRules,bookId)
        val rangePatches = mutableListOf<Triple<Element,ReaderParagraphEditAnchor,List<PronunciationRuleEntity>>>()
        data class ParagraphPatch(val element: Element, val sentences: List<ReaderSentence>, val replacement: String,val anchor:ReaderParagraphEditAnchor)
        val paragraphPatches = mutableListOf<ParagraphPatch>()
        val skipTags = setOf("script", "style", "svg", "title", "noscript", "rt", "rp")
        // The original visual spelling and source-selection coordinates stay
        // untouched. Only these explicitly recognized decorative gaps are
        // removed from narration, paragraph text and newly written sync maps.
        body.select("[${DecorativeInitialSpacing.SPEECH_GAP}]").removeAttr(DecorativeInitialSpacing.SPEECH_GAP)
        val decorativeInitialNodes = DecorativeInitialSpacing.nodes(body)
        val textNodes = mutableListOf<TextNode>()

        fun collectTextNodes(node: Node) {
            if (node is Element && node.tagName().lowercase(Locale.ROOT) in skipTags) return
            if (node is TextNode) {
                if (node.wholeText.isNotEmpty()) textNodes.add(node)
                return
            }
            for (child in node.childNodes()) {
                collectTextNodes(child)
            }
        }
        collectTextNodes(body)

        val blockTags = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "li", "pre", "div", "section", "dt", "dd")
        fun nearestBlock(node: Node): Element {
            var curr = node.parent()
            while (curr is Element && curr != body) {
                if (curr.tagName().lowercase(Locale.ROOT) in blockTags) return curr
                curr = curr.parent()
            }
            return body
        }

        val groupedByBlock = linkedMapOf<Element, MutableList<TextNode>>()
        for (tn in textNodes) {
            groupedByBlock.getOrPut(nearestBlock(tn)) { mutableListOf() }.add(tn)
        }

        data class NodeSpanRange(
            val node: TextNode,
            val rawText: String,
            val startInConcat: Int,
            val endInConcat: Int
        )

        for ((blockEl, nodes) in groupedByBlock) {
            val editAnchor = if (paragraphEditAnchors) ReaderParagraphEdits.anchor(blockEl) else null
            val hasDecorativeGap = nodes.any { it in decorativeInitialNodes }
            val textBlock = if (hasDecorativeGap) DecorativeInitialSpacing.stripInCopy(blockEl) else blockEl
            val blockText = textBlock.text().replace(Regex("\\s+"), " ").trim()
            if (blockText.isNotBlank()) plainBlocks.add(blockText)

            val concatBuilder = StringBuilder()
            val nodeRanges = mutableListOf<NodeSpanRange>()
            val gapOffsets = mutableListOf<Int>()
            for (tn in nodes) {
                val raw = tn.wholeText
                val start = concatBuilder.length
                concatBuilder.append(raw)
                if (tn in decorativeInitialNodes) gapOffsets.add(concatBuilder.length - 1)
                nodeRanges.add(NodeSpanRange(tn, raw, start, concatBuilder.length))
            }

            val fullBlockRaw = concatBuilder.toString()
            if (fullBlockRaw.isBlank()) continue

            val splitSentences = splitPreservingWhitespace(fullBlockRaw)
            val blockSentences = mutableListOf<ReaderSentence>()

            data class SentenceRange(val sentIdx: Int, val start: Int, val end: Int)
            val sentenceRanges = mutableListOf<SentenceRange>()

            var cursor = 0
            var offsetInPara = 0
            for ((isSentence, chunk) in splitSentences) {
                val chunkStart = cursor
                val chunkEnd = cursor + chunk.length
                cursor = chunkEnd

                if (isSentence) {
                    val cleanText = DecorativeInitialSpacing.cleanChunk(chunk, chunkStart, gapOffsets)
                        .replace(Regex("\\s+"), " ").trim()
                    val previousRange = sentenceRanges.lastOrNull()
                    val previousSentence = blockSentences.lastOrNull()

                    // A closing bracket that the splitter cut off on its own -- the
                    // "]" after "[ Note 1: ... ]" -- belongs to the sentence before
                    // it. Left alone it becomes its own chunk, which TTS reads as a
                    // stray vowel and which made "previous sentence" look stuck.
                    if (previousRange != null && previousSentence != null &&
                        cleanText.isNotEmpty() && isOrphanClosingFragment(cleanText)
                    ) {
                        val mergedText = (previousSentence.text + " " + cleanText).trim()
                        val merged = previousSentence.copy(
                            endInParagraph = previousSentence.startInParagraph + mergedText.length,
                            text = mergedText
                        )
                        // Replace rather than append: the orphan must not consume a
                        // sentence index, or TTS and the highlight anchors drift apart.
                        blockSentences[blockSentences.size - 1] = merged
                        sentences[sentences.size - 1] = merged
                        sentenceRanges[sentenceRanges.size - 1] =
                            SentenceRange(previousRange.sentIdx, previousRange.start, chunkEnd)
                        offsetInPara = merged.endInParagraph + 1
                    } else {
                        val sIdx = globalSentenceIdx++
                        gapOffsets.singleOrNull { it in chunkStart until chunkEnd }?.let { gap ->
                            val prefix = chunk.substring(0, gap - chunkStart)
                                .replace(Regex("\\s+"), " ").trimStart()
                            speechInitialGapOffsets[sIdx] = prefix.length
                        }
                        val startPos = offsetInPara
                        offsetInPara += cleanText.length + 1
                        val sentenceObj = ReaderSentence(
                            globalIndex = sIdx,
                            paragraphIndex = paraIdx,
                            startInParagraph = startPos,
                            endInParagraph = startPos + cleanText.length,
                            text = cleanText
                        )
                        sentences.add(sentenceObj)
                        blockSentences.add(sentenceObj)
                        sentenceRanges.add(SentenceRange(sIdx, chunkStart, chunkEnd))
                    }
                }
            }

            if (sentenceRanges.isEmpty()) continue

            for (nr in nodeRanges) {
                if (nr.rawText.isEmpty()) continue
                val overlapping = sentenceRanges.filter { it.end > nr.startInConcat && it.start < nr.endInConcat }
                if (overlapping.isEmpty()) continue

                val replacementNodes = mutableListOf<Node>()
                var localCursor = 0

                for (sr in overlapping) {
                    val overlapStartLocal = (sr.start - nr.startInConcat).coerceIn(0, nr.rawText.length)
                    val overlapEndLocal = (sr.end - nr.startInConcat).coerceIn(0, nr.rawText.length)

                    if (overlapStartLocal > localCursor) {
                        replacementNodes.add(TextNode(nr.rawText.substring(localCursor, overlapStartLocal)))
                    }
                    if (overlapEndLocal > overlapStartLocal) {
                        val piece = nr.rawText.substring(overlapStartLocal, overlapEndLocal)
                        val span = Element("span")
                            .addClass("lexi-s")
                            .attr("data-idx", sr.sentIdx.toString())
                            .text(piece)
                        if (nr.node in decorativeInitialNodes && overlapEndLocal == nr.rawText.length &&
                            piece.endsWith(DecorativeInitialSpacing.HAIR_SPACE)) {
                            span.attr(DecorativeInitialSpacing.SPEECH_GAP, "true")
                        }
                        replacementNodes.add(span)
                    }
                    localCursor = overlapEndLocal
                }

                if (localCursor < nr.rawText.length) {
                    replacementNodes.add(TextNode(nr.rawText.substring(localCursor)))
                }

                if (replacementNodes.isNotEmpty()) {
                    for (rep in replacementNodes) {
                        nr.node.before(rep)
                    }
                    nr.node.remove()
                }
            }

            if (blockSentences.isNotEmpty()) {
                val tag = blockEl.tagName().lowercase(Locale.ROOT)
                val hLevel = if (tag.startsWith("h") && tag.length == 2) tag[1].digitToIntOrNull() ?: 0 else 0
                paragraphs.add(
                    ReaderParagraph(
                        index = paraIdx++,
                        text = blockText,
                        isHeading = hLevel > 0,
                        headingLevel = hLevel,
                        sentences = blockSentences,
                        editAnchor = editAnchor
                    )
                )
                val paragraphEdit = editAnchor?.let(paragraphEditIndex::find)
                if (paragraphEdit != null && editAnchor != null) paragraphPatches.add(ParagraphPatch(blockEl,blockSentences.toList(),paragraphEdit.replaceWith,editAnchor))
                else if(editAnchor!=null) {
                    val ranges=rangeEditIndex.find(editAnchor)
                    if(ranges.isNotEmpty())rangePatches.add(Triple(blockEl,editAnchor,ranges))
                }
            }
        }
        // Finish every original text/block/sentence extraction before mutating any
        // visual paragraph. A surrounding body/div can also be a grouped block.
        val legacyWordHits=ReaderLegacyWordEdits.planReader(body,chapterHref,visualRules,bookId).toMutableList()
        paragraphPatches.forEach { patch ->
            if(patch.anchor.formatted){
                if(ReaderParagraphEdits.rewriteFormatted(patch.element,patch.anchor.original,patch.replacement))
                    patch.element.attr(ReaderParagraphEdits.EDITED,"true")
                return@forEach
            }
            val pieces = ReaderParagraphEdits.displayChunks(patch.replacement,patch.sentences.map { it.text })
            patch.element.empty().attr(ReaderParagraphEdits.EDITED,"true")
            patch.sentences.forEachIndexed { i, sentence ->
                patch.element.appendElement("span").addClass("lexi-s").attr("data-idx",sentence.globalIndex.toString())
                    .text(pieces[i])
            }
        }
        rangePatches.forEach { (element,anchor,rules) ->
            ReaderParagraphEdits.applyRanges(element,anchor,ReaderParagraphEdits.mergeLegacyRanges(element,anchor,rules,legacyWordHits))
        }
        ReaderLegacyWordEdits.apply(body,legacyWordHits)
        if (paragraphEditAnchors) ReaderParagraphEdits.clearSource(body)

        val activeVisualRules = visualRules.filter {
            it.isEnabled && it.applyToReaderText && it.findText.isNotEmpty() &&
                !ReaderParagraphEdits.isLocalRule(it)
        }
        if (activeVisualRules.isNotEmpty()) {
            PronunciationProcessor.applyReaderRulesToTextNodes(
                root = body,
                rules = activeVisualRules,
                bookId = bookId,
                protectLocationEdits = true
            )
        }

        val visibleSearch = if (captureVisualSearchText) {
            val spansById=body.select(".lexi-s[data-idx]").groupBy{it.attr("data-idx").toIntOrNull() ?: -1}
            spansById.mapValues { (_,spans) ->
                spans.joinToString("") {
                    val raw = it.wholeText()
                    if (it.hasAttr(DecorativeInitialSpacing.SPEECH_GAP) &&
                        raw.endsWith(DecorativeInitialSpacing.HAIR_SPACE)) raw.dropLast(1) else raw
                }.replace(Regex("\\s+")," ").trim()
            }
        } else emptyMap()

        body.appendChild(
            Element("script").appendChild(
                DataNode(
                    """
                    (function(){
                      window.__lexiPagedMode = false;
                      window.__lexiCurrentPage = 0;
                      window.__lexiTotalPages = 1;
                      window.__lexiLastSelectedSentIdx = -1;

                      function getPageWidth() {
                        return Math.max(1, window.innerWidth || document.documentElement.clientWidth || 1);
                      }

                      function notifyPageState() {
                        try {
                          if (window.LexiBridge && window.LexiBridge.onPageStateChanged) {
                            window.LexiBridge.onPageStateChanged(window.__lexiCurrentPage, window.__lexiTotalPages);
                          }
                        } catch (e) {}
                      }

                      window.lexiGoToPage = function(pageIdx, smooth) {
                        var pageW = getPageWidth();
                        var total = Math.max(1, window.__lexiTotalPages || 1);
                        var clamped = Math.max(0, Math.min(total - 1, pageIdx));
                        window.__lexiCurrentPage = clamped;
                        var targetX = clamped * pageW;
                        try {
                          window.scrollTo({ left: targetX, top: 0, behavior: smooth ? 'smooth' : 'auto' });
                        } catch (e) {
                          window.scrollTo(targetX, 0);
                        }
                        notifyPageState();
                      };

                      window.lexiRecalcPagination = function(jumpToPage) {
                        if (!window.__lexiPagedMode) {
                          window.__lexiCurrentPage = 0;
                          window.__lexiTotalPages = 1;
                          notifyPageState();
                          return;
                        }
                        requestAnimationFrame(function() {
                          requestAnimationFrame(function() {
                            var pageW = getPageWidth();
                            var scrollW = document.documentElement.scrollWidth || pageW;
                            var total = Math.max(1, Math.ceil(Math.max(0, scrollW - 4) / pageW));
                            window.__lexiTotalPages = total;
                            var target = 0;
                            if (jumpToPage === -1) {
                              target = total - 1;
                            } else if (typeof jumpToPage === 'number' && jumpToPage >= 0) {
                              target = Math.min(total - 1, jumpToPage);
                            } else {
                              target = Math.max(0, Math.min(total - 1, window.__lexiCurrentPage || 0));
                            }
                            window.lexiGoToPage(target, false);
                          });
                        });
                      };

                      window.lexiFlipPage = function(delta) {
                        if (!window.__lexiPagedMode) return;
                        var next = (window.__lexiCurrentPage || 0) + delta;
                        if (next < 0) {
                          if (window.LexiBridge && window.LexiBridge.onPageBoundaryReached) {
                            window.LexiBridge.onPageBoundaryReached(-1);
                          }
                        } else if (next >= (window.__lexiTotalPages || 1)) {
                          if (window.LexiBridge && window.LexiBridge.onPageBoundaryReached) {
                            window.LexiBridge.onPageBoundaryReached(1);
                          }
                        } else {
                          window.lexiGoToPage(next, false);
                        }
                      };

                      window.lexiHighlightSentence = function(idx, shouldScroll) {
                        var prev = document.querySelectorAll('.lexi-s.lexi-active');
                        for (var i = 0; i < prev.length; i++) {
                          prev[i].classList.remove('lexi-active');
                        }
                        if (idx < 0) return;
                        var targets = document.querySelectorAll('.lexi-s[data-idx="' + idx + '"]');
                        for (var j = 0; j < targets.length; j++) {
                          targets[j].classList.add('lexi-active');
                        }
                        if (shouldScroll && targets.length > 0) {
                          if (window.__lexiPagedMode) {
                            var pageW = getPageWidth();
                            var curScroll = window.scrollX || document.documentElement.scrollLeft || 0;
                            var absX = targets[0].getBoundingClientRect().left + curScroll;
                            var targetPage = Math.max(0, Math.floor(absX / pageW));
                            if (targetPage !== window.__lexiCurrentPage) {
                              window.lexiGoToPage(targetPage, false);
                            }
                          } else {
                            targets[0].scrollIntoView({ behavior: 'smooth', block: 'center' });
                          }
                        }
                      };

                      // ---- TTS word paint --------------------------------------
                      // The spoken word is a character range inside one sentence span,
                      // painted through the CSS Custom Highlight API exactly like a user
                      // highlight. No DOM nodes are wrapped and no class is added to a
                      // text node: the paginator measures layout from the DOM, and a
                      // wrapped word would move the page under the reader.
                      //
                      // Every function degrades to a no-op when CSS.highlights is
                      // missing, so an older WebView keeps its sentence highlight and
                      // nothing else.
                      window.__lexiWordPaint = null;

                      window.lexiWordPaintSupported = function() {
                        return !!(window.CSS && window.CSS.highlights && window.Highlight);
                      };

                      window.lexiWordPaintBegin = function(sentIdx) {
                        if (!(sentIdx >= 0)) { window.lexiWordPaintClear(); return; }
                        if (window.CSS && window.CSS.highlights) {
                          window.CSS.highlights.delete('lexi-tts-word');
                        }
                        window.__lexiWordPaint = { sentIdx: sentIdx, start: -1, end: -1 };
                      };

                      window.lexiWordPaintRange = function(sentIdx, start, end) {
                        var last = window.__lexiWordPaint;
                        // A repeat of the same range is ignored: an engine can report the
                        // same word twice, and repainting costs a full range rebuild.
                        if (last && last.sentIdx === sentIdx &&
                            last.start === start && last.end === end) return;
                        window.__lexiWordPaint = { sentIdx: sentIdx, start: start, end: end };
                        window.lexiRepaintWordHighlight();
                      };

                      window.lexiWordPaintClear = function() {
                        window.__lexiWordPaint = null;
                        if (window.CSS && window.CSS.highlights) {
                          window.CSS.highlights.delete('lexi-tts-word');
                        }
                      };

                      // A sentence can be wrapped in several `.lexi-s` fragments when it
                      // crosses inline formatting: an italic word, a bold phrase, a link.
                      // The paint offsets are relative to the WHOLE sentence, so applying
                      // them to each fragment on its own paints the wrong characters — a
                      // range of 40 characters lands past the end of a 6-character
                      // fragment. They are partitioned over the ordered fragments of one
                      // copy of the chapter instead.
                      //
                      // Pure: lengths in, one span per fragment out. Kept free of the DOM
                      // so the partition can be checked without a WebView.
                      window.lexiPartitionRange = function(lengths, start, end) {
                        var out = [];
                        var acc = 0;
                        for (var i = 0; i < lengths.length; i++) {
                          var len = lengths[i] || 0;
                          var s = Math.max(start, acc);
                          var e = Math.min(end, acc + len);
                          if (e > s) out.push({ index: i, from: s - acc, to: e - acc });
                          acc += len;
                        }
                        return out;
                      };

                      // The page-turn stage paints copies of the chapter, so a fragment can
                      // live in the live document or in one of those clones. Each copy is
                      // its own offset stream; mixing them would double-count characters.
                      window.lexiPaintRoot = function(span) {
                        var el = span;
                        while (el && el.nodeType === 1) {
                          if (el.getAttribute && el.getAttribute('data-lexi-clone')) return el;
                          el = el.parentNode;
                        }
                        return null;
                      };

                      window.lexiTextNodesOf = function(span) {
                        var nodes = [];
                        try {
                          var walker = document.createTreeWalker(span, NodeFilter.SHOW_TEXT, null);
                          var n;
                          while ((n = walker.nextNode())) nodes.push(n);
                        } catch (e) {}
                        return nodes;
                      };

                      // Speech and new sync maps omit only the publisher's decorative
                      // initial hair space. Keep it in the actual DOM so old highlights,
                      // selections, edit coordinates and the typography remain intact.
                      window.lexiSpeechOffsetsForNodes = function(nodes, start, end) {
                        var gapOffsets = [];
                        var offset = 0;
                        for (var i = 0; i < nodes.length; i++) {
                          var node = nodes[i];
                          var text = node.textContent || '';
                          var parent = node.parentElement;
                          if (text.endsWith('\u200a') && parent && parent.closest &&
                              parent.closest('[data-lexi-speech-initial-gap="true"]')) {
                            gapOffsets.push(offset + text.length - 1);
                          }
                          offset += text.length;
                        }
                        function rawOffset(value) {
                          for (var j = 0; j < gapOffsets.length; j++) {
                            if (gapOffsets[j] <= value) value++;
                          }
                          return value;
                        }
                        return { start: rawOffset(start), end: rawOffset(end) };
                      };

                      // One range across an ordered node list, so a word that starts in one
                      // fragment and ends in the next is a single highlight.
                      window.lexiRangeAcrossNodes = function(nodes, from, to) {
                        if (!nodes || nodes.length === 0 || !(to > from)) return null;
                        function locate(target) {
                          var acc = 0;
                          for (var i = 0; i < nodes.length; i++) {
                            var len = nodes[i].textContent.length;
                            if (target <= acc + len) return { node: nodes[i], offset: target - acc };
                            acc += len;
                          }
                          var last = nodes[nodes.length - 1];
                          return { node: last, offset: last.textContent.length };
                        }
                        var a = locate(from);
                        var b = locate(to);
                        if (!a || !b) return null;
                        try {
                          var range = document.createRange();
                          range.setStart(a.node, Math.max(0, Math.min(a.offset, a.node.textContent.length)));
                          range.setEnd(b.node, Math.max(0, Math.min(b.offset, b.node.textContent.length)));
                          return range;
                        } catch (e) {
                          return null;
                        }
                      };

                      window.lexiRepaintWordHighlight = function() {
                        if (!window.lexiWordPaintSupported()) return;
                        var state = window.__lexiWordPaint;
                        if (!state || state.start < 0 || state.end <= state.start) {
                          window.CSS.highlights.delete('lexi-tts-word');
                          return;
                        }
                        var spans = document.querySelectorAll('.lexi-s[data-idx="' + state.sentIdx + '"]');
                        var roots = [];
                        var groups = [];
                        for (var i = 0; i < spans.length; i++) {
                          var span = spans[i];
                          // A neighbouring chapter's clone carries its own data-idx
                          // numbering; painting this chapter's word on it would light the
                          // wrong line on the page being turned to.
                          if (span.closest && span.closest('[data-lexi-clone^="neighbor-"]')) continue;
                          var root = window.lexiPaintRoot(span);
                          var at = roots.indexOf(root);
                          if (at < 0) {
                            roots.push(root);
                            groups.push([]);
                            at = groups.length - 1;
                          }
                          groups[at].push(span);
                        }
                        var hl = new Highlight();
                        var count = 0;
                        for (var g = 0; g < groups.length; g++) {
                          var nodes = [];
                          var spanStart = [];
                          var spanLen = [];
                          var offset = 0;
                          for (var s = 0; s < groups[g].length; s++) {
                            var textNodes = window.lexiTextNodesOf(groups[g][s]);
                            var len = 0;
                            for (var t = 0; t < textNodes.length; t++) {
                              nodes.push(textNodes[t]);
                              len += textNodes[t].textContent.length;
                            }
                            spanStart.push(offset);
                            spanLen.push(len);
                            offset += len;
                          }
                          if (nodes.length === 0) continue;
                          var speechRange = window.lexiSpeechOffsetsForNodes(nodes, state.start, state.end);
                          var parts = window.lexiPartitionRange(spanLen, speechRange.start, speechRange.end);
                          for (var p = 0; p < parts.length; p++) {
                            var from = spanStart[parts[p].index] + parts[p].from;
                            var to = spanStart[parts[p].index] + parts[p].to;
                            var range = window.lexiRangeAcrossNodes(nodes, from, to);
                            if (range) { hl.add(range); count++; }
                          }
                        }
                        if (count === 0) {
                          window.CSS.highlights.delete('lexi-tts-word');
                          return;
                        }
                        window.CSS.highlights.set('lexi-tts-word', hl);
                      };

                      // ---- user highlights -------------------------------------
                      // A highlight is a character range inside one sentence span, not
                      // the whole span: selecting a word must not paint the line. Ranges
                      // go through the CSS Custom Highlight API so the DOM is never
                      // touched, which keeps pagination and TTS spans intact.
                      window.__lexiHighlightRanges = [];

                      window.lexiTextOffsetWithin = function(span, node, offset) {
                        try {
                          var walker = document.createTreeWalker(span, NodeFilter.SHOW_TEXT, null);
                          var total = 0, n;
                          while ((n = walker.nextNode())) {
                            if (n === node) return total + offset;
                            total += n.textContent.length;
                          }
                        } catch (e) {}
                        return -1;
                      };

                      window.lexiRangeWithin = function(span, start, end, word) {
                        try {
                          var nodes = [];
                          var walker = document.createTreeWalker(span, NodeFilter.SHOW_TEXT, null);
                          var n;
                          while ((n = walker.nextNode())) nodes.push(n);
                          if (nodes.length === 0) return null;

                          function locate(target) {
                            var acc = 0;
                            for (var i = 0; i < nodes.length; i++) {
                              var len = nodes[i].textContent.length;
                              if (target <= acc + len) return { node: nodes[i], offset: target - acc };
                              acc += len;
                            }
                            var last = nodes[nodes.length - 1];
                            return { node: last, offset: last.textContent.length };
                          }

                          var s = start, e = end;
                          if (!(e > s)) {
                            if (!word) return null;
                            var full = span.textContent || '';
                            var at = full.indexOf(word);
                            if (at < 0) return null;
                            s = at;
                            e = at + word.length;
                          }
                          var a = locate(s), b = locate(e);
                          if (!a || !b) return null;
                          var range = document.createRange();
                          range.setStart(a.node, Math.max(0, Math.min(a.offset, a.node.textContent.length)));
                          range.setEnd(b.node, Math.max(0, Math.min(b.offset, b.node.textContent.length)));
                          return range;
                        } catch (err) {
                          return null;
                        }
                      };

                      window.lexiApplyUserHighlights = function(items) {
                        var existing = document.querySelectorAll('.lexi-s.lexi-user-hl');
                        for (var i = 0; i < existing.length; i++) {
                          existing[i].classList.remove('lexi-user-hl');
                          existing[i].style.backgroundColor = '';
                          existing[i].removeAttribute('data-lexi-annotation');
                          existing[i].style.removeProperty('--lexi-user-annotation-color');
                        }
                        window.__lexiHighlightRanges = [];
                        if (window.CSS && CSS.highlights) {
                          Array.from(CSS.highlights.keys()).forEach(function(key) {
                            if (key.indexOf('lexi-hl-') === 0) CSS.highlights.delete(key);
                          });
                        }
                        if (!Array.isArray(items) || items.length === 0) return;

                        var supported = !!(window.CSS && CSS.highlights && window.Highlight);
                        var groups = {};
                        function annotationColor(item) {
                          var color = String(item.colorHex || '#FFEB3B');
                          return /^#[0-9A-Fa-f]{6}$/.test(color) ? color : '#FFEB3B';
                        }
                        function annotationStyle(item) {
                          var style = String(item.style || 'FILL').toUpperCase();
                          return /^(FILL|UNDERLINE|STRIKE|WAVY)$/.test(style) ? style : 'FILL';
                        }
                        function annotationKey(item) {
                          var style=annotationStyle(item);
                          return 'lexi-hl-' + annotationColor(item).replace('#','') + (style === 'FILL' ? '' : '-' + style.toLowerCase());
                        }
                        function annotationDeclaration(color, style) {
                          if (style === 'UNDERLINE') return 'text-decoration: underline solid ' + color + ';';
                          if (style === 'STRIKE') return 'text-decoration: line-through solid ' + color + ';';
                          if (style === 'WAVY') return 'text-decoration: underline wavy ' + color + ';';
                          return 'background-color: ' + color + ';';
                        }
                        for (var k = 0; k < items.length; k++) {
                          var item = items[k];
                          var spans = document.querySelectorAll('.lexi-s[data-idx="' + item.sentenceIndex + '"]');
                          for (var s2 = 0; s2 < spans.length; s2++) {
                            if (!supported) {
                              // Older WebView: fall back to the sentence, which is the
                              // behaviour this replaces.
                              spans[s2].classList.add('lexi-user-hl');
                              if (annotationStyle(item) === 'FILL') spans[s2].style.backgroundColor = annotationColor(item) + '66';
                              else {
                                spans[s2].setAttribute('data-lexi-annotation', annotationStyle(item));
                                spans[s2].style.setProperty('--lexi-user-annotation-color', annotationColor(item));
                              }
                              continue;
                            }
                            var range = window.lexiRangeWithin(spans[s2], item.startOffset, item.endOffset, item.word);
                            if (!range) continue;
                            var key = annotationKey(item);
                            if (!groups[key]) groups[key] = { color: annotationColor(item), style: annotationStyle(item), hl: new Highlight() };
                            groups[key].hl.add(range);
                            window.__lexiHighlightRanges.push({ range: range, id: item.id, colorHex: item.colorHex });
                          }
                        }
                        // "Highlight all <word> in this book": every other occurrence
                        // in this chapter carries the same note. Occurrences are found
                        // per span so each one becomes its own range.
                        if (supported) {
                          for (var w = 0; w < items.length; w++) {
                            var allItem = items[w];
                            if (!allItem.highlightAll || !allItem.word) continue;
                            var allKey = annotationKey(allItem);
                            if (!groups[allKey]) groups[allKey] = { color: annotationColor(allItem), style: annotationStyle(allItem), hl: new Highlight() };
                            var everySpan = document.querySelectorAll('.lexi-s');
                            for (var q = 0; q < everySpan.length; q++) {
                              var text = everySpan[q].textContent || '';
                              var from = 0, at;
                              while ((at = text.indexOf(allItem.word, from)) >= 0) {
                                var hit = window.lexiRangeWithin(everySpan[q], at, at + allItem.word.length, allItem.word);
                                if (hit) {
                                  groups[allKey].hl.add(hit);
                                  window.__lexiHighlightRanges.push({ range: hit, id: allItem.id, colorHex: allItem.colorHex });
                                }
                                from = at + allItem.word.length;
                              }
                            }
                          }
                        }

                        Object.keys(groups).forEach(function(key) {
                          CSS.highlights.set(key, groups[key].hl);
                          var styleId = 'lexi-style-' + key;
                          if (!document.getElementById(styleId)) {
                            var st = document.createElement('style');
                            st.id = styleId;
                            st.textContent = '::highlight(' + key + ') { ' + annotationDeclaration(groups[key].color, groups[key].style) + ' }';
                            (document.head || document.documentElement).appendChild(st);
                          }
                        });
                      };

                      // Location edits are already materialized on untouched source in Kotlin.
                      // Keep the JS contract for existing WebView initialization, without replaying edits.
                      window.lexiApplyAnchoredTerms = function(terms) {};

                      // Tapping a highlight opens its note. The ranges are plain objects,
                      // so hit-testing is done against the stored range list.
                      document.addEventListener('click', function(ev) {
                        try {
                          if (!window.__lexiHighlightRanges || window.__lexiHighlightRanges.length === 0) return;
                          var sel = window.getSelection ? window.getSelection() : null;
                          if (sel && sel.toString && sel.toString().trim().length > 0) return;
                          var caret = document.caretRangeFromPoint
                            ? document.caretRangeFromPoint(ev.clientX, ev.clientY)
                            : null;
                          if (!caret) return;
                          for (var i = 0; i < window.__lexiHighlightRanges.length; i++) {
                            var entry = window.__lexiHighlightRanges[i];
                            var r = entry.range;
                            if (!r.isPointInRange(caret.startContainer, caret.startOffset)) continue;
                            // caretRangeFromPoint snaps to the nearest text, so a tap
                            // in the margin still lands "inside" the range. Require the
                            // point to be over the painted highlight itself.
                            var painted = r.getClientRects ? r.getClientRects() : null;
                            var overHighlight = false;
                            if (painted) {
                              for (var q = 0; q < painted.length; q++) {
                                var box = painted[q];
                                if (ev.clientX >= box.left - 2 && ev.clientX <= box.right + 2 &&
                                    ev.clientY >= box.top - 2 && ev.clientY <= box.bottom + 2) {
                                  overHighlight = true;
                                  break;
                                }
                              }
                            }
                            if (!overHighlight) continue;
                            {
                              if (window.LexiBridge && window.LexiBridge.onHighlightTapped) {
                                window.LexiBridge.onHighlightTapped(String(entry.id));
                              }
                              ev.preventDefault();
                              ev.stopPropagation();
                              return;
                            }
                          }
                        } catch (e) {}
                      }, true);

                      window.lexiGetVisibleSentenceIndex = function() {
                        var spans = document.querySelectorAll('.lexi-s');
                        var vw = getPageWidth();
                        var vh = window.innerHeight || document.documentElement.clientHeight || 1;
                        for (var i = 0; i < spans.length; i++) {
                          var rect = spans[i].getBoundingClientRect();
                          if (rect.width > 0 && rect.height > 0 && rect.left >= -10 && rect.left < vw && rect.top >= 0 && rect.top < vh) {
                            var idx = parseInt(spans[i].getAttribute('data-idx'), 10);
                            if (!isNaN(idx)) return idx;
                          }
                        }
                        return 0;
                      };

                      window.lexiScrollToAnchor = function(anchorId) {
                        if (!anchorId) return;
                        var anchor = document.getElementById(anchorId) || (document.getElementsByName ? document.getElementsByName(anchorId)[0] : null);
                        if (anchor) {
                          if (window.__lexiPagedMode) {
                            var pW = getPageWidth();
                            var cS = window.scrollX || document.documentElement.scrollLeft || 0;
                            var aX = anchor.getBoundingClientRect().left + cS;
                            window.lexiGoToPage(Math.max(0, Math.floor(aX / pW)), false);
                          } else {
                            anchor.scrollIntoView({ behavior: 'smooth', block: 'start' });
                          }
                        }
                      };

                      window.lexiReaderTapZone = function(x,y,width,height) {
                        if (!isFinite(x) || !isFinite(y) || !(width>0) || !(height>0)) return 4;
                        var col = Math.max(0, Math.min(2, Math.floor(x * 3 / width)));
                        var row = Math.max(0, Math.min(2, Math.floor(y * 3 / height)));
                        return row * 3 + col;
                      };
                      (function() {
                        var MAX_NOTE_CHARS = 2400;
                        function getAttr(el, name) {
                          return (el && el.getAttribute) ? (el.getAttribute(name) || '') : '';
                        }
                        function getTypeTokens(el) {
                          if (!el || el.nodeType !== 1) return [];
                          var out = [];
                          var epubType = getAttr(el, 'epub:type');
                          if (!epubType && el.getAttributeNS) {
                            try { epubType = el.getAttributeNS('http://www.idpf.org/2007/ops', 'type') || ''; } catch (e0) {}
                          }
                          var role = getAttr(el, 'role');
                          var combined = (epubType + ' ' + role).toLowerCase().trim();
                          if (combined) {
                            var parts = combined.split(/\s+/);
                            for (var i = 0; i < parts.length; i++) {
                              if (parts[i]) out.push(parts[i]);
                            }
                          }
                          return out;
                        }
                        function hasToken(tokens, list) {
                          for (var i = 0; i < tokens.length; i++) {
                            if (list.indexOf(tokens[i]) >= 0) return true;
                          }
                          return false;
                        }
                        function getClassTokens(el) {
                          var cls = getAttr(el, 'class').toLowerCase().trim();
                          return cls ? cls.split(/\s+/) : [];
                        }
                        function isInTocOrNav(el) {
                          var cur = el;
                          while (cur && cur.nodeType === 1) {
                            var tag = (cur.tagName || '').toUpperCase();
                            if (tag === 'NAV') return true;
                            var toks = getTypeTokens(cur);
                            if (hasToken(toks, ['toc', 'doc-toc', 'landmarks', 'page-list'])) return true;
                            var cls = getClassTokens(cur);
                            if (cls.indexOf('toc') >= 0 || cls.indexOf('table-of-contents') >= 0) return true;
                            cur = cur.parentNode;
                          }
                          return false;
                        }
                        function isNoteContainerHint(el) {
                          if (!el || el.nodeType !== 1) return false;
                          var tag = (el.tagName || '').toUpperCase();
                          if (tag === 'NAV') return false;
                          var toks = getTypeTokens(el);
                          if (hasToken(toks, ['footnote', 'endnote', 'rearnote', 'footnotes', 'endnotes', 'rearnotes', 'doc-footnote', 'doc-endnote', 'doc-endnotes', 'doc-rearnote'])) return true;
                          var cls = getClassTokens(el);
                          var noteCls = ['footnote', 'footnotes', 'endnote', 'endnotes', 'rearnote', 'rearnotes', 'footnotetext', 'endnotetext', 'fn', 'note-text', 'footnote-item', 'endnote-item'];
                          for (var i = 0; i < cls.length; i++) {
                            if (noteCls.indexOf(cls[i]) >= 0 || /^(?:fn|en|footnote|endnote|rearnote)(?:[_-]?\d+)?$/.test(cls[i])) return true;
                          }
                          var id = getAttr(el, 'id').toLowerCase();
                          if (id && /^(?:fn|en|footnote|endnote|rearnote)[_-]?\d+[a-z0-9_-]*$/.test(id)) return true;
                          if (tag === 'ASIDE' && (hasToken(toks, ['note']) || cls.indexOf('note') >= 0)) return true;
                          return false;
                        }
                        function isSingleNoteBlockHint(el) {
                          if (!el || el.nodeType !== 1) return false;
                          var tag = (el.tagName || '').toUpperCase();
                          if (tag === 'BODY' || tag === 'HTML' || tag === 'NAV') return false;
                          var toks = getTypeTokens(el);
                          if (hasToken(toks, ['footnote', 'endnote', 'rearnote', 'doc-footnote', 'doc-endnote', 'doc-rearnote'])) return true;
                          var cls = getClassTokens(el);
                          var itemCls = ['footnote', 'endnote', 'rearnote', 'footnotetext', 'endnotetext', 'fn', 'note-text', 'footnote-item', 'endnote-item'];
                          for (var i = 0; i < cls.length; i++) {
                            if (itemCls.indexOf(cls[i]) >= 0 || /^(?:fn|en|footnote|endnote|rearnote)[_-]?\d+$/.test(cls[i])) return true;
                          }
                          var id = getAttr(el, 'id').toLowerCase();
                          if (id && /^(?:fn|en|footnote|endnote|rearnote)[_-]?\d+[a-z0-9_-]*$/.test(id)) return true;
                          return false;
                        }
                        function findEnclosingBlock(el) {
                          var cur = el;
                          var inlineTags = { A: 1, SPAN: 1, SUP: 1, SUB: 1, EM: 1, STRONG: 1, I: 1, B: 1, SMALL: 1, FONT: 1, LABEL: 1, ABBR: 1, CITE: 1, Q: 1 };
                          while (cur && cur.nodeType === 1) {
                            var tag = (cur.tagName || '').toUpperCase();
                            if (!inlineTags[tag]) return cur;
                            cur = cur.parentNode;
                          }
                          return el;
                        }
                        function isInsideNoteBlock(el) {
                          var block = findEnclosingBlock(el ? el.parentNode : null);
                          var cur = block;
                          while (cur && cur.nodeType === 1 && cur !== document.body) {
                            if (isNoteContainerHint(cur)) return cur;
                            cur = cur.parentNode;
                          }
                          return null;
                        }
                        function decodeSafe(str) {
                          try { return decodeURIComponent(str); } catch (e) { return str; }
                        }
                        function findTargetById(id) {
                          if (!id) return null;
                          var el = document.getElementById ? document.getElementById(id) : null;
                          if (el) return el;
                          if (document.getElementsByName) {
                            var byName = document.getElementsByName(id);
                            if (byName && byName.length > 0) return byName[0];
                          }
                          return null;
                        }
                        function resolveNoteBlockForTarget(target) {
                          if (!target || target.nodeType !== 1) return null;
                          var cur = target;
                          var blockTags = { ASIDE: 1, LI: 1, P: 1, DD: 1, DIV: 1, SECTION: 1, BLOCKQUOTE: 1, ARTICLE: 1, FOOTER: 1 };
                          var inlineTags = { A: 1, SPAN: 1, SUP: 1, SUB: 1, EM: 1, STRONG: 1, I: 1, B: 1, SMALL: 1 };
                          var tag = (cur.tagName || '').toUpperCase();
                          if (inlineTags[tag]) {
                            cur = findEnclosingBlock(cur.parentNode);
                          }
                          var candidate = cur;
                          while (cur && cur.nodeType === 1 && cur !== document.body) {
                            var cTag = (cur.tagName || '').toUpperCase();
                            if (cTag === 'ASIDE' || cTag === 'LI' || cTag === 'DD' || cTag === 'P') {
                              candidate = cur;
                              break;
                            }
                            if (blockTags[cTag] && isSingleNoteBlockHint(cur)) {
                              candidate = cur;
                              break;
                            }
                            if (cTag === 'DIV' && cur.children && cur.children.length <= 4) {
                              candidate = cur;
                              break;
                            }
                            cur = cur.parentNode;
                          }
                          return candidate;
                        }
                        function isTargetCredibleNote(target, noteBlock, markerText) {
                          if (!target || !noteBlock || noteBlock === document.body) return false;
                          var p = noteBlock;
                          while (p && p.nodeType === 1 && p !== document.body) {
                            if (isNoteContainerHint(p)) return true;
                            p = p.parentNode;
                          }
                          var txt = (noteBlock.textContent || '').trim();
                          if (!txt || txt.length > 6000) return false;
                          if (markerText) {
                            var cleanMarker = markerText.replace(/[\[\]()]/g, '').trim();
                            if (cleanMarker && txt.indexOf(cleanMarker) === 0) {
                              var bTag = (noteBlock.tagName || '').toUpperCase();
                              if (bTag === 'LI' || bTag === 'ASIDE' || bTag === 'DD' || (bTag === 'P' && txt.length < 1800)) {
                                return true;
                              }
                            }
                          }
                          return false;
                        }
                        function isUnambiguousBacklinkElement(a) {
                          if (!a || a.nodeType !== 1) return false;
                          var toks = getTypeTokens(a);
                          if (hasToken(toks, ['backlink', 'doc-backlink'])) return true;
                          var cls = getClassTokens(a);
                          for (var i = 0; i < cls.length; i++) {
                            if (cls[i] === 'backlink' || cls[i] === 'footnote-back' || cls[i] === 'footnote-backref' || cls[i] === 'reversefootnote' || cls[i] === 'fnback') return true;
                          }
                          var t = (a.textContent || '').replace(/[\ufe0e\ufe0f]/g, '').trim();
                          if (/^(?:\u21a9|\u2191|\u2190|\^|\[?\u21a9\]?|back|return)$/i.test(t)) return true;
                          return false;
                        }
                        function extractNoteDetails(noteBlock, fallbackTitle) {
                          var isComplex = false;
                          if (noteBlock && noteBlock.querySelector) {
                            if (noteBlock.querySelector('table, svg, audio, video, math')) isComplex = true;
                            var imgs = noteBlock.querySelectorAll('img');
                            if (imgs && imgs.length > 0) isComplex = true;
                          }
                          var parts = [];
                          var totalLen = 0;
                          var truncated = false;
                          function walk(node, isFirstBlock) {
                            if (!node || truncated) return;
                            if (node.nodeType === 3) {
                              var raw = (node.textContent || '').replace(/\s+/g, ' ');
                              if (raw) {
                                parts.push(raw);
                                totalLen += raw.length;
                              }
                              return;
                            }
                            if (node.nodeType !== 1) return;
                            var tag = (node.tagName || '').toUpperCase();
                            if (tag === 'SCRIPT' || tag === 'STYLE') return;
                            if (tag === 'A' && isUnambiguousBacklinkElement(node)) return;
                            if (tag === 'BR') {
                              parts.push('\n');
                              return;
                            }
                            var isBlock = (tag === 'P' || tag === 'DIV' || tag === 'LI' || tag === 'BLOCKQUOTE' || tag === 'PRE');
                            if (isBlock && !isFirstBlock && parts.length > 0) {
                              parts.push('\n\n');
                            }
                            var kids = node.childNodes || [];
                            for (var i = 0; i < kids.length; i++) {
                              walk(kids[i], false);
                              if (totalLen > MAX_NOTE_CHARS + 200) {
                                truncated = true;
                                break;
                              }
                            }
                          }
                          walk(noteBlock, true);
                          var joined = parts.join('').replace(/[ \t]+\n/g, '\n').replace(/\n[ \t]+/g, '\n').replace(/[ \t]{2,}/g, ' ').replace(/\n{3,}/g, '\n\n').trim();
                          if (joined.length > MAX_NOTE_CHARS) {
                            joined = joined.substring(0, MAX_NOTE_CHARS).replace(/\s+\S*$/, '').trim() + '\u2026';
                            truncated = true;
                          }
                          var cleanLabel = (fallbackTitle || '').trim();
                          if (!cleanLabel) cleanLabel = 'Footnote';
                          else if (/^\d{1,4}$/.test(cleanLabel)) cleanLabel = 'Note ' + cleanLabel;
                          else cleanLabel = 'Note ' + cleanLabel;
                          return {
                            label: cleanLabel,
                            bodyText: joined,
                            isTruncated: truncated,
                            isComplex: isComplex || (joined.length === 0)
                          };
                        }
                        function hasPlausibleNoteMarker(link) {
                          var txt = (link.textContent || '').replace(/\s+/g, ' ').trim();
                          if (!txt || txt.length > 12) return false;
                          var markerShape = /^(?:\[?\d{1,4}\]?|\(\d{1,4}\)|[*†‡§¶#]+|[ivxlcdm]{1,5}\)?|[a-z]\))$/i.test(txt);
                          var tag = (link.tagName || '').toUpperCase();
                          var parent = link.parentNode && link.parentNode.nodeType === 1 ? link.parentNode : null;
                          var pTag = parent ? (parent.tagName || '').toUpperCase() : '';
                          var isSupTag = (tag === 'SUP' || pTag === 'SUP');
                          var childSup = !!(link.querySelector && link.querySelector('sup'));
                          if (isSupTag || childSup) return true;
                          if (window.getComputedStyle) {
                            try {
                              var cs = window.getComputedStyle(link);
                              if (cs && cs.verticalAlign === 'super') return true;
                              if (parent) {
                                var pcs = window.getComputedStyle(parent);
                                var fs = parseFloat(cs.fontSize);
                                var pfs = parseFloat(pcs.fontSize);
                                if (isFinite(fs) && isFinite(pfs) && pfs > 0 && fs < pfs * 0.88) return true;
                              }
                            } catch (e1) {}
                          }
                          return markerShape && /^[\[(*†‡§¶#]/.test(txt);
                        }
                        window.lexiClassifyLocalLink = function(link, href, resolvedHref) {
                          if (!link) return { kind: 'none' };
                          var raw = (href || '').trim();
                          if (!raw || raw.indexOf('javascript:') === 0) return { kind: 'none' };
                          var resolved = (resolvedHref || raw).trim();
                          // loadDataWithBaseURL uses the EPUB directory, not the XHTML
                          // filename. Keep a local fragment local for native footnote routing.
                          var noteHref = raw.indexOf('#') === 0 ? raw : (resolved || raw);
                          var hashPos = raw.indexOf('#');
                          var rawPath = hashPos >= 0 ? raw.substring(0, hashPos) : raw;
                          var rawFrag = hashPos >= 0 ? decodeSafe(raw.substring(hashPos + 1).trim()) : '';
                          var isSameDocHashOnly = raw.indexOf('#') === 0;
                          if (!isSameDocHashOnly && window.location && window.location.href) {
                            var baseNoHash = window.location.href.split('#')[0];
                            var resNoHash = resolved.split('#')[0];
                            if (baseNoHash && resNoHash && baseNoHash === resNoHash) isSameDocHashOnly = true;
                          }
                          var linkToks = getTypeTokens(link);
                          var parentToks = link.parentNode ? getTypeTokens(link.parentNode) : [];
                          var hasStrongNoteref = hasToken(linkToks, ['noteref', 'doc-noteref']) || hasToken(parentToks, ['noteref', 'doc-noteref']);
                          var hasExplicitBacklink = hasToken(linkToks, ['backlink', 'doc-backlink']) || hasToken(parentToks, ['backlink', 'doc-backlink']);
                          var enclosingNoteBlock = isInsideNoteBlock(link);
                          if (!hasStrongNoteref && hasExplicitBacklink) {
                            return { kind: 'noteBacklink', rawHref: noteHref, targetAnchor: rawFrag };
                          }
                          if (!hasStrongNoteref && enclosingNoteBlock) {
                            var targetOut = isSameDocHashOnly && rawFrag ? findTargetById(rawFrag) : null;
                            var targetOutInNote = targetOut ? isInsideNoteBlock(targetOut) : false;
                            var aria = (getAttr(link, 'aria-label') + ' ' + getAttr(link, 'title')).toLowerCase();
                            var credibleReturn = isUnambiguousBacklinkElement(link) || /\b(?:back|return)\b/.test(aria) ||
                              (/^\s*\[?\d{1,4}\]?\s*$/.test(link.textContent || '') && !targetOutInNote);
                            if (credibleReturn && !targetOutInNote) {
                              return { kind: 'noteBacklink', rawHref: noteHref, targetAnchor: rawFrag };
                            }
                            return { kind: 'internal', rawHref: resolved || raw, targetAnchor: rawFrag };
                          }
                          if (isInTocOrNav(link)) {
                            return { kind: 'internal', rawHref: resolved || raw, targetAnchor: rawFrag };
                          }
                          var linkText = (link.textContent || '').replace(/\s+/g, ' ').trim();
                          var hasMarker = hasPlausibleNoteMarker(link);
                          if (isSameDocHashOnly) {
                            if (!rawFrag) return { kind: 'internal', rawHref: resolved || raw, targetAnchor: '' };
                            var targetEl = findTargetById(rawFrag);
                            var noteBlock = targetEl ? resolveNoteBlockForTarget(targetEl) : null;
                            var credibleTarget = isTargetCredibleNote(targetEl, noteBlock, linkText);
                            if ((hasStrongNoteref && noteBlock) || (hasMarker && credibleTarget)) {
                              var details = extractNoteDetails(noteBlock, linkText);
                              var originSpan = link.closest ? link.closest('.lexi-s') : null;
                              var originSent = originSpan ? parseInt(originSpan.getAttribute('data-idx'), 10) : -1;
                              return {
                                kind: 'note',
                                sameDocResolved: true,
                                sameDocFound: true,
                                label: details.label,
                                bodyText: details.bodyText,
                                isTruncated: details.isTruncated,
                                isComplex: details.isComplex,
                                rawHref: noteHref,
                                targetAnchor: rawFrag,
                                originAnchorId: getAttr(link, 'id') || (link.parentNode && getAttr(link.parentNode, 'id')) || '',
                                originSentenceIndex: isNaN(originSent) ? -1 : originSent
                              };
                            }
                            return { kind: 'internal', rawHref: resolved || raw, targetAnchor: rawFrag };
                          }
                          var fragNoteHint = /(?:^|[_-])(?:fn|en|note|footnote|endnote|rearnote)\d*/i.test(rawFrag);
                          var pathNoteHint = /(?:footnote|endnote|rearnote|notes)/i.test(rawPath);
                          if (hasStrongNoteref || (hasMarker && (fragNoteHint || pathNoteHint))) {
                            var originSpan2 = link.closest ? link.closest('.lexi-s') : null;
                            var originSent2 = originSpan2 ? parseInt(originSpan2.getAttribute('data-idx'), 10) : -1;
                            return {
                              kind: 'note',
                              sameDocResolved: false,
                              sameDocFound: false,
                              label: (linkText && /^\d{1,4}$/.test(linkText)) ? ('Note ' + linkText) : (linkText ? ('Note ' + linkText) : 'Endnote'),
                              bodyText: '',
                              isTruncated: false,
                              isComplex: false,
                              rawHref: resolved || raw,
                              targetAnchor: rawFrag,
                              originAnchorId: getAttr(link, 'id') || (link.parentNode && getAttr(link.parentNode, 'id')) || '',
                              originSentenceIndex: isNaN(originSent2) ? -1 : originSent2
                            };
                          }
                          return { kind: 'internal', rawHref: resolved || raw, targetAnchor: rawFrag };
                        };
                      })();
                      document.addEventListener('click', function(ev) {
                        try {
                          if (ev.target && ev.target.closest && ev.target.closest('#lexi-turn-stage, .lexi-clone')) return;
                          var selText = window.getSelection ? window.getSelection().toString().trim() : '';
                          if (selText.length > 0) return;
                          var link = ev.target && ev.target.closest ? ev.target.closest('a') : null;
                          if (link && (link.hasAttribute('href') || link.hasAttribute('xlink:href'))) {
                            var href = (link.getAttribute('href') || link.getAttribute('xlink:href') || '').trim();
                            var resolvedHref = (typeof link.href === 'string' && link.href.length > 0) ? link.href : href;
                            if (href.indexOf('http://') === 0 || href.indexOf('https://') === 0) {
                              if (href.indexOf('${ASSET_BASE_URL}') !== 0) {
                                ev.preventDefault();
                                ev.stopPropagation();
                                if (window.LexiBridge && window.LexiBridge.onExternalLinkClicked) {
                                  window.LexiBridge.onExternalLinkClicked(href);
                                }
                                return;
                              }
                            }
                            if (href.length > 0 && href.indexOf('javascript:') !== 0) {
                              var action = window.lexiClassifyLocalLink ? window.lexiClassifyLocalLink(link, href, resolvedHref) : null;
                              if (action && action.kind === 'note' && window.LexiBridge && window.LexiBridge.onFootnoteLinkClicked) {
                                ev.preventDefault();
                                ev.stopPropagation();
                                window.LexiBridge.onFootnoteLinkClicked(JSON.stringify(action));
                                return;
                              }
                              if (action && action.kind === 'noteBacklink' && window.LexiBridge && window.LexiBridge.onFootnoteBacklinkClicked) {
                                ev.preventDefault();
                                ev.stopPropagation();
                                window.LexiBridge.onFootnoteBacklinkClicked(action.rawHref || resolvedHref || href);
                                return;
                              }
                              if (href.indexOf('#') === 0) {
                                ev.preventDefault();
                                ev.stopPropagation();
                                if (href.length > 1) {
                                  window.lexiScrollToAnchor && window.lexiScrollToAnchor(href.substring(1));
                                }
                                return;
                              }
                              ev.preventDefault();
                              ev.stopPropagation();
                              if (window.LexiBridge && window.LexiBridge.onInternalLinkClicked) {
                                window.LexiBridge.onInternalLinkClicked(resolvedHref || href);
                              }
                              return;
                            }
                          }
                          // Paged WebView translates its body for each page. Its click
                          // coordinates can be synthetic (0,0). Signal an eligible content
                          // click only; Android classifies the actual physical touch.
                          if (window.__lexiCustomTapZones && window.LexiBridge &&
                              window.LexiBridge.onPagedSurfaceTapped) {
                            window.LexiBridge.onPagedSurfaceTapped();
                            return;
                          }
                          if (window.__lexiCustomTapZones && window.LexiBridge && window.LexiBridge.onReaderTapZone) {
                            var zWidth = Math.max(1, window.innerWidth || document.documentElement.clientWidth || 1);
                            var zHeight = Math.max(1, window.innerHeight || document.documentElement.clientHeight || 1);
                            window.LexiBridge.onReaderTapZone(window.lexiReaderTapZone(ev.clientX, ev.clientY, zWidth, zHeight));
                            return;
                          }
                          // No tap zones. Every tap is a centre tap: it toggles the
                          // reader chrome. Pages turn by swiping (handled natively in
                          // EpubWebView) and by the arrows in the player bar, so a tap
                          // never has to guess which third of the screen it landed in.
                          var span = ev.target && ev.target.closest ? ev.target.closest('.lexi-s') : null;
                          var sentIdx = -1;
                          if (span) {
                            var parsed = parseInt(span.getAttribute('data-idx'), 10);
                            if (!isNaN(parsed) && parsed >= 0) {
                              sentIdx = parsed;
                            }
                          }
                          if (sentIdx >= 0 && window.LexiBridge && window.LexiBridge.onSentenceTapped) {
                            window.LexiBridge.onSentenceTapped(sentIdx);
                          } else if (window.LexiBridge && window.LexiBridge.onCenterTapped) {
                            window.LexiBridge.onCenterTapped();
                          }
                        } catch (e) {}
                        });
var lexiSelTimer = null;
var lexiHadSelection = false;
var lexiEmitSelection = function() {
  try {
    var selection = window.getSelection ? window.getSelection() : null;
    var sel = selection ? selection.toString().trim() : '';
    if (sel.length > 0 && selection && selection.rangeCount > 0) {
      var range = selection.getRangeAt(0);
      var vv = window.visualViewport || null;
      var vvLeft = (vv && isFinite(vv.offsetLeft)) ? vv.offsetLeft : 0;
      var vvTop = (vv && isFinite(vv.offsetTop)) ? vv.offsetTop : 0;
      var vw = Math.max(1, (vv && vv.width) || window.innerWidth || document.documentElement.clientWidth || 1);
      var vh = Math.max(1, (vv && vv.height) || window.innerHeight || document.documentElement.clientHeight || 1);
      var pickVisibleRect = function(r) {
        var rawRects = r.getClientRects ? r.getClientRects() : null;
        var vis = [];
        if (rawRects && rawRects.length > 0) {
          for (var ri = 0; ri < rawRects.length; ri++) {
            var cr = rawRects[ri];
            if (!cr || cr.width <= 0.5 || cr.height <= 0.5) continue;
            var l = cr.left - vvLeft;
            var t = cr.top - vvTop;
            var rt = cr.right - vvLeft;
            var bt = cr.bottom - vvTop;
            if (rt <= 0 || l >= vw || bt <= 0 || t >= vh) continue;
            vis.push({
              left: Math.max(0, l),
              top: Math.max(0, t),
              right: Math.min(vw, rt),
              bottom: Math.min(vh, bt),
              height: Math.max(1, Math.min(vh, bt) - Math.max(0, t))
            });
          }
        }
        if (vis.length > 0) {
          var first = vis[0];
          var firstMidY = (first.top + first.bottom) / 2;
          var lineTol = Math.max(6, first.height * 0.65);
          var outL = first.left, outT = first.top, outR = first.right, outB = first.bottom;
          for (var vi = 1; vi < vis.length; vi++) {
            var c = vis[vi];
            var cMidY = (c.top + c.bottom) / 2;
            if (Math.abs(cMidY - firstMidY) <= lineTol && Math.abs(c.left - outL) < vw * 0.9 && c.left >= outL - 16) {
              if (c.left < outL) outL = c.left;
              if (c.top < outT) outT = c.top;
              if (c.right > outR) outR = c.right;
              if (c.bottom > outB) outB = c.bottom;
            }
          }
          return { left: outL, top: outT, right: outR, bottom: outB, width: outR - outL, height: outB - outT };
        }
        var fb = r.getBoundingClientRect ? r.getBoundingClientRect() : null;
        if (!fb || (fb.width <= 0 && fb.height <= 0)) return null;
        return {
          left: Math.max(0, Math.min(vw, fb.left - vvLeft)),
          top: Math.max(0, Math.min(vh, fb.top - vvTop)),
          right: Math.max(0, Math.min(vw, fb.right - vvLeft)),
          bottom: Math.max(0, Math.min(vh, fb.bottom - vvTop)),
          width: fb.width,
          height: fb.height
        };
      };
      var rect = pickVisibleRect(range);
      var tryFindSpan = function(n) {
        if (!n) return null;
        var el = n.nodeType === 1 ? n : n.parentElement;
        if (el && el.closest) {
          var direct = el.closest('.lexi-s');
          if (direct) return direct;
          if (el.querySelector) {
            return el.querySelector('.lexi-s');
          }
        }
        return null;
      };
      var span = tryFindSpan(selection.anchorNode) || tryFindSpan(selection.focusNode) || tryFindSpan(range.commonAncestorContainer);
      var sentIdx = -1;
      if (span) {
        var parsed = parseInt(span.getAttribute('data-idx'), 10);
        if (!isNaN(parsed)) sentIdx = parsed;
      }
      window.__lexiLastSelectedSentIdx = sentIdx;
      window.__lexiLastSelectedSpan = span || null;
      lexiHadSelection = true;
      if (window.LexiBridge && window.LexiBridge.onTextSelectedWithRect) {
        var offsetStart = -1;
        var offsetEnd = -1;
        try {
          var sentSpan = window.__lexiLastSelectedSpan;
          var r0 = range;
          if (sentSpan) {
            offsetStart = window.lexiTextOffsetWithin(sentSpan, r0.startContainer, r0.startOffset);
            offsetEnd = window.lexiTextOffsetWithin(sentSpan, r0.endContainer, r0.endOffset);
          }
        } catch (e0) {}
        // Source paragraph selection, including a phrase spanning multiple
        // sentence spans. Capture before native selection is dismissed.
        var paragraphText = "", paragraphStart = -1, paragraphEnd = -1;
        try {
          var startElement=range.startContainer.nodeType===1?range.startContainer:range.startContainer.parentElement;
          var p=startElement && startElement.closest("p");
          if(p && p.contains(range.endContainer)){
            var raw=p.textContent||"";
            var a=window.lexiTextOffsetWithin(p,range.startContainer,range.startOffset);
            var b=window.lexiTextOffsetWithin(p,range.endContainer,range.endOffset);
            if(a>=0&&b>a){
              while(a<b && /\s/.test(raw.charAt(a)))a++;
              while(b>a && /\s/.test(raw.charAt(b-1)))b--;
              function norm(v){return v.replace(/\s+/g," ").trim();}
              paragraphText=norm(raw);
              paragraphStart=raw.substring(0,a).replace(/\s+/g," ").trimStart().length;
              paragraphEnd=raw.substring(0,b).replace(/\s+/g," ").trimStart().length;
              if(paragraphText.substring(paragraphStart,paragraphEnd)!==norm(sel)){
                paragraphStart=-1;paragraphEnd=-1;
              }
            }
          }
        } catch(eParagraph){}
        var occurrenceIndex = 0;
        try {
          var preRange = document.createRange();
          preRange.setStart(document.body, 0);
          preRange.setEnd(range.startContainer, range.startOffset);
          var preText = preRange.toString();
          var at = -1;
          while ((at = preText.indexOf(sel, at + 1)) !== -1) occurrenceIndex++;
        } catch (eOcc) {}
        var payloadJson = JSON.stringify({
          text: sel,
          sentenceIndex: sentIdx,
          startOffset: offsetStart,
          endOffset: offsetEnd,
          occurrenceIndex: occurrenceIndex,
          paragraphText: paragraphText,
          paragraphStart: paragraphStart,
          paragraphEnd: paragraphEnd,
          top: rect ? rect.top : 0,
          bottom: rect ? rect.bottom : 0,
          left: rect ? rect.left : 0,
          right: rect ? rect.right : vw,
          viewportWidth: vw,
          viewportHeight: vh
        });
        window.LexiBridge.onTextSelectedWithRect(payloadJson);
      } else if (window.LexiBridge && window.LexiBridge.onTextSelectedWithSentence) {
        window.LexiBridge.onTextSelectedWithSentence(sel, sentIdx);
      } else if (window.LexiBridge && window.LexiBridge.onTextSelected) {
        window.LexiBridge.onTextSelected(sel);
      }
    } else if (lexiHadSelection) {
      lexiHadSelection = false;
      window.__lexiLastSelectedSentIdx = -1;
      if (window.LexiBridge && window.LexiBridge.onTextSelectionCleared) {
        window.LexiBridge.onTextSelectionCleared();
      } else if (window.LexiBridge && window.LexiBridge.onTextSelectedWithSentence) {
        window.LexiBridge.onTextSelectedWithSentence('', -1);
      }
    }
  } catch (e) {}
};
window.lexiSelectAll = function() {
  try {
    var ok = document.execCommand && document.execCommand('selectAll');
    var sel = window.getSelection ? window.getSelection() : null;
    if (!ok || !sel || sel.toString().trim().length === 0) {
      if (sel && document.body) {
        var r = document.createRange();
        r.selectNodeContents(document.body);
        sel.removeAllRanges();
        sel.addRange(r);
      }
    }
    setTimeout(lexiEmitSelection, 30);
  } catch (e) {}
};
window.lexiClearSelection = function() {
  try {
    if (window.getSelection) {
      window.getSelection().removeAllRanges();
    }
    lexiHadSelection = false;
  } catch (e) {}
};
document.addEventListener('selectionchange', function() {
  if (lexiSelTimer) clearTimeout(lexiSelTimer);
  lexiSelTimer = setTimeout(lexiEmitSelection, 140);
});
})();
""".trimIndent()
)
)
)

        val resolvedChapterTitle = if (activeVisualRules.isNotEmpty()) {
            PronunciationProcessor.applyReaderRules(chapterTitle, activeVisualRules, bookId)
        } else {
            chapterTitle
        }

        return WebChapterPayload(
            chapterIndex = chapterIndex,
            chapterTitle = resolvedChapterTitle,
            baseUrl = baseUrl,
            htmlWithSentenceSpans = doc.outerHtml(),
            sentences = sentences,
            paragraphs = paragraphs,
            plainText = plainBlocks.joinToString("\n\n"),
            visualSearchText = visibleSearch,
            speechInitialGapOffsets = speechInitialGapOffsets
        )
    }


    /**
     * Reads internal CSS, image, SVG, or font resources directly from an EPUB Zip archive
     * for WebView's `shouldInterceptRequest`.
     */
    fun readZipResource(zip: ZipFile, requestUrl: String): ZipResourceData? {
        if (!requestUrl.startsWith(ASSET_BASE_URL)) return null
        val relPath = decodeHref(requestUrl.removePrefix(ASSET_BASE_URL).substringBefore('?').substringBefore('#'))
        val normalized = normalizePath(relPath)
        val entry = getZipEntryIgnoreCase(zip, normalized) ?: return null
        if (entry.size > 16L * 1024L * 1024L) return null
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        return ZipResourceData(bytes = bytes, mimeType = guessMimeType(normalized))
    }

    private fun guessMimeType(path: String): String {
        val lower = path.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm") -> "application/xhtml+xml"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".ttf") -> "font/ttf"
            lower.endsWith(".otf") -> "font/otf"
            lower.endsWith(".woff") -> "font/woff"
            lower.endsWith(".woff2") -> "font/woff2"
            lower.endsWith(".js") -> "application/javascript"
            else -> "application/octet-stream"
        }
    }

    fun loadChapterContent(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        chapterIndex: Int,
        chapterHref: String,
        chapterTitle: String,
        continuationHrefs: List<String> = emptyList()
    ): EpubChapterContent {
        val webPayload = loadChapterForWebView(
            context = context,
            fileKey = fileKey,
            isDirectPath = isDirectPath,
            chapterIndex = chapterIndex,
            chapterHref = chapterHref,
            chapterTitle = chapterTitle,
            continuationHrefs = continuationHrefs
        )
        return EpubChapterContent(
            index = chapterIndex,
            title = chapterTitle,
            paragraphs = webPayload.paragraphs,
            sentences = webPayload.sentences,
            plainText = webPayload.plainText
        )
    }

    fun searchBookChapters(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        chapters: List<EpubChapterSummary>,
        query: String,
        maxResults: Int = 150,
        visualRules: List<PronunciationRuleEntity> = emptyList(),
        bookId:Long?=null,
        shouldContinue:()->Boolean={true}
    ): List<InBookSearchResult> {
        val needle = query.trim()
        if (needle.length < 2 || chapters.isEmpty()) return emptyList()
        val localZipFile = resolveReadableZipFile(context, fileKey, isDirectPath) ?: return emptyList()
        val shouldDelete = !isDirectPath
        val results = mutableListOf<InBookSearchResult>()
        // Build rule lookup once for the entire search, not one full rule-list scan
        // for each of thousands of chapters.
        val activeRules=visualRules.filter{it.isEnabled && it.applyToReaderText}
        val wideRules=activeRules.filter{it.kind!="TERM" || it.termScope=="BOOK"}
        val localRules=activeRules.filter{it.kind=="TERM" && it.termScope!="BOOK"}.groupBy{it.chapterKey}
        return try {
            ZipFile(localZipFile).use { zip ->
                for (chapter in chapters) {
                    if (results.size >= maxResults || !shouldContinue()) break
                    val relevant=wideRules+chapter.allHrefs.distinct().flatMap{localRules[it].orEmpty()}
                    val paragraphEdits=relevant.any(ReaderParagraphEdits::isLocationRule)
                    val rawHtml = readChapterHtml(zip, chapter.href, chapter.continuationHrefs,markParagraphSources=paragraphEdits) ?: continue
                    val payload = buildWebChapterPayload(chapter.index, chapter.title, chapter.href, rawHtml,relevant,bookId,
                        paragraphEditAnchors=paragraphEdits,paragraphSourcesMerged=paragraphEdits&&chapter.continuationHrefs.isNotEmpty(),
                        captureVisualSearchText=relevant.isNotEmpty())
                    for (sentence in payload.sentences) {
                        val searchText=payload.visualSearchText[sentence.globalIndex] ?: sentence.text
                        if (searchText.contains(needle, ignoreCase = true)) {
                            results.add(
                                InBookSearchResult(
                                    chapterIndex = chapter.index,
                                    chapterTitle = chapter.title,
                                    sentenceIndex = sentence.globalIndex,
                                    snippet = searchText
                                )
                            )
                            if (results.size >= maxResults) break
                        }
                    }
                }
                results
            }
        } catch (_: Exception) {
            results
        } finally {
            if (shouldDelete) localZipFile.delete()
        }
    }

    sealed class ExportChapterLoadResult {
        data class ReadableSentences(
            val chapterIndex: Int,
            val sentences: List<ReaderSentence>
        ) : ExportChapterLoadResult()

        data class ReadablePlainText(
            val chapterIndex: Int,
            val plainText: String
        ) : ExportChapterLoadResult()

        data class BlankNoSpeakableText(
            val chapterIndex: Int,
            val reason: String
        ) : ExportChapterLoadResult()

        data class Failed(
            val chapterIndex: Int,
            val stage: com.example.export.FailureStage,
            val code: com.example.export.FailureCode,
            val reason: String
        ) : ExportChapterLoadResult()
    }

    /**
     * Bounded single-open ZIP session for MP3 export (E1/E7).
     * Opens the EPUB archive once per run and loads one chapter at a time so heap usage
     * stays bounded regardless of book size (e.g., 1,000+ chapters).
     * Never silently falls back to the chapter title or drops missing continuation fragments.
     */
    class ExportZipSession internal constructor(
        private val zipFile: ZipFile,
        private val backingFile: File,
        private val deleteBackingOnClose: Boolean
    ) : java.io.Closeable {

        fun loadChapter(
            chapter: EpubChapterSummary,
            needSentences: Boolean
        ): ExportChapterLoadResult {
            val htmlResult = readChapterHtmlStrict(zipFile, chapter.href, chapter.continuationHrefs)
            if (htmlResult is StrictHtmlResult.Error) {
                return ExportChapterLoadResult.Failed(
                    chapterIndex = chapter.index,
                    stage = com.example.export.FailureStage.SOURCE_READ,
                    code = htmlResult.code,
                    reason = htmlResult.reason
                )
            }
            val html = (htmlResult as StrictHtmlResult.Success).html
            return try {
                if (needSentences) {
                    val payload = buildWebChapterPayload(chapter.index, chapter.title, chapter.href, html)
                    val hasSpeakable = payload.sentences.any { s ->
                        s.text.any { it.isLetterOrDigit() }
                    }
                    if (!hasSpeakable) {
                        ExportChapterLoadResult.BlankNoSpeakableText(
                            chapterIndex = chapter.index,
                            reason = "No speakable text found in chapter '${chapter.title}'."
                        )
                    } else {
                        ExportChapterLoadResult.ReadableSentences(
                            chapterIndex = chapter.index,
                            sentences = payload.sentences
                        )
                    }
                } else {
                    val bodyText = Jsoup.parse(html).body()
                        .also(DecorativeInitialSpacing::stripFromPrivateParsedCopy).text().trim()
                    val hasSpeakable = bodyText.any { it.isLetterOrDigit() }
                    if (!hasSpeakable) {
                        ExportChapterLoadResult.BlankNoSpeakableText(
                            chapterIndex = chapter.index,
                            reason = "No speakable text found in chapter '${chapter.title}'."
                        )
                    } else {
                        ExportChapterLoadResult.ReadablePlainText(
                            chapterIndex = chapter.index,
                            plainText = bodyText
                        )
                    }
                }
            } catch (e: Exception) {
                ExportChapterLoadResult.Failed(
                    chapterIndex = chapter.index,
                    stage = com.example.export.FailureStage.SOURCE_READ,
                    code = com.example.export.FailureCode.MALFORMED_HTML,
                    reason = "Failed to parse chapter '${chapter.title}': ${e.message ?: "malformed HTML"}"
                )
            }
        }

        override fun close() {
            runCatching { zipFile.close() }
            if (deleteBackingOnClose) {
                runCatching { backingFile.delete() }
            }
        }
    }

    sealed class OpenExportSessionResult {
        data class Opened(val session: ExportZipSession) : OpenExportSessionResult()
        data class Failed(
            val code: com.example.export.FailureCode,
            val reason: String
        ) : OpenExportSessionResult()
    }

    private sealed class StrictHtmlResult {
        data class Success(val html: String) : StrictHtmlResult()
        data class Error(val code: com.example.export.FailureCode, val reason: String) : StrictHtmlResult()
    }

    private fun readChapterHtmlStrict(
        zip: ZipFile,
        chapterHref: String,
        continuationHrefs: List<String>
    ): StrictHtmlResult {
        if (chapterHref.isBlank()) {
            return StrictHtmlResult.Error(
                com.example.export.FailureCode.CHAPTER_ENTRY_MISSING,
                "Chapter has an empty source path."
            )
        }
        val entry = getZipEntryIgnoreCase(zip, chapterHref)
            ?: return StrictHtmlResult.Error(
                com.example.export.FailureCode.CHAPTER_ENTRY_MISSING,
                "Chapter file '$chapterHref' is missing from the EPUB."
            )
        val raw = runCatching {
            zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        }.getOrElse { err ->
            return StrictHtmlResult.Error(
                com.example.export.FailureCode.MALFORMED_HTML,
                "Could not read chapter '$chapterHref': ${err.message ?: "read error"}"
            )
        }
        if (continuationHrefs.isEmpty()) return StrictHtmlResult.Success(raw)

        val doc = runCatching {
            Jsoup.parse(raw).also { it.outputSettings().prettyPrint(false) }
        }.getOrElse { err ->
            return StrictHtmlResult.Error(
                com.example.export.FailureCode.MALFORMED_HTML,
                "Could not parse chapter '$chapterHref': ${err.message ?: "invalid HTML"}"
            )
        }
        val body = doc.body()
            ?: return StrictHtmlResult.Error(
                com.example.export.FailureCode.MALFORMED_HTML,
                "Chapter '$chapterHref' has no HTML body."
            )
        val chapterDir = directoryOf(chapterHref)
        val ownHeading = normalizeHeadingText(body.selectFirst("h1, h2, h3")?.text())

        for ((offset, path) in continuationHrefs.withIndex()) {
            if (normalizePath(path) == normalizePath(chapterHref)) continue
            val contEntry = getZipEntryIgnoreCase(zip, path)
                ?: return StrictHtmlResult.Error(
                    com.example.export.FailureCode.MISSING_CONTINUATION_FRAGMENT,
                    "Missing continuation fragment '$path' required by chapter '$chapterHref'."
                )
            val contRaw = runCatching {
                zip.getInputStream(contEntry).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            }.getOrElse { err ->
                return StrictHtmlResult.Error(
                    com.example.export.FailureCode.MISSING_CONTINUATION_FRAGMENT,
                    "Unreadable continuation fragment '$path': ${err.message ?: "read error"}"
                )
            }
            val continuation = runCatching {
                Jsoup.parse(contRaw).also { it.outputSettings().prettyPrint(false) }
            }.getOrElse { err ->
                return StrictHtmlResult.Error(
                    com.example.export.FailureCode.MALFORMED_HTML,
                    "Could not parse continuation fragment '$path': ${err.message ?: "invalid HTML"}"
                )
            }
            val continuationBody = continuation.body() ?: continue
            val continuationDir = directoryOf(path)

            continuationBody.select("[src], [href], [poster]").forEach { element ->
                listOf("src", "href", "poster").forEach { attribute ->
                    if (element.hasAttr(attribute)) {
                        rebaseResourcePath(element.attr(attribute), continuationDir, chapterDir)
                            ?.let { element.attr(attribute, it) }
                    }
                }
            }

            val children = continuationBody.childNodes().toList()
            val firstBlock = children.firstOrNull { node ->
                node is Element && node.text().isNotBlank()
            } as? Element
            val dropHeading = firstBlock != null &&
                firstBlock.tagName().lowercase(Locale.ROOT) in setOf("h1", "h2") &&
                ownHeading.isNotEmpty() &&
                normalizeHeadingText(firstBlock.text()) == ownHeading

            var anchorAssigned = false
            children.forEach { node ->
                if (dropHeading && node === firstBlock) return@forEach
                body.appendChild(node)
                if (!anchorAssigned && node is Element && node.text().isNotBlank()) {
                    if (!node.hasAttr("id")) node.attr("id", continuationAnchorId(offset + 1))
                    anchorAssigned = true
                }
            }
        }
        return StrictHtmlResult.Success(doc.outerHtml())
    }

    fun openExportZipSession(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean
    ): OpenExportSessionResult {
        val localZipFile = resolveReadableZipFile(context, fileKey, isDirectPath)
            ?: return OpenExportSessionResult.Failed(
                com.example.export.FailureCode.SOURCE_FILE_MISSING,
                "Original EPUB source could not be opened."
            )
        val deleteOnClose = !isDirectPath
        return try {
            val zip = ZipFile(localZipFile)
            OpenExportSessionResult.Opened(ExportZipSession(zip, localZipFile, deleteOnClose))
        } catch (e: Exception) {
            if (deleteOnClose) runCatching { localZipFile.delete() }
            OpenExportSessionResult.Failed(
                com.example.export.FailureCode.SOURCE_FILE_MISSING,
                "EPUB archive is unreadable or corrupted: ${e.message ?: "zip error"}"
            )
        }
    }

    fun loadAllChapterSentencesForExport(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        chapters: List<EpubChapterSummary>
    ): Map<Int, List<ReaderSentence>> {
        val sessionResult = openExportZipSession(context, fileKey, isDirectPath)
        if (sessionResult !is OpenExportSessionResult.Opened) return emptyMap()
        return sessionResult.session.use { session ->
            val result = linkedMapOf<Int, List<ReaderSentence>>()
            for (chapter in chapters) {
                val loaded = session.loadChapter(chapter, needSentences = true)
                if (loaded is ExportChapterLoadResult.ReadableSentences) {
                    result[chapter.index] = loaded.sentences
                } else if (loaded is ExportChapterLoadResult.BlankNoSpeakableText) {
                    result[chapter.index] = emptyList()
                }
            }
            result
        }
    }

    fun loadAllChaptersForExport(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        chapters: List<EpubChapterSummary>
    ): Map<Int, String> {
        val sessionResult = openExportZipSession(context, fileKey, isDirectPath)
        if (sessionResult !is OpenExportSessionResult.Opened) return emptyMap()
        return sessionResult.session.use { session ->
            val result = linkedMapOf<Int, String>()
            for (chapter in chapters) {
                val loaded = session.loadChapter(chapter, needSentences = false)
                if (loaded is ExportChapterLoadResult.ReadablePlainText) {
                    result[chapter.index] = loaded.plainText
                } else if (loaded is ExportChapterLoadResult.BlankNoSpeakableText) {
                    result[chapter.index] = ""
                }
            }
            result
        }
    }

    fun parsePlainTextToChapter(title: String, rawText: String): EpubChapterContent {
        val rawParagraphs = rawText
            .replace("\r\n", "\n")
            .split(Regex("\n{2,}"))
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() }

        val paragraphs = mutableListOf<ReaderParagraph>()
        val allSentences = mutableListOf<ReaderSentence>()
        var globalSentenceIdx = 0

        rawParagraphs.forEachIndexed { pIdx, paraText ->
            val sentences = splitIntoSentences(paraText, pIdx, globalSentenceIdx)
            globalSentenceIdx += sentences.size
            allSentences.addAll(sentences)
            paragraphs.add(
                ReaderParagraph(
                    index = pIdx,
                    text = paraText,
                    isHeading = false,
                    sentences = sentences
                )
            )
        }

        return EpubChapterContent(
            index = 0,
            title = title,
            paragraphs = paragraphs,
            sentences = allSentences,
            plainText = rawParagraphs.joinToString("\n\n")
        )
    }

    private fun splitPreservingWhitespace(text: String): List<Pair<Boolean, String>> {
        if (text.isBlank()) return listOf(false to text)
        val iterator = BreakIterator.getSentenceInstance(Locale.getDefault())
        iterator.setText(text)
        val out = mutableListOf<Pair<Boolean, String>>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val slice = text.substring(start, end)
            val firstNonWs = slice.indexOfFirst { !it.isWhitespace() }
            val lastNonWs = slice.indexOfLast { !it.isWhitespace() }
            if (firstNonWs < 0) {
                out.add(false to slice)
            } else {
                if (firstNonWs > 0) out.add(false to slice.substring(0, firstNonWs))
                out.add(true to slice.substring(firstNonWs, lastNonWs + 1))
                if (lastNonWs + 1 < slice.length) out.add(false to slice.substring(lastNonWs + 1))
            }
            start = end
            end = iterator.next()
        }
        return out
    }

    /**
     * Characters that only ever close something. A fragment made entirely of these
     * is the tail of the sentence before it, never a sentence of its own.
     *
     * ASCII quote marks are deliberately absent: they open as often as they close,
     * so merging them backwards would attach an opening quote to the wrong sentence.
     */
    private val ORPHAN_CLOSERS: Set<Char> = "]]］】》〉」』）)｝}〕〗〙〛”’".toSet()

    internal fun isOrphanClosingFragment(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return trimmed.all { it in ORPHAN_CLOSERS }
    }

    /**
     * Folds sentences that are nothing but a closing bracket into the sentence
     * before them. Used by the BreakIterator path; the block splitter does the same
     * inline so that its character ranges stay correct.
     */
    internal fun mergeOrphanClosers(sentences: List<ReaderSentence>): List<ReaderSentence> {
        if (sentences.size < 2) return sentences
        val merged = mutableListOf<ReaderSentence>()
        for (sentence in sentences) {
            val previous = merged.lastOrNull()
            if (previous != null && isOrphanClosingFragment(sentence.text)) {
                val text = (previous.text + " " + sentence.text).trim()
                merged[merged.size - 1] = previous.copy(
                    endInParagraph = previous.startInParagraph + text.length,
                    text = text
                )
            } else {
                merged.add(sentence)
            }
        }
        return merged
    }

    fun splitIntoSentences(
        paragraph: String,
        paragraphIndex: Int,
        startingGlobalIndex: Int
    ): List<ReaderSentence> {
        if (paragraph.isBlank()) return emptyList()
        val iterator = BreakIterator.getSentenceInstance(Locale.getDefault())
        iterator.setText(paragraph)
        val result = mutableListOf<ReaderSentence>()
        var start = iterator.first()
        var end = iterator.next()
        var idx = startingGlobalIndex
        while (end != BreakIterator.DONE) {
            val slice = paragraph.substring(start, end)
            val trimmedStartOffset = slice.indexOfFirst { !it.isWhitespace() }
            val trimmedEndOffset = slice.indexOfLast { !it.isWhitespace() }
            if (trimmedStartOffset >= 0 && trimmedEndOffset >= trimmedStartOffset) {
                val actualStart = start + trimmedStartOffset
                val actualEnd = start + trimmedEndOffset + 1
                val cleanSentence = paragraph.substring(actualStart, actualEnd)
                result.add(
                    ReaderSentence(
                        globalIndex = idx++,
                        paragraphIndex = paragraphIndex,
                        startInParagraph = actualStart,
                        endInParagraph = actualEnd,
                        text = cleanSentence
                    )
                )
            }
            start = end
            end = iterator.next()
        }
        if (result.isEmpty()) {
            result.add(
                ReaderSentence(
                    globalIndex = startingGlobalIndex,
                    paragraphIndex = paragraphIndex,
                    startInParagraph = 0,
                    endInParagraph = paragraph.length,
                    text = paragraph
                )
            )
        }
        return mergeOrphanClosers(result)
    }

    /** Opt-in font chooser inventory. Reads a bounded stylesheet window, not the whole book. */
    fun scanPublisherFonts(context:Context,fileKey:String,isDirectPath:Boolean,currentHrefs:List<String>,
        shouldContinue:()->Boolean={true}):EpubPublisherFontInventory {
        var temporary:File?=null
        return try {
            val file=if(isDirectPath)File(fileKey).takeIf{it.isFile&&it.canRead()} else {
                val temp=File.createTempFile("lexi_font_scan_",".epub",context.cacheDir)
                temporary=temp
                openEphemeralReadStream(context, fileKey)?.use{input->
                    temp.outputStream().use{output->
                        val buffer=ByteArray(32768)
                        while(shouldContinue()){
                            val n=input.read(buffer)
                            if(n<=0)break
                            output.write(buffer,0,n)
                        }
                    }
                    temp
                }
            } ?: return EpubPublisherFontInventory(unavailable=true)
            if(!shouldContinue())return EpubPublisherFontInventory(limited=true)
            ZipFile(file).use{EpubPublisherFontScanner.scan(it,currentHrefs,shouldContinue)}
        }catch(_:Exception){EpubPublisherFontInventory(unavailable=true)}
        finally{temporary?.delete()}
    }

    fun openReadableZip(context: Context, fileKey: String, isDirectPath: Boolean): Pair<ZipFile, File?>? {
        val file = resolveReadableZipFile(context, fileKey, isDirectPath) ?: return null
        return runCatching {
            ZipFile(file) to (if (isDirectPath) null else file)
        }.getOrNull()
    }

    /**
     * Bounded R5 cross-chapter footnote/endnote resolver.
     * Enforces normalized archive paths and a strict uncompressed entry read cap (default 256 KiB)
     * so oversized files return cleanly for explicit full-chapter navigation instead of blocking/OOM.
     */
    fun resolveCrossChapterNote(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        candidatePaths: List<String>,
        rawHref: String,
        anchorId: String?,
        defaultLabel: String = "Note",
        maxEntryBytes: Int = 256 * 1024
    ): EpubNoteResolution {
        val sanitizedCandidates = candidatePaths
            .asSequence()
            .map { it.trim() }
            .filter { path ->
                path.isNotBlank() &&
                    !path.contains("://") &&
                    !path.startsWith("javascript:", ignoreCase = true)
            }
            .map { normalizePath(it) }
            .filter { it.isNotBlank() && !it.startsWith("..") }
            .distinct()
            .toList()
        if (sanitizedCandidates.isEmpty()) {
            return EpubNoteResolution(found = false, rawHref = rawHref, targetAnchor = anchorId)
        }
        val opened = openReadableZip(context, fileKey, isDirectPath)
            ?: return EpubNoteResolution(found = false, rawHref = rawHref, targetAnchor = anchorId)
        val (zip, tempFile) = opened
        return try {
            var matchedEntry: ZipEntry? = null
            var matchedPath: String? = null
            for (path in sanitizedCandidates) {
                val entry = getZipEntryIgnoreCase(zip, path)
                if (entry != null && !entry.isDirectory) {
                    matchedEntry = entry
                    matchedPath = path
                    break
                }
            }
            val entry = matchedEntry
                ?: return EpubNoteResolution(found = false, rawHref = rawHref, targetAnchor = anchorId)
            if (entry.size > maxEntryBytes.toLong()) {
                return EpubNoteResolution(
                    found = false,
                    isComplexMediaOrLong = true,
                    rawHref = rawHref,
                    targetAnchor = anchorId,
                    matchedChapterHref = matchedPath
                )
            }
            val bytes = zip.getInputStream(entry).use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxEntryBytes) {
                        return@use null
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: return EpubNoteResolution(
                found = false,
                isComplexMediaOrLong = true,
                rawHref = rawHref,
                targetAnchor = anchorId,
                matchedChapterHref = matchedPath
            )
            extractNoteFromHtml(
                html = String(bytes, StandardCharsets.UTF_8),
                anchorId = anchorId,
                rawHref = rawHref,
                defaultLabel = defaultLabel,
                matchedChapterHref = matchedPath
            )
        } catch (_: Exception) {
            EpubNoteResolution(found = false, rawHref = rawHref, targetAnchor = anchorId)
        } finally {
            runCatching { zip.close() }
            tempFile?.delete()
        }
    }

    internal fun extractNoteFromHtml(
        html: String,
        anchorId: String?,
        rawHref: String = "",
        defaultLabel: String = "Note",
        matchedChapterHref: String? = null,
        maxTextChars: Int = 2400
    ): EpubNoteResolution {
        val doc = Jsoup.parse(html)
        val target: Element = (if (!anchorId.isNullOrBlank()) {
            doc.getElementsByAttributeValue("id", anchorId).firstOrNull()
                ?: doc.getElementsByAttributeValue("name", anchorId).firstOrNull()
        } else {
            doc.body()?.selectFirst("[epub\\:type~=footnote|endnote|rearnote], [role=doc-footnote], [role=doc-endnote], aside, p, li")
        }) ?: return EpubNoteResolution(found = false, rawHref = rawHref, targetAnchor = anchorId, matchedChapterHref = matchedChapterHref)

        val inlineTags = setOf("a", "span", "sup", "sub", "em", "strong", "i", "b", "small", "font", "label")
        val blockTags = setOf("aside", "li", "p", "dd", "div", "section", "blockquote", "article", "footer")
        var cur: Element? = if (target.tagName().lowercase(Locale.ROOT) in inlineTags) target.parent() else target
        var noteBlock: Element = target
        while (cur != null && cur.tagName().lowercase(Locale.ROOT) != "body" && cur.tagName().lowercase(Locale.ROOT) != "html") {
            val tag = cur.tagName().lowercase(Locale.ROOT)
            if (tag in setOf("aside", "li", "dd", "p")) {
                noteBlock = cur
                break
            }
            val typeRole = (cur.attr("epub:type") + " " + cur.attr("role")).lowercase(Locale.ROOT)
            val clsTokens = cur.classNames().map { it.lowercase(Locale.ROOT) }
            val hasSingleHint = typeRole.contains("footnote") || typeRole.contains("endnote") || typeRole.contains("rearnote") ||
                clsTokens.any { it in setOf("footnote", "endnote", "rearnote", "footnotetext", "endnotetext", "fn") }
            if (tag in blockTags && hasSingleHint && cur.childrenSize() <= 6) {
                noteBlock = cur
                break
            }
            cur = cur.parent()
        }

        val hasComplexMedia = noteBlock.selectFirst("table, svg, img, audio, video, math") != null
        val sb = StringBuilder()
        var truncated = false
        fun isBacklinkEl(el: Element): Boolean {
            if (!el.tagName().equals("a", ignoreCase = true)) return false
            val tr = (el.attr("epub:type") + " " + el.attr("role") + " " + el.className()).lowercase(Locale.ROOT)
            if (tr.contains("backlink") || tr.contains("footnote-back") || tr.contains("reversefootnote")) return true
            val txt = el.text().replace("\uFE0E", "").replace("\uFE0F", "").trim()
            return Regex("^(?:↩|↑|←|\\^|\\[?↩\\]?|back|return)$", RegexOption.IGNORE_CASE).matches(txt)
        }
        fun walk(node: Node, first: Boolean) {
            if (truncated) return
            when (node) {
                is TextNode -> {
                    val clean = node.wholeText.replace(Regex("\\s+"), " ")
                    if (clean.isNotEmpty()) sb.append(clean)
                }
                is Element -> {
                    val tag = node.tagName().lowercase(Locale.ROOT)
                    if (tag == "script" || tag == "style" || isBacklinkEl(node)) return
                    if (tag == "br") {
                        sb.append('\n')
                        return
                    }
                    val isBlock = tag in setOf("p", "div", "li", "blockquote", "pre")
                    if (isBlock && !first && sb.isNotEmpty()) sb.append("\n\n")
                    for (child in node.childNodes()) {
                        walk(child, false)
                        if (sb.length > maxTextChars + 200) {
                            truncated = true
                            break
                        }
                    }
                }
            }
        }
        walk(noteBlock, true)
        var text = sb.toString()
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n[ \\t]+"), "\n")
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        if (text.length > maxTextChars) {
            text = text.substring(0, maxTextChars).replace(Regex("\\s+\\S*$"), "").trim() + "…"
            truncated = true
        }
        if (text.isBlank() && !hasComplexMedia) {
            return EpubNoteResolution(found = false, rawHref = rawHref, targetAnchor = anchorId, matchedChapterHref = matchedChapterHref)
        }
        return EpubNoteResolution(
            found = true,
            label = defaultLabel.ifBlank { "Footnote" },
            bodyText = text,
            isTruncated = truncated,
            isComplexMediaOrLong = hasComplexMedia || text.isBlank(),
            rawHref = rawHref,
            targetAnchor = anchorId,
            matchedChapterHref = matchedChapterHref
        )
    }

    private fun emptyWebPayload(chapterIndex: Int, chapterTitle: String, chapterHref: String): WebChapterPayload {
        return WebChapterPayload(
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            baseUrl = "$ASSET_BASE_URL${chapterHref.substringBeforeLast('/', "")}",
            htmlWithSentenceSpans = "<html><body><p>Unable to render chapter.</p></body></html>",
            sentences = emptyList(),
            paragraphs = emptyList(),
            plainText = ""
        )
    }

    private sealed class PackageInspection {
        data class Found(val opfPath: String, val opfEntry: ZipEntry) : PackageInspection()
        data object Absent : PackageInspection()
        data class Invalid(val reason: String) : PackageInspection()
    }

    private fun inspectPackageContainer(zip: ZipFile): PackageInspection {
        val containerEntry = getZipEntryIgnoreCase(zip, "META-INF/container.xml")
        if (containerEntry != null) {
            val rootfiles = mutableListOf<String>()
            try {
                zip.getInputStream(containerEntry).use { stream ->
                    parsePackageXml(stream) { bytes ->
                        val parsedRootfiles = mutableListOf<String>()
                        val parser = Xml.newPullParser()
                        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                        runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
                        parser.setInput(bytes.inputStream(), "UTF-8")
                        var depth = 0
                        var rootCount = 0
                        var rootName = ""
                        var event = parser.eventType
                        while (event != XmlPullParser.END_DOCUMENT) {
                            when (event) {
                                XmlPullParser.START_TAG -> {
                                    val local = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                                    if (depth == 0) {
                                        rootCount++
                                        rootName = local
                                    }
                                    depth++
                                    if (local == "rootfile") {
                                        val fullPath = parser.getAttributeValue(null, "full-path")
                                        if (!fullPath.isNullOrBlank()) {
                                            parsedRootfiles += decodeHref(fullPath.trim())
                                        }
                                    }
                                }
                                XmlPullParser.END_TAG -> {
                                    depth--
                                }
                            }
                            event = parser.next()
                        }
                        check(rootCount == 1 && rootName == "container" && depth == 0) {
                            "META-INF/container.xml does not have a valid closed container root element."
                        }
                        parsedRootfiles
                    }.also { rootfiles.addAll(it) }
                }
            } catch (e: Exception) {
                return PackageInspection.Invalid(
                    "META-INF/container.xml is not well-formed XML: ${e.message ?: e.javaClass.simpleName}"
                )
            }
            val opfPath = rootfiles.firstOrNull()
                ?: return PackageInspection.Invalid("META-INF/container.xml names no rootfile.")
            val opfEntry = getZipEntryIgnoreCase(zip, opfPath)
                ?: return PackageInspection.Invalid("The EPUB package document ($opfPath) named in container.xml is missing.")
            return PackageInspection.Found(opfPath, opfEntry)
        }

        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory && entry.name.endsWith(".opf", ignoreCase = true)) {
                return PackageInspection.Found(entry.name, entry)
            }
        }
        return PackageInspection.Absent
    }

    private fun findOpfPath(zip: ZipFile): String? =
        (inspectPackageContainer(zip) as? PackageInspection.Found)?.opfPath

    private fun parseOpf(stream: InputStream, opfPath: String): OpfInfo =
        parsePackageXml(stream) { bytes -> parseOpfOnce(bytes.inputStream(), opfPath) }

    /**
     * Narrow in-memory XML recovery for common publisher metadata mistakes.
     * Never repair element structure, guess a spine, resolve external entities, or rewrite a ZIP.
     */
    private fun <T> parsePackageXml(stream: InputStream, parse: (ByteArray) -> T): T {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            check(output.size().toLong() + count <= 16L * 1024 * 1024) {
                "EPUB package metadata exceeds the 16 MiB parsing limit."
            }
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        return try {
            parse(bytes)
        } catch (first: Exception) {
            val original = bytes.toString(Charsets.UTF_8)
            val repaired = repairPackageXmlText(original)
            if (repaired == original) throw first
            try {
                parse(repaired.toByteArray(Charsets.UTF_8))
            } catch (_: Exception) {
                throw first
            }
        }
    }

    internal fun repairPackageXmlText(xml: String): String {
        // Leave declarations (and possible custom entity semantics) alone. Normal well-formed
        // DOCTYPE documents already take the first parse path.
        if (xml.contains("<!DOCTYPE", ignoreCase = true)) return xml
        val named = mapOf(
            "nbsp" to "160", "ndash" to "8211", "mdash" to "8212",
            "lsquo" to "8216", "rsquo" to "8217", "ldquo" to "8220", "rdquo" to "8221",
            "hellip" to "8230", "copy" to "169", "reg" to "174", "trade" to "8482"
        )
        val pattern = Regex("""(?s)<!--.*?-->|<!\[CDATA\[.*?\]\]>|<\?.*?\?>|&(?:[A-Za-z][A-Za-z0-9._:-]*;|#[0-9]+;|#x[0-9a-fA-F]+;)?""")
        return pattern.replace(xml.removePrefix("\uFEFF")) { token ->
            val value = token.value
            if (value == "&") "&amp;"
            else if (value.startsWith("&")) {
                val numeric = named[value.drop(1).dropLast(1)]
                if (numeric != null) "&#$numeric;" else value
            } else value
        }
    }

    private fun parseOpfOnce(stream: InputStream, opfPath: String): OpfInfo {
        val opfDir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
        parser.setInput(stream, "UTF-8")

        data class TitleCandidate(val id: String, val text: String)
        val titleCandidates = mutableListOf<TitleCandidate>()
        val titleTypes = mutableMapOf<String, String>()
        var author = ""
        var language = ""
        var coverIdMeta = ""
        val manifest = linkedMapOf<String, ManifestItem>()
        val spineIds = mutableListOf<String>()
        var tocAttrId = ""
        var pageProgressionDirection = "default"
        var depth = 0
        var rootCount = 0
        var rootTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                    if (depth == 0) {
                        rootCount++
                        rootTag = tag
                    }
                    depth++
                    when (tag) {
                        "title" -> {
                            val id = parser.getAttributeValue(null, "id").orEmpty().trim()
                            val value = readTextSafe(parser, requireClosed = true)
                            depth-- // readTextSafe consumes matching END_TAG
                            if (value.isNotBlank()) {
                                titleCandidates += TitleCandidate(id, value)
                            }
                        }
                        "creator" -> {
                            val value = readTextSafe(parser, requireClosed = true)
                            depth--
                            if (author.isBlank()) author = value
                        }
                        "language" -> {
                            val value = readTextSafe(parser, requireClosed = true)
                            depth--
                            if (language.isBlank()) language = value
                        }
                        "meta" -> {
                            val name = parser.getAttributeValue(null, "name")
                            val content = parser.getAttributeValue(null, "content")
                            if (name.equals("cover", ignoreCase = true) && !content.isNullOrBlank()) {
                                coverIdMeta = content
                            }
                            val refines = parser.getAttributeValue(null, "refines")
                                ?.trim()
                                ?.removePrefix("#")
                                .orEmpty()
                            val prop = parser.getAttributeValue(null, "property")?.trim().orEmpty()
                            if (refines.isNotBlank() && prop.equals("title-type", ignoreCase = true)) {
                                val metaText = readTextSafe(parser, requireClosed = true).lowercase(Locale.ROOT)
                                depth--
                                if (metaText.isNotBlank()) {
                                    titleTypes[refines] = metaText
                                }
                            }
                        }
                        "item" -> {
                            val id = parser.getAttributeValue(null, "id").orEmpty()
                            val href = parser.getAttributeValue(null, "href").orEmpty().trim()
                            val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                            val props = parser.getAttributeValue(null, "properties").orEmpty()
                            if (id.isNotBlank() && href.isNotBlank()) {
                                manifest[id] = ManifestItem(id, href, mediaType, props)
                            }
                        }
                        "spine" -> {
                            tocAttrId = parser.getAttributeValue(null, "toc").orEmpty()
                            val rawPpd = parser.getAttributeValue(null, "page-progression-direction")
                                ?.trim()?.lowercase()
                            pageProgressionDirection = when (rawPpd) {
                                "rtl", "ltr" -> rawPpd
                                else -> "default"
                            }
                        }
                        "itemref" -> {
                            val linear = parser.getAttributeValue(null, "linear")
                            val idref = parser.getAttributeValue(null, "idref").orEmpty()
                            if (idref.isNotBlank() && !linear.equals("no", ignoreCase = true)) {
                                spineIds.add(idref)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    depth--
                }
            }
            event = parser.next()
        }
        check(rootCount == 1 && rootTag == "package" && depth == 0) {
            "EPUB package document has an invalid or unclosed root element."
        }

        val title = titleCandidates.firstOrNull { cand ->
            cand.id.isNotBlank() && titleTypes[cand.id] == "main"
        }?.text ?: titleCandidates.firstOrNull { cand ->
            val titleType = if (cand.id.isNotBlank()) titleTypes[cand.id] else null
            titleType == null || titleType !in setOf("subtitle", "collection", "edition", "short", "expanded")
        }?.text ?: titleCandidates.firstOrNull()?.text.orEmpty()

        val coverHref = manifest.values.firstOrNull {
            it.properties.split(" ").any { p -> p.equals("cover-image", ignoreCase = true) }
        }?.href ?: manifest[coverIdMeta]?.href
            ?: manifest.values.firstOrNull {
                it.mediaType.startsWith("image/") &&
                    (it.id.contains("cover", true) || it.href.contains("cover", true))
            }?.href

        val navHref = manifest.values.firstOrNull {
            it.properties.split(" ").any { p -> p.equals("nav", ignoreCase = true) }
        }?.href

        val ncxHref = manifest[tocAttrId]?.href ?: manifest.values.firstOrNull {
            it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) ||
                it.href.endsWith(".ncx", ignoreCase = true)
        }?.href

        val spineEntries = spineIds.mapNotNull { id ->
            val item = manifest[id] ?: return@mapNotNull null
            id to resolvePath(opfDir, item.href)
        }.ifEmpty {
            // Malformed book: a spine that is missing, empty, or whose idrefs do not
            // resolve to manifest items. The manifest usually survives even when the
            // spine does not, so fall back to every XHTML document in manifest order.
            // Without this the reader refused the whole file.
            manifest.values
                .filter { item ->
                    val type = item.mediaType.lowercase()
                    val href = item.href.lowercase()
                    (type.contains("xhtml") || type.contains("html") || href.endsWith(".xhtml") ||
                        href.endsWith(".html") || href.endsWith(".htm")) &&
                        !href.endsWith(".ncx")
                }
                .map { item -> item.id to resolvePath(opfDir, item.href) }
        }

        return OpfInfo(
            title = title.trim(),
            author = author.trim(),
            language = language.trim(),
            opfDir = opfDir,
            coverHref = coverHref,
            ncxHref = ncxHref,
            navHref = navHref,
            spineEntries = spineEntries,
            pageProgressionDirection = pageProgressionDirection
        )
    }

    /**
     * Documents in archive order, for a book whose package document cannot be read.
     * Anything that looks like a navigational page is skipped so the reader does not
     * open the table of contents as chapter one.
     */
    private fun fallbackSpineFromZip(zip: ZipFile): List<Pair<String, String>> =
        zip.entries().asSequence()
            .filter { entry ->
                !entry.isDirectory && run {
                    val name = entry.name.lowercase()
                    (name.endsWith(".xhtml") || name.endsWith(".html") || name.endsWith(".htm")) &&
                        !name.contains("nav.") && !name.contains("toc.") && !name.contains("cover.")
                }
            }
            .map { it.name }
            .sorted()
            .map { path -> path to path }
            .toList()

    private fun fallbackChaptersFromZip(zip: ZipFile): List<EpubChapterSummary> =
        fallbackSpineFromZip(zip).mapIndexed { idx, (_, path) ->
            val title = extractTitleFromHtmlQuick(zip, path) ?: "Chapter " + (idx + 1)
            val entry = getZipEntryIgnoreCase(zip, path)
            val approxWords = ((entry?.size ?: 0L).coerceAtLeast(0L) / 12L).toInt().coerceAtLeast(50)
            EpubChapterSummary(
                index = idx,
                title = title,
                href = path,
                wordCount = approxWords,
                estimatedMinutes = (approxWords / 155).coerceAtLeast(1)
            )
        }

    /**
     * Titles that name a chapter rather than a section of the front matter.
     *
     * Two shapes, because books use both. A word — "Chapter 12", "Part II", "Prologue" — and a
     * bare number: "1. Practice Game, Until Now" is how most translated web novels label a
     * chapter, and a contents list made only of those used to look like front matter from end to
     * end.
     */
    private val CHAPTER_TITLE = Regex(
        """^\s*((chapter|part|prologue|epilogue|interlude|book|volume|arc)\b|\d{1,4}\s*[.):\-–—]\s*\S|[IVXLC]{1,6}\s*[.):\-–—]\s*\S)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * How many leading documents are front matter, given the first chapter the contents name.
     *
     * Front matter is a short run at the front of the book: a cover, a title page, a synopsis, a
     * table of contents. A contents list whose only "Chapter" label sits near the end — a book
     * that numbers its chapters "1. …" until the last few, which then read "Chapter 329" — would
     * otherwise mark the whole book as front matter, and every chapter would lose its number:
     * the reader said "Front matter" on every page. Past this limit the label is not trusted and
     * the book is read with no front matter at all, which is the safe way to be wrong.
     */
    private fun frontMatterCount(firstStoryIndex: Int, spineSize: Int): Int {
        if (firstStoryIndex <= 0) return 0
        val limit = (spineSize / 10).coerceIn(3, 30)
        return if (firstStoryIndex <= limit) firstStoryIndex else 0
    }

    private fun buildTocTitleMap(zip: ZipFile, opf: OpfInfo): Map<String, String> {
        val map = linkedMapOf<String, String>()

        opf.navHref?.let { navHref ->
            val navPath = resolvePath(opf.opfDir, navHref)
            val navDir = navPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            getZipEntryIgnoreCase(zip, navPath)?.let { entry ->
                runCatching {
                    val html = zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).readText()
                    val doc = Jsoup.parse(html)
                    val tocNav = doc.select("nav[epub\\:type=toc], nav[role=doc-toc], nav#toc").firstOrNull()
                        ?: doc.select("nav").firstOrNull()
                    tocNav?.select("a[href]")?.forEach { a ->
                        val rawHref = a.attr("href").trim()
                        val label = a.text().trim()
                        if (rawHref.substringBefore('#').substringBefore('?').isNotBlank() && label.isNotBlank()) {
                            val resolved = normalizePath(resolvePath(navDir, rawHref))
                            map.putIfAbsent(resolved, label)
                        }
                    }
                }
            }
        }

        if (map.isEmpty() && opf.ncxHref != null) {
            val ncxPath = resolvePath(opf.opfDir, opf.ncxHref)
            val ncxDir = ncxPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            getZipEntryIgnoreCase(zip, ncxPath)?.let { entry ->
                runCatching {
                    zip.getInputStream(entry).use { stream ->
                        val parser = Xml.newPullParser()
                        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                        parser.setInput(stream, "UTF-8")
                        var currentLabel = ""
                        var inNavLabel = false
                        var event = parser.eventType
                        while (event != XmlPullParser.END_DOCUMENT) {
                            when (event) {
                                XmlPullParser.START_TAG -> {
                                    when (parser.name.lowercase(Locale.ROOT)) {
                                        "navlabel" -> inNavLabel = true
                                        "text" -> if (inNavLabel) currentLabel = readTextSafe(parser)
                                        "content" -> {
                                            val rawSrc = parser.getAttributeValue(null, "src").orEmpty().trim()
                                            if (rawSrc.substringBefore('#').substringBefore('?').isNotBlank() && currentLabel.isNotBlank()) {
                                                val resolved = normalizePath(resolvePath(ncxDir, rawSrc))
                                                map.putIfAbsent(resolved, currentLabel.trim())
                                            }
                                        }
                                    }
                                }
                                XmlPullParser.END_TAG -> {
                                    if (parser.name.equals("navLabel", ignoreCase = true)) {
                                        inNavLabel = false
                                    } else if (parser.name.equals("navPoint", ignoreCase = true)) {
                                        currentLabel = ""
                                    }
                                }
                            }
                            event = parser.next()
                        }
                    }
                }
            }
        }

        return map
    }

    private fun extractTitleFromHtmlQuick(zip: ZipFile, path: String): String? {
        return runCatching {
            val entry = getZipEntryIgnoreCase(zip, path) ?: return null
            val bytes = zip.getInputStream(entry).use { stream ->
                val buf = ByteArray(4096)
                val read = stream.read(buf)
                if (read > 0) String(buf, 0, read, StandardCharsets.UTF_8) else ""
            }
            val doc = Jsoup.parse(bytes)
            doc.select("h1, h2, h3").firstOrNull()?.text()?.trim()?.takeIf { it.isNotBlank() && it.length <= 90 }
                ?: doc.title().trim().takeIf { it.isNotBlank() && it.length <= 90 }
        }.getOrNull()
    }

    private fun saveCoverThumbnail(
        context: Context,
        zip: ZipFile,
        coverEntryPath: String,
        fileKey: String,
        overwriteIfPresent: Boolean = false
    ): String? {
        return runCatching {
            val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
            val hash = sha256(fileKey)
            val target = File(coversDir, "$hash.jpg")
            if (!overwriteIfPresent && target.exists() && target.length() > 0L) return target.absolutePath

            val entry = getZipEntryIgnoreCase(zip, coverEntryPath) ?: return null
            val rawBytes = zip.getInputStream(entry).use { it.readBytes() }
            if (rawBytes.isEmpty()) return null

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            var sampleSize = 1
            while (boundsOpts.outWidth / sampleSize > 360 || boundsOpts.outHeight / sampleSize > 520) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null

            FileOutputStream(target).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            bmp.recycle()
            target.absolutePath
        }.getOrNull()
    }

    /**
     * A readable copy of a book for sharing.
     *
     * The book itself when it is a plain path, a cache copy when it arrived as a content URI, and
     * always under `cache/share/` so the FileProvider can hand it out. Null when it cannot be read,
     * which the caller shows as a message rather than a silent no-op.
     */
    fun copyBookForSharing(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean,
        title: String
    ): File? {
        val source = resolveReadableZipFile(context, fileKey, isDirectPath) ?: return null
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val safeName = title.ifBlank { "book" }
            .replace(Regex("[^A-Za-z0-9 _-]"), "_")
            .trim()
            .take(60)
            .ifBlank { "book" }
        val target = File(dir, "$safeName.epub")
        return runCatching {
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
            }
            target
        }.getOrNull()
    }

    private fun resolveReadableZipFile(
        context: Context,
        fileKey: String,
        isDirectPath: Boolean
    ): File? {
        return if (isDirectPath) {
            File(fileKey).takeIf { it.exists() && it.canRead() }
        } else {
            copyUriToTemp(context, Uri.parse(fileKey)) ?: run {
                // Only after the original URI cannot be read. No path/name guesses,
                // no mutation of the identity key, and all alternate content routes
                // are staged into a temp file just like the primary route.
                alternateReadUris(context, fileKey).firstNotNullOfOrNull {
                    copyUriToTemp(context, Uri.parse(it))
                }
            }
        }
    }

    private fun alternateReadUris(context: Context, fileKey: String): List<String> {
        val app = context.applicationContext as? LexiVoiceApplication ?: return emptyList()
        return runCatching {
            runBlocking(Dispatchers.IO) {
                app.libraryRepository.getAlternateEpubReadUris(fileKey)
            }
        }.getOrDefault(emptyList())
    }

    private fun openEphemeralReadStream(context: Context, fileKey: String): InputStream? {
        fun open(rawUri: String): InputStream? =
            runCatching { context.contentResolver.openInputStream(Uri.parse(rawUri)) }.getOrNull()
        return open(fileKey) ?: alternateReadUris(context, fileKey).firstNotNullOfOrNull(::open)
    }

    private fun copyUriToTemp(context: Context, uri: Uri): File? {
        if (com.example.export.StoragePreflight.preflightTempEpubStaging(context, uri) is com.example.export.PreflightVerdict.Insufficient) {
            return null
        }
        var temp: File? = null
        return try {
            val file = File.createTempFile("lexi_epub_", ".epub", context.cacheDir)
            temp = file
            val opened = context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(file).use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
                true
            } ?: false
            if (opened) file else {
                file.delete()
                null
            }
        } catch (_: Throwable) {
            runCatching { temp?.delete() }
            null
        }
    }

    private fun getZipEntryIgnoreCase(zip: ZipFile, targetPath: String): ZipEntry? {
        val clean = normalizePath(targetPath)
        zip.getEntry(clean)?.let { return it }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (normalizePath(e.name).equals(clean, ignoreCase = true)) return e
        }
        return null
    }

    private fun resolvePath(baseDir: String, relative: String): String {
        val rawPart = relative.substringBefore('#').substringBefore('?')
        val decoded = decodeHref(rawPart)
        val cleanRel = decoded.trimStart('/')
        if (decoded.startsWith("/")) return normalizePath(cleanRel)
        return normalizePath("$baseDir$cleanRel")
    }

    private fun normalizePath(path: String): String {
        val parts = path.replace('\\', '/').split('/')
        val stack = ArrayDeque<String>()
        for (p in parts) {
            when (p) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(p)
            }
        }
        return stack.joinToString("/")
    }

    fun normalizeZipPath(path: String): String = normalizePath(path)

    private fun decodeHref(raw: String): String {
        return CanonicalMediaIdentity.percentDecode(raw)
    }

    private fun readTextSafe(parser: XmlPullParser, requireClosed: Boolean = false): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(parser.text.orEmpty())
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        check(!requireClosed || depth == 0) { "Unclosed EPUB metadata element." }
        return sb.toString().trim()
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun defaultMetadata(fileName: String): EpubIndexedMetadata {
        return EpubIndexedMetadata(
            title = fileName.removeSuffix(".epub").removeSuffix(".EPUB").ifBlank { "Untitled Book" },
            author = "Unknown Author",
            language = "",
            coverPath = null,
            chapterCount = 1
        )
    }
}
