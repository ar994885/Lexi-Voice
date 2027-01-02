package com.example.ui.components

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.LocalAppMotionMode
import com.example.data.prefs.LocalTouchVibrationEnabled
import com.example.data.prefs.performChromeHaptic
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Resolves the effective app-chrome motion mode by combining the user's preference with the
 * system accessibility animator duration scale. Never overrides reader page-turn animations.
 */
fun resolveEffectiveMotionMode(
    userMode: AppMotionMode,
    systemAnimatorScale: Float
): AppMotionMode = when {
    systemAnimatorScale <= 0f -> AppMotionMode.OFF
    userMode == AppMotionMode.OFF -> AppMotionMode.OFF
    systemAnimatorScale < 0.99f && userMode == AppMotionMode.FULL -> AppMotionMode.REDUCED
    else -> userMode
}

@Composable
fun rememberEffectiveAppMotionMode(): AppMotionMode {
    val context = LocalContext.current
    val userMode = LocalAppMotionMode.current
    val systemScale = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
    }
    return resolveEffectiveMotionMode(userMode, systemScale)
}

/** Normalized morph state for the Tentako-inspired book-particle ↔ audio-waveform sequence. */
data class ParticleMorphState(
    /** 0 = scattered cloud, 1 = gathered open-book form. */
    val gatherFactor: Float,
    /** 0 = open book form, 1 = dispersed audio-waveform bars. */
    val waveFactor: Float,
    /** Subtle breathing alpha for particle brightness during transitions. */
    val pulse: Float
)

/**
 * Computes smooth gather → hold book → disperse into audio waveform → settle back fractions
 * from a repeating `0f..1f` cycle.
 */
fun particleMorphState(cycleFraction: Float): ParticleMorphState {
    val t = ((cycleFraction % 1f) + 1f) % 1f
    return when {
        t < 0.28f -> {
            val u = easeInOutCubic(t / 0.28f)
            ParticleMorphState(gatherFactor = u, waveFactor = 0f, pulse = 0.72f + 0.28f * u)
        }
        t < 0.46f -> {
            val u = (t - 0.28f) / 0.18f
            ParticleMorphState(
                gatherFactor = 1f,
                waveFactor = 0f,
                pulse = 0.92f + 0.08f * sin(u * PI.toFloat())
            )
        }
        t < 0.78f -> {
            val u = easeInOutCubic((t - 0.46f) / 0.32f)
            ParticleMorphState(gatherFactor = 1f, waveFactor = u, pulse = 0.88f + 0.12f * u)
        }
        else -> {
            val u = easeInOutCubic((t - 0.78f) / 0.22f)
            ParticleMorphState(
                gatherFactor = 1f - u,
                waveFactor = 1f - u,
                pulse = 1f - 0.28f * u
            )
        }
    }
}

/** Gate preventing a loading indicator from flashing during instant operations. */
fun shouldShowDelayedLoader(
    isLoading: Boolean,
    elapsedMillis: Long,
    delayMillis: Long = 250L
): Boolean = isLoading && elapsedMillis >= delayMillis

/** Clamps pull-to-refresh drag distance fraction for smooth finger tracking and overshoot. */
fun computePullIndicatorFraction(distanceFraction: Float): Float =
    distanceFraction.coerceIn(0f, 1.35f)

private fun easeInOutCubic(x: Float): Float {
    val c = x.coerceIn(0f, 1f)
    return if (c < 0.5f) 4f * c * c * c else 1f - (-2f * c + 2f).let { it * it * it } / 2f
}

private data class BlockParticle(
    val scatterX: Float,
    val scatterY: Float,
    val bookX: Float,
    val bookY: Float,
    val waveX: Float,
    val waveY: Float,
    val sizeFactor: Float,
    val phaseOffset: Float
)

