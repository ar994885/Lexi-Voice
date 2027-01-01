package com.example.ui.components

import com.example.data.prefs.ReaderLayoutOptions
import com.example.data.prefs.ReaderTypographySettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3AxisMathTest {

    @Test
    fun flowCondenseRtlOriginMatchesBothDirAttributeAndComputedDataAttr() {
        val typo = ReaderTypographySettings(
            publisherTypography = false,
            layout = ReaderLayoutOptions(condense = 85)
        )
        val css = typo.condenseCss(isPaged = false)
        assertTrue(css.contains("""body[dir="rtl"] p"""))
        assertTrue(css.contains("""body[data-lexi-dir="rtl"] p"""))
        assertTrue(css.contains("transform-origin:right top !important"))
    }

    @Test
    fun neutralOrPagedCondenseDoesNotEmitFlowRtlOriginOverride() {
        val neutral = ReaderTypographySettings(
            publisherTypography = false,
            layout = ReaderLayoutOptions(condense = 100)
        )
        assertFalse(neutral.condenseCss(isPaged = false).contains("data-lexi-dir"))

        val active = ReaderTypographySettings(
            publisherTypography = false,
            layout = ReaderLayoutOptions(condense = 80)
        )
        assertFalse(active.condenseCss(isPaged = true).contains("data-lexi-dir"))
    }
}
