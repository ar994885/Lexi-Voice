package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Paper, ink and oxidised copper. Book covers provide the rest of the colour.
// The reader palettes below are independent of the app chrome.
val AccentPrimaryLight = Color(0xFF994626)
val AccentOnPrimaryLight = Color(0xFFFFFFFF)
val AccentContainerLight = Color(0xFFF6DED1)
val AccentOnContainerLight = Color(0xFF592714)

val NeutralSecondaryLight = Color(0xFF625C54)
val NeutralOnSecondaryLight = Color(0xFFFFFFFF)
val NeutralContainerLight = Color(0xFFE8E3DB)
val NeutralOnContainerLight = Color(0xFF37322C)

val WarmTertiaryLight = Color(0xFF675B44)
val WarmContainerLight = Color(0xFFF0E5CF)

val BackgroundLight = Color(0xFFF8F6F1)
val SurfaceLight = Color(0xFFF8F6F1)
val SurfaceVariantLight = Color(0xFFE8E4DD)
val OnBackgroundLight = Color(0xFF24221F)
val OnSurfaceVariantLight = Color(0xFF625E57)
val OutlineLight = Color(0xFF81796F)

val BackgroundDark = Color(0xFF191816)
val SurfaceDark = Color(0xFF191816)
val SurfaceVariantDark = Color(0xFF302D29)
val OnBackgroundDark = Color(0xFFF1EDE5)
val OnSurfaceVariantDark = Color(0xFFB8B1A6)
val OutlineDark = Color(0xFF9A9084)

val AccentPrimaryDark = Color(0xFFF0AB8A)
val AccentOnPrimaryDark = Color(0xFF43200F)
val AccentContainerDark = Color(0xFF512E20)
val AccentOnContainerDark = Color(0xFFFFDCCB)

val NeutralSecondaryDark = Color(0xFFD0C7B9)
val NeutralOnSecondaryDark = Color(0xFF332E28)
val NeutralContainerDark = Color(0xFF38342E)
val NeutralOnContainerDark = Color(0xFFEDE5D7)

val WarmTertiaryDark = Color(0xFFD6C49F)
val WarmContainerDark = Color(0xFF483F2E)

// Reader Themes
enum class ReaderThemeMode(
    val label: String,
    val background: Color,
    val text: Color,
    val secondaryText: Color,
    val highlightBg: Color,
    val highlightText: Color,
    val chromeBg: Color,
    val isDark: Boolean
) {
    PAPER_WHITE(
        label = "Paper White",
        background = Color(0xFFFCFBF7),
        text = Color(0xFF1B1E23),
        secondaryText = Color(0xFF606670),
        highlightBg = Color(0xFFFFDF9E),
        highlightText = Color(0xFF1B1E23),
        chromeBg = Color(0xFFF3EFE6),
        isDark = false
    ),
    WARM_SEPIA(
        label = "Warm Sepia",
        background = Color(0xFFF4EBD9),
        text = Color(0xFF3B2E22),
        secondaryText = Color(0xFF705D4B),
        highlightBg = Color(0xFFECC072),
        highlightText = Color(0xFF2A1E13),
        chromeBg = Color(0xFFE9DEC8),
        isDark = false
    ),
    SOFT_CREAM(
        label = "Soft Cream",
        background = Color(0xFFF8F4E8),
        text = Color(0xFF2E2A23),
        secondaryText = Color(0xFF6D675B),
        highlightBg = Color(0xFFF2D68B),
        highlightText = Color(0xFF252019),
        chromeBg = Color(0xFFEEE8D8),
        isDark = false
    ),
    DARK_SLATE(
        label = "Dark Slate",
        background = Color(0xFF141820),
        text = Color(0xFFE3DFD6),
        secondaryText = Color(0xFF939AA6),
        highlightBg = Color(0xFF614418),
        highlightText = Color(0xFFFFF4DE),
        chromeBg = Color(0xFF1C222D),
        isDark = true
    ),
    AMOLED_BLACK(
        label = "AMOLED Black",
        background = Color(0xFF000000),
        text = Color(0xFFDADADA),
        secondaryText = Color(0xFF8B8E94),
        highlightBg = Color(0xFF4F3814),
        highlightText = Color(0xFFFFF4DE),
        chromeBg = Color(0xFF0D0E10),
        isDark = true
    ),
    EYE_COMFORT_GREEN(
        label = "Eye-Comfort Green",
        background = Color(0xFFDDEBD8),
        text = Color(0xFF1E3022),
        secondaryText = Color(0xFF4E6652),
        highlightBg = Color(0xFFA8D5A3),
        highlightText = Color(0xFF112114),
        chromeBg = Color(0xFFCFE2C9),
        isDark = false
    ),
    CUSTOM(
        label = "Custom",
        background = Color(0xFFFFFDF9),
        text = Color(0xFF171A21),
        secondaryText = Color(0xFF565C66),
        highlightBg = Color(0xFFFFDF9E),
        highlightText = Color(0xFF171A21),
        chromeBg = Color(0xFFEDE6DA),
        isDark = false
    );


    companion object {
        fun fromStoredName(raw: String?): ReaderThemeMode {
            return when (raw?.trim()?.uppercase()) {
                "LIGHT", "PAPER_WHITE" -> PAPER_WHITE
                "SEPIA", "WARM_SEPIA" -> WARM_SEPIA
                "DARK", "DARK_SLATE" -> DARK_SLATE
                else -> runCatching {
                    if (raw.isNullOrBlank()) WARM_SEPIA else valueOf(raw)
                }.getOrDefault(WARM_SEPIA)
            }
        }
    }
}

