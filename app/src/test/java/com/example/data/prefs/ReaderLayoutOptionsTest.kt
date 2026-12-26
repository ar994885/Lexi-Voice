package com.example.data.prefs

import com.example.ui.components.buildFontFaceInjectionScript
import com.example.ui.components.buildThemeInjectionScript
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderLayoutOptionsTest {
    @Test fun defaultMarginsMatchBothLegacyModes() {
        val layout=ReaderLayoutOptions()
        assertEquals(ReaderMargins(20,20,14,14),layout.margins(20,true))
        assertEquals(ReaderMargins(20,20,18,64),layout.margins(20,false))
        assertEquals(19,layout.effectiveFont(19.8f,false))
        assertEquals(19,layout.effectiveFont(19.8f,true))
        assertEquals(layout,ReaderLayoutOptions.decode(null))
    }
    @Test fun scaledSplitMarginsAndFontSizeAreBounded(){
        val layout=ReaderLayoutOptions(1.5f,true,true,12,30,20,42,true,85,true)
        assertEquals(layout,ReaderLayoutOptions.decode(layout.encode()))
        assertEquals(ReaderMargins(18,45,30,63),layout.margins(30,true))
        assertEquals(30,layout.effectiveFont(20f,false))
        assertEquals(20,layout.effectiveFont(20f,true))
        val bad=ReaderLayoutOptions.decode("""{"scale":999,"left":999,"right":-99,"top":999,"bottom":999,"condenseVersion":2,"condense":999,"independentMargins":true,"scaleMargins":true}""")
        assertEquals(ReaderMargins(64,0,96,96),bad.margins(20,true))
        assertEquals(125,bad.condense)
        val tooNarrow=ReaderLayoutOptions.decode("""{"condenseVersion":2,"condense":10}""")
        assertEquals(75,tooNarrow.condense)
    }
    @Test fun legacyCondenseTrackingValuesMigrateNeutrallyTo100Percent() {
        assertEquals(100, ReaderLayoutOptions.decode("""{"condense":0}""").condense)
        assertEquals(100, ReaderLayoutOptions.decode("""{"condense":8}""").condense)
        assertEquals(100, ReaderLayoutOptions.decode("""{"condense":15}""").condense)
        assertEquals(100, ReaderLayoutOptions.decode("""{}""").condense)
        assertEquals(90, ReaderLayoutOptions.decode("""{"condenseVersion":2,"condense":90}""").condense)
    }
    @Test fun roleFontsOnlyOverrideChosenRolesAndValidateCustomNames(){
        val role=ReaderRoleFonts(heading=ReaderRoleFont(ReaderFontFamily.SERIF),code=ReaderRoleFont(ReaderFontFamily.CUSTOM,"My Font"))
        assertEquals(role,ReaderRoleFonts.decode(role.encode()))
        val css=role.css()
        assertTrue(css.contains("body h1"))
        assertTrue(css.contains("LexiLiterata"))
        assertTrue(css.contains("body code"))
        assertTrue(css.contains("LexiRoleCode"))
        assertFalse(css.contains("body blockquote"))
        assertFalse(ReaderRoleFonts(heading=ReaderRoleFont(ReaderFontFamily.CUSTOM,"../evil")).css().contains("evil"))
        val fonts=buildFontFaceInjectionScript("",role)
        assertTrue(fonts.contains("LexiRoleCode"))
        assertTrue(fonts.contains("My+Font"))
        assertEquals(ReaderRoleFont(),role.withoutDeleted("My Font").code)
        assertEquals(ReaderRoleFont(),role.resolve(emptySet()).code)
    }
    @Test fun customLayoutActuallyProducesScrollMarginsAndFontScale(){
        val original=ReaderSettings()
        val legacy=buildThemeInjectionScript(original,true)
        assertFalse(legacy.contains("html>body {padding:"))
        assertFalse(legacy.contains("font-stretch:"))
        assertFalse(legacy.contains("scaleX("))
        val settings=original.copy(
            readingMode = ReaderMode.SCROLL,
            fontSizeSp=20f,
            typography=ReaderTypographySettings(
                layout=ReaderLayoutOptions(fontScale=1.5f,independentMargins=true,left=12,right=28,top=18,bottom=40,condense=85),
                roleFonts=ReaderRoleFonts(heading=ReaderRoleFont(ReaderFontFamily.SERIF))
            )
        )
        val flowCss=buildThemeInjectionScript(settings,true)
        assertTrue(flowCss.contains("font-size: 30px"))
        assertTrue(flowCss.contains("html>body {padding:18px 28px 40px 12px!important;}"))
        assertFalse(flowCss.contains("letter-spacing:"))
        assertTrue(flowCss.contains("font-stretch:85% !important;"))
        assertTrue(flowCss.contains("transform:scaleX(0.8500) !important;"))
        assertTrue(flowCss.contains("width:calc(100% / 0.8500) !important;"))
        assertTrue(flowCss.contains("body blockquote p"))
        assertTrue(flowCss.contains("body h1"))

        val pagedCss=buildThemeInjectionScript(settings.copy(readingMode = ReaderMode.PAGED),true)
        assertTrue(pagedCss.contains("font-stretch:85% !important;"))
        assertFalse(pagedCss.contains("transform:scaleX("))
        assertFalse(pagedCss.contains("width:calc(100% /"))

        val publisherCss=buildThemeInjectionScript(settings.copy(typography=settings.typography.copy(publisherTypography=true)),true)
        assertFalse(publisherCss.contains("font-size: 30px"))
        assertFalse(publisherCss.contains("font-stretch:"))
        assertFalse(publisherCss.contains("scaleX("))
    }
}
