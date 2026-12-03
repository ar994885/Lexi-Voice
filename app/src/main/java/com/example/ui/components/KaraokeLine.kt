package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.audiobook.WordTiming
import com.example.tts.WordSegmentation
import android.provider.Settings

/**
 * The live subtitle line, word by word.
 *
 * This is the Apple Music treatment at word granularity: the word being spoken lifts and
 * brightens on its own onset, words already spoken stay at full contrast, and the rest
 * wait dim. It is confined to the box the screen already has — the box keeps its bounds,
 * corner radius, background and padding, and only the words inside it change.
 *
 * Layout is deliberately boring: the same text style as before, one [FlowRow] that wraps
 * where the old paragraph did, and scale applied through [graphicsLayer] so nothing is
 * measured differently while it animates. A scale that reached the layout would move the
 * line under the reader mid-sentence, which is the one thing this must not do.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KaraokeLine(
    text: String,
    timings: List<WordTiming>,
    clockMs: Long,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    maxLines: Int = 5
) {
    val words = remember(text) { WordSegmentation.words(text) }
    if (words.isEmpty() || timings.isEmpty()) {
        // No timings (an unsegmented line, or a sentence made only of punctuation):
        // show it exactly as the box always has.
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
            textAlign = TextAlign.Center,
            maxLines = maxLines,
            modifier = modifier
        )
        return
    }

    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val lit = MaterialTheme.colorScheme.onSurface
    val reducedMotion = rememberReducedMotion()
    // One line box for every word, taken from the style the box already used. Fixed
    // rather than per-word: a token whose scale animation changed its line height would
    // reflow the line under the reader mid-sentence, which the box must never do.
    val wordStyle = MaterialTheme.typography.bodyMedium.copy(
        lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
    )

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        maxLines = maxLines
    ) {
        words.forEachIndexed { index, word ->
            val timing = timings.getOrNull(index) ?: return@forEachIndexed
            // The token carries the punctuation and the space after the word, so the
            // wrapped line reads exactly like the sentence it replaces.
            val endExclusive = words.getOrNull(index + 1)?.start ?: text.length
            val token = text.substring(word.start, endExclusive.coerceAtLeast(word.end))

            val started = clockMs >= timing.startMs
            val speaking = isPlaying && clockMs >= timing.startMs && clockMs < timing.endMs

            KaraokeWord(
                token = token,
                style = wordStyle,
                started = started,
                speaking = speaking,
                durationMs = timing.durationMs,
                reducedMotion = reducedMotion,
                dimColor = dim,
                litColor = lit
            )
        }
    }
}

@Composable
private fun KaraokeWord(
    token: String,
    style: androidx.compose.ui.text.TextStyle,
    started: Boolean,
    speaking: Boolean,
    durationMs: Long,
    reducedMotion: Boolean,
    dimColor: Color,
    litColor: Color
) {
    val color by animateColorAsState(
        targetValue = if (started) litColor else dimColor,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else COLOR_MS, easing = LinearEasing),
        label = "karaoke_word_color"
    )

    val scale = remember { Animatable(1f) }
    LaunchedEffect(started, speaking, reducedMotion, durationMs) {
        if (reducedMotion || !started) {
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        // Onset: a short lift, then back. Never more than 1.06, so a glyph cannot reach
        // the rounded corner of the box.
        scale.animateTo(1.06f, tween(ONSET_UP_MS, easing = LinearEasing))
        scale.animateTo(1f, tween(ONSET_DOWN_MS, easing = LinearEasing))

        // A held word — a long one — undulates gently for the rest of its duration. This
        // is the one effect that still reads well when an estimated onset is a little
        // late, because it is not tied to the moment the word begins.
        if (speaking && durationMs >= LONG_WORD_MS) {
            while (true) {
                scale.animateTo(PULSE_SCALE, tween(PULSE_MS, easing = FastOutSlowInEasing))
                scale.animateTo(1f, tween(PULSE_MS, easing = FastOutSlowInEasing))
            }
        }
    }

    Text(
        text = token,
        style = style,
        color = color,
        maxLines = 1,
        modifier = Modifier.graphicsLayer {
            // Graphics-layer scale only: no font size, no layout, no reflow.
            scaleX = scale.value
            scaleY = scale.value
        }
    )
}

/**
 * True when the user has turned animations off. Read from the system animator scale so
 * the same switch that disables other transitions disables the scale and the pulse here;
 * the colour change stays, because that is what carries the meaning.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }
}

private const val COLOR_MS = 90
private const val ONSET_UP_MS = 90
private const val ONSET_DOWN_MS = 110
private const val PULSE_MS = 200
private const val PULSE_SCALE = 1.025f
private const val LONG_WORD_MS = 450L
