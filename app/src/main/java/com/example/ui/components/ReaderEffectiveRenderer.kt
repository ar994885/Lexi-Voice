package com.example.ui.components

import com.example.data.prefs.ReaderMode

/**
 * Computed root writing axis reported by the live chapter document (never inferred
 * from filename, title, or inline child spans inside an LTR chapter).
 */
enum class ReaderDocumentAxis(
    val jsName: String,
    val isVertical: Boolean,
    val isRtl: Boolean
) {
    HORIZONTAL_LTR("horizontal-ltr", isVertical = false, isRtl = false),
    HORIZONTAL_RTL("horizontal-rtl", isVertical = false, isRtl = true),
    VERTICAL_RL("vertical-rl", isVertical = true, isRtl = false),
    VERTICAL_LR("vertical-lr", isVertical = true, isRtl = false);

    companion object {
        fun fromJs(raw: String?): ReaderDocumentAxis = when (raw?.trim()?.lowercase()) {
            "horizontal-rtl" -> HORIZONTAL_RTL
            "vertical-rl" -> VERTICAL_RL
            "vertical-lr" -> VERTICAL_LR
            else -> HORIZONTAL_LTR
        }
    }
}

/**
 * Transient per-chapter effective renderer ownership.
 *
 * Distinct from the user's persisted [ReaderMode] preference: vertical chapters
 * temporarily use [LOGICAL_SCROLLER_X] and automatically return to the user's
 * selected mode on the next compatible horizontal chapter.
 */
enum class EffectiveReaderRenderer(val jsName: String) {
    HORIZONTAL_PAGED("HORIZONTAL_PAGED"),
    HORIZONTAL_FLOW("HORIZONTAL_FLOW"),
    LOGICAL_SCROLLER_X("LOGICAL_SCROLLER_X");

    companion object {
        fun fromJs(raw: String?, fallbackMode: ReaderMode): EffectiveReaderRenderer = when (raw?.trim()?.uppercase()) {
            "LOGICAL_SCROLLER_X" -> LOGICAL_SCROLLER_X
            "HORIZONTAL_PAGED" -> HORIZONTAL_PAGED
            "HORIZONTAL_FLOW" -> HORIZONTAL_FLOW
            else -> if (fallbackMode == ReaderMode.PAGED) HORIZONTAL_PAGED else HORIZONTAL_FLOW
        }
    }
}

data class ReaderAxisState(
    val axis: ReaderDocumentAxis = ReaderDocumentAxis.HORIZONTAL_LTR,
    val renderer: EffectiveReaderRenderer = EffectiveReaderRenderer.HORIZONTAL_FLOW,
    val isTemporaryCompatibility: Boolean = false,
    val naturalAxis: ReaderDocumentAxis = axis,
    val horizontalOverrideActive: Boolean = false,
    val isFixedLayout: Boolean = false
) {
    val isLogicalScrollerX: Boolean get() = renderer == EffectiveReaderRenderer.LOGICAL_SCROLLER_X
    val isVerticalAxis: Boolean get() = axis.isVertical
    val isNaturalVerticalChapter: Boolean get() = naturalAxis.isVertical
    val isRtlHorizontal: Boolean get() = axis == ReaderDocumentAxis.HORIZONTAL_RTL

    val compatibilityLabel: String?
        get() = when {
            !isTemporaryCompatibility -> null
            axis == ReaderDocumentAxis.VERTICAL_RL -> "Vertical RTL"
            axis == ReaderDocumentAxis.VERTICAL_LR -> "Vertical LTR"
            else -> "Vertical"
        }

    companion object {
        fun forMode(preferredMode: ReaderMode): ReaderAxisState = ReaderAxisState(
            axis = ReaderDocumentAxis.HORIZONTAL_LTR,
            renderer = if (preferredMode == ReaderMode.PAGED) {
                EffectiveReaderRenderer.HORIZONTAL_PAGED
            } else {
                EffectiveReaderRenderer.HORIZONTAL_FLOW
            },
            isTemporaryCompatibility = false
        )

        fun resolve(
            preferredMode: ReaderMode,
            axis: ReaderDocumentAxis,
            naturalAxis: ReaderDocumentAxis = axis,
            horizontalOverrideActive: Boolean = false,
            isFixedLayout: Boolean = false
        ): ReaderAxisState =
            if (axis.isVertical) {
                ReaderAxisState(
                    axis = axis,
                    renderer = EffectiveReaderRenderer.LOGICAL_SCROLLER_X,
                    isTemporaryCompatibility = true,
                    naturalAxis = naturalAxis,
                    horizontalOverrideActive = false,
                    isFixedLayout = isFixedLayout
                )
            } else {
                ReaderAxisState(
                    axis = axis,
                    renderer = if (preferredMode == ReaderMode.PAGED) {
                        EffectiveReaderRenderer.HORIZONTAL_PAGED
                    } else {
                        EffectiveReaderRenderer.HORIZONTAL_FLOW
                    },
                    isTemporaryCompatibility = false,
                    naturalAxis = naturalAxis,
                    horizontalOverrideActive = horizontalOverrideActive,
                    isFixedLayout = isFixedLayout
                )
            }
    }
}

