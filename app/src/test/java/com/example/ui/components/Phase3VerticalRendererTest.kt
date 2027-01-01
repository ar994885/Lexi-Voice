package com.example.ui.components

import com.example.data.prefs.ReaderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3VerticalRendererTest {

    @Test
    fun axisAndRendererParsingAndResolutionCoverAllAxes() {
        assertEquals(ReaderDocumentAxis.HORIZONTAL_LTR, ReaderDocumentAxis.fromJs(null))
        assertEquals(ReaderDocumentAxis.HORIZONTAL_LTR, ReaderDocumentAxis.fromJs("horizontal-ltr"))
        assertEquals(ReaderDocumentAxis.HORIZONTAL_RTL, ReaderDocumentAxis.fromJs("horizontal-rtl"))
        assertEquals(ReaderDocumentAxis.VERTICAL_RL, ReaderDocumentAxis.fromJs("vertical-rl"))
        assertEquals(ReaderDocumentAxis.VERTICAL_LR, ReaderDocumentAxis.fromJs("vertical-lr"))

        assertEquals(EffectiveReaderRenderer.LOGICAL_SCROLLER_X, EffectiveReaderRenderer.fromJs("LOGICAL_SCROLLER_X", ReaderMode.PAGED))
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_PAGED, EffectiveReaderRenderer.fromJs("unknown", ReaderMode.PAGED))
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_FLOW, EffectiveReaderRenderer.fromJs("unknown", ReaderMode.SCROLL))

        // Vertical roots temporarily use LOGICAL_SCROLLER_X regardless of preferred mode.
        val vrlFromPaged = ReaderAxisState.resolve(ReaderMode.PAGED, ReaderDocumentAxis.VERTICAL_RL)
        assertTrue(vrlFromPaged.isLogicalScrollerX)
        assertTrue(vrlFromPaged.isVerticalAxis)
        assertTrue(vrlFromPaged.isTemporaryCompatibility)
        assertEquals("Vertical RTL", vrlFromPaged.compatibilityLabel)

        val vlrFromScroll = ReaderAxisState.resolve(ReaderMode.SCROLL, ReaderDocumentAxis.VERTICAL_LR)
        assertTrue(vlrFromScroll.isLogicalScrollerX)
        assertTrue(vlrFromScroll.isVerticalAxis)
        assertTrue(vlrFromScroll.isTemporaryCompatibility)
        assertEquals("Vertical LTR", vlrFromScroll.compatibilityLabel)

        // Compatible horizontal chapters immediately return to user's selected mode with no badge.
        val rtlPaged = ReaderAxisState.resolve(ReaderMode.PAGED, ReaderDocumentAxis.HORIZONTAL_RTL)
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_PAGED, rtlPaged.renderer)
        assertTrue(rtlPaged.isRtlHorizontal)
        assertFalse(rtlPaged.isTemporaryCompatibility)
        assertNull(rtlPaged.compatibilityLabel)

        val ltrScroll = ReaderAxisState.resolve(ReaderMode.SCROLL, ReaderDocumentAxis.HORIZONTAL_LTR)
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_FLOW, ltrScroll.renderer)
        assertFalse(ltrScroll.isTemporaryCompatibility)
        assertNull(ltrScroll.compatibilityLabel)
    }

    @Test
    fun logicalRestoreTargetIsAnchorFirstAndRejectsInvalidRatios() {
        // Explicit end wins over everything.
        assertEquals(
            LogicalRestoreTarget.End,
            resolveLogicalRestoreTarget(
                initialPage = -1,
                anchorId = "sec1",
                handoffSentence = 5,
                activeSentence = 9,
                navigateToActiveSentence = true,
                savedOrHandoffRatio = 0.7f
            )
        )

        // Anchor wins over sentences and ratio.
        assertEquals(
            LogicalRestoreTarget.Anchor("fn-2"),
            resolveLogicalRestoreTarget(
                initialPage = 0,
                anchorId = "fn-2",
                handoffSentence = 5,
                activeSentence = 9,
                navigateToActiveSentence = true,
                savedOrHandoffRatio = 0.7f
            )
        )

        // Handoff sentence wins over active TTS sentence and ratio.
        assertEquals(
            LogicalRestoreTarget.Sentence(5),
            resolveLogicalRestoreTarget(
                initialPage = 0,
                anchorId = null,
                handoffSentence = 5,
                activeSentence = 9,
                navigateToActiveSentence = true,
                savedOrHandoffRatio = 0.7f
            )
        )

        // Explicit TTS navigation wins over ratio.
        assertEquals(
            LogicalRestoreTarget.Sentence(9),
            resolveLogicalRestoreTarget(
                initialPage = 0,
                anchorId = "  ",
                handoffSentence = null,
                activeSentence = 9,
                navigateToActiveSentence = true,
                savedOrHandoffRatio = 0.7f
            )
        )

        // Non-navigating TTS sentence falls through to valid saved ratio.
        assertEquals(
            LogicalRestoreTarget.Ratio(0.42f),
            resolveLogicalRestoreTarget(
                initialPage = 0,
                anchorId = null,
                handoffSentence = null,
                activeSentence = 9,
                navigateToActiveSentence = false,
                savedOrHandoffRatio = 0.42f
            )
        )

        // Invalid ratios (0, -1, NaN, null) fall back to Start.
        for (bad in listOf(null, -1f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(
                LogicalRestoreTarget.Start,
                resolveLogicalRestoreTarget(
                    initialPage = 0,
                    anchorId = null,
                    handoffSentence = null,
                    activeSentence = -1,
                    navigateToActiveSentence = false,
                    savedOrHandoffRatio = bad
                )
            )
        }
    }

    @Test
    fun scrollAndPagedScriptsRouteThroughVerticalScrollerWithoutApplyingScrollY() {
        val withRatio = buildScrollChapterPositionScript(
            initialPage = 0,
            anchor = null,
            activeSentence = -1,
            restoreY = 640,
            paged = false,
            restoreRatio = 0.35f
        )
        assertTrue(withRatio.contains("LexiCompat.vertical"))
        assertTrue(withRatio.contains("var vRatio = 0.35;"))
        assertTrue(withRatio.contains("vc.goToRatio(vRatio, 'instant')"))
        // The vertical branch must return before touching window.scrollTo with restoreY.
        val verticalBranch = withRatio.substringBefore("// Never paint the start")
        assertFalse(verticalBranch.contains("window.scrollTo"))
        assertFalse(verticalBranch.contains("640"))

        val withInvalidRatio = buildScrollChapterPositionScript(
            initialPage = 0,
            anchor = null,
            activeSentence = -1,
            restoreY = 0,
            paged = false,
            restoreRatio = -1f
        )
        assertTrue(withInvalidRatio.contains("var vRatio = null;"))

        assertTrue(buildPagedHandoffPositionScript(12, 0.5f, false).contains("vc.revealSentence(12, 'instant')"))
        assertTrue(buildFlowHandoffPositionScript(12, 0.5f, false).contains("vc.revealSentence(12, 'instant')"))
        assertTrue(buildFlowSpeechHandoffPositionScript(12, 0.4f).contains("vc.revealSentence(12, 'instant')"))
        assertTrue(buildVisibleFlowSentenceProbe().contains("vc.getVisibleSentenceIndex()"))
        assertTrue(buildFlowVolumeScrollJs(1).contains("vc.step(1)"))
        assertNotNull(buildFlowVolumeScrollJs(-1).takeIf { it.contains("vc.step(-1)") })
    }

    @Test
    fun horizontalPullDirectionAndOffsetRespectVerticalProgression() {
        // vertical-rl: progress right -> left. Drag right (dx > 0) at end = NEXT; drag left (dx < 0) at start = PREV.
        assertEquals(
            ChapterPullDirection.NEXT,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_RL, dx = 40f, dy = 2f, atStart = false, atEnd = true, hasPrevChapter = true)
        )
        assertEquals(
            ChapterPullDirection.PREV,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_RL, dx = -40f, dy = 2f, atStart = true, atEnd = false, hasPrevChapter = true)
        )
        assertEquals(
            ChapterPullDirection.NONE,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_RL, dx = -40f, dy = 2f, atStart = true, atEnd = false, hasPrevChapter = false)
        )
        assertEquals(
            ChapterPullDirection.NONE,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_RL, dx = 40f, dy = 2f, atStart = true, atEnd = false, hasPrevChapter = true)
        )
        // Diagonal/vertical drag never arms horizontal chapter pull.
        assertEquals(
            ChapterPullDirection.NONE,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_RL, dx = 30f, dy = 35f, atStart = true, atEnd = true, hasPrevChapter = true)
        )
        // Horizontal chapters never use vertical-axis horizontal pull helper.
        assertEquals(
            ChapterPullDirection.NONE,
            horizontalPullDirectionFor(ReaderDocumentAxis.HORIZONTAL_LTR, dx = 80f, dy = 0f, atStart = true, atEnd = true, hasPrevChapter = true)
        )

        // vertical-lr: progress left -> right. Drag left (dx < 0) at end = NEXT; drag right (dx > 0) at start = PREV.
        assertEquals(
            ChapterPullDirection.NEXT,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_LR, dx = -40f, dy = 2f, atStart = false, atEnd = true, hasPrevChapter = true)
        )
        assertEquals(
            ChapterPullDirection.PREV,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_LR, dx = 40f, dy = 2f, atStart = true, atEnd = false, hasPrevChapter = true)
        )

        // Paper shifts with the finger so the ring sits in the exposed edge gap.
        assertTrue(horizontalChapterPullOffsetDp(ReaderDocumentAxis.VERTICAL_RL, ChapterPullDirection.NEXT, 1f) > 0f)
        assertTrue(horizontalChapterPullOffsetDp(ReaderDocumentAxis.VERTICAL_RL, ChapterPullDirection.PREV, 1f) < 0f)
        assertTrue(horizontalChapterPullOffsetDp(ReaderDocumentAxis.VERTICAL_LR, ChapterPullDirection.NEXT, 1f) < 0f)
        assertTrue(horizontalChapterPullOffsetDp(ReaderDocumentAxis.VERTICAL_LR, ChapterPullDirection.PREV, 1f) > 0f)
    }

    @Test
    fun verticalEdgePullControllerCountsOnlyOverscrollAfterReachingEdge() {
        val controller = VerticalEdgePullController()

        // 1. Start in middle of vertical-rl chapter, scroll to end, then keep pulling right past threshold.
        controller.onDown(rawX = 50f, rawY = 400f, atStart = false, atEnd = false)
        val midMove = controller.onMove(250f, 400f, ReaderDocumentAxis.VERTICAL_RL, atStart = false, atEnd = false, hasPrevChapter = true, triggerThresholdPx = 100f)
        assertFalse(midMove.consume)
        // Reach end at rawX=250: arms now, but pullPx measured from lastDragRawX=250 is 0 -> cannot prematurely trigger!
        val hitEdge = controller.onMove(260f, 400f, ReaderDocumentAxis.VERTICAL_RL, atStart = false, atEnd = true, hasPrevChapter = true, triggerThresholdPx = 100f)
        assertTrue(hitEdge.armedNow)
        assertTrue(hitEdge.consume)
        assertEquals(ChapterPullDirection.NEXT, hitEdge.activeDirection)
        assertTrue(hitEdge.progress < 0.2f)
        // Short pull release cancels cleanly.
        val cancelRelease = controller.onUpOrCancel(isUp = true)
        assertTrue(cancelRelease.consume)
        assertEquals(ChapterPullDirection.NONE, cancelRelease.triggered)

        // 2. Starting already at end of vertical-rl, pull right past threshold -> triggers NEXT.
        controller.onDown(rawX = 100f, rawY = 400f, atStart = false, atEnd = true)
        val pulling = controller.onMove(240f, 402f, ReaderDocumentAxis.VERTICAL_RL, atStart = false, atEnd = true, hasPrevChapter = true, triggerThresholdPx = 100f)
        assertTrue(pulling.armedNow)
        assertTrue(pulling.progress >= 1.0f)
        val fireNext = controller.onUpOrCancel(isUp = true)
        assertEquals(ChapterPullDirection.NEXT, fireNext.triggered)

        // 3. Starting at start of vertical-lr, pull right past threshold -> triggers PREV.
        controller.onDown(rawX = 100f, rawY = 400f, atStart = true, atEnd = false)
        val vlrPrev = controller.onMove(240f, 400f, ReaderDocumentAxis.VERTICAL_LR, atStart = true, atEnd = false, hasPrevChapter = true, triggerThresholdPx = 100f)
        assertEquals(ChapterPullDirection.PREV, vlrPrev.activeDirection)
        assertTrue(vlrPrev.progress >= 1.0f)
        assertEquals(ChapterPullDirection.PREV, controller.onUpOrCancel(isUp = true).triggered)

        // 4. ACTION_CANCEL never triggers even past threshold.
        controller.onDown(rawX = 100f, rawY = 400f, atStart = false, atEnd = true)
        controller.onMove(260f, 400f, ReaderDocumentAxis.VERTICAL_RL, atStart = false, atEnd = true, hasPrevChapter = true, triggerThresholdPx = 100f)
        val cancelled = controller.onUpOrCancel(isUp = false)
        assertTrue(cancelled.stateChanged)
        assertEquals(ChapterPullDirection.NONE, cancelled.triggered)
    }
    @Test
    fun rtlPreviousPullAtStartUsesReleaseCoordinateAndRejectsReversal() {
        val controller = VerticalEdgePullController()
        controller.onDown(300f, 400f, atStart = true, atEnd = false)
        val almost = controller.onMove(200f, 400f, ReaderDocumentAxis.VERTICAL_RL,
            atStart = true, atEnd = false, hasPrevChapter = true, triggerThresholdPx = 100f)
        assertEquals(ChapterPullDirection.PREV, almost.activeDirection)
        assertTrue(almost.progress < 1f)
        assertEquals(ChapterPullDirection.PREV, controller.onUpOrCancel(true, 170f).triggered)

        controller.onDown(300f, 400f, atStart = true, atEnd = false)
        controller.onMove(150f, 400f, ReaderDocumentAxis.VERTICAL_RL,
            atStart = true, atEnd = false, hasPrevChapter = true, triggerThresholdPx = 100f)
        assertEquals(ChapterPullDirection.NONE, controller.onUpOrCancel(true, 260f).triggered)
    }

    @Test
    fun verticalLrNextAndRtlPreviousAfterMidChapterScroll() {
        val controller = VerticalEdgePullController()
        controller.onDown(320f, 400f, atStart = false, atEnd = true)
        val next = controller.onMove(160f, 400f, ReaderDocumentAxis.VERTICAL_LR,
            atStart = false, atEnd = true, hasPrevChapter = true, triggerThresholdPx = 100f)
        assertEquals(ChapterPullDirection.NEXT, next.activeDirection)
        assertEquals(ChapterPullDirection.NEXT, controller.onUpOrCancel(true).triggered)
        controller.onDown(400f, 400f, atStart = false, atEnd = false)
        assertFalse(controller.onMove(250f, 400f, ReaderDocumentAxis.VERTICAL_RL,
            false, false, true, 100f).consume)
        val edge = controller.onMove(240f, 400f, ReaderDocumentAxis.VERTICAL_RL,
            true, false, true, 100f)
        assertEquals(ChapterPullDirection.PREV, edge.activeDirection)
        assertTrue(edge.progress < 0.2f)
        assertEquals(ChapterPullDirection.PREV, controller.onUpOrCancel(true, 130f).triggered)
    }

    @Test
    fun logicalEdgeSampleAndCancelledTouchCannotRearm() {
        assertEquals(false to false, verticalPullEdges(500, 1000))
        assertEquals(true to false, verticalPullEdges(0, 1000))
        for (distance in 7..12) {
            assertEquals(false to false, verticalPullEdges(distance, 1000))
            assertEquals(false to false, verticalPullEdges(1000 - distance, 1000))
        }
        assertEquals(true to false, verticalPullEdges(6, 1000))
        assertEquals(false to true, verticalPullEdges(994, 1000))
        assertEquals(true to true, verticalPullEdges(0, 0))
        assertEquals(false to false, verticalPullEdges(null, null))
        assertEquals(false to false, verticalPullEdges(1001, 1000))
        val controller = VerticalEdgePullController()
        controller.onDown(300f, 400f, atStart = true, atEnd = false)
        controller.reset() // selection, pinch or ACTION_CANCEL
        assertFalse(controller.onMove(100f, 400f, ReaderDocumentAxis.VERTICAL_RL,
            true, false, true, 100f).consume)
        assertEquals(ChapterPullDirection.NONE, controller.onUpOrCancel(true).triggered)
        controller.onDown(300f, 400f, atStart = true, atEnd = false)
        assertFalse(controller.onMove(100f, 400f, ReaderDocumentAxis.VERTICAL_RL,
            true, false, false, 100f).consume)
    }

    @Test
    fun repeatedPullNearButNotAtEitherEdgeStaysNativeUntilTrueEdge() {
        for (axis in listOf(ReaderDocumentAxis.VERTICAL_RL, ReaderDocumentAxis.VERTICAL_LR)) {
            for (direction in listOf(ChapterPullDirection.PREV, ChapterPullDirection.NEXT)) {
                val controller = VerticalEdgePullController()
                val sign = kotlin.math.sign(horizontalChapterPullOffsetDp(axis, direction, 1f))
                val beforeEdge = if (direction == ChapterPullDirection.PREV) 10 else 990
                val (nearStart, nearEnd) = verticalPullEdges(beforeEdge, 1000)
                repeat(3) {
                    controller.onDown(300f, 400f, nearStart, nearEnd)
                    val motion = controller.onMove(300f + sign * 150f, 400f, axis,
                        nearStart, nearEnd, true, 84f)
                    assertFalse(motion.consume)
                    assertEquals(ChapterPullDirection.NONE, controller.onUpOrCancel(true).triggered)
                }
                val (start, end) = verticalPullEdges(
                    if (direction == ChapterPullDirection.PREV) 6 else 994, 1000)
                controller.onDown(300f, 400f, start, end)
                val pull = controller.onMove(300f + sign * 150f, 400f, axis,
                    start, end, true, 84f)
                assertTrue(pull.consume)
                assertEquals(direction, controller.onUpOrCancel(true).triggered)
            }
        }
    }

}
