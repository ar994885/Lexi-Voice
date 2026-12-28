package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audiobook.FolderScopeAccounting
import com.example.audiobook.FolderScopeAccounting.CanonicalFolderGroup
import com.example.ui.LibraryViewModel
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiSectionHeader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * S16 — Book folders (B5: strictly EPUB books only).
 *
 * Drives rows from independent `EPUB_WATCH` scopes (falling back to legacy `watched_folders`
 * if scopes have not populated yet). Counts distinct visible EPUB rows only — never audiobooks.
 * Removing a folder here never touches Audio folders, source files, manual imports, or shared
 * persistable URI grants.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoldersAndPermissionsScreen(
    viewModel: LibraryViewModel,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val epubScopes by viewModel.epubFolderScopes.collectAsStateWithLifecycle()
    val allVisibleBooks by viewModel.allVisibleBooks.collectAsStateWithLifecycle()
    val scanProgress by viewModel.scanProgress.collectAsStateWithLifecycle()

    var resumeTick by remember { mutableIntStateOf(0) }
    var showDirectPathDialog by remember { mutableStateOf(false) }
    var showNeedPermissionDialog by remember { mutableStateOf(false) }
    var pendingRemoveGroup by remember { mutableStateOf<CanonicalFolderGroup?>(null) }
    var confirmRemoveAll by remember { mutableStateOf(false) }
    var customDirectPath by remember {
        mutableStateOf(Environment.getExternalStorageDirectory().absolutePath + "/Books")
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

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.addSafFolder(uri)
    }

    val effectiveScopes = remember(epubScopes, folders) {
        if (epubScopes.isNotEmpty()) epubScopes
        else FolderScopeAccounting.watchedFoldersAsEpubScopes(folders)
    }
    val groups = remember(effectiveScopes) { FolderScopeAccounting.groupScopes(effectiveScopes) }
    val bookCountsByGroup = remember(groups, allVisibleBooks) {
        groups.associate { group ->
            group.key to FolderScopeAccounting.countDistinctBooksInGroup(allVisibleBooks, group)
        }
    }
    val totalBooks = remember(bookCountsByGroup) { bookCountsByGroup.values.sum() }

    Scaffold(
        modifier = modifier.testTag("book_folders_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.folders_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                actions = {
                    TextButton(
                        onClick = { confirmRemoveAll = true },
                        enabled = groups.isNotEmpty() && !scanProgress.isScanning,
                        modifier = Modifier.testTag("book_folders_remove_all")
                    ) { Text("Remove all") }
                    IconButton(
                        onClick = { viewModel.syncNow() },
                        modifier = Modifier.testTag("folders_refresh_all")
                    ) {
                        Icon(
                            Icons.Default.Sync,
                            contentDescription = stringResource(R.string.folders_refresh_all)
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
                Box(modifier = Modifier.testTag("folders_add_saf_button")) {
                    AddFolderCard(
                        icon = Icons.Default.CreateNewFolder,
                        title = stringResource(R.string.folders_add_saf_title),
                        body = stringResource(R.string.folders_add_saf_body),
                        testTag = "folders_add_saf",
                        onClick = { safFolderLauncher.launch(null) }
                    )
                }
            }

            item {
                Box(modifier = Modifier.testTag("folders_add_direct_button")) {
                    AddFolderCard(
                        icon = Icons.Default.FolderSpecial,
                        title = stringResource(R.string.folders_add_direct_title),
                        body = stringResource(R.string.folders_add_direct_body),
                        testTag = "folders_add_direct",
                        onClick = {
                            if (canUseDirectPath) {
                                showDirectPathDialog = true
                            } else {
                                showNeedPermissionDialog = true
                            }
                        }
                    )
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                LexiSectionHeader(
                    title = stringResource(R.string.folders_section, groups.size)
                )
            }

            if (groups.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.folders_none),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(groups, key = { it.key }) { group ->
                    FolderRow(
                        group = group,
                        bookCount = bookCountsByGroup[group.key] ?: 0,
                        onRefresh = { group.members.forEach { viewModel.syncEpubScope(it) } },
                        onRemove = { pendingRemoveGroup = group }
                    )
                }
            }

            if (scanProgress.isScanning) {
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.folders_scanning),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            } else if (!scanProgress.lastSummaryMessage.isNullOrBlank()) {
                item {
                    Text(
                        text = scanProgress.lastSummaryMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("folders_scan_summary")
                    )
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        R.string.folders_footer,
                        groups.size,
                        totalBooks
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("folders_footer_text")
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { viewModel.scanDeviceForEpubs() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("folders_find_device_button")
                ) {
                    Text(stringResource(R.string.folders_find_device))
                }
            }
        }
    }

    if (showDirectPathDialog) {
        val quickDirs = remember { viewModel.commonStorageDirectories() }
        AlertDialog(
            onDismissRequest = { showDirectPathDialog = false },
            title = { Text("Add Direct Storage Path") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customDirectPath,
                        onValueChange = { customDirectPath = it },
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
                            onClick = { customDirectPath = dir.absolutePath },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(dir.absolutePath, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.addDirectFolderPath(customDirectPath)
                    showDirectPathDialog = false
                }) {
                    Text("Scan Folder")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDirectPathDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showNeedPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showNeedPermissionDialog = false },
            title = { Text("All-Files Access Required") },
            text = {
                Text(
                    "Enable All-Files Direct Scanning in Settings to add direct filesystem paths, " +
                        "or use Add a folder without extra permissions."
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
            title = { Text("Remove all book folders?") },
            text = { Text("This clears only watched book folders. Audio folders, exclusions, all library entries, and progress stay unchanged. No files are deleted.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemoveAll = false
                        viewModel.removeAllBookWatchFolders()
                    },
                    enabled = !scanProgress.isScanning,
                    modifier = Modifier.testTag("book_folders_remove_all_confirm")
                ) { Text("Remove all") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveAll = false }) { Text("Cancel") }
            }
        )
    }

    pendingRemoveGroup?.let { group ->
        val bookCount = bookCountsByGroup[group.key] ?: 0
        AlertDialog(
            onDismissRequest = { pendingRemoveGroup = null },
            title = { Text("Remove folder from Library?") },
            text = {
                Text(
                    "Remove \"${group.displayName}\" from Book folders? This removes its " +
                        "$bookCount auto-scanned EPUB book(s) from the Library, not your " +
                        "original files, manual imports, or Audio folders."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        group.members.forEach { viewModel.removeFolder(it.rawUriOrPath) }
                        pendingRemoveGroup = null
                    },
                    modifier = Modifier.testTag("folders_remove_confirm")
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRemoveGroup = null },
                    modifier = Modifier.testTag("folders_remove_cancel")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun AddFolderCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    testTag: String,
    onClick: () -> Unit
) {
    LexiCard(
        onClick = onClick,
        flat = true,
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
private fun FolderRow(
    group: CanonicalFolderGroup,
    bookCount: Int,
    onRefresh: () -> Unit,
    onRemove: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val lastSynced = remember(group.lastSyncedAt) {
        if (group.lastSyncedAt <= 0L) {
            null
        } else {
            SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(group.lastSyncedAt))
        }
    }
    val isEmpty = bookCount == 0

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (isEmpty) {
                MaterialTheme.colorScheme.surfaceContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("folders_row_${group.key}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (group.isDirectPath) {
                    Icons.Default.FolderSpecial
                } else {
                    Icons.Default.Folder
                },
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
                        text = stringResource(R.string.folders_duplicate),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.folders_counts, bookCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (isEmpty) {
                    Text(
                        text = stringResource(R.string.folders_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (lastSynced != null) {
                    Text(
                        text = stringResource(R.string.folders_last_scanned, lastSynced),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.folders_row_options)
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.folders_refresh)) },
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRefresh()
                        },
                        modifier = Modifier.testTag("folders_row_refresh")
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.folders_remove),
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
