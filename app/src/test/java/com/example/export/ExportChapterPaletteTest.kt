package com.example.export

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.example.ui.theme.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportChapterPaletteTest {
    @Test
    fun lightSelectionPaletteUsesThemeAndReadableStates() {
        val colors = lightColorScheme(
            primary = AccentPrimaryLight, onPrimary = AccentOnPrimaryLight,
            primaryContainer = AccentContainerLight, onPrimaryContainer = AccentOnContainerLight,
            surface = SurfaceLight, onSurface = OnBackgroundLight,
            onSurfaceVariant = OnSurfaceVariantLight, outline = OutlineLight
        )
        val palette = ExportChapterPalette.from(colors)
        assertEquals(AccentContainerLight.toArgb(), palette.selectedBackground)
        assertEquals(SurfaceLight.toArgb(), palette.unselectedBackground)
        assertContrast(colors.primary, colors.onPrimary, 4.5f)
        checkPalette(palette)
    }

    @Test
    fun darkSelectionPaletteUsesThemeAndReadableStates() {
        val colors = darkColorScheme(
            primary = AccentPrimaryDark, onPrimary = AccentOnPrimaryDark,
            primaryContainer = AccentContainerDark, onPrimaryContainer = AccentOnContainerDark,
            surface = SurfaceDark, onSurface = OnBackgroundDark,
            onSurfaceVariant = OnSurfaceVariantDark, outline = OutlineDark
        )
        val palette = ExportChapterPalette.from(colors)
        assertEquals(AccentContainerDark.toArgb(), palette.selectedBackground)
        assertEquals(SurfaceDark.toArgb(), palette.unselectedBackground)
        assertContrast(colors.primary, colors.onPrimary, 4.5f)
        checkPalette(palette)
    }

    private fun checkPalette(palette: ExportChapterPalette) {
        assertNotEquals(palette.selectedBackground, palette.unselectedBackground)
        assertContrast(Color(palette.selectedText), Color(palette.selectedBackground), 4.5f)
        assertContrast(Color(palette.unselectedText), Color(palette.unselectedBackground), 4.5f)
        assertContrast(Color(palette.unselectedMeta), Color(palette.unselectedBackground), 4.5f)
        assertContrast(Color(palette.selectedBorder), Color(palette.selectedBackground), 3f)
        assertContrast(Color(palette.selectedBorder), Color(palette.unselectedBackground), 3f)
        assertContrast(Color(palette.unselectedCheck), Color(palette.unselectedBackground), 3f)
    }

    private fun assertContrast(a: Color, b: Color, minimum: Float) {
        val first = a.luminance()
        val second = b.luminance()
        val ratio = (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
        assertTrue("Expected at least $minimum:1, got $ratio:1", ratio >= minimum)
    }
}
