package com.example.ui.components

import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.ReaderThemeDecor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2FragmentationTest {

    @Test
    fun pagedThemeScriptEmitsPagedCompatConfigWithoutConflictingKeepTogether() {
        val script = buildThemeInjectionScript(
            settings = ReaderSettings(
                usePublisherStyling = true,
                readingMode = ReaderMode.PAGED,
                themeDecor = ReaderThemeDecor(overridePublisherColors = false)
            ),
            forceScrollMode = true
        )
        assertTrue(script.contains(""""isPaged":true"""))
        // If legacy in-WebView Paged CSS is enabled it includes the matching override;
        // when disabled, no stray break-inside:avoid-column overrides paged-engine.js.
        val css = script.replace("\\\"", "\"")
        if (css.contains("break-inside: avoid-column")) {
            assertTrue(css.contains("""html body [data-lexi-fragmentable="1"]"""))
            assertTrue(css.contains("""table[data-lexi-fragmentable="1"] tr[data-lexi-oversized-row="1"]"""))
        } else {
            assertFalse(css.contains("""data-lexi-fragmentable="1""""))
        }
    }

    @Test
    fun flowThemeScriptSetsPagedFalseAndOmitsFragmentationOverrides() {
        val script = buildThemeInjectionScript(
            settings = ReaderSettings(
                usePublisherStyling = true,
                readingMode = ReaderMode.SCROLL,
                themeDecor = ReaderThemeDecor(overridePublisherColors = false)
            ),
            forceScrollMode = true
        )
        assertTrue(script.contains(""""isPaged":false"""))
        assertFalse(script.contains("""data-lexi-fragmentable="1""""))
        assertFalse(script.contains("""data-lexi-oversized-row="1""""))
    }
}
