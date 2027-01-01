package com.example.ui.components

import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderMode
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToLong

internal const val BENCHMARK_SCHEMA_VERSION = 1
internal const val BENCHMARK_WARMUP_ACTIONS = 2
internal const val BENCHMARK_MEASURED_ACTIONS = 25
internal const val BENCHMARK_FAIL_FAST_THRESHOLD = 2
internal const val BENCHMARK_OVERFLOW_BUCKET_MS = 251
internal const val BENCHMARK_LATENCY_CAP_MS = BENCHMARK_OVERFLOW_BUCKET_MS - 1
internal const val BENCHMARK_DEFAULT_REFRESH_HZ = 60.0
internal const val BENCHMARK_ACTION_TIMEOUT_MS = 3_500L
internal const val BENCHMARK_MODE_READY_TIMEOUT_MS = 7_500L
internal const val BENCHMARK_BASELINE_IDLE_MS = 450L

internal enum class BenchmarkActionKind(val id: String) {
    SCROLL_STEP("SCROLL_STEP"),
    PAGED_TURN("PAGED_TURN")
}

internal enum class BenchmarkModeSpec(
    val id: String,
    val label: String,
    val readerMode: ReaderMode,
    val pageTurnStyle: PageTurnStyle?,
    val actionKind: BenchmarkActionKind
) {
    FLOW(
        id = "FLOW",
        label = "Continuous Flow",
        readerMode = ReaderMode.SCROLL,
        pageTurnStyle = null,
        actionKind = BenchmarkActionKind.SCROLL_STEP
    ),
    PAGED_INSTANT(
        id = "PAGED_INSTANT",
        label = "Paged · Instant",
        readerMode = ReaderMode.PAGED,
        pageTurnStyle = PageTurnStyle.NONE,
        actionKind = BenchmarkActionKind.PAGED_TURN
    ),
    PAGED_CURL(
        id = "PAGED_CURL",
        label = "Paged · Paper Curl",
        readerMode = ReaderMode.PAGED,
        pageTurnStyle = PageTurnStyle.CURL_SHADOW,
        actionKind = BenchmarkActionKind.PAGED_TURN
    ),
    PAGED_COVER(
        id = "PAGED_COVER",
        label = "Paged · Cover",
        readerMode = ReaderMode.PAGED,
        pageTurnStyle = PageTurnStyle.COVER,
        actionKind = BenchmarkActionKind.PAGED_TURN
    ),
    PAGED_FADE(
        id = "PAGED_FADE",
        label = "Paged · Fade",
        readerMode = ReaderMode.PAGED,
        pageTurnStyle = PageTurnStyle.FADE,
        actionKind = BenchmarkActionKind.PAGED_TURN
    ),
    PAGED_SHIFT(
        id = "PAGED_SHIFT",
        label = "Paged · Shift",
        readerMode = ReaderMode.PAGED,
        pageTurnStyle = PageTurnStyle.SHIFT,
        actionKind = BenchmarkActionKind.PAGED_TURN
    ),
    PAGED_SLIDE(
        id = "PAGED_SLIDE",
        label = "Paged · Slide",
        readerMode = ReaderMode.PAGED,
        pageTurnStyle = PageTurnStyle.SLIDE,
        actionKind = BenchmarkActionKind.PAGED_TURN
    )
}

internal enum class BenchmarkModeStatus(val id: String) {
    COMPLETED("COMPLETED"),
    PARTIAL("PARTIAL"),
    UNSUPPORTED("UNSUPPORTED"),
    CANCELLED("CANCELLED"),
    FAILED("FAILED")
}

internal sealed class BenchmarkStartCheck {
    data object Allowed : BenchmarkStartCheck()
    data class Blocked(val reason: String) : BenchmarkStartCheck()
}

/**
 * Enforces owner Decision 4: never silently pause or interrupt active TTS/audiobook playback;
 * require the user to pause or stop playback before launching the 7-mode benchmark.
 */
