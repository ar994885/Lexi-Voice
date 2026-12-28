package com.example.data.prefs

/**
 * Light/dark appearance of the app chrome, independent of AppColorTheme.
 *
 * SYSTEM is the default and is what the app always did: it follows the phone's own dark
 * setting. LIGHT and DARK are here for people who want the app to differ from the rest of
 * the phone — a reader at night with the system light, or the reverse. It affects the app's
 * Material theme only; a book's own reading theme is still chosen in the reader.
 */
enum class AppThemeMode(val label: String, val description: String) {
    SYSTEM("System", "Follow the phone's dark mode"),
    LIGHT("Light", "Always light"),
    DARK("Dark", "Always dark");

    fun isDark(systemIsDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemIsDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        /** Unknown or missing values fall back to SYSTEM, so an old install keeps its look. */
        fun fromStored(raw: String?): AppThemeMode =
            entries.firstOrNull { it.name == raw } ?: SYSTEM
    }
}
