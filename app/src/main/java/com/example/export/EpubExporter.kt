package com.example.export

import android.content.Context
import android.net.Uri
import com.example.audiobook.CanonicalMediaIdentity
import com.example.data.db.PronunciationRuleEntity
import com.example.epub.EpubParser
import com.example.tts.PronunciationProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

data class EpubExportResult(
    val success: Boolean,
    val processedChapters: Int = 0,
    val totalEntries: Int = 0,
    val errorMessage: String? = null
)

/**
 * Metadata written into the exported copy's OPF. Null fields are left as they are,
 * so exporting without opening the metadata dialog behaves exactly as before.
 */
data class EpubMetadataOverride(
    val title: String? = null,
    val subtitle: String? = null,
    val author: String? = null,
    val publisher: String? = null,
    val language: String? = null,
    val date: String? = null,
    val identifier: String? = null,
    val rights: String? = null,
    val series: String? = null,
    val seriesIndex: String? = null,
    val subjects: List<String> = emptyList(),
    val synopsis: String? = null,
    val coverBytes: ByteArray? = null,
    val coverFileName: String? = null,
    val coverMimeType: String? = null
)

object EpubExporter {

    private const val NS_CONTAINER = "urn:oasis:names:tc:opendocument:xmlns:container"
    private const val NS_OPF = "http://www.idpf.org/2007/opf"
    private const val NS_DC = "http://purl.org/dc/elements/1.1/"

