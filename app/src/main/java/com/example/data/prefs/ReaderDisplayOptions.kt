package com.example.data.prefs

import org.json.JSONObject
import java.util.Locale

/** Additive, versioned preferences. Missing/corrupt values retain the old appearance. */
data class ReaderFooterSettings(
    val enabled: Boolean = true,
    val title: Boolean = true,
    val chapterPages: Boolean = false,
    val bookProgress: Boolean = false,
    val bookPages: Boolean = false,
    val battery: Boolean = false,
    val clock: Boolean = false,
    val twelveHour: Boolean = false,
    val fontSize: Int = 11,
    val margin: Int = 16
) {
    fun encode(): String = JSONObject().put("enabled", enabled).put("title", title)
        .put("chapterPages", chapterPages).put("bookProgress", bookProgress).put("bookPages", bookPages)
        .put("battery", battery).put("clock", clock).put("twelveHour", twelveHour)
        .put("fontSize", fontSize.coerceIn(8, 16)).put("margin", margin.coerceIn(4, 24)).toString()

    companion object {
        fun decode(raw: String?): ReaderFooterSettings = runCatching {
            val j = JSONObject(raw ?: "{}")
            ReaderFooterSettings(j.optBoolean("enabled", true), j.optBoolean("title", true),
                j.optBoolean("chapterPages"), j.optBoolean("bookProgress"), j.optBoolean("bookPages"), j.optBoolean("battery"),
                j.optBoolean("clock"), j.optBoolean("twelveHour"), j.optInt("fontSize", 11).coerceIn(8,16),
                j.optInt("margin", 16).coerceIn(4,24))
        }.getOrDefault(ReaderFooterSettings())
    }
}

/** CSS-only user preferences: never edit the text, sentence IDs or publisher archive. */
data class ReaderTypographySettings(
    val letterSpacing: Float = 0f,
    val wordSpacing: Float = 0f,
    val indent: Float = 0f,
    val weight: Int = 0, // 0 = original
    val hyphenation: Boolean = false,
    val disableLigatures: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val shadow: Boolean = false,
    val hideEmptyParagraphs: Boolean = false,
    val publisherTypography: Boolean = false,
    val hangingPunctuation: Boolean = false,
    val dropCap: Boolean = false,
    val overrideTextSize: Boolean = false,
    val overrideParagraphSpacing: Boolean = false,
    val layout: ReaderLayoutOptions = ReaderLayoutOptions(),
    val roleFonts: ReaderRoleFonts = ReaderRoleFonts()
) {
    private fun bounded(v: Float, min: Float, max: Float): Float = if (v.isFinite()) v.coerceIn(min,max) else 0f
    fun css(): String = buildString {
        if (publisherTypography) return@buildString
        // Condense through actual layout tracking, not transform:scaleX (which
        // would paint narrower glyphs but leave pagination/selection geometry wrong).
        val letter = bounded(letterSpacing - layout.condense.coerceIn(0,15)/250f, -0.11f, 0.15f)
        val word = bounded(wordSpacing, -0.05f, 0.30f)
        val first = bounded(indent, 0f, 3f)
        fun em(value: Float) = String.format(Locale.US, "%.3fem", value)
        val declarations = buildString {
            if (letter != 0f) append("letter-spacing:${em(letter)} !important;")
            if (word != 0f) append("word-spacing:${em(word)} !important;")
            if (first != 0f) append("text-indent:${em(first)} !important;")
            if (weight in 100..900) append("font-weight:$weight !important;")
            if (hyphenation) append("hyphens:auto !important;")
            if (disableLigatures) append("font-variant-ligatures:none !important;")
            if (italic) append("font-style:italic !important;")
            if (underline) append("text-decoration:underline !important;")
            if (shadow) append("text-shadow:0 0 0.5px currentColor;")
            if (hangingPunctuation) append("hanging-punctuation:first last;")
            if (layout.optimizeText) append("text-rendering:optimizeLegibility;")
        }
        if (declarations.isNotEmpty()) append("body p, body li, body blockquote {$declarations}")
        // Do not hide whitespace-only nodes by JS: :empty is deliberately limited to truly empty elements.
        if (hideEmptyParagraphs) append("body p:empty {display:none !important;}")
        if (dropCap) append("body > p:first-of-type::first-letter, body > main > p:first-of-type::first-letter, body > article > p:first-of-type::first-letter {float:left; font-size:2.4em; line-height:1; margin-inline-end:0.08em;}")
        append(roleFonts.css())

    }
    fun encode(): String = JSONObject()
        .put("letter", bounded(letterSpacing,-0.05f,0.15f).toDouble())
        .put("word", bounded(wordSpacing,-0.05f,0.30f).toDouble())
        .put("indent", bounded(indent,0f,3f).toDouble()).put("weight", weight.coerceIn(0,900))
        .put("hyphenation",hyphenation).put("disableLigatures",disableLigatures)
        .put("italic",italic).put("underline",underline).put("shadow",shadow)
        .put("hideEmptyParagraphs",hideEmptyParagraphs).put("publisherTypography",publisherTypography)
        .put("hangingPunctuation",hangingPunctuation).put("dropCap",dropCap)
        .put("overrideTextSize",overrideTextSize).put("overrideParagraphSpacing",overrideParagraphSpacing)
        .put("layout",layout.encode()).put("roleFonts",roleFonts.encode()).toString()
    companion object {
        fun decode(raw: String?): ReaderTypographySettings = runCatching {
            val j = JSONObject(raw ?: "{}")
            fun number(key: String, min: Float, max: Float): Float =
                j.optDouble(key,0.0).toFloat().let { if (it.isFinite()) it.coerceIn(min,max) else 0f }
            ReaderTypographySettings(number("letter",-0.05f,0.15f), number("word",-0.05f,0.30f),
                number("indent",0f,3f), j.optInt("weight").coerceIn(0,900),
                j.optBoolean("hyphenation"),j.optBoolean("disableLigatures"),j.optBoolean("italic"),
                j.optBoolean("underline"),j.optBoolean("shadow"),j.optBoolean("hideEmptyParagraphs"),
                j.optBoolean("publisherTypography"),j.optBoolean("hangingPunctuation"),j.optBoolean("dropCap"),
                j.optBoolean("overrideTextSize"),j.optBoolean("overrideParagraphSpacing"),
                ReaderLayoutOptions.decode(j.optString("layout")),ReaderRoleFonts.decode(j.optString("roleFonts")))
        }.getOrDefault(ReaderTypographySettings())
    }
}


// No database, no estimator fed back into real reading progress. Counts are screenfuls.
internal fun readerBookPercent(index: Int, count: Int, fraction: Float): Int {
    if (count <= 0) return 0
    val safe = if (fraction.isFinite()) fraction.coerceIn(0f,1f) else 0f
    return (((index.coerceIn(0,count-1).toDouble()+safe)/count)*100).toInt().coerceIn(0,100)
}
internal fun readerScreenfuls(offset: Int, extent: Int, range: Int): Pair<Int,Int>? {
    if (extent <= 0 || range <= 0) return null
    val total = ((range.toLong() + extent - 1L) / extent).coerceIn(1,Int.MAX_VALUE.toLong()).toInt()
    val last = (range - extent).coerceAtLeast(0)
    val page = if (offset >= last && last > 0) total-1 else (offset.coerceAtLeast(0)/extent).coerceIn(0,total-1)
    return page to total
}
