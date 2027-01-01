package com.example.ui.components

import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.ReaderThemeDecor
import com.example.ui.theme.ReaderThemeMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1CompatTest {

    @Test
    fun compatibilityConfigJsonReflectsThemeOverrideAndMode() {
        val json = buildCompatibilityConfigJson(
            bgHex = "#121212",
            textHex = "#E6E6E6",
            linkHex = "#8CC4FF",
            isDark = true,
            usePublisherStyling = true,
            overridePublisherColors = false,
            isPaged = false,
            flowTocMarginLeftPx = 28,
            flowTocMarginRightPx = 37
        )
        val parsed = JSONObject(json)
        assertEquals("#121212", parsed.getString("bgHex"))
        assertEquals("#E6E6E6", parsed.getString("textHex"))
        assertEquals("#8CC4FF", parsed.getString("linkHex"))
        assertTrue(parsed.getBoolean("isDark"))
        assertTrue(parsed.getBoolean("usePublisherStyling"))
        assertFalse(parsed.getBoolean("overridePublisherColors"))
        assertFalse(parsed.getBoolean("isPaged"))
        assertEquals(28, parsed.getInt("flowTocMarginLeftPx"))
        assertEquals(37, parsed.getInt("flowTocMarginRightPx"))
    }

    @Test
    fun themeScriptEmitsCompatConfigAndLocalSurfaceInheritanceRule() {
        val darkPublisher = ReaderSettings(
            themeMode = ReaderThemeMode.AMOLED_BLACK,
            usePublisherStyling = true,
            readingMode = ReaderMode.SCROLL,
            themeDecor = ReaderThemeDecor(overridePublisherColors = false)
        )
        val script = buildThemeInjectionScript(darkPublisher, forceScrollMode = true)
        assertTrue(script.contains("window.__lexiCompatConfig ="))
        assertTrue(script.contains("data-lexi-local-surface"))
        assertTrue(script.contains("color: inherit;"))
        // Existing dark publisher protection guarantees remain intact.
        assertFalse(script.contains("body span,"))
        assertFalse(script.contains("body h1,"))
        assertTrue(script.contains("background-color: transparent !important"))
    }

    @Test
    fun verticalPullGestureRejectsHorizontalAndDiagonalDrags() {
        assertTrue(isVerticalPullGesture(dx = 4f, dy = -40f))
        assertTrue(isVerticalPullGesture(dx = 10f, dy = 32f))
        assertFalse(isVerticalPullGesture(dx = 60f, dy = -30f))
        assertFalse(isVerticalPullGesture(dx = -50f, dy = 40f))
        assertFalse(isVerticalPullGesture(dx = 0f, dy = 18f))
    }
}
