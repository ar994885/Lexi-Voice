package com.example.ui.components

import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.ReaderTypographySettings
import com.example.data.prefs.TypographyOverrideField
import com.example.tts.shouldReinitTtsOnEngineListReload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseFFontAndTtsEnginePolicyTest {

    @Test
    fun fontSizeLabelDistinguishesPublisherDefaultOverrideAndStandardModes() {
        val publisherDefault = ReaderSettings(
            fontSizeSp = 22f,
            usePublisherStyling = true,
            typography = ReaderTypographySettings(publisherTypography = true)
        )
        assertTrue(isPublisherFontSizeActive(publisherDefault))
        assertEquals("Publisher default • saved 22 sp", formatFontSizeLabel(publisherDefault))

        val withExplicitOverride = publisherDefault.copy(
            fontSizeSp = 24f,
            typography = publisherDefault.typography
                .copy(overrideTextSize = true)
                .withExplicitOverride(TypographyOverrideField.TEXT_SIZE)
        )
        assertFalse(isPublisherFontSizeActive(withExplicitOverride))
        assertEquals("Override 24 sp", formatFontSizeLabel(withExplicitOverride))

        // Toggling EPUB default typography back ON clears explicit overrides while preserving saved fontSizeSp.
        val toggledBackOn = withExplicitOverride.copy(
            typography = withExplicitOverride.typography.copy(
                publisherTypography = true,
                originalOverrides = emptySet()
            )
        )
        assertTrue(isPublisherFontSizeActive(toggledBackOn))
        assertEquals("Publisher default • saved 24 sp", formatFontSizeLabel(toggledBackOn))

        // When publisher styling or EPUB default typography is off, standard sp label applies.
        val publisherStylingOff = withExplicitOverride.copy(usePublisherStyling = false)
        assertFalse(isPublisherFontSizeActive(publisherStylingOff))
        assertEquals("24 sp", formatFontSizeLabel(publisherStylingOff))

        val standardTypography = publisherDefault.copy(
            typography = publisherDefault.typography.copy(publisherTypography = false)
        )
        assertFalse(isPublisherFontSizeActive(standardTypography))
        assertEquals("22 sp", formatFontSizeLabel(standardTypography))
    }

    @Test
    fun togglingHiddenOrSecondaryEngineDoesNotTriggerTtsReinit() {
        assertFalse(
            shouldReinitTtsOnEngineListReload(
                hasInitializedEngine = true,
                isEngineReady = true,
                selectedEnginePackage = "com.google.android.tts",
                activeEnginePackage = "com.google.android.tts",
                resolvedDefaultEnginePackage = "com.google.android.tts",
                disabledEngines = setOf("com.other.tts")
            )
        )
        // Re-enabling a non-selected engine keeps active narration untouched too.
        assertFalse(
            shouldReinitTtsOnEngineListReload(
                hasInitializedEngine = true,
                isEngineReady = true,
                selectedEnginePackage = "",
                activeEnginePackage = "",
                resolvedDefaultEnginePackage = "com.google.android.tts",
                disabledEngines = setOf("com.third.tts")
            )
        )
    }

    @Test
    fun disablingActiveOrRestoringSelectedEngineTriggersTtsReinit() {
        // Active engine gets disabled -> must reinit onto another engine.
        assertTrue(
            shouldReinitTtsOnEngineListReload(
                hasInitializedEngine = true,
                isEngineReady = true,
                selectedEnginePackage = "com.google.android.tts",
                activeEnginePackage = "com.google.android.tts",
                resolvedDefaultEnginePackage = "com.google.android.tts",
                disabledEngines = setOf("com.google.android.tts")
            )
        )
        // System default engine gets disabled when selectedEnginePackage is blank -> must reinit.
        assertTrue(
            shouldReinitTtsOnEngineListReload(
                hasInitializedEngine = true,
                isEngineReady = true,
                selectedEnginePackage = "",
                activeEnginePackage = "",
                resolvedDefaultEnginePackage = "com.google.android.tts",
                disabledEngines = setOf("com.google.android.tts")
            )
        )
        // Reader's selected engine was previously disabled (running fallback) and is now re-enabled -> restore it.
        assertTrue(
            shouldReinitTtsOnEngineListReload(
                hasInitializedEngine = true,
                isEngineReady = true,
                selectedEnginePackage = "com.preferred.tts",
                activeEnginePackage = "",
                resolvedDefaultEnginePackage = "com.google.android.tts",
                disabledEngines = emptySet()
            )
        )
        // Engine not initialized yet -> must init.
        assertTrue(
            shouldReinitTtsOnEngineListReload(
                hasInitializedEngine = false,
                isEngineReady = false,
                selectedEnginePackage = "",
                activeEnginePackage = "",
                resolvedDefaultEnginePackage = "",
                disabledEngines = emptySet()
            )
        )
    }
}
