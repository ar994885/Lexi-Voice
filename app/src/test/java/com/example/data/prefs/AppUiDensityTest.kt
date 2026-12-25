package com.example.data.prefs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.example.ui.theme.shortcutsNeedScroll
import com.example.ui.theme.shortcutSlotWidth
import com.example.ui.theme.bottomToolbarPadding
import com.example.ui.theme.bottomMiddleCapacity
import com.example.ui.theme.topShortcutCapacity

@RunWith(RobolectricTestRunner::class)
class AppUiDensityTest {
    @Test fun compactIsDefaultAndStoredValuesAreStable() {
        assertEquals(AppUiDensity.COMPACT, AppUiDensity.fromStored(null))
        assertEquals(AppUiDensity.COMPACT, AppUiDensity.fromStored("future"))
        AppUiDensity.entries.forEach { assertEquals(it, AppUiDensity.fromStored(it.name)) }
    }

    @Test fun densityIsIndependentFromBookAndToolbarSettings() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val repository=PreferencesRepository(context)
        val original=repository.appUiDensity.first()
        val reader=repository.readerSettings.first()
        val toolbar=repository.readerToolbarSettings.first()
        val theme=repository.appThemeMode.first()
        val columns=repository.libraryGridColumns.first()
        try {
            repository.setAppUiDensity(AppUiDensity.COMFORTABLE)
            assertEquals(AppUiDensity.COMFORTABLE, PreferencesRepository(context).appUiDensity.first())
            repository.setAppUiDensity(AppUiDensity.COMPACT)
            assertEquals(AppUiDensity.COMPACT, repository.appUiDensity.first())
            assertEquals(reader,repository.readerSettings.first())
            assertEquals(toolbar,repository.readerToolbarSettings.first())
            assertEquals(theme,repository.appThemeMode.first())
            assertEquals(columns,repository.libraryGridColumns.first())
        } finally {
            repository.setAppUiDensity(original)
        }
        Unit
    }

    @Test fun paddingCompressesBeforeAnyScrollAndCapacityMatchesRenderedWidth() {
        val roomy = bottomToolbarPadding(360f, 4, 2, 1f, false)
        assertEquals(8,roomy.outer)
        assertEquals(8,roomy.inner)
        val squeezed = bottomToolbarPadding(360f, 5, 2, 1f, false)
        assertEquals(8,squeezed.outer)
        assertEquals(4,squeezed.inner)
        assertFalse(shortcutsNeedScroll(5,squeezed.contentWidth(360f)-96,1f))
        val crowded = bottomToolbarPadding(360f, 6, 2, 1f, false)
        assertEquals(4,crowded.outer)
        assertEquals(0,crowded.inner)
        assertTrue(shortcutsNeedScroll(6,crowded.contentWidth(360f)-96,1f))
        assertEquals(5,bottomMiddleCapacity(360f,2,1f))
        assertEquals(7,bottomMiddleCapacity(360f,0,1f))
        assertEquals(3,topShortcutCapacity(360f))
        // Wide screens do not scroll just because there are more than six items.
        val wide = bottomToolbarPadding(600f,8,2,1f,true)
        assertFalse(shortcutsNeedScroll(8,wide.contentWidth(600f)-96,1f))
        for (width in listOf(280f, 320f,360f,412f,600f)) {
            for (edges in 0..2) {
                for (scale in listOf(1f,1.3f,2f)) {
                    for (middle in 0..10) {
                        val padding=bottomToolbarPadding(width,middle,edges,scale,false)
                        val scroll=shortcutsNeedScroll(middle,(padding.contentWidth(width)-edges*48).coerceAtLeast(0f),scale)
                        assertEquals(middle > bottomMiddleCapacity(width,edges,scale),scroll)
                    }
                }
            }
        }
    }

    @Test fun horizontalScrollProtectsMinimumHitTargetsAndLargeText() {
        assertEquals(48,shortcutSlotWidth(1f))
        assertFalse(shortcutsNeedScroll(6, 304f, 1f))
        assertTrue(shortcutsNeedScroll(6, 280f, 1f))
        assertFalse(shortcutsNeedScroll(4, 240f, 1f))
        assertFalse(shortcutsNeedScroll(7, 500f, 1f))
        assertTrue(shortcutsNeedScroll(6, 360f, 1.5f))
        assertTrue(shortcutSlotWidth(2f) >= 100)
    }
}
