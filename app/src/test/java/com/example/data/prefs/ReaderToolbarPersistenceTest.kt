package com.example.data.prefs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.Routes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderToolbarPersistenceTest {
    @Test fun toolbarStateIsSeparateFromRenderSettingsAndRestoredOnlyWhenPresent()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val repository=PreferencesRepository(context)
        val original=repository.readerToolbarSettings.first()
        val appearance=repository.readerSettings.first()
        try{
            val custom=ReaderToolbarSettings(emptyList(),listOf(ReaderToolbarAction.NOTES,ReaderToolbarAction.SEARCH),false)
            repository.saveReaderToolbarSettings(custom)
            assertEquals(custom,repository.readerToolbarSettings.first())
            assertEquals(appearance,repository.readerSettings.first())
            val backup=repository.exportReaderOptions(emptyList())
            repository.saveReaderToolbarSettings(ReaderToolbarSettings())
            repository.restoreReaderOptions(backup,emptyList())
            assertEquals(custom,repository.readerToolbarSettings.first())
            // A backup produced before the toolbar preference existed cannot reset it.
            backup.remove("toolbar")
            repository.saveReaderToolbarSettings(original)
            repository.restoreReaderOptions(backup,emptyList())
            assertEquals(original,repository.readerToolbarSettings.first())
        }finally{
            repository.saveReaderToolbarSettings(original)
        }
        Unit
    }

    @Test fun normalReaderRouteIsUnchangedAndBookMarksHasExplicitArgument(){
        assertEquals("reader/17",Routes.readerRoute(17))
        assertEquals("reader/17?marks=true",Routes.readerRoute(17,marks=true))
        assertEquals("reader/17?tour=edit_terms",Routes.readerRoute(17,tour="edit_terms"))
        assertTrue(Routes.READER.startsWith("reader/{bookId}?"))
        assertTrue(Routes.READER.contains("marks={marks}"))
        assertTrue(Routes.READER.contains("tour={tour}"))
    }
}
