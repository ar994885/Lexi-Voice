package com.example.data.prefs

import com.example.ui.screens.SettingsRowId
import com.example.ui.screens.SettingsSearchCapabilities
import com.example.ui.screens.filterSettingsRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppColorThemeTest {
    @Test fun missingOrUnknownPalettePreservesClassicOrange() {
        for (raw in listOf(null, "", "future", "DARK", "material_you")) {
            assertEquals(AppColorTheme.CLASSIC_ORANGE, AppColorTheme.fromStored(raw))
        }
        AppColorTheme.entries.forEach {
            assertEquals(it, AppColorTheme.fromStored(it.name))
            assertTrue(it.label.isNotBlank())
            assertTrue(it.description.isNotBlank())
        }
    }

    @Test fun dynamicPaletteUsesAndroid12OrFallsBackWithoutChangingStoredChoice() {
        for (sdk in 26..40) {
            assertTrue(AppColorTheme.CLASSIC_ORANGE.isAvailable(sdk))
            assertEquals(AppColorTheme.CLASSIC_ORANGE, AppColorTheme.CLASSIC_ORANGE.effectiveTheme(sdk))
            assertEquals(sdk >= 31, AppColorTheme.MATERIAL_YOU.isAvailable(sdk))
            assertEquals(
                if (sdk >= 31) AppColorTheme.MATERIAL_YOU else AppColorTheme.CLASSIC_ORANGE,
                AppColorTheme.MATERIAL_YOU.effectiveTheme(sdk)
            )
        }
        assertEquals(AppColorTheme.MATERIAL_YOU, AppColorTheme.fromStored("MATERIAL_YOU"))
    }

    @Test fun paletteAndAppearanceAreIndependent() {
        for (palette in AppColorTheme.entries) {
            for (systemIsDark in listOf(false, true)) {
                assertEquals(systemIsDark, AppThemeMode.SYSTEM.isDark(systemIsDark))
                assertFalse(AppThemeMode.LIGHT.isDark(systemIsDark))
                assertTrue(AppThemeMode.DARK.isDark(systemIsDark))
                assertEquals(palette, palette.effectiveTheme(31))
            }
        }
    }

    @Test fun searchSeparatesAppPaletteFromAppearanceMode() {
        val caps = SettingsSearchCapabilities(false, false, false, false)
        for (query in listOf("Material You", "classic orange", "wallpaper", "palette", "monet")) {
            assertEquals(query, setOf(SettingsRowId.APP_COLOR_THEME), filterSettingsRows(query, caps))
        }
        assertEquals(setOf(SettingsRowId.APP_THEME), filterSettingsRows("dark mode", caps))
        val matches = filterSettingsRows("app theme", caps)
        assertTrue(SettingsRowId.APP_THEME in matches)
        assertTrue(SettingsRowId.APP_COLOR_THEME in matches)
        assertTrue(SettingsRowId.APP_COLOR_THEME in filterSettingsRows("", caps))
    }
}
