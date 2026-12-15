package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Catch accidentally shipping a flavor with the wrong storage sandbox or feature flags. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class EditionDataContractTest {
    @Test
    fun editionKeepsItsApplicationIdAndStorageDiscoveryPolicy() {
        assertEquals(
            if (BuildConfig.FLAVOR == "pro") "app.lexivoice.reader.pro" else "app.lexivoice.reader",
            BuildConfig.APPLICATION_ID
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(BuildConfig.FLAVOR == "pro", context.resources.getBoolean(R.bool.feature_all_files_scan))
    }

    @Test
    fun fossDisablesTheInAppUpdaterAndDownloadedEpubCheck() {
        val shouldOffer = BuildConfig.FLAVOR != "foss"
        assertEquals(shouldOffer, BuildConfig.IN_APP_UPDATER)
        assertEquals(shouldOffer, BuildConfig.EPUBCHECK)
    }
}
