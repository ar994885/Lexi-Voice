package com.example.data.prefs

import org.junit.Assert.*
import org.junit.Test

class ReaderDisplayOptionsTest {
    @Test fun missingOrBrokenOptionsKeepOriginalAppearance() {
        assertEquals(ReaderFooterSettings(), ReaderFooterSettings.decode(null))
        assertEquals(ReaderFooterSettings(), ReaderFooterSettings.decode("not json"))
        assertEquals(ReaderTypographySettings(), ReaderTypographySettings.decode(null))
        assertEquals("", ReaderTypographySettings().css())
    }
    @Test fun footerRoundTripAndClamps() {
        val full = ReaderFooterSettings(false,false,true,true,true,true,true,true,15,22)
        assertEquals(full,ReaderFooterSettings.decode(full.encode()))
        val invalid = ReaderFooterSettings.decode("""{"fontSize":100,"margin":-9}""")
        assertEquals(16,invalid.fontSize)
        assertEquals(4,invalid.margin)
    }
    @Test fun typographyRoundTrips() {
        val type=ReaderTypographySettings(.03f,.09f,2f,700,true,true,true,true,false,true, overrideTextSize=true, overrideParagraphSpacing=true)
        assertEquals(type,ReaderTypographySettings.decode(type.encode()))
        val css=type.css()
        assertTrue(css.contains("letter-spacing:0.030em"))
        assertTrue(css.contains("word-spacing:0.090em"))
        assertTrue(css.contains("text-indent:2.000em"))
        assertTrue(css.contains("hyphens:auto"))
        assertTrue(css.contains("body p:empty"))
        assertFalse(css.contains("text-shadow"))
        assertFalse(css.contains("lexi-s"))
        assertTrue(type.shadowCss().contains("text-shadow:none !important"))
    }
    @Test fun shadowDefaultsOnWithoutSyntheticShadowAndOffOverridesPublisherMode() {
        val fresh = ReaderTypographySettings.decode("{}")
        assertTrue(fresh.shadow)
        assertEquals("", fresh.shadowCss())
        assertFalse(fresh.css().contains("text-shadow"))

        val explicitOff = ReaderTypographySettings.decode("""{"shadow":false,"publisherTypography":true}""")
        assertFalse(explicitOff.shadow)
        assertEquals("", explicitOff.css())
        assertTrue(explicitOff.shadowCss().contains("text-shadow:none !important"))
        assertFalse(explicitOff.shadowCss().contains("lexi-tts-word"))
        assertFalse(explicitOff.shadowCss().contains("box-shadow"))

        val explicitOn = ReaderTypographySettings.decode("""{"shadow":true,"publisherTypography":false}""")
        assertTrue(explicitOn.shadow)
        assertEquals("", explicitOn.shadowCss())
        assertFalse(explicitOn.css().contains("text-shadow"))
    }
    @Test fun publisherDefaultSuppressesAdvancedOverridesWithoutDeletingThem() {
        val type=ReaderTypographySettings(letterSpacing=.07f,weight=700,dropCapMode=DropCapMode.ADD,publisherTypography=true)
        assertEquals("",type.css())
        assertEquals(type,ReaderTypographySettings.decode(type.encode()))
        assertTrue(type.copy(publisherTypography=false).css().contains("first-letter"))
    }
    @Test fun legacyDropCapBooleanMigratesAndPerFieldOverridesStayIndependent() {
        val legacyTrue = ReaderTypographySettings.decode("""{"dropCap":true}""")
        assertEquals(DropCapMode.ADD, legacyTrue.dropCapMode)
        val legacyFalse = ReaderTypographySettings.decode("""{"dropCap":false}""")
        assertEquals(DropCapMode.ORIGINAL, legacyFalse.dropCapMode)

        val baseWithDormant = ReaderTypographySettings(
            letterSpacing = 0.08f,
            wordSpacing = 0.12f,
            indent = 2.0f,
            weight = 700,
            italic = true,
            hangingPunctuation = true,
            dropCapMode = DropCapMode.CLAMP,
            publisherTypography = true,
            originalOverrides = setOf(TypographyOverrideField.FIRST_LINE_INDENT)
        )
        assertEquals(baseWithDormant, ReaderTypographySettings.decode(baseWithDormant.encode()))
        val css = baseWithDormant.css()
        assertTrue(css.contains("data-lexi-prose-indent"))
        assertTrue(css.contains("text-indent:2.000em"))
        assertFalse(css.contains("letter-spacing"))
        assertFalse(css.contains("word-spacing"))
        assertFalse(css.contains("font-weight"))
        assertFalse(css.contains("font-style"))
        assertFalse(css.contains("first-letter"))
        assertFalse(css.contains("data-lexi-drop-letter"))
        assertFalse(css.contains("hanging-punctuation"))
        assertFalse(css.contains("--lexi-hang-indent"))

        // Deliberate zero indent when FIRST_LINE_INDENT is explicitly active emits 0.000em
        val explicitZero = baseWithDormant.copy(indent = 0f)
        assertTrue(explicitZero.css().contains("text-indent:0.000em"))
        // Clearing overrides returns clean empty CSS without erasing saved slider values
        val cleared = baseWithDormant.clearOriginalOverrides()
        assertEquals("", cleared.css())
        assertEquals(2.0f, cleared.indent, 0.001f)
    }
    @Test fun invalidValuesAreBoundedAndFinite() {
        val css=ReaderTypographySettings(Float.NaN,99f,-1f,999).css()
        assertFalse(css.contains("NaN"))
        assertTrue(css.contains("word-spacing:0.300em"))
        assertFalse(css.contains("text-indent"))
        assertFalse(css.contains("font-weight"))
    }
    @Test fun chapterProgressIsBounded() {
        assertEquals(0,readerBookPercent(0,0,1f))
        assertEquals(0,readerBookPercent(0,100,Float.NaN))
        assertEquals(50,readerBookPercent(49,100,1f))
        assertEquals(100,readerBookPercent(99,100,1f))
    }
    @Test fun scrollScreenfulsHandleShortAndPartialLastPage() {
        assertNull(readerScreenfuls(0,0,100))
        assertEquals(0 to 1,readerScreenfuls(0,100,90))
        assertEquals(0 to 3,readerScreenfuls(0,100,250))
        assertEquals(1 to 3,readerScreenfuls(100,100,250))
        assertEquals(2 to 3,readerScreenfuls(150,100,250))
        assertEquals(0 to Int.MAX_VALUE,readerScreenfuls(0,1,Int.MAX_VALUE))
    }
}
