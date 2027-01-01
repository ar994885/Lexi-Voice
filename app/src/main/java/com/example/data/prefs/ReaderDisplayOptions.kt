package com.example.data.prefs

import org.json.JSONObject
import java.util.Locale

enum class ReaderFooterSlot(val label: String) {
    LEFT("Left"),
    CENTER("Center"),
    RIGHT("Right");

    companion object {
        fun parse(raw: String?): ReaderFooterSlot =
            entries.firstOrNull { it.name == raw } ?: LEFT
    }
}

data class ResolvedReaderFooterSlots(
    val left: String,
    val center: String,
    val right: String
) {
    val isEmpty: Boolean get() = left.isEmpty() && center.isEmpty() && right.isEmpty()
}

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
    val margin: Int = 16,
    val titleSlot: ReaderFooterSlot = ReaderFooterSlot.LEFT,
    val chapterPagesSlot: ReaderFooterSlot = ReaderFooterSlot.LEFT,
    val bookPagesSlot: ReaderFooterSlot = ReaderFooterSlot.LEFT,
    val bookProgressSlot: ReaderFooterSlot = ReaderFooterSlot.LEFT,
    val batterySlot: ReaderFooterSlot = ReaderFooterSlot.LEFT,
    val clockSlot: ReaderFooterSlot = ReaderFooterSlot.LEFT
) {
    fun encode(): String = JSONObject().put("enabled", enabled).put("title", title)
        .put("chapterPages", chapterPages).put("bookProgress", bookProgress).put("bookPages", bookPages)
        .put("battery", battery).put("clock", clock).put("twelveHour", twelveHour)
        .put("fontSize", fontSize.coerceIn(8, 16)).put("margin", margin.coerceIn(4, 24))
        .put("titleSlot", titleSlot.name)
        .put("chapterPagesSlot", chapterPagesSlot.name)
        .put("bookPagesSlot", bookPagesSlot.name)
        .put("bookProgressSlot", bookProgressSlot.name)
        .put("batterySlot", batterySlot.name)
        .put("clockSlot", clockSlot.name)
        .toString()

    companion object {
        fun decode(raw: String?): ReaderFooterSettings = runCatching {
            val j = JSONObject(raw ?: "{}")
            ReaderFooterSettings(
                enabled = j.optBoolean("enabled", true),
                title = j.optBoolean("title", true),
                chapterPages = j.optBoolean("chapterPages"),
                bookProgress = j.optBoolean("bookProgress"),
                bookPages = j.optBoolean("bookPages"),
                battery = j.optBoolean("battery"),
                clock = j.optBoolean("clock"),
                twelveHour = j.optBoolean("twelveHour"),
                fontSize = j.optInt("fontSize", 11).coerceIn(8, 16),
                margin = j.optInt("margin", 16).coerceIn(4, 24),
                titleSlot = ReaderFooterSlot.parse(j.optString("titleSlot")),
                chapterPagesSlot = ReaderFooterSlot.parse(j.optString("chapterPagesSlot")),
                bookPagesSlot = ReaderFooterSlot.parse(j.optString("bookPagesSlot")),
                bookProgressSlot = ReaderFooterSlot.parse(j.optString("bookProgressSlot")),
                batterySlot = ReaderFooterSlot.parse(j.optString("batterySlot")),
                clockSlot = ReaderFooterSlot.parse(j.optString("clockSlot"))
            )
        }.getOrDefault(ReaderFooterSettings())
    }
}

