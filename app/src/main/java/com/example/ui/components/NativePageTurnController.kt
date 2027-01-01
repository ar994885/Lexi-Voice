package com.example.ui.components

import android.os.SystemClock
import android.os.Handler
import android.os.Looper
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
    private var handoffInFlight = false
    private var handoffGeneration = 0L
    private var handoffIdentity: TurnIdentity? = null
    private var handoffOrigin = 0
    private var boundaryFallback: EffectiveTurnReason? = null
    private var pendingCaptureFallback: EffectiveTurnReason? = null
    private val handler = Handler(Looper.getMainLooper())

    val isBusy: Boolean get() = coordinator.phase != TurnPhase.IDLE || handoffInFlight || queryInFlight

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
        if (isBusy || queryInFlight) {
            onRejected?.invoke(EffectiveTurnReason.CONTROLLER_BUSY)
            return false
        }
        if (webView.width <= 0 || webView.height <= 0) {
            onRejected?.invoke(EffectiveTurnReason.NOT_DISPLAYED)
            return false
        }
        val queryJs = "window.LexiPaged && window.LexiPaged.getNativeTurnInfo ? window.LexiPaged.getNativeTurnInfo(${direction.delta}, ${style != PageTurnStyle.NONE}) : null"
        val myQueryGen = ++queryGeneration
        queryInFlight = true
        handler.postDelayed({
            if (queryInFlight && myQueryGen == queryGeneration) {
                ++queryGeneration
                queryInFlight = false
                pendingInteractiveRelease = null
                onRejected?.invoke(EffectiveTurnReason.JS_QUERY_FAILED)
            }
        }, 1800L)
        currentDragProgress = 0.02f
        currentFingerYRatio = fingerYRatio.coerceIn(0.05f, 0.95f)
        pendingInteractiveRelease = null
        nativeTargetStaged = false
        boundaryFallback = null
        pendingCaptureFallback = null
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

                if (parsed.captureProof?.let { !it.positioned || it.page != parsed.page ||
                        it.revision != identity.layoutRevision || it.sequence != 0L } == true) {
                    dispatchEvents(coordinator.onOutgoingCaptured(identity, SystemClock.uptimeMillis(),
                        false, EffectiveTurnReason.TARGET_NOT_READY), webView)
                    return@evaluateJavascript
                }
                // Capture outgoing viewport directly from the active WebView (excludes Compose chrome).
                onCapturePhaseChanged(true)
                val outCapture = try {
                    capturer.captureVerified(webView, paperColor, SnapshotSlot.OUTGOING, parsed.captureProof)
                } finally {
                    onCapturePhaseChanged(false)
                }
                if (outCapture is SnapshotCaptureResult.Failure) {
                    // Hold the real source rather than animating known-invalid pixels.
                    if (outCapture.reason == EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH) {
                        if (targetKind == TurnTargetKind.SAME_CHAPTER) {
                            handleCaptureFallback(req, outCapture.reason, webView)
                        } else if (coordinator.onBoundaryWithoutSnapshot(identity)) {
                            boundaryFallback = outCapture.reason
                            boundaryWebViewToken = presentedChapterToken
                            expectedBoundaryRequestToken = null
                            if (!onBoundaryRequested(direction)) {
                                dispatchEvents(coordinator.onChapterSurfaceFailed(identity, SystemClock.uptimeMillis(),
                                    EffectiveTurnReason.NO_NEIGHBOR_CHAPTER), webView)
                            }
                        }
                    } else {
                        dispatchEvents(coordinator.onOutgoingCaptured(identity, SystemClock.uptimeMillis(),
                            success = false, failureReason = outCapture.reason), webView)
                    }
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
            val previous = expectedBoundaryRequestToken
            if (previous != null && previous != requestToken) {
                interrupt(EffectiveTurnReason.STALE_IDENTITY)
            } else expectedBoundaryRequestToken = requestToken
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
        handler.postDelayed({
            if (coordinator.isCurrent(identity) && coordinator.phase == TurnPhase.PREPARING &&
                pendingCaptureFallback == null) interrupt(EffectiveTurnReason.TARGET_NOT_READY)
        }, 2500L)
        val stageJs = "window.LexiPaged && window.LexiPaged.stageNativeTarget ? window.LexiPaged.stageNativeTarget(${req.toPage}, ${identity.layoutRevision}, ${identity.turnSequence}, ${req.fromPage}) : false;"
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
                            readCaptureProof(webView) proof@{ proof ->
                                if (!coordinator.isCurrent(identity)) return@proof
                                if (!isStillValid()) { interrupt(EffectiveTurnReason.NOT_DISPLAYED); return@proof }
                                if (proof == null || !proof.positioned || proof.sequence != identity.turnSequence ||
                                    proof.revision != identity.layoutRevision || proof.page != req.toPage ||
                                    proof.token.toLongOrNull() != identity.documentToken ||
                                    webView.width != outBitmap.width || webView.height != outBitmap.height) {
                                    dispatchEvents(coordinator.onIncomingCaptured(identity, SystemClock.uptimeMillis(),
                                        false, EffectiveTurnReason.TARGET_NOT_READY), webView)
                                    return@proof
                                }
                                coordinator.onDestinationReady(identity, SystemClock.uptimeMillis())
                                onCapturePhaseChanged(true)
                                val inCapture = try {
                                    capturer.captureVerified(webView, paperColor, SnapshotSlot.INCOMING, proof)
                                } finally {
                                    onCapturePhaseChanged(false)
                                }
                                if (inCapture is SnapshotCaptureResult.Failure) {
                                    if (inCapture.reason == EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH) {
                                        handleCaptureFallback(req, inCapture.reason, webView)
                                    } else dispatchEvents(coordinator.onIncomingCaptured(identity, SystemClock.uptimeMillis(),
                                        false, inCapture.reason), webView)
                                    return@proof
                                }
                                val inBitmap = (inCapture as SnapshotCaptureResult.Success).bitmap
                                coordinator.onIncomingCaptured(identity, SystemClock.uptimeMillis(), success = true)
                                compositorView.beginFrame(
                                    outgoing = outBitmap,
                                    incoming = inBitmap,
                                    turnStyle = req.selectedStyle,
                                    turnDirection = visualDirection(req.direction, req.isRtl),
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
        val turn = coordinator.activeTurn ?: return
        if (coordinator.phase != TurnPhase.WAITING_FOR_CHAPTER_SURFACE) return
        val expected = expectedBoundaryRequestToken
        if (expected == null || newToken == 0L || newToken == boundaryWebViewToken || newToken != expected) {
            return
        }
        val identity = turn.identity
        if (!coordinator.onChapterSurfaceReady(identity, SystemClock.uptimeMillis())) return
        expectedBoundaryRequestToken = null
        boundaryWebViewToken = newToken
        activeWebView = incomingWebView
        boundaryFallback?.let { reason ->
            dispatchEvents(coordinator.completeCaptureFallback(identity, SystemClock.uptimeMillis(), reason), incomingWebView)
            return
        }
        val outBitmap = capturer.getCached(SnapshotSlot.OUTGOING)
        if (outBitmap == null || outBitmap.width != incomingWebView.width || outBitmap.height != incomingWebView.height) {
            dispatchEvents(coordinator.completeCaptureFallback(identity, SystemClock.uptimeMillis(),
                EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH), incomingWebView)
            return
        }
        handler.postDelayed({
            if (coordinator.isCurrent(identity) && coordinator.phase == TurnPhase.PREPARING) {
                dispatchEvents(coordinator.completeCaptureFallback(identity, SystemClock.uptimeMillis(),
                    EffectiveTurnReason.TARGET_NOT_READY), incomingWebView)
            }
        }, 2500L)
        readCaptureProof(incomingWebView) proof@{ proof ->
            if (!coordinator.isCurrent(identity) || activeWebView !== incomingWebView) return@proof
            if (proof == null || !proof.positioned || proof.token.toLongOrNull() != newToken || proof.sequence != 0L ||
                incomingWebView.width != outBitmap.width || incomingWebView.height != outBitmap.height) {
                dispatchEvents(coordinator.completeCaptureFallback(identity, SystemClock.uptimeMillis(),
                    EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH), incomingWebView)
                return@proof
            }
            onCapturePhaseChanged(true)
            val inCapture = try {
                capturer.captureVerified(incomingWebView, activePaperColor, SnapshotSlot.INCOMING, proof)
            } finally {
                onCapturePhaseChanged(false)
            }
            if (inCapture is SnapshotCaptureResult.Failure) {
                // The destination is already genuinely presented; do not strand the held page.
                dispatchEvents(coordinator.completeCaptureFallback(identity, SystemClock.uptimeMillis(),
                    inCapture.reason), incomingWebView)
                return@proof
            }
            val inBitmap = (inCapture as SnapshotCaptureResult.Success).bitmap
            coordinator.onIncomingCaptured(identity, SystemClock.uptimeMillis(), success = true)
            compositorView.beginFrame(
                outgoing = outBitmap,
                incoming = inBitmap,
                turnStyle = turn.selectedStyle,
                turnDirection = visualDirection(turn.direction, turn.isRtl),
                initialProgress = 0.02f,
                fingerY = turn.fingerYRatio,
                paperBg = activePaperColor,
                darkPaper = activeDarkPaper
            )
            settle(commit = true, identity = identity)
        }
    }

    /** Called when ReaderChapterSurface times out or terminates before ready. */
    fun onChapterSurfaceFailed(reason: EffectiveTurnReason, failedRequestToken: Long = 0L) {
        val turn = coordinator.activeTurn ?: return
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

    private fun handleCaptureFallback(turn: ActiveTurnRequest, reason: EffectiveTurnReason, webView: WebView?) {
        if (!turn.interactive) {
            dispatchEvents(coordinator.completeCaptureFallback(turn.identity, SystemClock.uptimeMillis(), reason), webView)
            return
        }
        pendingCaptureFallback = reason
        // A captured, verified origin remains held until the user's release. For a failed
        // outgoing capture, the live origin stays visible. Never commit on pointer MOVE.
        pendingInteractiveRelease?.let { (vx, density) -> finishInteractiveDrag(vx, density) }
    }

    fun finishInteractiveDrag(velocityPxPerMs: Float, density: Float) {
        val turn = coordinator.activeTurn
        if (turn == null) {
            if (queryInFlight) pendingInteractiveRelease = velocityPxPerMs to density
            return
        }
        if (coordinator.phase == TurnPhase.PREPARING) {
            val fallback = pendingCaptureFallback
            if (fallback != null) {
                pendingCaptureFallback = null
                val commit = shouldCommitNativeTurn(currentDragProgress, velocityPxPerMs, turn.direction, turn.isRtl, density)
                if (commit) dispatchEvents(coordinator.completeCaptureFallback(turn.identity, SystemClock.uptimeMillis(), fallback), activeWebView)
                else interrupt(EffectiveTurnReason.GESTURE_CANCELLED)
            } else pendingInteractiveRelease = velocityPxPerMs to density
            return
        }
        if (coordinator.phase != TurnPhase.INTERACTIVE) return
        val commit = shouldCommitNativeTurn(currentDragProgress, velocityPxPerMs, turn.direction, turn.isRtl, density)
        settle(commit = commit, identity = turn.identity)
    }

    fun cancelInteractiveDrag() {
        if (queryInFlight) { interrupt(EffectiveTurnReason.GESTURE_CANCELLED); return }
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
        if (handoffInFlight) {
            ++handoffGeneration
            handoffInFlight = false
            val old = handoffIdentity
            if (old != null && nativeTargetStaged) runCatching {
                activeWebView?.evaluateJavascript(
                    "window.LexiPaged && window.LexiPaged.cancelNativeTarget($handoffOrigin, ${old.turnSequence});", null)
            }
            handoffIdentity = null
            clearVisualOwner()
        }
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

    private fun visualDirection(direction: TurnDirection, isRtl: Boolean): TurnDirection =
        if (!isRtl) direction else if (direction == TurnDirection.NEXT) TurnDirection.PREV else TurnDirection.NEXT

    private fun clearVisualOwner() {
        compositorView.clearAndHide()
        activeWebView = null
        pendingInteractiveRelease = null
        currentDragProgress = 0.02f
        nativeTargetStaged = false
        expectedBoundaryRequestToken = null
        boundaryFallback = null
        pendingCaptureFallback = null
    }

    /** A completion is not visible until JS accepted the exact transaction AND its paint fence ran. */
    private fun dispatchEvents(events: List<TurnTransitionEvent>, webView: WebView?) {
        if (events.isEmpty()) return
        val records = events.filterIsInstance<TurnTransitionEvent.RecordTelemetry>().map { it.record }
        val commit = events.filterIsInstance<TurnTransitionEvent.CommitDestination>().firstOrNull()
        val restore = events.filterIsInstance<TurnTransitionEvent.RestoreOrigin>().firstOrNull()
        val sameCommit = commit?.takeIf { it.targetKind == TurnTargetKind.SAME_CHAPTER }
        val sameRestore = restore?.takeIf { nativeTargetStaged && records.firstOrNull()?.targetKind == TurnTargetKind.SAME_CHAPTER }
        if (sameCommit == null && sameRestore == null) {
            clearVisualOwner()
            records.forEach(onTurnTelemetry)
            return
        }
        val identity = sameCommit?.identity ?: sameRestore!!.identity
        val fromPage = records.firstOrNull()?.fromPage ?: sameRestore?.fromPage ?: 0
        val generation = ++handoffGeneration
        handoffInFlight = true
        handoffIdentity = identity
        handoffOrigin = fromPage
        fun current() = handoffInFlight && generation == handoffGeneration
        fun finish(ok: Boolean) {
            if (!current()) return
            handoffInFlight = false
            handoffIdentity = null
            clearVisualOwner()
            records.forEach { record ->
                if (ok || sameCommit == null) onTurnTelemetry(record)
                else onTurnTelemetry(record.copy(effectiveStyle = null, outcome = TurnOutcome.ERROR,
                    reason = if (webView == null) EffectiveTurnReason.DISPOSED else EffectiveTurnReason.TARGET_NOT_READY,
                    toPage = record.fromPage))
            }
        }
        fun awaitPaint(ok: Boolean) {
            if (!current()) return
            if (webView == null || !webView.isAttachedToWindow) { finish(ok); return }
            runCatching {
                webView.postVisualStateCallback(identity.turnSequence, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (requestId != identity.turnSequence || !current()) return
                        webView.postOnAnimation {
                            if (!current()) return@postOnAnimation
                            if (!ok || sameCommit == null) { finish(ok); return@postOnAnimation }
                            readCaptureProof(webView, includeBoxes = false) { proof ->
                                if (!current()) return@readCaptureProof
                                finish(proof != null && proof.positioned && proof.sequence == 0L &&
                                    proof.token.toLongOrNull() == identity.documentToken &&
                                    proof.page == sameCommit.toPage)
                            }
                        }
                    }
                })
            }.onFailure { finish(false) }
        }
        // A renderer can die or never acknowledge. Never leave the overlay/input locked.
        handler.postDelayed({
            if (!current()) return@postDelayed
            if (nativeTargetStaged) runCatching {
                webView?.evaluateJavascript("window.LexiPaged && window.LexiPaged.cancelNativeTarget($fromPage, ${identity.turnSequence});", null)
            }
            finish(false)
        }, 1800L)
        if (webView == null) { finish(false); return }
        val script = if (sameCommit != null)
            "window.LexiPaged && window.LexiPaged.commitNativeTarget ? window.LexiPaged.commitNativeTarget(${sameCommit.toPage}, ${identity.layoutRevision}, ${identity.turnSequence}, $fromPage) : false;"
        else "window.LexiPaged && window.LexiPaged.cancelNativeTarget(${sameRestore!!.fromPage}, ${identity.turnSequence});"
        runCatching {
            webView.evaluateJavascript(script) { result ->
                if (!current()) return@evaluateJavascript
                if (sameCommit != null && result != "true" && nativeTargetStaged) {
                    // Rejected commit must return to its own origin, never expose a staged target.
                    compositorView.updateFrame(0f, currentFingerYRatio)
                    runCatching {
                        webView.evaluateJavascript(
                            "window.LexiPaged && window.LexiPaged.cancelNativeTarget($fromPage, ${identity.turnSequence});"
                        ) { awaitPaint(false) }
                    }.onFailure { finish(false) }
                } else awaitPaint(result == "true" || sameRestore != null)
            }
        }.onFailure { finish(false) }
    }

    private fun parseCaptureProof(obj: JSONObject?): SnapshotPaintProof? {
        if (obj == null) return null
        val width = obj.optDouble("width")
        val height = obj.optDouble("height")
        if (!width.isFinite() || !height.isFinite() || width <= 0 || height <= 0) return null
        val array = obj.optJSONArray("boxes")
        val boxes = buildList {
            for (i in 0 until minOf(array?.length() ?: 0, 12)) {
                val b = array?.optJSONObject(i) ?: continue
                val l = b.optDouble("l"); val r = b.optDouble("r")
                val t = b.optDouble("t"); val bottom = b.optDouble("b")
                if (l in 0.0..1.0 && r in 0.0..1.0 && t in 0.0..1.0 && bottom in 0.0..1.0 && r > l && bottom > t)
                    add(SnapshotPaintBox(l, r, t, bottom, b.optInt("rgb")))
            }
        }
        val anchorArray = obj.optJSONArray("textAnchors")
        val anchors = buildList {
            for (i in 0 until minOf(anchorArray?.length() ?: 0, 8)) {
                val a = anchorArray?.optJSONObject(i) ?: continue
                val l = a.optDouble("l"); val t = a.optDouble("t"); val b = a.optDouble("b")
                if (l in 0.0..1.0 && t in 0.0..1.0 && b in 0.0..1.0 && b > t)
                    add(SnapshotTextAnchor(l, t, b, a.optInt("rgb")))
            }
        }
        return SnapshotPaintProof(obj.optInt("page", -1), obj.optInt("revision", -1),
            obj.optLong("sequence", -1L), obj.optString("token"), width, height, boxes, obj.optBoolean("positioned", false), anchors)
    }

    private fun readCaptureProof(webView: WebView, includeBoxes: Boolean = true, callback: (SnapshotPaintProof?) -> Unit) {
        runCatching {
            webView.evaluateJavascript("window.LexiPaged && window.LexiPaged.getNativeCaptureProof ? window.LexiPaged.getNativeCaptureProof($includeBoxes) : null") { raw ->
                val proof = runCatching {
                    val unwrapped = JSONObject("{\"v\":$raw}").getString("v")
                    parseCaptureProof(JSONObject(unwrapped))
                }.getOrNull()
                callback(proof)
            }
        }.onFailure { callback(null) }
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
        val documentToken: String,
        val captureProof: SnapshotPaintProof?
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
                documentToken = obj.optString("documentToken", ""),
                captureProof = parseCaptureProof(obj.optJSONObject("captureProof"))
            )
        }.getOrNull()
    }
}
