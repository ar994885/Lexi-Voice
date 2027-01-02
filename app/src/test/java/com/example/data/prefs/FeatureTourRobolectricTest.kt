package com.example.data.prefs

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.export.EditedEpubDraftViewModel
import com.example.ui.components.FeatureTourSpotlightOverlay
import com.example.ui.components.rememberSpotlightTargetRegistry
import com.example.ui.components.tourTarget
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class FeatureTourRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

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
    fun featureTourState_persistsAcrossRepositoryInstancesWithoutAffectingOnboardingDetection() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo1 = PreferencesRepository(context)

        assertTrue(repo1.getFeatureTourStateOnce().shouldShowOnOpen(FeatureTourId.EXPORT_AUDIO))
        assertFalse(repo1.hasExistingUserPreferenceSignals())

        repo1.markFeatureTourCompleted(FeatureTourId.EXPORT_AUDIO)
        assertFalse(repo1.hasExistingUserPreferenceSignals())

        val repo2 = PreferencesRepository(context)
        val reloaded = repo2.getFeatureTourStateOnce()
        assertFalse(reloaded.shouldShowOnOpen(FeatureTourId.EXPORT_AUDIO))
        assertTrue(reloaded.isCompleted(FeatureTourId.EXPORT_AUDIO, FEATURE_TOUR_SCHEMA_VERSION))
        assertTrue(reloaded.shouldShowOnOpen(FeatureTourId.EXPORT_EPUB))
        assertTrue(reloaded.shouldShowOnOpen(FeatureTourId.EDIT_TERMS))
        assertTrue(reloaded.shouldShowOnOpen(FeatureTourId.PRONUNCIATION_RULES))

        repo2.resetFeatureTour(FeatureTourId.EXPORT_AUDIO)
        assertTrue(repo2.getFeatureTourStateOnce().shouldShowOnOpen(FeatureTourId.EXPORT_AUDIO))

        repo2.markFeatureTourCompleted(FeatureTourId.EDIT_TERMS)
        repo2.markFeatureTourCompleted(FeatureTourId.PRONUNCIATION_RULES)
        repo2.resetAllFeatureTours()
        val afterResetAll = repo2.getFeatureTourStateOnce()
        FeatureTourId.entries.forEach { id ->
            assertTrue(afterResetAll.shouldShowOnOpen(id))
        }
    }

    @Test
    fun spotlightOverlay_passesTouchesToTargetAndShowsFinishOptions() {
        var realButtonClicks = 0
        var continuedCalls = 0
        var startOverCalls = 0
        var skipCalls = 0

        composeTestRule.setContent {
            MaterialTheme {
                val registry = rememberSpotlightTargetRegistry()
                var stepIndex by remember { mutableIntStateOf(0) }
                val step = when (stepIndex) {
                    0 -> TourOverlayStep(
                        phaseId = "STEP_1",
                        targetId = "real_action_btn",
                        title = "Tap real control",
                        body = "Spotlight must let clicks reach the highlighted control.",
                        stepNumber = 1,
                        totalSteps = 2,
                        nextButtonLabel = "Next",
                        canGoBack = false
                    )
                    else -> TourOverlayStep(
                        phaseId = "FINISHED",
                        targetId = null,
                        title = "Walkthrough finished!",
                        body = "Continue or start over.",
                        stepNumber = 2,
                        totalSteps = 2,
                        isFinished = true,
                        nextButtonLabel = null,
                        canGoBack = false
                    )
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.padding(24.dp)) {
                        Button(
                            onClick = { realButtonClicks++ },
                            modifier = Modifier
                                .tourTarget(registry, "real_action_btn")
                                .testTag("real_action_btn")
                        ) {
                            Text("Real Action")
                        }
                    }

                    FeatureTourSpotlightOverlay(
                        tourId = FeatureTourId.EXPORT_AUDIO,
                        visible = true,
                        step = step,
                        registry = registry,
                        onNextStep = { stepIndex = 1 },
                        onBackStep = { stepIndex = 0 },
                        onSkip = { skipCalls++ },
                        onContinueWithSettings = { continuedCalls++ },
                        onStartOver = { startOverCalls++ }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("feature_tour_callout_export_audio").assertIsDisplayed()
        composeTestRule.onNodeWithText("Tap real control").assertIsDisplayed()

        // Clicking the underlying real button works because the spotlight leaves a real hit-target hole.
        composeTestRule.onNodeWithTag("real_action_btn").performClick()
        assertEquals(1, realButtonClicks)

        // Advance to end state ("Walkthrough finished!").
        composeTestRule.onNodeWithTag("feature_tour_next_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Walkthrough finished!").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feature_tour_continue_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feature_tour_start_over_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("feature_tour_continue_button").performClick()
        composeTestRule.onNodeWithTag("feature_tour_start_over_button").performClick()
        assertEquals(1, continuedCalls)
        assertEquals(1, startOverCalls)
        assertEquals(0, skipCalls)
    }

    @Test
    fun editedEpubDraft_resetForTourStartOverResetsUncommittedFieldsWithoutTouchingBookIdentity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vm = EditedEpubDraftViewModel()
        vm.ensureInitialized(
            bookId = 42L,
            fileKey = "content://books/sample.epub",
            bookTitle = "Original Title",
            bookAuthor = "Original Author",
            bookLanguage = "en",
            cacheDir = context.cacheDir
        )
        vm.setStep(4)
        vm.setApplyRules(false)
        vm.updateTitle("Edited Uncommitted Title")
        vm.updateAuthor("Edited Author")
        vm.setCheckMode("skip")
        vm.setDestination("content://docs/out.epub", "out.epub")

        vm.resetDraftForTourStartOver(
            bookTitle = "Original Title",
            bookAuthor = "Original Author",
            bookLanguage = "en"
        )

        val reset = vm.state.value
        assertEquals(42L, reset.initializedForBookId)
        assertEquals("content://books/sample.epub", reset.initializedForFileKey)
        assertEquals(1, reset.step)
        assertTrue(reset.applyRules)
        assertEquals("Original Title", reset.title)
        assertEquals("Original Author", reset.author)
        assertNull(reset.destinationUriString)
    }
}
