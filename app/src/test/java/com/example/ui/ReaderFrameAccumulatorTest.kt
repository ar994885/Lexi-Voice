package com.example.ui

import com.example.ui.components.ReaderFrameAccumulator
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReaderFrameAccumulatorTest {
    @Test fun cumulativeHistogramReportsActualSamplesAndMissedCallbacks(){
        val metrics=ReaderFrameAccumulator()
        repeat(95){metrics.add(10_000_000L,0)}
        repeat(5){metrics.add(40_000_000L,1)}
        metrics.add(-1,2)
        val summary=metrics.snapshot(3500)
        assertEquals(100L,summary.frames)
        assertEquals(11.5,summary.averageMs,.0001)
        assertEquals(10,summary.p95UpperMs)
        assertEquals(5L,summary.slowFrames)
        assertEquals(7L,summary.droppedReports)
        val json=JSONObject(summary.toJson("PAGED"))
        assertEquals("Android Window.FrameMetrics",json.getString("source"))
        assertEquals(3500L,json.getLong("elapsedMillis"))
        assertFalse(json.getBoolean("p95Overflow"))
    }
    @Test fun emptyAndSlowFramesRemainBounded(){
        val metrics=ReaderFrameAccumulator()
        assertEquals(0,metrics.snapshot(-1).p95UpperMs)
        metrics.add(2_000_000_000L,0)
        assertTrue(JSONObject(metrics.snapshot(10).toJson("SCROLL")).getBoolean("p95Overflow"))
    }
}