/**
 * Pure anchor-first restoration order for vertical chapters under LOGICAL_SCROLLER_X.
 * Keeps persisted `pagedRatio` and `scrollOffset` semantics intact without any Room migration:
 *   - Explicit end entry (`initialPage < 0`) -> logical end (`ratio = 1.0`).
 *   - Explicit anchor ID (bookmark / TOC / footnote) -> scroll anchor into view.
 *   - Mode-switch handoff sentence -> reveal sentence along logical X.
 *   - Active TTS jump / follow sentence -> highlight and reveal along logical X.
 *   - Saved/handoff ratio (`> 0f`) -> restore logical fraction on the horizontal scroller.
 *   - Never maps horizontal Flow's `scrollOffset` (`scrollY`) onto `scrollLeft`.
 */
internal sealed class LogicalRestoreTarget {
    data object Start : LogicalRestoreTarget()
    data object End : LogicalRestoreTarget()
    data class Anchor(val id: String) : LogicalRestoreTarget()
    data class Sentence(val index: Int) : LogicalRestoreTarget()
    data class Ratio(val fraction: Float) : LogicalRestoreTarget()
}

internal fun resolveLogicalRestoreTarget(
    initialPage: Int,
    anchorId: String?,
    handoffSentence: Int?,
    activeSentence: Int,
    navigateToActiveSentence: Boolean,
    savedOrHandoffRatio: Float?
): LogicalRestoreTarget {
    if (initialPage < 0) return LogicalRestoreTarget.End
    if (!anchorId.isNullOrBlank()) return LogicalRestoreTarget.Anchor(anchorId)
    if (handoffSentence != null && handoffSentence >= 0) return LogicalRestoreTarget.Sentence(handoffSentence)
    if (navigateToActiveSentence && activeSentence >= 0) return LogicalRestoreTarget.Sentence(activeSentence)
    val ratio = savedOrHandoffRatio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0f, 1f)
    if (ratio != null) return LogicalRestoreTarget.Ratio(ratio)
    return LogicalRestoreTarget.Start
}

/**
 * Pure horizontal pull-to-chapter direction mapping for vertical-axis chapters.
 *   - vertical-rl progresses right -> left: dragging finger right (dx > 0) past end = NEXT;
 *     dragging finger left (dx < 0) past start = PREV.
 *   - vertical-lr progresses left -> right: dragging finger left (dx < 0) past end = NEXT;
 *     dragging finger right (dx > 0) past start = PREV.
 */
