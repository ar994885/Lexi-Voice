package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.export.AudioExportService
import com.example.export.ExportKind
import com.example.export.ExportOutcome
import com.example.export.ExportStateHolder
import com.example.export.M4bCompileService
import com.example.export.M4bCompileStateHolder
import com.example.export.SessionExportHistory

/**
 * Watches the two export state holders and writes a record when either reaches a
 * terminal state, so S19 and the Studio strip see every export started in this session.
 *
 * Mounted once, at the app root. Recording here rather than in each screen is what makes
 * the list survive the user walking away mid-export: the composables that start an
 * export are gone by the time it finishes.
 *
 * Only transitions are recorded — a state holder that is already terminal when this
 * mounts does not add a row, and the same completion is never recorded twice.
 *
 * Both effects are keyed on `isRunning` alone. Keying on the whole state would relaunch
 * them on every progress tick — thousands of times across a long export — for a body
 * that only has anything to do when running flips.
 */
@Composable
fun SessionExportRecorder() {
    val exportState by ExportStateHolder.state.collectAsStateWithLifecycle()
    val compileState by M4bCompileStateHolder.state.collectAsStateWithLifecycle()

    var exportWasRunning by remember { mutableStateOf(exportState.isRunning) }
    var compileWasRunning by remember { mutableStateOf(compileState.isRunning) }

    LaunchedEffect(exportState.isRunning) {
        if (exportWasRunning && !exportState.isRunning) {
            val config = ExportStateHolder.pendingBatchConfig
            val name = config?.sourceTitle?.takeIf { it.isNotBlank() }
                ?: exportState.outputFolderName.takeIf { it.isNotBlank() }
                ?: "Audiobook export"
            val detail = buildString {
                if (exportState.exportedFilesCount > 0) {
                    append("${exportState.exportedFilesCount} chapters")
                }
                exportState.m4aCreatedName?.let {
                    if (isNotEmpty()) append(" · ")
                    append(it)
                }
            }
            SessionExportHistory.record(
                kind = ExportKind.AUDIOBOOK,
                name = name,
                detail = detail,
                destinationLabel = exportState.outputFolderName,
                destinationUri = config?.outputTreeUri,
                audiobookId = null,
                outcome = when {
                    exportState.isCompleted -> ExportOutcome.DONE
                    exportState.isCancelled -> ExportOutcome.CANCELLED
                    else -> ExportOutcome.FAILED
                },
                errorMessage = exportState.errorMessage,
                // The service keeps the config, so a retry is the same export again.
                onRetry = if (config != null && !exportState.isCompleted) {
                    { context -> AudioExportService.startExport(context, config) }
                } else {
                    null
                }
            )
        }
        exportWasRunning = exportState.isRunning
    }

    LaunchedEffect(compileState.isRunning) {
        if (compileWasRunning && !compileState.isRunning) {
            val request = M4bCompileStateHolder.pendingRequest
            val name = compileState.createdFileName
                .takeIf { it.isNotBlank() }
                ?: request?.metadata?.title?.takeIf { it.isNotBlank() }
                ?: "Built audiobook"
            val chapterCount = request?.chapters?.size ?: 0
            SessionExportHistory.record(
                kind = ExportKind.BUILT_AUDIOBOOK,
                name = name,
                detail = if (chapterCount > 0) "$chapterCount chapters" else "",
                destinationLabel = request?.targetFolderUri?.let { labelFor(it) }.orEmpty(),
                destinationUri = request?.targetFolderUri,
                // The built .m4b is the one file this export owns outright.
                fileName = compileState.createdFileName.takeIf { it.isNotBlank() },
                audiobookId = compileState.createdAudiobookId.takeIf { it > 0L },
                outcome = when {
                    compileState.isCompleted -> ExportOutcome.DONE
                    compileState.isCancelled -> ExportOutcome.CANCELLED
                    else -> ExportOutcome.FAILED
                },
                errorMessage = compileState.errorMessage,
                onRetry = if (request != null && !compileState.isCompleted) {
                    { context -> M4bCompileService.startCompile(context, request) }
                } else {
                    null
                }
            )
        }
        compileWasRunning = compileState.isRunning
    }
}

/**
 * The last path segment of a folder URI, decoded. Enough for a row that has to say where
 * something went without opening it.
 */
private fun labelFor(uri: String): String {
    val decoded = runCatching { android.net.Uri.decode(uri) }.getOrDefault(uri)
    val tail = decoded.substringAfterLast("/tree/", decoded).substringAfterLast(':')
    return tail.substringAfterLast('/').ifBlank { decoded.substringAfterLast('/') }
}
