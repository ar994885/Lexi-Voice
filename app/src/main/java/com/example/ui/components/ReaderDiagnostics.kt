package com.example.ui.components

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class ReaderDiagnosticSnapshot(
    val mode: String,
    val chapter: Int,
    val chapterCount: Int,
    val viewportReady: Boolean,
    val progress: Float
) {
    fun describe(): String = buildString {
        appendLine("Reader mode: $mode")
        appendLine("Chapter: $chapter / $chapterCount")
        appendLine("Viewport: ${if (viewportReady) "presented" else "not yet presented"}")
        appendLine("Chapter progress: ${String.format(Locale.ROOT, "%.1f", (if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f) * 100f)}%")
    }
}

/** Snapshot on demand; never starts a background monitor or includes book text, paths or device IDs. */
internal suspend fun collectReaderDiagnostics(context: Context, snapshot: ReaderDiagnosticSnapshot): String {
    val webView = withContext(Dispatchers.Main) {
        if (Build.VERSION.SDK_INT >= 26) runCatching {
            WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" }
        }.getOrNull() else null
    }
    return withContext(Dispatchers.IO) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val version = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        val heap = Runtime.getRuntime()
        buildString {
            appendLine("LexiVoice reader diagnostics")
            appendLine("App version: ${version ?: "unavailable"}")
            appendLine("Android API: ${Build.VERSION.SDK_INT}")
            appendLine("WebView: ${webView ?: "unavailable"}")
            append(snapshot.describe())
            appendLine("Java heap: ${(heap.totalMemory() - heap.freeMemory()) / 1048576} MiB used / ${heap.maxMemory() / 1048576} MiB limit")
            if (Build.VERSION.SDK_INT >= 30) {
                val exits = runCatching { manager?.getHistoricalProcessExitReasons(context.packageName, 0, 3) }.getOrNull()
                appendLine("Recent app exits:")
                when {
                    exits == null -> appendLine("  Unavailable")
                    exits.isEmpty() -> appendLine("  No exits reported by Android")
                    else -> exits.forEach {
                        // Numeric reason/status are documented ApplicationExitInfo codes.
                        // Do not collect process names, trace streams or arbitrary descriptions.
                        appendLine("  Reason ${it.reason}, status ${it.status}, PSS ${it.pss / 1024} MiB")
                    }
                }
            }
            append("Local snapshot only. No book content, paths or trace files included.")
        }
    }
}

@Composable
internal fun ReaderDiagnosticsDialog(report: String, onCopy: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Reader diagnostics") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text(report, style = MaterialTheme.typography.bodySmall)
                Text("Use Performance HUD for live frame measurements.", style = MaterialTheme.typography.labelMedium)
            }
        },
        confirmButton = { TextButton(onClick = onCopy) { Text("Copy report") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}