internal fun horizontalPullDirectionFor(
    axis: ReaderDocumentAxis,
    dx: Float,
    dy: Float,
    atStart: Boolean,
    atEnd: Boolean,
    hasPrevChapter: Boolean,
    armSlopPx: Float = 20f
): ChapterPullDirection {
    if (!axis.isVertical) return ChapterPullDirection.NONE
    if (kotlin.math.abs(dx) <= armSlopPx || kotlin.math.abs(dx) <= kotlin.math.abs(dy) * 1.15f) {
        return ChapterPullDirection.NONE
    }
    return when (axis) {
        ReaderDocumentAxis.VERTICAL_RL -> when {
            atEnd && dx > armSlopPx -> ChapterPullDirection.NEXT
            atStart && dx < -armSlopPx && hasPrevChapter -> ChapterPullDirection.PREV
            else -> ChapterPullDirection.NONE
        }
        ReaderDocumentAxis.VERTICAL_LR -> when {
            atEnd && dx < -armSlopPx -> ChapterPullDirection.NEXT
            atStart && dx > armSlopPx && hasPrevChapter -> ChapterPullDirection.PREV
            else -> ChapterPullDirection.NONE
        }
        else -> ChapterPullDirection.NONE
    }
}

// Matches VERTICAL_PULL_EDGE_TOLERANCE_PX in reader-compatibility.js.
// The JS bridge rounds both logical coordinates to whole CSS pixels.
internal const val VERTICAL_PULL_EDGE_TOLERANCE_PX = 6

/**
 * Only the last logical-scroll sample may arm a pull. Native scroll-range hints
 * can lie for negative RTL positions, so never widen the arming threshold with
 * them: canceling native scroll at 7–12px would prevent reaching the live 6px edge.
 * The actual document revalidates the same rounded coordinates on release.
 */
internal fun verticalPullEdges(position: Int?, maximum: Int?): Pair<Boolean, Boolean> {
    if (position == null || maximum == null || maximum < 0 || position !in 0..maximum) {
        return false to false
    }
    return Pair(
        position <= VERTICAL_PULL_EDGE_TOLERANCE_PX,
        maximum - position <= VERTICAL_PULL_EDGE_TOLERANCE_PX
    )
}

/** Paper translationX in dp matching the finger direction so the pull ring sits in the exposed gap. */
internal fun horizontalChapterPullOffsetDp(
    axis: ReaderDocumentAxis,
    direction: ChapterPullDirection,
    progress: Float
): Float {
    val sign = when (axis) {
        ReaderDocumentAxis.VERTICAL_RL -> when (direction) {
            ChapterPullDirection.NEXT -> 1f
            ChapterPullDirection.PREV -> -1f
            ChapterPullDirection.NONE -> 0f
        }
        ReaderDocumentAxis.VERTICAL_LR -> when (direction) {
            ChapterPullDirection.NEXT -> -1f
            ChapterPullDirection.PREV -> 1f
            ChapterPullDirection.NONE -> 0f
        }
        else -> 0f
    }
    return sign * MAX_CHAPTER_PULL_GAP_DP * progress.coerceIn(0f, 1f)
}

internal data class HorizontalEdgePullResult(
    val armedNow: Boolean = false,
    val consume: Boolean = false,
    val activeDirection: ChapterPullDirection = ChapterPullDirection.NONE,
    val progress: Float = 0f,
    val stateChanged: Boolean = false,
    val triggered: ChapterPullDirection = ChapterPullDirection.NONE
)

/**
 * Shared edge-overscroll pull detector for LOGICAL_SCROLLER_X chapters (used by both
 * EpubWebView in Flow mode and PagedWebView in Paged mode). Tracks only horizontal
 * distance dragged *after* reaching the start or end edge so normal scrolling never
 * accidentally triggers a chapter change.
 */
internal class VerticalEdgePullController {
    var activePull: ChapterPullDirection = ChapterPullDirection.NONE
        private set
    var currentProgress: Float = 0f
        private set

    private var touchStartRawX = 0f
    private var touchStartRawY = 0f
    private var lastDragRawX = 0f
    private var pullStartRawX = 0f
    private var startedAtStart = false
    private var startedAtEnd = false
    private var pullSign = 0f
    private var hasDown = false
    private var thresholdPx = 1f
    private var lastDragRawY = 0f
    private var dragSign = 0f

