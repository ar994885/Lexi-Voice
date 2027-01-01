package com.example.ui.components

import android.app.Activity
import android.os.Build
import android.os.Debug
import android.view.Window
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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

internal data class BenchmarkUiState(
    val running: Boolean = false,
    val titlePrefix: String = "Benchmark",
    val modeIndex: Int = 0,
    val totalModes: Int = BenchmarkModeSpec.entries.size,
    val modeLabel: String = "",
    val phaseLabel: String = "",
    val actionCurrent: Int = 0,
    val actionTotal: Int = BENCHMARK_MEASURED_ACTIONS,
    val liveSummary: String = "",
    val statusMessage: String? = null
) {
    val overallProgress: Float
        get() {
            if (totalModes <= 0) return 0f
            val modeBase = (modeIndex - 1).coerceAtLeast(0).toFloat()
            val intra = if (actionTotal > 0) (actionCurrent.toFloat() / actionTotal).coerceIn(0f, 1f) else 0f
            return ((modeBase + intra) / totalModes).coerceIn(0f, 1f)
        }
}

/** Reads the display refresh rate safely across API 24–37+, falling back to 60 Hz if unavailable. */
internal fun resolveDisplayRefreshHz(window: Window?): Pair<Double, Boolean> {
    if (window == null) return BENCHMARK_DEFAULT_REFRESH_HZ to false
    val raw = runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            window.context.display?.refreshRate?.toDouble()
        } else {
            @Suppress("DEPRECATION")
            window.windowManager.defaultDisplay?.refreshRate?.toDouble()
        }
    }.getOrNull()
    return if (raw != null && raw.isFinite() && raw in 24.0..240.0) {
        raw to true
    } else {
        BENCHMARK_DEFAULT_REFRESH_HZ to false
    }
}

/** Captures Java heap, native heap allocation, and graphics PSS when reported by Android. */
internal fun captureBenchmarkMemorySnapshot(): BenchmarkMemorySnapshot {
    val runtime = Runtime.getRuntime()
    val javaUsed = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
    val javaMax = runtime.maxMemory().coerceAtLeast(0L)
    val nativeAlloc = runCatching { Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L) }.getOrDefault(0L)
    val graphicsPssKb = runCatching {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        info.getMemoryStat("summary.graphics")?.toLongOrNull()
    }.getOrNull()
    return BenchmarkMemorySnapshot(
        javaHeapUsedBytes = javaUsed,
        javaHeapMaxBytes = javaMax,
        nativeHeapAllocatedBytes = nativeAlloc,
        graphicsPssKb = graphicsPssKb
    )
}

internal fun resolveAppVersionInfo(activity: Activity?): Pair<String, Long> {
    if (activity == null) return "unavailable" to 0L
    return runCatching {
        @Suppress("DEPRECATION")
        val pkg = activity.packageManager.getPackageInfo(activity.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else @Suppress("DEPRECATION") pkg.versionCode.toLong()
        (pkg.versionName ?: "unavailable") to code
    }.getOrDefault("unavailable" to 0L)
}

/** Compact non-blocking progress overlay shown while the 7-mode benchmark executes. */
@Composable
internal fun ReaderBenchmarkOverlay(
    state: BenchmarkUiState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .testTag("reader_benchmark_overlay"),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 6.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${state.titlePrefix} ${state.modeIndex}/${state.totalModes} · ${state.modeLabel}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = state.phaseLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("reader_benchmark_cancel")
                ) {
                    Text("Cancel")
                }
            }
            LinearProgressIndicator(
                progress = { state.overallProgress },
                modifier = Modifier.fillMaxWidth()
            )
            if (state.liveSummary.isNotBlank()) {
                Text(
                    text = state.liveSummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Report dialog presenting per-mode summary plus Copy JSON and SAF Save JSON actions. */
@Composable
internal fun ReaderBenchmarkReportDialog(
    report: BenchmarkReport,
    onCopyJson: () -> Unit,
    onSaveJson: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true),
        title = {
            Text(
                if (report.isPartial) "7-mode benchmark (partial)" else "7-mode benchmark complete"
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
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
                        "%s · budget %.1f ms · %dx%d · %s",
                        hzLabel,
                        env.jankBudgetMs,
                        env.viewportWidthPx,
                        env.viewportHeightPx,
                        if (report.restoreEvidence.restored) "position restored" else "restore incomplete"
                    ),
                    style = MaterialTheme.typography.bodySmall,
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
                    val frame = mode.frames.totalAll
                    val p95Text = frame.p95UpperMs?.let { if (it == BENCHMARK_OVERFLOW_BUCKET_MS) ">250" else "$it" } ?: "—"
                    val p99Text = frame.p99UpperMs?.let { if (it == BENCHMARK_OVERFLOW_BUCKET_MS) ">250" else "$it" } ?: "—"
                    val p50Text = frame.p50UpperMs?.let { if (it == BENCHMARK_OVERFLOW_BUCKET_MS) ">250" else "$it" } ?: "—"
                    val jankText = if (frame.samples > 0L) {
                        String.format(Locale.US, "%.1f%%", frame.overBudgetCount * 100.0 / frame.samples)
                    } else {
                        "—"
                    }
                    val styleNote = if (mode.selectedStyle != null) {
                        if (mode.styleMatchedAllMeasured) {
                            "effective ${mode.effectiveStylesObserved.keys.joinToString("/")}"
                        } else {
                            "selected ${mode.selectedStyle}, got ${mode.effectiveStylesObserved.keys.ifEmpty { setOf("none") }.joinToString("/")}"
                        }
                    } else {
                        mode.spec.actionKind.id
                    }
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
                            text = "p50 $p50Text · p95 $p95Text · p99 $p99Text ms · jank $jankText · ${mode.committedActions}/${mode.measuredActionsAttempted} ok",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "$styleNote · ${mode.statusReason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (mode.rejectionReasons.isNotEmpty()) {
                            val summary = mode.rejectionReasons.entries.joinToString(", ") { "${it.key} (${it.value})" }
                            Text(
                                text = "Rejections: $summary",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                }
                HorizontalDivider()
                Text(
                    text = "Window.FrameMetrics only (not WebView compositor FPS). Local JSON export contains no book text, URIs, or secrets.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = onSaveJson,
                    modifier = Modifier.testTag("reader_benchmark_save")
                ) {
                    Text("Save JSON")
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("reader_benchmark_done")
                ) {
                    Text("Done")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onCopyJson,
                modifier = Modifier.testTag("reader_benchmark_copy")
            ) {
                Text("Copy JSON")
            }
        }
    )
}
