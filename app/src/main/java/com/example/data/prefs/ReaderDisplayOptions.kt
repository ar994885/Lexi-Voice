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
    val shadow: Boolean = true,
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

    /**
     * Independent of [publisherTypography]: ON preserves original book text shadows (adds none),
     * OFF suppresses publisher stylesheet and inline text-shadow on reader prose only.
     * Leaves box-shadow, images, and ::highlight(lexi-tts-word) untouched.
     */
    fun shadowCss(): String = if (shadow) "" else
        "body p, body p *, body li, body li *, body blockquote, body blockquote *, " +
            "body dd, body dd *, body dt, body dt *, body td, body td *, body th, body th *, " +
            "body h1, body h1 *, body h2, body h2 *, body h3, body h3 *, " +
            "body h4, body h4 *, body h5, body h5 *, body h6, body h6 *, " +
            "body pre, body pre *, body div, body span {text-shadow:none !important;}"

    /**
     * Real horizontal glyph-width scaling (75%–125%, neutral 100%).
     * Never alters letter-spacing.
     * - Continuous Flow: applies font-stretch (for variable wdth fonts) plus layout-aware
     *   transform:scaleX(s) with inverse width calc(100% / s) and nested-block reset so
     *   static fonts scale visually and reflow cleanly without double-scaling.
     * - Paged mode: applies native font-stretch only to avoid breaking CSS multi-column
     *   fragmentation/pagination boundaries on Chromium WebView.
     */
    fun condenseCss(isPaged: Boolean): String {
        if (publisherTypography) return ""
        val pct = layout.condense.coerceIn(ReaderLayoutOptions.CONDENSE_MIN, ReaderLayoutOptions.CONDENSE_MAX)
        if (pct == ReaderLayoutOptions.CONDENSE_NEUTRAL) return ""
        val blockSelectors = "body p, body li, body blockquote, body dd, body dt, " +
            "body h1, body h2, body h3, body h4, body h5, body h6"
        return buildString {
            append("$blockSelectors {font-stretch:${pct}% !important;}")
            if (!isPaged) {
                val scale = String.format(Locale.US, "%.4f", pct / 100.0)
                append(
                    "$blockSelectors {width:calc(100% / $scale) !important; " +
                        "max-width:none !important; box-sizing:border-box !important; " +
                        "transform:scaleX($scale) !important; transform-origin:left top !important;}"
                )
                append(
                    "body[dir=\"rtl\"] p, body[dir=\"rtl\"] li, body[dir=\"rtl\"] blockquote, " +
                        "body[dir=\"rtl\"] dd, body[dir=\"rtl\"] dt, body[dir=\"rtl\"] h1, " +
                        "body[dir=\"rtl\"] h2, body[dir=\"rtl\"] h3, body[dir=\"rtl\"] h4, " +
                        "body[dir=\"rtl\"] h5, body[dir=\"rtl\"] h6 {transform-origin:right top !important;}"
                )
                append(
                    "body blockquote p, body li p, body blockquote blockquote, body li li, " +
                        "body blockquote h1, body blockquote h2, body blockquote h3, " +
                        "body blockquote h4, body blockquote h5, body blockquote h6, " +
                        "body li h1, body li h2, body li h3, body li h4, body li h5, body li h6 " +
                        "{width:auto !important; max-width:100% !important; transform:none !important;}"
                )
            }
        }
    }

    fun css(): String = buildString {
        if (publisherTypography) return@buildString
        val letter = bounded(letterSpacing, -0.05f, 0.15f)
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
                j.optBoolean("underline"),j.optBoolean("shadow", true),j.optBoolean("hideEmptyParagraphs"),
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
