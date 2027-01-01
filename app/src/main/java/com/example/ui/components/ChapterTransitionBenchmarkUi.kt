package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.util.Locale

/** Separate report dialog for the **Chapter Transitions** benchmark (distinct from within-chapter). */
@Composable
internal fun ChapterTransitionBenchmarkReportDialog(
    report: ChapterTransitionBenchmarkReport,
    onCopyJson: () -> Unit,
    onSaveJson: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true),
        title = {
            Text(
                if (report.isPartial) "Chapter transitions (partial)" else "Chapter transitions complete"
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val env = report.environment
                val hzLabel = if (env.refreshRateMeasured) {
                    String.format(Locale.US, "%.0f Hz", env.refreshRateHz)
                } else {
                    "60 Hz fallback"
                }
                Text(
                    text = String.format(
                        Locale.US,
                        "%s · budget %.1f ms · %d chapters · %s",
                        hzLabel,
                        env.jankBudgetMs,
                        env.chapterCount,
                        if (report.restoreEvidence.restored) "position restored" else "restore incomplete"
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val coverageText = report.coverageSummary.entries.joinToString(" · ") { (k, v) ->
                    val short = when (k) {
                        "ordinaryText" -> "Text"
                        "illustrated" -> "Illust."
                        "horizontalRtl" -> "RTL"
                        "vertical" -> "Vert."
                        else -> k
                    }
                    "$short: ${if (v == "TESTED") "ok" else "none"}"
                }
                Text(
                    text = "Sampled categories: $coverageText",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                report.restoreEvidence.failureReason?.let {
                    Text(
                        text = "Restore failed: $it. Saved reading progress is protected; reopen the book.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (report.isPartial && !report.cancelReason.isNullOrBlank()) {
                    Text(
                        text = "Partial run: ${report.cancelReason}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                HorizontalDivider()
                report.modes.forEach { mode ->
                    val coldAvg = mode.coldTransitionLatencyMs.averageMs?.let { "${it.toInt()} ms" } ?: "—"
                    val warmAvg = mode.warmTransitionLatencyMs.averageMs?.let { "${it.toInt()} ms" } ?: "—"
                    val frame = mode.frames.totalAll
                    val jankText = if (frame.samples > 0L) {
                        String.format(Locale.US, "%.1f%%", frame.overBudgetCount * 100.0 / frame.samples)
                    } else "—"
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = mode.spec.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = mode.status.id,
                                style = MaterialTheme.typography.labelSmall,
                                color = when (mode.status) {
                                    BenchmarkModeStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                                    BenchmarkModeStatus.UNSUPPORTED -> MaterialTheme.colorScheme.onSurfaceVariant
                                    else -> MaterialTheme.colorScheme.error
                                }
                            )
                        }
                        Text(
                            text = "cold $coldAvg · warm $warmAvg · jank $jankText · ${mode.crossingsCommitted}/${mode.crossingsAttempted} ok",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "retained ${mode.oldPageRetainedCount}/${mode.crossingsAttempted} · edge ${mode.edgeMatches}/${mode.crossingsAttempted} · flashes ${mode.incorrectPageFlashTotal}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (mode.incorrectPageFlashTotal > 0 || mode.blockerOverOldPageCount > 0) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        val backends = mode.effectiveBackendsObserved.keys.ifEmpty { setOf("none") }.joinToString("/")
                        Text(
                            text = "backend $backends · ${mode.statusReason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                }
                HorizontalDivider()
                Text(
                    text = "Separate from within-chapter benchmark. Window.FrameMetrics + surface lifecycle only. No book text, URIs, or secrets included.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = onSaveJson,
                    modifier = Modifier.testTag("reader_chapter_benchmark_save")
                ) {
                    Text("Save JSON")
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("reader_chapter_benchmark_done")
                ) {
                    Text("Done")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onCopyJson,
                modifier = Modifier.testTag("reader_chapter_benchmark_copy")
            ) {
                Text("Copy JSON")
            }
        }
    )
}
