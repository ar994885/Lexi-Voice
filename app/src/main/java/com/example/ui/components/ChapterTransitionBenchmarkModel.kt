package com.example.ui.components

import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderMode
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToLong

internal const val CHAPTER_BENCHMARK_SCHEMA_VERSION = 1
internal const val CHAPTER_BENCHMARK_CROSSING_TIMEOUT_MS = 9_000L
internal const val CHAPTER_BENCHMARK_SETTLE_DELAY_MS = 220L
internal const val CHAPTER_BENCHMARK_EDGE_START_MAX_RATIO = 0.06f
internal const val CHAPTER_BENCHMARK_EDGE_END_MIN_RATIO = 0.94f

internal enum class ChapterTransitionDirection(val id: String) {
    FORWARD("FORWARD"),
    BACKWARD("BACKWARD")
}

internal enum class ChapterExpectedEdge(val id: String) {
    START("START"),
    END("END")
}

internal enum class ChapterCacheStatus(val id: String) {
    COLD("COLD"),
    WARM_CACHED("WARM_CACHED"),
    WARM_REOPENED("WARM_REOPENED")
}

internal enum class ChapterContentCategory(val id: String) {
    ORDINARY_TEXT("ORDINARY_TEXT"),
    ILLUSTRATED("ILLUSTRATED"),
    HORIZONTAL_RTL("HORIZONTAL_RTL"),
    ILLUSTRATED_RTL("ILLUSTRATED_RTL"),
    VERTICAL_RL("VERTICAL_RL"),
    VERTICAL_LR("VERTICAL_LR"),
    ILLUSTRATED_VERTICAL("ILLUSTRATED_VERTICAL")
}

internal enum class ChapterFlashReason(val id: String) {
    WRONG_CHAPTER_VISIBLE("WRONG_CHAPTER_VISIBLE"),
    WRONG_EDGE_PROVISIONAL("WRONG_EDGE_PROVISIONAL"),
    BLANK_OR_ZERO_PAGES("BLANK_OR_ZERO_PAGES"),
    BLOCKER_OVER_OLD_PAGE("BLOCKER_OVER_OLD_PAGE"),
    OLD_PAGE_NOT_RETAINED("OLD_PAGE_NOT_RETAINED")
}

internal enum class ChapterCrossingOutcome(val id: String) {
    COMMITTED("COMMITTED"),
    TIMEOUT("TIMEOUT"),
    FAILED("FAILED"),
    CANCELLED("CANCELLED"),
    UNSUPPORTED("UNSUPPORTED")
}

/** Structural lifecycle events emitted by [ReaderChapterSurface] for truthful retention/load timing. */
sealed class ChapterSurfaceEvent {
    abstract val token: Long
    abstract val uptimeMs: Long

    data class BeginLoad(
        override val token: Long,
        override val uptimeMs: Long,
        val retainedPreviousView: Boolean,
        val compositorHeldVisible: Boolean,
        val blockerMessageVisible: Boolean
    ) : ChapterSurfaceEvent()

    data class DocumentAccepted(
        override val token: Long,
        override val uptimeMs: Long
    ) : ChapterSurfaceEvent()

    data class Presented(
        override val token: Long,
        override val uptimeMs: Long,
        val compositorHeldVisible: Boolean
    ) : ChapterSurfaceEvent()

    data class LoadFailed(
        override val token: Long,
        override val uptimeMs: Long,
        val reason: EffectiveTurnReason
    ) : ChapterSurfaceEvent()
}

/** Anonymized metadata emitted by ReaderViewModel when a chapter payload finishes loading. */
internal data class ChapterLoadMeta(
    val requestId: Long,
    val chapterIndex: Int,
    val cacheHit: Boolean,
    val loadDurationMs: Long,
    val imageCount: Int,
    val isRtlDeclared: Boolean,
    val isVerticalRlDeclared: Boolean,
    val isVerticalLrDeclared: Boolean
) {
    val category: ChapterContentCategory
        get() = classifyChapterCategory(
            imageCount = imageCount,
            isRtl = isRtlDeclared,
            isVerticalRl = isVerticalRlDeclared,
            isVerticalLr = isVerticalLrDeclared
        )
}

internal fun classifyChapterCategory(
    imageCount: Int,
    isRtl: Boolean,
    isVerticalRl: Boolean,
    isVerticalLr: Boolean
): ChapterContentCategory {
    val hasImages = imageCount > 0
    val isVertical = isVerticalRl || isVerticalLr
    return when {
        isVertical && hasImages -> ChapterContentCategory.ILLUSTRATED_VERTICAL
        isVerticalRl -> ChapterContentCategory.VERTICAL_RL
        isVerticalLr -> ChapterContentCategory.VERTICAL_LR
        isRtl && hasImages -> ChapterContentCategory.ILLUSTRATED_RTL
        isRtl -> ChapterContentCategory.HORIZONTAL_RTL
        hasImages -> ChapterContentCategory.ILLUSTRATED
        else -> ChapterContentCategory.ORDINARY_TEXT
    }
}

