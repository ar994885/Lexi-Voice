package com.example.ui.components

import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import com.example.audiobook.SubtitlePiece
import com.example.audiobook.SubtitleWindow
import com.example.audiobook.WordTiming
import com.example.tts.WordSegmentation

/**
 * The live subtitle, word by word, inside the box the player already has.
 *
 * The box keeps its bounds, corner radius, background, 14 dp insets and five-line cap.
 * What changed is what happens inside it: instead of one karaoke sentence (or a whole
 * paragraph with no following at all), a fitted paragraph window is drawn, and only the
 * sentence being spoken carries the karaoke treatment. Neighbouring sentences are plain
 * text in the box's normal colour — they never dim, scale or pulse.
 *
 * The wave is a soft glow on the letters of the word being read, advancing word by word
 * in speech order. It is a span style on one [Text], not a per-word composable, for two
 * reasons: the layout is then exactly the text that was measured to decide the window,
 * and a glow on a span cannot move, resize or reflow the line. There is no bar, no sweep
 * and no per-word box; the letters stay fully readable under the accent.
 */
@Composable
fun KaraokeLine(
    window: SubtitleWindow?,
    fallbackText: String,
    activeTimings: List<WordTiming>,
    clockMs: Long,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    maxLines: Int = 5
) {
    val style = subtitleBoxTextStyle()
    val plainColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
    val upcomingColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val spokenColor = MaterialTheme.colorScheme.onSurface
    val glowColor = rememberWordAccentColor()
    val reducedMotion = rememberReducedMotion()

    if (window == null || window.pieces.isEmpty()) {
        // Nothing to window (no usable timings, or a sentence that could not be mapped):
        // show the box exactly as it always has.
        Text(
            text = fallbackText,
            style = style,
            color = plainColor,
            textAlign = TextAlign.Center,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.fillMaxWidth()
        )
        return
    }

    val annotated = remember(
        window,
        activeTimings,
        clockMs,
        isPlaying,
        plainColor,
        upcomingColor,
        spokenColor,
        glowColor,
        reducedMotion
    ) {
        buildWindowText(
            window = window,
            timings = activeTimings,
            clockMs = clockMs,
            isPlaying = isPlaying,
            plainColor = plainColor,
            upcomingColor = upcomingColor,
            spokenColor = spokenColor,
            glowColor = glowColor,
            reducedMotion = reducedMotion
        )
    }

    Text(
        text = annotated,
        style = style,
        textAlign = TextAlign.Center,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.fillMaxWidth()
    )
}

/** The style the box renders with. The fit measurement must use this same style. */
@Composable
fun subtitleBoxTextStyle(): TextStyle = MaterialTheme.typography.bodyMedium

/**
 * Line count for a candidate window text at the box's real content width.
 *
 * The same [TextStyle], the same width and the same measurer the renderer uses, so the
 * window that was chosen to fit is the window that is drawn — no characters-per-line
 * budget and no second wrapping approximation.
 */
@Composable
fun rememberSubtitleLineMeasure(widthPx: Int): (String) -> Int {
    val measurer = rememberTextMeasurer()
    val style = subtitleBoxTextStyle()
    val density = LocalDensity.current
    return remember(measurer, style, widthPx, density) {
        { text: String ->
            if (text.isEmpty()) {
                0
            } else {
                measurer.measure(
                    text = AnnotatedString(text),
                    style = style,
                    constraints = Constraints(maxWidth = widthPx.coerceAtLeast(1)),
                    maxLines = Int.MAX_VALUE
                ).lineCount
            }
        }
    }
}

private fun buildWindowText(
    window: SubtitleWindow,
    timings: List<WordTiming>,
    clockMs: Long,
    isPlaying: Boolean,
    plainColor: Color,
    upcomingColor: Color,
    spokenColor: Color,
    glowColor: Color,
    reducedMotion: Boolean
): AnnotatedString {
    return buildAnnotatedString {
        window.pieces.forEachIndexed { pieceIndex, piece ->
            if (pieceIndex > 0) append(' ')
            if (!piece.isActive) {
                // A neighbouring sentence of the same paragraph: plain, always readable,
                // never dimmed and never animated.
                withStyle(SpanStyle(color = plainColor)) { append(piece.text) }
            } else {
                appendActivePiece(
                    piece = piece,
                    timings = timings,
                    clockMs = clockMs,
                    isPlaying = isPlaying,
                    upcomingColor = upcomingColor,
                    spokenColor = spokenColor,
                    glowColor = glowColor,
                    reducedMotion = reducedMotion
                )
            }
        }
    }
}