internal fun canStartBenchmark(
    ttsPlaying: Boolean,
    audiobookPlaying: Boolean,
    alreadyRunning: Boolean,
    documentReady: Boolean
): BenchmarkStartCheck = when {
    alreadyRunning -> BenchmarkStartCheck.Blocked("A benchmark is already running.")
    !documentReady -> BenchmarkStartCheck.Blocked("Wait for the current chapter to finish loading first.")
    ttsPlaying && audiobookPlaying -> BenchmarkStartCheck.Blocked("Pause TTS and audiobook playback before starting the benchmark.")
    ttsPlaying -> BenchmarkStartCheck.Blocked("Pause TTS playback before starting the benchmark.")
    audiobookPlaying -> BenchmarkStartCheck.Blocked("Pause audiobook playback before starting the benchmark.")
    else -> BenchmarkStartCheck.Allowed
}

/** Seed the exact page in fixed paged geometry, but the logical ratio for vertical reading. */
internal data class BenchmarkRestoreTarget(val pageIndex: Int?, val pagedRatio: Float)
internal fun benchmarkRestoreTarget(mode: ReaderMode, logicalScrollerX: Boolean, page: Int, ratio: Float): BenchmarkRestoreTarget =
    if (mode == ReaderMode.PAGED && !logicalScrollerX) BenchmarkRestoreTarget(page.coerceAtLeast(0), 0f)
    else BenchmarkRestoreTarget(null, ratio.coerceIn(0f, 1f))

/** Compare only measurements emitted by the newly presented restore document.
 * Chapter/mode/navigation-generation fencing is owned by ReaderScreen. */
internal fun benchmarkRestorePositionMatches(
    mode: ReaderMode, logicalScrollerX: Boolean,
    originalPage: Int, originalRatio: Float, originalScrollY: Int,
    observedPage: Int?, observedRatio: Float?, observedScrollY: Int?
): Boolean = when {
    logicalScrollerX -> observedRatio?.let { kotlin.math.abs(it - originalRatio) <= .001f } == true
    mode == ReaderMode.PAGED -> observedPage == originalPage
    else -> observedScrollY?.let { kotlin.math.abs(it - originalScrollY) <= 3 } == true
}

/**
 * Computes frame jank budget in milliseconds from the actual display refresh rate.
 * Falls back to 60 Hz only when the platform reports an unusable value.
 */
internal fun computeJankBudgetMs(refreshRateHz: Double): Double {
    val safeHz = if (refreshRateHz.isFinite() && refreshRateHz in 24.0..240.0) {
        refreshRateHz
    } else {
        BENCHMARK_DEFAULT_REFRESH_HZ
    }
    return 1000.0 / safeHz
}

/** Immutable percentile summary; all percentile/avg/max fields are null when [samples] == 0. */
internal data class BenchmarkPercentileSummary(
    val samples: Long,
    val averageMs: Double?,
    val p50UpperMs: Int?,
    val p90UpperMs: Int?,
    val p95UpperMs: Int?,
    val p99UpperMs: Int?,
    val maxMs: Double?,
    val overBudgetCount: Long,
    val overflowCount: Long,
    val droppedReports: Long
) {
    fun toJson(budgetMs: Double? = null): JSONObject = JSONObject().apply {
        fun putPercentile(keyPrefix: String, value: Int?) {
            val overflowed = value != null && value >= BENCHMARK_OVERFLOW_BUCKET_MS
            put("${keyPrefix}UpperMs", if (value == null || overflowed) JSONObject.NULL else value)
            put("${keyPrefix}OverflowOver250Ms", overflowed)
            put(
                "${keyPrefix}Label",
                when {
                    value == null -> JSONObject.NULL
                    overflowed -> ">${BENCHMARK_LATENCY_CAP_MS} ms"
                    else -> "<=$value ms"
                }
            )
        }
        put("samples", samples)
        put("averageMs", averageMs?.round3() ?: JSONObject.NULL)
        put("overflowThresholdMs", BENCHMARK_LATENCY_CAP_MS)
        putPercentile("p50", p50UpperMs)
        putPercentile("p90", p90UpperMs)
        putPercentile("p95", p95UpperMs)
        putPercentile("p99", p99UpperMs)
        put("maxMs", maxMs?.round3() ?: JSONObject.NULL)
        put("overBudget", overBudgetCount)
        put("overflowOver250Ms", overflowCount)
        put("missedReports", droppedReports)
        if (budgetMs != null) {
            put("jankBudgetMs", budgetMs.round3())
            put("jankPercent", if (samples > 0L) (overBudgetCount * 100.0 / samples).round2() else JSONObject.NULL)
        }
    }
}

