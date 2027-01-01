package com.example.ui.components

/**
 * A navigation request owns a new document presentation even when its EPUB XHTML
 * is byte-identical to the previous one (benchmark restoration, explicit reopen).
 * Renderer generation still distinguishes a WebView process recovery.
 */
internal fun readerDocumentLoadKey(
    fileKey: String,
    chapterIndex: Int,
    html: String,
    rendererGeneration: Int,
    anchoredTermsHash: Int,
    navigationSequence: Long
): String = "$fileKey#$chapterIndex#${html.length}#${html.hashCode()}#$rendererGeneration#$anchoredTermsHash#$navigationSequence"
