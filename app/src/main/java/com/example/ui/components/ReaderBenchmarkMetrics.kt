package com.example.ui.components

import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import org.json.JSONObject
import kotlin.math.ceil

/** Bounded histogram with an explicit overflow bucket and exact max/sum. */
internal class ReaderBenchmarkSamples(
    private val frameBudgetMs: Double? = null,
    private val overflowThresholdMs: Int = 250
) {
    private val bins = LongArray(overflowThresholdMs + 2)
    var count = 0L
        private set
    private var total = 0.0
    private var max: Double? = null
    private var overBudget = 0L
    private var missed = 0L
    fun add(ms: Double, missedReports: Int = 0) {
        missed += missedReports.coerceAtLeast(0)
        if (!ms.isFinite() || ms < 0) return
        count++
        total += ms
        max = max?.let { maxOf(it, ms) } ?: ms
        if (frameBudgetMs != null && ms > frameBudgetMs) overBudget++
        bins[ceil(ms).toInt().coerceIn(0, overflowThresholdMs + 1)]++
    }
    internal fun percentileBucket(p: Double): Int? {
        if (count == 0L) return null
        val rank = ceil(count * p).toLong().coerceIn(1, count)
        var accum = 0L
        for (i in bins.indices) {
            accum += bins[i]
            if (accum >= rank) return i
        }
        return null
    }
    fun json(): JSONObject = JSONObject().apply {
        put("samples", count)
        put("averageMs", if (count > 0) total / count else JSONObject.NULL)
        put("maxMs", max ?: JSONObject.NULL)
        put("overflowThresholdMs", overflowThresholdMs)
        put("overflowCount", bins.last())
        put("missedReports", missed)
        put("jankBudgetMs", frameBudgetMs ?: JSONObject.NULL)
        put("overBudget", if (frameBudgetMs != null) overBudget else JSONObject.NULL)
        put("jankPercent", if (count > 0 && frameBudgetMs != null) overBudget * 100.0 / count else JSONObject.NULL)
        for (p in listOf(50, 90, 95, 99)) {
            val bin = percentileBucket(p / 100.0)
            val overflow = bin != null && bin > overflowThresholdMs
            put("p${p}UpperMs", if (bin != null && !overflow) bin else JSONObject.NULL)
            put("p${p}Label", when {
                bin == null -> JSONObject.NULL
                overflow -> ">$overflowThresholdMs ms"
                else -> "<=$bin ms"
            })
        }
    }
}

/**
 * One listener in the real reader Activity Window, never a Dialog window.
 * Intended-vsync timestamps keep delayed callback delivery out of warmup/baseline
 * buckets. Drops are reports missed, not asserted display-frame drops.
 */
internal class ReaderBenchmarkFrames(private val window: Window?, budgetMs: Double?) {
    private class Interval(val start: Long, var end: Long = Long.MAX_VALUE) {
        fun contains(time: Long) = time >= start && time <= end
    }
    private val baseline = ReaderBenchmarkSamples(budgetMs)
    private val metrics = linkedMapOf(
        "totalAllFrames" to FrameMetrics.TOTAL_DURATION,
        "draw" to FrameMetrics.DRAW_DURATION,
        "layoutMeasure" to FrameMetrics.LAYOUT_MEASURE_DURATION,
        "animation" to FrameMetrics.ANIMATION_DURATION,
        "sync" to FrameMetrics.SYNC_DURATION,
        "commandIssue" to FrameMetrics.COMMAND_ISSUE_DURATION,
        "swapBuffers" to FrameMetrics.SWAP_BUFFERS_DURATION,
        "unknownDelay" to FrameMetrics.UNKNOWN_DELAY_DURATION,
        "inputHandling" to FrameMetrics.INPUT_HANDLING_DURATION
    ).apply { if (Build.VERSION.SDK_INT >= 31) put("gpu", FrameMetrics.GPU_DURATION) }
    private val samples = metrics.mapValues { ReaderBenchmarkSamples(budgetMs) }
    private var baselineInterval: Interval? = null
    private var activeInterval: Interval? = null
    private val completedIntervals = ArrayList<Interval>(25)
    private var unknownTimestampReports = 0L
    private var registered = false
    private val listener = Window.OnFrameMetricsAvailableListener { _, frame, missed ->
        val timestamp = frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        if (timestamp <= 0) {
            unknownTimestampReports += 1 + missed.coerceAtLeast(0)
        } else if (baselineInterval?.contains(timestamp) == true) {
            baseline.add(frame.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0, missed)
        } else if (activeInterval?.contains(timestamp) == true || completedIntervals.any { it.contains(timestamp) }) {
            metrics.forEach { (name, metric) -> samples.getValue(name).add(
                frame.getMetric(metric) / 1_000_000.0, if (name == "totalAllFrames") missed else 0
            ) }
        }
    }

