package com.example.ui

import com.example.data.prefs.PageTurnStyle
import com.example.ui.components.ActiveTurnRequest
import com.example.ui.components.EffectiveTurnReason
import com.example.ui.components.PageTurnCoordinator
import com.example.ui.components.SnapshotPoolStats
import com.example.ui.components.TurnBackend
import com.example.ui.components.TurnDirection
import com.example.ui.components.TurnOutcome
import com.example.ui.components.TurnPhase
import com.example.ui.components.TurnTargetKind
import com.example.ui.components.TurnTransitionEvent
import com.example.ui.components.computeNativeCurlGeometry
import com.example.ui.components.computeNativeSettleDurationMs
import com.example.ui.components.easeOutCubic
import com.example.ui.components.hasVisibleSampleAlpha
import com.example.ui.components.shouldUseHardwareSnapshot
import com.example.ui.components.shouldCommitNativeTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTurnCompositorModelTest {

    private fun makeRequest(
        coord: PageTurnCoordinator,
        style: PageTurnStyle = PageTurnStyle.CURL_SHADOW,
        direction: TurnDirection = TurnDirection.NEXT,
        targetKind: TurnTargetKind = TurnTargetKind.SAME_CHAPTER,
        fromPage: Int = 2,
        toPage: Int = 3,
        interactive: Boolean = true,
        isRtl: Boolean = false,
        layoutRevision: Int = 1,
        docToken: Long = 10L,
        presentedToken: Long = 10L,
        viewId: Int = 1,
        width: Int = 1080,
        height: Int = 2200,
        startedAtMs: Long = 100L
    ): ActiveTurnRequest {
        val id = coord.nextTurnIdentity(docToken, presentedToken, layoutRevision, viewId)
        return ActiveTurnRequest(
            identity = id,
            selectedStyle = style,
            direction = direction,
            targetKind = targetKind,
            fromPage = fromPage,
            toPage = toPage,
            interactive = interactive,
            isRtl = isRtl,
            viewportWidthPx = width,
            viewportHeightPx = height,
            density = 3f,
            fingerYRatio = 0.5f,
            speedMs = 300,
            startedAtMs = startedAtMs
        )
    }

    @Test
    fun `paint proof rejects observed 110 to 26 px flattening and accepts sparse valid page`() {
        val proof = com.example.ui.components.SnapshotPaintProof(
            5, 8, 2L, "9", 294.0, 640.0,
            listOf(com.example.ui.components.SnapshotPaintBox(0.07, 0.93, 0.07, 0.23, 0x202018))
        )
        val paper = 0xfff0e6d3.toInt()
        val box = 0xff202018.toInt()
        fun pixels(height: Int): (Int, Int) -> Int = { x, y ->
            if (x in 10..283 && y in 40 until 40 + height) box else paper
        }
        assertTrue(proof.matchesPixels(294, 640, paper, pixels(110)))
        assertFalse(proof.matchesPixels(294, 640, paper, pixels(26)))
        assertFalse(proof.matchesPixels(294, 640, paper) { _, _ -> 0 })
        assertFalse(proof.fits(294, 200))
        assertTrue(proof.copy(boxes = emptyList()).matchesPixels(294, 640, paper) { _, _ -> paper })
    }

    @Test
    fun `text anchors reject consistent shifted raster and retain aligned sparse pages`() {
        val width = 588
        val height = 1200
        val paper = 0xfff0e6d3.toInt()
        val ink = 0xff38322b.toInt()
        // Reproduce the phone evidence: same paragraph, x=22 -> x=43 and
        // otherwise opaque paper/ink, with no colored boxes for the old guard.
        val anchors = listOf(210, 280, 480, 550, 700, 840).map { y ->
            com.example.ui.components.SnapshotTextAnchor(22.0 / width, y.toDouble() / height,
                (y + 24.0) / height, ink)
        }
        val proof = com.example.ui.components.SnapshotPaintProof(
            0, 2, 1, "8", width.toDouble(), height.toDouble(), emptyList(), textAnchors = anchors)
        fun raster(dx: (Int) -> Int): (Int, Int) -> Int = { x, y ->
            val line = anchors.indexOfFirst { y in (it.top * height).toInt()+4..(it.bottom * height).toInt()-4 }
            if (line >= 0 && x in (22 + dx(line))..(320 + dx(line)) && (x - 22 - dx(line)) % 10 < 4) ink else paper
        }
        assertTrue(proof.matchesPixels(width, height, paper, raster { 0 }))
        assertTrue(proof.matchesPixels(width, height, paper, raster { 5 }))
        assertFalse(proof.matchesPixels(width, height, paper, raster { 21 }))
        assertTrue(proof.matchesPixels(width, height, paper, raster { if (it == 2) 21 else 0 }))
        // Don't reject a real blank/sparse page, or infer motion from one line.
        assertTrue(proof.copy(textAnchors = anchors.take(2)).matchesPixels(width, height, paper, raster { 21 }))
        assertTrue(proof.matchesPixels(width, height, paper) { _, _ -> paper })
    }

    @Test
    fun `synopsis rule must not masquerade as a displaced text edge`() {
        val width = 540
        val height = 1176
        // Sampled colors and positions from Drug-Eating Genius Mage's warm
        // synopsis: gray 3px rule x=20..22, text x=50, softly tinted panel.
        val paper = 0xfff2e9d8.toInt()
        val panel = 0xffe7dfcf.toInt()
        val rule = 0xff8b8375.toInt()
        val ink = 0xff373029.toInt()
        val anchors = listOf(216, 298, 362, 476, 542, 654, 718, 751).map { y ->
            com.example.ui.components.SnapshotTextAnchor(50.0 / width, y.toDouble() / height,
                (y + 28.0) / height, ink)
        }
        val proof = com.example.ui.components.SnapshotPaintProof(
            0, 2, 1, "8", width.toDouble(), height.toDouble(), emptyList(), textAnchors = anchors)
        fun raster(dx: Int, text: Boolean = true, continuous: Boolean = true): (Int, Int) -> Int = { x, y ->
            val line = anchors.indexOfFirst { y in (it.top * height).toInt()+4..(it.bottom * height).toInt()-4 }
            when {
                x in 20..22 && y in 194..801 && continuous -> rule
                text && line >= 0 && x in (50 + dx)..(460 + dx) &&
                    (x - 50 - dx) % 10 < 4 -> ink
                x in 20..519 && y in 194..801 -> panel
                else -> paper
            }
        }
        // The old first-ink scan picked x=20/21 for every aligned line and
        // rejected this valid hardware bitmap, disabling both boundary curls.
        assertTrue(proof.matchesPixels(width, height, paper, raster(0)))
        assertTrue(proof.matchesPixels(width, height, paper, raster(0, continuous = false)))
        assertFalse(proof.matchesPixels(width, height, paper, raster(21)))
        assertFalse(proof.matchesPixels(width, height, paper, raster(-16)))
        // No actual glyph edges: the border alone cannot constitute proof of drift.
        assertTrue(proof.matchesPixels(width, height, paper, raster(0, text = false)))
    }

    @Test
    fun `capture geometry fallback records instant not selected animation`() {
        val coord = PageTurnCoordinator()
        val req = makeRequest(coord, style = PageTurnStyle.CURL_SHADOW)
        assertTrue(coord.beginTurn(req))
        val events = coord.completeCaptureFallback(req.identity, 130L, EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH)
        assertEquals(1, events.filterIsInstance<TurnTransitionEvent.CommitDestination>().size)
        val rec = events.filterIsInstance<TurnTransitionEvent.RecordTelemetry>().single().record
        assertEquals(PageTurnStyle.CURL_SHADOW, rec.selectedStyle)
        assertEquals(PageTurnStyle.NONE, rec.effectiveStyle)
        assertEquals(EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH, rec.reason)
        assertEquals(TurnBackend.NATIVE_INSTANT, rec.backend)
        assertEquals(TurnOutcome.COMMITTED, rec.outcome)
        assertTrue(coord.completeCaptureFallback(req.identity, 140L, EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH).isEmpty())
    }

    @Test
    fun `same chapter curl commits once and records matching selected and effective style`() {
        val coord = PageTurnCoordinator()
        val req = makeRequest(coord, style = PageTurnStyle.CURL_SHADOW, interactive = true)

        assertTrue(coord.beginTurn(req))
        assertEquals(TurnPhase.PREPARING, coord.phase)
        assertFalse(coord.beginTurn(makeRequest(coord))) // single owner

        assertTrue(coord.onOutgoingCaptured(req.identity, 112L, success = true).isEmpty())
        assertTrue(coord.onDestinationReady(req.identity, 120L))
        assertTrue(coord.onIncomingCaptured(req.identity, 130L, success = true).isEmpty())
        assertEquals(TurnPhase.INTERACTIVE, coord.phase)

        assertTrue(coord.updateInteractiveProgress(req.identity, 0.45f, 0.6f))
        assertTrue(coord.beginSettle(req.identity, commit = true, nowMs = 150L))
        assertEquals(TurnPhase.COMMITTING, coord.phase)
        assertTrue(coord.onAnimationFrame(req.identity, 0.8f))
        assertTrue(coord.onAnimationFrame(req.identity, 1.0f))

        val events = coord.onSettleComplete(req.identity, 260L)
        assertEquals(TurnPhase.IDLE, coord.phase)
        assertNull(coord.activeTurn)
        assertEquals(1, events.count { it is TurnTransitionEvent.CommitDestination })
        val telemetry = (events.single { it is TurnTransitionEvent.RecordTelemetry } as TurnTransitionEvent.RecordTelemetry).record
        assertEquals(PageTurnStyle.CURL_SHADOW, telemetry.selectedStyle)
        assertEquals(PageTurnStyle.CURL_SHADOW, telemetry.effectiveStyle)
        assertEquals(TurnOutcome.COMMITTED, telemetry.outcome)
        assertEquals(EffectiveTurnReason.APPLIED, telemetry.reason)
        assertEquals(TurnBackend.NATIVE_BITMAP_COMPOSITOR, telemetry.backend)
        assertEquals(30L, telemetry.captureDurationMs)
        assertEquals(20L, telemetry.readyLatencyMs)
        assertEquals(110L, telemetry.animationDurationMs)
        assertEquals(2, telemetry.frameCount)
    }

    @Test
    fun `stale identity callbacks are ignored without mutating active turn`() {
        val coord = PageTurnCoordinator()
        val req1 = makeRequest(coord, fromPage = 1, toPage = 2)
        val staleId = req1.identity.copy(turnSequence = req1.identity.turnSequence + 99)

        assertTrue(coord.beginTurn(req1))
        assertTrue(coord.onOutgoingCaptured(staleId, 110L, success = false).isEmpty())
        assertEquals(TurnPhase.PREPARING, coord.phase)
        assertFalse(coord.onDestinationReady(staleId, 115L))
        assertTrue(coord.onIncomingCaptured(staleId, 120L, success = true).isEmpty())
        assertEquals(TurnPhase.PREPARING, coord.phase)
        assertFalse(coord.beginSettle(staleId, commit = true, nowMs = 130L))
        assertTrue(coord.onSettleComplete(staleId, 140L).isEmpty())
        assertEquals(TurnPhase.PREPARING, coord.phase)
        assertNotNull(coord.activeTurn)
    }

    @Test
    fun `capture failure preserves origin and never reports effective Curl`() {
        val coord = PageTurnCoordinator()
        val req = makeRequest(coord, style = PageTurnStyle.CURL_SHADOW, fromPage = 4, toPage = 5)
        assertTrue(coord.beginTurn(req))

        val events = coord.onOutgoingCaptured(req.identity, 115L, success = false, failureReason = EffectiveTurnReason.CAPTURE_BLANK)
        assertEquals(TurnPhase.IDLE, coord.phase)
        val restore = events.single { it is TurnTransitionEvent.RestoreOrigin } as TurnTransitionEvent.RestoreOrigin
        assertEquals(4, restore.fromPage)
        assertEquals(EffectiveTurnReason.CAPTURE_BLANK, restore.reason)
        val telemetry = (events.single { it is TurnTransitionEvent.RecordTelemetry } as TurnTransitionEvent.RecordTelemetry).record
        assertEquals(PageTurnStyle.CURL_SHADOW, telemetry.selectedStyle)
        assertNull(telemetry.effectiveStyle)
        assertEquals(TurnOutcome.ERROR, telemetry.outcome)
        assertEquals(EffectiveTurnReason.CAPTURE_BLANK, telemetry.reason)
    }

    @Test
    fun `cancel restores origin with zero commit event`() {
        val coord = PageTurnCoordinator()
        val req = makeRequest(coord, style = PageTurnStyle.COVER, fromPage = 3, toPage = 4)
        coord.beginTurn(req)
        coord.onOutgoingCaptured(req.identity, 105L, true)
        coord.onDestinationReady(req.identity, 110L)
        coord.onIncomingCaptured(req.identity, 115L, true)
        coord.updateInteractiveProgress(req.identity, 0.1f, 0.5f)
        assertTrue(coord.beginSettle(req.identity, commit = false, nowMs = 120L))
        val events = coord.onSettleComplete(req.identity, 240L)

        assertEquals(0, events.count { it is TurnTransitionEvent.CommitDestination })
        val restore = events.single { it is TurnTransitionEvent.RestoreOrigin } as TurnTransitionEvent.RestoreOrigin
        assertEquals(3, restore.fromPage)
        val telemetry = coord.lastTelemetry!!
        assertEquals(TurnOutcome.CANCELLED, telemetry.outcome)
        assertEquals(PageTurnStyle.COVER, telemetry.effectiveStyle)
        assertEquals(3, telemetry.toPage)
    }

    @Test
    fun `instant turn skips capture and commits immediately`() {
        val coord = PageTurnCoordinator()
        val req = makeRequest(coord, style = PageTurnStyle.NONE, fromPage = 0, toPage = 1, interactive = false)
        assertTrue(coord.beginTurn(req))
        assertEquals(TurnPhase.COMMITTING, coord.phase)
        val events = coord.completeInstantTurn(req.identity, 102L)
        assertEquals(TurnPhase.IDLE, coord.phase)
        assertEquals(1, events.count { it is TurnTransitionEvent.CommitDestination })
        assertEquals(EffectiveTurnReason.INSTANT_NO_CAPTURE, coord.lastTelemetry?.reason)
        assertEquals(TurnBackend.NATIVE_INSTANT, coord.lastTelemetry?.backend)
    }

    @Test
    fun `chapter boundary waits for surface ready and recovers cleanly on timeout`() {
        val coord = PageTurnCoordinator()
        val req = makeRequest(coord, targetKind = TurnTargetKind.NEXT_CHAPTER, fromPage = 5, toPage = 0)
        coord.beginTurn(req)
        coord.onOutgoingCaptured(req.identity, 110L, true)
        assertEquals(TurnPhase.WAITING_FOR_CHAPTER_SURFACE, coord.phase)

        val failEvents = coord.onChapterSurfaceFailed(req.identity, 8110L, EffectiveTurnReason.SURFACE_TIMEOUT)
        assertEquals(TurnPhase.IDLE, coord.phase)
        assertEquals(EffectiveTurnReason.SURFACE_TIMEOUT, coord.lastTelemetry?.reason)
        assertNull(coord.lastTelemetry?.effectiveStyle)
        assertEquals(1, failEvents.count { it is TurnTransitionEvent.RestoreOrigin })

        // Retry succeeds once incoming chapter surface is genuinely ready
        val retry = makeRequest(coord, targetKind = TurnTargetKind.NEXT_CHAPTER, fromPage = 5, toPage = 0, startedAtMs = 8200L)
        assertTrue(coord.beginTurn(retry))
        coord.onOutgoingCaptured(retry.identity, 8210L, true)
        assertTrue(coord.onChapterSurfaceReady(retry.identity, 8350L))
        assertEquals(TurnPhase.PREPARING, coord.phase)
        coord.onIncomingCaptured(retry.identity, 8370L, true)
        coord.beginSettle(retry.identity, commit = true, nowMs = 8380L)
        val okEvents = coord.onSettleComplete(retry.identity, 8600L)
        assertEquals(1, okEvents.count { it is TurnTransitionEvent.CommitDestination })
        assertEquals(TurnOutcome.COMMITTED, coord.lastTelemetry?.outcome)
    }

    @Test
    fun `interrupt on resize cancels active turn cleanly`() {
        val coord = PageTurnCoordinator()
        val req = makeRequest(coord, style = PageTurnStyle.SLIDE, fromPage = 2, toPage = 3)
        coord.beginTurn(req)
        coord.onOutgoingCaptured(req.identity, 105L, true)
        val events = coord.interrupt(EffectiveTurnReason.RESIZED_OR_ROTATED, 120L)
        assertEquals(TurnPhase.IDLE, coord.phase)
        assertEquals(EffectiveTurnReason.RESIZED_OR_ROTATED, coord.lastTelemetry?.reason)
        assertEquals(TurnOutcome.CANCELLED, coord.lastTelemetry?.outcome)
        assertEquals(1, events.count { it is TurnTransitionEvent.RestoreOrigin })
    }

    @Test
    fun `vertical root unsupported telemetry leaves effectiveStyle null`() {
        val coord = PageTurnCoordinator()
        val id = coord.nextTurnIdentity(1L, 1L, 0, 1)
        val record = coord.recordUnsupported(
            identity = id,
            selectedStyle = PageTurnStyle.CURL_SHADOW,
            direction = TurnDirection.NEXT,
            targetKind = TurnTargetKind.SAME_CHAPTER,
            fromPage = 0,
            toPage = 0,
            reason = EffectiveTurnReason.LOGICAL_SCROLLER_VERTICAL,
            backend = TurnBackend.LOGICAL_SCROLLER_X
        )
        assertEquals(PageTurnStyle.CURL_SHADOW, record.selectedStyle)
        assertNull(record.effectiveStyle)
        assertEquals(TurnOutcome.UNSUPPORTED, record.outcome)
        assertEquals(TurnBackend.LOGICAL_SCROLLER_X, record.backend)
    }

    @Test
    fun `commit threshold honors LTR and RTL logical velocity and progress`() {
        assertTrue(shouldCommitNativeTurn(0.10f, -1.2f, TurnDirection.NEXT, isRtl = false, density = 3f))
        assertFalse(shouldCommitNativeTurn(0.50f, 1.2f, TurnDirection.NEXT, isRtl = false, density = 3f))
        assertTrue(shouldCommitNativeTurn(0.30f, 0f, TurnDirection.NEXT, isRtl = false, density = 3f))
        assertFalse(shouldCommitNativeTurn(0.15f, 0f, TurnDirection.NEXT, isRtl = false, density = 3f))
        // RTL flips physical swipe sign for logical NEXT/PREV
        assertTrue(shouldCommitNativeTurn(0.10f, 1.2f, TurnDirection.NEXT, isRtl = true, density = 3f))
        assertFalse(shouldCommitNativeTurn(0.50f, -1.2f, TurnDirection.NEXT, isRtl = true, density = 3f))
        assertTrue(shouldCommitNativeTurn(0.10f, -1.2f, TurnDirection.PREV, isRtl = true, density = 3f))
    }

    @Test
    fun `curl geometry produces diagonal crease and mirrored flap in both directions`() {
        val nextMid = computeNativeCurlGeometry(TurnDirection.NEXT, 0.45f, 0.2f, 1000f, 2000f)
        assertTrue(nextMid.topFoldX > nextMid.bottomFoldX) // finger near top leans crease
        assertTrue(nextMid.flapOuterTopX > nextMid.topFoldX)
        assertTrue(nextMid.shadowOpacity > 0.3f)

        val prevMid = computeNativeCurlGeometry(TurnDirection.PREV, 0.45f, 0.2f, 1000f, 2000f)
        assertTrue(prevMid.topFoldX < prevMid.bottomFoldX)
        assertTrue(prevMid.flapOuterTopX < prevMid.topFoldX)
        assertTrue(prevMid.shadowOpacity > 0.3f)

        val start = computeNativeCurlGeometry(TurnDirection.NEXT, 0f, 0.5f, 1000f, 2000f)
        assertEquals(0f, start.shadowOpacity, 1e-4f)
        assertEquals(1000f, start.topFoldX, 1e-2f)
    }

    @Test
    fun `hardware accelerated supported view uses hardware snapshot while legacy retains software`() {
        assertTrue(shouldUseHardwareSnapshot(29, true))
        assertTrue(shouldUseHardwareSnapshot(35, true))
        assertFalse(shouldUseHardwareSnapshot(28, true))
        assertFalse(shouldUseHardwareSnapshot(35, false))
        assertFalse(shouldUseHardwareSnapshot(26, false))
    }

    @Test
    fun `easing duration and snapshot helpers behave accurately`() {
        assertEquals(0f, easeOutCubic(0f), 1e-5f)
        assertEquals(1f, easeOutCubic(1f), 1e-5f)
        assertTrue(easeOutCubic(0.5f) > 0.8f)
        assertEquals(120L, computeNativeSettleDurationMs(300, 0.9f, 1.0f))
        assertEquals(300L, computeNativeSettleDurationMs(300, 0.0f, 1.0f))

        assertFalse(hasVisibleSampleAlpha(intArrayOf(0x00000000, 0x00FFFFFF)))
        assertTrue(hasVisibleSampleAlpha(intArrayOf(0x00000000, 0xFF121212.toInt())))

        val stats = SnapshotPoolStats()
        stats.onAllocated(1000L)
        stats.onReused()
        stats.onRecycled(1000L)
        assertEquals(1, stats.allocations)
        assertEquals(1, stats.reuses)
        assertEquals(1, stats.recycles)
        assertEquals(0L, stats.activeBytes)
    }
}
