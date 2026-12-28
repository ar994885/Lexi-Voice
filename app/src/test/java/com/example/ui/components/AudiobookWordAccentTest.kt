package com.example.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.SurfaceLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookWordAccentTest {
    @Test fun playbackRetainsOriginalGoldAcrossThemes() {
        assertEquals(Color(0xFF8C6214), wordAccentForSurface(SurfaceLight))
        assertEquals(Color(0xFFE9B872), wordAccentForSurface(SurfaceDark))
        for (surface in listOf(SurfaceLight, SurfaceDark)) {
            val fg = wordAccentForSurface(surface).luminance()
            val bg = surface.luminance()
            assertTrue((maxOf(fg, bg) + .05f) / (minOf(fg, bg) + .05f) >= 4.5f)
        }
    }
}
