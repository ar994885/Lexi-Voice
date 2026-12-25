package com.example.data.prefs

import org.junit.Assert.*
import org.junit.Test

class ReaderThemeDecorTest {
    @Test fun defaultsAndInvalidDataDoNotChangeExistingTheme() {
        assertEquals(ReaderThemeDecor(),ReaderThemeDecor.decode(null))
        assertEquals(ReaderThemeDecor(),ReaderThemeDecor.decode("invalid"))
        assertEquals("",ReaderThemeDecor().textureCss(false))
        assertEquals("",ReaderThemeDecor(texture=ReaderPaperTexture.STARS,textureOpacity=0).textureCss(true))
    }
    @Test fun savedPaletteRoundTripAndBoundedValues() {
        val palette=ReaderSavedPalette("Night","#111111","#EEEEEE","#77AAFF","#BBAACC")
        val d=ReaderThemeDecor(true,"#112233",42,53,ReaderPaperTexture.STARS,85,true,true,listOf(palette))
        assertEquals(d,ReaderThemeDecor.decode(d.encode()))
        val bad=ReaderThemeDecor.decode("""{"warmth":999,"dimmer":-1,"opacity":200,"footer":"url(evil)","texture":"UNKNOWN"}""")
        assertEquals(60,bad.warmth)
        assertEquals(0,bad.dimmer)
        assertEquals(100,bad.textureOpacity)
        assertEquals("",bad.footerHex)
        assertEquals(ReaderPaperTexture.NONE,bad.texture)
    }
    @Test fun palettesAreValidatedAndDeduplicated() {
        val list=listOf(ReaderSavedPalette(" Night ","#112233","#ffffff","#ccdddd"),
            ReaderSavedPalette("night","#abcdef","#ffffff","#abcdef"),
            ReaderSavedPalette("Invalid","url(foo)","#ffffff","#eeeeee"))
        val d=ReaderThemeDecor.decode(ReaderThemeDecor(savedPalettes=list).encode())
        assertEquals(1,d.savedPalettes.size)
        assertEquals("Night",d.savedPalettes.first().name)
        assertEquals("#FFFFFF",d.savedPalettes.first().text)
    }
    @Test fun contrastUsesWcagLuminanceAndRejectsBadColors() {
        assertEquals(21.0,readerContrastRatio("#ffffff","#000000")!!,0.0001)
        assertEquals(1.0,readerContrastRatio("#123456","#123456")!!,0.0001)
        assertNull(readerContrastRatio("red","#ffffff"))
        assertNull(readerColorHex("#ffffff;body{}"))
    }
    @Test fun customBackgroundUsesOnlyValidatedTokenAndBoundedSoftness() {
        val id="a".repeat(32)
        val decor=ReaderThemeDecor(texture=ReaderPaperTexture.CUSTOM,textureOpacity=30,customBackgroundId=id,backgroundBlur=2)
        assertEquals(decor,ReaderThemeDecor.decode(decor.encode()))
        val css=decor.textureCss(false,"#FFFFFF","https://example.invalid/background/")
        assertTrue(css.contains("$id-2.webp"))
        assertTrue(css.contains("rgba(255,255,255,0.700)"))
        assertTrue(css.contains("100vw 100vh,auto 100vh"))
        assertFalse(css.contains("background-attachment:fixed"))
        assertEquals("",decor.copy(customBackgroundId="../private").textureCss(false,"#FFFFFF","https://example.invalid/background/"))
        assertNull(readerBackgroundId("../file"))
        assertEquals("$id-2.webp",readerBackgroundFileName("$id-2.webp",id))
        assertNull(readerBackgroundFileName("../$id-2.webp",id))
        assertNull(readerBackgroundFileName("$id-4.webp",id))
        assertNull(readerBackgroundFileName("$id-2.webp","b".repeat(32)))
        assertTrue(decor.copy(backgroundBlur=100).textureCss(false,"#FFFFFF","https://example.invalid/background/").contains("$id-3.webp"))
    }
    @Test fun textureUsesFixedCssOnlyAndSharedLayers() {
        val css=ReaderThemeDecor(texture=ReaderPaperTexture.PAPER,textureOpacity=40).textureCss(false)
        assertTrue(css.contains("radial-gradient"))
        assertTrue(css.contains("data-lexi-layer=front"))
        assertTrue(css.contains("data-lexi-layer=reveal"))
        assertFalse(css.contains("url("))
        assertFalse(css.contains("font-size"))
    }

    @Test fun addedPaperPresetsUseStaticCssAndRoundTrip(){
        for(texture in listOf(ReaderPaperTexture.PARCHMENT,ReaderPaperTexture.MIST)){
            val decor=ReaderThemeDecor(texture=texture,textureOpacity=50)
            assertEquals(decor,ReaderThemeDecor.decode(decor.encode()))
            val css=decor.textureCss(false)
            assertTrue(css.contains("radial-gradient"))
            assertFalse(css.contains("url("))
            assertTrue(css.contains("data-lexi-layer=front"))
        }
    }
}