/** Lightweight HTML structural classifier returning counts/booleans only (never retaining text). */
internal fun inspectChapterHtmlStructure(html: String): Triple<Int, Boolean, Pair<Boolean, Boolean>> {
    val imgCount = Regex("""<(?:img|image)\b""", RegexOption.IGNORE_CASE).findAll(html).count()
    val svgCount = Regex("""<svg\b""", RegexOption.IGNORE_CASE).findAll(html).count()
    val rootTagMatch = Regex("""<(?:html|body)\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html)
        .joinToString(" ") { it.value }
    val isRtl = Regex("""\bdir\s*=\s*["']?rtl\b|direction\s*:\s*rtl\b""", RegexOption.IGNORE_CASE)
        .containsMatchIn(rootTagMatch)
    val isVerticalRl = Regex("""writing-mode\s*:\s*vertical-rl\b""", RegexOption.IGNORE_CASE)
        .containsMatchIn(rootTagMatch)
    val isVerticalLr = Regex("""writing-mode\s*:\s*vertical-lr\b""", RegexOption.IGNORE_CASE)
        .containsMatchIn(rootTagMatch)
    return Triple(imgCount + svgCount, isRtl, isVerticalRl to isVerticalLr)
}

/** One planned cross-chapter transition step. */
internal data class ChapterCrossingPlanStep(
    val fromChapterIndex: Int,
    val toChapterIndex: Int,
    val direction: ChapterTransitionDirection,
    val expectedEdge: ChapterExpectedEdge,
    val clearCacheBefore: Boolean,
    val intendedCacheLabel: String
)

/**
 * Builds a deterministic forward + backward, cold + warm chapter-crossing plan from the
 * currently open book without exceeding book bounds.
 *
 * - Books with < 2 chapters return an empty list (reported as UNSUPPORTED).
 * - Books with 2 chapters execute 4 crossings (forward cold, backward warm, forward warm, backward cold).
 * - Books with >= 3 chapters execute 6 crossings spanning 3 chapters (never a single-pair bounce).
 */
internal fun buildChapterCrossingPlan(
    currentChapterIndex: Int,
    chapterCount: Int
): List<ChapterCrossingPlanStep> {
    if (chapterCount < 2) return emptyList()
    val maxIdx = chapterCount - 1
    if (chapterCount == 2) {
        return listOf(
            ChapterCrossingPlanStep(0, 1, ChapterTransitionDirection.FORWARD, ChapterExpectedEdge.START, clearCacheBefore = true, intendedCacheLabel = "COLD"),
            ChapterCrossingPlanStep(1, 0, ChapterTransitionDirection.BACKWARD, ChapterExpectedEdge.END, clearCacheBefore = false, intendedCacheLabel = "WARM"),
            ChapterCrossingPlanStep(0, 1, ChapterTransitionDirection.FORWARD, ChapterExpectedEdge.START, clearCacheBefore = false, intendedCacheLabel = "WARM"),
            ChapterCrossingPlanStep(1, 0, ChapterTransitionDirection.BACKWARD, ChapterExpectedEdge.END, clearCacheBefore = true, intendedCacheLabel = "COLD")
        )
    }
    val base = currentChapterIndex.coerceIn(0, maxIdx - 2)
    val c0 = base
    val c1 = base + 1
    val c2 = base + 2
    return listOf(
        ChapterCrossingPlanStep(c0, c1, ChapterTransitionDirection.FORWARD, ChapterExpectedEdge.START, clearCacheBefore = true, intendedCacheLabel = "COLD"),
        ChapterCrossingPlanStep(c1, c2, ChapterTransitionDirection.FORWARD, ChapterExpectedEdge.START, clearCacheBefore = true, intendedCacheLabel = "COLD"),
        ChapterCrossingPlanStep(c2, c1, ChapterTransitionDirection.BACKWARD, ChapterExpectedEdge.END, clearCacheBefore = false, intendedCacheLabel = "WARM"),
        ChapterCrossingPlanStep(c1, c0, ChapterTransitionDirection.BACKWARD, ChapterExpectedEdge.END, clearCacheBefore = false, intendedCacheLabel = "WARM"),
        ChapterCrossingPlanStep(c0, c1, ChapterTransitionDirection.FORWARD, ChapterExpectedEdge.START, clearCacheBefore = false, intendedCacheLabel = "WARM"),
        ChapterCrossingPlanStep(c1, c0, ChapterTransitionDirection.BACKWARD, ChapterExpectedEdge.END, clearCacheBefore = true, intendedCacheLabel = "COLD")
    )
}

/** Verifies whether the settled destination position matches the expected chapter edge. */
internal fun matchesExpectedChapterEdge(
    expectedEdge: ChapterExpectedEdge,
    isPaged: Boolean,
    isLogicalScrollerX: Boolean,
    page: Int,
    totalPages: Int,
    ratio: Float
): Boolean {
    val safeRatio = ratio.coerceIn(0f, 1f)
    if (isLogicalScrollerX) {
        return when (expectedEdge) {
            ChapterExpectedEdge.START -> safeRatio <= CHAPTER_BENCHMARK_EDGE_START_MAX_RATIO
            ChapterExpectedEdge.END -> safeRatio >= CHAPTER_BENCHMARK_EDGE_END_MIN_RATIO
        }
    }
    if (isPaged) {
        val last = (totalPages - 1).coerceAtLeast(0)
        return when (expectedEdge) {
            ChapterExpectedEdge.START -> page == 0 || safeRatio <= CHAPTER_BENCHMARK_EDGE_START_MAX_RATIO
            ChapterExpectedEdge.END -> (totalPages >= 1 && page == last) || safeRatio >= CHAPTER_BENCHMARK_EDGE_END_MIN_RATIO
        }
    }
    return when (expectedEdge) {
        ChapterExpectedEdge.START -> safeRatio <= CHAPTER_BENCHMARK_EDGE_START_MAX_RATIO
        ChapterExpectedEdge.END -> safeRatio >= CHAPTER_BENCHMARK_EDGE_END_MIN_RATIO
    }
}

/** Detects whether an intermediate sample observed during a crossing represents a wrong-edge flash. */
internal fun isWrongEdgeFlash(
    expectedEdge: ChapterExpectedEdge,
    isPaged: Boolean,
    isLogicalScrollerX: Boolean,
    page: Int,
    totalPages: Int,
    ratio: Float
): Boolean {
    val safeRatio = ratio.coerceIn(0f, 1f)
    if (totalPages <= 1 && isPaged && !isLogicalScrollerX) return false
    return when (expectedEdge) {
        ChapterExpectedEdge.END -> {
            // Briefly showing the very start of the chapter when entering at END is a wrong-end flash.
            if (isLogicalScrollerX || !isPaged) safeRatio <= CHAPTER_BENCHMARK_EDGE_START_MAX_RATIO
            else page == 0 && safeRatio <= CHAPTER_BENCHMARK_EDGE_START_MAX_RATIO
        }
        ChapterExpectedEdge.START -> {
            // Briefly showing the very end of the chapter when entering at START is a wrong-end flash.
            if (isLogicalScrollerX || !isPaged) safeRatio >= CHAPTER_BENCHMARK_EDGE_END_MIN_RATIO
            else page == (totalPages - 1).coerceAtLeast(1) && safeRatio >= CHAPTER_BENCHMARK_EDGE_END_MIN_RATIO
        }
    }
}

/** Full telemetry record for one measured chapter crossing. */
internal data class ChapterCrossingRecord(
    val crossingIndex: Int,
    val fromChapterIndex: Int,
    val toChapterIndex: Int,
    val direction: ChapterTransitionDirection,
    val expectedEdge: ChapterExpectedEdge,
    val cacheStatus: ChapterCacheStatus,
    val destinationCategory: ChapterContentCategory?,
    val destinationImageCount: Int?,
    val destinationAxis: String,
    val outcome: ChapterCrossingOutcome,
    val reason: String,
    val selectedStyle: String?,
    val effectiveStyle: String?,
    val effectiveBackend: String,
    val animationExercised: Boolean,
    val retainedPreviousView: Boolean,
    val compositorHeldDuringLoad: Boolean,
    val blockerMessageShownOverOldPage: Boolean,
    val dataLoadMs: Long?,
    val surfaceLoadToAcceptMs: Long?,
    val surfaceAcceptToPresentMs: Long?,
    val totalTransitionMs: Long?,
    val settledPage: Int?,
    val settledTotalPages: Int?,
    val settledRatio: Float?,
    val startMarkerVisible: Boolean,
    val endMarkerVisible: Boolean,
    val edgeMatched: Boolean,
    val incorrectPageFlashCount: Int,
    val flashReasons: List<String>,
    val framesOverBudget: Long,
    val totalFrames: Long,
    val missedFrameReports: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("crossingIndex", crossingIndex)
        put("fromChapterIndex", fromChapterIndex)
        put("toChapterIndex", toChapterIndex)
        put("direction", direction.id)
        put("expectedEdge", expectedEdge.id)
        put("cacheStatus", cacheStatus.id)
        put("destinationCategory", destinationCategory?.id ?: JSONObject.NULL)
        put("destinationImageCount", destinationImageCount ?: JSONObject.NULL)
        put("destinationAxis", destinationAxis)
        put("outcome", outcome.id)
        put("reason", reason)
        put("selectedStyle", selectedStyle ?: JSONObject.NULL)
        put("effectiveStyle", effectiveStyle ?: JSONObject.NULL)
        put("effectiveBackend", effectiveBackend)
        put("animationExercised", animationExercised)
        put("oldPageRetention", JSONObject().apply {
            put("retainedPreviousView", retainedPreviousView)
            put("compositorHeldDuringLoad", compositorHeldDuringLoad)
            put("blockerMessageShownOverOldPage", blockerMessageShownOverOldPage)
        })
        put("timingsMs", JSONObject().apply {
            put("dataLoad", dataLoadMs ?: JSONObject.NULL)
            put("surfaceLoadToAccept", surfaceLoadToAcceptMs ?: JSONObject.NULL)
            put("surfaceAcceptToPresent", surfaceAcceptToPresentMs ?: JSONObject.NULL)
            put("totalTransition", totalTransitionMs ?: JSONObject.NULL)
        })
        put("visiblePosition", JSONObject().apply {
            put("settledPage", settledPage ?: JSONObject.NULL)
            put("settledTotalPages", settledTotalPages ?: JSONObject.NULL)
            put("settledRatio", settledRatio?.toDouble()?.round4() ?: JSONObject.NULL)
            put("startMarkerVisible", startMarkerVisible)
            put("endMarkerVisible", endMarkerVisible)
            put("edgeMatched", edgeMatched)
        })
        put("flashes", JSONObject().apply {
            put("incorrectPageFlashCount", incorrectPageFlashCount)
            put("reasons", JSONArray().apply { flashReasons.forEach { put(it) } })
        })
        put("frames", JSONObject().apply {
            put("total", totalFrames)
            put("overBudget", framesOverBudget)
            put("missedReports", missedFrameReports)
        })
    }
}

