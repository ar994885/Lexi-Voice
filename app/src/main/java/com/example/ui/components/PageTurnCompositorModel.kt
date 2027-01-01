package com.example.ui.components

import com.example.data.prefs.PageTurnStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class TurnDirection(val delta: Int) {
    NEXT(1),
    PREV(-1)
}

enum class TurnTargetKind {
    SAME_CHAPTER,
    NEXT_CHAPTER,
    PREV_CHAPTER
}

enum class TurnOutcome {
    COMMITTED,
    CANCELLED,
    UNSUPPORTED,
    ERROR
}

enum class EffectiveTurnReason {
    APPLIED,
    INSTANT_NO_CAPTURE,
    LOGICAL_SCROLLER_VERTICAL,
    CAPTURE_UNSUPPORTED,
    CAPTURE_FAILED,
    CAPTURE_BLANK,
    CAPTURE_GEOMETRY_MISMATCH,
    TARGET_NOT_READY,
    SURFACE_TIMEOUT,
    STALE_IDENTITY,
    RESIZED_OR_ROTATED,
    GESTURE_CANCELLED,
    DISPOSED,
    NO_NEIGHBOR_CHAPTER,
    CONTROLLER_BUSY,
    NOT_DISPLAYED,
    JS_QUERY_FAILED,
    TOKEN_MISMATCH,
    TURN_NOT_ALLOWED
}

enum class TurnBackend(val id: String) {
    NATIVE_BITMAP_COMPOSITOR("NATIVE_BITMAP_COMPOSITOR"),
    NATIVE_INSTANT("NATIVE_INSTANT"),
    LOGICAL_SCROLLER_X("LOGICAL_SCROLLER_X"),
    JS_COMPAT_FALLBACK("JS_COMPAT_FALLBACK")
}

internal enum class TurnPhase {
    IDLE,
    PREPARING,
    WAITING_FOR_CHAPTER_SURFACE,
    INTERACTIVE,
    ANIMATING,
    COMMITTING,
    CANCELLING
}

/** Immutable token fencing every capture, readiness, frame, and settlement callback. */
data class TurnIdentity(
    val documentToken: Long,
    val presentedChapterToken: Long,
    val layoutRevision: Int,
    val turnSequence: Long,
    val activeViewId: Int
)

/** Immutable telemetry snapshot without book text, screenshots, or raw user content. */
data class TurnTelemetryRecord(
    val selectedStyle: PageTurnStyle,
    val effectiveStyle: PageTurnStyle?,
    val outcome: TurnOutcome,
    val reason: EffectiveTurnReason,
    val backend: TurnBackend,
    val identity: TurnIdentity,
    val targetKind: TurnTargetKind,
    val direction: TurnDirection,
    val fromPage: Int,
    val toPage: Int,
    val captureDurationMs: Long = 0L,
    val readyLatencyMs: Long = 0L,
    val animationDurationMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val frameCount: Int = 0
)

/** Active turn metadata owned exclusively by the coordinator. */
internal data class ActiveTurnRequest(
    val identity: TurnIdentity,
    val selectedStyle: PageTurnStyle,
    val direction: TurnDirection,
    val targetKind: TurnTargetKind,
    val fromPage: Int,
    val toPage: Int,
    val interactive: Boolean,
    val isRtl: Boolean,
    val viewportWidthPx: Int,
    val viewportHeightPx: Int,
    val density: Float,
    val fingerYRatio: Float,
    val speedMs: Int,
    val startedAtMs: Long,
    var progress: Float = 0f,
    var outgoingCapturedAtMs: Long? = null,
    var targetReadyAtMs: Long? = null,
    var incomingCapturedAtMs: Long? = null,
    var animationStartedAtMs: Long? = null,
    var frameCount: Int = 0,
    var outgoingCaptured: Boolean = false,
    var incomingCaptured: Boolean = false,
    var targetReady: Boolean = false
)

internal sealed class TurnTransitionEvent {
    data class RecordTelemetry(val record: TurnTelemetryRecord) : TurnTransitionEvent()
    data class CommitDestination(val identity: TurnIdentity, val targetKind: TurnTargetKind, val toPage: Int) : TurnTransitionEvent()
    data class RestoreOrigin(val identity: TurnIdentity, val fromPage: Int, val reason: EffectiveTurnReason) : TurnTransitionEvent()
}