/**
 * The spoken sentence: words already read stay at full contrast, the word being read
 * carries the glow, and the words still to come sit back at lower alpha. Untimed words
 * and all punctuation are appended with their own token, so nothing disappears.
 */
private fun AnnotatedString.Builder.appendActivePiece(
    piece: SubtitlePiece,
    timings: List<WordTiming>,
    clockMs: Long,
    isPlaying: Boolean,
    upcomingColor: Color,
    spokenColor: Color,
    glowColor: Color,
    reducedMotion: Boolean
) {
    val words = WordSegmentation.words(piece.text)
    if (words.isEmpty()) {
        withStyle(SpanStyle(color = spokenColor)) { append(piece.text) }
        return
    }

    // Anything before the first word — a quote, a dash, indentation — is kept as it is.
    if (words.first().start > 0) {
        withStyle(SpanStyle(color = spokenColor)) { append(piece.text.substring(0, words.first().start)) }
    }

    words.forEachIndexed { index, word ->
        val tokenEnd = words.getOrNull(index + 1)?.start ?: piece.text.length
        val token = piece.text.substring(word.start, tokenEnd.coerceAtLeast(word.end))
        // Timings carry the sentence's own character offsets, so a slice of the sentence
        // finds its words without any positional guessing.
        val absoluteStart = piece.charStart + word.start
        val timing = timings.firstOrNull { it.charStart == absoluteStart }
        val started = timing != null && clockMs >= timing.startMs
        val speaking = timing != null && isPlaying &&
            clockMs >= timing.startMs && clockMs < timing.endMs

        val spanStyle = when {
            speaking -> wordGlowSpanStyle(
                glowColor = glowColor,
                reducedMotion = reducedMotion,
                color = glowColor
            )
            started -> SpanStyle(color = spokenColor)
            timing != null -> SpanStyle(color = upcomingColor)
            else -> SpanStyle(color = spokenColor)
        }
        withStyle(spanStyle) { append(token) }
    }
}

/**
 * The amber the spoken word's letters take.
 *
 * `tertiary` is the app's readable amber: the deeper gold (#8C6214) on the light scheme and
 * the brighter one (#E9B872) on the dark scheme, and the scheme already follows the system
 * setting. So the word reads as amber in both modes without a second colour table and
 * without an in-app switch.
 *
 * The letters carry the accent; the glow is only the halo around them. On dense body text
 * a shadow alone is barely visible, which is why the colour does the work.
 */
@Composable
fun rememberWordAccentColor(): Color = MaterialTheme.colorScheme.tertiary

/**
 * The soft accent on the word being spoken.
 *
 * One definition, used by the Cover View subtitle box and by Synced Read-Along, so both
 * surfaces glow the same way instead of drifting into two lookalike treatments. It is a
 * shadow on the letters — never a fill, never a bar — so the word stays readable and the
 * layout cannot move.
 *
 * [color] stays `Color.Unspecified` where the surrounding text colour should carry
 * through, and is set explicitly where the box owns the palette.
 */
fun wordGlowSpanStyle(
    glowColor: Color,
    reducedMotion: Boolean,
    color: Color = Color.Unspecified
): SpanStyle = SpanStyle(
    color = color,
    shadow = Shadow(
        color = glowColor.copy(alpha = 0.85f),
        blurRadius = if (reducedMotion) 0.5f else 4f
    )
)

/**
 * True when the user has turned animations off. Read from the system animator scale, the
 * same switch that disables the app's other transitions. The window renderer never moves
 * a glyph, so this only softens the glow's bloom; the accent itself advances word by word
 * either way, which is the static accent the brief asks for under reduced motion.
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
