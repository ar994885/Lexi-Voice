package com.example.ui.screens

import com.example.data.prefs.AppUiDensity
import com.example.ui.theme.chromeSpace
import com.example.ui.theme.chromeAppBarHeight

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import com.example.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.data.prefs.AppThemeMode
import com.example.data.prefs.AppColorTheme
import com.example.ui.components.AppColorThemeSelector
import com.example.data.prefs.FloatingAppearanceMode
import com.example.data.prefs.FloatingOverlaySettings
import com.example.data.prefs.ReaderSettings
import com.example.data.repo.BackupSyncRepository
import com.example.export.EpubCheckRunner
import com.example.overlay.FloatingOverlayController
import com.example.overlay.OverlayStyleHelper
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsStateHolder
import com.example.ui.components.ReadingModeSection
import com.example.ui.components.TtsControlsModalSheet
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val OVERLAY_BG_SWATCHES = listOf(
    0xE61E1E24.toInt(),
    0xE61A237E.toInt(),
    0xE6004D40.toInt(),
    0xE64A148C.toInt(),
    0xEBFAF5E8.toInt(),
    0xF2FFFFFF.toInt()
)

private val OVERLAY_BORDER_SWATCHES = listOf(
    0x33FFFFFF,
    0xFF7C4DFF.toInt(),
    0xFF00BFA5.toInt(),
    0xFFFFB300.toInt(),
    0xFFFF5252.toInt(),
    0xFF1F2937.toInt()
)

/**
 * One settings group: the S17 name and the one-line explanation under it (8.17). Rows
 * still carry no explanation of their own; that is the next pass.
 */
