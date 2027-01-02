package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.export.EditedBookExportUiState
import com.example.export.EditedMetadataFieldDiff
import com.example.export.EditedValidationOutcome
import com.example.export.EpubIssue
import com.example.export.EpubValidationReport
import com.example.ui.components.LexiPrimaryButton
import com.example.ui.components.LexiSecondaryButton

@Composable
internal fun EpubMetaField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = label != "Synopsis",
        maxLines = if (label == "Synopsis") 4 else 1,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("epub_field_" + label.lowercase().replace(" ", "_"))
    )
}

@Composable
internal fun EpubCheckOption(
    selected: Boolean,
    title: String,
    body: String,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag(testTag)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun EpubSummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(124.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
internal fun EpubMetadataDiffReview(diffs: List<EditedMetadataFieldDiff>) {
    if (diffs.isEmpty()) {
        EpubSummaryRow("Changed fields", "None — metadata stays as it is")
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag("epub_metadata_diff_list")
    ) {
        Text(
            text = "Changed fields (${diffs.size})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        diffs.forEach { diff ->
            EpubMetadataDiffRow(diff)
        }
    }
}

@Composable
private fun EpubMetadataDiffRow(diff: EditedMetadataFieldDiff) {
    var expanded by rememberSaveable(diff.label) { mutableStateOf(false) }
    val isLong = diff.isExpandable && diff.newValue.length > 90
    val displayText = if (diff.originalValue != null) {
        val oldLabel = diff.originalValue.ifBlank { "(empty)" }
        "$oldLabel → ${diff.newValue}"
    } else {
        "${diff.newValue} (original not available)"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = diff.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(124.dp)
            )
            Text(
                text = displayText,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (isLong && !expanded) 2 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        if (isLong) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier
                    .align(Alignment.End)
                    .testTag("epub_diff_toggle_${diff.label.lowercase()}")
            ) {
                Text(if (expanded) "Show less" else "Show full ${diff.label.lowercase()}")
            }
        }
    }
}

@Composable
internal fun EpubCompletedCard(
    state: EditedBookExportUiState.Completed,
    onRunBuiltInCheck: () -> Unit,
    onKeepUnchecked: () -> Unit,
    onExportAgain: () -> Unit,
    onDone: () -> Unit,
    onBackToDetails: (() -> Unit)? = null
) {
    val destination = remember(state.destinationUriString) {
        runCatching { Uri.parse(state.destinationUriString) }.getOrNull()
    }
    val validation = state.validation
    val needsRecoveryBanner = validation is EditedValidationOutcome.TimedOut ||
        validation is EditedValidationOutcome.Failed ||
        validation is EditedValidationOutcome.Cancelled

    if (needsRecoveryBanner) {
        val message = when (validation) {
            is EditedValidationOutcome.TimedOut -> validation.message
            is EditedValidationOutcome.Failed -> "The check could not finish: ${validation.message}"
            is EditedValidationOutcome.Cancelled -> "Check cancelled."
            else -> ""
        }
        EpubValidationRecoveryBanner(
            message = message,
            onRunBuiltInCheck = onRunBuiltInCheck,
            onKeepUnchecked = onKeepUnchecked
        )
        Spacer(Modifier.height(12.dp))
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("epub_result")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(text = "Saved", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (state.destinationName.isBlank()) {
                    "Saved edited copy"
                } else {
                    "Saved as \"${state.destinationName}\""
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "${state.processedChapters} chapter(s) processed. The original file is untouched.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            when (validation) {
                is EditedValidationOutcome.Skipped -> {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Not checked — ${validation.reason}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("epub_result_not_checked")
                    )
                }
                is EditedValidationOutcome.Checked -> {
                    Spacer(Modifier.height(10.dp))
                    EpubValidationReportView(report = validation.report)
                }
                is EditedValidationOutcome.TimedOut,
                is EditedValidationOutcome.Failed,
                EditedValidationOutcome.Cancelled -> {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Not checked yet. Your saved copy is ready to open or check with the built-in checker.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("epub_result_not_checked")
                    )
                }
            }

            if (destination != null) {
                Spacer(Modifier.height(12.dp))
                EpubSavedFileActions(destination = destination)
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    LexiPrimaryButton(
        text = "Done",
        onClick = onDone,
        modifier = Modifier.fillMaxWidth().testTag("epub_done_button")
    )
    if (onBackToDetails != null) {
        Spacer(Modifier.height(8.dp))
        LexiSecondaryButton(
            text = "Back to details",
            onClick = onBackToDetails,
            modifier = Modifier.fillMaxWidth().testTag("epub_back_to_details_button")
        )
    }
    Spacer(Modifier.height(8.dp))
    LexiSecondaryButton(
        text = "Export again",
        onClick = onExportAgain,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
internal fun EpubCancelledValidationCard(
    state: EditedBookExportUiState.CancelledValidation,
    onRunBuiltInCheck: () -> Unit,
    onKeepUnchecked: () -> Unit,
    onExportAgain: () -> Unit,
    onDone: () -> Unit,
    onBackToDetails: (() -> Unit)? = null
) {
    val destination = remember(state.destinationUriString) {
        runCatching { Uri.parse(state.destinationUriString) }.getOrNull()
    }
    EpubValidationRecoveryBanner(
        message = "Check cancelled.",
        onRunBuiltInCheck = onRunBuiltInCheck,
        onKeepUnchecked = onKeepUnchecked
    )
    Spacer(Modifier.height(12.dp))
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("epub_result")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.width(8.dp))
                Text(text = "Saved (unchecked)", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (state.destinationName.isBlank()) {
                    "Saved edited copy"
                } else {
                    "Saved as \"${state.destinationName}\""
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "${state.processedChapters} chapter(s) processed. Validation was cancelled, and the saved copy was kept.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("epub_result_not_checked")
            )
            if (destination != null) {
                Spacer(Modifier.height(12.dp))
                EpubSavedFileActions(destination = destination)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    LexiPrimaryButton(
        text = "Done",
        onClick = onDone,
        modifier = Modifier.fillMaxWidth().testTag("epub_done_button")
    )
    if (onBackToDetails != null) {
        Spacer(Modifier.height(8.dp))
        LexiSecondaryButton(
            text = "Back to details",
            onClick = onBackToDetails,
            modifier = Modifier.fillMaxWidth().testTag("epub_back_to_details_button")
        )
    }
    Spacer(Modifier.height(8.dp))
    LexiSecondaryButton(
        text = "Export again",
        onClick = onExportAgain,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
internal fun EpubFailedCard(
    state: EditedBookExportUiState.Failed,
    onRetryWithoutCheck: () -> Unit,
    onReviewAndRetry: () -> Unit,
    onDone: () -> Unit,
    onBackToDetails: (() -> Unit)? = null
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("epub_result_failed")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Export failed",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = state.errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Your original EPUB was not modified. If the destination file was already created before the error, it may be incomplete and can be safely deleted in your file manager.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    LexiPrimaryButton(
        text = "Try again without the check",
        onClick = onRetryWithoutCheck,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("epub_retry_without_check")
    )
    Spacer(Modifier.height(8.dp))
    LexiSecondaryButton(
        text = "Choose a different location",
        onClick = onReviewAndRetry,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    LexiSecondaryButton(
        text = "Done",
        onClick = onDone,
        modifier = Modifier.fillMaxWidth().testTag("epub_done_button")
    )
    if (onBackToDetails != null) {
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onBackToDetails,
            modifier = Modifier.fillMaxWidth().testTag("epub_back_to_details_button")
        ) {
            Text("Back to details")
        }
    }
}

@Composable
private fun EpubValidationRecoveryBanner(
    message: String,
    onRunBuiltInCheck: () -> Unit,
    onKeepUnchecked: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("epub_check_outcome")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = "The exported file is saved either way. Running the built-in check inspects this saved copy without exporting again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onRunBuiltInCheck,
                    modifier = Modifier.testTag("epub_check_run_builtin")
                ) {
                    Text("Run the built-in check")
                }
                TextButton(
                    onClick = onKeepUnchecked,
                    modifier = Modifier.testTag("epub_check_keep_unchecked")
                ) {
                    Text("Keep it unchecked")
                }
            }
        }
    }
}

@Composable
private fun EpubSavedFileActions(destination: Uri) {
    val context = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(destination, "application/epub+zip")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { context.startActivity(intent) }
            },
            modifier = Modifier.testTag("epub_result_open")
        ) {
            Text("Open")
        }
        OutlinedButton(
            onClick = {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "application/epub+zip"
                    putExtra(Intent.EXTRA_STREAM, destination)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(share, "Share the edited book"))
                }
            },
            modifier = Modifier.testTag("epub_result_share")
        ) {
            Text("Share")
        }
    }
}

