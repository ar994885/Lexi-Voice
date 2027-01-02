package com.example.ui

import com.example.data.prefs.AppMotionMode
import com.example.ui.components.ShareTargetApp
import com.example.ui.components.computePullIndicatorFraction
import com.example.ui.components.particleMorphState
import com.example.ui.components.resolveEffectiveMotionMode
import com.example.ui.components.shareAppSortBucket
import com.example.ui.components.shouldShowDelayedLoader
import com.example.ui.components.sortShareTargetApps
import com.example.ui.screens.SETTINGS_SEARCH_CATALOG
import com.example.ui.screens.SettingsRowId
import com.example.ui.screens.SettingsSearchCapabilities
import com.example.ui.screens.filterSettingsRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4MotionAndPolishTest {

    @Test
    fun shareAppSortBucket_mapsLettersAndSymbolsCorrectly() {
        assertEquals("A", shareAppSortBucket("alpha"))
        assertEquals("Z", shareAppSortBucket("  Zebra"))
        assertEquals("#", shareAppSortBucket("1Password"))
        assertEquals("#", shareAppSortBucket("!Notes"))
        assertEquals("#", shareAppSortBucket("#Hash"))
        assertEquals("#", shareAppSortBucket("   "))
    }

    @Test
    fun sortShareTargetApps_ordersAiFirstThenOther_AZThenHash() {
        fun app(label: String, pkg: String, isAi: Boolean) = ShareTargetApp(
            label = label,
            packageName = pkg,
            activityName = "$pkg.ShareActivity",
            isAiApp = isAi,
            icon = null
        )

        val unsorted = listOf(
            app("9Notes", "com.nine", false),
            app("Zebra Mail", "com.zebra", false),
            app("Perplexity", "ai.perplexity.app.android", true),
            app("#Clip", "com.clip", false),
            app("2AI", "com.openai.two", true),
            app("Alpha Writer", "com.alpha", false),
            app("Claude", "com.anthropic.claude", true),
            app("ChatGPT", "com.openai.chatgpt", true),
            app("beta docs", "com.beta", false)
        )

        val sorted = sortShareTargetApps(unsorted)
        assertEquals(
            listOf("ChatGPT", "Claude", "Perplexity", "2AI", "Alpha Writer", "beta docs", "Zebra Mail", "#Clip", "9Notes"),
            sorted.map { it.label }
        )
    }

    @Test
    fun settingsCatalog_validatorRenamedToEpubCheckWithApprovedCopyAndEditionGate() {
        val descriptor = SETTINGS_SEARCH_CATALOG.first { it.id == SettingsRowId.VALIDATOR }
        assertEquals("EPUBCheck", descriptor.title)
        assertEquals(
            "Checks exported EPUBs for formatting and compatibility errors. Optional download (~21 MB).",
            descriptor.description
        )

        val proCaps = SettingsSearchCapabilities(
            hasAllFilesScan = true,
            epubCheckEnabled = true,
            inAppUpdaterEnabled = true,
            hasSavedExportFolders = true
        )
        val fossCaps = proCaps.copy(epubCheckEnabled = false)

        assertTrue(SettingsRowId.VALIDATOR in filterSettingsRows("EPUBCheck", proCaps))
        assertTrue(SettingsRowId.VALIDATOR in filterSettingsRows("validator", proCaps))
        assertTrue(SettingsRowId.VALIDATOR in filterSettingsRows("downloaded validator", proCaps))
        assertTrue(SettingsRowId.VALIDATOR in filterSettingsRows("download", proCaps))
        assertFalse(SettingsRowId.VALIDATOR in filterSettingsRows("EPUBCheck", fossCaps))
    }

    @Test
    fun resolveEffectiveMotionMode_respectsSystemAnimatorScale() {
        assertEquals(AppMotionMode.OFF, resolveEffectiveMotionMode(AppMotionMode.FULL, 0f))
        assertEquals(AppMotionMode.OFF, resolveEffectiveMotionMode(AppMotionMode.REDUCED, 0f))
        assertEquals(AppMotionMode.OFF, resolveEffectiveMotionMode(AppMotionMode.OFF, 1f))
        assertEquals(AppMotionMode.REDUCED, resolveEffectiveMotionMode(AppMotionMode.FULL, 0.5f))
        assertEquals(AppMotionMode.REDUCED, resolveEffectiveMotionMode(AppMotionMode.REDUCED, 0.5f))
        assertEquals(AppMotionMode.FULL, resolveEffectiveMotionMode(AppMotionMode.FULL, 1f))
    }

    @Test
    fun particleMorphState_gathersToBookThenDispersesToWaveformInBounds() {
        val start = particleMorphState(0f)
        val gatheredBook = particleMorphState(0.35f)
        val waveformPeak = particleMorphState(0.76f)
        val end = particleMorphState(0.99f)

        assertEquals(0f, start.gatherFactor, 0.01f)
        assertEquals(0f, start.waveFactor, 0.01f)

        assertEquals(1f, gatheredBook.gatherFactor, 0.01f)
        assertEquals(0f, gatheredBook.waveFactor, 0.01f)

        assertTrue(waveformPeak.waveFactor > 0.9f)
        assertTrue(end.waveFactor < 0.1f)

        for (step in 0..40) {
            val s = particleMorphState(step / 40f)
            assertTrue("gather out of bounds: ${s.gatherFactor}", s.gatherFactor in 0f..1f)
            assertTrue("wave out of bounds: ${s.waveFactor}", s.waveFactor in 0f..1f)
            assertTrue("pulse out of bounds: ${s.pulse}", s.pulse in 0f..1f)
        }
    }

    @Test
    fun delayedLoaderGate_avoidsFlashAndNeverWaitsAfterCompletion() {
        assertFalse(shouldShowDelayedLoader(isLoading = true, elapsedMillis = 0L, delayMillis = 250L))
        assertFalse(shouldShowDelayedLoader(isLoading = true, elapsedMillis = 249L, delayMillis = 250L))
        assertTrue(shouldShowDelayedLoader(isLoading = true, elapsedMillis = 250L, delayMillis = 250L))
        assertFalse(shouldShowDelayedLoader(isLoading = false, elapsedMillis = 5000L, delayMillis = 250L))
    }

    @Test
    fun pullIndicatorFraction_clampsNegativeAndCapsOvershoot() {
        assertEquals(0f, computePullIndicatorFraction(-0.4f), 0.001f)
        assertEquals(0.6f, computePullIndicatorFraction(0.6f), 0.001f)
        assertEquals(1.35f, computePullIndicatorFraction(2.5f), 0.001f)
    }
}
