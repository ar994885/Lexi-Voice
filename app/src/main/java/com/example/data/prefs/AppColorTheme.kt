package com.example.data.prefs

/**
 * App-wide colour identity, independent of AppThemeMode (System/Light/Dark)
 * and of the EPUB reader's own ReaderThemeMode.
 *
 * Store the stable enum name; unknown future or missing values fall back to
 * Classic Orange. Material You is usable on Android 12 (API 31) and newer.
 */
enum class AppColorTheme(val label: String, val description: String) {
    CLASSIC_ORANGE("Classic Orange", "LexiVoice’s signature orange, teal and gold."),
    MATERIAL_YOU("Material You", "Adopts the colours chosen by Android, including wallpaper-based palettes.");

    fun isAvailable(sdkInt: Int): Boolean = when (this) {
        CLASSIC_ORANGE -> true
        MATERIAL_YOU -> sdkInt >= 31
    }

    fun effectiveTheme(sdkInt: Int): AppColorTheme =
        if (isAvailable(sdkInt)) this else CLASSIC_ORANGE

    companion object {
        fun fromStored(raw: String?): AppColorTheme =
            entries.firstOrNull { it.name == raw } ?: CLASSIC_ORANGE
    }
}
