package com.example.ui

import com.example.ui.components.ReaderDiagnosticSnapshot
import org.junit.Assert.*
import org.junit.Test

class ReaderDiagnosticsTest {
    @Test fun snapshotShowsActualReaderStateAndBoundsProgress() {
        val report = ReaderDiagnosticSnapshot("PAGED", 3, 20, true, 0.46f).describe()
        assertTrue(report.contains("Chapter: 3 / 20"))
        assertTrue(report.contains("Viewport: presented"))
        assertTrue(report.contains("46.0%"))
        assertTrue(ReaderDiagnosticSnapshot("SCROLL",1,1,false,Float.NaN).describe().contains("0.0%"))
        assertTrue(ReaderDiagnosticSnapshot("SCROLL",1,1,false,2f).describe().contains("100.0%"))
    }
}
