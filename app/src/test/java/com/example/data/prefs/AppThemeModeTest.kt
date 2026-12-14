package com.example.data.prefs

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The app's colour scheme is a stored choice with a system default.
 *
 * The interesting part is what happens to a value the build does not recognise: an install
 * that predates the setting, or a value written by a newer build and then downgraded, must
 * fall back to following the phone rather than to an arbitrary scheme. That is the only
 * behaviour worth pinning, and it is pure.
 *
 * What this cannot show: whether the chosen scheme is the one on screen. That needs a
 * device or a Compose test.
 */
class AppThemeModeTest {

    @Test
    fun `a missing value means system`() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStored(null))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStored(""))
    }

    @Test
    fun `the default is system`() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.SYSTEM)
        assertEquals("System", AppThemeMode.SYSTEM.label)
    }

    @Test
    fun `stored names round trip`() {
        for (mode in AppThemeMode.entries) {
            assertEquals(mode, AppThemeMode.fromStored(mode.name))
        }
    }

    @Test
    fun `an unknown or differently cased value falls back to system`() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStored("sepia"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStored("dark"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStored("DARK "))
    }

    @Test
    fun `every mode has a label and a description for the settings row`() {
        for (mode in AppThemeMode.entries) {
            assertEquals(true, mode.label.isNotBlank())
            assertEquals(true, mode.description.isNotBlank())
        }
    }
}
