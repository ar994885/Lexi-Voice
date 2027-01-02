package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.example.epub.ReaderParagraph
import com.example.epub.ReaderSentence
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max

enum class ChapterShareFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
    val isFileAttachment: Boolean
) {
    TEXT("Text", "", "text/plain", false),
    TXT(".txt", "txt", "text/plain", true),
    MD(".md", "md", "text/markdown", true),
    HTML(".html", "html", "text/html", true)
}

enum class ChapterSharePromptPreset(val label: String, val instruction: String) {
    NONE("None", ""),
    SUMMARIZE(
        "Summarize",
        "Summarize this chapter clearly, highlighting the main events, characters, and turning points."
    ),
    RETRANSLATE(
        "Retranslate",
        "Provide a natural, faithful English translation of this chapter, preserving tone and character voices."
    ),
    FIX_GRAMMAR(
        "Fix Grammar",
        "Proofread this chapter for grammar, punctuation, and awkward phrasing without changing the meaning or style."
    ),
    EXPLAIN(
        "Explain",
        "Explain any complex concepts, cultural references, or subtle subtext in this chapter in plain language."
    ),
    GLOSSARY(
        "Glossary",
        "Extract a concise glossary of key terms, names, places, and concepts introduced in this chapter."
    ),
    CUSTOM("Custom", "")
}

data class ChapterShareDocument(
    val bookTitle: String,
    val chapterTitle: String,
    val format: ChapterShareFormat,
    val fileName: String,
    val body: String,
    val wordCount: Int,
    val estimatedTokens: Int,
    val byteSize: Int
)

data class ShareTargetApp(
    val label: String,
    val packageName: String,
    val activityName: String,
    val isAiApp: Boolean,
    val icon: Drawable?
)

private val KNOWN_AI_PACKAGE_HINTS = listOf(
    "com.openai.chatgpt",
    "com.anthropic.claude",
    "com.google.android.apps.bard",
    "com.google.android.apps.gemini",
    "ai.perplexity.app.android",
    "com.microsoft.copilot",
    "com.deepseek.chat",
    "com.quora.poe",
    "ai.x.grok",
    "chat.mistral.app",
    "com.google.android.apps.labs.language.tailwind",
    "com.coze.",
    "com.character.ai",
    "com.moonshot.kimichat"
)

fun isKnownAiPackage(packageName: String): Boolean {
    val lower = packageName.lowercase(Locale.US)
    return KNOWN_AI_PACKAGE_HINTS.any { hint -> lower == hint || lower.startsWith(hint) }
}

/** Escapes special HTML characters to prevent markup injection when exporting .html chapters. */
fun escapeHtml(raw: String): String = buildString(raw.length + 16) {
    for (ch in raw) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }
}

/** Resolves ordered blocks in reading order from a chapter payload, preserving headings. */
fun extractChapterBlocks(
    paragraphs: List<ReaderParagraph>,
    sentences: List<ReaderSentence>,
    plainText: String
): List<Pair<Int, String>> {
    val fromParagraphs = paragraphs
        .sortedBy { it.index }
        .map { p ->
            val level = if (p.isHeading) p.headingLevel.coerceIn(1, 6) else 0
            level to p.text.trim()
        }
        .filter { it.second.isNotEmpty() }
    if (fromParagraphs.isNotEmpty()) return fromParagraphs

    val fromSentences = sentences
        .sortedBy { it.globalIndex }
        .map { 0 to it.text.trim() }
        .filter { it.second.isNotEmpty() }
    if (fromSentences.isNotEmpty()) return fromSentences

    return plainText
        .replace("\r\n", "\n")
        .split(Regex("\\n\\s*\\n"))
        .map { 0 to it.trim() }
        .filter { it.second.isNotEmpty() }
}

fun sanitizeShareFileName(title: String, extension: String): String {
    val slug = title.lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .take(48)
        .ifBlank { "chapter" }
    return if (extension.isBlank()) slug else "$slug.$extension"
}

fun countWords(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    return trimmed.split(Regex("\\s+")).count { it.isNotEmpty() }
}

fun estimateTokens(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    // Common ~4 chars/token approximation for mixed prose
    return max(1, (trimmed.length + 3) / 4)
}

fun formatShareByteSize(bytes: Int): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024f)
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f))
}

fun resolvePromptText(preset: ChapterSharePromptPreset, customPrompt: String): String = when (preset) {
    ChapterSharePromptPreset.NONE -> ""
    ChapterSharePromptPreset.CUSTOM -> customPrompt.trim()
    else -> preset.instruction
}