/** Tracks consecutive identical failures so a broken mode fails fast instead of stalling all 25 actions. */
internal class BenchmarkFailureTracker(
    private val threshold: Int = BENCHMARK_FAIL_FAST_THRESHOLD
) {
    var lastSignature: String? = null
        private set
    var consecutiveCount: Int = 0
        private set
    var stoppedEarly: Boolean = false
        private set
    var failFastSignature: String? = null
        private set

    fun recordSuccess() {
        lastSignature = null
        consecutiveCount = 0
    }

    /** Returns true when consecutive identical failures reach [threshold]. */
    fun recordFailure(signature: String): Boolean {
        if (signature == lastSignature) {
            consecutiveCount++
        } else {
            lastSignature = signature
            consecutiveCount = 1
        }
        if (consecutiveCount >= threshold) {
            stoppedEarly = true
            failFastSignature = signature
            return true
        }
        return false
    }
}

/**
 * Fixed-size O(1) histogram for frame durations or action latencies.
 * Bucket indices 1..250 represent upper millisecond bounds; 251 denotes >250 ms.
 */
internal class BenchmarkMetricBucket(
    private val budgetMs: Double? = null
) {
    private val bins = LongArray(BENCHMARK_OVERFLOW_BUCKET_MS + 1)
    private var count = 0L
    private var totalMs = 0.0
    private var maxMs = 0.0
    private var overBudget = 0L
    private var overflow = 0L
    private var dropped = 0L

    fun addNs(durationNs: Long, droppedReports: Int = 0) {
        if (droppedReports > 0) dropped += droppedReports
        if (durationNs <= 0L) return
        addMs(durationNs / 1_000_000.0, droppedReports = 0)
    }

    fun addMs(durationMs: Double, droppedReports: Int = 0) {
        if (droppedReports > 0) dropped += droppedReports
        if (!durationMs.isFinite() || durationMs < 0.0) return
        count++
        totalMs += durationMs
        if (durationMs > maxMs) maxMs = durationMs
        if (budgetMs != null && durationMs > budgetMs) overBudget++
        val bucket = ceil(durationMs).toInt().coerceIn(1, BENCHMARK_OVERFLOW_BUCKET_MS)
        bins[bucket]++
        if (bucket == BENCHMARK_OVERFLOW_BUCKET_MS) overflow++
    }

    fun addDroppedOnly(droppedReports: Int) {
        if (droppedReports > 0) dropped += droppedReports
    }

    fun sampleCount(): Long = count

    fun snapshot(): BenchmarkPercentileSummary {
        if (count == 0L) {
            return BenchmarkPercentileSummary(
                samples = 0L,
                averageMs = null,
                p50UpperMs = null,
                p90UpperMs = null,
                p95UpperMs = null,
                p99UpperMs = null,
                maxMs = null,
                overBudgetCount = 0L,
                overflowCount = 0L,
                droppedReports = dropped
            )
        }
        return BenchmarkPercentileSummary(
            samples = count,
            averageMs = totalMs / count,
            p50UpperMs = percentileUpper(0.50),
            p90UpperMs = percentileUpper(0.90),
            p95UpperMs = percentileUpper(0.95),
            p99UpperMs = percentileUpper(0.99),
            maxMs = maxMs,
            overBudgetCount = overBudget,
            overflowCount = overflow,
            droppedReports = dropped
        )
    }

    private fun percentileUpper(fraction: Double): Int {
        val target = max(1L, ceil(count * fraction).toLong())
        var sum = 0L
        for (i in 1 until bins.size) {
            sum += bins[i]
            if (sum >= target) return i
        }
        return BENCHMARK_OVERFLOW_BUCKET_MS
    }
}