    fun reset(): Boolean {
        val hadState = activePull != ChapterPullDirection.NONE || currentProgress > 0f
        activePull = ChapterPullDirection.NONE
        currentProgress = 0f
        pullSign = 0f
        hasDown = false
        return hadState
    }

    fun onDown(rawX: Float, rawY: Float, atStart: Boolean, atEnd: Boolean) {
        touchStartRawX = rawX
        touchStartRawY = rawY
        lastDragRawX = rawX
        lastDragRawY = rawY
        dragSign = 0f
        hasDown = true
        startedAtStart = atStart
        startedAtEnd = atEnd
        activePull = ChapterPullDirection.NONE
        currentProgress = 0f
        pullSign = 0f
    }

    fun onMove(
        rawX: Float,
        rawY: Float,
        axis: ReaderDocumentAxis,
        atStart: Boolean,
        atEnd: Boolean,
        hasPrevChapter: Boolean,
        triggerThresholdPx: Float,
        armSlopPx: Float = 20f
    ): HorizontalEdgePullResult {
        if (!hasDown) return HorizontalEdgePullResult()
        val stepX = rawX - lastDragRawX
        val stepY = rawY - lastDragRawY
        // A deliberate reversal starts a new directional run. Do not count the
        // distance scrolled in the opposite direction toward a chapter pull.
        if (activePull == ChapterPullDirection.NONE && kotlin.math.abs(stepX) > 1f &&
            kotlin.math.abs(stepX) > kotlin.math.abs(stepY) * 1.15f) {
            val sign = kotlin.math.sign(stepX)
            if (dragSign != 0f && dragSign != sign) {
                touchStartRawX = lastDragRawX
                touchStartRawY = lastDragRawY
                startedAtStart = false
                startedAtEnd = false
            }
            dragSign = sign
        }
        val dx = rawX - touchStartRawX
        val dy = rawY - touchStartRawY
        thresholdPx = triggerThresholdPx.coerceAtLeast(1f)
        var armedNow = false

        if (activePull == ChapterPullDirection.NONE) {
            val dir = horizontalPullDirectionFor(axis, dx, dy, atStart, atEnd, hasPrevChapter, armSlopPx)
            if (dir != ChapterPullDirection.NONE) {
                activePull = dir
                pullSign = if (horizontalChapterPullOffsetDp(axis, dir, 1f) >= 0f) 1f else -1f
                pullStartRawX = when {
                    dir == ChapterPullDirection.NEXT && startedAtEnd -> touchStartRawX + pullSign * armSlopPx
                    dir == ChapterPullDirection.PREV && startedAtStart -> touchStartRawX + pullSign * armSlopPx
                    else -> lastDragRawX
                }
                armedNow = true
            }
        }

        if (activePull == ChapterPullDirection.NONE) {
            lastDragRawX = rawX
            lastDragRawY = rawY
            return HorizontalEdgePullResult()
        }

        val pullPx = ((rawX - pullStartRawX) * pullSign).coerceAtLeast(0f)
        currentProgress = (pullPx / thresholdPx).coerceIn(0f, 1.3f)
        return HorizontalEdgePullResult(
            armedNow = armedNow,
            consume = true,
            activeDirection = activePull,
            progress = currentProgress,
            stateChanged = true
        )
    }

    fun onUpOrCancel(isUp: Boolean, rawX: Float? = null): HorizontalEdgePullResult {
        val hadPull = activePull != ChapterPullDirection.NONE
        if (hadPull && isUp && rawX != null) {
            currentProgress = (((rawX - pullStartRawX) * pullSign) / thresholdPx).coerceIn(0f, 1.3f)
        }
        val fired = if (isUp && currentProgress >= 1.0f) activePull else ChapterPullDirection.NONE
        activePull = ChapterPullDirection.NONE
        currentProgress = 0f
        pullSign = 0f
        hasDown = false
        return HorizontalEdgePullResult(
            consume = hadPull || fired != ChapterPullDirection.NONE,
            activeDirection = ChapterPullDirection.NONE,
            progress = 0f,
            stateChanged = hadPull,
            triggered = fired
        )
    }
}