fun buildChapterShareDocument(
    bookTitle: String,
    chapterTitle: String,
    paragraphs: List<ReaderParagraph>,
    sentences: List<ReaderSentence>,
    plainText: String,
    format: ChapterShareFormat
): ChapterShareDocument {
    val cleanBook = bookTitle.trim().ifBlank { "Book" }
    val cleanChapter = chapterTitle.trim().ifBlank { "Chapter" }
    val blocks = extractChapterBlocks(paragraphs, sentences, plainText)
    val contentForStats = blocks.joinToString("\n\n") { it.second }
    val body = when (format) {
        ChapterShareFormat.TEXT, ChapterShareFormat.TXT -> buildString {
            appendLine(cleanBook)
            appendLine(cleanChapter)
            appendLine()
            blocks.forEachIndexed { idx, (_, text) ->
                if (idx > 0) appendLine()
                appendLine(text)
            }
        }.trimEnd()

        ChapterShareFormat.MD -> buildString {
            append("# ").appendLine(cleanChapter)
            append("_").append(cleanBook).appendLine("_")
            appendLine()
            blocks.forEachIndexed { idx, (headingLevel, text) ->
                if (idx > 0) appendLine()
                if (headingLevel > 0) {
                    append("#".repeat(headingLevel.coerceIn(2, 6))).append(' ').appendLine(text)
                } else {
                    appendLine(text)
                }
            }
        }.trimEnd()

        ChapterShareFormat.HTML -> buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"en\">")
            appendLine("<head>")
            appendLine("  <meta charset=\"utf-8\" />")
            append("  <title>").append(escapeHtml(cleanChapter)).append(" - ").append(escapeHtml(cleanBook)).appendLine("</title>")
            appendLine("  <style>body{font-family:serif;line-height:1.6;max-width:720px;margin:2rem auto;padding:0 1rem;}</style>")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("<article>")
            append("  <h1>").append(escapeHtml(cleanChapter)).appendLine("</h1>")
            append("  <p><em>").append(escapeHtml(cleanBook)).appendLine("</em></p>")
            blocks.forEach { (headingLevel, text) ->
                if (headingLevel > 0) {
                    val tag = "h${headingLevel.coerceIn(2, 6)}"
                    append("  <").append(tag).append('>').append(escapeHtml(text)).append("</").append(tag).appendLine(">")
                } else {
                    append("  <p>").append(escapeHtml(text).replace("\n", "<br />\n")).appendLine("</p>")
                }
            }
            appendLine("</article>")
            appendLine("</body>")
            appendLine("</html>")
        }.trimEnd()
    }
    val bytes = body.toByteArray(StandardCharsets.UTF_8).size
    return ChapterShareDocument(
        bookTitle = cleanBook,
        chapterTitle = cleanChapter,
        format = format,
        fileName = sanitizeShareFileName(cleanChapter, format.extension),
        body = body,
        wordCount = countWords(contentForStats),
        estimatedTokens = estimateTokens(contentForStats),
        byteSize = bytes
    )
}

fun buildCombinedClipboardText(document: ChapterShareDocument, promptText: String): String {
    val cleanPrompt = promptText.trim()
    return if (cleanPrompt.isBlank()) {
        document.body
    } else {
        "$cleanPrompt\n\n---\n\n${document.body}"
    }
}

/**
 * Writes a temporary chapter file strictly inside `cacheDir/share/` (configured in
 * `@xml/update_file_paths`) and prunes older temporary files.
 */
fun writeTempChapterShareFile(context: Context, document: ChapterShareDocument): File {
    val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - (12L * 60L * 60L * 1000L)
    val existing = shareDir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
    existing.forEachIndexed { idx, f ->
        if (f.isFile && (idx >= 19 || f.lastModified() < cutoff)) {
            runCatching { f.delete() }
        }
    }
    val outFile = File(shareDir, document.fileName)
    outFile.writeText(document.body, StandardCharsets.UTF_8)
    return outFile
}

fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * Returns the display bucket for a share target label: `"A".."Z"` for leading letters,
 * or `"#"` for numbers, symbols, or blank labels.
 */
fun shareAppSortBucket(label: String): String {
    val first = label.trim().firstOrNull() ?: return "#"
    val upper = first.uppercaseChar()
    return if (upper in 'A'..'Z') upper.toString() else "#"
}

/**
 * Sorts compatible share apps with installed AI apps first, then all other compatible apps.
 * Within each group, labels starting with letters are ordered A-Z followed by numbers and
 * symbols grouped under `#`.
 */
fun sortShareTargetApps(apps: List<ShareTargetApp>): List<ShareTargetApp> =
    apps.sortedWith(
        compareByDescending<ShareTargetApp> { it.isAiApp }
            .thenBy { if (shareAppSortBucket(it.label) == "#") 1 else 0 }
            .thenBy { it.label.trim().lowercase(Locale.US) }
            .thenBy { it.packageName.lowercase(Locale.US) }
            .thenBy { it.activityName.lowercase(Locale.US) }
    )

/** Discovers installed compatible share apps via narrow ACTION_SEND queries, AI apps first. */
fun resolveCompatibleShareApps(context: Context, mimeType: String): List<ShareTargetApp> {
    val pm = context.packageManager
    val probe = Intent(Intent.ACTION_SEND).apply { type = mimeType }
    val infos = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(probe, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(probe, 0)
        }
    }.getOrDefault(emptyList())

    return sortShareTargetApps(
        infos
            .mapNotNull { info ->
                val ai = info.activityInfo ?: return@mapNotNull null
                if (!ai.exported) return@mapNotNull null
                if (ai.packageName == context.packageName) return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString() }.getOrNull().orEmpty().ifBlank { ai.packageName }
                val icon = runCatching { info.loadIcon(pm) }.getOrNull()
                ShareTargetApp(
                    label = label,
                    packageName = ai.packageName,
                    activityName = ai.name,
                    isAiApp = isKnownAiPackage(ai.packageName),
                    icon = icon
                )
            }
            .distinctBy { "${it.packageName}/${it.activityName}" }
    )
}

fun buildChapterShareIntent(
    context: Context,
    document: ChapterShareDocument,
    promptText: String,
    targetApp: ShareTargetApp? = null
): Intent {
    val cleanPrompt = promptText.trim()
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = document.format.mimeType
        putExtra(Intent.EXTRA_SUBJECT, "${document.bookTitle} — ${document.chapterTitle}")
        if (document.format.isFileAttachment) {
            val file = writeTempChapterShareFile(context, document)
            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, document.fileName, uri)
            if (cleanPrompt.isNotBlank()) {
                putExtra(Intent.EXTRA_TEXT, cleanPrompt)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            putExtra(Intent.EXTRA_TEXT, buildCombinedClipboardText(document, cleanPrompt))
        }
        if (targetApp != null) {
            component = ComponentName(targetApp.packageName, targetApp.activityName)
        }
    }
    return intent
}
