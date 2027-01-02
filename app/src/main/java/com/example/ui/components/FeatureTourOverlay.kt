package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.LexiVoiceApplication
import com.example.data.prefs.FeatureTourId
import com.example.data.prefs.TourOverlayStep
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Window-coordinate registry tracking real, live bounds and BringIntoView handles for
 * spotlight-anchored walkthrough controls. Works seamlessly across Scaffolds, ModalBottomSheets,
 * and nested Dialogs by comparing window coordinates cleanly within each window root.
 */
@OptIn(ExperimentalFoundationApi::class)
@Stable
class SpotlightTargetRegistry {
    private val windowBounds = mutableStateMapOf<String, Rect>()
    private val requesters = mutableMapOf<String, BringIntoViewRequester>()

    fun requesterFor(targetId: String): BringIntoViewRequester =
        requesters.getOrPut(targetId) { BringIntoViewRequester() }

    fun updateBounds(targetId: String, rect: Rect) {
        val prev = windowBounds[targetId]
        if (prev == null ||
            abs(prev.left - rect.left) > 0.5f ||
            abs(prev.top - rect.top) > 0.5f ||
            abs(prev.right - rect.right) > 0.5f ||
            abs(prev.bottom - rect.bottom) > 0.5f
        ) {
            windowBounds[targetId] = rect
        }
    }

    fun removeBounds(targetId: String) {
        windowBounds.remove(targetId)
    }

    fun boundsOf(targetId: String): Rect? = windowBounds[targetId]

    suspend fun bringIntoView(targetId: String) {
        runCatching {
            requesters[targetId]?.bringIntoView()
        }
    }
}

@Composable
fun rememberSpotlightTargetRegistry(): SpotlightTargetRegistry =
    remember { SpotlightTargetRegistry() }

/**
 * Registers a composable as an interactive spotlight target under [targetId].
 * No-op when [registry] is null.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tourTarget(
    registry: SpotlightTargetRegistry?,
    targetId: String
): Modifier = if (registry == null) {
    this
} else {
    composed {
        val requester = remember(registry, targetId) { registry.requesterFor(targetId) }
        DisposableEffect(registry, targetId) {
            onDispose { registry.removeBounds(targetId) }
        }
        this
            .bringIntoViewRequester(requester)
            .onGloballyPositioned { coords: LayoutCoordinates ->
                if (coords.isAttached) {
                    registry.updateBounds(targetId, coords.boundsInWindow())
                }
            }
    }
}

@Stable
class TourActivationController(
    val isActive: Boolean,
    val startGeneration: Int,
    private val onFinishPersist: () -> Unit,
    private val onHideLocal: () -> Unit
) {
    fun completeAndDismiss() {
        onHideLocal()
        onFinishPersist()
    }
}

/**
 * Reads persistent first-use status once per feature [tourId] across all entry routes
 * (Reader, Library, Book Info, Studio, Quick Listen, Settings) and exposes explicit replay state.
 */
@Composable
fun rememberTourActivation(
    tourId: FeatureTourId,
    replayRequest: Int = 0
): TourActivationController {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? LexiVoiceApplication }
    val prefsRepo = app?.preferencesRepository
    val scope = rememberCoroutineScope()

    var autoChecked by rememberSaveable(tourId.key) { mutableStateOf(false) }
    var lastReplayHandled by rememberSaveable(tourId.key) { mutableIntStateOf(replayRequest) }
    var isActive by rememberSaveable(tourId.key) { mutableStateOf(false) }
    var startGeneration by rememberSaveable(tourId.key) { mutableIntStateOf(0) }

    LaunchedEffect(tourId, prefsRepo) {
        if (!autoChecked) {
            autoChecked = true
            val state = prefsRepo?.getFeatureTourStateOnce()
            if (state?.shouldShowOnOpen(tourId) == true) {
                isActive = true
                startGeneration++
            }
        }
    }

    LaunchedEffect(replayRequest) {
        if (replayRequest > lastReplayHandled) {
            lastReplayHandled = replayRequest
            isActive = true
            startGeneration++
        }
    }

    return TourActivationController(
        isActive = isActive,
        startGeneration = startGeneration,
        onHideLocal = { isActive = false },
        onFinishPersist = {
            scope.launch {
                prefsRepo?.markFeatureTourCompleted(tourId)
            }
        }
    )
}

/**
 * Non-blocking, control-anchored spotlight overlay:
 * - Splits the dim scrim into four regions around the measured target bounds so clicks, toggles,
 *   typing, sliders, and list taps go directly through to the real UI control underneath.
 * - Positions the explanation callout strictly above or below the highlighted control—never on
 *   top of it—and scrolls offscreen controls into view automatically.
 * - Presents "Walkthrough finished!" at the end with "Continue with these settings" (default)
 *   or "Start over" (resets uncommitted wizard inputs only).
 */