/**
 * Per-stage Android Window.FrameMetrics collector with separate capture vs steady-state buckets.
 * Stages with zero valid samples serialize as null rather than invented numbers.
 */
internal class BenchmarkStageCollector(private val budgetMs: Double) {
    val totalAll = BenchmarkMetricBucket(budgetMs)
    val totalCapture = BenchmarkMetricBucket(budgetMs)
    val totalSteady = BenchmarkMetricBucket(budgetMs)
    val draw = BenchmarkMetricBucket(budgetMs)
    val layoutMeasure = BenchmarkMetricBucket(budgetMs)
    val animation = BenchmarkMetricBucket(budgetMs)
    val sync = BenchmarkMetricBucket(budgetMs)
    val commandIssue = BenchmarkMetricBucket(budgetMs)
    val swapBuffers = BenchmarkMetricBucket(budgetMs)
    val unknownDelay = BenchmarkMetricBucket(budgetMs)

    fun recordFrame(
        totalNs: Long,
        drawNs: Long,
        layoutMeasureNs: Long,
        animationNs: Long,
        syncNs: Long,
        commandIssueNs: Long,
        swapBuffersNs: Long,
        unknownDelayNs: Long,
        droppedReports: Int,
        isCapturePhase: Boolean
    ) {
        totalAll.addNs(totalNs, droppedReports)
        if (isCapturePhase) {
            totalCapture.addNs(totalNs, 0)
        } else {
            totalSteady.addNs(totalNs, 0)
        }
        draw.addNs(drawNs, 0)
        layoutMeasure.addNs(layoutMeasureNs, 0)
        animation.addNs(animationNs, 0)
        sync.addNs(syncNs, 0)
        commandIssue.addNs(commandIssueNs, 0)
        swapBuffers.addNs(swapBuffersNs, 0)
        unknownDelay.addNs(unknownDelayNs, 0)
    }

    fun snapshot(): BenchmarkStageSummary = BenchmarkStageSummary(
        totalAll = totalAll.snapshot(),
        totalCapture = totalCapture.snapshot(),
        totalSteady = totalSteady.snapshot(),
        draw = draw.snapshot(),
        layoutMeasure = layoutMeasure.snapshot(),
        animation = animation.snapshot(),
        sync = sync.snapshot(),
        commandIssue = commandIssue.snapshot(),
        swapBuffers = swapBuffers.snapshot(),
        unknownDelay = unknownDelay.snapshot()
    )
}

internal data class BenchmarkStageSummary(
    val totalAll: BenchmarkPercentileSummary,
    val totalCapture: BenchmarkPercentileSummary,
    val totalSteady: BenchmarkPercentileSummary,
    val draw: BenchmarkPercentileSummary,
    val layoutMeasure: BenchmarkPercentileSummary,
    val animation: BenchmarkPercentileSummary,
    val sync: BenchmarkPercentileSummary,
    val commandIssue: BenchmarkPercentileSummary,
    val swapBuffers: BenchmarkPercentileSummary,
    val unknownDelay: BenchmarkPercentileSummary
) {
    fun toJson(budgetMs: Double): JSONObject = JSONObject().apply {
        put("totalAllFrames", totalAll.toJson(budgetMs))
        put("capturePhaseFrames", totalCapture.toJson(budgetMs))
        put("steadyStateFrames", totalSteady.toJson(budgetMs))
        put("draw", draw.toJson())
        put("layoutMeasure", layoutMeasure.toJson())
        put("animation", animation.toJson())
        put("sync", sync.toJson())
        put("commandIssue", commandIssue.toJson())
        put("swapBuffers", swapBuffers.toJson())
        put("unknownDelay", unknownDelay.toJson())
    }
}