private fun buildParticles(count: Int): List<BlockParticle> = List(count) { i ->
    val ratio = if (count > 1) i.toFloat() / (count - 1).toFloat() else 0.5f
    val angle = ratio * (2.0 * PI) + (i % 3) * 0.22
    val radius = 0.72f + ((i * 7) % 5) * 0.06f
    val sx = cos(angle).toFloat() * radius
    val sy = sin(angle).toFloat() * radius * 0.85f

    // Open-book contour: left page, spine, right page
    val side = if (i < count / 2) -1f else 1f
    val sideIdx = if (i < count / 2) i else i - count / 2
    val sideCount = (count / 2).coerceAtLeast(1)
    val u = sideIdx.toFloat() / (sideCount - 1).coerceAtLeast(1).toFloat()
    val bx = side * (0.10f + u * 0.66f)
    val by = if (sideIdx % 2 == 0) {
        -0.24f - sin(u * PI).toFloat() * 0.14f
    } else {
        0.22f - sin(u * PI).toFloat() * 0.10f
    }

    // Symmetrical audio waveform bar crest
    val wx = -0.82f + ratio * 1.64f
    val envelope = sin(ratio * PI).toFloat().coerceAtLeast(0.18f)
    val barHeights = floatArrayOf(0.24f, 0.56f, 0.38f, 0.82f, 0.46f)
    val wy = (if (i % 2 == 0) -1f else 1f) * barHeights[i % barHeights.size] * (0.45f + 0.55f * envelope)

    BlockParticle(
        scatterX = sx,
        scatterY = sy,
        bookX = bx,
        bookY = by,
        waveX = wx,
        waveY = wy,
        sizeFactor = 0.78f + (i % 3) * 0.18f,
        phaseOffset = i * 0.45f
    )
}

private val FULL_PARTICLES = buildParticles(24)
private val REDUCED_PARTICLES = buildParticles(12)

/**
 * Stateless Canvas renderer for LexiVoice's original Tentako-inspired rounded-square
 * particle mark that gathers into an open book and disperses into an audio waveform.
 */