@Composable
fun FeatureTourSpotlightOverlay(
    tourId: FeatureTourId,
    visible: Boolean,
    step: TourOverlayStep,
    registry: SpotlightTargetRegistry,
    onNextStep: () -> Unit,
    onBackStep: () -> Unit,
    onSkip: () -> Unit,
    onContinueWithSettings: () -> Unit,
    onStartOver: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    var containerPosInWindow by remember { mutableStateOf(Offset.Zero) }

    // Scroll target smoothly into view whenever a new target activates.
    LaunchedEffect(step.phaseId, step.targetId) {
        val targetId = step.targetId
        if (!step.isFinished && targetId != null) {
            registry.bringIntoView(targetId)
        }
    }

    BackHandler(enabled = visible) {
        when {
            step.isFinished -> onContinueWithSettings()
            step.canGoBack -> onBackStep()
            else -> onSkip()
        }
    }

    val safeInsets = WindowInsets.safeDrawing
    val safeTopInsetPx = safeInsets.getTop(density).toFloat()
    val safeBottomInsetPx = safeInsets.getBottom(density).toFloat()

    val infiniteTransition = rememberInfiniteTransition(label = "spotlight_pulse")
    val pulseFraction by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Reverse
        ),
        label = "spotlight_pulse_alpha"
    )
    val effectivePulse = if (reducedMotion) 0.5f else pulseFraction

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .zIndex(50f)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    containerPosInWindow = coords.positionInWindow()
                }
            }
            .testTag("feature_tour_overlay_${tourId.key}")
    ) {
        val fullW = constraints.maxWidth.toFloat()
        val fullH = constraints.maxHeight.toFloat()
        val safeTopPx = (safeTopInsetPx + with(density) { 8.dp.toPx() }).coerceAtLeast(0f)
        val safeBottomPx = (fullH - safeBottomInsetPx - with(density) { 8.dp.toPx() })
            .coerceAtLeast(safeTopPx + 1f)

        val targetPadPx = with(density) { 5.dp.toPx() }
        val rawWindowRect = if (!step.isFinished) step.targetId?.let { registry.boundsOf(it) } else null
        val localTargetRect: Rect? = rawWindowRect?.let { r ->
            val left = (r.left - containerPosInWindow.x - targetPadPx).coerceIn(0f, fullW)
            val top = (r.top - containerPosInWindow.y - targetPadPx).coerceIn(0f, fullH)
            val right = (r.right - containerPosInWindow.x + targetPadPx).coerceIn(0f, fullW)
            val bottom = (r.bottom - containerPosInWindow.y + targetPadPx).coerceIn(0f, fullH)
            if (right - left > 4f && bottom - top > 4f) Rect(left, top, right, bottom) else null
        }

        val scrimColor = Color.Black.copy(alpha = 0.54f)
        val noConsumeInteraction = remember { MutableInteractionSource() }

        if (localTargetRect == null || step.isFinished) {
            // Centered modal state ("Walkthrough finished!" or temporarily unmeasured target).
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor)
                    .clickable(
                        interactionSource = noConsumeInteraction,
                        indication = null,
                        onClick = {}
                    )
            )
        } else {
            // Four outer scrim bands keep the spotlight target rectangle 100% open to real touches.
            val t = localTargetRect.top
            val b = localTargetRect.bottom
            val l = localTargetRect.left
            val r = localTargetRect.right

            if (t > 0f) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(0, 0) }
                        .size(
                            width = with(density) { fullW.toDp() },
                            height = with(density) { t.toDp() }
                        )
                        .background(scrimColor)
                )
            }
            if (fullH - b > 0f) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(0, b.roundToInt()) }
                        .size(
                            width = with(density) { fullW.toDp() },
                            height = with(density) { (fullH - b).toDp() }
                        )
                        .background(scrimColor)
                )
            }
            val midH = (b - t).coerceAtLeast(0f)
            if (l > 0f && midH > 0f) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(0, t.roundToInt()) }
                        .size(
                            width = with(density) { l.toDp() },
                            height = with(density) { midH.toDp() }
                        )
                        .background(scrimColor)
                )
            }
            if (fullW - r > 0f && midH > 0f) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(r.roundToInt(), t.roundToInt()) }
                        .size(
                            width = with(density) { (fullW - r).toDp() },
                            height = with(density) { midH.toDp() }
                        )
                        .background(scrimColor)
                )
            }

            // Crisp non-blocking spotlight border ring around the active control.
            val primaryColor = MaterialTheme.colorScheme.primary
            val outerGlowColor = primaryColor.copy(alpha = 0.25f + (0.20f * effectivePulse))
            val radiusPx = with(density) { 12.dp.toPx() }
            val strokePx = with(density) { 3.dp.toPx() }
            val outerStrokePx = with(density) { 7.dp.toPx() }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val topLeft = Offset(l, t)
                val rectSize = Size(r - l, b - t)
                drawRoundRect(
                    color = outerGlowColor,
                    topLeft = topLeft,
                    size = rectSize,
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                    style = Stroke(width = outerStrokePx)
                )
                drawRoundRect(
                    color = primaryColor,
                    topLeft = topLeft,
                    size = rectSize,
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                    style = Stroke(width = strokePx)
                )
            }
        }

        // Compute non-overlapping placement for the compact explanation callout.
        val gapPx = with(density) { 12.dp.toPx() }
        val minPreferredGapPx = with(density) { 165.dp.toPx() }
        val placeBelow: Boolean
        val cardMaxHeightPx: Float
        val regionTopPx: Float
        val regionHeightPx: Float

        if (localTargetRect == null || step.isFinished) {
            placeBelow = false
            regionTopPx = safeTopPx
            regionHeightPx = (safeBottomPx - safeTopPx).coerceAtLeast(160f)
            cardMaxHeightPx = regionHeightPx
        } else {
            val spaceAbove = (localTargetRect.top - safeTopPx - gapPx).coerceAtLeast(0f)
            val spaceBelow = (safeBottomPx - localTargetRect.bottom - gapPx).coerceAtLeast(0f)
            placeBelow = spaceBelow >= minPreferredGapPx || spaceBelow >= spaceAbove
            if (placeBelow) {
                regionTopPx = (localTargetRect.bottom + gapPx).coerceAtMost(safeBottomPx)
                regionHeightPx = (safeBottomPx - regionTopPx).coerceAtLeast(0f)
            } else {
                regionTopPx = safeTopPx
                regionHeightPx = spaceAbove
            }
            cardMaxHeightPx = max(regionHeightPx, with(density) { 112.dp.toPx() })
        }

        val regionAlignment = when {
            localTargetRect == null || step.isFinished -> Alignment.Center
            placeBelow -> Alignment.TopCenter
            else -> Alignment.BottomCenter
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(0, regionTopPx.roundToInt()) }
                .size(
                    width = with(density) { fullW.toDp() },
                    height = with(density) { regionHeightPx.coerceAtLeast(with(density) { 112.dp.toPx() }).toDp() }
                )
                .padding(horizontal = 16.dp),
            contentAlignment = regionAlignment
        ) {
            SpotlightCalloutCard(
                tourId = tourId,
                step = step,
                maxCardHeight = with(density) { cardMaxHeightPx.toDp() },
                onNextStep = onNextStep,
                onBackStep = onBackStep,
                onSkip = onSkip,
                onContinueWithSettings = onContinueWithSettings,
                onStartOver = onStartOver
            )
        }
    }
}

