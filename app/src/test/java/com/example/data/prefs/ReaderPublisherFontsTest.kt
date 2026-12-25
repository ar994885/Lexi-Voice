package com.example.data.prefs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.BookEntity
import com.example.ui.components.buildFontFaceInjectionScript
import com.example.ui.components.buildThemeInjectionScript
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderPublisherFontsTest {
    private val custom=ReaderRoleFont(ReaderFontFamily.CUSTOM,"My font")
    private val mappings=ReaderPublisherFonts().withMapping("Book Serif",custom)
        .withMapping("Heading",ReaderRoleFont(ReaderFontFamily.SANS_SERIF))
    @Test fun mappingCodecAndSafeGeneratedFontFaces(){
        assertEquals(mappings,ReaderPublisherFonts.decode(mappings.encode()))
        assertEquals(custom,mappings.chosen("book serif"))
        assertEquals(ReaderRoleFont(),mappings.withMapping("BOOK SERIF",ReaderRoleFont()).chosen("Book Serif"))
        assertEquals(ReaderRoleFont(),mappings.withoutDeleted("My font").chosen("Book Serif"))
        assertEquals(ReaderRoleFont(),mappings.resolve(emptySet()).chosen("Book Serif"))
        assertEquals(mappings,mappings.withMapping("evil{};",custom))
        val settings=ReaderSettings(publisherFonts=mappings)
        val fontScript=buildFontFaceInjectionScript("",settings.typography.roleFonts,mappings)
        assertTrue(fontScript.contains("LexiPublisherFont0"));assertTrue(fontScript.contains("My+font"))
        val theme=buildThemeInjectionScript(settings,true)
        assertTrue(theme.contains("book serif"));assertTrue(theme.contains("LexiPublisherFont0"))
        assertEquals(ReaderPublisherFonts(),settings.copy(fontFamily=ReaderFontFamily.SERIF).forReaderDocument().publisherFonts)
        assertEquals(ReaderPublisherFonts(),settings.copy(typography=settings.typography.copy(publisherTypography=true)).forReaderDocument().publisherFonts)
        assertTrue(settings.typographyDiffersFrom(ReaderSettings()))
    }
    @Test fun mappingBackupUsesIndependentExactBookIdentity(){
        val book=BookEntity(id=10,fileKey="/book.epub",folderKey="/",isDirectPath=true,title="Book",author="Writer",fileSizeBytes=300)
        val entry=JSONObject().put("book",ReaderOptionsBackup.identity(book)).put("mappings",JSONArray(mappings.encode()))
        val root=JSONObject().put("version",1).put("publisherFonts",JSONArray().put(entry))
        assertEquals(listOf(10L to mappings),ReaderOptionsBackup.publisherFontPlan(root,listOf(book)))
        assertTrue(ReaderOptionsBackup.publisherFontPlan(root,listOf(book.copy(fileKey="/other",fileSizeBytes=999))).isEmpty())
        root.put("publisherFonts",JSONArray().put(entry).put(entry))
        assertTrue(ReaderOptionsBackup.publisherFontPlan(root,listOf(book)).isEmpty())
    }
    @Test fun actualDataStoreMappingStaysWithBookWithoutEnablingTypographyProfile()=runBlocking{
        val context=ApplicationProvider.getApplicationContext<Context>()
        val repo=PreferencesRepository(context)
        val a=900001L;val b=900002L
        try{
            repo.updateReaderSettingsForBook(a){it.copy(publisherFonts=mappings)}
            val set=repo.readerSettingsForBook(a).first()
            assertEquals(mappings,set.publisherFonts);assertFalse(set.bookTypographyEnabled)
            assertEquals(ReaderPublisherFonts(),repo.readerSettingsForBook(b).first().publisherFonts)
            assertEquals(ReaderPublisherFonts(),repo.readerSettings.first().publisherFonts)
            repo.updateReaderSettingsForBook(a){it.copy(bookTypographyEnabled=true)}
            assertTrue(repo.readerSettingsForBook(a).first().bookTypographyEnabled)
            assertEquals(mappings,repo.readerSettingsForBook(a).first().publisherFonts)
            repo.updateReaderSettingsForBook(a){it.copy(bookTypographyEnabled=false)}
            assertEquals(mappings,repo.readerSettingsForBook(a).first().publisherFonts)
        }finally{
            repo.updateReaderSettingsForBook(a){it.copy(bookTypographyEnabled=false,publisherFonts=ReaderPublisherFonts())}
        }
        Unit
    }
}