/**
 * Pure, single-owner page-turn transition state machine.
 * Enforces: Idle -> Preparing -> [WaitingForChapterSurface] -> Interactive/Animating ->
 * Committing/Cancelling -> Idle. All callbacks are fenced by [TurnIdentity].
 */
internal class PageTurnCoordinator(
    private val maxTelemetryHistory: Int = 64
) {
    var phase: TurnPhase = TurnPhase.IDLE
        private set
    var activeTurn: ActiveTurnRequest? = null
        private set
    var lastTelemetry: TurnTelemetryRecord? = null
        private set

    private val history = ArrayDeque<TurnTelemetryRecord>()
    private var nextSequence = 1L

    fun telemetryHistory(): List<TurnTelemetryRecord> = history.toList()

    fun nextTurnIdentity(
        documentToken: Long,
        presentedChapterToken: Long,
        layoutRevision: Int,
        activeViewId: Int
    ): TurnIdentity = TurnIdentity(
        documentToken = documentToken,
        presentedChapterToken = presentedChapterToken,
        layoutRevision = layoutRevision,
        turnSequence = nextSequence++,
        activeViewId = activeViewId
    )

    fun isCurrent(identity: TurnIdentity): Boolean {
        val current = activeTurn ?: return false
        return phase != TurnPhase.IDLE && current.identity == identity
    }

    /**
     * Records an immediate unsupported outcome without modifying reader state
     * (e.g., vertical-rl root delegated to LOGICAL_SCROLLER_X or missing neighbor).
     */
    fun recordUnsupported(
        identity: TurnIdentity,
        selectedStyle: PageTurnStyle,
        direction: TurnDirection,
        targetKind: TurnTargetKind,
        fromPage: Int,
        toPage: Int,
        reason: EffectiveTurnReason,
        backend: TurnBackend
    ): TurnTelemetryRecord {
        val record = TurnTelemetryRecord(
            selectedStyle = selectedStyle,
            effectiveStyle = null,
            outcome = TurnOutcome.UNSUPPORTED,
            reason = reason,
            backend = backend,
            identity = identity,
            targetKind = targetKind,
            direction = direction,
            fromPage = fromPage,
            toPage = toPage
        )
        pushTelemetry(record)
        return record
    }

    /**
     * Attempts to begin a new turn. Only allowed from [TurnPhase.IDLE].
     * For [PageTurnStyle.NONE] returns true and transitions directly to COMMITTING
     * with zero capture required.
     */
    fun beginTurn(request: ActiveTurnRequest): Boolean {
        if (phase != TurnPhase.IDLE || activeTurn != null) return false
        if (request.viewportWidthPx <= 0 || request.viewportHeightPx <= 0) return false
        activeTurn = request
        phase = if (request.selectedStyle == PageTurnStyle.NONE) {
            TurnPhase.COMMITTING
        } else {
            TurnPhase.PREPARING
        }
        return true
    }

    fun onOutgoingCaptured(
        identity: TurnIdentity,
        nowMs: Long,
        success: Boolean,
        failureReason: EffectiveTurnReason = EffectiveTurnReason.CAPTURE_FAILED
    ): List<TurnTransitionEvent> {
        val turn = activeTurn ?: return emptyList()
        if (!isCurrent(identity) || phase != TurnPhase.PREPARING) return emptyList()
        if (!success) {
            return abortTurn(
                turn = turn,
                nowMs = nowMs,
                outcome = TurnOutcome.ERROR,
                effectiveStyle = null,
                reason = failureReason,
                backend = TurnBackend.NATIVE_BITMAP_COMPOSITOR
            )
        }
        turn.outgoingCaptured = true
        turn.outgoingCapturedAtMs = nowMs
        if (turn.targetKind != TurnTargetKind.SAME_CHAPTER) {
            phase = TurnPhase.WAITING_FOR_CHAPTER_SURFACE
        }
        return emptyList()
    }

    fun onBoundaryWithoutSnapshot(identity: TurnIdentity): Boolean {
        val turn = activeTurn ?: return false
        if (!isCurrent(identity) || phase != TurnPhase.PREPARING ||
            turn.targetKind == TurnTargetKind.SAME_CHAPTER) return false
        phase = TurnPhase.WAITING_FOR_CHAPTER_SURFACE
        return true
    }

    /** Explicit, non-animated safety path; never report the selected animation as exercised. */
    fun completeCaptureFallback(identity: TurnIdentity, nowMs: Long, reason: EffectiveTurnReason): List<TurnTransitionEvent> {
        val turn = activeTurn ?: return emptyList()
        if (!isCurrent(identity)) return emptyList()
        return finishTurn(turn, nowMs, true, reason, TurnBackend.NATIVE_INSTANT, PageTurnStyle.NONE)
    }

    fun onChapterSurfaceReady(identity: TurnIdentity, nowMs: Long): Boolean {
        val turn = activeTurn ?: return false
        if (!isCurrent(identity) || phase != TurnPhase.WAITING_FOR_CHAPTER_SURFACE) return false
        turn.targetReady = true
        turn.targetReadyAtMs = nowMs
        phase = TurnPhase.PREPARING
        return true
    }

    fun onChapterSurfaceFailed(
        identity: TurnIdentity,
        nowMs: Long,
        reason: EffectiveTurnReason = EffectiveTurnReason.SURFACE_TIMEOUT
    ): List<TurnTransitionEvent> {
        val turn = activeTurn ?: return emptyList()
        if (!isCurrent(identity) ||
            (phase != TurnPhase.WAITING_FOR_CHAPTER_SURFACE && phase != TurnPhase.PREPARING)
        ) {
            return emptyList()
        }
        return abortTurn(
            turn = turn,
            nowMs = nowMs,
            outcome = TurnOutcome.ERROR,
            effectiveStyle = null,
            reason = reason,
            backend = TurnBackend.NATIVE_BITMAP_COMPOSITOR
        )
    }

    fun onDestinationReady(identity: TurnIdentity, nowMs: Long): Boolean {
        val turn = activeTurn ?: return false
        if (!isCurrent(identity) || phase != TurnPhase.PREPARING) return false
        turn.targetReady = true
        turn.targetReadyAtMs = nowMs
        return true
    }

    fun onIncomingCaptured(
        identity: TurnIdentity,
        nowMs: Long,
        success: Boolean,
        failureReason: EffectiveTurnReason = EffectiveTurnReason.CAPTURE_FAILED
    ): List<TurnTransitionEvent> {
        val turn = activeTurn ?: return emptyList()
        if (!isCurrent(identity) || phase != TurnPhase.PREPARING) return emptyList()
        if (!success) {
            return abortTurn(
                turn = turn,
                nowMs = nowMs,
                outcome = TurnOutcome.ERROR,
                effectiveStyle = null,
                reason = failureReason,
                backend = TurnBackend.NATIVE_BITMAP_COMPOSITOR
            )
        }
        turn.incomingCaptured = true
        turn.incomingCapturedAtMs = nowMs
        phase = if (turn.interactive) TurnPhase.INTERACTIVE else TurnPhase.ANIMATING
        if (!turn.interactive) {
            turn.animationStartedAtMs = nowMs
        }
        return emptyList()
    }

    fun updateInteractiveProgress(identity: TurnIdentity, progress: Float, fingerYRatio: Float): Boolean {
        val turn = activeTurn ?: return false
        if (!isCurrent(identity) || phase != TurnPhase.INTERACTIVE) return false
        turn.progress = progress.coerceIn(0f, 1f)
        return true
    }

    fun onAnimationFrame(identity: TurnIdentity, progress: Float): Boolean {
        val turn = activeTurn ?: return false
        if (!isCurrent(identity) ||
            (phase != TurnPhase.ANIMATING && phase != TurnPhase.COMMITTING && phase != TurnPhase.CANCELLING)
        ) {
            return false
        }
        turn.progress = progress.coerceIn(0f, 1f)
        turn.frameCount++
        return true
    }

    fun beginSettle(identity: TurnIdentity, commit: Boolean, nowMs: Long): Boolean {
        val turn = activeTurn ?: return false
        if (!isCurrent(identity) ||
            (phase != TurnPhase.INTERACTIVE && phase != TurnPhase.ANIMATING)
        ) {
            return false
        }
        if (turn.animationStartedAtMs == null) turn.animationStartedAtMs = nowMs
        phase = if (commit) TurnPhase.COMMITTING else TurnPhase.CANCELLING
        return true
    }

    fun completeInstantTurn(identity: TurnIdentity, nowMs: Long): List<TurnTransitionEvent> {
        val turn = activeTurn ?: return emptyList()
        if (!isCurrent(identity) || phase != TurnPhase.COMMITTING || turn.selectedStyle != PageTurnStyle.NONE) {
            return emptyList()
        }
        return finishTurn(
            turn = turn,
            nowMs = nowMs,
            commit = true,
            reason = EffectiveTurnReason.INSTANT_NO_CAPTURE,
            backend = TurnBackend.NATIVE_INSTANT
        )
    }

    fun onSettleComplete(identity: TurnIdentity, nowMs: Long): List<TurnTransitionEvent> {
        val turn = activeTurn ?: return emptyList()
        if (!isCurrent(identity)) return emptyList()
        return when (phase) {
            TurnPhase.COMMITTING -> finishTurn(
                turn = turn,
                nowMs = nowMs,
                commit = true,
                reason = EffectiveTurnReason.APPLIED,
                backend = TurnBackend.NATIVE_BITMAP_COMPOSITOR
            )
            TurnPhase.CANCELLING -> finishTurn(
                turn = turn,
                nowMs = nowMs,
                commit = false,
                reason = EffectiveTurnReason.APPLIED,
                backend = TurnBackend.NATIVE_BITMAP_COMPOSITOR
            )
            else -> emptyList()
        }
    }

    fun interrupt(
        reason: EffectiveTurnReason,
        nowMs: Long
    ): List<TurnTransitionEvent> {
        val turn = activeTurn ?: return emptyList()
        return abortTurn(
            turn = turn,
            nowMs = nowMs,
            outcome = TurnOutcome.CANCELLED,
            effectiveStyle = null,
            reason = reason,
            backend = if (turn.selectedStyle == PageTurnStyle.NONE) {
                TurnBackend.NATIVE_INSTANT
            } else {
                TurnBackend.NATIVE_BITMAP_COMPOSITOR
            }
        )
    }

    private fun finishTurn(
        turn: ActiveTurnRequest,
        nowMs: Long,
        commit: Boolean,
        reason: EffectiveTurnReason,
        backend: TurnBackend,
        effectiveStyle: PageTurnStyle = turn.selectedStyle
    ): List<TurnTransitionEvent> {
        val captureEnd = turn.incomingCapturedAtMs ?: turn.outgoingCapturedAtMs
        val captureMs = if (captureEnd != null) max(0L, captureEnd - turn.startedAtMs) else 0L
        val readyMs = if (turn.targetReadyAtMs != null) max(0L, turn.targetReadyAtMs!! - turn.startedAtMs) else 0L
        val animMs = if (turn.animationStartedAtMs != null) max(0L, nowMs - turn.animationStartedAtMs!!) else 0L
        val totalMs = max(0L, nowMs - turn.startedAtMs)
        val record = TurnTelemetryRecord(
            selectedStyle = turn.selectedStyle,
            effectiveStyle = effectiveStyle,
            outcome = if (commit) TurnOutcome.COMMITTED else TurnOutcome.CANCELLED,
            reason = reason,
            backend = backend,
            identity = turn.identity,
            targetKind = turn.targetKind,
            direction = turn.direction,
            fromPage = turn.fromPage,
            toPage = if (commit) turn.toPage else turn.fromPage,
            captureDurationMs = captureMs,
            readyLatencyMs = readyMs,
            animationDurationMs = animMs,
            totalDurationMs = totalMs,
            frameCount = turn.frameCount
        )
        activeTurn = null
        phase = TurnPhase.IDLE
        pushTelemetry(record)
        return if (commit) {
            listOf(
                TurnTransitionEvent.CommitDestination(turn.identity, turn.targetKind, turn.toPage),
                TurnTransitionEvent.RecordTelemetry(record)
            )
        } else {
            listOf(
                TurnTransitionEvent.RestoreOrigin(turn.identity, turn.fromPage, reason),
                TurnTransitionEvent.RecordTelemetry(record)
            )
        }
    }

    private fun abortTurn(
        turn: ActiveTurnRequest,
        nowMs: Long,
        outcome: TurnOutcome,
        effectiveStyle: PageTurnStyle?,
        reason: EffectiveTurnReason,
        backend: TurnBackend
    ): List<TurnTransitionEvent> {
        val captureEnd = turn.incomingCapturedAtMs ?: turn.outgoingCapturedAtMs
        val captureMs = if (captureEnd != null) max(0L, captureEnd - turn.startedAtMs) else 0L
        val readyMs = if (turn.targetReadyAtMs != null) max(0L, turn.targetReadyAtMs!! - turn.startedAtMs) else 0L
        val totalMs = max(0L, nowMs - turn.startedAtMs)
        val record = TurnTelemetryRecord(
            selectedStyle = turn.selectedStyle,
            effectiveStyle = effectiveStyle,
            outcome = outcome,
            reason = reason,
            backend = backend,
            identity = turn.identity,
            targetKind = turn.targetKind,
            direction = turn.direction,
            fromPage = turn.fromPage,
            toPage = turn.fromPage,
            captureDurationMs = captureMs,
            readyLatencyMs = readyMs,
            animationDurationMs = 0L,
            totalDurationMs = totalMs,
            frameCount = turn.frameCount
        )
        activeTurn = null
        phase = TurnPhase.IDLE
        pushTelemetry(record)
        return listOf(
            TurnTransitionEvent.RestoreOrigin(turn.identity, turn.fromPage, reason),
            TurnTransitionEvent.RecordTelemetry(record)
        )
    }

    private fun pushTelemetry(record: TurnTelemetryRecord) {
        lastTelemetry = record
        history.addLast(record)
        while (history.size > maxTelemetryHistory.coerceAtLeast(1)) {
            history.removeFirst()
        }
    }
}

