package com.example.ui.components

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.example.LexiVoiceApplication
import com.example.epub.ReaderParagraph
import com.example.epub.ReaderSentence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChapterShareSheet(
    bookTitle: String,
    chapterTitle: String,
    paragraphs: List<ReaderParagraph>,
    sentences: List<ReaderSentence>,
    plainText: String,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val prefsRepo = (context.applicationContext as? LexiVoiceApplication)?.preferencesRepository
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedFormat by remember { mutableStateOf(ChapterShareFormat.MD) }
    var selectedPreset by remember { mutableStateOf(ChapterSharePromptPreset.NONE) }
    var customPrompt by remember { mutableStateOf("") }
    var copyPromptOnAttach by remember { mutableStateOf(true) }
    var hasAppliedRemembered by remember { mutableStateOf(false) }

    LaunchedEffect(prefsRepo) {
        if (prefsRepo == null || hasAppliedRemembered) return@LaunchedEffect
        val remembered = withContext(Dispatchers.IO) {
            runCatching { prefsRepo.getRememberedExportOptionsOnce() }.getOrNull()
        }
        if (remembered != null && !hasAppliedRemembered) {
            hasAppliedRemembered = true
            selectedFormat = ChapterShareFormat.entries
                .firstOrNull { it.name == remembered.shareChapterFormat }
                ?: ChapterShareFormat.MD
            copyPromptOnAttach = remembered.shareChapterCopyPromptOnAttach
        }
    }

    fun persistSharePreferences() {
        val repo = prefsRepo ?: return
        val formatName = selectedFormat.name
        val copyAttach = copyPromptOnAttach
        scope.launch {
            repo.updateRememberedExportOptions { cur ->
                cur.copy(
                    shareChapterFormat = formatName,
                    shareChapterCopyPromptOnAttach = copyAttach
                )
            }
        }
    }

    val document = remember(bookTitle, chapterTitle, paragraphs, sentences, plainText, selectedFormat) {
        buildChapterShareDocument(
            bookTitle = bookTitle,
            chapterTitle = chapterTitle,
            paragraphs = paragraphs,
            sentences = sentences,
            plainText = plainText,
            format = selectedFormat
        )
    }
    val promptText = remember(selectedPreset, customPrompt) {
        resolvePromptText(selectedPreset, customPrompt)
    }
    val compatibleApps = remember(context, selectedFormat) {
        resolveCompatibleShareApps(context, selectedFormat.mimeType)
    }
    val aiApps = remember(compatibleApps) { compatibleApps.filter { it.isAiApp } }
    val otherApps = remember(compatibleApps) { compatibleApps.filterNot { it.isAiApp } }

    fun performShare(targetApp: ShareTargetApp? = null) {
        if (selectedFormat.isFileAttachment && copyPromptOnAttach && promptText.isNotBlank()) {
            copyTextToClipboard(context, "Prompt", promptText)
        }
        runCatching {
            val intent = buildChapterShareIntent(context, document, promptText, targetApp)
            if (targetApp != null) {
                context.startActivity(intent)
            } else {
                context.startActivity(Intent.createChooser(intent, "Share ${document.chapterTitle} (${document.format.label})"))
            }
            persistSharePreferences()
            onDismiss()
        }.onFailure { err ->
            onMessage(err.message ?: "No compatible app available to share this chapter.")
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("chapter_share_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            // Pinned header prevents the title from ever being clipped by the drag handle or scroll viewport.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Share chapter",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chapter_share_heading")
                    )
                    Text(
                        text = "${document.chapterTitle} • ${document.format.label}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chapter_share_identity")
                    )
                    if (document.bookTitle.isNotBlank()) {
                        Text(
                            text = document.bookTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("chapter_share_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close share sheet"
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Stats summary
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        ShareStatCell("Words", document.wordCount.toString())
                        ShareStatCell("Est. tokens", "~${document.estimatedTokens}")
                        ShareStatCell("Size", formatShareByteSize(document.byteSize))
                    }
                }

                // Format selector
                Text("Format", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ChapterShareFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = {
                                hasAppliedRemembered = true
                                selectedFormat = fmt
                            },
                            label = { Text(fmt.label) },
                            modifier = Modifier.testTag("chapter_share_format_${fmt.name.lowercase()}")
                        )
                    }
                }

                // Prompt presets
                Text("Optional AI prompt", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ChapterSharePromptPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = selectedPreset == preset,
                            onClick = { selectedPreset = preset },
                            label = { Text(preset.label) },
                            modifier = Modifier.testTag("chapter_share_preset_${preset.name.lowercase()}")
                        )
                    }
                }

                if (selectedPreset == ChapterSharePromptPreset.CUSTOM) {
                    OutlinedTextField(
                        value = customPrompt,
                        onValueChange = { customPrompt = it },
                        label = { Text("Custom prompt") },
                        placeholder = { Text("Describe what you want to ask about this chapter") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("chapter_share_custom_prompt")
                    )
                }

                if (selectedFormat.isFileAttachment && promptText.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Copy prompt when attaching file", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Helpful if the target app drops text attached alongside a file",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = copyPromptOnAttach,
                            onCheckedChange = {
                                hasAppliedRemembered = true
                                copyPromptOnAttach = it
                            },
                            modifier = Modifier.testTag("chapter_share_copy_prompt_switch")
                        )
                    }
                }

                // Primary actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val combined = buildCombinedClipboardText(document, promptText)
                            copyTextToClipboard(context, document.chapterTitle, combined)
                            persistSharePreferences()
                            onMessage(
                                if (promptText.isNotBlank()) "Copied chapter and prompt to clipboard."
                                else "Copied chapter to clipboard."
                            )
                            onDismiss()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("chapter_share_copy_button")
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (promptText.isNotBlank()) "Copy + Prompt" else "Copy")
                    }
                    Button(
                        onClick = { performShare(null) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("chapter_share_button")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share")
                    }
                }

                if (aiApps.isNotEmpty() || otherApps.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    if (aiApps.isNotEmpty()) {
                        Text(
                            text = "AI apps (${aiApps.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        GroupedShareTargetList(
                            apps = aiApps,
                            onSelect = ::performShare
                        )
                    }
                    if (otherApps.isNotEmpty()) {
                        Text(
                            text = if (aiApps.isNotEmpty()) "Other compatible apps (${otherApps.size})"
                            else "Compatible apps (${otherApps.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        GroupedShareTargetList(
                            apps = otherApps,
                            onSelect = ::performShare
                        )
                    }
                } else {
                    Text(
                        text = "No specific compatible apps detected — tap Share to open Android's share sheet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun GroupedShareTargetList(
    apps: List<ShareTargetApp>,
    onSelect: (ShareTargetApp) -> Unit
) {
    val buckets = remember(apps) {
        apps.groupBy { shareAppSortBucket(it.label) }
    }
    val orderedKeys = remember(buckets) {
        buckets.keys.sortedWith(compareBy<String> { if (it == "#") 1 else 0 }.thenBy { it })
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        orderedKeys.forEach { bucket ->
            val groupApps = buckets[bucket].orEmpty()
            if (orderedKeys.size > 1 || bucket == "#") {
                Text(
                    text = bucket,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                )
            }
            groupApps.forEach { app ->
                ShareTargetRow(app = app, onClick = { onSelect(app) })
            }
        }
    }
}

@Composable
private fun ShareStatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ShareTargetRow(
    app: ShareTargetApp,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("chapter_share_app_${app.packageName}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val bitmap = remember(app.icon) {
                runCatching { app.icon?.toBitmap(width = 72, height = 72)?.asImageBitmap() }.getOrNull()
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = app.label,
                    modifier = Modifier.size(24.dp)
                )
            } else {
                Icon(
                    imageVector = if (app.isAiApp) Icons.Default.AutoAwesome else Icons.Default.Share,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (app.isAiApp) {
                Text(
                    text = "AI",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