    fun register() {
        val activeWindow = window ?: return
        registered = runCatching {
            activeWindow.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        }.isSuccess
    }
    fun baselineStart() { baselineInterval = Interval(System.nanoTime()) }
    fun baselineEnd() { baselineInterval?.end = System.nanoTime() }
    fun actionStart() { activeInterval = Interval(System.nanoTime()) }
    fun actionEnd() {
        activeInterval?.let { it.end = System.nanoTime(); completedIntervals.add(it) }
        activeInterval = null
    }
    fun close() {
        if (registered) runCatching { window?.removeOnFrameMetricsAvailableListener(listener) }
    }
    fun baselineJson(): JSONObject = baseline.json()
    fun json(): JSONObject = JSONObject().apply {
        samples.forEach { (key, value) -> put(key, value.json()) }
        if (!metrics.containsKey("gpu")) put("gpu", JSONObject.NULL)
        put("gpuUnavailableReason", if (metrics.containsKey("gpu")) JSONObject.NULL else "API<31")
        put("sourceAvailable", registered)
        put("unknownTimestampReports", unknownTimestampReports)
        put("capturePhaseFrames", JSONObject.NULL)
        put("capturePhaseUnavailableReason", "JS clone preparation is not native bitmap capture; Window frames cannot be separated by JS stage")
        put("steadyStateFrames", JSONObject.NULL)
        put("steadyStateUnavailableReason", "Window metrics cover complete measured action windows, not only JS animation frames")
    }
}

internal fun readerBenchmarkMemory(): JSONObject {
    val runtime = Runtime.getRuntime()
    val graphics = runCatching {
        Debug.MemoryInfo().also(Debug::getMemoryInfo).getMemoryStat("summary.graphics")?.toLongOrNull()
    }.getOrNull()?.takeIf { it > 0 }
    return JSONObject().put("javaHeapUsedBytes", runtime.totalMemory() - runtime.freeMemory())
        .put("javaHeapMaxBytes", runtime.maxMemory()).put("nativeHeapAllocatedBytes", Debug.getNativeHeapAllocatedSize())
        .put("graphicsPssKb", graphics ?: JSONObject.NULL)
        .put("graphicsPssUnavailableReason", if (graphics == null) "Not exposed as a positive graphics summary by device" else JSONObject.NULL)
}

/** Walk through several real positions in both directions, changing at edges. */
internal class ReaderBenchmarkDirectionPlanner(private val runLength: Int = 6) {
    private var direction = 1
    private var remaining = runLength
    fun next(canForward: Boolean, canBackward: Boolean): Int? {
        if (!canForward && !canBackward) return null
        if (remaining == 0 || (direction == 1 && !canForward) || (direction == -1 && !canBackward)) {
            direction = -direction
            remaining = runLength
        }
        if (direction == 1 && !canForward) direction = -1
        if (direction == -1 && !canBackward) direction = 1
        remaining--
        return direction
    }
}