/** Density-independent commit threshold matching reader drag physics across LTR and RTL. */
internal fun shouldCommitNativeTurn(
    progress: Float,
    velocityPxPerMs: Float,
    direction: TurnDirection,
    isRtl: Boolean,
    density: Float
): Boolean {
    val safeDensity = density.coerceAtLeast(1f)
    val velocityDpPerMs = velocityPxPerMs / safeDensity
    val forwardSign = if (isRtl) {
        if (direction == TurnDirection.NEXT) 1f else -1f
    } else {
        if (direction == TurnDirection.NEXT) -1f else 1f
    }
    val signedVelocity = velocityDpPerMs * forwardSign
    if (signedVelocity > 0.28f) return true
    if (signedVelocity < -0.28f) return false
    return progress >= 0.24f
}

internal fun easeOutCubic(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return 1f - (1f - c).pow(3)
}

internal fun computeNativeSettleDurationMs(
    configuredSpeedMs: Int,
    startProgress: Float,
    targetProgress: Float
): Long {
    val distance = abs(targetProgress - startProgress).coerceIn(0f, 1f)
    val speed = configuredSpeedMs.coerceIn(150, 600)
    return max(120L, (speed * max(0.32f, distance)).toLong())
}

/** Normalized & pixel coordinates for a genuine folded paper curl with diagonal tilt. */
internal data class NativeCurlGeometry(
    val direction: TurnDirection,
    val progress: Float,
    val topFoldX: Float,
    val bottomFoldX: Float,
    val flapOuterTopX: Float,
    val flapOuterBottomX: Float,
    val shadowAngleDeg: Float,
    val shadowOpacity: Float,
    val flapMinX: Float,
    val flapMaxX: Float,
    val spineLineStartX: Float,
    val spineLineEndX: Float,
    val widthPx: Float,
    val heightPx: Float
)