@Composable
fun BookWaveformParticleCanvas(
    morph: ParticleMorphState,
    cycleFraction: Float,
    motionMode: AppMotionMode,
    primary: Color,
    secondary: Color,
    tertiary: Color,
    modifier: Modifier = Modifier
) {
    val particles = if (motionMode == AppMotionMode.REDUCED) REDUCED_PARTICLES else FULL_PARTICLES

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) * 0.42f

        // Subtle ambient ring when gathered
        val ringAlpha = (0.04f + 0.08f * morph.gatherFactor) * (1f - 0.35f * morph.waveFactor)
        drawCircle(
            color = primary.copy(alpha = ringAlpha),
            radius = r * (1.02f + 0.08f * morph.waveFactor),
            center = Offset(cx, cy)
        )

        // Crisp open-book spine & page outline strongest in the gathered book phase
        val bookAlpha = (morph.gatherFactor * (1f - morph.waveFactor * 0.85f)).coerceIn(0f, 1f)
        if (bookAlpha > 0.04f) {
            val stroke = Stroke(
                width = (minOf(w, h) * 0.036f).coerceIn(1.5.dp.toPx(), 3.2.dp.toPx()),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val leftPage = Path().apply {
                moveTo(cx, cy + r * 0.30f)
                cubicTo(cx - r * 0.26f, cy + r * 0.16f, cx - r * 0.56f, cy + r * 0.20f, cx - r * 0.72f, cy + r * 0.28f)
                lineTo(cx - r * 0.72f, cy - r * 0.22f)
                cubicTo(cx - r * 0.48f, cy - r * 0.32f, cx - r * 0.22f, cy - r * 0.28f, cx, cy - r * 0.12f)
            }
            val rightPage = Path().apply {
                moveTo(cx, cy + r * 0.30f)
                cubicTo(cx + r * 0.26f, cy + r * 0.16f, cx + r * 0.56f, cy + r * 0.20f, cx + r * 0.72f, cy + r * 0.28f)
                lineTo(cx + r * 0.72f, cy - r * 0.22f)
                cubicTo(cx + r * 0.48f, cy - r * 0.32f, cx + r * 0.22f, cy - r * 0.28f, cx, cy - r * 0.12f)
            }
            drawPath(leftPage, color = primary.copy(alpha = bookAlpha * 0.9f), style = stroke)
            drawPath(rightPage, color = primary.copy(alpha = bookAlpha * 0.9f), style = stroke)
            drawLine(
                color = primary.copy(alpha = bookAlpha * 0.9f),
                start = Offset(cx, cy - r * 0.12f),
                end = Offset(cx, cy + r * 0.30f),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round
            )
        }

        // Audio waveform vertical bars emerge smoothly as particles disperse into waveFactor -> 1
        if (morph.waveFactor > 0.08f) {
            val barCount = if (motionMode == AppMotionMode.REDUCED) 7 else 9
            val span = r * 1.62f
            val startX = cx - span / 2f
            val step = if (barCount > 1) span / (barCount - 1) else 0f
            val baseAmps = floatArrayOf(0.24f, 0.48f, 0.34f, 0.72f, 0.88f, 0.68f, 0.38f, 0.52f, 0.26f)
            val barWidth = (minOf(w, h) * 0.044f).coerceIn(2.dp.toPx(), 4.5.dp.toPx())
            for (i in 0 until barCount) {
                val x = startX + i * step
                val waveOsc = if (motionMode == AppMotionMode.FULL) {
                    0.68f + 0.32f * sin(cycleFraction * 2.0 * PI + i * 0.62).toFloat()
                } else {
                    1f
                }
                val halfH = r * 0.64f * baseAmps[i % baseAmps.size] * morph.waveFactor * waveOsc
                val barColor = if (i % 2 == 0) primary else tertiary
                drawLine(
                    color = barColor.copy(alpha = (morph.waveFactor * 0.92f).coerceIn(0f, 1f)),
                    start = Offset(x, cy - halfH),
                    end = Offset(x, cy + halfH),
                    strokeWidth = barWidth,
                    cap = StrokeCap.Round
                )
            }
        }

        // Tentako-inspired crisp rounded-square particles morphing scatter → book → waveform
        val baseBlockSize = (minOf(w, h) * 0.078f).coerceIn(2.8.dp.toPx(), 6.8.dp.toPx())
        particles.forEachIndexed { idx, p ->
            val gatheredX = lerpFloat(p.scatterX, p.bookX, morph.gatherFactor)
            val gatheredY = lerpFloat(p.scatterY, p.bookY, morph.gatherFactor)
            val waveJitter = if (motionMode == AppMotionMode.FULL && morph.waveFactor > 0.05f) {
                sin(cycleFraction * 2.0 * PI + p.phaseOffset).toFloat() * 0.08f * morph.waveFactor
            } else {
                0f
            }
            val finalX = cx + lerpFloat(gatheredX, p.waveX, morph.waveFactor) * r
            val finalY = cy + (lerpFloat(gatheredY, p.waveY, morph.waveFactor) + waveJitter) * r
            val blockColor = when (idx % 3) {
                0 -> primary
                1 -> secondary
                else -> tertiary
            }
            val blockSize = baseBlockSize * p.sizeFactor * (0.76f + 0.24f * morph.pulse)
            val alpha = (0.38f + 0.56f * morph.pulse).coerceIn(0.25f, 0.96f)
            drawRoundRect(
                color = blockColor.copy(alpha = alpha),
                topLeft = Offset(finalX - blockSize / 2f, finalY - blockSize / 2f),
                size = Size(blockSize, blockSize),
                cornerRadius = CornerRadius(blockSize * 0.28f, blockSize * 0.28f)
            )
        }
    }
}

private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

/**
 * Animated or static book-particle ↔ audio-waveform mark that respects user and system
 * motion preferences. Only allocates an animation ticker when actively visible and in motion.
 */
@Composable
fun BookWaveformParticleMark(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    size: Dp = 72.dp,
    manualCycleFraction: Float? = null,
    overrideMotionMode: AppMotionMode? = null
) {
    val effectiveMode = overrideMotionMode ?: rememberEffectiveAppMotionMode()
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary

    val cycleFraction: Float = when {
        manualCycleFraction != null -> manualCycleFraction
        !active || effectiveMode == AppMotionMode.OFF -> 0.42f
        else -> {
            val transition = rememberInfiniteTransition(label = "book_waveform_particles")
            val duration = if (effectiveMode == AppMotionMode.FULL) 2200 else 1600
            val animated by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = duration, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "particle_cycle"
            )
            animated
        }
    }

    val morph = when {
        manualCycleFraction != null -> particleMorphState(manualCycleFraction)
        !active || effectiveMode == AppMotionMode.OFF -> ParticleMorphState(
            gatherFactor = 1f,
            waveFactor = 0.35f,
            pulse = 1f
        )
        effectiveMode == AppMotionMode.REDUCED -> {
            val wavePulse = 0.25f + 0.50f * (0.5f + 0.5f * sin(cycleFraction * 2.0 * PI).toFloat())
            ParticleMorphState(
                gatherFactor = 1f,
                waveFactor = wavePulse,
                pulse = 0.85f + 0.15f * wavePulse
            )
        }
        else -> particleMorphState(cycleFraction)
    }

    BookWaveformParticleCanvas(
        morph = morph,
        cycleFraction = cycleFraction,
        motionMode = effectiveMode,
        primary = primary,
        secondary = secondary,
        tertiary = tertiary,
        modifier = modifier.size(size)
    )
}

