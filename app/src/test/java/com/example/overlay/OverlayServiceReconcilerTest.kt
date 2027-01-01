package com.example.overlay

import com.example.overlay.OverlayServiceReconciler.Command.HIDE
import com.example.overlay.OverlayServiceReconciler.Command.SHOW
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayServiceReconcilerTest {
    private val reconciler = OverlayServiceReconciler()
    private val commands = mutableListOf<OverlayServiceReconciler.Command>()

    private fun refresh(master: Boolean = true, requested: Boolean = true, granted: Boolean) {
        reconciler.reconcile(master, requested, granted) {
            commands += it
            true
        }
    }

    @Test
    fun requestBeforePermissionGrantStartsServiceExactlyOnceOnReturn() {
        // Playback began and requested the in-app bubble, but Android denied system drawing.
        refresh(granted = false)
        refresh(granted = false)
        assertEquals(emptyList<OverlayServiceReconciler.Command>(), commands)
        // No new play event or user-toggle is necessary; ON_START and ON_RESUME can both run.
        refresh(granted = true)
        refresh(granted = true)
        assertEquals(listOf(SHOW), commands)
    }

    @Test
    fun grantDoesNotUndoExplicitDismissalOrMasterDisable() {
        refresh(requested = false, granted = false)
        refresh(requested = false, granted = true)
        refresh(master = false, granted = true)
        assertEquals(emptyList<OverlayServiceReconciler.Command>(), commands)
    }

    @Test
    fun permissionRevocationStopsServiceAndRegrantReconciles() {
        refresh(granted = true)
        refresh(granted = false)
        refresh(granted = false)
        refresh(granted = true)
        assertEquals(listOf(SHOW, HIDE, SHOW), commands)
    }

    @Test
    fun masterDisableRemainsOffAcrossRefreshes() {
        refresh(granted = true)
        refresh(master = false, granted = true)
        refresh(master = false, granted = true)
        assertEquals(listOf(SHOW, HIDE), commands)
    }

    @Test
    fun failedShowRetriedOnResumeButSuccessfulShowNotDuplicated() {
        reconciler.reconcile(true, true, true) {
            commands += it
            false
        }
        refresh(granted = true)
        refresh(granted = true)
        assertEquals(listOf(SHOW, SHOW), commands)
    }

    @Test
    fun destroyedServiceCanBeReconciledWithoutRestartingPlayback() {
        refresh(granted = true)
        reconciler.onServiceDestroyed()
        refresh(granted = true)
        refresh(granted = true)
        assertEquals(listOf(SHOW, SHOW), commands)
    }

    @Test
    fun explicitNotificationStopDoesNotRestartOnLaterResumes() {
        refresh(granted = true)
        reconciler.onServiceDestroyed()
        refresh(requested = false, granted = true)
        refresh(requested = false, granted = true)
        assertEquals(listOf(SHOW), commands)
    }
}
