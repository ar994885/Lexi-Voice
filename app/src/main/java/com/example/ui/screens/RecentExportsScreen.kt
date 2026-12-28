package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.export.ActiveExportPhase
import com.example.export.ActiveExportTask
import com.example.export.AudioExportService
import com.example.export.ExportDestinationOpener
import com.example.export.ExportKind
import com.example.export.ExportLedgerDetailsPanel
import com.example.export.ExportOutcome
import com.example.export.ExportRecord
import com.example.export.ExportStateHolder
import com.example.export.OpenDestinationResult
import com.example.export.SessionExportHistory
import com.example.export.isTreeOnlyExportUri
import com.example.export.mimeTypeForExportRecord
import com.example.export.rememberExportRetryCoordinator
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiScreenScaffold
import com.example.ui.components.LexiSectionHeader

/**
 * S19 — Recent exports (session-only task centre), section 8.19.
 *
 * Active tasks are observed at process scope by [LexiVoiceApplication.sessionExportObserver]
 * and kept separate from the capped terminal history in [SessionExportHistory] so active
 * work is never evicted.
 *
 * Actions are strictly evidence-gated: Play requires a registered `audiobookId`, Share
 * and Delete require a single output file (never a folder tree), folder links use the
 * actual recorded child folder URI via [ExportDestinationOpener], and retry says "Retry export".
 * Historical M4B rows remain openable/playable if present, with no compile or retry build.
 */
