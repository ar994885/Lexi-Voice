package com.example.data.prefs

import org.junit.Assert.*
import org.junit.Test

class ReaderBookTypographyTest {
    @Test fun bookStyleDoesNotCopyPlayerOrGlobalOptions() {
        val global=ReaderSettings(fontSizeSp=19f,footer=ReaderFooterSettings(bookProgress=true),audiobookForwardSeconds=33)
        val local=ReaderSettings(fontSizeSp=31f,textAlign=ReaderTextAlign.RIGHT,customCss="p{}",
            typography=ReaderTypographySettings(indent=2f),bookTypographyEnabled=true)
        val restored=ReaderBookTypography.decode(ReaderBookTypography.encode(local),global)
        assertEquals(31f,restored.fontSizeSp,0f)
        assertEquals(ReaderTextAlign.RIGHT,restored.textAlign)
        assertEquals("p{}",restored.customCss)
        assertEquals(local.typography,restored.typography)
        assertEquals(global.footer,restored.footer)
        assertEquals(33,restored.audiobookForwardSeconds)
        assertFalse(restored.bookTypographyEnabled)
        val globalRestored=ReaderBookTypography.copyStyle(global,restored)
        assertEquals(global,globalRestored)
    }
    @Test fun invalidAndPartialProfileInherits() {
        val global=ReaderSettings(fontSizeSp=23f,customFontName="good")
        assertEquals(global,ReaderBookTypography.decode("broken",global))
        val restored=ReaderBookTypography.decode("""{"fontSize":999,"align":"unknown"}""",global)
        assertEquals(36f,restored.fontSizeSp,0f)
        assertEquals(global.customFontName,restored.customFontName)
        assertEquals(global.textAlign,restored.textAlign)
    }
    @Test fun unrelatedSettingsCannotChangeDocumentKey() {
        val base=ReaderSettings()
        val changed=base.copy(footer=ReaderFooterSettings(battery=true), brightnessLevel=.2f,
            volumeKeysTurnPages=true,keepScreenAwake=true,bookTypographyEnabled=true,audiobookRewindSeconds=49,
            themeDecor=ReaderThemeDecor(warmth=35,dimmer=18,footerHex="#112233",savedPalettes=listOf(ReaderSavedPalette("Night","#111111","#ffffff","#eeeeee"))))
        assertEquals(base.forReaderDocument(),changed.forReaderDocument())
        assertNotEquals(base.forReaderDocument(),base.copy(fontSizeSp=24f).forReaderDocument())
        assertNotEquals(base.forReaderDocument(),base.copy(themeDecor=ReaderThemeDecor(texture=ReaderPaperTexture.STARS)).forReaderDocument())
        assertNotEquals(base.forReaderDocument(),base.copy(typography=ReaderTypographySettings(indent=1f)).forReaderDocument())
    }
}
