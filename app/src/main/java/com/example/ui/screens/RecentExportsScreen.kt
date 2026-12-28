package com.example.ui.screens

import android.content.Intent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.Icon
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
import com.example.export.ExportKind
import com.example.export.ExportOutcome
import com.example.export.ExportRecord
import com.example.export.SessionExportHistory
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiScreenScaffold

/**
 * S19 — Recent exports, section 8.19.
 *
 * What this screen is allowed to promise: nothing. The list lives in memory for the
 * session (see [SessionExportHistory]), so every surface that shows it says "This
 * session", and an export from yesterday is genuinely gone. That is the honest version
 * of a task centre until a persistent record exists.
 *
 * Actions are only offered where they can actually work: Play needs an audiobook id,
 * Open folder needs a folder URI, Share needs a file, Retry needs a config the service
 * still holds. A button that cannot do its job is worse than no button.
 */
@Composable
fun RecentExportsScreen(
    onBack: () -> Unit,
    onOpenPlayer: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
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
                    text = "This session. LexiVoice does not keep a record of exports after it closes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("recent_exports_session_note")
                )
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

            if (entries.isEmpty()) {
                item {
                    LexiCard {
                        Text(
                            text = "Nothing exported yet this session. Create an audiobook, export an edited book or build one from audio files and it appears here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("recent_exports_empty")
                        )
                    }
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

/**
 * Confirms before removing anything from the device: this deletes a file the user asked
 * for, and the list is the only place that says where it went.
 */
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
 * Deletes the one file the record names, inside the folder the export wrote to.
 *
 * Returns true when the file is gone. A tree URI is resolved through SAF so the app only
 * needs the grant it already holds; a single-file record (an edited book) is deleted
 * directly.
 */
private fun deleteRecordFile(context: android.content.Context, record: ExportRecord): Boolean {
    val uriString = record.destinationUri ?: return false
    val fileName = record.fileName ?: return false
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
    return runCatching {
        if (uriString.contains("/tree/")) {
            DocumentFile.fromTreeUri(context, uri)?.findFile(fileName)?.delete() == true
        } else {
            DocumentFile.fromSingleUri(context, uri)?.delete() == true
        }
    }.getOrDefault(false)
}

/**
 * One export row. Shared by S19 and the Studio "Recent" strip, so the two cannot show
 * the same export differently.
 */
@Composable
fun ExportRecordCard(
    record: ExportRecord,
    onOpenPlayer: (Long) -> Unit,
    onRequestDelete: (ExportRecord) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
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
                    if (record.detail.isNotBlank()) add(record.detail)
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

        if (record.outcome != ExportOutcome.DONE && record.errorMessage != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = record.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // A SAF tree URI is a folder; anything else is the single file an edited
            // book was written to. The two need different labels and different actions:
            // ACTION_SEND with a directory lands in an empty chooser on most devices.
            val destinationUri = record.destinationUri
            val isFolder = destinationUri?.contains("/tree/") == true
            if (destinationUri != null) {
                TextButton(
                    onClick = { openDestination(context, destinationUri) },
                    modifier = Modifier.testTag("export_row_open_folder")
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isFolder) "Open folder" else "Open")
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
            if (retry != null) {
                TextButton(
                    onClick = { retry(context) },
                    modifier = Modifier.testTag("export_row_retry")
                ) {
                    Text("Try again")
                }
            }
            // Delete is offered only where the record names exactly one file. A chapter
            // export writes a folder of files whose names this record does not know, and
            // deleting by pattern would risk another book's export in the same folder.
            if (record.fileName != null && record.outcome == ExportOutcome.DONE) {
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
                    Text("Delete files", color = MaterialTheme.colorScheme.error)
                }
            }
            // Share only a real file. A folder is not something another app can accept,
            // and offering a button that opens an empty chooser is worse than no button.
            if (destinationUri != null && !isFolder) {
                TextButton(
                    onClick = { shareFile(context, destinationUri, record.name) },
                    modifier = Modifier.testTag("export_row_share")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
        }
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

/**
 * Opens a SAF folder in whatever the device uses for folders, or the file itself when the
 * export was a single file. Not every file manager handles a tree URI, so a failure is
 * swallowed rather than crashing the list — the destination is still named on the row.
 */
private fun openDestination(context: android.content.Context, uriString: String) {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
    val isFolder = uriString.contains("/tree/")
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(
            uri,
            if (isFolder) "vnd.android.document/directory" else "application/epub+zip"
        )
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

/** Shares the exported file. Only ever called for a file, never for a folder. */
private fun shareFile(context: android.content.Context, uriString: String, name: String) {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
    val share = Intent(Intent.ACTION_SEND).apply {
        type = "application/epub+zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, name)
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
