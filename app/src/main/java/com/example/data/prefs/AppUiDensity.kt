package com.example.data.prefs

/** UI chrome only. Never applied to EPUB typography, display density or playback. */
enum class AppUiDensity(val label: String, val description: String) {
    COMPACT("Compact", "More content on screen with less empty space"),
    COMFORTABLE("Comfortable", "The original, roomier interface");

    companion object {
        fun fromStored(raw: String?): AppUiDensity =
            entries.firstOrNull { it.name == raw } ?: COMPACT
    }
}