@Composable
fun RecentExportsScreen(
    onBack: () -> Unit,
    onOpenPlayer: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val activeTasks by app.sessionExportObserver.activeTasks.collectAsStateWithLifecycle()
    val entries by SessionExportHistory.entries.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<ExportRecord?>(null) }
    var deleteError by remember { mutableStateOf<String?>(null) }

    LexiScreenScaffold(
        title = "Recent exports",
        onBack = onBack,
        modifier = modifier.testTag("recent_exports_screen")
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = "Recent exports. Up to 10 MP3 export ledgers persist across app restarts so incomplete runs can be retried.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("recent_exports_session_note")
                )
            }

            if (activeTasks.isNotEmpty()) {
                item {
                    LexiSectionHeader(
                        title = "Active now (${activeTasks.size})",
                        modifier = Modifier.testTag("recent_exports_active_header")
                    )
                }
                items(activeTasks, key = { "active_${it.runId}" }) { task ->
                    ActiveExportTaskCard(
                        task = task,
                        onPause = { AudioExportService.pauseExport(context) },
                        onResume = { AudioExportService.resumeExport(context) },
                        onCancel = {
                            when (task.kind) {
                                ExportKind.AUDIOBOOK -> AudioExportService.cancelExport(context)
                                ExportKind.BUILT_AUDIOBOOK,
                                ExportKind.EDITED_BOOK -> Unit
                            }
                        },
                        onCancelValidation = {
                            task.epubTaskId?.let { id ->
                                app.editedBookExportCoordinator.cancelValidation(id)
                            }
                        },
                        modifier = Modifier.testTag("active_export_row_${task.runId}")
                    )
                }
            }

            deleteError?.let { message ->
                item {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("recent_exports_delete_error")
                    )
                }
            }

            if (activeTasks.isNotEmpty() || entries.isNotEmpty()) {
                item {
                    LexiSectionHeader(
                        title = "Recent history (${entries.size})",
                        modifier = Modifier.testTag("recent_exports_history_header")
                    )
                }
            }

            if (entries.isEmpty() && activeTasks.isEmpty()) {
                item {
                    LexiCard {
                        Text(
                            text = "Nothing exported yet this session. Create an audiobook or export an edited book and it appears here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("recent_exports_empty")
                        )
                    }
                }
            } else if (entries.isEmpty()) {
                item {
                    Text(
                        text = "No finished exports yet this session.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(entries, key = { it.id }) { record ->
                    ExportRecordCard(
                        record = record,
                        onOpenPlayer = onOpenPlayer,
                        onRequestDelete = { pendingDelete = it },
                        modifier = Modifier.testTag("recent_export_row_${record.id}")
                    )
                }
            }
        }
    }

    pendingDelete?.let { record ->
        DeleteExportDialog(
            record = record,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                val fileName = record.fileName ?: record.name
                if (deleteRecordFile(context, record)) {
                    SessionExportHistory.remove(record.id)
                    deleteError = null
                } else {
                    deleteError = "Could not delete $fileName. It may already be gone, or the folder grant was lost."
                }
                pendingDelete = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActiveExportTaskCard(
    task: ActiveExportTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onCancelValidation: () -> Unit,
    modifier: Modifier = Modifier
) {
    LexiCard(modifier = modifier, flat = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = when (task.kind) {
                    ExportKind.AUDIOBOOK -> Icons.Filled.PlayArrow
                    ExportKind.EDITED_BOOK -> Icons.Filled.Edit
                    ExportKind.BUILT_AUDIOBOOK -> Icons.Filled.Build
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildList {
                    if (task.statusDetail.isNotBlank()) add(task.statusDetail)
                    if (task.destinationLabel.isNotBlank()) add(task.destinationLabel)
                }.joinToString(" · ")
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = task.phase.label,
                style = MaterialTheme.typography.labelSmall,
                color = if (task.phase == ActiveExportPhase.PAUSED) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        Spacer(Modifier.height(8.dp))
        val pct = task.progressPercent
        if (pct != null) {
            LinearProgressIndicator(
                progress = { (pct / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (task.canPause || task.canResume || task.canCancel || task.canCancelValidation) {
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                if (task.canPause) {
                    TextButton(
                        onClick = onPause,
                        modifier = Modifier.testTag("active_export_pause")
                    ) {
                        Text("Pause")
                    }
                }
                if (task.canResume) {
                    TextButton(
                        onClick = onResume,
                        modifier = Modifier.testTag("active_export_resume")
                    ) {
                        Text("Resume")
                    }
                }
                if (task.canCancel) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag("active_export_cancel")
                    ) {
                        Text("Cancel", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (task.canCancelValidation) {
                    TextButton(
                        onClick = onCancelValidation,
                        modifier = Modifier.testTag("active_export_cancel_validation")
                    ) {
                        Text("Cancel check")
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteExportDialog(
    record: ExportRecord,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete the exported file?") },
        text = {
            Text(
                "${record.fileName ?: record.name} is removed from this device. " +
                    "Your books and audiobooks in LexiVoice are not affected."
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("export_delete_confirm")
            ) {
                Text("Delete")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("export_delete_cancel")
            ) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Deletes only the single file named by [record].
 *
 * Classifies tree vs document URIs safely (a SAF document URI inside a tree contains both
 * `/tree/` and `/document/`). Direct-path deletion is omitted unless already backed by a
 * supported document URI grant.
 */
private fun deleteRecordFile(context: Context, record: ExportRecord): Boolean {
    val uriString = record.destinationUri ?: return false
    val fileName = record.fileName ?: return false
    if (record.kind == ExportKind.AUDIOBOOK) return false
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
    if (uri.scheme != "content") return false
    val isFolder = record.isFolderDestination ?: isTreeOnlyExportUri(uriString)
    return runCatching {
        when {
            DocumentsContract.isDocumentUri(context, uri) -> {
                DocumentFile.fromSingleUri(context, uri)?.delete() == true
            }
            isFolder -> {
                DocumentFile.fromTreeUri(context, uri)?.findFile(fileName)?.delete() == true
            }
            else -> false
        }
    }.getOrDefault(false)
}

/**
 * One finished export row, shared by S19 and the Studio "Recent" strip.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportRecordCard(
    record: ExportRecord,
    onOpenPlayer: (Long) -> Unit,
    onRequestDelete: (ExportRecord) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val destinationUri = record.destinationUri
    val isFolder = destinationUri?.let { record.isFolderDestination ?: isTreeOnlyExportUri(it) } == true
    val isSingleFile = destinationUri != null && !isFolder
    val isContentUri = destinationUri?.startsWith("content://") == true
    val exportState by ExportStateHolder.state.collectAsStateWithLifecycle()
    var openError by remember(record.id) { mutableStateOf<String?>(null) }
    var showArtifactsDialog by remember(record.id) { mutableStateOf(false) }
    val retryCoordinator = rememberExportRetryCoordinator(
        onLaunchConfig = { config -> AudioExportService.startExport(context, config) },
        onRetryError = { err -> openError = err }
    )
    val ledger = record.runLedger

    LexiCard(modifier = modifier, flat = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = when (record.kind) {
                    ExportKind.AUDIOBOOK -> Icons.Filled.PlayArrow
                    ExportKind.EDITED_BOOK -> Icons.Filled.Edit
                    ExportKind.BUILT_AUDIOBOOK -> Icons.Filled.Build
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildList {
                    if (ledger == null && record.detail.isNotBlank()) add(record.detail)
                    if (record.destinationLabel.isNotBlank()) add(record.destinationLabel)
                    add(formatRelativeTime(record.timestampMs))
                }.joinToString(" · ")
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            OutcomeChip(record.outcome)
        }

        if (!record.validationNote.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = record.validationNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("export_row_validation_note")
            )
        }

        if (ledger != null) {
            Spacer(Modifier.height(6.dp))
            ExportLedgerDetailsPanel(
                ledger = ledger,
                isBusy = exportState.isRunning,
                onRetryMode = { mode -> retryCoordinator.requestRetry(ledger, mode) },
                showHeadline = true,
                compactActions = true
            )
        } else if (record.outcome != ExportOutcome.DONE && record.errorMessage != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = record.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = if (record.outcome == ExportOutcome.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        if (openError != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = openError.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("export_row_open_error")
            )
        }

        Spacer(Modifier.height(2.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            if (destinationUri != null) {
                TextButton(
                    onClick = {
                        when (val result = ExportDestinationOpener.openRecord(context, record)) {
                            OpenDestinationResult.Opened -> openError = null
                            is OpenDestinationResult.Failed -> openError = result.message
                        }
                    },
                    modifier = Modifier.testTag("export_row_open_folder")
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            isFolder && ExportDestinationOpener.isLikelyProviderRootOnly(destinationUri) -> "Browse export location"
                            isFolder -> "Open folder"
                            else -> "Open"
                        }
                    )
                }
            }
            if (record.savedArtifactUris.isNotEmpty()) {
                TextButton(
                    onClick = { showArtifactsDialog = true },
                    modifier = Modifier.testTag("export_row_files")
                ) {
                    Text("Saved files (${record.savedArtifactUris.size})")
                }
            }
            val audiobookId = record.audiobookId
            if (audiobookId != null) {
                TextButton(
                    onClick = { onOpenPlayer(audiobookId) },
                    modifier = Modifier.testTag("export_row_play")
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Play")
                }
            }
            val retry = record.onRetry
            if (ledger == null && retry != null && record.kind != ExportKind.BUILT_AUDIOBOOK) {
                val retryLabel = when (record.kind) {
                    ExportKind.AUDIOBOOK -> "Retry export"
                    ExportKind.BUILT_AUDIOBOOK -> "Retry"
                    ExportKind.EDITED_BOOK -> "Try again"
                }
                TextButton(
                    onClick = { retry(context) },
                    modifier = Modifier.testTag("export_row_retry")
                ) {
                    Text(retryLabel)
                }
            }
            if (record.fileName != null &&
                record.outcome == ExportOutcome.DONE &&
                record.kind != ExportKind.AUDIOBOOK &&
                isContentUri
            ) {
                TextButton(
                    onClick = { onRequestDelete(record) },
                    modifier = Modifier.testTag("export_row_delete")
                ) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Delete file", color = MaterialTheme.colorScheme.error)
                }
            }
            if (isSingleFile) {
                TextButton(
                    onClick = { shareFile(context, record) },
                    modifier = Modifier.testTag("export_row_share")
                ) {
                    Icon(
                        Icons.Filled.Share,
                        contentDescription = "Share ${record.name}",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    if (showArtifactsDialog) {
        AlertDialog(
            onDismissRequest = { showArtifactsDialog = false },
            title = { Text("Saved files") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (record.destinationLabel.isNotBlank()) {
                        Text(
                            text = record.destinationLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    record.savedArtifactUris.forEach { fileUri ->
                        val label = com.example.export.labelForExportUri(fileUri)
                        TextButton(
                            onClick = {
                                when (val result = ExportDestinationOpener.openSingleFile(context, fileUri, "audio/mpeg")) {
                                    OpenDestinationResult.Opened -> openError = null
                                    is OpenDestinationResult.Failed -> openError = result.message
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = label,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showArtifactsDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun OutcomeChip(outcome: ExportOutcome) {
    val (label, colour) = when (outcome) {
        ExportOutcome.DONE -> "Done" to MaterialTheme.colorScheme.secondary
        ExportOutcome.FAILED -> "Failed" to MaterialTheme.colorScheme.error
        ExportOutcome.CANCELLED -> "Cancelled" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = colour,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}



private fun shareFile(context: Context, record: ExportRecord) {
    val uriString = record.destinationUri ?: return
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
    val share = Intent(Intent.ACTION_SEND).apply {
        type = mimeTypeForExportRecord(record)
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, record.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(share, "Share the export"))
    }
}

/** "Just now", "4 min ago", "1 h 12 min ago". A session list never needs dates. */
internal fun formatRelativeTime(timestampMs: Long): String {
    val minutes = ((System.currentTimeMillis() - timestampMs) / 60_000L).coerceAtLeast(0L)
    return when {
        minutes < 1L -> "Just now"
        minutes < 60L -> "$minutes min ago"
        else -> {
            val hours = minutes / 60L
            val rest = minutes % 60L
            if (rest == 0L) "$hours h ago" else "$hours h $rest min ago"
        }
    }
}