@Composable
private fun SettingsGroupHeader(
    title: String,
    explanation: String,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = explanation,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onOpenPronunciationRules: () -> Unit = {},
    onOpenBookFolders: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onOpenStudio: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val prefsRepo = app.preferencesRepository
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val ttsState by TtsStateHolder.state.collectAsStateWithLifecycle()
    val savedExportFolders by prefsRepo.savedExportFolders.collectAsStateWithLifecycle(initialValue = emptyList())
    val overlaySettings by prefsRepo.floatingOverlaySettings.collectAsStateWithLifecycle(
        initialValue = FloatingOverlaySettings()
    )
    val readerSettings by prefsRepo.readerSettings.collectAsStateWithLifecycle(
        initialValue = ReaderSettings()
    )
    val appThemeMode by prefsRepo.appThemeMode.collectAsStateWithLifecycle(
        initialValue = AppThemeMode.SYSTEM
    )

    val appColorTheme by prefsRepo.appColorTheme.collectAsStateWithLifecycle(
        initialValue = AppColorTheme.CLASSIC_ORANGE
    )

    val appUiDensity by prefsRepo.appUiDensity.collectAsStateWithLifecycle(initialValue = AppUiDensity.COMPACT)
    val showBookCoverInTtsNotification by prefsRepo.showBookCoverInTtsNotification.collectAsStateWithLifecycle(initialValue = true)

    var settingsQuery by rememberSaveable { mutableStateOf("") }
    var resumeTick by remember { mutableIntStateOf(0) }
    var showTtsSheet by remember { mutableStateOf(false) }
    var showAboutNotice by remember { mutableStateOf(false) }
    // Read on composition and after a removal; a directory check, so no I/O thread needed.
    var validatorInstalled by remember(resumeTick) {
        mutableStateOf(EpubCheckRunner.isAvailable(context))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Audiobook auto-discovery needs the audio media permission only. All Files
    // Access is no longer requested: it is a restricted permission that Play
    // grants to a narrow set of app categories, and MediaStore + SAF cover this
    // app's storage needs without it.
    val hasAudioMediaAccess = remember(resumeTick) {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    // True only in the Pro edition, where the flavour manifest declares
    // MANAGE_EXTERNAL_STORAGE. Read from a boolean resource so the shared UI needs
    // no BuildConfig.FLAVOR check.
    val hasAllFilesScanCapability = context.resources.getBoolean(R.bool.feature_all_files_scan)

    val hasAllFilesAccess = remember(resumeTick) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
    }

    val hasNotificationPerm = remember(resumeTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    val hasOverlayPerm = remember(resumeTick) {
        Settings.canDrawOverlays(context)
    }

    val isIgnoringBatteryOptimizations = remember(resumeTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { resumeTick++ }

    val audioMediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { resumeTick++ }

    val snackbarHostState = remember { SnackbarHostState() }
    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                app.backupSyncRepository.exportToUriChecked(uri).fold(
                    onSuccess = {
                        snackbarHostState.showSnackbar("Exported rules, bookmarks & highlights (.json)")
                    },
                    onFailure = { err ->
                        snackbarHostState.showSnackbar(err.message ?: "Failed to export backup file")
                    }
                )
            }
        }
    }
    var updateBusy by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf("") }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                app.backupSyncRepository.importFromUri(uri).fold(
                    onSuccess = { summary ->
                        snackbarHostState.showSnackbar(
                            "Imported ${summary.addedRules} rule(s), ${summary.addedBookmarks} highlight(s), " +
                                "${summary.restoredReadingPositions} reading position(s) & " +
                                "${summary.restoredAudiobookPositions} audiobook position(s)" +
                                if (summary.skippedBookRules > 0) {
                                    " \u2014 ${summary.skippedBookRules} book rule(s) skipped, their book is not in the library yet"
                                } else ""
                        )
                    },
                    onFailure = { err ->
                        snackbarHostState.showSnackbar("Import failed: ${err.message ?: "Invalid JSON"}")
                    }
                )
            }
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            // Settings is a top-level destination with its own tab, so it has no drawer
            // button (8.17).
            TopAppBar(
                expandedHeight = chromeAppBarHeight(),
                modifier = Modifier.statusBarsPadding(),
                title = { Text("Settings") }
            )
        }
    ) { paddingValues ->
        // S17 row-level search: filter individual settings using SettingsSearchCatalog
        // while keeping group headers visible whenever at least one child row matches.
        val capabilities = remember(hasAllFilesScanCapability, savedExportFolders.size) {
            SettingsSearchCapabilities(
                hasAllFilesScan = hasAllFilesScanCapability,
                epubCheckEnabled = com.example.BuildConfig.EPUBCHECK,
                inAppUpdaterEnabled = com.example.BuildConfig.IN_APP_UPDATER,
                hasSavedExportFolders = savedExportFolders.isNotEmpty()
            )
        }
        val matchedRows = remember(settingsQuery, capabilities) {
            filterSettingsRows(settingsQuery, capabilities)
        }
        fun hasRow(id: SettingsRowId): Boolean = id in matchedRows

        val show_reading = hasRow(SettingsRowId.READING_MODE) ||
            hasRow(SettingsRowId.VOLUME_KEYS) ||
            hasRow(SettingsRowId.READER_DISPLAY_GUIDE)
        val show_listening = hasRow(SettingsRowId.VOICE_AND_ENGINE) ||
            hasRow(SettingsRowId.PRONUNCIATION_RULES)
        val show_engines = hasRow(SettingsRowId.SPEECH_ENGINES)
        val show_playback = hasRow(SettingsRowId.REWIND_SECONDS) ||
            hasRow(SettingsRowId.FORWARD_SECONDS) ||
            hasRow(SettingsRowId.TTS_NOTIFICATION_COVER)
        val show_appearance = hasRow(SettingsRowId.UI_DENSITY) ||
            hasRow(SettingsRowId.APP_THEME) ||
            hasRow(SettingsRowId.APP_COLOR_THEME) ||
            hasRow(SettingsRowId.FLOATING_PLAYER)
        val show_library = hasRow(SettingsRowId.SHOW_LIBRARY_FOLDERS) ||
            hasRow(SettingsRowId.BOOK_FOLDERS)
        val show_production = hasRow(SettingsRowId.SAVED_EXPORT_FOLDERS) ||
            hasRow(SettingsRowId.PRODUCTION_EMPTY_GUIDANCE)
        val show_storage = hasRow(SettingsRowId.PERM_NOTIFICATIONS) ||
            hasRow(SettingsRowId.PERM_ALL_FILES) ||
            hasRow(SettingsRowId.PERM_AUDIO_MEDIA) ||
            hasRow(SettingsRowId.PERM_OVERLAY) ||
            hasRow(SettingsRowId.PERM_BATTERY) ||
            hasRow(SettingsRowId.VALIDATOR)
        val show_backup = hasRow(SettingsRowId.BACKUP_RESTORE)
        val show_about = hasRow(SettingsRowId.ABOUT) ||
            hasRow(SettingsRowId.CHECK_UPDATES)
        val nothingMatched = matchedRows.isEmpty()

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(chromeSpace(10,16)),
            verticalArrangement = Arrangement.spacedBy(chromeSpace(6,12))
        ) {
            item {
                OutlinedTextField(
                    value = settingsQuery,
                    onValueChange = { settingsQuery = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (settingsQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { settingsQuery = "" },
                                modifier = Modifier.testTag("settings_search_clear")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    placeholder = { Text("Search settings") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_search")
                )
            }

            if (nothingMatched) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                            .testTag("settings_search_empty"),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "No setting matches \"${settingsQuery.trim()}\".",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = { settingsQuery = "" },
                            modifier = Modifier.testTag("settings_search_empty_clear")
                        ) {
                            Text("Clear search")
                        }
                    }
                }
            }
            if (show_engines) {
                item {
                    SettingsGroupHeader(
                        title = "Speech engines",
                        explanation = "Engines that ship with the system cannot be uninstalled, so they are switched off here instead. A disabled engine is not offered for narration, not used for a character, and not asked for its voices.",
                        testTag = "settings_group_engines"
                    )
                }
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier.fillMaxWidth().testTag("settings_engine_list")
                    ) {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            val engines = ttsState.availableEngines
                            if (engines.isEmpty()) {
                                Text(
                                    text = "No speech engines reported yet. Open a book and start narration once, then come back.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                )
                            }
                            engines.forEach { engine ->
                                val isDisabled = engine.packageName in ttsState.disabledEngines
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            scope.launch {
                                                val next = if (isDisabled) {
                                                    ttsState.disabledEngines - engine.packageName
                                                } else {
                                                    ttsState.disabledEngines + engine.packageName
                                                }
                                                prefsRepo.updateTtsSettings { it.copy(disabledEngines = next) }
                                                TtsPlaybackService.sendAction(
                                                    context,
                                                    TtsPlaybackService.ACTION_RELOAD_ENGINES
                                                )
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                        .testTag("engine_toggle_${engine.packageName}"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(engine.label.ifBlank { engine.packageName }, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            text = if (isDisabled) "Off — will not narrate" else engine.packageName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    androidx.compose.material3.Switch(
                                        checked = !isDisabled,
                                        onCheckedChange = null
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (show_reading) {
            item {
                SettingsGroupHeader(
                    title = "Reading",
                    explanation = "How a book is laid out and turned. Font size, spacing and theme stay in the book's own display settings, where there is a live preview.",
                    testTag = "settings_group_reading"
                )
            }

            // The default reading mode lives here as well as in the reader, because it is a
            // preference rather than a per-session choice: choosing it should not require
            // opening a book first.
            if (hasRow(SettingsRowId.READING_MODE)) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ReadingModeSection(
                            readerSettings = readerSettings,
                            onUpdateSettings = { transform ->
                                val next = transform(readerSettings)
                                scope.launch { prefsRepo.updateReaderSettings { next } }
                                readerSettings
                            },
                            modifier = Modifier.padding(chromeSpace(10,14))
                        )
                    }
                }
            }

            if (hasRow(SettingsRowId.VOLUME_KEYS)) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(chromeSpace(10,14)), verticalArrangement = Arrangement.spacedBy(chromeSpace(6,10))) {
                            // No appearance controls here on purpose: font size, spacing, theme
                            // and margins are edited in the reader's own sheet, with a live
                            // preview. Two editors for one preference is how the shelf, the mini
                            // bar and the rules scope each went wrong (8J, bug 6).
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text("Volume keys turn pages", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Use Volume Down / Up to turn pages or scroll while reading",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = readerSettings.volumeKeysTurnPages,
                                    onCheckedChange = { checked ->
                                        scope.launch {
                                            prefsRepo.updateReaderSettings { it.copy(volumeKeysTurnPages = checked) }
                                        }
                                    },
                                    modifier = Modifier.testTag("settings_volume_keys_switch")
                                )
                            }
                        }
                    }
                }
            }

            if (hasRow(SettingsRowId.READER_DISPLAY_GUIDE)) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_reader_display_guide")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(chromeSpace(10,14)),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Display & typography", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "In Reader Options → Visual / Themes. Open a book to adjust font size, line spacing, margins, and reading theme.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onOpenLibrary,
                                modifier = Modifier.testTag("settings_open_library_for_display")
                            ) {
                                Text("Library")
                            }
                        }
                    }
                }
            }

            }
            if (show_listening) {
            item {
                SettingsGroupHeader(
                    title = "Listening & voices",
                    explanation = "Engine, language, voice, speed and pitch, plus the rules that change how words are spoken.",
                    testTag = "settings_group_listening"
                )
            }

            if (hasRow(SettingsRowId.VOICE_AND_ENGINE)) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(chromeSpace(10,14)),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Voice and engine", style = MaterialTheme.typography.titleSmall)
                                val summary = buildString {
                                    append(ttsState.availableEngines.firstOrNull { it.packageName == ttsState.selectedEnginePackage }?.label ?: "System Default")
                                    if (ttsState.selectedLocaleTag.isNotBlank()) append(" • ${ttsState.selectedLocaleTag}")
                                }
                                Text(
                                    text = summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = { showTtsSheet = true },
                                modifier = Modifier.testTag("settings_configure_tts_button")
                            ) {
                                Text("Configure")
                            }
                        }
                    }
                }
            }

            if (hasRow(SettingsRowId.PRONUNCIATION_RULES)) {
                item {
                    Card(
                        onClick = onOpenPronunciationRules,
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_speaking_text_process_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(chromeSpace(10,14)),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Spellcheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Pronunciation rules", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Custom pronunciation & word replacement rules for TTS and audio export",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = onOpenPronunciationRules) {
                                Text("Rules")
                            }
                        }
                    }
                }
            }

            }
            if (show_playback) {
            item {
                SettingsGroupHeader(
                    title = "Playback",
                    explanation = "Skip distances for audiobooks and TTS playback notifications.",
                    testTag = "settings_group_playback"
                )
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(chromeSpace(10,14)),
                        verticalArrangement = Arrangement.spacedBy(chromeSpace(6,10))
                    ) {
                        if (hasRow(SettingsRowId.REWIND_SECONDS)) {
                            SettingsStepperRow(
                                title = "Rewind",
                                seconds = readerSettings.audiobookRewindSeconds,
                                testTag = "settings_rewind",
                                onChange = { next ->
                                    scope.launch {
                                        prefsRepo.updateReaderSettings { it.copy(audiobookRewindSeconds = next) }
                                    }
                                }
                            )
                        }
                        if (hasRow(SettingsRowId.FORWARD_SECONDS)) {
                            SettingsStepperRow(
                                title = "Forward",
                                seconds = readerSettings.audiobookForwardSeconds,
                                testTag = "settings_forward",
                                onChange = { next ->
                                    scope.launch {
                                        prefsRepo.updateReaderSettings { it.copy(audiobookForwardSeconds = next) }
                                    }
                                }
                            )
                        }
                        if (hasRow(SettingsRowId.TTS_NOTIFICATION_COVER)) {
                            if (hasRow(SettingsRowId.REWIND_SECONDS) || hasRow(SettingsRowId.FORWARD_SECONDS)) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            Text(
                                text = "Notifications",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        scope.launch {
                                            prefsRepo.setShowBookCoverInTtsNotification(!showBookCoverInTtsNotification)
                                        }
                                    }
                                    .testTag("settings_tts_notification_cover"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Show book cover in TTS notification",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Display the active book's cover on the playback notification and lock screen.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = showBookCoverInTtsNotification,
                                    onCheckedChange = { checked ->
                                        scope.launch {
                                            prefsRepo.setShowBookCoverInTtsNotification(checked)
                                        }
                                    },
                                    modifier = Modifier.testTag("settings_tts_notification_cover_switch")
                                )
                            }
                        }
                    }
                }
            }

            }
            if (show_appearance) {
            item {
                SettingsGroupHeader(
                    title = "Appearance",
                    explanation = "The app theme and how the floating player looks.",
                    testTag = "settings_group_appearance"
                )
            }

            if (hasRow(SettingsRowId.UI_DENSITY) || hasRow(SettingsRowId.APP_THEME) || hasRow(SettingsRowId.APP_COLOR_THEME)) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(chromeSpace(10,14)),
                            verticalArrangement = Arrangement.spacedBy(chromeSpace(6,10))
                        ) {
                            if (hasRow(SettingsRowId.UI_DENSITY)) {
                                Column {
                                    Text("Interface density", style = MaterialTheme.typography.titleSmall)
                                    Text("Controls and panels only; book typography and phone text size are unchanged.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        AppUiDensity.entries.forEach { mode ->
                                            FilterChip(
                                                selected = appUiDensity == mode,
                                                onClick = { scope.launch { prefsRepo.setAppUiDensity(mode) } },
                                                label = { Text(mode.label) },
                                                modifier = Modifier.testTag("settings_ui_density_${mode.name.lowercase()}")
                                            )
                                        }
                                    }
                                    Text(appUiDensity.description, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (hasRow(SettingsRowId.UI_DENSITY) &&
                                (hasRow(SettingsRowId.APP_THEME) || hasRow(SettingsRowId.APP_COLOR_THEME))) {
                                HorizontalDivider()
                            }
                            if (hasRow(SettingsRowId.APP_THEME)) {
                                Column {
                                    Text("Appearance mode", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "System follows the phone's dark mode. Light and dark " +
                                            "override it for LexiVoice only; a book's own reading theme " +
                                            "is still chosen inside the book.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AppThemeMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = appThemeMode == mode,
                                            onClick = {
                                                scope.launch { prefsRepo.setAppThemeMode(mode) }
                                            },
                                            label = { Text(mode.label) },
                                            modifier = Modifier.testTag(
                                                "settings_theme_mode_${mode.name.lowercase()}"
                                            )
                                        )
                                    }
                                }
                                Text(
                                    text = appThemeMode.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (hasRow(SettingsRowId.APP_THEME) && hasRow(SettingsRowId.APP_COLOR_THEME)) {
                                HorizontalDivider()
                            }
                            if (hasRow(SettingsRowId.APP_COLOR_THEME)) {
                                AppColorThemeSelector(
                                    selected = appColorTheme,
                                    appearanceMode = appThemeMode,
                                    onSelect = { theme ->
                                        scope.launch { prefsRepo.setAppColorTheme(theme) }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (hasRow(SettingsRowId.FLOATING_PLAYER)) {
                item {
                    FloatingOverlayControlsCard(
                        settings = overlaySettings,
                        onMasterEnabledChange = { enabled ->
                            FloatingOverlayController.setMasterEnabled(context, enabled)
                        },
                        onUpdateSettings = { transform ->
                            scope.launch { prefsRepo.updateFloatingOverlaySettings(transform) }
                        }
                    )
                }
            }

            }
            if (show_library) {
            item {
                SettingsGroupHeader(
                    title = "Library & folders",
                    explanation = "What the Library screen shows.",
                    testTag = "settings_group_library"
                )
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(chromeSpace(10,14)), verticalArrangement = Arrangement.spacedBy(chromeSpace(6,10))) {
                        if (hasRow(SettingsRowId.SHOW_LIBRARY_FOLDERS)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text("Show folder filters in the library", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Display indexed folder filter pills in the Library screen",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = readerSettings.showLibraryFolders,
                                    onCheckedChange = { checked ->
                                        scope.launch {
                                            prefsRepo.updateReaderSettings { it.copy(showLibraryFolders = checked) }
                                        }
                                    },
                                    modifier = Modifier.testTag("settings_show_library_folders_switch")
                                )
                            }
                        }
                        if (hasRow(SettingsRowId.SHOW_LIBRARY_FOLDERS) && hasRow(SettingsRowId.BOOK_FOLDERS)) {
                            HorizontalDivider()
                        }
                        if (hasRow(SettingsRowId.BOOK_FOLDERS)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenBookFolders)
                                    .padding(vertical = 4.dp)
                                    .testTag("settings_book_folders_row"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Book folders", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Manage indexed folders and scan permissions for your books",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = onOpenBookFolders,
                                    modifier = Modifier.testTag("settings_book_folders_button")
                                ) {
                                    Text("Manage")
                                }
                            }
                        }
                    }
                }
            }

            }
            if (show_production) {
            if (savedExportFolders.isNotEmpty() && hasRow(SettingsRowId.SAVED_EXPORT_FOLDERS)) {
                item {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Production defaults",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Where exports are saved. ${savedExportFolders.size} folder(s) saved.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                items(savedExportFolders, key = { it.uri }) { folder ->
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = folder.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    scope.launch { prefsRepo.removeSavedExportFolder(folder.uri) }
                                }
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove Saved Export Folder")
                            }
                        }
                    }
                }
            } else if (hasRow(SettingsRowId.PRODUCTION_EMPTY_GUIDANCE)) {
                item {
                    SettingsGroupHeader(
                        title = "Production defaults",
                        explanation = "Where exports are saved.",
                        testTag = "settings_group_production"
                    )
                }
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_production_empty_card")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(chromeSpace(10,14)),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("No saved export folders yet", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Folders appear here after you pick a destination while exporting in Studio.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onOpenStudio,
                                modifier = Modifier.testTag("settings_production_open_studio")
                            ) {
                                Text("Studio")
                            }
                        }
                    }
                }
            }

            }
            if (show_storage) {
            item {
                SettingsGroupHeader(
                    title = "Storage & permissions",
                    explanation = "Notifications, file access, the overlay and battery, each with its status.",
                    testTag = "settings_group_storage"
                )
            }

            if (hasRow(SettingsRowId.PERM_NOTIFICATIONS)) {
                item {
                    SettingsPermissionCard(
                        title = "Notifications",
                        subtitle = if (hasNotificationPerm) "Granted — lock-screen media controls & dual-progress export notifications active"
                        else "Needed for Android 13+ background playback & export progress notifications",
                        isGranted = hasNotificationPerm,
                        icon = { Icon(Icons.Default.Notifications, contentDescription = null) },
                        onGrant = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                    )
                }
            }

            if (hasAllFilesScanCapability && hasRow(SettingsRowId.PERM_ALL_FILES)) {
                item {
                    SettingsPermissionCard(
                        title = "Find books anywhere on the device",
                        subtitle = if (hasAllFilesAccess)
                            "Granted — EPUBs anywhere on this device are found automatically"
                        else "Allow LexiVoice Pro to scan all folders for EPUBs automatically",
                        isGranted = hasAllFilesAccess,
                        icon = { Icon(Icons.Default.Security, contentDescription = null) },
                        onGrant = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }
                            }
                        }
                    )
                }
            }

            if (hasRow(SettingsRowId.PERM_AUDIO_MEDIA)) {
                item {
                    SettingsPermissionCard(
                        title = "Find audiobooks automatically",
                        subtitle = if (hasAudioMediaAccess) "Granted — .m4b and .mp3 audiobooks are found automatically"
                        else "Allow LexiVoice to find audiobooks on this device automatically",
                        isGranted = hasAudioMediaAccess,
                        icon = { Icon(Icons.Default.Security, contentDescription = null) },
                        onGrant = {
                            audioMediaPermLauncher.launch(
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    Manifest.permission.READ_MEDIA_AUDIO
                                } else {
                                    Manifest.permission.READ_EXTERNAL_STORAGE
                                }
                            )
                        }
                    )
                }
            }

            if (hasRow(SettingsRowId.PERM_OVERLAY)) {
                item {
                    SettingsPermissionCard(
                        title = "Floating TTS Overlay",
                        subtitle = if (hasOverlayPerm) "Granted — compact T2S reading bar can float above other apps"
                        else "Optional: allow compact reading bar to float over browsers & other apps",
                        isGranted = hasOverlayPerm,
                        icon = { Icon(Icons.Default.PictureInPictureAlt, contentDescription = null) },
                        onGrant = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        }
                    )
                }
            }

            if (hasRow(SettingsRowId.PERM_BATTERY)) {
                item {
                    SettingsPermissionCard(
                        title = "Keep running in the background",
                        subtitle = if (isIgnoringBatteryOptimizations) {
                            "Unrestricted — TTS playback and batch MP3 export stay alive in background"
                        } else {
                            "Recommended: allow unrestricted background use so screen-off TTS & exports don't pause"
                        },
                        isGranted = isIgnoringBatteryOptimizations,
                        actionLabel = "Allow",
                        icon = { Icon(Icons.Default.BatteryChargingFull, contentDescription = null) },
                        onGrant = {
                            @SuppressLint("BatteryLife")
                            val requestIntent = Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                            val launched = runCatching { context.startActivity(requestIntent) }.isSuccess
                            if (!launched) {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }
                            }
                        }
                    )
                }
            }

            if (com.example.BuildConfig.EPUBCHECK && hasRow(SettingsRowId.VALIDATOR)) {
                item {
                    SettingsValidatorRow(
                        installed = validatorInstalled,
                        onRemove = {
                            EpubCheckRunner.remove(context)
                            validatorInstalled = EpubCheckRunner.isAvailable(context)
                        }
                    )
                }
            }

            }
            if (show_backup) {
            item {
                SettingsGroupHeader(
                    title = "Backup & restore",
                    explanation = "Export your rules, bookmarks and progress, or import them back.",
                    testTag = "settings_group_backup"
                )
            }

            item {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(chromeSpace(10,14)),
                        verticalArrangement = Arrangement.spacedBy(chromeSpace(6,10))
                    ) {
                        Text(
                            text = "LexiVoice automatically mirrors ${BackupSyncRepository.AUTO_MIRROR_FILENAME} to your configured audio export folder whenever rules, bookmarks, or highlights change.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    exportBackupLauncher.launch(BackupSyncRepository.AUTO_MIRROR_FILENAME)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_export_backup_button")
                            ) {
                                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Export (.json)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Button(
                                onClick = {
                                    importBackupLauncher.launch(arrayOf("application/json", "*/*"))
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_import_backup_button")
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Import / Merge", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            }
            if (show_about) {
            item {
                SettingsGroupHeader(
                    title = "About & updates",
                    explanation = "Version, update checks and credits.",
                    testTag = "settings_group_about"
                )
            }

            if (hasRow(SettingsRowId.ABOUT)) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showAboutNotice = true }
                            .testTag("settings_about_row")
                    ) {
                        Column(
                            modifier = Modifier.padding(chromeSpace(10,14)),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(text = "About LexiVoice", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "Version " + com.example.BuildConfig.VERSION_NAME +
                                    ". Licence, copyright notice and privacy.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (com.example.BuildConfig.IN_APP_UPDATER && hasRow(SettingsRowId.CHECK_UPDATES)) {
            item {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(chromeSpace(10,14)),
                        verticalArrangement = Arrangement.spacedBy(chromeSpace(6,10))
                    ) {
                        Text(
                            text = "Installed version " + com.example.BuildConfig.VERSION_NAME +
                                ". Checks the project's GitHub releases page and installs a newer build over this one.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    updateBusy = true
                                    updateMessage = "Checking for updates\u2026"
                                    val result = com.example.data.update.UpdateChecker.fetchLatest(context)
                                    val info = result.getOrNull()
                                    if (info == null) {
                                        updateMessage = "Could not check: " +
                                            (result.exceptionOrNull()?.message ?: "unknown error")
                                        updateBusy = false
                                        return@launch
                                    }
                                    val installed = com.example.BuildConfig.VERSION_NAME
                                    if (!com.example.data.update.UpdateChecker.isUpdateAvailable(context, info)) {
                                        updateMessage = "You are on the newest build. Installed " + installed +
                                            ", latest release " + info.versionName + "."
                                        updateBusy = false
                                        return@launch
                                    }
                                    updateMessage = "Downloading ${info.versionName}\u2026"
                                    runCatching {
                                        com.example.data.update.UpdateChecker.download(context, info) { percent ->
                                            scope.launch {
                                                updateMessage = "Downloading ${info.versionName}\u2026 $percent%"
                                            }
                                        }
                                    }.onSuccess { apk ->
                                        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                                            context.packageManager.canRequestPackageInstalls()
                                        if (canInstall) {
                                            updateMessage = "Downloaded ${info.versionName}. Opening the installer\u2026"
                                            runCatching {
                                                com.example.data.update.UpdateChecker.install(context, apk)
                                            }.onFailure {
                                                updateMessage = "Could not open the installer: ${it.message}"
                                            }
                                        } else {
                                            updateMessage = "Allow LexiVoice to install unknown apps, then check again."
                                            runCatching {
                                                context.startActivity(
                                                    Intent(
                                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                        Uri.parse("package:${context.packageName}")
                                                    )
                                                )
                                            }
                                        }
                                    }.onFailure {
                                        updateMessage = "Download failed: ${it.message}"
                                    }
                                    updateBusy = false
                                }
                            },
                            enabled = !updateBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_check_updates_button")
                        ) {
                            Text(if (updateBusy) "Working\u2026" else "Check for updates")
                        }
                        if (updateMessage.isNotBlank()) {
                            Text(
                                text = updateMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            }
            }
        }
    }

    if (showTtsSheet) {
        TtsControlsModalSheet(
            ttsState = ttsState,
            onDismiss = { showTtsSheet = false }
        )
    }

    if (showAboutNotice) {
        AlertDialog(
            onDismissRequest = { showAboutNotice = false },
            title = { Text("About LexiVoice") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(chromeSpace(6,10))) {
                    Text(
                        text = "Version " + com.example.BuildConfig.VERSION_NAME,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "LexiVoice is free software, released under the GNU General Public " +
                            "License v3.0. You may use, study, share and modify it; a modified " +
                            "version you distribute has to stay under the same licence. The source " +
                            "is at github.com/ar994885/Lexi-Voice."
                    )
                    Text(
                        text = "Audio export is meant for personal, offline listening and for " +
                            "accessibility. The books you convert are your own copies: please " +
                            "respect the copyright of any book or text you convert, and do not " +
                            "share or publish the resulting audio without the rights holder's " +
                            "permission."
                    )
                    Text(
                        text = "Everything runs on this device. There is no account, no " +
                            "analytics and no cloud: your books, highlights, reading position " +
                            "and audio files stay where you put them."
                    )
                    Text(
                        text = "Reading aloud uses whichever text-to-speech engine is installed " +
                            "on your phone. If that engine downloads voices, it does so under its " +
                            "own terms, not LexiVoice's."
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showAboutNotice = false },
                    modifier = Modifier.testTag("settings_about_close")
                ) {
                    Text("Close")
                }
            }
        )
    }
}

/**
 * One playback skip setting: a label, the current value, and -/+ in five-second steps.
 * Clamped to the range PreferencesRepository already enforces, so the UI cannot ask for
 * a value the repository would silently change.
 */
@Composable
private fun SettingsStepperRow(
    title: String,
    seconds: Int,
    testTag: String,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = "${seconds}s",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(
            onClick = { onChange((seconds - 5).coerceIn(5, 300)) },
            enabled = seconds > 5,
            modifier = Modifier.testTag("${testTag}_minus")
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Less $title")
        }
        IconButton(
            onClick = { onChange((seconds + 5).coerceIn(5, 300)) },
            enabled = seconds < 300,
            modifier = Modifier.testTag("${testTag}_plus")
        ) {
            Icon(Icons.Default.Add, contentDescription = "More $title")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingOverlayControlsCard(
    settings: FloatingOverlaySettings,
    onMasterEnabledChange: (Boolean) -> Unit,
    onUpdateSettings: ((FloatingOverlaySettings) -> FloatingOverlaySettings) -> Unit
) {
    val resolved = remember(settings) { OverlayStyleHelper.resolveColors(settings) }
    val bgColor = Color(resolved.backgroundArgb)
    val borderColor = Color(resolved.borderArgb)
    val primaryTextColor = Color(resolved.primaryTextArgb)
    val secondaryIconColor = Color(resolved.secondaryIconArgb)

    var bgHexInput by remember(settings.backgroundColorArgb) {
        mutableStateOf(formatArgbHex(settings.backgroundColorArgb))
    }
    var borderHexInput by remember(settings.borderColorArgb) {
        mutableStateOf(formatArgbHex(settings.borderColorArgb))
    }

    val currentAlpha = remember(settings.backgroundColorArgb) {
        (AndroidColor.alpha(settings.backgroundColorArgb) / 255f).coerceIn(0.15f, 1f)
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_floating_overlay_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(chromeSpace(10,14)),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Show the floating player", style = MaterialTheme.typography.titleSmall)
                    // The label carries the scope (S18): this switch is about the surfaces
                    // that float — the bubble over other apps and the floating popup. The
                    // bar docked at the bottom of LexiVoice is part of the screen, not an
                    // overlay, so it is not what this turns off.
                    Text(
                        text = if (settings.masterEnabled) {
                            "On: the bubble over other apps and the floating popup. The docked player inside LexiVoice always shows."
                        } else {
                            "Off: no bubble over other apps and no floating popup. The docked player inside LexiVoice still shows."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = settings.masterEnabled,
                    onCheckedChange = onMasterEnabledChange,
                    modifier = Modifier.testTag("settings_overlay_master_switch")
                )
            }

            // Live preview of compact bar + minimized 48dp circular bubble
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val strokeMod = if (resolved.borderWidthDp > 0) {
                    Modifier.border(resolved.borderWidthDp.dp, borderColor, RoundedCornerShape(24.dp))
                } else {
                    Modifier
                }
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = bgColor,
                    modifier = Modifier
                        .weight(1f)
                        .then(strokeMod)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = primaryTextColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Preview • Floating Bar",
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text("—", color = secondaryIconColor, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        Text("✕", color = secondaryIconColor, fontWeight = FontWeight.Bold)
                    }
                }

                val bubbleBorderMod = if (resolved.borderWidthDp > 0) {
                    Modifier.border(resolved.borderWidthDp.dp, borderColor, CircleShape)
                } else {
                    Modifier
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(bgColor)
                        .then(bubbleBorderMod),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = "Minimized Bubble Preview",
                        tint = primaryTextColor,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            HorizontalDivider()

            Text("Appearance Mode", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.appearanceMode == FloatingAppearanceMode.DEFAULT_THEME,
                    onClick = {
                        onUpdateSettings { it.copy(appearanceMode = FloatingAppearanceMode.DEFAULT_THEME) }
                    },
                    label = { Text("Default Theme Look") },
                    modifier = Modifier.testTag("overlay_mode_default_chip")
                )
                FilterChip(
                    selected = settings.appearanceMode == FloatingAppearanceMode.CUSTOM,
                    onClick = {
                        onUpdateSettings { it.copy(appearanceMode = FloatingAppearanceMode.CUSTOM) }
                    },
                    label = { Text("Custom Colors") },
                    modifier = Modifier.testTag("overlay_mode_custom_chip")
                )
            }

            if (settings.appearanceMode == FloatingAppearanceMode.CUSTOM) {
                Text("Background Color", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OVERLAY_BG_SWATCHES.forEach { swatchArgb ->
                        val isSelected = (settings.backgroundColorArgb and 0x00FFFFFF) == (swatchArgb and 0x00FFFFFF)
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(swatchArgb))
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = CircleShape
                                )
                                .clickable {
                                    val alpha = AndroidColor.alpha(settings.backgroundColorArgb).coerceAtLeast(38)
                                    val combined = (alpha shl 24) or (swatchArgb and 0x00FFFFFF)
                                    onUpdateSettings {
                                        it.copy(
                                            appearanceMode = FloatingAppearanceMode.CUSTOM,
                                            backgroundColorArgb = combined
                                        )
                                    }
                                }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = bgHexInput,
                        onValueChange = { bgHexInput = it },
                        label = { Text("Background Hex (#AARRGGBB)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            parseHexColorOrNull(bgHexInput)?.let { parsed ->
                                onUpdateSettings {
                                    it.copy(
                                        appearanceMode = FloatingAppearanceMode.CUSTOM,
                                        backgroundColorArgb = parsed
                                    )
                                }
                            }
                        }
                    ) {
                        Text("Apply")
                    }
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Background Opacity", style = MaterialTheme.typography.labelMedium)
                        Text("${(currentAlpha * 100f).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                    }
                    Slider(
                        value = currentAlpha,
                        onValueChange = { newAlpha ->
                            val alphaInt = (newAlpha.coerceIn(0.15f, 1f) * 255f).roundToInt() and 0xFF
                            val updatedArgb = (alphaInt shl 24) or (settings.backgroundColorArgb and 0x00FFFFFF)
                            onUpdateSettings {
                                it.copy(
                                    appearanceMode = FloatingAppearanceMode.CUSTOM,
                                    backgroundColorArgb = updatedArgb
                                )
                            }
                        },
                        valueRange = 0.15f..1.0f
                    )
                }

                HorizontalDivider()

                Text("Border Color", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OVERLAY_BORDER_SWATCHES.forEach { swatchArgb ->
                        val isSelected = settings.borderColorArgb == swatchArgb
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(swatchArgb))
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = CircleShape
                                )
                                .clickable {
                                    onUpdateSettings {
                                        it.copy(
                                            appearanceMode = FloatingAppearanceMode.CUSTOM,
                                            borderColorArgb = swatchArgb
                                        )
                                    }
                                }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = borderHexInput,
                        onValueChange = { borderHexInput = it },
                        label = { Text("Border Hex (#AARRGGBB)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            parseHexColorOrNull(borderHexInput)?.let { parsed ->
                                onUpdateSettings {
                                    it.copy(
                                        appearanceMode = FloatingAppearanceMode.CUSTOM,
                                        borderColorArgb = parsed
                                    )
                                }
                            }
                        }
                    ) {
                        Text("Apply")
                    }
                }

                Text("Border Width", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("None (0dp)" to 0, "Thin (1dp)" to 1, "Medium (2dp)" to 2).forEach { (label, dpVal) ->
                        FilterChip(
                            selected = settings.borderWidthDp == dpVal,
                            onClick = {
                                onUpdateSettings {
                                    it.copy(
                                        appearanceMode = FloatingAppearanceMode.CUSTOM,
                                        borderWidthDp = dpVal
                                    )
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }
    }
}

private fun formatArgbHex(argb: Int): String = String.format("#%08X", argb)

private fun parseHexColorOrNull(raw: String): Int? {
    val clean = raw.trim().removePrefix("#")
    return when (clean.length) {
        6 -> clean.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
        8 -> clean.toLongOrNull(16)?.toInt()
        else -> null
    }
}

/**
 * The downloaded EPUBCheck validator (8.17 group 7).
 *
 * Remove frees the space and re-enables the download in the export wizard's check step.
 * The installed version is not shown: the version constant is private inside
 * EpubCheckRunner.kt, a section 11.1 file, and a getter there would need an exception.
 */
@Composable
private fun SettingsValidatorRow(
    installed: Boolean,
    onRemove: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_epubcheck_row")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(chromeSpace(10,14)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = null,
                tint = if (installed) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "Downloaded validator", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (installed) {
                        "Installed. Used only when you pick the official EPUBCheck."
                    } else {
                        "Not downloaded. ${EpubCheckRunner.downloadSizeLabel()} if you pick the official EPUBCheck."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            if (installed) {
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier.testTag("settings_epubcheck_remove_button")
                ) {
                    Text("Remove")
                }
            } else {
                Text(
                    text = "Not installed",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingsPermissionCard(
    title: String,
    subtitle: String,
    isGranted: Boolean,
    icon: @Composable () -> Unit,
    actionLabel: String = "Grant",
    onGrant: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(chromeSpace(10,14)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon()
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            if (isGranted) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = "Granted",
                    tint = MaterialTheme.colorScheme.secondary
                )
            } else {
                Button(onClick = onGrant) {
                    Text(actionLabel)
                }
            }
        }
    }
}