internal data class ChapterTransitionModeReport(
    val spec: BenchmarkModeSpec,
    val status: BenchmarkModeStatus,
    val statusReason: String,
    val selectedStyle: String?,
    val effectiveStylesObserved: Map<String, Int>,
    val effectiveBackendsObserved: Map<String, Int>,
    val crossingsAttempted: Int,
    val crossingsCommitted: Int,
    val crossingsFailed: Int,
    val crossingsTimedOut: Int,
    val crossingsUnsupported: Int,
    val forwardCount: Int,
    val backwardCount: Int,
    val coldCount: Int,
    val warmCount: Int,
    val oldPageRetainedCount: Int,
    val blockerOverOldPageCount: Int,
    val edgeMatches: Int,
    val incorrectPageFlashTotal: Int,
    val categoriesObserved: Map<String, Int>,
    val coldTransitionLatencyMs: BenchmarkPercentileSummary,
    val warmTransitionLatencyMs: BenchmarkPercentileSummary,
    val forwardTransitionLatencyMs: BenchmarkPercentileSummary,
    val backwardTransitionLatencyMs: BenchmarkPercentileSummary,
    val dataLoadLatencyMs: BenchmarkPercentileSummary,
    val destinationReadyLatencyMs: BenchmarkPercentileSummary,
    val frames: BenchmarkStageSummary,
    val memoryBefore: BenchmarkMemorySnapshot?,
    val memoryAfter: BenchmarkMemorySnapshot?,
    val crossings: List<ChapterCrossingRecord>,
    val stoppedEarly: Boolean = false
) {
    fun toJson(budgetMs: Double): JSONObject = JSONObject().apply {
        put("modeId", spec.id)
        put("label", spec.label)
        put("readerMode", spec.readerMode.name)
        put("actionKind", "CHAPTER_TRANSITION")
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
        put("summaryCounts", JSONObject().apply {
            put("crossingsAttempted", crossingsAttempted)
            put("crossingsCommitted", crossingsCommitted)
            put("crossingsFailed", crossingsFailed)
            put("crossingsTimedOut", crossingsTimedOut)
            put("crossingsUnsupported", crossingsUnsupported)
            put("forward", forwardCount)
            put("backward", backwardCount)
            put("cold", coldCount)
            put("warm", warmCount)
            put("oldPageRetained", oldPageRetainedCount)
            put("blockerOverOldPage", blockerOverOldPageCount)
            put("edgeMatches", edgeMatches)
            put("incorrectPageFlashTotal", incorrectPageFlashTotal)
        })
        put("categoriesObserved", JSONObject().apply {
            categoriesObserved.forEach { (k, v) -> put(k, v) }
        })
        put("latenciesMs", JSONObject().apply {
            put("coldTransition", coldTransitionLatencyMs.toJson())
            put("warmTransition", warmTransitionLatencyMs.toJson())
            put("forwardTransition", forwardTransitionLatencyMs.toJson())
            put("backwardTransition", backwardTransitionLatencyMs.toJson())
            put("dataLoad", dataLoadLatencyMs.toJson())
            put("destinationReady", destinationReadyLatencyMs.toJson())
        })
        put("frameMetrics", frames.toJson(budgetMs))
        put("memoryBefore", memoryBefore?.toJson() ?: JSONObject.NULL)
        put("memoryAfter", memoryAfter?.toJson() ?: JSONObject.NULL)
        put("crossings", JSONArray().apply {
            crossings.forEach { put(it.toJson()) }
        })
    }
}

