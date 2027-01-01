package com.example.ui

import com.example.data.prefs.ReaderMode
import com.example.ui.components.BenchmarkEnvironment
import com.example.ui.components.BenchmarkMetricBucket
import com.example.ui.components.BenchmarkModeSpec
import com.example.ui.components.BenchmarkModeStatus
import com.example.ui.components.BenchmarkRestoreEvidence
import com.example.ui.components.BenchmarkStageCollector
import com.example.ui.components.CHAPTER_BENCHMARK_SCHEMA_VERSION
import com.example.ui.components.ChapterCacheStatus
import com.example.ui.components.ChapterContentCategory
import com.example.ui.components.ChapterCrossingOutcome
import com.example.ui.components.ChapterCrossingRecord
import com.example.ui.components.ChapterExpectedEdge
import com.example.ui.components.ChapterTransitionBenchmarkReport
import com.example.ui.components.ChapterTransitionDirection
import com.example.ui.components.ChapterTransitionModeReport
import com.example.ui.components.buildChapterCoverageSummary
import com.example.ui.components.buildChapterCrossingPlan
import com.example.ui.components.classifyChapterCategory
import com.example.ui.components.inspectChapterHtmlStructure
import com.example.ui.components.isWrongEdgeFlash
import com.example.ui.components.matchesExpectedChapterEdge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterTransitionBenchmarkModelTest {

    @Test
    fun inspectAndClassifyChapterCategories_coversTextIllustratedRtlAndVertical_withoutLeakingText() {
        val plain = inspectChapterHtmlStructure("<html><body><p>Secret chapter sentence here</p></body></html>")
        assertEquals(0, plain.first)
        assertFalse(plain.second)
        assertEquals(false to false, plain.third)
        assertEquals(
            ChapterContentCategory.ORDINARY_TEXT,
            classifyChapterCategory(plain.first, plain.second, plain.third.first, plain.third.second)
        )

        val illustrated = inspectChapterHtmlStructure(
            "<html><body><img src='a.png'/><svg><rect/></svg><p>Caption</p></body></html>"
        )
        assertEquals(2, illustrated.first)
        assertEquals(
            ChapterContentCategory.ILLUSTRATED,
            classifyChapterCategory(illustrated.first, illustrated.second, illustrated.third.first, illustrated.third.second)
        )

        val rtl = inspectChapterHtmlStructure("<html dir='rtl'><body><p>RTL text</p></body></html>")
        assertTrue(rtl.second)
        assertEquals(
            ChapterContentCategory.HORIZONTAL_RTL,
            classifyChapterCategory(rtl.first, rtl.second, rtl.third.first, rtl.third.second)
        )

        val illustratedRtl = inspectChapterHtmlStructure(
            "<html style='direction: rtl'><body><img src='x.jpg'/></body></html>"
        )
        assertEquals(
            ChapterContentCategory.ILLUSTRATED_RTL,
            classifyChapterCategory(illustratedRtl.first, illustratedRtl.second, illustratedRtl.third.first, illustratedRtl.third.second)
        )

        val verticalRl = inspectChapterHtmlStructure(
            "<html><body style='writing-mode: vertical-rl'><p>JP</p></body></html>"
        )
        assertEquals(
            ChapterContentCategory.VERTICAL_RL,
            classifyChapterCategory(verticalRl.first, verticalRl.second, verticalRl.third.first, verticalRl.third.second)
        )

        val verticalLr = inspectChapterHtmlStructure(
            "<html style='writing-mode: vertical-lr'><body><p>MN</p></body></html>"
        )
        assertEquals(
            ChapterContentCategory.VERTICAL_LR,
            classifyChapterCategory(verticalLr.first, verticalLr.second, verticalLr.third.first, verticalLr.third.second)
        )

        val illustratedVertical = inspectChapterHtmlStructure(
            "<html style='writing-mode: vertical-rl'><body><image href='p.png'/></body></html>"
        )
        assertEquals(
            ChapterContentCategory.ILLUSTRATED_VERTICAL,
            classifyChapterCategory(
                illustratedVertical.first,
                illustratedVertical.second,
                illustratedVertical.third.first,
                illustratedVertical.third.second
            )
        )
    }

    @Test
    fun buildChapterCrossingPlan_handlesBookSizesAndClampsBounds() {
        assertTrue(buildChapterCrossingPlan(currentChapterIndex = 0, chapterCount = 0).isEmpty())
        assertTrue(buildChapterCrossingPlan(currentChapterIndex = 0, chapterCount = 1).isEmpty())

        val twoChapter = buildChapterCrossingPlan(currentChapterIndex = 1, chapterCount = 2)
        assertEquals(4, twoChapter.size)
        assertTrue(twoChapter.all { it.fromChapterIndex in 0..1 && it.toChapterIndex in 0..1 })
        assertTrue(twoChapter.any { it.direction == ChapterTransitionDirection.FORWARD && it.expectedEdge == ChapterExpectedEdge.START })
        assertTrue(twoChapter.any { it.direction == ChapterTransitionDirection.BACKWARD && it.expectedEdge == ChapterExpectedEdge.END })
        assertTrue(twoChapter.any { it.clearCacheBefore })
        assertTrue(twoChapter.any { !it.clearCacheBefore })

        val multiChapter = buildChapterCrossingPlan(currentChapterIndex = 9, chapterCount = 10)
        assertEquals(6, multiChapter.size)
        assertTrue(multiChapter.all { it.fromChapterIndex in 7..9 && it.toChapterIndex in 7..9 })
        assertEquals(setOf(7, 8, 9), multiChapter.flatMap { listOf(it.fromChapterIndex, it.toChapterIndex) }.toSet())
        assertEquals(3, multiChapter.count { it.direction == ChapterTransitionDirection.FORWARD })
        assertEquals(3, multiChapter.count { it.direction == ChapterTransitionDirection.BACKWARD })
        assertEquals(3, multiChapter.count { it.clearCacheBefore })
        assertEquals(3, multiChapter.count { !it.clearCacheBefore })
    }

    @Test
    fun matchesExpectedChapterEdge_andDetectsWrongEdgeFlash_acrossModes() {
        // Paged horizontal
        assertTrue(matchesExpectedChapterEdge(ChapterExpectedEdge.START, isPaged = true, isLogicalScrollerX = false, page = 0, totalPages = 5, ratio = 0f))
        assertFalse(matchesExpectedChapterEdge(ChapterExpectedEdge.START, isPaged = true, isLogicalScrollerX = false, page = 4, totalPages = 5, ratio = 1f))
        assertTrue(matchesExpectedChapterEdge(ChapterExpectedEdge.END, isPaged = true, isLogicalScrollerX = false, page = 4, totalPages = 5, ratio = 1f))
        assertFalse(matchesExpectedChapterEdge(ChapterExpectedEdge.END, isPaged = true, isLogicalScrollerX = false, page = 0, totalPages = 5, ratio = 0f))

        assertTrue(isWrongEdgeFlash(ChapterExpectedEdge.END, isPaged = true, isLogicalScrollerX = false, page = 0, totalPages = 5, ratio = 0f))
        assertFalse(isWrongEdgeFlash(ChapterExpectedEdge.END, isPaged = true, isLogicalScrollerX = false, page = 4, totalPages = 5, ratio = 1f))
        assertTrue(isWrongEdgeFlash(ChapterExpectedEdge.START, isPaged = true, isLogicalScrollerX = false, page = 4, totalPages = 5, ratio = 1f))
        assertFalse(isWrongEdgeFlash(ChapterExpectedEdge.START, isPaged = true, isLogicalScrollerX = false, page = 0, totalPages = 5, ratio = 0f))
        // Single-page chapter cannot flash the opposite edge in Paged mode
        assertFalse(isWrongEdgeFlash(ChapterExpectedEdge.END, isPaged = true, isLogicalScrollerX = false, page = 0, totalPages = 1, ratio = 0f))

        // Flow
        assertTrue(matchesExpectedChapterEdge(ChapterExpectedEdge.START, isPaged = false, isLogicalScrollerX = false, page = 0, totalPages = 1, ratio = 0.02f))
        assertTrue(matchesExpectedChapterEdge(ChapterExpectedEdge.END, isPaged = false, isLogicalScrollerX = false, page = 0, totalPages = 1, ratio = 0.98f))
        assertTrue(isWrongEdgeFlash(ChapterExpectedEdge.END, isPaged = false, isLogicalScrollerX = false, page = 0, totalPages = 1, ratio = 0.0f))

        // Logical vertical scroller X
        assertTrue(matchesExpectedChapterEdge(ChapterExpectedEdge.START, isPaged = false, isLogicalScrollerX = true, page = 0, totalPages = 1, ratio = 0.01f))
        assertTrue(matchesExpectedChapterEdge(ChapterExpectedEdge.END, isPaged = false, isLogicalScrollerX = true, page = 0, totalPages = 1, ratio = 0.99f))
        assertTrue(isWrongEdgeFlash(ChapterExpectedEdge.START, isPaged = false, isLogicalScrollerX = true, page = 0, totalPages = 1, ratio = 0.99f))
    }

    @Test
    fun buildChapterCoverageSummary_marksMissingCategoriesExplicitly_andCountsIllustratedVertical() {
        val sampleMode = sampleModeReport(
            categories = mapOf(ChapterContentCategory.ILLUSTRATED_VERTICAL.id to 2)
        )
        val coverage = buildChapterCoverageSummary(listOf(sampleMode))
        assertEquals("NOT_PRESENT_IN_SAMPLED_CHAPTERS", coverage["ordinaryText"])
        assertEquals("TESTED", coverage["illustrated"])
        assertEquals("NOT_PRESENT_IN_SAMPLED_CHAPTERS", coverage["horizontalRtl"])
        assertEquals("TESTED", coverage["vertical"])

        val rtlMode = sampleModeReport(
            categories = mapOf(
                ChapterContentCategory.ORDINARY_TEXT.id to 1,
                ChapterContentCategory.HORIZONTAL_RTL.id to 1
            )
        )
        val combined = buildChapterCoverageSummary(listOf(sampleMode, rtlMode))
        assertEquals("TESTED", combined["ordinaryText"])
        assertEquals("TESTED", combined["illustrated"])
        assertEquals("TESTED", combined["horizontalRtl"])
        assertEquals("TESTED", combined["vertical"])
    }

    @Test
    fun chapterTransitionReportJson_isStrictlySeparateAndExcludesEmptyLatenciesAndBookText() {
        val mode = sampleModeReport(
            categories = mapOf(
                ChapterContentCategory.ORDINARY_TEXT.id to 1,
                ChapterContentCategory.ILLUSTRATED.id to 1
            )
        )
        val report = ChapterTransitionBenchmarkReport(
            startedAtEpochMs = 1_000L,
            finishedAtEpochMs = 4_500L,
            cancelled = true,
            isPartial = true,
            cancelReason = "User cancelled",
            environment = BenchmarkEnvironment(
                appVersion = "1.0.0",
                appVersionCode = 1L,
                androidApi = 34,
                deviceModel = "TestDevice",
                webViewPackage = "com.google.android.webview",
                viewportWidthPx = 1080,
                viewportHeightPx = 2400,
                density = 2.75f,
                refreshRateHz = 60.0,
                refreshRateMeasured = true,
                jankBudgetMs = 16.667,
                fontSizeSp = 18f,
                lineSpacing = 1.4f,
                horizontalMarginDp = 16,
                condensePercent = 100,
                pageTurnSpeedMs = 260,
                themeMode = "DARK",
                chapterLabel = "Chapter 3",
                chapterIndex = 2,
                chapterCount = 12
            ),
            restoreEvidence = BenchmarkRestoreEvidence(
                attempted = true,
                restored = true,
                originalMode = ReaderMode.SCROLL.name,
                originalTurnStyle = "CURL_SHADOW",
                originalChapterIndex = 2,
                originalPage = 0,
                originalRatio = 0.25f,
                originalScrollY = 0,
                historyWritesSuppressed = true,
                hapticsAndSoundSuppressed = true
            ),
            coverageSummary = buildChapterCoverageSummary(listOf(mode)),
            modes = listOf(mode)
        )

        val raw = report.toJson()
        val json = JSONObject(raw)
        assertEquals("CHAPTER_TRANSITIONS", json.getString("benchmarkKind"))
        assertEquals(CHAPTER_BENCHMARK_SCHEMA_VERSION, json.getInt("schemaVersion"))
        assertTrue(json.getBoolean("separateFromWithinChapterBenchmark"))
        assertTrue(json.getBoolean("cancelled"))
        assertTrue(json.getBoolean("isPartial"))
        assertEquals("User cancelled", json.getString("cancelReason"))
        assertEquals(3500L, json.getLong("durationMs"))

        val coverage = json.getJSONObject("coverageSummary")
        assertEquals("TESTED", coverage.getString("ordinaryText"))
        assertEquals("TESTED", coverage.getString("illustrated"))
        assertEquals("NOT_PRESENT_IN_SAMPLED_CHAPTERS", coverage.getString("horizontalRtl"))
        assertEquals("NOT_PRESENT_IN_SAMPLED_CHAPTERS", coverage.getString("vertical"))

        val modeJson = json.getJSONArray("modes").getJSONObject(0)
        assertEquals("CHAPTER_TRANSITION", modeJson.getString("actionKind"))
        assertEquals(1, modeJson.getJSONObject("summaryCounts").getInt("oldPageRetained"))
        assertEquals(0, modeJson.getJSONObject("summaryCounts").getInt("blockerOverOldPage"))
        assertEquals(1, modeJson.getJSONObject("summaryCounts").getInt("edgeMatches"))
        assertEquals(0, modeJson.getJSONObject("summaryCounts").getInt("incorrectPageFlashTotal"))

        // Empty percentile summary emits null averageMs/p50UpperMs/p95UpperMs (not fake zeros).
        val warmLatency = modeJson.getJSONObject("latenciesMs").getJSONObject("warmTransition")
        assertTrue(warmLatency.isNull("averageMs"))
        assertTrue(warmLatency.isNull("p50UpperMs"))
        assertTrue(warmLatency.isNull("p95UpperMs"))

        // Overflow (>250ms) is explicitly flagged while keeping measured averageMs intact.
        val coldLatency = modeJson.getJSONObject("latenciesMs").getJSONObject("coldTransition")
        assertEquals(420.0, coldLatency.getDouble("averageMs"), 0.01)
        assertTrue(coldLatency.getBoolean("p50OverflowOver250Ms"))
        assertTrue(coldLatency.isNull("p50UpperMs"))

        val crossingJson = modeJson.getJSONArray("crossings").getJSONObject(0)
        assertEquals("COLD", crossingJson.getString("cacheStatus"))
        assertEquals("FORWARD", crossingJson.getString("direction"))
        assertEquals("START", crossingJson.getString("expectedEdge"))
        assertTrue(crossingJson.getJSONObject("visiblePosition").getBoolean("startMarkerVisible"))
        assertFalse(crossingJson.getJSONObject("visiblePosition").getBoolean("endMarkerVisible"))
        assertFalse(raw.contains("content://"))
        assertFalse(raw.contains("file://"))
    }

    private fun sampleModeReport(categories: Map<String, Int>): ChapterTransitionModeReport {
        val emptyLatency = BenchmarkMetricBucket().snapshot()
        val coldLatency = BenchmarkMetricBucket().apply { addMs(420.0) }.snapshot()
        val dataLatency = BenchmarkMetricBucket().apply { addMs(180.0) }.snapshot()
        val readyLatency = BenchmarkMetricBucket().apply { addMs(240.0) }.snapshot()
        val emptyStage = BenchmarkStageCollector(16.667).snapshot()
        return ChapterTransitionModeReport(
            spec = BenchmarkModeSpec.FLOW,
            status = BenchmarkModeStatus.COMPLETED,
            statusReason = "OK",
            selectedStyle = null,
            effectiveStylesObserved = emptyMap(),
            effectiveBackendsObserved = mapOf("FLOW_SCROLL" to 1),
            crossingsAttempted = 1,
            crossingsCommitted = 1,
            crossingsFailed = 0,
            crossingsTimedOut = 0,
            crossingsUnsupported = 0,
            forwardCount = 1,
            backwardCount = 0,
            coldCount = 1,
            warmCount = 0,
            oldPageRetainedCount = 1,
            blockerOverOldPageCount = 0,
            edgeMatches = 1,
            incorrectPageFlashTotal = 0,
            categoriesObserved = categories,
            coldTransitionLatencyMs = coldLatency,
            warmTransitionLatencyMs = emptyLatency,
            forwardTransitionLatencyMs = coldLatency,
            backwardTransitionLatencyMs = emptyLatency,
            dataLoadLatencyMs = dataLatency,
            destinationReadyLatencyMs = readyLatency,
            frames = emptyStage,
            memoryBefore = null,
            memoryAfter = null,
            crossings = listOf(
                ChapterCrossingRecord(
                    crossingIndex = 0,
                    fromChapterIndex = 2,
                    toChapterIndex = 3,
                    direction = ChapterTransitionDirection.FORWARD,
                    expectedEdge = ChapterExpectedEdge.START,
                    cacheStatus = ChapterCacheStatus.COLD,
                    destinationCategory = ChapterContentCategory.ORDINARY_TEXT,
                    destinationImageCount = 0,
                    destinationAxis = "FLOW_Y",
                    outcome = ChapterCrossingOutcome.COMMITTED,
                    reason = "OK",
                    selectedStyle = null,
                    effectiveStyle = null,
                    effectiveBackend = "FLOW_SCROLL",
                    animationExercised = false,
                    retainedPreviousView = true,
                    compositorHeldDuringLoad = false,
                    blockerMessageShownOverOldPage = false,
                    dataLoadMs = 180L,
                    surfaceLoadToAcceptMs = 120L,
                    surfaceAcceptToPresentMs = 120L,
                    totalTransitionMs = 420L,
                    settledPage = 0,
                    settledTotalPages = 1,
                    settledRatio = 0.0f,
                    startMarkerVisible = true,
                    endMarkerVisible = false,
                    edgeMatched = true,
                    incorrectPageFlashCount = 0,
                    flashReasons = emptyList(),
                    framesOverBudget = 0L,
                    totalFrames = 12L,
                    missedFrameReports = 0L
                )
            )
        )
    }
}
