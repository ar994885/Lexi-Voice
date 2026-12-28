package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class AppThemeContrastTest {
    @Test
    fun paperPaletteMeetsNormalTextContrast() {
        checkContrast(OnBackgroundLight, SurfaceLight)
        checkContrast(OnSurfaceVariantLight, SurfaceLight)
        checkContrast(AccentOnPrimaryLight, AccentPrimaryLight)
        checkContrast(AccentOnContainerLight, AccentContainerLight)
        checkContrast(NeutralOnContainerLight, NeutralContainerLight)
        checkContrast(AccentPrimaryLight, SurfaceLight)
    }

    @Test
    fun inkPaletteMeetsNormalTextContrast() {
        checkContrast(OnBackgroundDark, SurfaceDark)
        checkContrast(OnSurfaceVariantDark, SurfaceDark)
        checkContrast(AccentOnPrimaryDark, AccentPrimaryDark)
        checkContrast(AccentOnContainerDark, AccentContainerDark)
        checkContrast(NeutralOnContainerDark, NeutralContainerDark)
        checkContrast(AccentPrimaryDark, SurfaceDark)
    }

    private fun checkContrast(foreground: Color, background: Color) {
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("Contrast must be at least 4.5:1, was $ratio", ratio >= 4.5f)
    }
}
