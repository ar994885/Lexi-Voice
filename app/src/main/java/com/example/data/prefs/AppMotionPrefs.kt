package com.example.data.prefs

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Motion level for app chrome (navigation transitions, cards, walkthroughs, previews).
 * Scoped strictly outside the EPUB reading surface so page-turn animations, reader haptics,
 * TTS highlighting, and reading position are never overridden.
 */
enum class AppMotionMode(val label: String, val shortDescription: String) {
    FULL("Full", "Standard app transitions and interactive previews"),
    REDUCED("Reduced", "Subtle fades without bouncy or sweeping movement"),
    OFF("Off", "Instant app chrome changes with no animation");

    companion object {
        fun fromStored(raw: String?): AppMotionMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: FULL
    }
}

val LocalAppMotionMode = staticCompositionLocalOf { AppMotionMode.FULL }
val LocalTouchVibrationEnabled = staticCompositionLocalOf { true }

/** Triggers a subtle touch feedback pulse for app chrome only when enabled by the user. */
fun performChromeHaptic(view: View, enabled: Boolean) {
    if (!enabled) return
    runCatching { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
}
