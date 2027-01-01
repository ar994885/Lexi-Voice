package com.example.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.data.db.PronunciationRuleEntity
import com.example.epub.EpubParser
import com.example.epub.allHrefs
import com.example.tts.TtsStateHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates targeted failed-chapter & remaining-chapter retries from any UI surface:
 * validates source readability, destination SAF write grants, and chapter/voice/rules drift,
 * prompts for folder reselection or drift confirmation when needed, and launches export cleanly.
 */
class ExportRetryUiCoordinator(
    private val evaluateAndLaunch: (ExportRunLedger, RetryTargetMode) -> Unit
) {
    fun requestRetry(ledger: ExportRunLedger, mode: RetryTargetMode) {
        evaluateAndLaunch(ledger, mode)
    }
}

@Composable
fun rememberExportRetryCoordinator(
    onLaunchConfig: (ExportBatchConfig) -> ExportReservationResult,
    onRetryError: (String) -> Unit
): ExportRetryUiCoordinator {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val scope = rememberCoroutineScope()
    val runStore = remember(app) { ExportRunStore.getInstance(app) }

    var isEvaluating by remember { mutableStateOf(false) }
    var pendingDrift by remember { mutableStateOf<RetryPlanEvaluation.NeedsDriftConfirmation?>(null) }
    var pendingFolderReselect by remember { mutableStateOf<Pair<ExportRunLedger, RetryTargetMode>?>(null) }
    var blockedReason by remember { mutableStateOf<String?>(null) }

    fun submitEvaluatedConfig(config: ExportBatchConfig) {
        when (val res = onLaunchConfig(config)) {
            is ExportReservationResult.Accepted -> Unit
            is ExportReservationResult.RejectedBusy -> {
                val active = res.activeTitle?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                onRetryError("Another export is already running$active. Wait for it to finish or cancel it first.")
            }
            is ExportReservationResult.RejectedInvalid -> {
                onRetryError(res.reason.ifBlank { "Could not start retry export." })
            }
        }
    }

    fun evaluateAndRun(
        ledger: ExportRunLedger,
        mode: RetryTargetMode,
        overrideFolderTreeUri: String? = null,
        overrideFolderName: String? = null
    ) {
        if (isEvaluating) return
        isEvaluating = true
        scope.launch {
            try {
                val evaluation = withContext(Dispatchers.IO) {
                    val history = runStore.ledgers.value
                    val fresh = history.firstOrNull { it.runId == ledger.runId }
                    if (fresh == null || fresh.isActive ||
                        ExportRetryPlanner.availableActions(fresh, history).none { it.mode == mode }) {
                        return@withContext RetryPlanEvaluation.Blocked(
                            "This retry is no longer actionable. Open Recent exports to see the updated result."
                        )
                    }
                    val tts = TtsStateHolder.state.value
                    val liveVoice = ExportVoiceParams(
                        enginePackage = tts.selectedEnginePackage,
                        voiceName = tts.selectedVoiceName,
                        localeTag = tts.selectedLocaleTag,
                        speechRate = tts.speechRate,
                        pitch = tts.pitch,
                        multiVoiceEnabled = tts.multiVoiceEnabled
                    )
                    val matchedBookId = if (ledger.bookFileKey.isNotBlank()) {
                        app.libraryRepository.getBookByFileKey(ledger.bookFileKey)?.id
                    } else null
                    val rules: List<PronunciationRuleEntity> =
                        app.pronunciationRepository.getEnabledRulesForPlayback(matchedBookId)

                    val effectiveLedger = if (!overrideFolderTreeUri.isNullOrBlank()) {
                        fresh.copy(
                            outputTreeUri = overrideFolderTreeUri,
                            outputFolderName = overrideFolderName ?: fresh.outputFolderName
                        )
                    } else {
                        fresh
                    }

                    val currentChapters: List<ExportChapterRequest>? =
                        if (effectiveLedger.bookFileKey.isNotBlank() && mode != RetryTargetMode.FULL_RESTART) {
                            runCatching {
                                val parsed = EpubParser.parseBookStructure(
                                    context = app,
                                    fileKey = effectiveLedger.bookFileKey,
                                    isDirectPath = effectiveLedger.isDirectPath,
                                    fallbackTitle = effectiveLedger.sourceTitle
                                )
                                parsed.chapters.map { ch ->
                                    ExportChapterRequest(
                                        index = ch.index,
                                        originalTitle = ch.title,
                                        exportTitle = ch.title,
                                        href = ch.href,
                                        hrefs = ch.allHrefs,
                                        wordCount = ch.wordCount,
                                        estimatedMinutes = ch.estimatedMinutes
                                    )
                                }
                            }.getOrNull()
                        } else {
                            null
                        }

                    ExportRetryPlanner.evaluateRetry(
                        ledger = effectiveLedger,
                        mode = mode,
                        currentVoice = liveVoice,
                        currentRules = rules,
                        currentSourceChapters = currentChapters,
                        isDestinationWritable = { uri -> ExportRetryPlanner.isTreeUriWritable(app, uri) },
                        isSourceReadable = { ExportRetryPlanner.isBookSourceReadable(app, effectiveLedger) }
                    )
                }

                when (evaluation) {
                    is RetryPlanEvaluation.Ready -> submitEvaluatedConfig(evaluation.config)
                    is RetryPlanEvaluation.NeedsDriftConfirmation -> pendingDrift = evaluation
                    is RetryPlanEvaluation.NeedsDestinationReselect -> {
                        pendingFolderReselect = ledger to mode
                    }
                    is RetryPlanEvaluation.Blocked -> blockedReason = evaluation.reason
                }
            } finally {
                isEvaluating = false
            }
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val pending = pendingFolderReselect
        pendingFolderReselect = null
        if (uri != null && pending != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val displayName = DocumentFile.fromTreeUri(context, uri)?.name
                ?: uri.lastPathSegment
                ?: "Export Folder"
            scope.launch {
                app.preferencesRepository.addSavedExportFolder(uri.toString(), displayName)
            }
            evaluateAndRun(
                ledger = pending.first,
                mode = pending.second,
                overrideFolderTreeUri = uri.toString(),
                overrideFolderName = displayName
            )
        }
    }

    pendingFolderReselect?.let { (ledger, _) ->
        AlertDialog(
            onDismissRequest = { pendingFolderReselect = null },
            title = { Text("Re-select export folder") },
            text = {
                Text(
                    "Folder permission for \"${ledger.outputFolderName}\" was lost or revoked. " +
                        "Pick the export folder again to continue writing verified chapters."
                )
            },
            confirmButton = {
                Button(
                    onClick = { folderPickerLauncher.launch(null) },
                    modifier = Modifier.testTag("retry_reselect_folder_confirm")
                ) {
                    Text("Choose folder")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingFolderReselect = null },
                    modifier = Modifier.testTag("retry_reselect_folder_cancel")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingDrift?.let { drift ->
        AlertDialog(
            onDismissRequest = { pendingDrift = null },
            title = { Text("Settings or book changed") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Changes were detected since the original export run:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    drift.warnings.forEach { warning ->
                        Text(
                            text = "• $warning",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "Choose whether the retried chapters should keep the original voice/settings for consistency or use your current settings.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDrift = null
                        submitEvaluatedConfig(drift.useOriginalSettingsConfig)
                    },
                    modifier = Modifier.testTag("retry_drift_use_original")
                ) {
                    Text("Keep original")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = { pendingDrift = null },
                        modifier = Modifier.testTag("retry_drift_cancel")
                    ) {
                        Text("Cancel")
                    }
                    OutlinedButton(
                        onClick = {
                            pendingDrift = null
                            submitEvaluatedConfig(drift.useCurrentSettingsConfig)
                        },
                        modifier = Modifier.testTag("retry_drift_use_current")
                    ) {
                        Text("Use current")
                    }
                }
            }
        )
    }

    blockedReason?.let { reason ->
        AlertDialog(
            onDismissRequest = { blockedReason = null },
            title = { Text("Cannot retry export") },
            text = { Text(reason) },
            confirmButton = {
                TextButton(
                    onClick = { blockedReason = null },
                    modifier = Modifier.testTag("retry_blocked_ok")
                ) {
                    Text("OK")
                }
            }
        )
    }

    return remember {
        ExportRetryUiCoordinator { ledger, mode ->
            evaluateAndRun(ledger, mode)
        }
    }
}

/**
 * Reusable panel displaying exact chapter accounting ([ExportRunLedger]), expandable
 * bounded chapter failure/skipped/remaining details, and targeted retry buttons (E5/E6).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportLedgerDetailsPanel(
    ledger: ExportRunLedger,
    isBusy: Boolean,
    onRetryMode: (RetryTargetMode) -> Unit,
    modifier: Modifier = Modifier,
    showHeadline: Boolean = true,
    compactActions: Boolean = false
) {
    var expandFailed by remember(ledger.runId) { mutableStateOf(false) }
    var expandSkipped by remember(ledger.runId) { mutableStateOf(false) }
    var expandRemaining by remember(ledger.runId) { mutableStateOf(false) }

    val failed = ledger.failedChapters
    val skipped = ledger.skippedChapters
    val remaining = ledger.remainingChapters
    val appContext = LocalContext.current.applicationContext
    val persisted by remember(appContext) { ExportRunStore.getInstance(appContext).ledgers }
        .collectAsStateWithLifecycle()
    val currentLedger = persisted.firstOrNull { it.runId == ledger.runId }
    val superseded = currentLedger == null || ExportRetryPlanner.isSuperseded(currentLedger, persisted)
    val actions = remember(currentLedger, persisted) {
        currentLedger?.takeUnless { it.isActive }?.let { ExportRetryPlanner.availableActions(it, persisted) }.orEmpty()
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (showHeadline) {
            Text(
                text = ledger.headline,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("ledger_headline")
            )
            if (ledger.subheadline.isNotBlank()) {
                Text(
                    text = ledger.subheadline,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed.isNotEmpty()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("ledger_subheadline")
                )
            }
        }

        if (ledger.priorSucceededCount > 0) {
            Text(
                text = "${ledger.priorSucceededCount} chapter(s) carried over as already verified from previous run",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.testTag("ledger_prior_verified_note")
            )
        }

        // Expandable chapter accounting toggles (each enforces >= 48.dp touch height)
        if (failed.isNotEmpty() || skipped.isNotEmpty() || remaining.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (failed.isNotEmpty()) {
                    TextButton(
                        onClick = { expandFailed = !expandFailed },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("ledger_toggle_failed")
                    ) {
                        Text(
                            text = if (expandFailed) "Hide failed (${failed.size})" else "Failed chapters (${failed.size})",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (remaining.isNotEmpty()) {
                    TextButton(
                        onClick = { expandRemaining = !expandRemaining },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("ledger_toggle_remaining")
                    ) {
                        Text(
                            if (expandRemaining) "Hide remaining (${remaining.size})" else "Remaining (${remaining.size})"
                        )
                    }
                }
                if (skipped.isNotEmpty()) {
                    TextButton(
                        onClick = { expandSkipped = !expandSkipped },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("ledger_toggle_skipped")
                    ) {
                        Text(
                            if (expandSkipped) "Hide skipped (${skipped.size})" else "Skipped (${skipped.size})"
                        )
                    }
                }
            }
        }

        if (expandFailed && failed.isNotEmpty()) {
            LedgerChapterDetailList(
                items = failed,
                emptyLabel = "",
                isErrorList = true,
                modifier = Modifier.testTag("ledger_failed_list")
            )
        }

        if (expandRemaining && remaining.isNotEmpty()) {
            LedgerChapterDetailList(
                items = remaining,
                emptyLabel = "",
                isErrorList = false,
                modifier = Modifier.testTag("ledger_remaining_list")
            )
        }

        if (expandSkipped && skipped.isNotEmpty()) {
            LedgerChapterDetailList(
                items = skipped,
                emptyLabel = "",
                isErrorList = false,
                modifier = Modifier.testTag("ledger_skipped_list")
            )
        }

        if (superseded && ledger.hasAnyFailedOrRemaining) {
            Text(
                text = "Historical attempt. Use the latest export result for retries.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!ledger.isActive && actions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                actions.forEach { action ->
                    val tag = "ledger_retry_${action.mode.name.lowercase()}"
                    if (action.isPrimary && !compactActions) {
                        Button(
                            onClick = { onRetryMode(action.mode) },
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tag)
                        ) {
                            Text(action.label)
                        }
                    } else if (action.isPrimary) {
                        OutlinedButton(
                            onClick = { onRetryMode(action.mode) },
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tag)
                        ) {
                            Text(action.label)
                        }
                    } else {
                        TextButton(
                            onClick = { onRetryMode(action.mode) },
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tag)
                        ) {
                            Text(action.label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerChapterDetailList(
    items: List<ChapterExportResult>,
    emptyLabel: String,
    isErrorList: Boolean,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) {
        if (emptyLabel.isNotBlank()) {
            Text(emptyLabel, style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    Surface(
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.small,
        modifier = modifier.fillMaxWidth()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(items, key = { "${it.status.name}_${it.chapterIndex}" }) { ch ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "#${ch.chapterNumber1Based} · ${ch.exportTitle}",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (ch.attemptsOnChapter > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "${ch.attemptsOnChapter} attempt(s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    val detailLine = when (ch.status) {
                        ChapterExportStatus.FAILED -> buildString {
                            val stageCode = listOfNotNull(
                                ch.failureStage?.label,
                                ch.failureCode?.name
                            ).joinToString(" · ")
                            if (stageCode.isNotBlank()) append("[$stageCode] ")
                            append(
                                ch.failureReason?.takeIf { it.isNotBlank() }
                                    ?: ExportFailureMessages.humanReadableReason(ch.failureStage, ch.failureCode)
                            )
                            if (ch.failedChunkIndex != null && ch.totalRequiredChunks > 0) {
                                append(" (chunk ${ch.failedChunkIndex + 1}/${ch.totalRequiredChunks}")
                                if (ch.retriedChunks > 0) append(", retried ${ch.retriedChunks}x")
                                append(")")
                            }
                        }
                        ChapterExportStatus.SKIPPED_NO_SPEAKABLE_TEXT ->
                            ch.failureReason?.takeIf { it.isNotBlank() }
                                ?: "Skipped: chapter has no speakable text."
                        ChapterExportStatus.NOT_ATTEMPTED ->
                            "Not attempted yet."
                        ChapterExportStatus.CANCELLED ->
                            "Stopped before this chapter finished."
                        ChapterExportStatus.ACTIVE -> "In progress"
                        ChapterExportStatus.SUCCEEDED -> "Saved & verified"
                    }
                    Text(
                        text = detailLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isErrorList) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider()
                }
            }
        }
    }
}