internal data class ChapterTransitionBenchmarkReport(
    val schemaVersion: Int = CHAPTER_BENCHMARK_SCHEMA_VERSION,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long,
    val cancelled: Boolean,
    val isPartial: Boolean,
    val cancelReason: String?,
    val environment: BenchmarkEnvironment,
    val restoreEvidence: BenchmarkRestoreEvidence,
    val coverageSummary: Map<String, String>,
    val modes: List<ChapterTransitionModeReport>
) {
    fun toJson(): String = JSONObject().apply {
        put("benchmarkKind", "CHAPTER_TRANSITIONS")
        put("schemaVersion", schemaVersion)
        put("separateFromWithinChapterBenchmark", true)
        put("source", "Android Window.FrameMetrics + ReaderChapterSurface lifecycle")
        put("note", "Measures direct chapter selection/loading, cold vs warm cache, old-page retention, destination readiness, reported START/END edge matching and Window frame jank. Does not dispatch real edge pulls or page-turn animations; telemetry does not prove visible flashes or their absence. Kept strictly separate from within-chapter benchmark results. No book text, paths, URIs, or secrets included.")
        put("startedAtEpochMs", startedAtEpochMs)
        put("finishedAtEpochMs", finishedAtEpochMs)
        put("durationMs", max(0L, finishedAtEpochMs - startedAtEpochMs))
        put("cancelled", cancelled)
        put("isPartial", isPartial)
        put("cancelReason", cancelReason ?: JSONObject.NULL)
        put("modesCompleted", modes.count { it.status == BenchmarkModeStatus.COMPLETED })
        put("modesTotal", BenchmarkModeSpec.entries.size)
        put("coverageSummary", JSONObject().apply {
            coverageSummary.forEach { (k, v) -> put(k, v) }
        })
        put("environment", environment.toJson())
        put("restoreEvidence", restoreEvidence.toJson())
        put("modes", JSONArray().apply {
            modes.forEach { put(it.toJson(environment.jankBudgetMs)) }
        })
    }.toString(2)
}

