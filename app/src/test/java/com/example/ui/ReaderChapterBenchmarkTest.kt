package com.example.ui

import com.example.ui.components.ReaderBenchmarkPort
import com.example.ui.components.chapterBoundaryReceiptMatches
import com.example.ui.components.readerChapterTrials
import org.junit.Assert.*
import org.junit.Test

class ReaderChapterBenchmarkTest {
    @Test fun trialsExerciseBothDirectionsFreshAndPrepared() {
        val trials = readerChapterTrials(4, 10)
        assertEquals(listOf(1, -1, 1, -1), trials.map { it.direction })
        assertEquals(listOf(false, false, true, true), trials.map { it.prepared })
        assertEquals(listOf(4, 5, 4, 5), trials.map { it.from })
        assertEquals(4, trials.last().to)
    }

    @Test fun lastChapterUsesPreviousNeighborAndNeverCrossesSpine() {
        val trials = readerChapterTrials(4, 5)
        assertEquals(listOf(-1, 1, -1, 1), trials.map { it.direction })
        assertTrue(trials.all { it.from in 0..4 && it.to in 0..4 })
        assertTrue(readerChapterTrials(0, 1).isEmpty())
        assertTrue(readerChapterTrials(-1, 4).isEmpty())
    }

    @Test fun requestRequiresExactSourceDirectionAndDocumentToken() {
        assertTrue(chapterBoundaryReceiptMatches(7, 1, 12, 7, 1, 12))
        assertFalse(chapterBoundaryReceiptMatches(7, 1, 12, 8, 1, 12))
        assertFalse(chapterBoundaryReceiptMatches(7, 1, 12, 7, -1, 12))
        assertFalse(chapterBoundaryReceiptMatches(7, 1, 12, 7, 1, 13))
        assertFalse(chapterBoundaryReceiptMatches(7, 1, 12, 7, 1, null))
    }

    @Test fun pagedDestinationMustBeActualFirstOrLastPage() {
        val middle = ReaderBenchmarkPort.Position(3, 6, 9, "CURL_SHADOW",
            "horizontal-tb", "ltr", 0, false, 0.0, 0.0, false, false)
        assertFalse(middle.atEdge(-1, true)); assertFalse(middle.atEdge(1, true))
        assertTrue(middle.copy(page = 0).atEdge(-1, true))
        assertTrue(middle.copy(page = 5).atEdge(1, true))
        assertFalse(middle.copy(page = 5, total = 0).atEdge(1, true))
    }

    @Test fun flowDestinationMustMatchPhysicalAndDomEdges() {
        val bottom = ReaderBenchmarkPort.Position(0, 0, 0, null,
            "horizontal-tb", "ltr", 1200, true, 400.0, 400.0, true, false)
        assertTrue(bottom.atEdge(1, false))
        assertFalse(bottom.atEdge(-1, false))
        assertFalse(bottom.copy(scrollCssY = 399.0, canScrollDown = true).atEdge(1, false))
        assertFalse(bottom.copy(scrollCssY = 300.0).atEdge(1, false))
        val top = bottom.copy(scrollY = 0, scrollCssY = 0.0, canScrollUp = false, canScrollDown = true)
        assertTrue(top.atEdge(-1, false))
        assertFalse(top.copy(scrollY = 20).atEdge(-1, false))
    }
}
