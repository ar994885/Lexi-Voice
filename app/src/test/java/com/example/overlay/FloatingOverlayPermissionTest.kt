package com.example.overlay

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import com.example.tts.TtsSourceType
import com.example.tts.TtsStateHolder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class FloatingOverlayPermissionTest {
    /** Real controller and permissions, but record service dispatch instead of drawing an overlay. */
    private class RecordingContext(context: Context) : ContextWrapper(context) {
        val startActions = mutableListOf<String?>()
        var stops = 0

        override fun startService(service: Intent): ComponentName? {
            startActions += service.action
            return service.component
        }

        override fun stopService(service: Intent): Boolean {
            stops++
            return true
        }
    }

    @Test
    fun grantDuringPlaybackReconcilesWithoutResettingCursorOrCollapse() = runBlocking {
        val context = RecordingContext(RuntimeEnvironment.getApplication())
        val controller = FloatingOverlayController
        val originalPlayback = TtsStateHolder.state.value
        ShadowSettings.setCanDrawOverlays(false)
        controller.setVisible(context, false)
        controller.onSystemOverlayServiceDestroyed()
        context.startActions.clear()
        context.stops = 0

        try {
            TtsStateHolder.updateState {
                it.copy(
                    isActive = true,
                    isPlaying = true,
                    sourceType = TtsSourceType.BOOK,
                    bookId = 44L,
                    chapterIndex = 7,
                    sentenceIndex = 13
                )
            }
            controller.setMasterEnabled(context, true)
            controller.onPlaybackStarted(context)
            controller.setTemporarilyHidden(true)
            controller.refreshOverlayPermission(context)
            assertTrue(context.startActions.isEmpty())

            val beforeGrant = TtsStateHolder.state.value
            ShadowSettings.setCanDrawOverlays(true)
            controller.refreshOverlayPermission(context)
            // ON_START / ON_RESUME may both reach this entry point.
            controller.refreshOverlayPermission(context)
            assertEquals(listOf(FloatingOverlayService.ACTION_SHOW), context.startActions)
            assertEquals(beforeGrant, TtsStateHolder.state.value)
            val granted = withTimeout(3_000L) {
                controller.state.first { it.overlayPermission && it.isTemporarilyHidden }
            }
            assertTrue(granted.masterEnabled)
            assertTrue(granted.isPlaying)

            // A docked player suppresses the drawn overlay only while the app is foregrounded.
            controller.setPlayerSurface("test_permission", true)
            controller.setAppActive(true)
            withTimeout(3_000L) { controller.state.first { it.playerSurfaceActive && !it.isVisible } }
            controller.setAppActive(false)
            withTimeout(3_000L) { controller.state.first { !it.playerSurfaceActive && it.isVisible } }
            assertEquals(1, context.startActions.size)

            ShadowSettings.setCanDrawOverlays(false)
            controller.refreshOverlayPermission(context)
            controller.refreshOverlayPermission(context)
            assertEquals(1, context.stops)
            val revoked = withTimeout(3_000L) { controller.state.first { !it.overlayPermission } }
            assertFalse(revoked.overlayPermission)
            assertEquals(beforeGrant, TtsStateHolder.state.value)

            ShadowSettings.setCanDrawOverlays(true)
            controller.refreshOverlayPermission(context)
            assertEquals(2, context.startActions.size)
            // Notification stop deliberately clears the visibility request.
            controller.onSystemOverlayDismissedByUser()
            controller.onSystemOverlayServiceDestroyed()
            controller.refreshOverlayPermission(context)
            assertEquals(2, context.startActions.size)
        } finally {
            controller.setPlayerSurface("test_permission", false)
            controller.setAppActive(false)
            controller.setVisible(context, false)
            controller.onSystemOverlayServiceDestroyed()
            ShadowSettings.setCanDrawOverlays(false)
            controller.refreshOverlayPermission(context)
            TtsStateHolder.updateState { originalPlayback }
        }
    }
}
