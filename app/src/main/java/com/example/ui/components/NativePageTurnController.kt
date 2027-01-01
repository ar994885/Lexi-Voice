package com.example.ui.components

import android.os.SystemClock
import android.view.View
import android.webkit.WebView
import com.example.data.prefs.PageTurnStyle
import org.json.JSONObject
import kotlin.math.abs

/**
 * Single-owner native viewport-snapshot page-turn controller for HORIZONTAL_PAGED chapters.
 *
 * Keeps `paged-engine.js` authoritative for pagination math, targets, layoutRevision,
 * and `LOGICAL_SCROLLER_X` vertical fallback, while owning interactive drag physics,
 * pooled viewport bitmaps, Choreographer frame pacing, and chapter-boundary snapshot holds.
 */
internal class NativePageTurnController(
    private val compositorView: PageTurnCompositorView,
    private val capturer: ViewportSnapshotCapturer = WebViewViewportSnapshotCapturer(),
    private val onTurnTelemetry: (TurnTelemetryRecord) -> Unit = {},
    private val onBoundaryRequested: (TurnDirection) -> Boolean = { false },
    private val onEndOfBookReached: () -> Unit = {},
    private val onCapturePhaseChanged: (Boolean) -> Unit = {}
) {
    val coordinator = PageTurnCoordinator()
    private var activeWebView: WebView? = null
    private var activePaperColor: Int = 0xFFFFFFFF.toInt()
    private var activeDarkPaper: Boolean = false
    private var pendingInteractiveRelease: Pair<Float, Float>? = null // (velocityPxPerMs, density)
    private var currentDragProgress: Float = 0.02f
    private var currentFingerYRatio: Float = 0.56f
    private var boundaryWebViewToken: Long = 0L
    private var expectedBoundaryRequestToken: Long? = null
    private var queryGeneration: Long = 0L
    private var queryInFlight: Boolean = false
    private var nativeTargetStaged: Boolean = false

    val isBusy: Boolean get() = coordinator.phase != TurnPhase.IDLE

    /** True while an async metadata query or active turn transition is in progress. */
    val hasPendingOrActiveTurn: Boolean get() = queryInFlight || isBusy

    /** True while a cross-chapter handoff is waiting on ReaderChapterSurface readiness. */
    val isWaitingForChapterSurface: Boolean get() = coordinator.phase == TurnPhase.WAITING_FOR_CHAPTER_SURFACE

    fun startTurn(
        webView: WebView,
        direction: TurnDirection,
        interactive: Boolean,
        style: PageTurnStyle,
        speedMs: Int,
        paperColor: Int,
        isDarkPaper: Boolean,
        fingerYRatio: Float,
        expectedDocumentToken: Long,
        presentedChapterToken: Long,
        isStillValid: () -> Boolean,
        onGestureRejectedOrUnsupported: (() -> Unit)? = null,
        onRejected: ((EffectiveTurnReason) -> Unit)? = null
    ): Boolean {
        if (coordinator.phase != TurnPhase.IDLE || queryInFlight) {
            onRejected?.invoke(EffectiveTurnReason.CONTROLLER_BUSY)
            return false
        }
        if (webView.width <= 0 || webView.height <= 0) {
            onRejected?.invoke(EffectiveTurnReason.NOT_DISPLAYED)
            return false
        }
        val queryJs = "window.LexiPaged && window.LexiPaged.getNativeTurnInfo ? window.LexiPaged.getNativeTurnInfo(${direction.delta}) : null"
        val myQueryGen = ++queryGeneration
        queryInFlight = true
        currentDragProgress = 0.02f
        currentFingerYRatio = fingerYRatio.coerceIn(0.05f, 0.95f)
        pendingInteractiveRelease = null
        nativeTargetStaged = false
        // Synchronously reserve nothing until target metadata confirms horizontal paged mode.
        runCatching {
            webView.evaluateJavascript(queryJs) { rawJson ->
                if (myQueryGen != queryGeneration) return@evaluateJavascript
                queryInFlight = false
                if (!isStillValid()) {
                    onRejected?.invoke(EffectiveTurnReason.NOT_DISPLAYED)
                    return@evaluateJavascript
                }
                if (coordinator.phase != TurnPhase.IDLE) {
                    onRejected?.invoke(EffectiveTurnReason.CONTROLLER_BUSY)
                    return@evaluateJavascript
                }
                val parsed = parseTurnInfo(rawJson) ?: run {
                    onGestureRejectedOrUnsupported?.invoke()
                    onRejected?.invoke(EffectiveTurnReason.JS_QUERY_FAILED)
                    return@evaluateJavascript
                }
                val docToken = parsed.documentToken.toLongOrNull() ?: expectedDocumentToken
                if (expectedDocumentToken != 0L && docToken != 0L && docToken != expectedDocumentToken) {
                    onGestureRejectedOrUnsupported?.invoke()
                    onRejected?.invoke(EffectiveTurnReason.TOKEN_MISMATCH)
                    return@evaluateJavascript
                }
                val identity = coordinator.nextTurnIdentity(
                    documentToken = docToken,
                    presentedChapterToken = presentedChapterToken,
                    layoutRevision = parsed.layoutRevision,
                    activeViewId = System.identityHashCode(webView)
                )
                if (parsed.isVertical) {
                    val rec = coordinator.recordUnsupported(
                        identity = identity,
                        selectedStyle = style,
                        direction = direction,
                        targetKind = TurnTargetKind.SAME_CHAPTER,
                        fromPage = parsed.page,
                        toPage = parsed.page,
                        reason = EffectiveTurnReason.LOGICAL_SCROLLER_VERTICAL,
                        backend = TurnBackend.LOGICAL_SCROLLER_X
                    )
                    onTurnTelemetry(rec)
                    onGestureRejectedOrUnsupported?.invoke()
                    return@evaluateJavascript
                }
                if (!parsed.allowed) {
                    if (direction == TurnDirection.NEXT && !parsed.hasNext) {
                        onEndOfBookReached()
                    }
                    onGestureRejectedOrUnsupported?.invoke()
                    onRejected?.invoke(EffectiveTurnReason.TURN_NOT_ALLOWED)
                    return@evaluateJavascript
                }

                val targetKind = when (parsed.targetKind) {
                    "next-chapter" -> TurnTargetKind.NEXT_CHAPTER
                    "prev-chapter" -> TurnTargetKind.PREV_CHAPTER
                    else -> TurnTargetKind.SAME_CHAPTER
                }
                val now = SystemClock.uptimeMillis()
                val req = ActiveTurnRequest(
                    identity = identity,
                    selectedStyle = style,
                    direction = direction,
                    targetKind = targetKind,
                    fromPage = parsed.page,
                    toPage = parsed.targetPageIndex,
                    interactive = interactive && targetKind == TurnTargetKind.SAME_CHAPTER,
                    isRtl = parsed.isRtl,
                    viewportWidthPx = webView.width,
                    viewportHeightPx = webView.height,
                    density = webView.resources.displayMetrics.density.coerceAtLeast(1f),
                    fingerYRatio = fingerYRatio.coerceIn(0.05f, 0.95f),
                    speedMs = speedMs,
                    startedAtMs = now
                )
                if (!coordinator.beginTurn(req)) {
                    onRejected?.invoke(EffectiveTurnReason.CONTROLLER_BUSY)
                    return@evaluateJavascript
                }

                activeWebView = webView
                activePaperColor = paperColor
                activeDarkPaper = isDarkPaper
                currentDragProgress = if (interactive) currentDragProgress.coerceIn(0.01f, 0.99f) else 0.02f
                currentFingerYRatio = currentFingerYRatio.coerceIn(0.05f, 0.95f)
                pendingInteractiveRelease = null
                nativeTargetStaged = false

                // Instant (NONE): zero capture, zero animation, single verified commit or boundary request
                if (style == PageTurnStyle.NONE) {
                    if (targetKind == TurnTargetKind.SAME_CHAPTER) {
                        val events = coordinator.completeInstantTurn(identity, SystemClock.uptimeMillis())
                        dispatchEvents(events, webView)
                    } else {
                        val accepted = onBoundaryRequested(direction)
                        val events = if (accepted) {
                            coordinator.completeInstantTurn(identity, SystemClock.uptimeMillis())
                        } else {
                            coordinator.onChapterSurfaceFailed(identity, SystemClock.uptimeMillis(), EffectiveTurnReason.NO_NEIGHBOR_CHAPTER)
                        }
                        dispatchEvents(events, webView)
                    }
                    return@evaluateJavascript
                }

                // Capture outgoing viewport directly from the active WebView (excludes Compose chrome).
                onCapturePhaseChanged(true)
                val outCapture = try {
                    capturer.capture(webView, paperColor, SnapshotSlot.OUTGOING)
                } finally {
                    onCapturePhaseChanged(false)
                }
                if (outCapture is SnapshotCaptureResult.Failure) {
                    val events = coordinator.onOutgoingCaptured(
                        identity,
                        SystemClock.uptimeMillis(),
                        success = false,
                        failureReason = outCapture.reason
                    )
                    dispatchEvents(events, webView)
                    return@evaluateJavascript
                }
                val outBitmap = (outCapture as SnapshotCaptureResult.Success).bitmap
                compositorView.showHeldOutgoing(outBitmap, paperColor, isDarkPaper)
                coordinator.onOutgoingCaptured(identity, SystemClock.uptimeMillis(), success = true)

                if (targetKind != TurnTargetKind.SAME_CHAPTER) {
                    // Hold outgoing snapshot while ReaderChapterSurface prepares the real candidate
                    // behind it with full VisualStateCallback + layout stability fencing.
                    boundaryWebViewToken = presentedChapterToken
                    expectedBoundaryRequestToken = null
                    val accepted = onBoundaryRequested(direction)
                    if (!accepted) {
                        val events = coordinator.onChapterSurfaceFailed(
                            identity,
                            SystemClock.uptimeMillis(),
                            EffectiveTurnReason.NO_NEIGHBOR_CHAPTER
                        )
                        dispatchEvents(events, webView)
                    }
                    return@evaluateJavascript
                }

                // Same-chapter: stage destination underneath held outgoing snapshot without committing.
                stageAndCaptureIncoming(webView, identity, req, outBitmap, paperColor, isDarkPaper, isStillValid)
            }
        }.onFailure {
            if (myQueryGen == queryGeneration) {
                queryInFlight = false
                onRejected?.invoke(EffectiveTurnReason.JS_QUERY_FAILED)
            }
        }
        return true
    }

    /** Records the request token assigned by ReaderChapterSurface.beginLoad for a pending boundary turn. */
    fun onBoundaryLoadStarted(requestToken: Long) {
        if (coordinator.phase == TurnPhase.WAITING_FOR_CHAPTER_SURFACE && requestToken != 0L) {
            expectedBoundaryRequestToken = requestToken
        }
    }

    private fun stageAndCaptureIncoming(
        webView: WebView,
        identity: TurnIdentity,
        req: ActiveTurnRequest,
        outBitmap: android.graphics.Bitmap,
        paperColor: Int,
        isDarkPaper: Boolean,
        isStillValid: () -> Boolean
    ) {
        nativeTargetStaged = true
        val stageJs = "window.LexiPaged && window.LexiPaged.stageNativeTarget ? window.LexiPaged.stageNativeTarget(${req.toPage}) : false;"
        runCatching {
            webView.evaluateJavascript(stageJs) { stageResult ->
                if (!coordinator.isCurrent(identity)) return@evaluateJavascript
                if (!isStillValid()) {
                    interrupt(EffectiveTurnReason.NOT_DISPLAYED)
                    return@evaluateJavascript
                }
                if (stageResult != "true") {
                    val events = coordinator.onIncomingCaptured(
                        identity,
                        SystemClock.uptimeMillis(),
                        success = false,
                        failureReason = EffectiveTurnReason.TARGET_NOT_READY
                    )
                    dispatchEvents(events, webView)
                    return@evaluateJavascript
                }
                webView.postVisualStateCallback(identity.turnSequence, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (requestId != identity.turnSequence || !coordinator.isCurrent(identity)) {
                            return
                        }
                        if (!isStillValid()) {
                            interrupt(EffectiveTurnReason.NOT_DISPLAYED)
                            return
                        }
                        webView.postOnAnimation {
                            if (!coordinator.isCurrent(identity)) return@postOnAnimation
                            if (!isStillValid()) {
                                interrupt(EffectiveTurnReason.NOT_DISPLAYED)
                                return@postOnAnimation
                            }
                            coordinator.onDestinationReady(identity, SystemClock.uptimeMillis())
                            onCapturePhaseChanged(true)
                            val inCapture = try {
                                capturer.capture(webView, paperColor, SnapshotSlot.INCOMING)
                            } finally {
                                onCapturePhaseChanged(false)
                            }
                            if (inCapture is SnapshotCaptureResult.Failure) {
                                val events = coordinator.onIncomingCaptured(
                                    identity,
                                    SystemClock.uptimeMillis(),
                                    success = false,
                                    failureReason = inCapture.reason
                                )
                                dispatchEvents(events, webView)
                                return@postOnAnimation
                            }
                            val inBitmap = (inCapture as SnapshotCaptureResult.Success).bitmap
                            coordinator.onIncomingCaptured(identity, SystemClock.uptimeMillis(), success = true)
                            compositorView.beginFrame(
                                outgoing = outBitmap,
                                incoming = inBitmap,
                                turnStyle = req.selectedStyle,
                                turnDirection = req.direction,
                                initialProgress = currentDragProgress,
                                fingerY = currentFingerYRatio,
                                paperBg = paperColor,
                                darkPaper = isDarkPaper
                            )
                            val pendingRelease = pendingInteractiveRelease
                            pendingInteractiveRelease = null
                            when {
                                !req.interactive -> settle(commit = true, identity = identity)
                                pendingRelease != null -> {
                                    val (vx, density) = pendingRelease
                                    val commit = shouldCommitNativeTurn(currentDragProgress, vx, req.direction, req.isRtl, density)
                                    settle(commit = commit, identity = identity)
                                }
                            }
                        }
                    }
                })
            }
        }.onFailure {
            if (coordinator.isCurrent(identity)) {
                val events = coordinator.onIncomingCaptured(
                    identity,
                    SystemClock.uptimeMillis(),
                    success = false,
                    failureReason = EffectiveTurnReason.TARGET_NOT_READY
                )
                dispatchEvents(events, webView)
            }
        }
    }

    /** Called by ReaderChapterSurface ONLY after the new chapter passes VisualStateCallback + stability. */
    fun onChapterSurfacePresented(incomingWebView: WebView, newToken: Long) {
        val turn = coordinator.activeTurn ?: run {
            compositorView.clearAndHide()
            return
        }
        if (coordinator.phase != TurnPhase.WAITING_FOR_CHAPTER_SURFACE) {
            compositorView.clearAndHide()
            return
        }
        val expected = expectedBoundaryRequestToken
        if (newToken == 0L || newToken == boundaryWebViewToken || (expected != null && newToken != expected)) {
            return
        }
        val identity = turn.identity
        if (!coordinator.onChapterSurfaceReady(identity, SystemClock.uptimeMillis())) {
            compositorView.clearAndHide()
            return
        }
        expectedBoundaryRequestToken = null
        boundaryWebViewToken = newToken
        activeWebView = incomingWebView
        val outBitmap = capturer.getCached(SnapshotSlot.OUTGOING)
        if (outBitmap == null) {
            val events = coordinator.onIncomingCaptured(
                identity,
                SystemClock.uptimeMillis(),
                success = false,
                failureReason = EffectiveTurnReason.CAPTURE_FAILED
            )
            dispatchEvents(events, incomingWebView)
            return
        }
        onCapturePhaseChanged(true)
        val inCapture = try {
            capturer.capture(incomingWebView, activePaperColor, SnapshotSlot.INCOMING)
        } finally {
            onCapturePhaseChanged(false)
        }
        if (inCapture is SnapshotCaptureResult.Failure) {
            val events = coordinator.onIncomingCaptured(
                identity,
                SystemClock.uptimeMillis(),
                success = false,
                failureReason = inCapture.reason
            )
            dispatchEvents(events, incomingWebView)
            return
        }
        val inBitmap = (inCapture as SnapshotCaptureResult.Success).bitmap
        coordinator.onIncomingCaptured(identity, SystemClock.uptimeMillis(), success = true)
        compositorView.beginFrame(
            outgoing = outBitmap,
            incoming = inBitmap,
            turnStyle = turn.selectedStyle,
            turnDirection = turn.direction,
            initialProgress = 0.02f,
            fingerY = turn.fingerYRatio,
            paperBg = activePaperColor,
            darkPaper = activeDarkPaper
        )
        settle(commit = true, identity = identity)
    }

    /** Called when ReaderChapterSurface times out or terminates before ready. */
    fun onChapterSurfaceFailed(reason: EffectiveTurnReason, failedRequestToken: Long = 0L) {
        val turn = coordinator.activeTurn ?: run {
            compositorView.clearAndHide()
            return
        }
        val expected = expectedBoundaryRequestToken
        if (expected != null && failedRequestToken != 0L && failedRequestToken != expected) {
            return
        }
        expectedBoundaryRequestToken = null
        val events = coordinator.onChapterSurfaceFailed(turn.identity, SystemClock.uptimeMillis(), reason)
        dispatchEvents(events, activeWebView)
    }

    fun updateInteractiveDrag(rawDx: Float, rawY: Float, viewWidth: Int, viewHeight: Int) {
        val w = viewWidth.coerceAtLeast(1).toFloat()
        val h = viewHeight.coerceAtLeast(1).toFloat()
        val progress = (abs(rawDx) / (w * 0.78f)).coerceIn(0.01f, 0.99f)
        val fingerY = (rawY / h).coerceIn(0.05f, 0.95f)
        currentDragProgress = progress
        currentFingerYRatio = fingerY
        val turn = coordinator.activeTurn ?: return
        if (coordinator.phase == TurnPhase.INTERACTIVE) {
            coordinator.updateInteractiveProgress(turn.identity, progress, fingerY)
            compositorView.updateFrame(progress, fingerY)
        }
    }

    fun finishInteractiveDrag(velocityPxPerMs: Float, density: Float) {
        val turn = coordinator.activeTurn ?: return
        if (coordinator.phase == TurnPhase.PREPARING) {
            pendingInteractiveRelease = velocityPxPerMs to density
            return
        }
        if (coordinator.phase != TurnPhase.INTERACTIVE) return
        val commit = shouldCommitNativeTurn(currentDragProgress, velocityPxPerMs, turn.direction, turn.isRtl, density)
        settle(commit = commit, identity = turn.identity)
    }

    fun cancelInteractiveDrag() {
        val turn = coordinator.activeTurn ?: return
        if (coordinator.phase == TurnPhase.INTERACTIVE) {
            settle(commit = false, identity = turn.identity)
        } else if (coordinator.phase == TurnPhase.PREPARING) {
            interrupt(EffectiveTurnReason.GESTURE_CANCELLED)
        }
    }

    private fun settle(commit: Boolean, identity: TurnIdentity) {
        val turn = coordinator.activeTurn ?: return
        if (!coordinator.beginSettle(identity, commit, SystemClock.uptimeMillis())) return
        val target = if (commit) 1f else 0f
        val targetWebView = activeWebView
        val duration = computeNativeSettleDurationMs(turn.speedMs, currentDragProgress, target)
        compositorView.animateSettle(
            targetProgress = target,
            durationMs = duration,
            onTick = { p -> coordinator.onAnimationFrame(identity, p) },
            onComplete = {
                if (!coordinator.isCurrent(identity)) return@animateSettle
                val events = coordinator.onSettleComplete(identity, SystemClock.uptimeMillis())
                dispatchEvents(events, targetWebView)
            }
        )
    }

    fun interrupt(reason: EffectiveTurnReason) {
        queryGeneration++
        queryInFlight = false
        expectedBoundaryRequestToken = null
        val events = coordinator.interrupt(reason, SystemClock.uptimeMillis())
        if (events.isEmpty()) {
            currentDragProgress = 0.02f
            pendingInteractiveRelease = null
            nativeTargetStaged = false
            return
        }
        dispatchEvents(events, activeWebView)
    }

    fun recycleAndDispose() {
        interrupt(EffectiveTurnReason.DISPOSED)
        compositorView.clearAndHide()
        capturer.recycleAll()
        activeWebView = null
    }

    private fun dispatchEvents(events: List<TurnTransitionEvent>, webView: WebView?) {
        val activeTurnBeforeClear = coordinator.activeTurn
        val telemetryRecords = events.filterIsInstance<TurnTransitionEvent.RecordTelemetry>().map { it.record }
        var sameChapterCommitEvent: TurnTransitionEvent.CommitDestination? = null
        var cleared = false
        for (ev in events) {
            when (ev) {
                is TurnTransitionEvent.CommitDestination -> {
                    if (ev.targetKind == TurnTargetKind.SAME_CHAPTER) {
                        sameChapterCommitEvent = ev
                    }
                    compositorView.clearAndHide()
                    cleared = true
                }
                is TurnTransitionEvent.RestoreOrigin -> {
                    if (activeTurnBeforeClear == null && webView != null && nativeTargetStaged) {
                        val isSameChapterRestore = coordinator.lastTelemetry?.targetKind == TurnTargetKind.SAME_CHAPTER
                        if (isSameChapterRestore) {
                            runCatching {
                                webView.evaluateJavascript(
                                    "window.LexiPaged && window.LexiPaged.cancelNativeTarget(${ev.fromPage});",
                                    null
                                )
                            }
                        }
                    }
                    compositorView.clearAndHide()
                    cleared = true
                }
                is TurnTransitionEvent.RecordTelemetry -> Unit
            }
        }
        if (cleared) {
            activeWebView = null
            pendingInteractiveRelease = null
            currentDragProgress = 0.02f
            nativeTargetStaged = false
            expectedBoundaryRequestToken = null
        }
        val commitEv = sameChapterCommitEvent
        if (commitEv != null) {
            val emitVerified: (Boolean) -> Unit = { ok ->
                telemetryRecords.forEach { rec ->
                    if (ok) {
                        onTurnTelemetry(rec)
                    } else {
                        onTurnTelemetry(
                            rec.copy(
                                effectiveStyle = null,
                                outcome = TurnOutcome.ERROR,
                                reason = if (webView == null) EffectiveTurnReason.DISPOSED else EffectiveTurnReason.TARGET_NOT_READY,
                                toPage = rec.fromPage
                            )
                        )
                    }
                }
            }
            if (webView == null) {
                emitVerified(false)
            } else {
                val commitJs = "window.LexiPaged && window.LexiPaged.commitNativeTarget ? window.LexiPaged.commitNativeTarget(${commitEv.toPage}, ${commitEv.identity.layoutRevision}) : false;"
                runCatching {
                    webView.evaluateJavascript(commitJs) { result ->
                        emitVerified(result == "true")
                    }
                }.onFailure {
                    emitVerified(false)
                }
            }
        } else {
            telemetryRecords.forEach(onTurnTelemetry)
        }
    }

    private data class ParsedTurnInfo(
        val allowed: Boolean,
        val targetKind: String,
        val targetPageIndex: Int,
        val page: Int,
        val total: Int,
        val layoutRevision: Int,
        val isRtl: Boolean,
        val isVertical: Boolean,
        val hasPrev: Boolean,
        val hasNext: Boolean,
        val documentToken: String
    )

    private fun parseTurnInfo(rawEvaluateResult: String?): ParsedTurnInfo? {
        if (rawEvaluateResult.isNullOrBlank() || rawEvaluateResult == "null") return null
        return runCatching {
            // evaluateJavascript double-encodes returned JSON strings.
            val unwrapped = JSONObject("{\"v\":$rawEvaluateResult}").getString("v")
            val obj = JSONObject(unwrapped)
            ParsedTurnInfo(
                allowed = obj.optBoolean("allowed", false),
                targetKind = obj.optString("targetKind", "same-chapter"),
                targetPageIndex = obj.optInt("targetPageIndex", 0),
                page = obj.optInt("page", 0),
                total = obj.optInt("total", 1),
                layoutRevision = obj.optInt("layoutRevision", 0),
                isRtl = obj.optBoolean("isRtl", false),
                isVertical = obj.optBoolean("isVertical", false),
                hasPrev = obj.optBoolean("hasPrev", false),
                hasNext = obj.optBoolean("hasNext", false),
                documentToken = obj.optString("documentToken", "")
            )
        }.getOrNull()
    }
}