/** Builds an explicit content-category coverage map so missing categories are never silently assumed tested. */
internal fun buildChapterCoverageSummary(modes: List<ChapterTransitionModeReport>): Map<String, String> {
    val allObserved = linkedSetOf<String>()
    modes.forEach { allObserved.addAll(it.categoriesObserved.keys) }
    val hasOrdinary = ChapterContentCategory.ORDINARY_TEXT.id in allObserved
    val hasIllustrated = allObserved.any { it.contains("ILLUSTRATED") }
    val hasRtl = allObserved.any { it.contains("RTL") && !it.contains("VERTICAL") }
    val hasVertical = allObserved.any { it.contains("VERTICAL") }
    return linkedMapOf(
        "ordinaryText" to if (hasOrdinary) "TESTED" else "NOT_PRESENT_IN_SAMPLED_CHAPTERS",
        "illustrated" to if (hasIllustrated) "TESTED" else "NOT_PRESENT_IN_SAMPLED_CHAPTERS",
        "horizontalRtl" to if (hasRtl) "TESTED" else "NOT_PRESENT_IN_SAMPLED_CHAPTERS",
        "vertical" to if (hasVertical) "TESTED" else "NOT_PRESENT_IN_SAMPLED_CHAPTERS"
    )
}

private fun Double.round4(): Double = (this * 10000.0).roundToLong() / 10000.0