internal fun computeNativeCurlGeometry(
    direction: TurnDirection,
    rawProgress: Float,
    rawFingerYRatio: Float,
    widthPx: Float,
    heightPx: Float
): NativeCurlGeometry {
    val p = rawProgress.coerceIn(0f, 1f)
    val fy = rawFingerYRatio.coerceIn(0.05f, 0.95f)
    val w = widthPx.coerceAtLeast(1f)
    val h = heightPx.coerceAtLeast(1f)

    // Smooth diagonal slant that peaks mid-turn and settles vertically at 0 and 1.
    val tiltEnvelope = kotlin.math.sin(p * PI).toFloat()
    val maxTiltPx = (fy - 0.5f) * 0.26f * w * tiltEnvelope
    val edgeProgress = p

    val topFoldX: Float
    val bottomFoldX: Float
    val flapOuterTopX: Float
    val flapOuterBottomX: Float

    if (direction == TurnDirection.NEXT) {
        val baseFold = w * (1f - edgeProgress * 1.18f)
        topFoldX = (baseFold - maxTiltPx).coerceIn(-0.2f * w, w)
        bottomFoldX = (baseFold + maxTiltPx).coerceIn(-0.2f * w, w)
        val flapWidth = (w * edgeProgress * 0.44f).coerceAtMost(w * 0.58f)
        val topFlapW = (flapWidth - maxTiltPx * 0.35f).coerceAtLeast(0f)
        val botFlapW = (flapWidth + maxTiltPx * 0.35f).coerceAtLeast(0f)
        flapOuterTopX = (topFoldX + topFlapW).coerceAtMost(w * 1.05f)
        flapOuterBottomX = (bottomFoldX + botFlapW).coerceAtMost(w * 1.05f)
    } else {
        val baseFold = w * (edgeProgress * 1.18f)
        topFoldX = (baseFold + maxTiltPx).coerceIn(0f, 1.2f * w)
        bottomFoldX = (baseFold - maxTiltPx).coerceIn(0f, 1.2f * w)
        val flapWidth = (w * edgeProgress * 0.44f).coerceAtMost(w * 0.58f)
        val topFlapW = (flapWidth + maxTiltPx * 0.35f).coerceAtLeast(0f)
        val botFlapW = (flapWidth - maxTiltPx * 0.35f).coerceAtLeast(0f)
        flapOuterTopX = (topFoldX - topFlapW).coerceAtLeast(-0.05f * w)
        flapOuterBottomX = (bottomFoldX - botFlapW).coerceAtLeast(-0.05f * w)
    }

    val dx = bottomFoldX - topFoldX
    val shadowAngleDeg = Math.toDegrees(atan2(-dx.toDouble(), h.toDouble())).toFloat()
    val shadowOpacity = (0.72f * tiltEnvelope).coerceIn(0f, 0.72f)
    val flapMinX = min(min(topFoldX, bottomFoldX), min(flapOuterTopX, flapOuterBottomX))
    val flapMaxX = max(max(topFoldX, bottomFoldX), max(flapOuterTopX, flapOuterBottomX))

    return NativeCurlGeometry(
        direction = direction,
        progress = p,
        topFoldX = topFoldX,
        bottomFoldX = bottomFoldX,
        flapOuterTopX = flapOuterTopX,
        flapOuterBottomX = flapOuterBottomX,
        shadowAngleDeg = shadowAngleDeg,
        shadowOpacity = shadowOpacity,
        flapMinX = flapMinX,
        flapMaxX = flapMaxX,
        spineLineStartX = topFoldX,
        spineLineEndX = bottomFoldX,
        widthPx = w,
        heightPx = h
    )
}

