package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.R
import com.example.backup.AutoBackupWorker
import com.example.data.prefs.AutoBackupFrequency
import com.example.data.prefs.AutoBackupState
import com.example.data.prefs.OnboardingStep
import com.example.data.prefs.buildOnboardingSteps
import com.example.data.repo.ExclusionExistingRowsAction
import com.example.ui.AudiobooksViewModel
import com.example.ui.components.rememberReducedMotion
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    audiobooksViewModel: AudiobooksViewModel,
    initialStep: OnboardingStep,
    onCompleted: (autoBackupEnabled: Boolean) -> Unit,
    reviewMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val prefsRepo = app.preferencesRepository
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val reducedMotion = rememberReducedMotion()

    val hasAllFilesScanCapability = remember(context) {
        context.resources.getBoolean(R.bool.feature_all_files_scan)
    }
    val steps = remember(hasAllFilesScanCapability) {
        buildOnboardingSteps(
            hasAllFilesScanCapability = hasAllFilesScanCapability,
            apiLevel = Build.VERSION.SDK_INT
        )
    }

    var currentIndex by remember(steps, initialStep) {
        mutableIntStateOf(steps.indexOf(initialStep).coerceAtLeast(0))
    }
    var resumeTick by remember { mutableIntStateOf(0) }
    var actionFeedback by remember { mutableStateOf("") }
    var finishing by remember { mutableStateOf(false) }

    val autoBackupState by prefsRepo.autoBackupState.collectAsStateWithLifecycle(initialValue = AutoBackupState())
    val excludedFolders by audiobooksViewModel.excludedAudioFolders.collectAsStateWithLifecycle()

    val currentStep = steps.getOrElse(currentIndex) { OnboardingStep.WELCOME }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Re-read real OS permission state whenever returning from system dialogs or settings.
    val hasNotifications = remember(resumeTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
    }
    val hasAllFiles = remember(resumeTick, hasAllFilesScanCapability) {
        hasAllFilesScanCapability && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
    }
    val hasAudioMedia = remember(resumeTick) {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }
    val hasOverlay = remember(resumeTick) {
        Settings.canDrawOverlays(context)
    }
    val isBatteryExempt = remember(resumeTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        resumeTick++
        actionFeedback = if (granted) "Notifications enabled." else "Notifications skipped. You can turn them on anytime in Settings."
    }

    val audioMediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        resumeTick++
        actionFeedback = if (granted) "Audio access enabled." else "Audio access skipped. You can still pick folders manually."
    }

    val excludeFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            audiobooksViewModel.excludeAudioFolderUri(
                treeUri = uri,
                existingRowsAction = ExclusionExistingRowsAction.KEEP_VISIBLE
            ) { res ->
                actionFeedback = if (!res.alreadyExcluded && res.scope != null) {
                    "Folder excluded from audiobook scanning."
                } else {
                    "That folder is already excluded."
                }
            }
        }
    }

    val backupFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val took = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, flags)
                true
            }.getOrDefault(false)
            val doc = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
            val writable = doc != null && doc.exists() && doc.canWrite()
            if (took && writable) {
                val label = doc?.name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty().ifBlank { "Selected folder" }
                scope.launch {
                    val chosenFreq = if (autoBackupState.frequency == AutoBackupFrequency.OFF) {
                        AutoBackupFrequency.EVERY_DAY
                    } else autoBackupState.frequency
                    val updated = prefsRepo.updateAutoBackupState {
                        it.copy(
                            enabled = true,
                            treeUri = uri.toString(),
                            folderDisplayName = label,
                            frequency = chosenFreq,
                            lastError = "",
                            lastErrorIsPermissionRevoked = false
                        )
                    }
                    AutoBackupWorker.reconcileSchedule(context, updated)
                    actionFeedback = "Automatic backups will save to \"$label\" (${chosenFreq.label})."
                }
            } else {
                actionFeedback = "That folder isn't writable. Please pick another folder or skip for now."
            }
        }
    }

    fun goToStep(index: Int) {
        val clamped = index.coerceIn(0, steps.lastIndex)
        currentIndex = clamped
        actionFeedback = ""
        if (!reviewMode) {
            scope.launch {
                prefsRepo.saveOnboardingProgress(steps[clamped])
            }
        }
    }

    fun finishOnboarding() {
        if (finishing) return
        finishing = true
        if (reviewMode) {
            onCompleted(autoBackupState.isScheduled)
            return
        }
        scope.launch {
            prefsRepo.completeOnboarding()
            onCompleted(autoBackupState.isScheduled)
        }
    }

    BackHandler(enabled = currentIndex > 0 || reviewMode) {
        if (currentIndex > 0) {
            goToStep(currentIndex - 1)
        } else if (reviewMode) {
            finishOnboarding()
        }
    }

    val progressFraction = (currentIndex + 1).toFloat() / steps.size.coerceAtLeast(1)

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("onboarding_screen"),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                            MaterialTheme.colorScheme.background,
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 560.dp)
                    .align(Alignment.Center)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                // Top progress & back/skip controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if ((currentIndex > 0 || reviewMode) && currentStep != OnboardingStep.DONE) {
                        IconButton(
                            onClick = {
                                if (currentIndex > 0) goToStep(currentIndex - 1) else finishOnboarding()
                            },
                            modifier = Modifier.testTag("onboarding_back_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back"
                            )
                        }
                    } else {
                        Spacer(Modifier.size(48.dp))
                    }
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                            .height(6.dp)
                            .clip(CircleShape)
                    )
                    if (currentStep != OnboardingStep.DONE) {
                        TextButton(
                            onClick = { finishOnboarding() },
                            modifier = Modifier.testTag("onboarding_skip_setup_button")
                        ) {
                            Text(if (reviewMode) "Close" else "Skip setup")
                        }
                    } else {
                        Spacer(Modifier.size(48.dp))
                    }
                }

                // Step body
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = currentStep,
                        transitionSpec = {
                            if (reducedMotion) {
                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                            } else {
                                fadeIn(tween(220)) togetherWith fadeOut(tween(140))
                            }
                        },
                        label = "onboarding_step"
                    ) { step ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            when (step) {
                                OnboardingStep.WELCOME -> {
                                    OpenBookWaveformMark(
                                        reducedMotion = reducedMotion,
                                        primary = MaterialTheme.colorScheme.primary,
                                        secondary = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(164.dp)
                                    )
                                    Text(
                                        text = "Welcome to LexiVoice",
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Read, listen and make audiobooks from your own books.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }

                                OnboardingStep.NOTIFICATIONS -> {
                                    StepIconBadge(Icons.Default.Notifications, granted = hasNotifications)
                                    Text(
                                        text = "Notifications",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Keep playback and export progress visible.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    StatusPill(
                                        granted = hasNotifications,
                                        grantedLabel = "Allowed",
                                        pendingLabel = "Optional"
                                    )
                                    if (!hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        Button(
                                            onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("onboarding_allow_notifications")
                                        ) {
                                            Text("Allow notifications")
                                        }
                                    }
                                }

                                OnboardingStep.ALL_FILES -> {
                                    StepIconBadge(Icons.Default.Security, granted = hasAllFiles)
                                    Text(
                                        text = "All files access (Pro)",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Find books and audio across your device.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Optional and only available in LexiVoice Pro. Without it, you can still add books and folders manually anytime.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    StatusPill(
                                        granted = hasAllFiles,
                                        grantedLabel = "Allowed",
                                        pendingLabel = "Optional · Pro"
                                    )
                                    if (!hasAllFiles) {
                                        Button(
                                            onClick = { openAllFilesAccessSettings(context) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("onboarding_allow_all_files")
                                        ) {
                                            Text("Open All files access")
                                        }
                                    }
                                }

                                OnboardingStep.AUDIO_MEDIA -> {
                                    StepIconBadge(Icons.Default.GraphicEq, granted = hasAudioMedia)
                                    Text(
                                        text = "Audio access",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Find audiobooks on your device.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    StatusPill(
                                        granted = hasAudioMedia,
                                        grantedLabel = "Allowed",
                                        pendingLabel = "Optional"
                                    )
                                    if (!hasAudioMedia) {
                                        Button(
                                            onClick = {
                                                val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                    Manifest.permission.READ_MEDIA_AUDIO
                                                } else {
                                                    Manifest.permission.READ_EXTERNAL_STORAGE
                                                }
                                                audioMediaLauncher.launch(perm)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("onboarding_allow_audio")
                                        ) {
                                            Text("Allow audio access")
                                        }
                                    }
                                }

                                OnboardingStep.FOLDER_EXCLUSIONS -> {
                                    StepIconBadge(Icons.Default.FolderOff, granted = excludedFolders.isNotEmpty())
                                    Text(
                                        text = "Exclude audio folders",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Skip music, study audio or other folders you do not want in Listen. Excluding a folder never deletes files.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "You can change this anytime in Listen → ⋮ → Audio folders.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    OutlinedButton(
                                        onClick = { excludeFolderLauncher.launch(null) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("onboarding_add_exclusion_button")
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Choose folder to exclude")
                                    }
                                    if (excludedFolders.isNotEmpty()) {
                                        Card(
                                            modifier = Modifier.fillMaxWidth(),
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                excludedFolders.forEach { folder ->
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            text = folder.displayName,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            modifier = Modifier.weight(1f)
                                                        )
                                                        IconButton(
                                                            onClick = {
                                                                audiobooksViewModel.removeAudioExclusion(folder.rawUriOrPath)
                                                            }
                                                        ) {
                                                            Icon(
                                                                Icons.Default.Close,
                                                                contentDescription = "Remove excluded folder ${folder.displayName}",
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                OnboardingStep.FLOATING_PLAYER -> {
                                    StepIconBadge(Icons.Default.PictureInPictureAlt, granted = hasOverlay)
                                    Text(
                                        text = "Floating player",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Control reading and playback over other apps.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "You can change this later in Settings → Appearance → Show the floating player.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    StatusPill(
                                        granted = hasOverlay,
                                        grantedLabel = "Allowed",
                                        pendingLabel = "Optional"
                                    )
                                    if (!hasOverlay) {
                                        Button(
                                            onClick = { openOverlaySettings(context) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("onboarding_allow_overlay")
                                        ) {
                                            Text("Open overlay settings")
                                        }
                                    }
                                }

                                OnboardingStep.BATTERY -> {
                                    StepIconBadge(Icons.Default.BatteryChargingFull, granted = isBatteryExempt)
                                    Text(
                                        text = "Battery restrictions",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Allow longer playback and exports when the screen is off.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Some phone makers apply extra background limits even with this allowed.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    StatusPill(
                                        granted = isBatteryExempt,
                                        grantedLabel = "Unrestricted",
                                        pendingLabel = "Optional"
                                    )
                                    if (!isBatteryExempt) {
                                        Button(
                                            onClick = { openBatteryOptimizationSettings(context) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("onboarding_allow_battery")
                                        ) {
                                            Text("Allow background playback")
                                        }
                                    }
                                }

                                OnboardingStep.AUTO_BACKUP -> {
                                    StepIconBadge(Icons.Default.Save, granted = autoBackupState.isScheduled)
                                    Text(
                                        text = "Automatic backup",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Keep your settings and reading progress safe.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "Uses Android's folder picker on all editions. Only the newest verified automatic backup is kept. The JSON holds private app data, not EPUBs or audio files.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    OutlinedButton(
                                        onClick = { backupFolderLauncher.launch(null) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("onboarding_choose_backup_folder")
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            if (autoBackupState.folderDisplayName.isNotBlank()) {
                                                "Folder: ${autoBackupState.folderDisplayName}"
                                            } else {
                                                "Choose backup folder"
                                            }
                                        )
                                    }
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        AutoBackupFrequency.entries.forEach { freq ->
                                            val selected = (if (!autoBackupState.enabled && autoBackupState.treeUri.isBlank()) {
                                                freq == AutoBackupFrequency.OFF
                                            } else {
                                                autoBackupState.frequency == freq && (freq == AutoBackupFrequency.OFF || autoBackupState.enabled)
                                            })
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    scope.launch {
                                                        val updated = prefsRepo.updateAutoBackupState { cur ->
                                                            if (freq == AutoBackupFrequency.OFF) {
                                                                cur.copy(enabled = false, frequency = AutoBackupFrequency.OFF)
                                                            } else {
                                                                cur.copy(
                                                                    enabled = cur.treeUri.isNotBlank(),
                                                                    frequency = freq
                                                                )
                                                            }
                                                        }
                                                        AutoBackupWorker.reconcileSchedule(context, updated)
                                                        if (freq != AutoBackupFrequency.OFF && updated.treeUri.isBlank()) {
                                                            actionFeedback = "Pick a backup folder above to enable ${freq.label.lowercase()} backups."
                                                        }
                                                    }
                                                },
                                                label = { Text(freq.label) },
                                                modifier = Modifier.testTag("onboarding_backup_freq_${freq.name.lowercase()}")
                                            )
                                        }
                                    }
                                }

                                OnboardingStep.DONE -> {
                                    StepIconBadge(Icons.Default.CloudDone, granted = true)
                                    Text(
                                        text = "You're ready to read",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = "You can adjust any permission, excluded folder, or backup option later in Settings and Listen.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }

                            if (actionFeedback.isNotBlank()) {
                                Text(
                                    text = actionFeedback,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                    }
                }

                // Bottom CTA bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (currentStep == OnboardingStep.DONE) {
                        Button(
                            onClick = { finishOnboarding() },
                            enabled = !finishing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("onboarding_enter_library_button")
                        ) {
                            Text(if (reviewMode) "Done" else "Enter Library")
                        }
                    } else {
                        Button(
                            onClick = { goToStep(currentIndex + 1) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("onboarding_next_button")
                        ) {
                            Text(if (currentStep == OnboardingStep.WELCOME) "Next" else "Continue")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepIconBadge(icon: ImageVector, granted: Boolean) {
    val bg = if (granted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(34.dp))
    }
}

@Composable
private fun StatusPill(granted: Boolean, grantedLabel: String, pendingLabel: String) {
    Surface(
        shape = CircleShape,
        color = if (granted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (granted) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = if (granted) grantedLabel else pendingLabel,
                style = MaterialTheme.typography.labelMedium,
                color = if (granted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Original LexiVoice welcome mark: particles gently assemble into an open book and
 * disperse smoothly into an audio waveform. Uses a static balanced mark when reduced
 * motion is enabled.
 */
@Composable
private fun OpenBookWaveformMark(
    reducedMotion: Boolean,
    primary: Color,
    secondary: Color,
    modifier: Modifier = Modifier
) {
    val progress = remember { Animatable(if (reducedMotion) 1f else 0f) }

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 1500, easing = FastOutSlowInEasing)
            )
        }
    }

    val particles = remember {
        List(20) { i ->
            val angle = (i / 20.0) * 2.0 * PI
            val startX = cos(angle).toFloat() * 0.86f
            val startY = sin(angle).toFloat() * 0.72f
            val targetX = -0.78f + (i / 19f) * 1.56f
            val waveHeight = listOf(0.16f, 0.34f, 0.22f, 0.48f, 0.28f)[i % 5]
            val targetY = if (i % 2 == 0) -waveHeight else waveHeight
            QuadParticle(startX, startY, targetX, targetY)
        }
    }

    Canvas(modifier = modifier) {
        val t = progress.value
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) * 0.42f

        // Soft ambient halo
        drawCircle(
            color = primary.copy(alpha = 0.10f),
            radius = r * 1.05f,
            center = Offset(cx, cy)
        )

        // Open book pages (strong in middle/end of settle)
        val bookAlpha = (0.35f + t * 0.65f).coerceIn(0f, 1f)
        val pageStroke = Stroke(width = 5.dp.toPx() * 0.55f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val leftPage = Path().apply {
            moveTo(cx, cy + r * 0.32f)
            cubicTo(cx - r * 0.26f, cy + r * 0.18f, cx - r * 0.56f, cy + r * 0.22f, cx - r * 0.74f, cy + r * 0.30f)
            lineTo(cx - r * 0.74f, cy - r * 0.24f)
            cubicTo(cx - r * 0.50f, cy - r * 0.34f, cx - r * 0.24f, cy - r * 0.30f, cx, cy - r * 0.14f)
        }
        val rightPage = Path().apply {
            moveTo(cx, cy + r * 0.32f)
            cubicTo(cx + r * 0.26f, cy + r * 0.18f, cx + r * 0.56f, cy + r * 0.22f, cx + r * 0.74f, cy + r * 0.30f)
            lineTo(cx + r * 0.74f, cy - r * 0.24f)
            cubicTo(cx + r * 0.50f, cy - r * 0.34f, cx + r * 0.24f, cy - r * 0.30f, cx, cy - r * 0.14f)
        }
        drawPath(leftPage, color = primary.copy(alpha = bookAlpha), style = pageStroke)
        drawPath(rightPage, color = primary.copy(alpha = bookAlpha), style = pageStroke)
        drawLine(
            color = primary.copy(alpha = bookAlpha),
            start = Offset(cx, cy - r * 0.14f),
            end = Offset(cx, cy + r * 0.32f),
            strokeWidth = 2.5.dp.toPx(),
            cap = StrokeCap.Round
        )

        // Particles assembling & dispersing into a subtle waveform crest
        particles.forEachIndexed { idx, p ->
            val px = cx + lerp(p.sx, p.tx, t) * r
            val py = cy + lerp(p.sy, p.ty * 0.42f - 0.56f, t) * r
            val dotColor = if (idx % 3 == 0) secondary else primary
            drawCircle(
                color = dotColor.copy(alpha = 0.28f + 0.55f * t),
                radius = (2.4f + (idx % 2) * 0.9f).dp.toPx(),
                center = Offset(px, py)
            )
        }
    }
}

private data class QuadParticle(val sx: Float, val sy: Float, val tx: Float, val ty: Float)

private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun openAllFilesAccessSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val pkgIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        runCatching { context.startActivity(pkgIntent) }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }
    }
}

private fun openOverlaySettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    )
    runCatching { context.startActivity(intent) }
}

private fun openBatteryOptimizationSettings(context: Context) {
    val req = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}")
    )
    runCatching { context.startActivity(req) }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
