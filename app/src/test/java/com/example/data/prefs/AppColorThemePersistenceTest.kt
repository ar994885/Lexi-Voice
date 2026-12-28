package com.example.data.prefs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppColorThemePersistenceTest {
    @Test fun appearanceAndPalettePersistSeparatelyWithoutChangingReaderSettings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = PreferencesRepository(context)
        val originalPalette = repository.appColorTheme.first()
        val originalMode = repository.appThemeMode.first()
        val readerSettings = repository.readerSettings.first()
        val toolbar = repository.readerToolbarSettings.first()
        val density = repository.appUiDensity.first()
        val overlay = repository.floatingOverlaySettings.first()
        try {
            repository.setAppThemeMode(AppThemeMode.DARK)
            repository.setAppColorTheme(AppColorTheme.MATERIAL_YOU)
            val reopened = PreferencesRepository(context)
            assertEquals(AppThemeMode.DARK, reopened.appThemeMode.first())
            assertEquals(AppColorTheme.MATERIAL_YOU, reopened.appColorTheme.first())

            repository.setAppColorTheme(AppColorTheme.CLASSIC_ORANGE)
            assertEquals(AppThemeMode.DARK, reopened.appThemeMode.first())
            repository.setAppThemeMode(AppThemeMode.LIGHT)
            assertEquals(AppColorTheme.CLASSIC_ORANGE, reopened.appColorTheme.first())
            assertEquals(readerSettings, reopened.readerSettings.first())
            assertEquals(toolbar, reopened.readerToolbarSettings.first())
            assertEquals(density, reopened.appUiDensity.first())
            assertEquals(overlay, reopened.floatingOverlaySettings.first())
        } finally {
            repository.setAppColorTheme(originalPalette)
            repository.setAppThemeMode(originalMode)
        }
        Unit
    }
}
