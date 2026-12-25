package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.attribution.CastVerificationPack
import com.example.attribution.ChapterScriptSharePack
import com.example.attribution.NameLexicon
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.TtsEngineCatalog
import com.example.tts.TtsVoiceOption
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalVoicePickerDialog(
    title: String,
    availableVoices: List<TtsVoiceOption>,
    catalogs: List<TtsEngineCatalog>,
    onPick: (TtsVoiceOption) -> Unit,
    onDismiss: () -> Unit
) {
    val engines = remember(availableVoices, catalogs) {
        (catalogs.map { it.enginePackage to it.engineLabel } +
            availableVoices.map { it.enginePackage to it.engineLabel })
            .filter { it.first.isNotBlank() }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase(Locale.ROOT) }
    }
    var engineFilter by remember { mutableStateOf<String?>(null) }
    val visible = remember(availableVoices, engineFilter) {
        val list = if (engineFilter == null) availableVoices
        else availableVoices.filter { it.enginePackage == engineFilter }
        list.sortedWith(compareBy({ it.localeTag }, { it.name }))
    }
    val byLanguage = remember(visible) {
        visible.groupBy { it.localeTag.ifBlank { "und" } }
    }
    val activeCatalog = remember(catalogs, engineFilter) {
        catalogs.firstOrNull { it.enginePackage == engineFilter }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = engineFilter == null,
                        onClick = { engineFilter = null },
                        label = { Text("All engines (${engines.size})") }
                    )
                    engines.forEach { (pkg, label) ->
                        FilterChip(
                            selected = engineFilter == pkg,
                            onClick = { engineFilter = pkg },
                            label = { Text(label.ifBlank { pkg.substringAfterLast('.') }, maxLines = 1) }
                        )
                    }
                }

                val engineNote = when {
                    activeCatalog == null -> ""
                    activeCatalog.errorMessage.isNotBlank() -> activeCatalog.errorMessage
                    activeCatalog.voiceCount == 0 ->
                        "This engine reported no voices for any language."
                    else -> ""
                }
                if (engineNote.isNotBlank()) {
                    Text(
                        text = engineNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (visible.isEmpty()) {
                    Text(
                        text = if (engines.isEmpty()) {
                            "No speech engine is enabled. Turn one on in Settings › Speech engines."
                        } else {
                            "No voices for this engine. It may need voice data installed in Android's text-to-speech settings."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    byLanguage.forEach { (localeTag, voices) ->
                        item(key = "lang_$localeTag") {
                            Text(
                                text = runCatching { Locale.forLanguageTag(localeTag).displayName }
                                    .getOrNull().orEmpty().ifBlank { localeTag },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                            )
                        }
                        items(voices, key = { "${it.enginePackage}::${it.name}" }) { voice ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = voice.name.ifBlank { "Engine default" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append(voice.engineLabel)
                                            if (voice.isNetworkRequired) append(" · Needs internet")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (voice.isNetworkRequired) {
                                            MaterialTheme.colorScheme.tertiary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(onClick = { onPick(voice) }) { Text("Use") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoicePoolPickerDialog(
    title: String,
    initialSelectedKeys: List<String>,
    availableVoices: List<TtsVoiceOption>,
    catalogs: List<TtsEngineCatalog>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val engines = remember(availableVoices, catalogs) {
        (catalogs.map { it.enginePackage to it.engineLabel } +
            availableVoices.map { it.enginePackage to it.engineLabel })
            .filter { it.first.isNotBlank() }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase(Locale.ROOT) }
    }
    var engineFilter by remember { mutableStateOf<String?>(null) }
    var selectedKeys by remember(initialSelectedKeys) {
        mutableStateOf(initialSelectedKeys.toSet())
    }
    val visible = remember(availableVoices, engineFilter) {
        val list = if (engineFilter == null) availableVoices
        else availableVoices.filter { it.enginePackage == engineFilter }
        list.sortedWith(compareBy({ it.localeTag }, { it.name }))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (selectedKeys.isEmpty()) {
                        "No voices selected — all matching voices can be used."
                    } else {
                        "${selectedKeys.size} selected. Only these voices will be used."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = engineFilter == null,
                        onClick = { engineFilter = null },
                        label = { Text("All (${engines.size})") }
                    )
                    engines.forEach { (pkg, label) ->
                        FilterChip(
                            selected = engineFilter == pkg,
                            onClick = { engineFilter = pkg },
                            label = { Text(label.ifBlank { pkg.substringAfterLast('.') }, maxLines = 1) }
                        )
                    }
                }

                if (visible.isEmpty()) {
                    Text(
                        text = "No TTS voices found for this filter.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    items(visible, key = { "${it.enginePackage}::${it.name}" }) { voice ->
                        val key = CharacterVoiceCatalog.voiceKey(voice.enginePackage, voice.name)
                        val checked = key in selectedKeys
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    selectedKeys = if (checked) selectedKeys - key else selectedKeys + key
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    selectedKeys = if (isChecked) selectedKeys + key else selectedKeys - key
                                }
                            )
                            Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                                Text(
                                    text = voice.name.ifBlank { "Engine default" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildString {
                                        append(voice.engineLabel)
                                        if (voice.localeTag.isNotBlank()) append(" · ${voice.localeTag}")
                                        if (voice.isNetworkRequired) append(" · Needs internet")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (voice.isNetworkRequired) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            Row {
                if (selectedKeys.isNotEmpty()) {
                    TextButton(
                        onClick = { selectedKeys = emptySet() },
                        modifier = Modifier.testTag("voice_pool_clear_button")
                    ) { Text("Clear") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(selectedKeys.toList()) },
                modifier = Modifier.testTag("voice_pool_save_button")
            ) { Text("Save") }
        }
    )
}

@Composable
internal fun VerificationDiffDialog(
    diff: CastVerificationPack.DiffResult.Ready,
    onApply: (
        applyGenderUpdates: Boolean,
        applyMerges: Boolean,
        applyRemovals: Boolean,
        approvedAdditionKeys: Set<String>,
        applyAliasAdditions: Boolean,
        allowRemovingApprovedCharacters: Boolean
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var applyGender by remember(diff) { mutableStateOf(diff.genderUpdates.isNotEmpty()) }
    var applyAliasAdditions by remember(diff) { mutableStateOf(diff.aliasAdditions.isNotEmpty()) }
    var applyMerges by remember(diff) { mutableStateOf(diff.aliasMerges.isNotEmpty()) }
    var applyRemovals by remember(diff) { mutableStateOf(diff.proposedRemovals.isNotEmpty()) }
    var allowRemovingApproved by remember(diff) { mutableStateOf(false) }
    // Additions from AI are ALWAYS unchecked by default until the reader verifies them.
    var approvedAdditions by remember(diff) { mutableStateOf(emptySet<String>()) }

    val hasSelection = (applyGender && diff.genderUpdates.isNotEmpty()) ||
        (applyAliasAdditions && diff.aliasAdditions.isNotEmpty()) ||
        (applyMerges && diff.aliasMerges.isNotEmpty()) ||
        (applyRemovals && diff.proposedRemovals.isNotEmpty()) ||
        approvedAdditions.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Review AI Verification") },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text(
                        text = "${diff.unchangedCount} unchanged · ${diff.lockedSkippedCount} protected/locked skipped",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!diff.hasAnyChange) {
                    item {
                        Text(
                            text = "No changes proposed. Your current cast already matches.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                if (diff.genderUpdates.isNotEmpty()) {
                    item {
                        DiffGroupHeader(
                            checked = applyGender,
                            onCheckedChange = { applyGender = it },
                            title = "Gender updates (${diff.genderUpdates.size})",
                            tag = "diff_group_gender"
                        )
                    }
                    items(diff.genderUpdates, key = { "g_${it.canonicalName}" }) { item ->
                        DiffDetailRow(
                            title = "${item.canonicalName}: ${item.fromGender.name.lowercase()} → ${item.toGender.name.lowercase()}",
                            subtitle = item.reason
                        )
                    }
                }

                if (diff.aliasAdditions.isNotEmpty()) {
                    item {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        DiffGroupHeader(
                            checked = applyAliasAdditions,
                            onCheckedChange = { applyAliasAdditions = it },
                            title = "Alias additions (${diff.aliasAdditions.size})",
                            tag = "diff_group_alias_additions"
                        )
                    }
                    items(diff.aliasAdditions, key = { "aa_${it.canonicalName}" }) { item ->
                        DiffDetailRow(
                            title = "${item.canonicalName} + ${item.newAliases.joinToString(", ")}",
                            subtitle = item.reason
                        )
                    }
                }

                if (diff.aliasMerges.isNotEmpty()) {
                    item {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        DiffGroupHeader(
                            checked = applyMerges,
                            onCheckedChange = { applyMerges = it },
                            title = "Alias merges (${diff.aliasMerges.size})",
                            tag = "diff_group_merges"
                        )
                    }
                    items(diff.aliasMerges, key = { "m_${it.duplicateName}_${it.targetCanonical}" }) { item ->
                        DiffDetailRow(
                            title = "${item.duplicateName} → ${item.targetCanonical}",
                            subtitle = item.reason
                        )
                    }
                }

                if (diff.proposedRemovals.isNotEmpty()) {
                    item {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        DiffGroupHeader(
                            checked = applyRemovals,
                            onCheckedChange = { applyRemovals = it },
                            title = "Proposed removals (${diff.proposedRemovals.size})",
                            tag = "diff_group_removals"
                        )
                    }
                    items(diff.proposedRemovals, key = { "r_${it.canonicalName}" }) { item ->
                        DiffDetailRow(
                            title = "Remove ${item.canonicalName}",
                            subtitle = item.reason
                        )
                    }
                    if (applyRemovals) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { allowRemovingApproved = !allowRemovingApproved }
                                    .padding(start = 12.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = allowRemovingApproved,
                                    onCheckedChange = { allowRemovingApproved = it },
                                    modifier = Modifier.testTag("diff_allow_remove_approved")
                                )
                                Text(
                                    text = "Also remove characters used in user-approved lines",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                if (diff.newAdditions.isNotEmpty()) {
                    item {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        Text(
                            text = "New additions (${diff.newAdditions.size}) — unchecked by default",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    items(diff.newAdditions, key = { "a_${it.canonicalName}" }) { item ->
                        val addKey = NameLexicon.key(item.canonicalName)
                        val checked = addKey in approvedAdditions
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    approvedAdditions = if (checked) {
                                        approvedAdditions - addKey
                                    } else {
                                        approvedAdditions + addKey
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { next ->
                                        approvedAdditions = if (next) {
                                            approvedAdditions + addKey
                                        } else {
                                            approvedAdditions - addKey
                                        }
                                    },
                                    modifier = Modifier.testTag("diff_add_${item.canonicalName}")
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.canonicalName} (${item.gender.name.lowercase()})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "New from AI — verify",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                    if (item.reason.isNotBlank()) {
                                        Text(
                                            text = item.reason,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onApply(
                        applyGender,
                        applyMerges,
                        applyRemovals,
                        approvedAdditions,
                        applyAliasAdditions,
                        allowRemovingApproved
                    )
                },
                enabled = hasSelection,
                modifier = Modifier.testTag("diff_apply_selected_button")
            ) {
                Text("Apply selected")
            }
        }
    )
}

@Composable
internal fun ChapterScriptDiffDialog(
    result: ChapterScriptSharePack.ImportResult.Ready,
    onApply: (replaceUserApproved: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var replaceUserApproved by remember(result) { mutableStateOf(false) }
    val applicableCount = remember(result, replaceUserApproved) {
        result.validUpdates.count { !it.conflictsWithUserApproved || replaceUserApproved }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Review Chapter Speakers") },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text(
                        text = buildString {
                            append("${result.validUpdates.size} updates ready")
                            append(" · ${result.unchangedCount} unchanged")
                            append(" · ${result.unansweredCount} untouched")
                            if (result.mixedSkippedCount > 0) {
                                append(" · ${result.mixedSkippedCount} mixed skipped")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (result.duplicateConflicts.isNotEmpty()) {
                    item {
                        Text(
                            text = "Skipped conflicting duplicate quote IDs: ${result.duplicateConflicts.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (result.ambiguousAliases.isNotEmpty()) {
                    item {
                        Text(
                            text = "Skipped ambiguous aliases: ${result.ambiguousAliases.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (result.unknownSpeakers.isNotEmpty()) {
                    item {
                        Text(
                            text = "Skipped unknown speakers: ${result.unknownSpeakers.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                if (result.userApprovedConflictsCount > 0) {
                    item {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { replaceUserApproved = !replaceUserApproved },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = replaceUserApproved,
                                onCheckedChange = { replaceUserApproved = it },
                                modifier = Modifier.testTag("chapter_diff_replace_approved")
                            )
                            Text(
                                text = "Also replace ${result.userApprovedConflictsCount} user-approved lines",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                if (result.validUpdates.isEmpty()) {
                    item {
                        Text(
                            text = "No new speaker changes to apply.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
                    items(result.validUpdates.take(30), key = { "q_${it.quoteId}" }) { update ->
                        val suffix = if (update.conflictsWithUserApproved) " (user-approved)" else ""
                        DiffDetailRow(
                            title = "Quote #${update.quoteId}: ${update.previousSpeaker} → ${update.speakerName}$suffix",
                            subtitle = "Sentences: ${update.sentenceIndices.joinToString(", ")}"
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(
                onClick = { onApply(replaceUserApproved) },
                enabled = applicableCount > 0,
                modifier = Modifier.testTag("chapter_diff_apply_button")
            ) {
                Text("Apply ($applicableCount)")
            }
        }
    )
}

@Composable
private fun DiffGroupHeader(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    title: String,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
        Text(text = title, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun DiffDetailRow(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(start = 48.dp, end = 4.dp)) {
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddCharacterDialog(
    onAdd: (name: String, gender: String, archetype: String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var tone by remember { mutableStateOf("") }
    var gender by remember { mutableStateOf(CharacterVoiceCatalog.GENDER_NEUTRAL) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a character") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tone,
                    onValueChange = { tone = it },
                    label = { Text("Tone (optional)") },
                    placeholder = { Text("e.g. calm, dry") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        CharacterVoiceCatalog.GENDER_MALE to "Male",
                        CharacterVoiceCatalog.GENDER_FEMALE to "Female",
                        CharacterVoiceCatalog.GENDER_NEUTRAL to "Neutral"
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = gender == value,
                            onClick = { gender = value },
                            label = { Text(label) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(name, gender, tone) },
                enabled = name.isNotBlank()
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
