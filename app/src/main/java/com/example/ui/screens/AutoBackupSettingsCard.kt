package com.example.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.backup.AutoBackupWorker
import com.example.data.prefs.AutoBackupFrequency
import com.example.data.prefs.AutoBackupState
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutoBackupSettingsCard(
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val prefsRepo = app.preferencesRepository
    val scope = rememberCoroutineScope()
    val state by prefsRepo.autoBackupState.collectAsStateWithLifecycle(initialValue = AutoBackupState())
    var runningNow by remember { mutableStateOf(false) }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val took = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, flags)
            true
        }.getOrDefault(false)
        val doc = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
        val writable = doc != null && doc.exists() && doc.canWrite()
        if (!took || !writable) {
            onMessage("That folder isn't writable. Choose another folder.")
            return@rememberLauncherForActivityResult
        }
        val label = doc?.name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty().ifBlank { "Selected folder" }
        scope.launch {
            val nextFreq = if (state.frequency == AutoBackupFrequency.OFF) AutoBackupFrequency.EVERY_DAY else state.frequency
            val updated = prefsRepo.updateAutoBackupState {
                it.copy(
                    enabled = true,
                    treeUri = uri.toString(),
                    folderDisplayName = label,
                    frequency = nextFreq,
                    lastError = "",
                    lastErrorIsPermissionRevoked = false
                )
            }
            AutoBackupWorker.reconcileSchedule(context, updated)
            onMessage("Automatic backup folder set to \"$label\".")
        }
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_auto_backup_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Automatic backup", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Saves your app data to this folder. Keeps the latest automatic backup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = state.enabled && state.treeUri.isNotBlank(),
                    onCheckedChange = { wantEnabled ->
                        if (wantEnabled && state.treeUri.isBlank()) {
                            folderPickerLauncher.launch(null)
                        } else {
                            scope.launch {
                                val nextFreq = if (wantEnabled && state.frequency == AutoBackupFrequency.OFF) {
                                    AutoBackupFrequency.EVERY_DAY
                                } else state.frequency
                                val updated = prefsRepo.updateAutoBackupState {
                                    it.copy(enabled = wantEnabled, frequency = nextFreq)
                                }
                                AutoBackupWorker.reconcileSchedule(context, updated)
                            }
                        }
                    },
                    modifier = Modifier.testTag("settings_auto_backup_toggle")
                )
            }

            OutlinedButton(
                onClick = { folderPickerLauncher.launch(null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_auto_backup_folder_button")
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (state.folderDisplayName.isNotBlank()) "Folder: ${state.folderDisplayName}" else "Choose backup folder"
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AutoBackupFrequency.entries.forEach { freq ->
                    val selected = if (freq == AutoBackupFrequency.OFF) {
                        !state.enabled || state.frequency == AutoBackupFrequency.OFF
                    } else {
                        state.frequency == freq && state.enabled
                    }
                    FilterChip(
                        selected = selected,
                        onClick = {
                            scope.launch {
                                val updated = prefsRepo.updateAutoBackupState { cur ->
                                    if (freq == AutoBackupFrequency.OFF) {
                                        cur.copy(enabled = false, frequency = AutoBackupFrequency.OFF)
                                    } else {
                                        cur.copy(enabled = cur.treeUri.isNotBlank(), frequency = freq)
                                    }
                                }
                                AutoBackupWorker.reconcileSchedule(context, updated)
                                if (freq != AutoBackupFrequency.OFF && updated.treeUri.isBlank()) {
                                    folderPickerLauncher.launch(null)
                                }
                            }
                        },
                        label = { Text(freq.label) },
                        modifier = Modifier.testTag("settings_auto_backup_freq_${freq.name.lowercase()}")
                    )
                }
            }

            HorizontalDivider()

            val lastSuccessText = if (state.lastSuccessEpochMs > 0L) {
                val formatted = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(state.lastSuccessEpochMs))
                "Last backup: $formatted" + if (state.lastSuccessFileName.isNotBlank()) " (${state.lastSuccessFileName})" else ""
            } else {
                "Last backup: Not yet"
            }
            Text(
                text = lastSuccessText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.isScheduled) {
                Text(
                    text = "Runs approximately ${state.frequency.label.lowercase()} (best effort under battery limits). Does not copy EPUBs or audio files.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (state.lastError.isNotBlank()) {
                Text(
                    text = "Last error: ${state.lastError}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (state.pendingCleanupWarning.isNotBlank()) {
                Text(
                    text = state.pendingCleanupWarning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Button(
                onClick = {
                    if (state.treeUri.isBlank()) {
                        folderPickerLauncher.launch(null)
                        return@Button
                    }
                    runningNow = true
                    scope.launch {
                        if (!state.enabled) {
                            prefsRepo.updateAutoBackupState {
                                it.copy(
                                    enabled = true,
                                    frequency = if (it.frequency == AutoBackupFrequency.OFF) AutoBackupFrequency.EVERY_DAY else it.frequency
                                )
                            }
                        }
                        val outcome = app.backupSyncRepository.runAutomaticBackupOnce()
                        runningNow = false
                        val msg = buildString {
                            append(outcome.message)
                            if (outcome.cleanupWarning.isNotBlank()) append(" ").append(outcome.cleanupWarning)
                        }
                        onMessage(msg)
                    }
                },
                enabled = !runningNow && state.treeUri.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_auto_backup_now_button")
            ) {
                Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (runningNow) "Backing up..." else "Backup now")
            }
        }
    }
}
