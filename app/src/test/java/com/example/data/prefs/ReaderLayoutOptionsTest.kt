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
        val layout=ReaderLayoutOptions(1.5f,true,true,12,30,20,42,true,8,true)
        assertEquals(layout,ReaderLayoutOptions.decode(layout.encode()))
        assertEquals(ReaderMargins(18,45,30,63),layout.margins(30,true))
        assertEquals(30,layout.effectiveFont(20f,false))
        assertEquals(20,layout.effectiveFont(20f,true))
        val bad=ReaderLayoutOptions.decode("""{"scale":999,"left":999,"right":-99,"top":999,"bottom":999,"condense":999,"independentMargins":true,"scaleMargins":true}""")
        assertEquals(ReaderMargins(64,0,96,96),bad.margins(20,true))
        assertEquals(15,bad.condense)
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
        val settings=original.copy(fontSizeSp=20f,typography=ReaderTypographySettings(
            layout=ReaderLayoutOptions(fontScale=1.5f,independentMargins=true,left=12,right=28,top=18,bottom=40,condense=10),
            roleFonts=ReaderRoleFonts(heading=ReaderRoleFont(ReaderFontFamily.SERIF))))
        val css=buildThemeInjectionScript(settings,true)
        assertTrue(css.contains("font-size: 30px"))
        assertTrue(css.contains("html>body {padding:18px 28px 40px 12px!important;}"))
        assertTrue(css.contains("letter-spacing:-0.040em"))
        assertTrue(css.contains("body h1"))
        val publisherCss=buildThemeInjectionScript(settings.copy(typography=settings.typography.copy(publisherTypography=true)),true)
        assertFalse(publisherCss.contains("font-size: 30px"))
        assertFalse(publisherCss.contains("letter-spacing:-0.040em"))
    }
}