@Composable
private fun EpubValidationReportView(report: EpubValidationReport) {
    val hasErrors = report.errors.isNotEmpty() || !report.isClean
    val hasWarnings = report.warnings.isNotEmpty()
    var showErrors by rememberSaveable(report.engine, report.errors.size) { mutableStateOf(hasErrors) }
    var showWarnings by rememberSaveable(report.engine, report.warnings.size) {
        mutableStateOf(!hasErrors && hasWarnings)
    }

    val statusColor = when {
        hasErrors -> MaterialTheme.colorScheme.error
        hasWarnings -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("epub_validation_report")
    ) {
        Text(
            text = report.summary(),
            style = MaterialTheme.typography.bodyMedium,
            color = statusColor
        )
        val entriesSuffix = report.checkedEntries?.takeIf { it > 0 }?.let { " · $it entries" }.orEmpty()
        Text(
            text = "Checker: ${report.engine}$entriesSuffix",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("epub_validation_engine")
        )

        if (hasErrors) {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            ExpandableIssueSection(
                title = "Errors (${report.errors.size})",
                issues = report.errors,
                expanded = showErrors,
                onToggle = { showErrors = !showErrors },
                isError = true,
                testTag = "epub_validation_errors_section"
            )
        }
        if (hasWarnings) {
            Spacer(Modifier.height(6.dp))
            HorizontalDivider()
            ExpandableIssueSection(
                title = "Warnings (${report.warnings.size})",
                issues = report.warnings,
                expanded = showWarnings,
                onToggle = { showWarnings = !showWarnings },
                isError = false,
                testTag = "epub_validation_warnings_section"
            )
        }
    }
}

@Composable
private fun ExpandableIssueSection(
    title: String,
    issues: List<EpubIssue>,
    expanded: Boolean,
    onToggle: () -> Unit,
    isError: Boolean,
    testTag: String
) {
    val labelColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
    val itemColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable(onClick = onToggle)
                .testTag(testTag)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = labelColor,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = labelColor
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                issues.forEach { issue ->
                    Text(
                        text = "• ${issue.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = itemColor
                    )
                }
            }
        }
    }
}