/** Single shared resolver used by both the Status preview and the live reader footer. */
internal fun resolveReaderFooterSlots(
    settings: ReaderFooterSettings,
    title: String,
    chapterIndex: Int,
    chapterCount: Int,
    chapterRatio: Float,
    currentPage: Int,
    totalPages: Int,
    pagesKnown: Boolean,
    approximatePages: Boolean = false,
    compatibilityLabel: String? = null,
    batteryText: String = "",
    clockText: String = ""
): ResolvedReaderFooterSlots {
    if (!settings.enabled) return ResolvedReaderFooterSlots("", "", "")
    val left = mutableListOf<String>()
    val center = mutableListOf<String>()
    val right = mutableListOf<String>()

    fun add(slot: ReaderFooterSlot, value: String) {
        if (value.isBlank()) return
        when (slot) {
            ReaderFooterSlot.LEFT -> left.add(value)
            ReaderFooterSlot.CENTER -> center.add(value)
            ReaderFooterSlot.RIGHT -> right.add(value)
        }
    }

    if (settings.title) add(settings.titleSlot, title.trim())
    // System compatibility indicator shares the title slot even when title itself is disabled.
    if (!compatibilityLabel.isNullOrBlank()) add(settings.titleSlot, compatibilityLabel.trim())
    if (settings.chapterPages && pagesKnown && totalPages > 0) {
        val pageLabel = (if (approximatePages) "~" else "") +
            "${currentPage.coerceIn(0, totalPages - 1) + 1}/$totalPages"
        add(settings.chapterPagesSlot, pageLabel)
    }
    if (settings.bookPages && pagesKnown && totalPages > 0 && chapterCount > 0) {
        val total = totalPages.toLong() * chapterCount
        val current = totalPages.toLong() * chapterIndex.coerceIn(0, chapterCount - 1) +
            currentPage.coerceIn(0, totalPages - 1) + 1
        add(settings.bookPagesSlot, "~$current/$total")
    }
    if (settings.bookProgress) {
        add(settings.bookProgressSlot, "${readerBookPercent(chapterIndex, chapterCount, chapterRatio)}%")
    }
    if (settings.battery) add(settings.batterySlot, batteryText.trim())
    if (settings.clock) add(settings.clockSlot, clockText.trim())

    return ResolvedReaderFooterSlots(
        left = left.joinToString(" · "),
        center = center.joinToString(" · "),
        right = right.joinToString(" · ")
    )
}

enum class DropCapMode(val label: String) {
    ORIGINAL("Original"),
    CLAMP("Clamp"),
    OFF("Off"),
    ADD("Add chapter")
}