internal data class BenchmarkMemorySnapshot(
    val javaHeapUsedBytes: Long,
    val javaHeapMaxBytes: Long,
    val nativeHeapAllocatedBytes: Long,
    val graphicsPssKb: Long?
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("javaHeapUsedBytes", javaHeapUsedBytes)
        put("javaHeapMaxBytes", javaHeapMaxBytes)
        put("nativeHeapAllocatedBytes", nativeHeapAllocatedBytes)
        put("graphicsPssKb", graphicsPssKb ?: JSONObject.NULL)
    }
}

internal data class BenchmarkEnvironment(
    val appVersion: String,
    val appVersionCode: Long,
    val androidApi: Int,
    val deviceModel: String,
    val webViewPackage: String?,
    val viewportWidthPx: Int,
    val viewportHeightPx: Int,
    val density: Float,
    val refreshRateHz: Double,
    val refreshRateMeasured: Boolean,
    val jankBudgetMs: Double,
    val fontSizeSp: Float,
    val lineSpacing: Float,
    val horizontalMarginDp: Int,
    val condensePercent: Int,
    val pageTurnSpeedMs: Int,
    val themeMode: String,
    val chapterLabel: String,
    val chapterIndex: Int,
    val chapterCount: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("appVersion", appVersion)
        put("appVersionCode", appVersionCode)
        put("androidApi", androidApi)
        put("deviceModel", deviceModel)
        put("webViewPackage", webViewPackage ?: JSONObject.NULL)
        put("viewportWidthPx", viewportWidthPx)
        put("viewportHeightPx", viewportHeightPx)
        put("density", density.toDouble().round2())
        put("refreshRateHz", refreshRateHz.round2())
        put("refreshRateMeasured", refreshRateMeasured)
        put("jankBudgetMs", jankBudgetMs.round3())
        put("fontSizeSp", fontSizeSp.toDouble().round2())
        put("lineSpacing", lineSpacing.toDouble().round2())
        put("horizontalMarginDp", horizontalMarginDp)
        put("condensePercent", condensePercent)
        put("pageTurnSpeedMs", pageTurnSpeedMs)
        put("themeMode", themeMode)
        put("chapterLabel", chapterLabel)
        put("chapterIndex", chapterIndex)
        put("chapterCount", chapterCount)
    }
}

internal data class BenchmarkRestoreEvidence(
    val attempted: Boolean,
    val restored: Boolean,
    val originalMode: String,
    val originalTurnStyle: String,
    val originalChapterIndex: Int,
    val originalPage: Int,
    val originalRatio: Float,
    val originalScrollY: Int,
    val historyWritesSuppressed: Boolean,
    val hapticsAndSoundSuppressed: Boolean,
    val failureReason: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("attempted", attempted)
        put("restored", restored)
        put("verification", if (restored) "NEW_PRESENTED_DOCUMENT_AND_POSITION_MATCH" else "NOT_VERIFIED")
        put("failureReason", failureReason ?: JSONObject.NULL)
        put("positionTolerance", "Exact page index; logical ratio 0.001; Flow scroll 3 px")
        put("originalMode", originalMode)
        put("originalTurnStyle", originalTurnStyle)
        put("originalChapterIndex", originalChapterIndex)
        put("originalPage", originalPage)
        put("originalRatio", originalRatio.toDouble().round4())
        put("originalScrollY", originalScrollY)
        put("historyWritesSuppressed", historyWritesSuppressed)
        put("hapticsAndSoundSuppressed", hapticsAndSoundSuppressed)
    }
}

