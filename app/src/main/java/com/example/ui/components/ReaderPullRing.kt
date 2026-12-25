package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Draw only in the gap exposed by translating the paper. Positive displacement
 * reveals the top band, negative displacement reveals the bottom band. Both
 * the paper and the ring use the same animated offset; even during spring-back
 * the ring cannot overlap the chapter text. No change to the WebView layout.
 */
@Composable
fun ReaderPullRing(
    paperOffsetDp: Float,
    committing: Boolean,
    hasTarget: Boolean,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val gap = abs(paperOffsetDp)
    if (gap < 10f) return
    val progress = (gap / MAX_CHAPTER_PULL_GAP_DP).coerceIn(0f, 1f)
    val ready = progress >= 0.99f && hasTarget
    val ringSize = chapterPullRingSizeDp(paperOffsetDp)

    Box(modifier = modifier.fillMaxSize(), contentAlignment = if (paperOffsetDp > 0f) Alignment.TopCenter else Alignment.BottomCenter) {
        Box(
            modifier = Modifier.fillMaxWidth().height(gap.dp).clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.size(ringSize.dp).testTag("reader_pull_ring")) {
                val stroke = minOf(3.dp.toPx(), size.width / 5f)
                val radius = (size.width - stroke) / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawCircle(
                    color = accent.copy(alpha = 0.22f),
                    radius = radius,
                    style = Stroke(width = stroke)
                )
                drawArc(
                    color = accent.copy(alpha = (progress * 1.4f).coerceAtMost(1f)),
                    startAngle = -90f + if (committing) 180f * (1f - progress) else 160f * progress,
                    sweepAngle = if (ready) 360f else 360f * progress,
                    useCenter = false,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
        }
    }
}
