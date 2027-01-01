package com.example.data.prefs

import com.example.data.db.BookEntity
import com.example.ui.theme.ReaderThemeMode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReaderOptionsBackupTest {
    private fun book(id:Long, key:String, title:String="Example", size:Long=3000, author:String="Writer") =
        BookEntity(id=id, fileKey=key, folderKey="", isDirectPath=true, title=title, author=author, fileSizeBytes=size)

    @Test fun portableSnapshotDoesNotContainCssTokensOrUnrelatedPreferences(){
        val original=ReaderSettings(fontSizeSp=25f, fontFamily=ReaderFontFamily.CUSTOM, customFontName="ReadingFont",
            customCss="body { background: url(file:///private.png) }",
            themeMode=ReaderThemeMode.DARK_SLATE, readingMode=ReaderMode.PAGED,
            themeDecor=ReaderThemeDecor(texture=ReaderPaperTexture.CUSTOM,customBackgroundId="a".repeat(32),backgroundBlur=2),
            gestures=ReaderGestureOptions(),focus=ReaderFocusOptions(bionic=true),
            footer=ReaderFooterSettings(clock=true), audiobookRewindSeconds=45, audiobookForwardSeconds=70,
            brightnessLevel=.7f, showLibraryFolders=false)
        val raw=ReaderOptionsBackup.encodeGlobal(original)
        assertFalse(raw.toString().contains("private.png"))
        assertFalse(raw.toString().contains("a".repeat(32)))
        assertFalse(raw.has("audiobookRewindSeconds"))
        assertFalse(raw.has("brightness"))
        val existing=ReaderSettings(customCss="p{color:red}",audiobookRewindSeconds=15,audiobookForwardSeconds=120,
            brightnessLevel=.25f,showLibraryFolders=true)
        val restored=ReaderOptionsBackup.decodeGlobal(raw,existing,setOf("ReadingFont"))
        assertEquals(25f,restored.fontSizeSp,0f)
        assertEquals(ReaderFontFamily.CUSTOM,restored.fontFamily)
        assertEquals(ReaderThemeMode.DARK_SLATE,restored.themeMode)
        assertEquals(ReaderMode.PAGED,restored.readingMode)
        assertTrue(restored.focus.bionic)
        assertTrue(restored.footer.clock)
        assertEquals(ReaderPaperTexture.NONE,restored.themeDecor.texture)
        assertEquals("",restored.themeDecor.customBackgroundId)
        assertEquals(existing.customCss,restored.customCss)
        assertEquals(15,restored.audiobookRewindSeconds)
        assertEquals(120,restored.audiobookForwardSeconds)
        assertEquals(.25f,restored.brightnessLevel,0f)
        assertTrue(restored.showLibraryFolders)
    }

    @Test fun missingFontFallsBackAndImportedTokenAndCssAreIgnored(){
        val current=ReaderSettings(customCss="local",themeDecor=ReaderThemeDecor(texture=ReaderPaperTexture.PAPER,
            customBackgroundId="b".repeat(32)))
        val raw=JSONObject("""{"typography":{"fontFamily":"CUSTOM","fontName":"Missing","css":"evil","fontSize":1000},
            "decor":{"texture":"CUSTOM","backgroundId":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","warmth":999},
            "footer":{"fontSize":99},"turnSpeed":999999,"background":"url(invalid)"}""")
        val restored=ReaderOptionsBackup.decodeGlobal(raw,current,emptySet())
        assertEquals(ReaderFontFamily.ORIGINAL,restored.fontFamily)
        assertEquals("",restored.customFontName)
        assertEquals(36f,restored.fontSizeSp,0f)
        assertEquals("local",restored.customCss)
        assertEquals(ReaderPaperTexture.PAPER,restored.themeDecor.texture)
        assertEquals("b".repeat(32),restored.themeDecor.customBackgroundId)
        assertEquals(60,restored.themeDecor.warmth)
        assertEquals(16,restored.footer.fontSize)
        assertEquals(600,restored.pageTurnSpeedMs)
        assertEquals(current.customThemeBgHex,restored.customThemeBgHex)
    }

    @Test fun identityMatchingRejectsAmbiguousOrDifferentEditions(){
        val a=book(1,"/a.epub"); val b=book(2,"/b.epub")
        val moved=book(100,"/other/a.epub")
        assertEquals(1L,ReaderOptionsBackup.BookResolver(listOf(a,b)).resolve(ReaderOptionsBackup.identity(a)))
        assertEquals(100L,ReaderOptionsBackup.BookResolver(listOf(moved)).resolve(ReaderOptionsBackup.identity(a)))
        assertNull(ReaderOptionsBackup.BookResolver(listOf(a,b)).resolve(ReaderOptionsBackup.identity(moved)))
        assertNull(ReaderOptionsBackup.BookResolver(listOf(book(3,"/a.epub",size=5000))).resolve(ReaderOptionsBackup.identity(a)))
        assertNull(ReaderOptionsBackup.BookResolver(listOf(moved)).resolve(ReaderOptionsBackup.identity(a.copy(author="Other"))))
    }

    @Test fun duplicateProfileEntriesNeverChooseWinnerAndUnknownVersionIsIgnored(){
        val a=book(1,"/a.epub");val b=book(2,"/b.epub",title="Other")
        fun entry(x:BookEntity,enabled:Boolean)=JSONObject().put("book",ReaderOptionsBackup.identity(x))
            .put("enabled",enabled).put("typography",JSONObject().put("fontSize",21))
        val list=JSONArray().put(entry(a,true)).put(entry(a,false)).put(entry(b,false))
        val raw=JSONObject().put("version",1).put("profiles",list)
        val plan=ReaderOptionsBackup.plan(raw,listOf(a,b))!!
        assertEquals(2,plan.skipped)
        assertEquals(1,plan.profiles.size)
        assertEquals(2L,plan.profiles.single().id)
        assertFalse(plan.profiles.single().enabled)
        assertNull(ReaderOptionsBackup.plan(raw.put("version",999),listOf(a,b)))
    }

    @Test fun absentSectionsPreserveCurrentDisplayOptions(){
        val current=ReaderSettings(themeMode=ReaderThemeMode.AMOLED_BLACK,
            footer=ReaderFooterSettings(clock=true,battery=true),focus=ReaderFocusOptions(firstWord=true),
            customCss="p{}")
        assertEquals(current,ReaderOptionsBackup.decodeGlobal(JSONObject(),current,emptySet()))
        val partial=ReaderOptionsBackup.decodeGlobal(JSONObject("""{"footer":{"battery":false}}"""),current,emptySet())
        assertTrue(partial.footer.clock)
        assertFalse(partial.footer.battery)
        assertEquals(current.focus,partial.focus)
    }

    @Test fun partialBackupPreservesUnspecifiedFooterPlacementSlots() {
        val current = ReaderSettings(
            footer = ReaderFooterSettings(
                title = true,
                chapterPages = true,
                clock = true,
                titleSlot = ReaderFooterSlot.CENTER,
                chapterPagesSlot = ReaderFooterSlot.RIGHT,
                clockSlot = ReaderFooterSlot.RIGHT
            )
        )
        val roundTrip = ReaderOptionsBackup.decodeGlobal(
            ReaderOptionsBackup.encodeGlobal(current),
            ReaderSettings(),
            emptySet()
        )
        assertEquals(ReaderFooterSlot.CENTER, roundTrip.footer.titleSlot)
        assertEquals(ReaderFooterSlot.RIGHT, roundTrip.footer.chapterPagesSlot)
        assertEquals(ReaderFooterSlot.RIGHT, roundTrip.footer.clockSlot)

        // Legacy backup with no slot keys keeps current placement choices intact.
        val legacyPartial = ReaderOptionsBackup.decodeGlobal(
            JSONObject("""{"footer":{"battery":true}}"""),
            current,
            emptySet()
        )
        assertTrue(legacyPartial.footer.battery)
        assertEquals(ReaderFooterSlot.CENTER, legacyPartial.footer.titleSlot)
        assertEquals(ReaderFooterSlot.RIGHT, legacyPartial.footer.chapterPagesSlot)
        assertEquals(ReaderFooterSlot.RIGHT, legacyPartial.footer.clockSlot)

        // Updating one slot does not reset any sibling slot.
        val singleSlot = ReaderOptionsBackup.decodeGlobal(
            JSONObject("""{"footer":{"titleSlot":"LEFT"}}"""),
            current,
            emptySet()
        )
        assertEquals(ReaderFooterSlot.LEFT, singleSlot.footer.titleSlot)
        assertEquals(ReaderFooterSlot.RIGHT, singleSlot.footer.chapterPagesSlot)
        assertEquals(ReaderFooterSlot.RIGHT, singleSlot.footer.clockSlot)
    }
}