internal data class BenchmarkModeReport(
    val spec: BenchmarkModeSpec,
    val status: BenchmarkModeStatus,
    val statusReason: String,
    val selectedStyle: String?,
    val effectiveStylesObserved: Map<String, Int>,
    val effectiveBackendsObserved: Map<String, Int>,
    val styleMatchedAllMeasured: Boolean,
    val warmupActionsExcluded: Int,
    val measuredActionsRequested: Int,
    val committedActions: Int,
    val cancelledActions: Int,
    val unsupportedActions: Int,
    val errorActions: Int,
    val timeoutActions: Int,
    val forwardActions: Int,
    val backwardActions: Int,
    val uniquePositionsVisited: Int,
    val initialLoadAndSettleMs: Long,
    val baselineIdleFrames: BenchmarkPercentileSummary,
    val frames: BenchmarkStageSummary,
    val captureLatencyMs: BenchmarkPercentileSummary,
    val readyLatencyMs: BenchmarkPercentileSummary,
    val turnCompletionLatencyMs: BenchmarkPercentileSummary,
    val memoryBefore: BenchmarkMemorySnapshot?,
    val memoryAfter: BenchmarkMemorySnapshot?,
    val measuredActionsAttempted: Int = measuredActionsRequested,
    val stoppedEarly: Boolean = false,
    val rejectionReasons: Map<String, Int> = emptyMap()
) {
    fun toJson(budgetMs: Double): JSONObject = JSONObject().apply {
        put("modeId", spec.id)
        put("label", spec.label)
        put("readerMode", spec.readerMode.name)
        put("actionKind", spec.actionKind.id)
        put("dispatchKind", "PROGRAMMATIC_TRIGGER")
        put("status", status.id)
        put("statusReason", statusReason)
        put("stoppedEarly", stoppedEarly)
        put("selectedStyle", selectedStyle ?: JSONObject.NULL)
        put("effectiveStylesObserved", JSONObject().apply {
            effectiveStylesObserved.forEach { (k, v) -> put(k, v) }
        })
        put("effectiveBackendsObserved", JSONObject().apply {
            effectiveBackendsObserved.forEach { (k, v) -> put(k, v) }
        })
        put("styleMatchedAllMeasured", styleMatchedAllMeasured)
        put("warmupActionsExcluded", warmupActionsExcluded)
        put("measuredActionsRequested", measuredActionsRequested)
        put("measuredActionsAttempted", measuredActionsAttempted)
        put("outcomes", JSONObject().apply {
            put("committed", committedActions)
            put("cancelled", cancelledActions)
            put("unsupported", unsupportedActions)
            put("error", errorActions)
            put("timeout", timeoutActions)
        })
        put("rejectionReasons", JSONObject().apply {
            rejectionReasons.forEach { (k, v) -> put(k, v) }
        })
        put("directions", JSONObject().apply {
            put("forward", forwardActions)
            put("backward", backwardActions)
            put("uniquePositionsVisited", uniquePositionsVisited)
        })
        put("initialLoadAndSettleMs", initialLoadAndSettleMs)
        put("baselineIdleFrames", baselineIdleFrames.toJson(budgetMs))
        put("frameMetrics", frames.toJson(budgetMs))
        put("latenciesMs", JSONObject().apply {
            put("capture", captureLatencyMs.toJson())
            put("ready", readyLatencyMs.toJson())
            put("actionCompletion", turnCompletionLatencyMs.toJson())
        })
        put("memoryBefore", memoryBefore?.toJson() ?: JSONObject.NULL)
        put("memoryAfter", memoryAfter?.toJson() ?: JSONObject.NULL)
    }
}

internal data class BenchmarkReport(
    val schemaVersion: Int = BENCHMARK_SCHEMA_VERSION,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long,
    val cancelled: Boolean,
    val isPartial: Boolean,
    val cancelReason: String?,
    val environment: BenchmarkEnvironment,
    val restoreEvidence: BenchmarkRestoreEvidence,
    val modes: List<BenchmarkModeReport>
) {
    fun toJson(): String = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("source", "Android Window.FrameMetrics")
        put("note", "Window UI frame metrics only, not direct WebView compositor FPS. Programmatic dispatch timings are not raw touch-to-glass latency. No book text, paths, URIs, or secrets included.")
        put("startedAtEpochMs", startedAtEpochMs)
        put("finishedAtEpochMs", finishedAtEpochMs)
        put("durationMs", max(0L, finishedAtEpochMs - startedAtEpochMs))
        put("cancelled", cancelled)
        put("isPartial", isPartial)
        put("cancelReason", cancelReason ?: JSONObject.NULL)
        put("modesCompleted", modes.count { it.status == BenchmarkModeStatus.COMPLETED })
        put("modesTotal", BenchmarkModeSpec.entries.size)
        put("environment", environment.toJson())
        put("restoreEvidence", restoreEvidence.toJson())
        put("modes", JSONArray().apply {
            modes.forEach { put(it.toJson(environment.jankBudgetMs)) }
        })
    }.toString(2)
}