@Composable
private fun SpotlightCalloutCard(
    tourId: FeatureTourId,
    step: TourOverlayStep,
    maxCardHeight: androidx.compose.ui.unit.Dp,
    onNextStep: () -> Unit,
    onBackStep: () -> Unit,
    onSkip: () -> Unit,
    onContinueWithSettings: () -> Unit,
    onStartOver: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 480.dp)
            .heightIn(max = maxCardHeight)
            .testTag("feature_tour_callout_${tourId.key}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "${tourId.title} guide",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = if (step.isFinished) "Finished" else "Step ${step.stepNumber} of ${step.totalSteps}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("feature_tour_step_counter")
                    )
                }
                if (!step.isFinished) {
                    OutlinedButton(
                        onClick = onSkip,
                        border = BorderStroke(1.25.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("feature_tour_skip_button")
                    ) {
                        Text(
                            text = "Skip",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Progress bar
            val progressFraction = if (step.totalSteps > 0) {
                (step.stepNumber.toFloat() / step.totalSteps.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = step.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .semantics { heading() }
                        .testTag("feature_tour_step_title")
                )
                Text(
                    text = step.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("feature_tour_step_body")
                )
                val blocked = step.blockedReason
                val hint = step.actionHint
                if (!blocked.isNullOrBlank()) {
                    Text(
                        text = blocked,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("feature_tour_blocked_reason")
                    )
                } else if (!hint.isNullOrBlank()) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("feature_tour_action_hint")
                    )
                }
            }

            if (step.isFinished) {
                Spacer(Modifier.height(2.dp))
                Button(
                    onClick = onContinueWithSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("feature_tour_continue_button")
                ) {
                    Text("Continue with these settings")
                }
                OutlinedButton(
                    onClick = onStartOver,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("feature_tour_start_over_button")
                ) {
                    Text("Start over")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (step.canGoBack) {
                        TextButton(
                            onClick = onBackStep,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("feature_tour_back_button")
                        ) {
                            Text("Back")
                        }
                    } else {
                        Spacer(Modifier.width(4.dp))
                    }
                    val nextLabel = step.nextButtonLabel
                    if (!nextLabel.isNullOrBlank()) {
                        Button(
                            onClick = onNextStep,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("feature_tour_next_button")
                        ) {
                            Text(nextLabel)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Standard 48.dp replay icon button for feature screen headers and sheets.
 */
@Composable
fun FeatureTourReplayButton(
    tourId: FeatureTourId,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .testTag("feature_tour_replay_${tourId.key}")
            .semantics {
                contentDescription = "Replay ${tourId.title} walkthrough"
            }
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
