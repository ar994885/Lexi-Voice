package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audiobook.FolderScopeAccounting
import com.example.audiobook.FolderScopeAccounting.CanonicalFolderGroup
import com.example.data.db.FolderScopeEntity
import com.example.data.repo.AudioExclusionPreview
import com.example.data.repo.ExclusionExistingRowsAction
import com.example.ui.AudiobooksViewModel
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiSectionHeader
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

private data class PendingAudioExclusion(
    val uriOrPath: String,
    val treeUri: Uri?,
    val displayName: String,
    val isDirectPath: Boolean,
    val preview: AudioExclusionPreview
)

/**
 * B5 — Dedicated Audio folders screen (Listen → ⋮ → Audio folders).
 *
 * Strictly manages `AUDIO_WATCH` and B4 `AUDIO_EXCLUDED` scopes:
 * - Displays distinct audiobook counts only (grouped MP3 folder = 1 audiobook).
 * - Zero EPUB counts or actions.
 * - Removing a folder or excluding it never deletes source files, Book folders, manual imports,
 *   or shared OS persistable URI grants.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioFoldersScreen(
    viewModel: AudiobooksViewModel,
    onBack: () -> Unit,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    val audiobooks by viewModel.audiobooks.collectAsStateWithLifecycle()
    val audioWatchFolders by viewModel.audioWatchFolders.collectAsStateWithLifecycle()
    val excludedFolders by viewModel.excludedAudioFolders.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()

    var resumeTick by remember { mutableIntStateOf(0) }
    var showDirectPathDialog by remember { mutableStateOf(false) }
    var showDirectExcludeDialog by remember { mutableStateOf(false) }
    var showNeedPermissionDialog by remember { mutableStateOf(false) }
    var pendingRemoveGroup by remember { mutableStateOf<CanonicalFolderGroup?>(null) }
    var confirmRemoveAll by remember { mutableStateOf(false) }
    var pendingExclusion by remember { mutableStateOf<PendingAudioExclusion?>(null) }
    var customDirectPath by remember {
        mutableStateOf(Environment.getExternalStorageDirectory().absolutePath + "/Audiobooks")
    }
    var customExcludePath by remember {
        mutableStateOf(Environment.getExternalStorageDirectory().absolutePath + "/Podcasts")
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val canUseDirectPath = remember(resumeTick) {
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) ||
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED)
    }

    val safWatchFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.addAudioWatchFolderUri(uri)
    }

    val safExcludeFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val displayName = runCatching {
                DocumentFile.fromTreeUri(context, uri)?.name
            }.getOrNull().orEmpty().ifBlank {
                uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/').orEmpty()
                    .ifBlank { "Excluded Folder" }
            }
            coroutineScope.launch {
                val preview = viewModel.previewAudioExclusion(uri.toString())
                pendingExclusion = PendingAudioExclusion(
                    uriOrPath = uri.toString(),
                    treeUri = uri,
                    displayName = displayName,
                    isDirectPath = false,
                    preview = preview
                )
            }
        }
    }

    val watchGroups = remember(audioWatchFolders) {
        FolderScopeAccounting.groupScopes(audioWatchFolders)
    }
    val audioCountsByGroup = remember(watchGroups, audiobooks) {
        watchGroups.associate { group ->
            group.key to FolderScopeAccounting.countDistinctAudiobooksInGroup(audiobooks, group)
        }
    }
    val totalAudiobooks = remember(audioCountsByGroup) { audioCountsByGroup.values.sum() }

    Scaffold(
        modifier = modifier.testTag("audio_folders_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("audio_folders_back")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.audio_folders_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                actions = {
                    TextButton(
                        onClick = { confirmRemoveAll = true },
                        enabled = watchGroups.isNotEmpty() && !isScanning,
                        modifier = Modifier.testTag("audio_folders_remove_all")
                    ) { Text("Remove all") }
                    IconButton(
                        onClick = { viewModel.scanFoldersForM4b() },
                        modifier = Modifier.testTag("audio_folders_refresh_all")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = stringResource(R.string.audio_folders_refresh_all)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                AudioActionCard(
                    icon = Icons.Default.CreateNewFolder,
                    title = stringResource(R.string.audio_folders_add_saf_title),
                    body = stringResource(R.string.audio_folders_add_saf_body),
                    testTag = "audio_folders_add_saf_button",
                    onClick = { safWatchFolderLauncher.launch(null) }
                )
            }

            item {
                AudioActionCard(
                    icon = Icons.Default.FolderSpecial,
                    title = stringResource(R.string.audio_folders_add_direct_title),
                    body = stringResource(R.string.audio_folders_add_direct_body),
                    testTag = "audio_folders_add_direct_button",
                    onClick = {
                        if (canUseDirectPath) showDirectPathDialog = true
                        else showNeedPermissionDialog = true
                    }
                )
            }

            item {
                Spacer(Modifier.height(4.dp))
                LexiSectionHeader(
                    title = stringResource(R.string.audio_folders_section, watchGroups.size)
                )
            }

            if (watchGroups.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.audio_folders_none),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(watchGroups, key = { it.key }) { group ->
                    AudioFolderRow(
                        group = group,
                        audiobookCount = audioCountsByGroup[group.key] ?: 0,
                        onRefresh = { group.members.forEach { viewModel.refreshAudioWatchFolder(it) } },
                        onRemove = { pendingRemoveGroup = group }
                    )
                }
            }

            if (isScanning) {
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.audio_folders_scanning),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        R.string.audio_folders_footer,
                        watchGroups.size,
                        totalAudiobooks
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("audio_folders_footer_text")
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { viewModel.scanFoldersForM4b() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("audio_folders_find_device_button")
                ) {
                    Text(stringResource(R.string.audio_folders_find_device))
                }
            }

            item {
                Spacer(Modifier.height(12.dp))
                LexiSectionHeader(title = stringResource(R.string.audio_folders_excluded_section))
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.audio_folders_excluded_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { safExcludeFolderLauncher.launch(null) },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("audio_folders_exclude_saf_button")
                    ) {
                        Text(
                            text = stringResource(R.string.audio_folders_excluded_add_saf),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (canUseDirectPath) showDirectExcludeDialog = true
                            else showNeedPermissionDialog = true
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("audio_folders_exclude_direct_button")
                    ) {
                        Text(
                            text = stringResource(R.string.audio_folders_excluded_add_direct),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (excludedFolders.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.audio_folders_excluded_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(
                    items = excludedFolders,
                    key = { "excluded:${it.id}:${it.rawUriOrPath}" }
                ) { scope ->
                    ExcludedAudioFolderRow(
                        scope = scope,
                        onRemove = {
                            viewModel.removeAudioExclusion(scope.rawUriOrPath, rescanAfter = true)
                        }
                    )
                }
            }
        }
    }

    if (showDirectPathDialog) {
        val quickDirs = remember { viewModel.commonStorageDirectories() }
        DirectAudioPathDialog(
            title = "Add Audio Directory Path",
            confirmLabel = "Scan Folder",
            path = customDirectPath,
            onPathChange = { customDirectPath = it },
            quickDirs = quickDirs,
            onDismiss = { showDirectPathDialog = false },
            onConfirm = {
                val dir = File(customDirectPath.trim())
                if (dir.exists() && dir.isDirectory) {
                    viewModel.addAudioWatchFolder(
                        uriOrPath = dir.absolutePath,
                        displayName = dir.name.ifBlank { "Audio Folder" },
                        isDirectPath = true,
                        scanAfter = true
                    )
                }
                showDirectPathDialog = false
            }
        )
    }

    if (showDirectExcludeDialog) {
        val quickDirs = remember { viewModel.commonStorageDirectories() }
        DirectAudioPathDialog(
            title = "Exclude Audio Directory Path",
            confirmLabel = "Continue",
            path = customExcludePath,
            onPathChange = { customExcludePath = it },
            quickDirs = quickDirs,
            onDismiss = { showDirectExcludeDialog = false },
            onConfirm = {
                val trimmed = customExcludePath.trim()
                if (trimmed.isNotEmpty()) {
                    val dir = File(trimmed)
                    val displayName = dir.name.ifBlank {
                        trimmed.substringAfterLast('/').ifBlank { "Excluded Folder" }
                    }
                    coroutineScope.launch {
                        val preview = viewModel.previewAudioExclusion(trimmed)
                        pendingExclusion = PendingAudioExclusion(
                            uriOrPath = trimmed,
                            treeUri = null,
                            displayName = displayName,
                            isDirectPath = true,
                            preview = preview
                        )
                    }
                }
                showDirectExcludeDialog = false
            }
        )
    }

    if (showNeedPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showNeedPermissionDialog = false },
            title = { Text("All-Files Access Required") },
            text = {
                Text(
                    "Enable All-Files Direct Scanning in Settings to use direct filesystem paths, " +
                        "or pick a folder without extra permissions."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showNeedPermissionDialog = false
                    onNavigateToSettings()
                }) {
                    Text("Open Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNeedPermissionDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (confirmRemoveAll) {
        AlertDialog(
            onDismissRequest = { confirmRemoveAll = false },
            title = { Text("Remove all audio folders?") },
            text = { Text("This clears only watched audio folders. Excluded folders, saved export folders, Book folders, all library entries, and progress stay unchanged. No files are deleted.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemoveAll = false
                        viewModel.removeAllAudioWatchFolders()
                    },
                    enabled = !isScanning,
                    modifier = Modifier.testTag("audio_folders_remove_all_confirm")
                ) { Text("Remove all") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveAll = false }) { Text("Cancel") }
            }
        )
    }

    pendingRemoveGroup?.let { group ->
        AlertDialog(
            onDismissRequest = { pendingRemoveGroup = null },
            title = { Text("Remove audio folder?") },
            text = {
                Text(
                    "Remove \"${group.displayName}\" from Audio folders? " +
                        "Your original audio files, Book folders, and manual or linked audiobooks " +
                        "will not be deleted."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        group.members.forEach { viewModel.removeAudioWatchFolder(it.rawUriOrPath) }
                        pendingRemoveGroup = null
                    },
                    modifier = Modifier.testTag("audio_folders_remove_confirm")
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRemoveGroup = null },
                    modifier = Modifier.testTag("audio_folders_remove_cancel")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingExclusion?.let { pending ->
        val preview = pending.preview
        val hasHideable = preview.hideableAutoScanCount > 0
        AlertDialog(
            onDismissRequest = { pendingExclusion = null },
            title = { Text(stringResource(R.string.audio_folders_excluded_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Future automatic audio scans will skip \"${pending.displayName}\" and its subfolders. " +
                            "Manual imports, source files, and Book folders are never affected."
                    )
                    if (preview.totalMatching > 0) {
                        Text(
                            buildString {
                                append("Found ${preview.totalMatching} existing entr")
                                append(if (preview.totalMatching == 1) "y" else "ies")
                                append(" in Listen")
                                if (hasHideable) {
                                    append(" (${preview.hideableAutoScanCount} unplayed automatic")
                                    if (preview.protectedCount > 0) {
                                        append(", ${preview.protectedCount} protected/manual/linked/played")
                                    }
                                    append(").")
                                } else {
                                    append(". All are protected (manual, exported, legacy, linked, or played) and will stay visible.")
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    Button(
                        onClick = {
                            if (pending.treeUri != null) {
                                viewModel.excludeAudioFolderUri(
                                    treeUri = pending.treeUri,
                                    existingRowsAction = ExclusionExistingRowsAction.KEEP_VISIBLE
                                )
                            } else {
                                viewModel.excludeAudioFolder(
                                    uriOrPath = pending.uriOrPath,
                                    displayName = pending.displayName,
                                    isDirectPath = pending.isDirectPath,
                                    existingRowsAction = ExclusionExistingRowsAction.KEEP_VISIBLE
                                )
                            }
                            pendingExclusion = null
                        },
                        modifier = Modifier.testTag("audio_exclusion_keep_button")
                    ) {
                        Text(stringResource(R.string.audio_folders_excluded_keep))
                    }
                    if (hasHideable) {
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = {
                                if (pending.treeUri != null) {
                                    viewModel.excludeAudioFolderUri(
                                        treeUri = pending.treeUri,
                                        existingRowsAction = ExclusionExistingRowsAction.HIDE_FROM_LIBRARY
                                    )
                                } else {
                                    viewModel.excludeAudioFolder(
                                        uriOrPath = pending.uriOrPath,
                                        displayName = pending.displayName,
                                        isDirectPath = pending.isDirectPath,
                                        existingRowsAction = ExclusionExistingRowsAction.HIDE_FROM_LIBRARY
                                    )
                                }
                                pendingExclusion = null
                            },
                            modifier = Modifier.testTag("audio_exclusion_hide_button")
                        ) {
                            Text(
                                text = stringResource(R.string.audio_folders_excluded_hide),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingExclusion = null },
                    modifier = Modifier.testTag("audio_exclusion_cancel_button")
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun DirectAudioPathDialog(
    title: String,
    confirmLabel: String,
    path: String,
    onPathChange: (String) -> Unit,
    quickDirs: List<File>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = path,
                    onValueChange = onPathChange,
                    label = { Text("Directory Path") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Quick Shortcuts:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                quickDirs.forEach { dir ->
                    OutlinedButton(
                        onClick = { onPathChange(dir.absolutePath) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(dir.absolutePath, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun AudioActionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    testTag: String,
    onClick: () -> Unit
) {
    LexiCard(
        onClick = onClick,
        modifier = Modifier.testTag(testTag)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AudioFolderRow(
    group: CanonicalFolderGroup,
    audiobookCount: Int,
    onRefresh: () -> Unit,
    onRemove: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val lastSynced = remember(group.lastSyncedAt) {
        if (group.lastSyncedAt <= 0L) null
        else SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(group.lastSyncedAt))
    }
    val isEmpty = audiobookCount == 0

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isEmpty) {
                MaterialTheme.colorScheme.surfaceContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("audio_folders_row_${group.key}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (group.isDirectPath) Icons.Default.FolderSpecial else Icons.Default.Folder,
                contentDescription = null,
                tint = if (isEmpty) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isEmpty) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (group.isDuplicateRoute) {
                    Text(
                        text = stringResource(R.string.audio_folders_duplicate),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.audio_folders_counts, audiobookCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (isEmpty) {
                    Text(
                        text = stringResource(R.string.audio_folders_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (lastSynced != null) {
                    Text(
                        text = stringResource(R.string.audio_folders_last_scanned, lastSynced),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.audio_folders_row_options)
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.audio_folders_refresh)) },
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRefresh()
                        },
                        modifier = Modifier.testTag("audio_folders_row_refresh")
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.audio_folders_remove),
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onRemove()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExcludedAudioFolderRow(
    scope: FolderScopeEntity,
    onRemove: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("audio_excluded_row_${scope.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.FolderOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = scope.displayName.ifBlank {
                        scope.rawUriOrPath.substringAfterLast('/').substringAfterLast(':')
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = scope.rawUriOrPath,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.testTag("audio_excluded_remove_${scope.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = stringResource(R.string.audio_folders_excluded_remove),
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