/**
 * Checks a small stride sample of ARGB pixels to reject completely empty (alpha=0)
 * captures without scanning an entire bitmap or misrejecting a valid plain-paper page.
 */
internal fun hasVisibleSampleAlpha(argbSamples: IntArray): Boolean {
    if (argbSamples.isEmpty()) return false
    for (pixel in argbSamples) {
        if ((pixel ushr 24) and 0xFF > 0) return true
    }
    return false
}

/** HardwareRenderer is available from API 29. Retain the software path only for
 * genuinely software-rendered views or devices without this hardware API. */
internal fun shouldUseHardwareSnapshot(sdkInt: Int, hardwareAccelerated: Boolean): Boolean =
    sdkInt >= 29 && hardwareAccelerated

/** Tracks memory and lifetime of a bounded 2-slot viewport snapshot pool. */
internal class SnapshotPoolStats {
    var allocations: Int = 0
        private set
    var reuses: Int = 0
        private set
    var recycles: Int = 0
        private set
    var activeBytes: Long = 0L
        private set

    fun onAllocated(bytes: Long) {
        allocations++
        activeBytes += bytes.coerceAtLeast(0L)
    }

    fun onReused() {
        reuses++
    }

    fun onRecycled(bytes: Long) {
        recycles++
        activeBytes = (activeBytes - bytes.coerceAtLeast(0L)).coerceAtLeast(0L)
    }
}
