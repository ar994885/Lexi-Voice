package com.example.ui.components

import org.junit.Assert.*
import org.junit.Test

class FlowVolumeScrollTest {
    @Test fun stepUsesCssViewportMinusOneToTwoLinesOverlap() {
        // Typical 760 CSS px viewport with 28 CSS px line height -> ~42px overlap -> 718px step
        assertEquals(718, computeFlowScrollStepCssPx(760.0, 28.0))
        // Very small viewport clamps overlap to 25% max
        assertEquals(75, computeFlowScrollStepCssPx(100.0, 40.0))
        assertEquals(30, computeFlowScrollStepCssPx(40.0, 28.0))
        // Tiny line height clamps overlap to at least 16 CSS px
        assertEquals(484, computeFlowScrollStepCssPx(500.0, 4.0))
        // Degenerate values are safe
        assertEquals(0, computeFlowScrollStepCssPx(0.0, 28.0))
        assertEquals(0, computeFlowScrollStepCssPx(Double.NaN, 28.0))
        assertEquals(564, computeFlowScrollStepCssPx(600.0, Double.NaN))
    }

    @Test fun generatedJsReadsInnerHeightAndClampsDirection() {
        val down = buildFlowVolumeScrollJs(1)
        assertTrue(down.contains("window.innerHeight"))
        assertTrue(down.contains("getComputedStyle"))
        assertTrue(down.contains("(1 * step)"))
        assertTrue(down.contains("window.scrollTo"))
        assertFalse(down.contains("wv.height"))

        val up = buildFlowVolumeScrollJs(-5)
        assertTrue(up.contains("(-1 * step)"))
    }
}