/**
 * Shared centered particle loader for genuine longer operations in Library, Book Info, and Studio.
 * Keeps truthful status text visible in all motion modes (including Off / reduced motion).
 */
@Composable
fun CenteredBookWaveformLoader(
    label: String,
    detail: String? = null,
    modifier: Modifier = Modifier
) {
    val effectiveMode = rememberEffectiveAppMotionMode()
    Box(
        modifier = modifier
            .fillMaxSize()
            .semantics {
                contentDescription = if (detail.isNullOrBlank()) label else "$label. $detail"
                liveRegion = LiveRegionMode.Polite
            }
            .testTag("centered_particle_loader"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 28.dp)
        ) {
            BookWaveformParticleMark(
                size = 84.dp,
                active = true,
                overrideMotionMode = effectiveMode
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * Shows [CenteredBookWaveformLoader] only after [isLoading] persists past [delayMillis].
 * Disappears immediately when [isLoading] becomes false — never introduces artificial waiting.
 */
@Composable
fun DelayedCenteredParticleLoader(
    isLoading: Boolean,
    label: String,
    detail: String? = null,
    delayMillis: Long = 250L,
    modifier: Modifier = Modifier
) {
    val effectiveMode = rememberEffectiveAppMotionMode()
    var showLoader by remember { mutableStateOf(false) }

    LaunchedEffect(isLoading, delayMillis) {
        if (isLoading) {
            delay(delayMillis)
            showLoader = true
        } else {
            showLoader = false
        }
    }

    val visible = isLoading && showLoader
    AnimatedVisibility(
        visible = visible,
        enter = if (effectiveMode == AppMotionMode.OFF) {
            fadeIn(tween(0))
        } else {
            fadeIn(tween(180, easing = FastOutSlowInEasing))
        },
        exit = if (effectiveMode == AppMotionMode.OFF) {
            fadeOut(tween(0))
        } else {
            fadeOut(tween(120, easing = FastOutSlowInEasing))
        },
        modifier = modifier
    ) {
        CenteredBookWaveformLoader(label = label, detail = detail)
    }
}

/**
 * Pull-to-refresh container with a Tentako-inspired particle-book-to-waveform indicator.
 * Tracks the user's finger directly, provides clear threshold feedback, fires restrained haptics
 * synchronized with threshold crossing and release (honoring the separate vibration toggle),
 * settles smoothly, and deduplicates repeated pulls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LexiPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = "library_pull_to_refresh",
    content: @Composable BoxScope.() -> Unit
) {
    val state = rememberPullToRefreshState()
    val view = LocalView.current
    val vibrationEnabled = LocalTouchVibrationEnabled.current
    val effectiveMode = rememberEffectiveAppMotionMode()
    var crossedThreshold by remember { mutableStateOf(false) }
    var pendingReleaseSettle by remember { mutableStateOf(false) }

    val fraction = computePullIndicatorFraction(state.distanceFraction)

    // Synchronized restrained haptic on crossing the pull threshold (once per pull gesture).
    LaunchedEffect(fraction, isRefreshing, vibrationEnabled) {
        if (isRefreshing) {
            crossedThreshold = false
            return@LaunchedEffect
        }
        if (fraction >= 1f && !crossedThreshold) {
            crossedThreshold = true
            performChromeHaptic(view, vibrationEnabled)
        } else if (fraction < 0.78f && crossedThreshold) {
            crossedThreshold = false
        }
    }

    // Safety net: if onRefresh leaves isRefreshing false (instant no-op or immediate failure),
    // explicitly settle the indicator back to hidden on the next frame instead of leaving it stuck.
    LaunchedEffect(pendingReleaseSettle, isRefreshing, effectiveMode) {
        if (!pendingReleaseSettle) return@LaunchedEffect
        if (isRefreshing) {
            pendingReleaseSettle = false
            return@LaunchedEffect
        }
        withFrameNanos { }
        if (!isRefreshing) {
            if (state.distanceFraction > 0f) {
                runCatching {
                    if (effectiveMode == AppMotionMode.OFF) {
                        state.snapTo(0f)
                    } else {
                        state.animateToHidden()
                    }
                }
            }
            pendingReleaseSettle = false
        }
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = {
            if (!isRefreshing) {
                performChromeHaptic(view, vibrationEnabled)
                pendingReleaseSettle = true
                onRefresh()
            }
        },
        state = state,
        modifier = modifier.testTag(testTag),
        indicator = {
            LexiPullToRefreshParticleIndicator(
                state = state,
                isRefreshing = isRefreshing,
                motionMode = effectiveMode,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        },
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LexiPullToRefreshParticleIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    motionMode: AppMotionMode,
    modifier: Modifier = Modifier
) {
    val rawFraction = computePullIndicatorFraction(state.distanceFraction)
    val targetProgress = if (isRefreshing) 1f else rawFraction
    val settledFraction by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = when (motionMode) {
            AppMotionMode.FULL -> spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
            AppMotionMode.REDUCED -> tween(durationMillis = 160, easing = FastOutSlowInEasing)
            AppMotionMode.OFF -> snap()
        },
        label = "pull_settle"
    )

    if (settledFraction <= 0.02f && !isRefreshing) return

    val atThreshold = !isRefreshing && rawFraction >= 1f
    val verticalOffsetPx = (settledFraction.coerceAtMost(1.25f) * 56f)
    val scale = (0.72f + 0.28f * settledFraction.coerceAtMost(1f)) +
        if (atThreshold && motionMode == AppMotionMode.FULL) 0.06f else 0f
    val alpha = (settledFraction * 1.6f).coerceIn(0f, 1f)

    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary

    Surface(
        shape = CircleShape,
        color = if (atThreshold || isRefreshing) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            width = if (atThreshold) 1.5.dp else 1.dp,
            color = if (atThreshold || isRefreshing) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        tonalElevation = 2.dp,
        modifier = modifier
            .offset { IntOffset(x = 0, y = verticalOffsetPx.dp.roundToPx() - 28.dp.roundToPx()) }
            .scale(scale)
            .alpha(alpha)
            .size(48.dp)
            .testTag("pull_to_refresh_particle_indicator")
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isRefreshing) {
                BookWaveformParticleMark(
                    size = 36.dp,
                    active = true,
                    overrideMotionMode = motionMode
                )
            } else {
                // Directly track finger pull: scattered particles gather into an open book at threshold.
                val gather = rawFraction.coerceIn(0f, 1f)
                BookWaveformParticleCanvas(
                    morph = ParticleMorphState(
                        gatherFactor = gather,
                        waveFactor = if (atThreshold) 0.18f else 0f,
                        pulse = 0.65f + 0.35f * gather
                    ),
                    cycleFraction = gather * 0.45f,
                    motionMode = motionMode,
                    primary = primary,
                    secondary = secondary,
                    tertiary = tertiary,
                    modifier = Modifier.size(36.dp)
                )
            }
        }
    }
}

/**
 * Triggers a one-shot Tentako-inspired gather-to-waveform preview animation respecting
 * user & system motion settings.
 */
@Composable
fun rememberOneShotParticleProgress(
    triggerCount: Int,
    motionMode: AppMotionMode
): Float {
    val anim = remember { Animatable(0.42f) }
    LaunchedEffect(triggerCount, motionMode) {
        if (triggerCount <= 0) return@LaunchedEffect
        when (motionMode) {
            AppMotionMode.FULL -> {
                anim.snapTo(0f)
                anim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 1150, easing = FastOutSlowInEasing)
                )
            }
            AppMotionMode.REDUCED -> {
                anim.snapTo(0.32f)
                anim.animateTo(
                    targetValue = 0.72f,
                    animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing)
                )
            }
            AppMotionMode.OFF -> {
                anim.snapTo(0.42f)
            }
        }
    }
    return anim.value
}
