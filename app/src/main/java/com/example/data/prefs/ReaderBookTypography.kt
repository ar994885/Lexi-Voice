package com.example.data.prefs

import org.json.JSONObject

/**
 * A typography profile belongs to the stable Room book row, not a title or
 * chapter. Reading mode, themes, TTS, footer, gestures and audio controls stay global.
 * Missing fields inherit global values; corrupt data falls back without throwing.
 */
internal object ReaderBookTypography {
    fun copyStyle(source: ReaderSettings, target: ReaderSettings): ReaderSettings = target.copy(
        fontSizeSp = source.fontSizeSp, lineSpacing = source.lineSpacing,
        horizontalMarginDp = source.horizontalMarginDp, useSerifFont = source.useSerifFont,
        fontFamily = source.fontFamily, usePublisherStyling = source.usePublisherStyling,
        paragraphSpacingEm = source.paragraphSpacingEm, textAlign = source.textAlign,
        customCss = source.customCss, customFontName = source.customFontName,
        typography = source.typography
    )
    fun encode(s: ReaderSettings): String = JSONObject()
        .put("fontSize",s.fontSizeSp.toDouble()).put("lineSpacing",s.lineSpacing.toDouble())
        .put("margin",s.horizontalMarginDp).put("fontFamily",s.fontFamily.name)
        .put("publisher",s.usePublisherStyling).put("paragraphSpacing",s.paragraphSpacingEm.toDouble())
        .put("align",s.textAlign.name).put("css",s.customCss).put("fontName",s.customFontName)
        .put("advanced",s.typography.encode()).toString()

    fun decode(raw: String?, global: ReaderSettings): ReaderSettings = runCatching {
        val j = JSONObject(raw ?: "{}")
        fun number(key: String, fallback: Float, range: ClosedFloatingPointRange<Float>): Float =
            j.optDouble(key,fallback.toDouble()).toFloat().let { if(it.isFinite()) it.coerceIn(range) else fallback }
        val font = runCatching { ReaderFontFamily.valueOf(j.optString("fontFamily")) }.getOrDefault(global.fontFamily)
        val align = runCatching { ReaderTextAlign.valueOf(j.optString("align")) }.getOrDefault(global.textAlign)
        global.copy(fontSizeSp=number("fontSize",global.fontSizeSp,12f..36f),
            lineSpacing=number("lineSpacing",global.lineSpacing,1f..2.2f),
            horizontalMarginDp=j.optInt("margin",global.horizontalMarginDp).coerceIn(8,48),
            fontFamily=font,useSerifFont=font==ReaderFontFamily.SERIF || font==ReaderFontFamily.ORIGINAL,
            usePublisherStyling=j.optBoolean("publisher",global.usePublisherStyling),
            paragraphSpacingEm=number("paragraphSpacing",global.paragraphSpacingEm,0f..2f),
            textAlign=align,customCss=j.optString("css",global.customCss),
            customFontName=j.optString("fontName",global.customFontName),
            typography=if(j.has("advanced")) ReaderTypographySettings.decode(j.optString("advanced")) else global.typography)
    }.getOrDefault(global)
}

/** UI-only preferences must never invalidate a mounted document or the page count. */
internal fun ReaderSettings.forReaderDocument(): ReaderSettings = copy(
    audiobookRewindSeconds = 10, audiobookForwardSeconds = 30,
    brightnessLevel = -1f, volumeKeysTurnPages = false, showLibraryFolders = true,
    showSystemStatusBar = true, keepScreenAwake = false, footer = ReaderFooterSettings(),
    bookTypographyEnabled = false,
    themeDecor = themeDecor.copy(footerHex = "", warmth = 0, dimmer = 0, savedPalettes = emptyList(),lastDayTheme="WARM_SEPIA",lastNightTheme="DARK_SLATE",applyBackgroundToLibrary=false),
    focus = focus.documentOnly(),
    gestures = ReaderGestureOptions(),
    publisherFonts = if(usePublisherStyling && fontFamily==ReaderFontFamily.ORIGINAL && !typography.publisherTypography)publisherFonts else ReaderPublisherFonts()
)

/** Paint-only theme changes, sound and animation speed should not reposition the reader. */
internal fun ReaderSettings.typographyDiffersFrom(previous: ReaderSettings): Boolean =
    ReaderBookTypography.copyStyle(this, previous) != previous ||
        focus.bionic != previous.focus.bionic ||
        focus.firstWord != previous.focus.firstWord ||
        publisherFonts != previous.publisherFonts ||
        horizontalForVerticalChapters != previous.horizontalForVerticalChapters
