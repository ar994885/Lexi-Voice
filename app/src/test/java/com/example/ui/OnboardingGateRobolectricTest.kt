package com.example.ui

import android.app.Application
import android.content.Context
import android.os.Environment
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.LexiDatabase
import com.example.data.prefs.AppThemeMode
import com.example.data.prefs.ONBOARDING_SCHEMA_VERSION
import com.example.data.prefs.OnboardingStep
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.shouldRunStartupBackgroundSync
import com.example.data.prefs.shouldShowOnboarding
import com.example.data.repo.AudiobookRepository
import com.example.epub.ChapterIndexMigrator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OnboardingGateRobolectricTest {

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferencesRepository(context).clearAllForTest()
    }

    @After
    fun tearDown() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferencesRepository(context).clearAllForTest()
    }

    @Test
    fun freshInstall_afterChapterIndexMigratorRunsOnEmptyDb_stillShowsOnboarding() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = PreferencesRepository(context)
            val audiobookRepo = AudiobookRepository(
                context = context,
                audiobookDao = db.audiobookDao(),
                folderDao = db.folderDao(),
                preferencesRepository = prefs,
                folderScopeDao = db.folderScopeDao()
            )
            ChapterIndexMigrator(context, db, prefs, audiobookRepo).migrateIfNeeded()

            assertEquals(ChapterIndexMigrator.CURRENT_VERSION, prefs.getChapterIndexVersion())
            assertFalse(
                "Startup ChapterIndexMigrator must not poison existing-user detection on empty DB",
                prefs.hasExistingUserPreferenceSignals()
            )
            val state = prefs.getOnboardingStateOnce()
            assertTrue(
                shouldShowOnboarding(
                    storedCompletedVersion = state.completedVersion,
                    hasExistingUserData = prefs.hasExistingUserPreferenceSignals(),
                    inProgress = state.inProgress
                )
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun freshInstall_withStagedDownloadsEpubFixture_stillShowsOnboardingOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        downloadsDir.mkdirs()
        val seededFile = File(downloadsDir, "LexiVoice_Debug_Seed_Test.epub").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        }
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = PreferencesRepository(context)
            val hasDbData = db.bookDao().getAllBooksOnce().isNotEmpty() ||
                db.audiobookDao().getAllAudiobooksOnce().isNotEmpty() ||
                db.bookmarkDao().getAllBookmarksOnce().isNotEmpty() ||
                db.pronunciationRuleDao().getAllRulesOnce().isNotEmpty() ||
                db.shelfDao().getAllShelvesOnce().isNotEmpty() ||
                db.folderScopeDao().getAllScopesOnce().isNotEmpty()
            val hasExisting = prefs.hasExistingUserPreferenceSignals() || hasDbData
            assertFalse("Staged Downloads fixture alone must not trigger existing-user bypass", hasExisting)

            val state = prefs.getOnboardingStateOnce()
            assertTrue(
                shouldShowOnboarding(
                    storedCompletedVersion = state.completedVersion,
                    hasExistingUserData = hasExisting,
                    inProgress = state.inProgress
                )
            )

            // Completing onboarding once prevents it from reappearing on subsequent launches.
            prefs.completeOnboarding()
            val completed = prefs.getOnboardingStateOnce()
            assertEquals(ONBOARDING_SCHEMA_VERSION, completed.completedVersion)
            assertFalse(completed.inProgress)
            assertFalse(
                shouldShowOnboarding(
                    storedCompletedVersion = completed.completedVersion,
                    hasExistingUserData = false,
                    inProgress = completed.inProgress
                )
            )
        } finally {
            seededFile.delete()
            db.close()
        }
    }

    @Test
    fun existingUserPreferenceSignal_skipsOnboardingForUnstartedInstall() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesRepository(context)
        assertFalse(prefs.hasExistingUserPreferenceSignals())

        prefs.setAppThemeMode(AppThemeMode.DARK)
        assertTrue(prefs.hasExistingUserPreferenceSignals())

        val state = prefs.getOnboardingStateOnce()
        assertFalse(
            shouldShowOnboarding(
                storedCompletedVersion = state.completedVersion,
                hasExistingUserData = prefs.hasExistingUserPreferenceSignals(),
                inProgress = state.inProgress
            )
        )
    }

    @Test
    fun interruptedOnboarding_resumesAtSavedStepEvenAfterPrefsExist_andBlocksBackgroundSync() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesRepository(context)

        prefs.saveOnboardingProgress(OnboardingStep.AUDIO_MEDIA)
        prefs.setAppThemeMode(AppThemeMode.DARK)

        val state = prefs.getOnboardingStateOnce()
        assertTrue(state.inProgress)
        assertEquals(OnboardingStep.AUDIO_MEDIA, state.currentStep)
        assertTrue(
            shouldShowOnboarding(
                storedCompletedVersion = state.completedVersion,
                hasExistingUserData = prefs.hasExistingUserPreferenceSignals(),
                inProgress = state.inProgress
            )
        )
        assertFalse(
            shouldRunStartupBackgroundSync(
                onboarding = state,
                hasExistingUserData = prefs.hasExistingUserPreferenceSignals()
            )
        )
    }
}
