package com.example.ui.components

import com.example.tts.WordPaintFrame

/**
 * Turns one word-paint frame into the JavaScript that applies it.
 *
 * Kept in one place because the scroll reader and the paged reader must speak to the
 * same four functions with the same arguments; two copies of this string is how the two
 * modes end up behaving differently.
 *
 * Every call is guarded on the JS side (`window.lexiWordPaintRange && ...`), so a WebView
 * that predates these helpers — or one without the CSS Custom Highlight API — simply
 * ignores the paint and keeps its sentence highlight.
 */
fun buildWordPaintScript(frame: WordPaintFrame?): String {
    if (frame == null || frame.isClear) {
        return "window.lexiWordPaintClear && window.lexiWordPaintClear();"
    }
    if (frame.start < 0 || frame.end <= frame.start) {
        return "window.lexiWordPaintBegin && window.lexiWordPaintBegin(${frame.sentenceIndex});"
    }
    return "window.lexiWordPaintRange && window.lexiWordPaintRange(" +
        "${frame.sentenceIndex}, ${frame.start}, ${frame.end});"
}
