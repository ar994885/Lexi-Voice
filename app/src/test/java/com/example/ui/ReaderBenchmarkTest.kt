package com.example.ui

import com.example.ui.components.ReaderBenchmarkDirectionPlanner
import com.example.ui.components.ReaderBenchmarkSamples
import com.example.ui.components.ReaderBenchmarkModes
import com.example.ui.components.buildFlowPageStepScript
import org.junit.Assert.*
import org.junit.Test

class ReaderBenchmarkTest {
    @Test fun sevenRealModesAndStableOrder() {
        assertEquals(listOf("FLOW", "PAGED_INSTANT", "PAGED_CURL", "PAGED_COVER",
            "PAGED_FADE", "PAGED_SHIFT", "PAGED_SLIDE"), ReaderBenchmarkModes.map { it.id })
        assertEquals(listOf(null, "NONE", "CURL_SHADOW", "COVER", "FADE", "SHIFT", "SLIDE"),
            ReaderBenchmarkModes.map { it.style?.name })
    }

    @Test fun actionDirectionsTravelAcrossSeveralRealPositionsAndNeverCrossBoundary() {
        val planner = ReaderBenchmarkDirectionPlanner()
        var page = 0
        val visited = mutableSetOf(page)
        val directions = mutableSetOf<Int>()
        repeat(27) {
            val direction = planner.next(page < 7, page > 0)!!
            page += direction
            assertTrue(page in 0..7)
            directions.add(direction)
            visited.add(page)
        }
        assertEquals(setOf(-1, 1), directions)
        assertTrue(visited.size >= 5)
        assertNull(planner.next(false, false))
    }

    @Test fun histogramOverflowNeverLiesAboutPercentileAndKeepsActualMaximum() {
        val samples = ReaderBenchmarkSamples(frameBudgetMs = 1000.0 / 120)
        repeat(95) { samples.add(8.0) }
        repeat(4) { samples.add(12.0) }
        samples.add(701.3, 2)
        val report = samples.json()
        assertEquals(100L, report.getLong("samples"))
        assertEquals(8, report.getInt("p95UpperMs"))
        assertEquals(12, report.getInt("p99UpperMs"))
        assertEquals(701.3, report.getDouble("maxMs"), 0.0001)
        assertEquals(5L, report.getLong("overBudget"))
        assertEquals(2L, report.getLong("missedReports"))
        val overflow = ReaderBenchmarkSamples()
        repeat(10) { overflow.add(3503.0) }
        assertTrue(overflow.json().isNull("p95UpperMs"))
        assertEquals(">250 ms", overflow.json().getString("p95Label"))
    }

    @Test fun emptyMeasurementsReportNullNotZeroAndLatencyUsesLargerRange() {
        val empty = ReaderBenchmarkSamples().json()
        assertEquals(0L, empty.getLong("samples"))
        assertTrue(empty.isNull("averageMs"))
        assertTrue(empty.isNull("p99UpperMs"))
        val latency = ReaderBenchmarkSamples(overflowThresholdMs = 5000)
        latency.add(368.4)
        assertEquals(369, latency.json().getInt("p95UpperMs"))
        assertTrue(latency.json().isNull("jankPercent"))
    }

    @Test fun flowBenchmarkDispatchIsSameProductionSmoothStep() {
        assertTrue(buildFlowPageStepScript(1000, 1).contains("top: 850"))
        assertTrue(buildFlowPageStepScript(1000, -1).contains("top: -850"))
        assertTrue(buildFlowPageStepScript(1000, 1).contains("behavior: 'smooth'"))
    }
}
