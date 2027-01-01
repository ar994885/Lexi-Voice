package com.example.ui

import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderMode
import com.example.ui.components.BENCHMARK_FAIL_FAST_THRESHOLD
import com.example.ui.components.BENCHMARK_MEASURED_ACTIONS
import com.example.ui.components.BENCHMARK_OVERFLOW_BUCKET_MS
import com.example.ui.components.BENCHMARK_SCHEMA_VERSION
import com.example.ui.components.BenchmarkActionKind
import com.example.ui.components.BenchmarkEnvironment
import com.example.ui.components.BenchmarkFailureTracker
import com.example.ui.components.BenchmarkMemorySnapshot
import com.example.ui.components.BenchmarkMetricBucket
import com.example.ui.components.BenchmarkModeReport
import com.example.ui.components.BenchmarkModeSpec
import com.example.ui.components.BenchmarkModeStatus
import com.example.ui.components.BenchmarkReport
import com.example.ui.components.BenchmarkRestoreEvidence
import com.example.ui.components.BenchmarkStageCollector
import com.example.ui.components.BenchmarkStartCheck
import com.example.ui.components.EffectiveTurnReason
import com.example.ui.components.TurnBackend
import com.example.ui.components.TurnDirection
import com.example.ui.components.TurnIdentity
import com.example.ui.components.TurnOutcome
import com.example.ui.components.TurnTargetKind
import com.example.ui.components.TurnTelemetryRecord
import com.example.ui.components.buildBenchmarkActionPlan
import com.example.ui.components.buildFlowScrollPlan
import com.example.ui.components.canStartBenchmark
import com.example.ui.components.computeJankBudgetMs
import com.example.ui.components.didTelemetryMatchSelectedStyle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderBenchmarkModelTest {

    @Test
    fun restoreRequiresObservedPositionForTheEffectiveRenderer() {
        fun matches(mode: ReaderMode, logical: Boolean, page: Int?, ratio: Float?, scroll: Int?) =
            com.example.ui.components.benchmarkRestorePositionMatches(
                mode, logical, 4, .5f, 100, page, ratio, scroll
            )
        assertFalse(matches(ReaderMode.PAGED, false, null, .5f, 100))
        assertFalse(matches(ReaderMode.PAGED, false, 3, .5f, 100))
        assertTrue(matches(ReaderMode.PAGED, false, 4, null, null))
        assertFalse(matches(ReaderMode.SCROLL, false, 4, .5f, null))
        assertFalse(matches(ReaderMode.SCROLL, false, 4, .5f, 104))
        assertTrue(matches(ReaderMode.SCROLL, false, null, null, 103))
        assertFalse(matches(ReaderMode.PAGED, true, 4, null, 100))
        assertFalse(matches(ReaderMode.SCROLL, true, 4, .51f, 100))
        assertTrue(matches(ReaderMode.PAGED, true, null, .5005f, null))
    }

    @Test
    fun sevenModesMapToRealEnumsAndActionKinds() {
        val specs = BenchmarkModeSpec.entries
        assertEquals(7, specs.size)
        assertEquals(ReaderMode.SCROLL, BenchmarkModeSpec.FLOW.readerMode)
        assertNull(BenchmarkModeSpec.FLOW.pageTurnStyle)
        assertEquals(BenchmarkActionKind.SCROLL_STEP, BenchmarkModeSpec.FLOW.actionKind)

        assertEquals(PageTurnStyle.NONE, BenchmarkModeSpec.PAGED_INSTANT.pageTurnStyle)
        assertEquals(PageTurnStyle.CURL_SHADOW, BenchmarkModeSpec.PAGED_CURL.pageTurnStyle)
        assertEquals(PageTurnStyle.COVER, BenchmarkModeSpec.PAGED_COVER.pageTurnStyle)
        assertEquals(PageTurnStyle.FADE, BenchmarkModeSpec.PAGED_FADE.pageTurnStyle)
        assertEquals(PageTurnStyle.SHIFT, BenchmarkModeSpec.PAGED_SHIFT.pageTurnStyle)
        assertEquals(PageTurnStyle.SLIDE, BenchmarkModeSpec.PAGED_SLIDE.pageTurnStyle)

        specs.filter { it != BenchmarkModeSpec.FLOW }.forEach { spec ->
            assertEquals(ReaderMode.PAGED, spec.readerMode)
            assertEquals(BenchmarkActionKind.PAGED_TURN, spec.actionKind)
        }
    }

    @Test
    fun jankBudgetUsesDisplayRefreshRateWithSafeFallback() {
        assertEquals(1000.0 / 60.0, computeJankBudgetMs(60.0), 0.001)
        assertEquals(1000.0 / 90.0, computeJankBudgetMs(90.0), 0.001)
        assertEquals(1000.0 / 120.0, computeJankBudgetMs(120.0), 0.001)
        assertEquals(1000.0 / 60.0, computeJankBudgetMs(0.0), 0.001)
        assertEquals(1000.0 / 60.0, computeJankBudgetMs(Double.NaN), 0.001)
        assertEquals(1000.0 / 60.0, computeJankBudgetMs(500.0), 0.001)
    }

    @Test
    fun playbackGuardRequiresPausingTtsAndAudiobookBeforeStarting() {
        assertTrue(canStartBenchmark(false, false, false, true) is BenchmarkStartCheck.Allowed)
        assertTrue(canStartBenchmark(true, false, false, true) is BenchmarkStartCheck.Blocked)
        assertTrue(canStartBenchmark(false, true, false, true) is BenchmarkStartCheck.Blocked)
        assertTrue(canStartBenchmark(true, true, false, true) is BenchmarkStartCheck.Blocked)
        assertTrue(canStartBenchmark(false, false, true, true) is BenchmarkStartCheck.Blocked)
        assertTrue(canStartBenchmark(false, false, false, false) is BenchmarkStartCheck.Blocked)
    }

    @Test
    fun emptyMetricBucketSerializesNullPercentilesAndCountsMissedReports() {
        val bucket = BenchmarkMetricBucket(budgetMs = 1000.0 / 120.0)
        bucket.addNs(0L, droppedReports = 2)
        bucket.addNs(-500L, droppedReports = 3)
        val snap = bucket.snapshot()
        assertEquals(0L, snap.samples)
        assertNull(snap.averageMs)
        assertNull(snap.p50UpperMs)
        assertNull(snap.p90UpperMs)
        assertNull(snap.p95UpperMs)
        assertNull(snap.p99UpperMs)
        assertNull(snap.maxMs)
        assertEquals(5L, snap.droppedReports)

        val json = snap.toJson(1000.0 / 120.0)
        assertTrue(json.isNull("p50UpperMs"))
        assertTrue(json.isNull("p95UpperMs"))
        assertTrue(json.isNull("jankPercent"))
        assertEquals(5L, json.getLong("missedReports"))
    }

    @Test
    fun histogramComputesExactPercentilesOverflowAndDynamicBudget() {
        val budget90Hz = computeJankBudgetMs(90.0) // ~11.11 ms
        val bucket = BenchmarkMetricBucket(budgetMs = budget90Hz)
        repeat(90) { bucket.addMs(8.0) }
        repeat(8) { bucket.addMs(14.0) }
        bucket.addMs(32.0)
        bucket.addMs(400.0) // overflow bucket 251

        val snap = bucket.snapshot()
        assertEquals(100L, snap.samples)
        assertEquals(8, snap.p50UpperMs)
        assertEquals(8, snap.p90UpperMs)
        assertEquals(14, snap.p95UpperMs)
        assertEquals(32, snap.p99UpperMs)
        assertEquals(400.0, snap.maxMs!!, 0.001)
        assertEquals(10L, snap.overBudgetCount)
        assertEquals(1L, snap.overflowCount)
    }

    @Test
    fun stageCollectorSeparatesCapturePhaseFromSteadyStateFrames() {
        val collector = BenchmarkStageCollector(budgetMs = 1000.0 / 120.0)
        collector.recordFrame(
            totalNs = 24_000_000L,
            drawNs = 10_000_000L,
            layoutMeasureNs = 2_000_000L,
            animationNs = 1_000_000L,
            syncNs = 3_000_000L,
            commandIssueNs = 4_000_000L,
            swapBuffersNs = 4_000_000L,
            unknownDelayNs = 0L,
            droppedReports = 1,
            isCapturePhase = true
        )
        repeat(3) {
            collector.recordFrame(
                totalNs = 6_000_000L,
                drawNs = 2_000_000L,
                layoutMeasureNs = 0L,
                animationNs = 1_000_000L,
                syncNs = 1_000_000L,
                commandIssueNs = 1_000_000L,
                swapBuffersNs = 1_000_000L,
                unknownDelayNs = 0L,
                droppedReports = 0,
                isCapturePhase = false
            )
        }
        val summary = collector.snapshot()
        assertEquals(4L, summary.totalAll.samples)
        assertEquals(1L, summary.totalCapture.samples)
        assertEquals(3L, summary.totalSteady.samples)
        assertEquals(24, summary.totalCapture.p95UpperMs)
        assertEquals(6, summary.totalSteady.p95UpperMs)
        assertEquals(1L, summary.totalAll.overBudgetCount)
        assertEquals(1L, summary.totalAll.droppedReports)
        assertEquals(0L, summary.unknownDelay.samples)
        assertNull(summary.unknownDelay.p95UpperMs)
    }

    @Test
    fun pagedActionPlanProduces25ValidDirectionalTurnsWithoutBounce() {
        assertTrue(buildBenchmarkActionPlan(totalPages = 1, startPage = 0).isEmpty())

        val plan = buildBenchmarkActionPlan(totalPages = 10, startPage = 2, count = BENCHMARK_MEASURED_ACTIONS)
        assertEquals(25, plan.size)
        var cursor = 2
        val visited = mutableSetOf(cursor)
        for (dir in plan) {
            cursor += dir.delta
            assertTrue("cursor out of bounds: $cursor", cursor in 0..9)
            visited.add(cursor)
        }
        assertTrue(plan.any { it == TurnDirection.NEXT })
        assertTrue(plan.any { it == TurnDirection.PREV })
        assertTrue("must sweep beyond 0<->1 bounce: $visited", visited.size >= 4)
    }

    @Test
    fun flowScrollPlanSweepsForwardAndBackwardWithinChapterBounds() {
        val plan = buildFlowScrollPlan(startRatio = 0.05f, count = BENCHMARK_MEASURED_ACTIONS)
        assertEquals(25, plan.size)
        assertTrue(plan.all { it in 0.05f..0.95f })
        assertTrue(plan.distinct().size >= 5)
    }

    @Test
    fun telemetryStyleMatcherRejectsSilentSlideOrVerticalFallback() {
        val id = TurnIdentity(1L, 1L, 1, 1L, 1)
        val matchedCurl = TurnTelemetryRecord(
            selectedStyle = PageTurnStyle.CURL_SHADOW,
            effectiveStyle = PageTurnStyle.CURL_SHADOW,
            outcome = TurnOutcome.COMMITTED,
            reason = EffectiveTurnReason.APPLIED,
            backend = TurnBackend.NATIVE_BITMAP_COMPOSITOR,
            identity = id,
            targetKind = TurnTargetKind.SAME_CHAPTER,
            direction = TurnDirection.NEXT,
            fromPage = 0,
            toPage = 1
        )
        assertTrue(didTelemetryMatchSelectedStyle(PageTurnStyle.CURL_SHADOW, matchedCurl))

        val silentSlide = matchedCurl.copy(effectiveStyle = PageTurnStyle.SLIDE)
        assertFalse(didTelemetryMatchSelectedStyle(PageTurnStyle.CURL_SHADOW, silentSlide))

        val verticalFallback = matchedCurl.copy(
            effectiveStyle = null,
            outcome = TurnOutcome.UNSUPPORTED,
            reason = EffectiveTurnReason.LOGICAL_SCROLLER_VERTICAL,
            backend = TurnBackend.LOGICAL_SCROLLER_X
        )
        assertFalse(didTelemetryMatchSelectedStyle(PageTurnStyle.CURL_SHADOW, verticalFallback))

        val instantMatched = matchedCurl.copy(
            selectedStyle = PageTurnStyle.NONE,
            effectiveStyle = PageTurnStyle.NONE,
            reason = EffectiveTurnReason.INSTANT_NO_CAPTURE,
            backend = TurnBackend.NATIVE_INSTANT
        )
        assertTrue(didTelemetryMatchSelectedStyle(PageTurnStyle.NONE, instantMatched))
    }

    @Test
    fun versionedJsonReportContainsPartialRestoreAndPrivacyContract() {
        val emptyPct = BenchmarkMetricBucket().snapshot()
        val collector = BenchmarkStageCollector(1000.0 / 120.0)
        val mode = BenchmarkModeReport(
            spec = BenchmarkModeSpec.PAGED_CURL,
            status = BenchmarkModeStatus.UNSUPPORTED,
            statusReason = "LOGICAL_SCROLLER_VERTICAL",
            selectedStyle = PageTurnStyle.CURL_SHADOW.name,
            effectiveStylesObserved = emptyMap(),
            effectiveBackendsObserved = mapOf(TurnBackend.LOGICAL_SCROLLER_X.id to 1),
            styleMatchedAllMeasured = false,
            warmupActionsExcluded = 2,
            measuredActionsRequested = 25,
            committedActions = 0,
            cancelledActions = 0,
            unsupportedActions = 25,
            errorActions = 0,
            timeoutActions = 0,
            forwardActions = 0,
            backwardActions = 0,
            uniquePositionsVisited = 0,
            initialLoadAndSettleMs = 550L,
            baselineIdleFrames = emptyPct,
            frames = collector.snapshot(),
            captureLatencyMs = emptyPct,
            readyLatencyMs = emptyPct,
            turnCompletionLatencyMs = emptyPct,
            memoryBefore = BenchmarkMemorySnapshot(1024L, 4096L, 2048L, null),
            memoryAfter = BenchmarkMemorySnapshot(1100L, 4096L, 2048L, null)
        )
        val report = BenchmarkReport(
            startedAtEpochMs = 1_000L,
            finishedAtEpochMs = 5_000L,
            cancelled = true,
            isPartial = true,
            cancelReason = "Cancelled by user",
            environment = BenchmarkEnvironment(
                appVersion = "0.0.3",
                appVersionCode = 3L,
                androidApi = 36,
                deviceModel = "Test Device",
                webViewPackage = null,
                viewportWidthPx = 1080,
                viewportHeightPx = 2400,
                density = 2.75f,
                refreshRateHz = 120.0,
                refreshRateMeasured = true,
                jankBudgetMs = 1000.0 / 120.0,
                fontSizeSp = 19f,
                lineSpacing = 1.45f,
                horizontalMarginDp = 20,
                condensePercent = 100,
                pageTurnSpeedMs = 300,
                themeMode = "WARM_SEPIA",
                chapterLabel = "chapter_index_0",
                chapterIndex = 0,
                chapterCount = 12
            ),
            restoreEvidence = BenchmarkRestoreEvidence(
                attempted = true,
                restored = true,
                originalMode = "PAGED",
                originalTurnStyle = "CURL_SHADOW",
                originalChapterIndex = 0,
                originalPage = 2,
                originalRatio = 0.25f,
                originalScrollY = 0,
                historyWritesSuppressed = true,
                hapticsAndSoundSuppressed = true
            ),
            modes = listOf(mode)
        )
        val raw = report.toJson()
        val json = JSONObject(raw)
        assertEquals(BENCHMARK_SCHEMA_VERSION, json.getInt("schemaVersion"))
        assertTrue(json.getBoolean("cancelled"))
        assertTrue(json.getBoolean("isPartial"))
        assertEquals(1, json.getJSONArray("modes").length())
        assertEquals("UNSUPPORTED", json.getJSONArray("modes").getJSONObject(0).getString("status"))
        assertEquals("LOGICAL_SCROLLER_VERTICAL", json.getJSONArray("modes").getJSONObject(0).getString("statusReason"))
        assertEquals(2, json.getJSONArray("modes").getJSONObject(0).getInt("warmupActionsExcluded"))
        assertTrue(json.getJSONObject("restoreEvidence").getBoolean("restored"))
        assertTrue(json.getJSONObject("restoreEvidence").getBoolean("historyWritesSuppressed"))
        assertTrue(json.getJSONArray("modes").getJSONObject(0).getJSONObject("memoryBefore").isNull("graphicsPssKb"))
        assertEquals("chapter_index_0", json.getJSONObject("environment").getString("chapterLabel"))
        assertFalse(raw.contains("content://"))
        assertEquals(BENCHMARK_OVERFLOW_BUCKET_MS, 251)
    }

    @Test
    fun overflowPercentileSerializesNullUpperMsWithExplicitOver250Labels() {
        val bucket = BenchmarkMetricBucket(budgetMs = computeJankBudgetMs(60.0))
        repeat(60) { bucket.addMs(8.0) }
        repeat(40) { bucket.addMs(400.0) } // lands in overflow bucket (>250ms), pushing p90/p95/p99 over 250ms

        val json = bucket.snapshot().toJson(computeJankBudgetMs(60.0))
        assertEquals(250, json.getInt("overflowThresholdMs"))
        assertEquals(8, json.getInt("p50UpperMs"))
        assertFalse(json.getBoolean("p50OverflowOver250Ms"))
        assertEquals("<=8 ms", json.getString("p50Label"))

        assertTrue(json.isNull("p95UpperMs"))
        assertTrue(json.getBoolean("p95OverflowOver250Ms"))
        assertEquals(">250 ms", json.getString("p95Label"))

        assertTrue(json.isNull("p99UpperMs"))
        assertTrue(json.getBoolean("p99OverflowOver250Ms"))
        assertEquals(">250 ms", json.getString("p99Label"))
    }

    @Test
    fun failureTrackerHaltsOnRepeatedIdenticalFailuresAndResetsOnSuccessOrDifference() {
        val tracker = BenchmarkFailureTracker(threshold = BENCHMARK_FAIL_FAST_THRESHOLD)
        assertFalse(tracker.recordFailure("TIMEOUT"))
        assertEquals(1, tracker.consecutiveCount)
        assertFalse(tracker.stoppedEarly)

        // Different failure resets streak to 1 instead of triggering fail-fast.
        assertFalse(tracker.recordFailure("ERROR:NOT_DISPLAYED"))
        assertEquals(1, tracker.consecutiveCount)
        assertFalse(tracker.stoppedEarly)

        // Success clears consecutive streak cleanly.
        tracker.recordSuccess()
        assertEquals(0, tracker.consecutiveCount)

        // Repeated identical failures trigger fail-fast immediately at threshold.
        assertFalse(tracker.recordFailure("ERROR:CONTROLLER_BUSY"))
        assertTrue(tracker.recordFailure("ERROR:CONTROLLER_BUSY"))
        assertTrue(tracker.stoppedEarly)
        assertEquals("ERROR:CONTROLLER_BUSY", tracker.failFastSignature)
        assertEquals(BENCHMARK_FAIL_FAST_THRESHOLD, tracker.consecutiveCount)
    }

    @Test
    fun modeReportSerializesStoppedEarlyAttemptedCountAndRejectionReasons() {
        val emptyPct = BenchmarkMetricBucket().snapshot()
        val collector = BenchmarkStageCollector(1000.0 / 60.0)
        val mode = BenchmarkModeReport(
            spec = BenchmarkModeSpec.PAGED_INSTANT,
            status = BenchmarkModeStatus.FAILED,
            statusReason = "FAIL_FAST: ERROR:NOT_DISPLAYED (2 consecutive)",
            selectedStyle = PageTurnStyle.NONE.name,
            effectiveStylesObserved = emptyMap(),
            effectiveBackendsObserved = emptyMap(),
            styleMatchedAllMeasured = false,
            warmupActionsExcluded = 2,
            measuredActionsRequested = 25,
            committedActions = 0,
            cancelledActions = 0,
            unsupportedActions = 0,
            errorActions = 2,
            timeoutActions = 0,
            forwardActions = 2,
            backwardActions = 0,
            uniquePositionsVisited = 0,
            initialLoadAndSettleMs = 400L,
            baselineIdleFrames = emptyPct,
            frames = collector.snapshot(),
            captureLatencyMs = emptyPct,
            readyLatencyMs = emptyPct,
            turnCompletionLatencyMs = emptyPct,
            memoryBefore = null,
            memoryAfter = null,
            measuredActionsAttempted = 2,
            stoppedEarly = true,
            rejectionReasons = mapOf("ERROR:NOT_DISPLAYED" to 2)
        )
        val json = mode.toJson(1000.0 / 60.0)
        assertTrue(json.getBoolean("stoppedEarly"))
        assertEquals(25, json.getInt("measuredActionsRequested"))
        assertEquals(2, json.getInt("measuredActionsAttempted"))
        assertEquals(2, json.getJSONObject("rejectionReasons").getInt("ERROR:NOT_DISPLAYED"))
        assertEquals(0L, json.getJSONObject("latenciesMs").getJSONObject("actionCompletion").getLong("samples"))
    }
}
