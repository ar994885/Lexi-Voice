package com.example.ui

import com.example.data.prefs.ReaderMode
import com.example.ui.components.*
import org.junit.Assert.*
import org.junit.Test

class ReaderBenchmarkRestoreRegressionTest {
    @Test
    fun sameChapterNeedsNewDocumentEvenWhenHtmlIsIdentical() {
        val plan = buildChapterCrossingPlan(5, 487)
        // The chapter-load benchmark ends on the original chapter.
        assertEquals(5, plan.last().toChapterIndex)
        fun key(sequence: Long, rendererGeneration: Int = 0) =
            readerDocumentLoadKey("fixture", 5, "<p>same chapter</p>", rendererGeneration, 0, sequence)
        assertEquals(key(90L), key(90L))
        assertNotEquals(key(90L), key(91L))
        assertNotEquals(key(91L), key(91L, 1))
    }

    @Test
    fun horizontalPagedRestoreUsesExactOriginalPageNotAnOldSavedRatio() {
        val middle = benchmarkRestoreTarget(ReaderMode.PAGED, false, 3, .82f)
        assertEquals(3, middle.pageIndex)
        assertEquals(0f, middle.pagedRatio, 0f)
        val first = benchmarkRestoreTarget(ReaderMode.PAGED, false, 0, .5f)
        assertEquals(0, first.pageIndex)
        assertEquals(0f, first.pagedRatio, 0f)
    }

    @Test
    fun flowAndVerticalRetainRatioRestore() {
        for (mode in ReaderMode.entries) {
            val vertical = benchmarkRestoreTarget(mode, true, 3, .72f)
            assertNull(vertical.pageIndex)
            assertEquals(.72f, vertical.pagedRatio, 0f)
        }
        val flow = benchmarkRestoreTarget(ReaderMode.SCROLL, false, 3, .72f)
        assertNull(flow.pageIndex)
        assertEquals(.72f, flow.pagedRatio, 0f)
    }

    @Test
    fun failedRestorationIsExplicitInJson() {
        val evidence = BenchmarkRestoreEvidence(true, false, "PAGED", "CURL_SHADOW", 5, 3, .25f, 0,
            true, true, failureReason = "RESTORE_TIMEOUT")
        val json = evidence.toJson()
        assertFalse(json.getBoolean("restored"))
        assertEquals("NOT_VERIFIED", json.getString("verification"))
        assertEquals("RESTORE_TIMEOUT", json.getString("failureReason"))
    }
}
