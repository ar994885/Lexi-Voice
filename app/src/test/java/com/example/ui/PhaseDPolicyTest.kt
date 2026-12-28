package com.example.ui

import com.example.overlay.resolveBubbleVisible
import com.example.overlay.resolveOverlaySuppression
import com.example.ui.components.SelectionPillAnchor
import com.example.ui.components.TextSelectionRectInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM regression tests for Phase D pure policies:
 * - D3: SelectionPillAnchor coordinate mapping, above/below placement, and edge clamping
 * - D4: Floating overlay foreground-only suppression when Compose routes stay alive on Home/Recents
 */
class PhaseDPolicyTest {

    // --- D3: SelectionPillAnchor ---

    @Test
    fun d3_lowerRightSelection_anchorsAboveNearWordNotTopLeft() {
        val rect = TextSelectionRectInfo(
            text = "constellation",
            topCssPx = 700f,
            bottomCssPx = 724f,
            leftCssPx = 280f,
            rightCssPx = 380f,
            viewportWidthCssPx = 412f,
            viewportHeightCssPx = 800f
        )
        // 3x DPR phone: 1236 x 2400
        val offset = SelectionPillAnchor.computeOffset(
            rect = rect,
            containerWidthPx = 1236,
            containerHeightPx = 2400,
            pillWidthPx = 420,
            pillHeightPx = 120,
            gapPx = 30,
            edgeMarginPx = 24,
            topInsetPx = 24
        )
        // Center X = ((280 + 380)/2) * 3 = 990 -> 990 - 210 = 780 (clamped to max 1236-420-24 = 792)
        assertEquals(780, offset.x)
        // Above Y = 700 * 3 - 120 - 30 = 1950
        assertEquals(1950, offset.y)
    }

    @Test
    fun d3_topEdgeSelection_fallsBackBelowWithGap() {
        val rect = TextSelectionRectInfo(
            text = "Chapter",
            topCssPx = 10f,
            bottomCssPx = 32f,
            leftCssPx = 20f,
            rightCssPx = 100f,
            viewportWidthCssPx = 400f,
            viewportHeightCssPx = 800f
        )
        val offset = SelectionPillAnchor.computeOffset(
            rect = rect,
            containerWidthPx = 1200,
            containerHeightPx = 2400,
            pillWidthPx = 400,
            pillHeightPx = 120,
            gapPx = 30,
            edgeMarginPx = 24,
            topInsetPx = 24
        )
        // selCenterX = 60 * 3 = 180 -> 180 - 200 = -20 clamped to edgeMargin 24
        assertEquals(24, offset.x)
        // aboveY = 30 - 120 - 30 = -120 < 24 -> below = 96 + 30 = 126
        assertEquals(126, offset.y)
    }

    @Test
    fun d3_fullViewportSelection_anchorsSafelyInsideTop() {
        val rect = TextSelectionRectInfo(
            text = "Whole page text",
            topCssPx = 0f,
            bottomCssPx = 800f,
            leftCssPx = 0f,
            rightCssPx = 400f,
            viewportWidthCssPx = 400f,
            viewportHeightCssPx = 800f
        )
        val offset = SelectionPillAnchor.computeOffset(
            rect = rect,
            containerWidthPx = 1200,
            containerHeightPx = 2400,
            pillWidthPx = 400,
            pillHeightPx = 120,
            gapPx = 30,
            edgeMarginPx = 24,
            topInsetPx = 24
        )
        assertEquals(400, offset.x)
        assertEquals(54, offset.y)
    }

    @Test
    fun d3_zeroContainerAndBlankText_staySafeWithoutCrashing() {
        val rect = TextSelectionRectInfo(text = "word", viewportWidthCssPx = 400f, viewportHeightCssPx = 800f)
        val zeroOffset = SelectionPillAnchor.computeOffset(
            rect = rect,
            containerWidthPx = 0,
            containerHeightPx = 0,
            pillWidthPx = 300,
            pillHeightPx = 100,
            gapPx = 20,
            edgeMarginPx = 16,
            topInsetPx = 16
        )
        assertEquals(16, zeroOffset.x)
        assertEquals(16, zeroOffset.y)

        val blankOffset = SelectionPillAnchor.computeOffset(
            rect = TextSelectionRectInfo(),
            containerWidthPx = 1000,
            containerHeightPx = 2000,
            pillWidthPx = 400,
            pillHeightPx = 120,
            gapPx = 30,
            edgeMarginPx = 24,
            topInsetPx = 24
        )
        assertEquals(300, blankOffset.x)
        assertEquals(54, blankOffset.y)
    }

    @Test
    fun d3_clampsOutOfBoundsRectAndWidePill() {
        val rect = TextSelectionRectInfo(
            text = "edge",
            topCssPx = 790f,
            bottomCssPx = 900f, // past viewport bottom
            leftCssPx = 390f,
            rightCssPx = 500f, // past viewport right
            viewportWidthCssPx = 400f,
            viewportHeightCssPx = 800f
        )
        val offset = SelectionPillAnchor.computeOffset(
            rect = rect,
            containerWidthPx = 1000,
            containerHeightPx = 2000,
            pillWidthPx = 600,
            pillHeightPx = 120,
            gapPx = 20,
            edgeMarginPx = 20,
            topInsetPx = 20
        )
        // maxX = 1000 - 600 - 20 = 380
        assertEquals(380, offset.x)
        // selTopPx = 790 * 2.5 = 1975 -> aboveY = 1975 - 120 - 20 = 1835 (within [20, 1860])
        assertEquals(1835, offset.y)
    }

    // --- D4: Floating overlay foreground-only suppression ---

    @Test
    fun d4_overlaySuppression_onlyWhenForegroundActivityHasVisibleTransport() {
        assertTrue(resolveOverlaySuppression(appInForeground = true, playerSurfaceActive = true))
        assertFalse(resolveOverlaySuppression(appInForeground = false, playerSurfaceActive = true))
        assertFalse(resolveOverlaySuppression(appInForeground = true, playerSurfaceActive = false))
        assertFalse(resolveOverlaySuppression(appInForeground = false, playerSurfaceActive = false))
    }

    @Test
    fun d4_bubbleVisible_showsOnHomeRecentsEvenWithStaleReaderDockClaim() {
        // Active TTS in foreground reader with docked bar open -> suppressed (one transport on screen).
        assertFalse(
            resolveBubbleVisible(
                userEnabled = true,
                serviceVisible = true,
                appInForeground = true,
                playerSurfaceActive = true
            )
        )
        // User presses Home/Recents/Files directly from reader while docked bar stays composed -> MUST show!
        assertTrue(
            resolveBubbleVisible(
                userEnabled = true,
                serviceVisible = true,
                appInForeground = false,
                playerSurfaceActive = true
            )
        )
        // Dock hidden inside reader -> bubble allowed in-app too.
        assertTrue(
            resolveBubbleVisible(
                userEnabled = true,
                serviceVisible = true,
                appInForeground = true,
                playerSurfaceActive = false
            )
        )
        // User switched overlay OFF -> never shows.
        assertFalse(
            resolveBubbleVisible(
                userEnabled = false,
                serviceVisible = true,
                appInForeground = false,
                playerSurfaceActive = false
            )
        )
        // Playback stopped -> never shows.
        assertFalse(
            resolveBubbleVisible(
                userEnabled = true,
                serviceVisible = false,
                appInForeground = false,
                playerSurfaceActive = false
            )
        )
    }
}