    suspend fun exportEditedEpubToUri(
        context: Context,
        sourceFileKey: String,
        isDirectPath: Boolean,
        bookId: Long?,
        visualRules: List<PronunciationRuleEntity>,
        destinationUri: Uri,
        metadata: EpubMetadataOverride? = null,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): EpubExportResult = withContext(Dispatchers.IO) {
        val preflight = StoragePreflight.preflightEditedEpub(
            context = context,
            sourceFileKey = sourceFileKey,
            isDirectPath = isDirectPath,
            coverOverrideBytes = metadata?.coverBytes?.size?.toLong() ?: 0L,
            destinationUri = destinationUri
        )
        if (preflight is PreflightVerdict.Insufficient) {
            return@withContext EpubExportResult(
                success = false,
                errorMessage = preflight.message
            )
        }

        val opened = EpubParser.openReadableZip(context, sourceFileKey, isDirectPath)
            ?: return@withContext EpubExportResult(
                success = false,
                errorMessage = "Unable to open source EPUB archive."
            )
        val (zip, tempFile) = opened
        var localStagingTemp: java.io.File? = null
        try {
            val activeRules = visualRules.filter { it.isEnabled && it.applyToReaderText && it.findText.isNotEmpty() }
            if (destinationUri.scheme.equals("file", ignoreCase = true)) {
                val destPath = destinationUri.path
                    ?: return@withContext EpubExportResult(success = false, errorMessage = "Cannot open output destination.")
                val destFile = java.io.File(destPath)
                val parent = destFile.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    return@withContext EpubExportResult(success = false, errorMessage = "Cannot create destination folder.")
                }
                val tempDest = java.io.File(
                    parent ?: destFile.absoluteFile.parentFile,
                    ".${destFile.name}.${java.util.UUID.randomUUID().toString().take(8)}.tmp"
                )
                localStagingTemp = tempDest
                val result = tempDest.outputStream().use { stream ->
                    exportEditedEpubToStream(
                        zip = zip,
                        bookId = bookId,
                        visualRules = activeRules,
                        outputStream = stream,
                        metadata = metadata,
                        onProgress = onProgress
                    )
                }
                if (!result.success) {
                    runCatching { tempDest.delete() }
                    return@withContext result
                }
                if (destFile.exists() && !destFile.delete()) {
                    runCatching { tempDest.delete() }
                    return@withContext EpubExportResult(
                        success = false,
                        errorMessage = "Could not replace destination EPUB. Previous file was preserved."
                    )
                }
                if (!tempDest.renameTo(destFile)) {
                    runCatching { tempDest.delete() }
                    return@withContext EpubExportResult(
                        success = false,
                        errorMessage = "Could not finalize destination EPUB."
                    )
                }
                localStagingTemp = null
                result
            } else {
                val out = context.contentResolver.openOutputStream(destinationUri)
                    ?: return@withContext EpubExportResult(
                        success = false,
                        errorMessage = "Cannot open output destination."
                    )
                out.use { stream ->
                    exportEditedEpubToStream(
                        zip = zip,
                        bookId = bookId,
                        visualRules = activeRules,
                        outputStream = stream,
                        metadata = metadata,
                        onProgress = onProgress
                    )
                }
            }
        } catch (t: Throwable) {
            runCatching { localStagingTemp?.delete() }
            val msg = if (StoragePreflight.isOutOfSpaceError(t)) {
                "Not enough storage space to finish writing the edited EPUB. Free up storage and try again. Your original book was not modified."
            } else {
                t.message ?: "EPUB export failed."
            }
            EpubExportResult(success = false, errorMessage = msg)
        } finally {
            runCatching { localStagingTemp?.delete() }
            runCatching { zip.close() }
            runCatching { tempFile?.delete() }
        }
    }

    /**
     * Writes the edited copy straight to [outputStream].
     *
     * **Callers must pre-filter [visualRules] on `isEnabled` and `applyToReaderText`.**
     * The gate lives in [exportEditedEpubToUri] (and in the DAO query behind it), not in
     * the per-rule predicates below — `applyAnchoredTerms` deliberately does not repeat
     * it. Calling this directly with an unfiltered list would apply rules the user has
     * turned off.
     */
    internal fun exportEditedEpubToStream(
        zip: java.util.zip.ZipFile,
        bookId: Long?,
        visualRules: List<PronunciationRuleEntity>,
        outputStream: OutputStream,
        metadata: EpubMetadataOverride? = null,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): EpubExportResult {
        val entriesList = zip.entries().toList().filter { !it.isDirectory }
        val total = entriesList.size.coerceAtLeast(1)
        var processedCount = 0
        var htmlDocsProcessed = 0

        val opfEntry = resolveActiveOpfEntry(zip, entriesList)
        val opfBytesForCover = opfEntry?.let { entry ->
            runCatching { zip.getInputStream(entry).use { it.readBytes() } }.getOrNull()
        }
        val coverBytes = metadata?.coverBytes
        val coverInfo = if (coverBytes != null) {
            sniffImageType(coverBytes, metadata.coverMimeType, metadata.coverFileName)
        } else {
            null
        }

        val existingCoverTarget = if (opfEntry != null && opfBytesForCover != null) {
            resolveCoverTarget(entriesList, opfEntry.name, opfBytesForCover)
        } else {
            null
        }
        val opfDir = opfEntry?.name?.substringBeforeLast('/', "") ?: ""

        val coverPlan = if (coverBytes != null && coverInfo != null && opfEntry != null) {
            planCoverUpdate(
                entriesList = entriesList,
                opfDir = opfDir,
                existingTarget = existingCoverTarget,
                imageInfo = coverInfo
            )
        } else {
            null
        }

        val existingEntryNames = entriesList.map { it.name }.toSet()
        val shouldRewriteOpf = metadata != null && (!metadata.isEmpty() || coverPlan != null)

        ZipOutputStream(BufferedOutputStream(outputStream)).use { zos ->
            // 1. Write `mimetype` FIRST, uncompressed (STORED) per OCF/EPUB specification
            val mimeZipEntry = entriesList.firstOrNull { it.name.equals("mimetype", ignoreCase = true) }
            val mimeBytes = if (mimeZipEntry != null) {
                zip.getInputStream(mimeZipEntry).use { it.readBytes() }
            } else {
                "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            }
            val crc = CRC32().apply { update(mimeBytes) }.value
            val storedEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                this.crc = crc
            }
            zos.putNextEntry(storedEntry)
            zos.write(mimeBytes)
            zos.closeEntry()
            processedCount++
            onProgress(processedCount, total)

            // 2. Stream remaining entries: transform HTML/XHTML TextNodes, update active OPF and cover, copy all others verbatim
            for (entry in entriesList) {
                if (entry.name.equals("mimetype", ignoreCase = true)) continue

                val lower = entry.name.lowercase(Locale.ROOT)
                val isHtmlEntry = lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")
                val isActiveOpf = opfEntry != null && entry.name == opfEntry.name

                if (coverPlan != null && coverBytes != null && entry.name == coverPlan.replacedOldEntryName) {
                    if (coverPlan.writeAtExistingEntry) {
                        zos.putNextEntry(ZipEntry(entry.name))
                        zos.write(coverBytes)
                        zos.closeEntry()
                    }
                    // If replacedOldEntryName differs from targetEntryName (extension change), omit old stale entry here
                    // and emit targetEntryName cleanly below (or in place if target already exists).
                } else if (coverPlan != null && coverBytes != null && !coverPlan.writeAtExistingEntry && entry.name == coverPlan.targetEntryName) {
                    zos.putNextEntry(ZipEntry(coverPlan.targetEntryName))
                    zos.write(coverBytes)
                    zos.closeEntry()
                } else if (isActiveOpf && shouldRewriteOpf && metadata != null) {
                    val rawBytes = zip.getInputStream(entry).use { it.readBytes() }
                    zos.putNextEntry(ZipEntry(entry.name))
                    zos.write(rewriteOpfMetadata(rawBytes, metadata, coverPlan))
                    zos.closeEntry()
                } else if (isHtmlEntry && (visualRules.isNotEmpty() || coverPlan?.renamePair != null)) {
                    val rawBytes = zip.getInputStream(entry).use { it.readBytes() }
                    var outBytes = if (visualRules.isNotEmpty()) {
                        htmlDocsProcessed++
                        transformHtmlDocumentBytes(
                            rawBytes = rawBytes,
                            entryName = entry.name,
                            bookId = bookId,
                            visualRules = visualRules
                        )
                    } else {
                        rawBytes
                    }
                    val rename = coverPlan?.renamePair
                    if (rename != null) {
                        outBytes = rewriteHtmlCoverReferences(
                            rawBytes = outBytes,
                            htmlEntryName = entry.name,
                            oldCoverEntry = rename.first,
                            newCoverEntry = rename.second
                        )
                    }
                    zos.putNextEntry(ZipEntry(entry.name))
                    zos.write(outBytes)
                    zos.closeEntry()
                } else {
                    zos.putNextEntry(ZipEntry(entry.name))
                    zip.getInputStream(entry).use { input ->
                        input.copyTo(zos, bufferSize = 32 * 1024)
                    }
                    zos.closeEntry()
                }
                processedCount++
                onProgress(processedCount, total)
            }

            if (coverPlan != null && !coverPlan.writeAtExistingEntry && coverPlan.targetEntryName !in existingEntryNames) {
                zos.putNextEntry(ZipEntry(coverPlan.targetEntryName))
                zos.write(coverBytes!!)
                zos.closeEntry()
            }
        }

        return EpubExportResult(
            success = true,
            processedChapters = htmlDocsProcessed,
            totalEntries = entriesList.size
        )
    }

    internal fun transformHtmlDocumentBytes(
        rawBytes: ByteArray,
        entryName: String,
        bookId: Long?,
        visualRules: List<PronunciationRuleEntity>
    ): ByteArray {
        val rawHtml = String(rawBytes, StandardCharsets.UTF_8)
        val isXmlXhtml = entryName.lowercase(Locale.ROOT).endsWith(".xhtml") ||
            rawHtml.trimStart().startsWith("<?xml", ignoreCase = true) ||
            rawHtml.contains("xmlns=\"http://www.w3.org/1999/xhtml\"", ignoreCase = true)

        val doc = if (isXmlXhtml) {
            Jsoup.parse(rawHtml, "", Parser.xmlParser())
        } else {
            Jsoup.parse(rawHtml)
        }
        doc.outputSettings()
            .prettyPrint(false)
            .charset(StandardCharsets.UTF_8)
        if (isXmlXhtml) {
            doc.outputSettings().syntax(Document.OutputSettings.Syntax.xml)
        }

        val bodyNode = doc.selectFirst("body") ?: doc
        val editor = com.example.epub.ReaderParagraphEdits
        bodyNode.select("[${editor.LOCAL_MARKER}],[${editor.EDITED}]").forEach {
            it.removeAttr(editor.LOCAL_MARKER).removeAttr(editor.EDITED)
        }
        // Resolve every location against untouched source, before book-wide text.
        val sourceKey = entryName.replace('\\', '/').trimStart('/')
        val legacy = com.example.epub.ReaderLegacyWordEdits
        val legacyHits = legacy.planExport(bodyNode, sourceKey, visualRules, bookId).toMutableList()
        val paragraphTargets = editor.exportTargets(bodyNode, sourceKey, visualRules, bookId)
        editor.applyExportRanges(bodyNode, sourceKey, visualRules, bookId, legacyHits)
        paragraphTargets.forEach { target ->
            if (target.formattedCopy != null) target.element.replaceWith(target.formattedCopy.attr(editor.EDITED, "true"))
            else target.element.text(target.replacement).attr(editor.EDITED, "true")
        }
        legacy.apply(bodyNode, legacyHits)
        val textWideRules = visualRules.filterNot(editor::isLocalRule)
        PronunciationProcessor.applyReaderRulesToTextNodes(
            root = bodyNode,
            rules = textWideRules,
            bookId = bookId,
            skipTags = setOf("script", "style", "svg", "noscript", "rt", "rp"),
            protectLocationEdits = true
        )
        bodyNode.select("[${editor.LOCAL_MARKER}]").forEach { it.unwrap() }
        bodyNode.select("[${editor.EDITED}]").forEach { it.removeAttr(editor.EDITED) }
        val titleEl = doc.selectFirst("head > title, title")
        if (titleEl != null) {
            PronunciationProcessor.applyReaderRulesToTextNodes(
                root = titleEl,
                rules = textWideRules,
                bookId = bookId,
                skipTags = emptySet()
            )
        }

        val baos = ByteArrayOutputStream(rawBytes.size.coerceAtLeast(1024))
        baos.write(doc.outerHtml().toByteArray(StandardCharsets.UTF_8))
        return baos.toByteArray()
    }

    private data class CoverImageInfo(
        val mediaType: String,
        val extension: String
    )

    private data class ExistingCoverTarget(
        val itemId: String,
        val rawHref: String,
        val entryName: String,
        val declaredMediaType: String
    )

    private data class CoverPlan(
        val existingItemId: String?,
        val newItemId: String,
        val manifestHref: String,
        val mediaType: String,
        val targetEntryName: String,
        val replacedOldEntryName: String?,
        val writeAtExistingEntry: Boolean
    ) {
        val renamePair: Pair<String, String>?
            get() = if (replacedOldEntryName != null && replacedOldEntryName != targetEntryName) {
                replacedOldEntryName to targetEntryName
            } else {
                null
            }
    }

    private fun resolveActiveOpfEntry(
        zip: java.util.zip.ZipFile,
        entriesList: List<ZipEntry>
    ): ZipEntry? {
        val containerEntry = entriesList.firstOrNull {
            EpubParser.normalizeZipPath(it.name).equals("META-INF/container.xml", ignoreCase = true)
        }
        if (containerEntry != null) {
            val containerBytes = runCatching { zip.getInputStream(containerEntry).use { it.readBytes() } }.getOrNull()
            val containerDoc = containerBytes?.let { runCatching { parseXmlSafe(it) }.getOrNull() }
            if (containerDoc != null) {
                val rootfiles = elementsByLocalName(containerDoc, "rootfile", NS_CONTAINER)
                val fullPath = rootfiles.firstOrNull()
                    ?.getAttribute("full-path")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                if (fullPath != null) {
                    val decoded = CanonicalMediaIdentity.percentDecode(fullPath)
                    val targetNorm = EpubParser.normalizeZipPath(decoded)
                    val exact = entriesList.firstOrNull { EpubParser.normalizeZipPath(it.name) == targetNorm }
                    if (exact != null) return exact
                    val ci = entriesList.firstOrNull { EpubParser.normalizeZipPath(it.name).equals(targetNorm, ignoreCase = true) }
                    if (ci != null) return ci
                }
            }
        }
        return entriesList.firstOrNull { it.name.lowercase(Locale.ROOT).endsWith(".opf") }
    }

    private fun sniffImageType(
        bytes: ByteArray,
        declaredMime: String?,
        fileName: String?
    ): CoverImageInfo {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) {
            return CoverImageInfo("image/png", "png")
        }
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return CoverImageInfo("image/jpeg", "jpg")
        }
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            return CoverImageInfo("image/gif", "gif")
        }
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return CoverImageInfo("image/webp", "webp")
        }
        val mimeNorm = declaredMime?.trim()?.lowercase(Locale.ROOT)
        val extFromName = fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
        return when {
            mimeNorm == "image/png" || extFromName == "png" -> CoverImageInfo("image/png", "png")
            mimeNorm == "image/gif" || extFromName == "gif" -> CoverImageInfo("image/gif", "gif")
            mimeNorm == "image/webp" || extFromName == "webp" -> CoverImageInfo("image/webp", "webp")
            else -> CoverImageInfo("image/jpeg", "jpg")
        }
    }

    private fun resolveCoverTarget(
        entriesList: List<ZipEntry>,
        opfEntryName: String,
        opfBytes: ByteArray
    ): ExistingCoverTarget? {
        val doc = runCatching { parseXmlSafe(opfBytes) }.getOrNull() ?: return null
        val metadataEl = elementsByLocalName(doc, "metadata", NS_OPF).firstOrNull()
        val manifestEl = elementsByLocalName(doc, "manifest", NS_OPF).firstOrNull() ?: return null
        val items = directChildElements(manifestEl, "item", NS_OPF)

        val propCoverItem = items.firstOrNull { item ->
            item.getAttribute("properties")
                .split(Regex("\\s+"))
                .any { it.equals("cover-image", ignoreCase = true) }
        }
        val coverIdFromMeta = metadataEl?.let { md ->
            directChildElements(md, "meta", NS_OPF)
                .firstOrNull { it.getAttribute("name").equals("cover", ignoreCase = true) }
                ?.getAttribute("content")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }
        val chosenItem = propCoverItem
            ?: coverIdFromMeta?.let { id -> items.firstOrNull { it.getAttribute("id") == id } }
            ?: return null

        val itemId = chosenItem.getAttribute("id").trim()
        val rawHref = chosenItem.getAttribute("href").trim()
        if (itemId.isBlank() || rawHref.isBlank()) return null

        val opfDir = opfEntryName.substringBeforeLast('/', "")
        val decodedHref = CanonicalMediaIdentity.percentDecode(rawHref.substringBefore('#').substringBefore('?'))
        val resolvedNorm = normalizeRelativeToDir(opfDir, decodedHref)
        val matchedEntry = entriesList.firstOrNull { EpubParser.normalizeZipPath(it.name) == resolvedNorm }
            ?: entriesList.firstOrNull { EpubParser.normalizeZipPath(it.name).equals(resolvedNorm, ignoreCase = true) }
            ?: normalizeRelativeToDir(opfDir, rawHref.substringBefore('#').substringBefore('?')).let { rawNorm ->
                entriesList.firstOrNull { EpubParser.normalizeZipPath(it.name) == rawNorm }
            }
            ?: return null

        return ExistingCoverTarget(
            itemId = itemId,
            rawHref = rawHref,
            entryName = matchedEntry.name,
            declaredMediaType = chosenItem.getAttribute("media-type").trim()
        )
    }

    private fun planCoverUpdate(
        entriesList: List<ZipEntry>,
        opfDir: String,
        existingTarget: ExistingCoverTarget?,
        imageInfo: CoverImageInfo
    ): CoverPlan {
        val usedEntries = entriesList.map { it.name }.toSet()
        if (existingTarget == null) {
            var candidateRel = "lexi-cover.${imageInfo.extension}"
            var candidateEntry = if (opfDir.isEmpty()) candidateRel else "$opfDir/$candidateRel"
            var counter = 2
            while (candidateEntry in usedEntries) {
                candidateRel = "lexi-cover-$counter.${imageInfo.extension}"
                candidateEntry = if (opfDir.isEmpty()) candidateRel else "$opfDir/$candidateRel"
                counter++
            }
            return CoverPlan(
                existingItemId = null,
                newItemId = "lexi-cover-image",
                manifestHref = candidateRel,
                mediaType = imageInfo.mediaType,
                targetEntryName = candidateEntry,
                replacedOldEntryName = null,
                writeAtExistingEntry = false
            )
        }

        val existingMimeNorm = normalizeImageMime(existingTarget.declaredMediaType)
        val existingExtNorm = normalizeImageExt(existingTarget.entryName.substringAfterLast('.', ""))
        val compatibleMime = existingMimeNorm.isEmpty() || existingMimeNorm == imageInfo.mediaType
        val compatibleExt = existingExtNorm.isEmpty() || existingExtNorm == imageInfo.extension

        if (compatibleMime && compatibleExt) {
            val safeHref = if (isValidEncodedRelativeHref(existingTarget.rawHref)) {
                existingTarget.rawHref
            } else {
                computeRelativeHref(opfDir, existingTarget.entryName)
            }
            return CoverPlan(
                existingItemId = existingTarget.itemId,
                newItemId = existingTarget.itemId,
                manifestHref = safeHref,
                mediaType = imageInfo.mediaType,
                targetEntryName = existingTarget.entryName,
                replacedOldEntryName = existingTarget.entryName,
                writeAtExistingEntry = true
            )
        }

        val oldEntry = existingTarget.entryName
        val oldEntryDir = oldEntry.substringBeforeLast('/', "")
        val oldBase = oldEntry.substringAfterLast('/').substringBeforeLast('.')
        var newEntry = if (oldEntryDir.isEmpty()) "$oldBase.${imageInfo.extension}" else "$oldEntryDir/$oldBase.${imageInfo.extension}"
        var suffix = 2
        while (newEntry != oldEntry && newEntry in usedEntries) {
            newEntry = if (oldEntryDir.isEmpty()) {
                "$oldBase-updated-$suffix.${imageInfo.extension}"
            } else {
                "$oldEntryDir/$oldBase-updated-$suffix.${imageInfo.extension}"
            }
            suffix++
        }
        val relHref = computeRelativeHref(opfDir, newEntry)
        return CoverPlan(
            existingItemId = existingTarget.itemId,
            newItemId = existingTarget.itemId,
            manifestHref = relHref,
            mediaType = imageInfo.mediaType,
            targetEntryName = newEntry,
            replacedOldEntryName = oldEntry,
            writeAtExistingEntry = false
        )
    }

    private fun normalizeImageMime(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
        "image/jpg", "image/jpeg" -> "image/jpeg"
        "image/png" -> "image/png"
        "image/gif" -> "image/gif"
        "image/webp" -> "image/webp"
        else -> raw.trim().lowercase(Locale.ROOT)
    }

    private fun normalizeImageExt(ext: String): String = when (ext.trim().lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "jpg"
        "png" -> "png"
        "gif" -> "gif"
        "webp" -> "webp"
        else -> ""
    }

    private fun normalizeRelativeToDir(baseDir: String, relativeHref: String): String {
        val clean = relativeHref.trimStart('/')
        val joined = if (relativeHref.startsWith("/") || baseDir.isEmpty()) clean else "$baseDir/$clean"
        return EpubParser.normalizeZipPath(joined)
    }

    internal fun computeRelativeHref(fromDir: String, targetEntry: String): String {
        val fromParts = if (fromDir.isEmpty()) emptyList() else EpubParser.normalizeZipPath(fromDir).split('/')
        val toParts = EpubParser.normalizeZipPath(targetEntry).split('/')
        var common = 0
        while (common < fromParts.size && common < toParts.size && fromParts[common] == toParts[common]) {
            common++
        }
        val upCount = fromParts.size - common
        val resultParts = MutableList(upCount) { ".." } + toParts.drop(common)
        return resultParts.mapIndexed { idx, segment ->
            if (segment == "..") segment else encodeUriPathSegment(segment, isFirstSegment = idx == 0)
        }.joinToString("/")
    }

    internal fun encodeUriPathSegment(segment: String, isFirstSegment: Boolean = false): String {
        val bytes = segment.toByteArray(StandardCharsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            val ch = code.toChar()
            val isUnreserved = (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') ||
                ch == '-' || ch == '.' || ch == '_' || ch == '~'
            val isSafeSubDelim = ch == '!' || ch == '$' || ch == '&' || ch == '\'' ||
                ch == '(' || ch == ')' || ch == '*' || ch == '+' || ch == ',' ||
                ch == ';' || ch == '='
            val isSafeExtra = ch == '@' || (ch == ':' && !isFirstSegment)
            if (isUnreserved || isSafeSubDelim || isSafeExtra) {
                out.append(ch)
            } else {
                out.append('%')
                out.append(HEX_DIGITS[(code ushr 4) and 0x0F])
                out.append(HEX_DIGITS[code and 0x0F])
            }
        }
        return out.toString()
    }

    private fun isValidEncodedRelativeHref(rawHref: String): Boolean {
        val pathPart = rawHref.substringBefore('#').substringBefore('?')
        if (pathPart.isEmpty()) return false
        var i = 0
        while (i < pathPart.length) {
            val ch = pathPart[i]
            if (ch == '%') {
                if (i + 2 >= pathPart.length) return false
                if (pathPart.substring(i + 1, i + 3).toIntOrNull(16) == null) return false
                i += 3
                continue
            }
            val validChar = (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') ||
                ch == '-' || ch == '.' || ch == '_' || ch == '~' ||
                ch == '!' || ch == '$' || ch == '&' || ch == '\'' ||
                ch == '(' || ch == ')' || ch == '*' || ch == '+' || ch == ',' ||
                ch == ';' || ch == '=' || ch == ':' || ch == '@' || ch == '/'
            if (!validChar) return false
            i++
        }
        return true
    }

    private val HEX_DIGITS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F')

    private fun rewriteHtmlCoverReferences(
        rawBytes: ByteArray,
        htmlEntryName: String,
        oldCoverEntry: String,
        newCoverEntry: String
    ): ByteArray {
        val oldNorm = EpubParser.normalizeZipPath(oldCoverEntry)
        val rawHtml = String(rawBytes, StandardCharsets.UTF_8)
        if (!rawHtml.contains("<img", ignoreCase = true) && !rawHtml.contains("<image", ignoreCase = true)) {
            return rawBytes
        }
        val isXmlXhtml = htmlEntryName.lowercase(Locale.ROOT).endsWith(".xhtml") ||
            rawHtml.trimStart().startsWith("<?xml", ignoreCase = true) ||
            rawHtml.contains("xmlns=\"http://www.w3.org/1999/xhtml\"", ignoreCase = true)
        val doc = if (isXmlXhtml) Jsoup.parse(rawHtml, "", Parser.xmlParser()) else Jsoup.parse(rawHtml)
        doc.outputSettings().prettyPrint(false).charset(StandardCharsets.UTF_8)
        if (isXmlXhtml) doc.outputSettings().syntax(Document.OutputSettings.Syntax.xml)

        val htmlDir = htmlEntryName.substringBeforeLast('/', "")
        val updatedRelHref = computeRelativeHref(htmlDir, newCoverEntry)
        val sameEntry = oldNorm == EpubParser.normalizeZipPath(newCoverEntry)
        var changed = false

        fun rewriteAttr(el: org.jsoup.nodes.Element, attrName: String) {
            val ref = el.attr(attrName)
            val delimIdx = ref.indexOfAny(charArrayOf('?', '#'))
            val pathPart = if (delimIdx >= 0) ref.substring(0, delimIdx) else ref
            val suffix = if (delimIdx >= 0) ref.substring(delimIdx) else ""
            val resolved = normalizeRelativeToDir(htmlDir, CanonicalMediaIdentity.percentDecode(pathPart))
            if (resolved == oldNorm) {
                if (sameEntry && isValidEncodedRelativeHref(pathPart)) return
                val replacement = updatedRelHref + suffix
                if (ref != replacement) {
                    el.attr(attrName, replacement)
                    changed = true
                }
            }
        }

        doc.select("img[src]").forEach { img -> rewriteAttr(img, "src") }
        doc.select("image").forEach { imageEl ->
            listOf("href", "xlink:href").forEach { attrName ->
                if (imageEl.hasAttr(attrName)) {
                    rewriteAttr(imageEl, attrName)
                }
            }
        }

        return if (changed) {
            doc.outerHtml().toByteArray(StandardCharsets.UTF_8)
        } else {
            rawBytes
        }
    }

    private fun rewriteOpfMetadata(
        bytes: ByteArray,
        metadata: EpubMetadataOverride,
        coverPlan: CoverPlan?
    ): ByteArray {
        val doc = parseXmlSafe(bytes)
        val packageEl = doc.documentElement
            ?: return bytes
        val isEpub3 = packageEl.getAttribute("version").trim().startsWith("3")
        val metadataEl = elementsByLocalName(packageEl, "metadata", NS_OPF).firstOrNull()
            ?: return bytes
        val manifestEl = elementsByLocalName(packageEl, "manifest", NS_OPF).firstOrNull()

        ensureDcNamespaceDeclared(packageEl, metadataEl)

        fun allMetadataChildren(localName: String, expectedNs: String): List<Element> =
            directChildElements(metadataEl, localName, expectedNs)

        fun setSingleDcElement(localName: String, value: String?, preferredId: String? = null): Element? {
            val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val existing = allMetadataChildren(localName, NS_DC)
            val target = preferredId?.let { id -> existing.firstOrNull { it.getAttribute("id") == id } }
                ?: existing.firstOrNull()
            return if (target != null) {
                target.textContent = trimmed
                target
            } else {
                val created = createDcElement(doc, metadataEl, localName)
                created.textContent = trimmed
                metadataEl.appendChild(created)
                created
            }
        }

        fun setNameMeta(metaName: String, value: String?) {
            val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val existing = allMetadataChildren("meta", NS_OPF)
                .filter { it.getAttribute("name").equals(metaName, ignoreCase = true) }
            if (existing.isNotEmpty()) {
                val first = existing.first()
                first.setAttribute("name", metaName)
                first.setAttribute("content", trimmed)
                existing.drop(1).forEach { metadataEl.removeChild(it) }
            } else {
                val created = createOpfElement(doc, metadataEl, "meta")
                created.setAttribute("name", metaName)
                created.setAttribute("content", trimmed)
                metadataEl.appendChild(created)
            }
        }

        // Collect EPUB3 title-type refinements before mutating titles.
        val allTitles = allMetadataChildren("title", NS_DC)
        val metaElements = allMetadataChildren("meta", NS_OPF)
        val titleTypeById = mutableMapOf<String, Pair<Element, String>>()
        for (meta in metaElements) {
            val refinesId = meta.getAttribute("refines").trim().removePrefix("#")
            val prop = meta.getAttribute("property").trim()
            if (refinesId.isNotBlank() && prop.equals("title-type", ignoreCase = true)) {
                titleTypeById[refinesId] = meta to meta.textContent.trim().lowercase(Locale.ROOT)
            }
        }

        var primaryTitleEl = allTitles.firstOrNull { el ->
            val id = el.getAttribute("id").trim()
            id.isNotBlank() && titleTypeById[id]?.second == "main"
        } ?: allTitles.firstOrNull { el ->
            val id = el.getAttribute("id").trim()
            val t = if (id.isNotBlank()) titleTypeById[id]?.second else null
            t == null || t !in setOf("subtitle", "collection", "edition", "short", "expanded")
        } ?: allTitles.firstOrNull()

        var subtitleTitleEl = allTitles.firstOrNull { el ->
            val id = el.getAttribute("id").trim()
            id.isNotBlank() && titleTypeById[id]?.second == "subtitle"
        }

        val newTitle = metadata.title?.trim()?.takeIf { it.isNotEmpty() }
        if (newTitle != null) {
            if (primaryTitleEl != null) {
                primaryTitleEl.textContent = newTitle
            } else {
                val created = createDcElement(doc, metadataEl, "title")
                created.textContent = newTitle
                if (subtitleTitleEl != null) {
                    metadataEl.insertBefore(created, subtitleTitleEl)
                } else {
                    metadataEl.insertBefore(created, metadataEl.firstChild)
                }
                primaryTitleEl = created
            }
        }
        // Guarantee primary title precedes subtitle element in DOM order if both exist.
        if (primaryTitleEl != null && subtitleTitleEl != null && primaryTitleEl !== subtitleTitleEl) {
            val childOrder = directChildElements(metadataEl)
            if (childOrder.indexOf(primaryTitleEl) > childOrder.indexOf(subtitleTitleEl)) {
                metadataEl.removeChild(primaryTitleEl)
                metadataEl.insertBefore(primaryTitleEl, subtitleTitleEl)
            }
        }

        val newSubtitle = metadata.subtitle?.trim()?.takeIf { it.isNotEmpty() }
        if (newSubtitle != null) {
            if (isEpub3) {
                if (subtitleTitleEl != null) {
                    subtitleTitleEl.textContent = newSubtitle
                    val existingSubId = subtitleTitleEl.getAttribute("id").trim()
                    val subId = existingSubId.ifBlank {
                        nextUniqueElementId(doc, "lexi-subtitle").also { subtitleTitleEl!!.setAttribute("id", it) }
                    }
                    if (titleTypeById[subId] == null) {
                        val refineMeta = createOpfElement(doc, metadataEl, "meta")
                        refineMeta.setAttribute("refines", "#$subId")
                        refineMeta.setAttribute("property", "title-type")
                        refineMeta.textContent = "subtitle"
                        metadataEl.insertBefore(refineMeta, subtitleTitleEl.nextSibling)
                    }
                } else {
                    val subId = nextUniqueElementId(doc, "lexi-subtitle")
                    val subTitle = createDcElement(doc, metadataEl, "title")
                    subTitle.setAttribute("id", subId)
                    subTitle.textContent = newSubtitle

                    val refineMeta = createOpfElement(doc, metadataEl, "meta")
                    refineMeta.setAttribute("refines", "#$subId")
                    refineMeta.setAttribute("property", "title-type")
                    refineMeta.textContent = "subtitle"

                    val anchor = primaryTitleEl?.nextSibling
                    if (anchor != null) {
                        metadataEl.insertBefore(refineMeta, anchor)
                        metadataEl.insertBefore(subTitle, refineMeta)
                    } else {
                        metadataEl.appendChild(subTitle)
                        metadataEl.appendChild(refineMeta)
                    }
                    subtitleTitleEl = subTitle
                }
            } else {
                setNameMeta("calibre:subtitle", newSubtitle)
            }
        }

        val uniqueAttrId = packageEl.getAttribute("unique-identifier").trim().takeIf { it.isNotBlank() }
        val newIdentifier = metadata.identifier?.trim()?.takeIf { it.isNotEmpty() }
        if (newIdentifier != null) {
            val identEl = setSingleDcElement("identifier", newIdentifier, preferredId = uniqueAttrId)
            if (identEl != null && uniqueAttrId == null) {
                val existingIdentId = identEl.getAttribute("id").trim()
                val assignedId = existingIdentId.ifBlank {
                    nextUniqueElementId(doc, "bookid").also { identEl.setAttribute("id", it) }
                }
                packageEl.setAttribute("unique-identifier", assignedId)
            }
        }

        setSingleDcElement("creator", metadata.author)
        setSingleDcElement("publisher", metadata.publisher)
        setSingleDcElement("language", metadata.language)
        setSingleDcElement("date", metadata.date)
        setSingleDcElement("rights", metadata.rights)
        setSingleDcElement("description", metadata.synopsis)

        if (metadata.subjects.isNotEmpty()) {
            val oldSubjects = allMetadataChildren("subject", NS_DC)
            val removedIds = oldSubjects.mapNotNull { it.getAttribute("id").trim().takeIf { id -> id.isNotBlank() } }.toSet()
            oldSubjects.forEach { metadataEl.removeChild(it) }
            if (removedIds.isNotEmpty()) {
                allMetadataChildren("meta", NS_OPF).forEach { meta ->
                    val refId = meta.getAttribute("refines").trim().removePrefix("#")
                    if (refId in removedIds) metadataEl.removeChild(meta)
                }
            }
            metadata.subjects.forEach { subject ->
                val clean = subject.trim()
                if (clean.isNotEmpty()) {
                    val el = createDcElement(doc, metadataEl, "subject")
                    el.textContent = clean
                    metadataEl.appendChild(el)
                }
            }
        }

        setNameMeta("calibre:series", metadata.series)
        setNameMeta("calibre:series_index", metadata.seriesIndex)

        if (coverPlan != null && manifestEl != null) {
            val items = directChildElements(manifestEl, "item", NS_OPF)
            val existingItem = coverPlan.existingItemId?.let { targetId ->
                items.firstOrNull { it.getAttribute("id") == targetId }
            }

            if (isEpub3) {
                // Ensure only the active cover item carries the EPUB3 `cover-image` property.
                for (item in items) {
                    if (item === existingItem) continue
                    val propsAttr = item.getAttribute("properties").trim()
                    if (propsAttr.isNotEmpty()) {
                        val remaining = propsAttr.split(Regex("\\s+"))
                            .filterNot { it.equals("cover-image", ignoreCase = true) }
                        if (remaining.isEmpty()) {
                            item.removeAttribute("properties")
                        } else {
                            item.setAttribute("properties", remaining.joinToString(" "))
                        }
                    }
                }
            }

            val finalCoverId: String
            if (existingItem != null) {
                finalCoverId = existingItem.getAttribute("id")
                existingItem.setAttribute("href", coverPlan.manifestHref)
                existingItem.setAttribute("media-type", coverPlan.mediaType)
                if (isEpub3) {
                    val props = existingItem.getAttribute("properties")
                        .split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .toMutableSet()
                    props.add("cover-image")
                    existingItem.setAttribute("properties", props.joinToString(" "))
                }
            } else {
                finalCoverId = nextUniqueElementId(doc, coverPlan.newItemId)
                val newItem = createOpfElement(doc, manifestEl, "item")
                newItem.setAttribute("id", finalCoverId)
                newItem.setAttribute("href", coverPlan.manifestHref)
                newItem.setAttribute("media-type", coverPlan.mediaType)
                if (isEpub3) {
                    newItem.setAttribute("properties", "cover-image")
                }
                manifestEl.appendChild(newItem)
            }
            setNameMeta("cover", finalCoverId)
        }

        val baos = ByteArrayOutputStream()
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.METHOD, "xml")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        }
        transformer.transform(DOMSource(doc), StreamResult(baos))
        return baos.toByteArray()
    }

    private fun parseXmlSafe(bytes: ByteArray): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { isExpandEntityReferences = false }
            runCatching { isXIncludeAware = false }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ ->
            org.xml.sax.InputSource(java.io.StringReader(""))
        }
        return builder.parse(ByteArrayInputStream(bytes))
    }

    private fun elementsByLocalName(node: Node, localName: String, expectedNamespace: String): List<Element> {
        val scope = if (node is org.w3c.dom.Document) node.documentElement ?: return emptyList() else node as? Element ?: return emptyList()
        val out = mutableListOf<Element>()
        fun walk(current: Node) {
            if (current.nodeType == Node.ELEMENT_NODE) {
                val el = current as Element
                val elLocal = el.localName ?: el.nodeName.substringAfter(':')
                val elNs = el.namespaceURI
                if (elLocal == localName && (elNs.isNullOrBlank() || elNs == expectedNamespace)) {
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

    private fun directChildElements(parent: Element, localName: String? = null, expectedNs: String? = null): List<Element> {
        val out = mutableListOf<Element>()
        var child = parent.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val el = child as Element
                if (localName == null) {
                    out += el
                } else {
                    val elLocal = el.localName ?: el.nodeName.substringAfter(':')
                    val elNs = el.namespaceURI
                    if (elLocal == localName && (expectedNs == null || elNs.isNullOrBlank() || elNs == expectedNs)) {
                        out += el
                    }
                }
            }
            child = child.nextSibling
        }
        return out
    }

    private fun ensureDcNamespaceDeclared(packageEl: Element, metadataEl: Element) {
        val hasDcOnMeta = metadataEl.hasAttribute("xmlns:dc")
        val hasDcOnPkg = packageEl.hasAttribute("xmlns:dc")
        if (!hasDcOnMeta && !hasDcOnPkg) {
            metadataEl.setAttribute("xmlns:dc", NS_DC)
        }
    }

    private fun createDcElement(doc: org.w3c.dom.Document, metadataEl: Element, localName: String): Element {
        val dcPrefix = findPrefixForNamespace(metadataEl, NS_DC) ?: "dc"
        return doc.createElementNS(NS_DC, "$dcPrefix:$localName")
    }

    private fun createOpfElement(doc: org.w3c.dom.Document, parent: Element, localName: String): Element {
        val ns = parent.namespaceURI
        val prefix = parent.prefix
        return if (!ns.isNullOrBlank()) {
            val qualified = if (!prefix.isNullOrBlank()) "$prefix:$localName" else localName
            doc.createElementNS(ns, qualified)
        } else {
            doc.createElement(localName)
        }
    }

    private fun findPrefixForNamespace(node: Node?, targetNs: String): String? {
        var cur: Node? = node
        while (cur != null && cur.nodeType == Node.ELEMENT_NODE) {
            val el = cur as Element
            val attrs = el.attributes
            for (i in 0 until attrs.length) {
                val attr = attrs.item(i)
                val attrName = attr.nodeName
                if (attrName.startsWith("xmlns:") && attr.nodeValue == targetNs) {
                    return attrName.removePrefix("xmlns:")
                }
            }
            cur = cur.parentNode
        }
        return null
    }

    private fun nextUniqueElementId(doc: org.w3c.dom.Document, baseId: String): String {
        val existingIds = HashSet<String>()
        fun collect(node: Node?) {
            if (node == null) return
            if (node.nodeType == Node.ELEMENT_NODE) {
                val id = (node as Element).getAttribute("id")
                if (!id.isNullOrBlank()) existingIds += id
            }
            var child = node.firstChild
            while (child != null) {
                collect(child)
                child = child.nextSibling
            }
        }
        collect(doc.documentElement)
        if (baseId !in existingIds) return baseId
        var idx = 2
        while ("$baseId-$idx" in existingIds) idx++
        return "$baseId-$idx"
    }
}

private fun EpubMetadataOverride.isEmpty(): Boolean =
    title.isNullOrBlank() && subtitle.isNullOrBlank() && author.isNullOrBlank() &&
        publisher.isNullOrBlank() && language.isNullOrBlank() && date.isNullOrBlank() &&
        identifier.isNullOrBlank() && rights.isNullOrBlank() && series.isNullOrBlank() &&
        seriesIndex.isNullOrBlank() && subjects.isEmpty() && synopsis.isNullOrBlank() &&
        coverBytes == null