/**
 * Produces a deterministic forward/backward page-turn plan across valid pages in one chapter.
 * Never crosses chapter boundaries and sweeps multiple pages instead of bouncing 0 <-> 1.
 */
internal fun buildBenchmarkActionPlan(
    totalPages: Int,
    startPage: Int,
    count: Int = BENCHMARK_MEASURED_ACTIONS
): List<TurnDirection> {
    if (totalPages < 2 || count <= 0) return emptyList()
    val maxPage = totalPages - 1
    var cursor = startPage.coerceIn(0, maxPage)
    var dir = if (cursor < maxPage) TurnDirection.NEXT else TurnDirection.PREV
    val plan = ArrayList<TurnDirection>(count)
    // Sweep across valid pages with varied reversals when totalPages >= 4.
    var stepsSinceFlip = 0
    val targetSweep = when {
        totalPages >= 8 -> 4
        totalPages >= 4 -> 3
        else -> maxPage
    }
    repeat(count) {
        if (dir == TurnDirection.NEXT && cursor >= maxPage) {
            dir = TurnDirection.PREV
            stepsSinceFlip = 0
        } else if (dir == TurnDirection.PREV && cursor <= 0) {
            dir = TurnDirection.NEXT
            stepsSinceFlip = 0
        } else if (totalPages >= 4 && stepsSinceFlip >= targetSweep &&
            ((dir == TurnDirection.NEXT && cursor > 1) || (dir == TurnDirection.PREV && cursor < maxPage - 1))
        ) {
            dir = if (dir == TurnDirection.NEXT) TurnDirection.PREV else TurnDirection.NEXT
            stepsSinceFlip = 0
        }
        plan.add(dir)
        cursor += dir.delta
        stepsSinceFlip++
    }
    return plan
}

/** Produces a deterministic forward/backward scroll-fraction sweep across [0.05, 0.95]. */
internal fun buildFlowScrollPlan(
    startRatio: Float = 0.05f,
    count: Int = BENCHMARK_MEASURED_ACTIONS
): List<Float> {
    if (count <= 0) return emptyList()
    val anchors = floatArrayOf(0.05f, 0.17f, 0.31f, 0.46f, 0.62f, 0.78f, 0.93f)
    var idx = anchors.indices.minByOrNull { kotlin.math.abs(anchors[it] - startRatio.coerceIn(0f, 1f)) } ?: 0
    var delta = if (idx < anchors.lastIndex) 1 else -1
    val steps = ArrayList<Float>(count)
    repeat(count) {
        idx += delta
        if (idx >= anchors.lastIndex) {
            idx = anchors.lastIndex
            delta = -1
        } else if (idx <= 0) {
            idx = 0
            delta = 1
        }
        steps.add(anchors[idx])
    }
    return steps
}

/** Checks whether a telemetry record truthfully matches the requested Paged turn style. */
internal fun didTelemetryMatchSelectedStyle(
    selected: PageTurnStyle,
    record: TurnTelemetryRecord
): Boolean = record.outcome == TurnOutcome.COMMITTED &&
    record.effectiveStyle == selected &&
    when (selected) {
        PageTurnStyle.NONE -> record.backend == TurnBackend.NATIVE_INSTANT
        else -> record.backend == TurnBackend.NATIVE_BITMAP_COMPOSITOR
    }

private fun Double.round2(): Double = (this * 100.0).roundToLong() / 100.0
private fun Double.round3(): Double = (this * 1000.0).roundToLong() / 1000.0
private fun Double.round4(): Double = (this * 10000.0).roundToLong() / 10000.0
