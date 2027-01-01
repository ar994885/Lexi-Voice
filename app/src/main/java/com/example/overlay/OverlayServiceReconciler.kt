package com.example.overlay

/**
 * A requested bubble and a dispatched system service are different states. The in-app
 * bubble can be requested before Android grants overlay permission, and the requested
 * state (including a user's collapse) must survive a Settings round trip.
 */
internal class OverlayServiceReconciler {
    internal enum class Command { SHOW, HIDE }

    private var showDispatched = false

    /**
     * Only dispatch a transition. A failed service start leaves the request pending so the
     * next foreground/permission refresh can retry it, without restarting playback.
     */
    @Synchronized
    fun reconcile(
        masterEnabled: Boolean,
        visibilityRequested: Boolean,
        permissionGranted: Boolean,
        dispatch: (Command) -> Boolean
    ) {
        val shouldRun = masterEnabled && visibilityRequested && permissionGranted
        if (shouldRun == showDispatched) return
        val command = if (shouldRun) Command.SHOW else Command.HIDE
        if (dispatch(command)) showDispatched = shouldRun
    }

    /** The service may stop itself on permission revocation or notification dismissal. */
    @Synchronized
    fun onServiceDestroyed() {
        showDispatched = false
    }
}