enum class TypographyOverrideField {
    TEXT_SIZE,
    PARAGRAPH_SPACING,
    LINE_SPACING,
    STORY_FONT,
    ROLE_HEADING,
    ROLE_QUOTE,
    ROLE_CODE,
    LETTER_SPACING,
    WORD_SPACING,
    CONDENSE,
    FIRST_LINE_INDENT,
    WEIGHT,
    HYPHENATION,
    OPTIMIZE_TEXT,
    DISABLE_LIGATURES,
    ITALIC,
    UNDERLINE,
    TEXT_ALIGN,
    HANGING_PUNCTUATION,
    DROP_CAP,
    HIDE_EMPTY_PARAGRAPHS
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
    val dropCapMode: DropCapMode = DropCapMode.ORIGINAL,
    val overrideTextSize: Boolean = false,
    val overrideParagraphSpacing: Boolean = false,
    val layout: ReaderLayoutOptions = ReaderLayoutOptions(),
    val roleFonts: ReaderRoleFonts = ReaderRoleFonts(),
    val originalOverrides: Set<TypographyOverrideField> = emptySet()
) {
    private fun bounded(v: Float, min: Float, max: Float): Float = if (v.isFinite()) v.coerceIn(min,max) else 0f

    fun effectiveOverride(field: TypographyOverrideField): Boolean =
        !publisherTypography || field in originalOverrides

    fun withExplicitOverride(field: TypographyOverrideField): ReaderTypographySettings =
        if (publisherTypography) copy(originalOverrides = originalOverrides + field) else this

    fun withoutExplicitOverride(field: TypographyOverrideField): ReaderTypographySettings =
        if (publisherTypography) copy(originalOverrides = originalOverrides - field) else this

    fun withOverrideState(field: TypographyOverrideField, active: Boolean): ReaderTypographySettings =
        if (active) withExplicitOverride(field) else withoutExplicitOverride(field)

    fun clearOriginalOverrides(): ReaderTypographySettings =
        copy(originalOverrides = emptySet())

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
     * - Paged mode: owned by `paged-engine.js` via inverse multi-column layout width +
     *   `scaleX(s)` so every font (static, bundled, imported, variable) scales identically
     *   without double-scaling via CSS `font-stretch`.
     */
    fun condenseCss(isPaged: Boolean): String {
        if (!effectiveOverride(TypographyOverrideField.CONDENSE) || isPaged) return ""
        val pct = layout.condense.coerceIn(ReaderLayoutOptions.CONDENSE_MIN, ReaderLayoutOptions.CONDENSE_MAX)
        if (pct == ReaderLayoutOptions.CONDENSE_NEUTRAL) return ""
        val blockSelectors = "body p, body li, body blockquote, body dd, body dt, " +
            "body h1, body h2, body h3, body h4, body h5, body h6"
        val scale = String.format(Locale.US, "%.4f", pct / 100.0)
        return buildString {
            append("$blockSelectors {font-stretch:${pct}% !important;}")
            append(
                "$blockSelectors {width:calc(100% / $scale) !important; " +
                    "max-width:none !important; box-sizing:border-box !important; " +
                    "transform:scaleX($scale) !important; transform-origin:left top !important;}"
            )
            append(
                "body[dir=\"rtl\"] p, body[dir=\"rtl\"] li, body[dir=\"rtl\"] blockquote, " +
                    "body[dir=\"rtl\"] dd, body[dir=\"rtl\"] dt, body[dir=\"rtl\"] h1, " +
                    "body[dir=\"rtl\"] h2, body[dir=\"rtl\"] h3, body[dir=\"rtl\"] h4, " +
                    "body[dir=\"rtl\"] h5, body[dir=\"rtl\"] h6, " +
                    "body[data-lexi-dir=\"rtl\"] p, body[data-lexi-dir=\"rtl\"] li, body[data-lexi-dir=\"rtl\"] blockquote, " +
                    "body[data-lexi-dir=\"rtl\"] dd, body[data-lexi-dir=\"rtl\"] dt, body[data-lexi-dir=\"rtl\"] h1, " +
                    "body[data-lexi-dir=\"rtl\"] h2, body[data-lexi-dir=\"rtl\"] h3, body[data-lexi-dir=\"rtl\"] h4, " +
                    "body[data-lexi-dir=\"rtl\"] h5, body[data-lexi-dir=\"rtl\"] h6 {transform-origin:right top !important;}"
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

    /**
     * Resolved first-line indent in `em` when an indent override is active, or `null` when
     * LexiVoice should leave original publisher indentation untouched.
     */
    fun effectiveFirstLineIndentEm(): Float? {
        if (!effectiveOverride(TypographyOverrideField.FIRST_LINE_INDENT)) return null
        val first = bounded(indent, 0f, 3f)
        return when {
            first > 0f -> first
            publisherTypography && TypographyOverrideField.FIRST_LINE_INDENT in originalOverrides -> 0f
            else -> null
        }
    }

    fun dropCapCss(): String {
        if (!effectiveOverride(TypographyOverrideField.DROP_CAP)) return ""
        return when (dropCapMode) {
            DropCapMode.ORIGINAL -> ""
            DropCapMode.CLAMP -> buildString {
                append("[data-lexi-drop-paragraph=\"1\"] {text-indent:0 !important;}")
                append(
                    "[data-lexi-drop-letter=\"1\"],[data-lexi-drop-pseudo=\"1\"]::first-letter {" +
                        "float:left !important; float:inline-start !important; " +
                        "font-size:clamp(1.8em, 2.15em, 64px) !important; line-height:0.9 !important; " +
                        "width:auto !important; min-width:0 !important; height:auto !important; max-height:none !important; " +
                        "margin:0 !important; margin-inline-end:0.1em !important; padding:0 !important; " +
                        "vertical-align:top !important; text-indent:0 !important; letter-spacing:normal !important;}"
                )
                append(
                    "body[dir=\"rtl\"] [data-lexi-drop-letter=\"1\"]," +
                        "body[dir=\"rtl\"] [data-lexi-drop-pseudo=\"1\"]::first-letter {float:right !important; float:inline-start !important;}"
                )
            }
            DropCapMode.OFF ->
                "[data-lexi-drop-letter=\"1\"],[data-lexi-drop-pseudo=\"1\"]::first-letter {" +
                    "float:none !important; position:static !important; display:inline !important; " +
                    "font-size:1em !important; line-height:inherit !important; font-weight:inherit !important; " +
                    "font-style:inherit !important; font-family:inherit !important; " +
                    "width:auto !important; min-width:0 !important; max-width:none !important; " +
                    "height:auto !important; min-height:0 !important; max-height:none !important; " +
                    "margin:0 !important; padding:0 !important; vertical-align:baseline !important; " +
                    "text-indent:0 !important; letter-spacing:normal !important; " +
                    "background:transparent !important; border:0 !important; box-shadow:none !important;}"
            DropCapMode.ADD -> buildString {
                append("[data-lexi-drop-paragraph=\"1\"],[data-lexi-drop-add=\"1\"] {text-indent:0 !important;}")
                append(
                    "[data-lexi-drop-add=\"1\"]::first-letter {" +
                        "float:left !important; float:inline-start !important; " +
                        "font-size:2.4em !important; line-height:1 !important; margin-inline-end:0.08em !important;}"
                )
                append("body[dir=\"rtl\"] [data-lexi-drop-add=\"1\"]::first-letter {float:right !important; float:inline-start !important;}")
            }
        }
    }

    fun hangingPunctuationCss(): String {
        if (!effectiveOverride(TypographyOverrideField.HANGING_PUNCTUATION) || !hangingPunctuation) return ""
        return "[data-lexi-hang-native=\"1\"] {hanging-punctuation:first last; hanging-punctuation:first allow-end last;}" +
            "[data-lexi-hang-fallback=\"1\"] {text-indent:var(--lexi-hang-indent) !important; padding-inline-start:var(--lexi-hang-pad) !important;}"
    }

    fun css(): String = buildString {
        val letter = bounded(letterSpacing, -0.05f, 0.15f)
        val word = bounded(wordSpacing, -0.05f, 0.30f)
        fun em(value: Float) = String.format(Locale.US, "%.3fem", value)
        val declarations = buildString {
            if (effectiveOverride(TypographyOverrideField.LETTER_SPACING) && letter != 0f) append("letter-spacing:${em(letter)} !important;")
            if (effectiveOverride(TypographyOverrideField.WORD_SPACING) && word != 0f) append("word-spacing:${em(word)} !important;")
            if (effectiveOverride(TypographyOverrideField.WEIGHT) && weight in 100..900) append("font-weight:$weight !important;")
            if (effectiveOverride(TypographyOverrideField.HYPHENATION) && hyphenation) append("hyphens:auto !important;")
            if (effectiveOverride(TypographyOverrideField.DISABLE_LIGATURES) && disableLigatures) append("font-variant-ligatures:none !important;")
            if (effectiveOverride(TypographyOverrideField.ITALIC) && italic) append("font-style:italic !important;")
            if (effectiveOverride(TypographyOverrideField.UNDERLINE) && underline) append("text-decoration:underline !important;")
            if (effectiveOverride(TypographyOverrideField.OPTIMIZE_TEXT) && layout.optimizeText) append("text-rendering:optimizeLegibility;")
        }
        if (declarations.isNotEmpty()) append("body p, body li, body blockquote {$declarations}")
        effectiveFirstLineIndentEm()?.let { indentEm ->
            append("body [data-lexi-prose-indent=\"1\"]:not([data-lexi-hang-fallback=\"1\"]):not([data-lexi-drop-paragraph=\"1\"]):not([data-lexi-drop-add=\"1\"]) {text-indent:${em(indentEm)} !important;}")
        }
        // Do not hide whitespace-only nodes by JS: :empty is deliberately limited to truly empty elements.
        if (effectiveOverride(TypographyOverrideField.HIDE_EMPTY_PARAGRAPHS) && hideEmptyParagraphs) append("body p:empty {display:none !important;}")
        append(dropCapCss())
        append(hangingPunctuationCss())
        append(
            roleFonts.css(
                includeHeading = effectiveOverride(TypographyOverrideField.ROLE_HEADING),
                includeQuote = effectiveOverride(TypographyOverrideField.ROLE_QUOTE),
                includeCode = effectiveOverride(TypographyOverrideField.ROLE_CODE)
            )
        )
    }

    fun encode(): String = JSONObject()
        .put("letter", bounded(letterSpacing,-0.05f,0.15f).toDouble())
        .put("word", bounded(wordSpacing,-0.05f,0.30f).toDouble())
        .put("indent", bounded(indent,0f,3f).toDouble()).put("weight", weight.coerceIn(0,900))
        .put("hyphenation",hyphenation).put("disableLigatures",disableLigatures)
        .put("italic",italic).put("underline",underline).put("shadow",shadow)
        .put("hideEmptyParagraphs",hideEmptyParagraphs).put("publisherTypography",publisherTypography)
        .put("hangingPunctuation",hangingPunctuation)
        .put("dropCap", dropCapMode == DropCapMode.ADD)
        .put("dropCapMode", dropCapMode.name)
        .put("overrideTextSize",overrideTextSize).put("overrideParagraphSpacing",overrideParagraphSpacing)
        .put("layout",layout.encode()).put("roleFonts",roleFonts.encode())
        .put("originalOverrides", org.json.JSONArray(originalOverrides.map { it.name }.sorted()))
        .toString()

    companion object {
        fun decode(raw: String?): ReaderTypographySettings = runCatching {
            val j = JSONObject(raw ?: "{}")
            fun number(key: String, min: Float, max: Float): Float =
                j.optDouble(key,0.0).toFloat().let { if (it.isFinite()) it.coerceIn(min,max) else 0f }
            val resolvedDropCap = j.optString("dropCapMode").takeIf { it.isNotBlank() }?.let { modeName ->
                DropCapMode.entries.firstOrNull { it.name == modeName } ?: DropCapMode.ORIGINAL
            } ?: if (j.optBoolean("dropCap")) DropCapMode.ADD else DropCapMode.ORIGINAL
            val overridesArr = j.optJSONArray("originalOverrides")
            val overrides = if (overridesArr != null) {
                buildSet {
                    for (i in 0 until minOf(overridesArr.length(), 64)) {
                        val name = overridesArr.optString(i)
                        TypographyOverrideField.entries.firstOrNull { it.name == name }?.let(::add)
                    }
                }
            } else emptySet()
            ReaderTypographySettings(number("letter",-0.05f,0.15f), number("word",-0.05f,0.30f),
                number("indent",0f,3f), j.optInt("weight").coerceIn(0,900),
                j.optBoolean("hyphenation"),j.optBoolean("disableLigatures"),j.optBoolean("italic"),
                j.optBoolean("underline"),j.optBoolean("shadow", true),j.optBoolean("hideEmptyParagraphs"),
                j.optBoolean("publisherTypography"),j.optBoolean("hangingPunctuation"),resolvedDropCap,
                j.optBoolean("overrideTextSize"),j.optBoolean("overrideParagraphSpacing"),
                ReaderLayoutOptions.decode(j.optString("layout")),ReaderRoleFonts.decode(j.optString("roleFonts")),
                overrides)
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
