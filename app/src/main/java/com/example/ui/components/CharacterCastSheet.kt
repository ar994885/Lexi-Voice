package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.attribution.CastCandidate
import com.example.attribution.CastNarrativeConfig
import com.example.attribution.CastVerificationPack
import com.example.attribution.ChapterScriptSharePack
import com.example.attribution.Gender
import com.example.data.db.BookCharacterEntity
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.TtsEngineCatalog
import com.example.tts.TtsVoiceOption
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Character Voices bottom sheet: clean `Cast Name (Gender) = Voice` layout with top-level
 * Main POV selector, Narrator voice picker, and Male/Female unify toggles + voice pools.
 *
 * Per-character speed/pitch sliders have been intentionally removed. All available TTS voices
 * (including network-required ones, labeled "Needs internet") remain selectable.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CharacterCastSheet(
    bookTitle: String,
    characters: List<BookCharacterEntity>,
    availableVoices: List<TtsVoiceOption>,
    catalogs: List<TtsEngineCatalog> = emptyList(),
    candidates: List<CastCandidate> = emptyList(),
    multiVoiceEnabled: Boolean,
    activeSpeakerName: String = "",
    isAnalyzing: Boolean,
    errorMessage: String,
    isScanningWholeBook: Boolean = false,
    wholeBookProgressLabel: String = "",
    wholeBookMessage: String = "",
    wholeBookError: String = "",
    narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
    pendingVerificationDiff: CastVerificationPack.DiffResult.Ready? = null,
    pendingChapterScriptDiff: ChapterScriptSharePack.ImportResult.Ready? = null,
    onToggleMultiVoice: (Boolean) -> Unit,
    onSaveNarrativeConfig: (CastNarrativeConfig) -> Unit = {},
    onUpdateNarratorVoice: (TtsVoiceOption) -> Unit = {},
    onAnalyzeChapter: () -> Unit,
    onAnalyzeWholeBook: () -> Unit = {},
    onReanalyzeWholeBook: () -> Unit = {},
    onCancelWholeBookScan: () -> Unit = {},
    onAutoReassignVoices: () -> Unit,
    onUpdateCharacter: (BookCharacterEntity) -> Unit,
    onAddCharacter: (name: String, gender: String, archetype: String) -> Unit,
    onDeleteCharacter: (BookCharacterEntity) -> Unit,
    onPromoteCandidate: (CastCandidate) -> Unit = {},
    onIgnoreCandidate: (CastCandidate) -> Unit = {},
    onCleanupCast: () -> Unit = {},
    onShareForAi: () -> Unit = {},
    onImportCast: () -> Unit = {},
    onShareChapterForAi: () -> Unit = {},
    onImportChapterScript: () -> Unit = {},
    onApplyVerificationDiff: (
        diff: CastVerificationPack.DiffResult.Ready,
        applyGenderUpdates: Boolean,
        applyMerges: Boolean,
        applyRemovals: Boolean,
        approvedAdditionKeys: Set<String>,
        applyAliasAdditions: Boolean,
        allowRemovingApprovedCharacters: Boolean
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onDismissVerificationDiff: () -> Unit = {},
    onApplyChapterScriptDiff: (
        result: ChapterScriptSharePack.ImportResult.Ready,
        replaceUserApproved: Boolean
    ) -> Unit = { _, _ -> },
    onDismissChapterScriptDiff: () -> Unit = {},
    onClearCast: () -> Unit = {},
    onTestVoice: (BookCharacterEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmingClear by remember { mutableStateOf(false) }
    var pickingFor by remember { mutableStateOf<BookCharacterEntity?>(null) }
    var pickingNarratorVoice by remember { mutableStateOf(false) }
    var editingGenderPool by remember { mutableStateOf<Gender?>(null) }
    var addingCharacter by remember { mutableStateOf(false) }

    val narratorRow = remember(characters) {
        characters.firstOrNull {
            it.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)
        }
    }
    val nonNarratorCast = remember(characters) {
        characters
            .filterNot { it.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) }
            .sortedWith(compareByDescending<BookCharacterEntity> { it.mentionCount }.thenBy { it.canonicalName })
    }

    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text("Delete every character?") },
            text = {
                Text(
                    "Removes all ${characters.size} characters, their voices and the stored speaker " +
                        "scripts for this book. The book file and your reading position are left " +
                        "alone. This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingClear = false
                        onClearCast()
                    },
                    modifier = Modifier.testTag("clear_cast_confirm")
                ) {
                    Text("Delete all", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClear = false }) { Text("Cancel") }
            }
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Character Voices", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = bookTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeSpeakerName.isNotBlank()) {
                        Text(
                            text = "Speaking now: $activeSpeakerName",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Read with character voices", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Off reads the whole book in the player voice.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = multiVoiceEnabled,
                        onCheckedChange = onToggleMultiVoice,
                        modifier = Modifier.testTag("multi_voice_switch")
                    )
                }
            }

            if (errorMessage.isNotBlank()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            item {
                VoicePoolAndPovCard(
                    config = narrativeConfig,
                    sortedCast = nonNarratorCast,
                    narrator = narratorRow,
                    onSaveConfig = onSaveNarrativeConfig,
                    onPickNarratorVoice = { pickingNarratorVoice = true },
                    onTestNarrator = { narratorRow?.let(onTestVoice) },
                    onEditMalePool = { editingGenderPool = Gender.MALE },
                    onEditFemalePool = { editingGenderPool = Gender.FEMALE }
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onAnalyzeChapter,
                        enabled = !isAnalyzing,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("analyze_chapter_cast_button")
                    ) {
                        if (isAnalyzing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Text(
                            text = if (isAnalyzing) "Analyzing…" else "Analyze Chapter",
                            modifier = Modifier.padding(start = 8.dp),
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        onClick = onAutoReassignVoices,
                        enabled = !isAnalyzing && characters.isNotEmpty(),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("auto_reassign_voices_button")
                    ) {
                        Icon(
                            Icons.Default.Shuffle,
                            contentDescription = "Balance voices across characters",
                            modifier = Modifier.size(18.dp)
                        )
                        Text("Balance", modifier = Modifier.padding(start = 6.dp), maxLines = 1)
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isScanningWholeBook) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Analysing the whole book", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = wholeBookProgressLabel.ifBlank { "Reading chapters…" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = onCancelWholeBookScan,
                                modifier = Modifier.testTag("cancel_whole_book_button")
                            ) { Text("Cancel") }
                        }
                    } else {
                        OutlinedButton(
                            onClick = if (wholeBookMessage.isBlank()) onAnalyzeWholeBook else onReanalyzeWholeBook,
                            enabled = !isAnalyzing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("analyze_whole_book_button")
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (wholeBookMessage.isBlank()) "Analyze Whole Book" else "Re-analyse whole book",
                                modifier = Modifier.padding(start = 8.dp),
                                maxLines = 1
                            )
                        }
                    }
                    if (wholeBookError.isNotBlank()) {
                        Text(
                            text = wholeBookError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (wholeBookMessage.isNotBlank() && !isScanningWholeBook) {
                        Text(
                            text = wholeBookMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = onShareForAi,
                            enabled = nonNarratorCast.isNotEmpty(),
                            modifier = Modifier.testTag("share_for_ai_button")
                        ) {
                            Text("Share for AI", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = onImportCast,
                            modifier = Modifier.testTag("import_cast_json")
                        ) {
                            Text("Import Verified", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = onShareChapterForAi,
                            enabled = nonNarratorCast.isNotEmpty(),
                            modifier = Modifier.testTag("share_chapter_ai_button")
                        ) {
                            Text("Share Chapter", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = onImportChapterScript,
                            modifier = Modifier.testTag("import_chapter_script_button")
                        ) {
                            Text("Import Chapter", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = { confirmingClear = true },
                            enabled = characters.isNotEmpty(),
                            modifier = Modifier.testTag("clear_cast_button")
                        ) {
                            Text(
                                text = "Delete all",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
                }
            }

            if (nonNarratorCast.isEmpty()) {
                item {
                    Text(
                        text = "No cast yet. Analyze a chapter or the whole book to detect characters.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                item {
                    Text(
                        text = "Cast (${nonNarratorCast.size}) · tap gender or voice to edit",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            items(nonNarratorCast, key = { it.id }) { character ->
                CharacterCastRow(
                    character = character,
                    onPickVoice = { pickingFor = character },
                    onUpdate = onUpdateCharacter,
                    onTest = { onTestVoice(character) },
                    onDelete = { onDeleteCharacter(character) }
                )
            }

            if (candidates.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider(modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Possible characters (${candidates.size})",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onCleanupCast,
                                modifier = Modifier.testTag("cleanup_cast_button")
                            ) { Text("Clean up") }
                        }
                        Text(
                            text = "Mentioned without clear speech tags. Nothing here is voiced until you add it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                items(candidates, key = { "candidate_${it.canonicalName}" }) { candidate ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cast_candidate_${candidate.canonicalName}")
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = candidate.canonicalName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append("${candidate.mentionCount}×")
                                            if (candidate.aliases.isNotEmpty()) {
                                                append(" · also ${candidate.aliases.take(2).joinToString(", ")}")
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(onClick = { onPromoteCandidate(candidate) }) { Text("Add") }
                                TextButton(onClick = { onIgnoreCandidate(candidate) }) { Text("Ignore") }
                            }
                            if (candidate.triggerLine.isNotBlank()) {
                                Text(
                                    text = "“${candidate.triggerLine}”",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            item {
                OutlinedButton(
                    onClick = { addingCharacter = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("add_character_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Add a character", modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }

    pickingFor?.let { target ->
        LocalVoicePickerDialog(
            title = "Voice · ${target.canonicalName}",
            availableVoices = availableVoices,
            catalogs = catalogs,
            onPick = { voice ->
                onUpdateCharacter(
                    target.copy(
                        localVoiceName = voice.name,
                        localEnginePackage = voice.enginePackage,
                        localLocaleTag = voice.localeTag,
                        pitchOffset = 1.0f,
                        rateOffset = 1.0f,
                        isUserCustomized = true
                    )
                )
                pickingFor = null
            },
            onDismiss = { pickingFor = null }
        )
    }

    if (pickingNarratorVoice) {
        LocalVoicePickerDialog(
            title = "Narrator voice",
            availableVoices = availableVoices,
            catalogs = catalogs,
            onPick = { voice ->
                onUpdateNarratorVoice(voice)
                pickingNarratorVoice = false
            },
            onDismiss = { pickingNarratorVoice = false }
        )
    }

    editingGenderPool?.let { gender ->
        val isMale = gender == Gender.MALE
        VoicePoolPickerDialog(
            title = if (isMale) "Male voices pool" else "Female voices pool",
            initialSelectedKeys = if (isMale) narrativeConfig.selectedMaleVoiceKeys else narrativeConfig.selectedFemaleVoiceKeys,
            availableVoices = availableVoices,
            catalogs = catalogs,
            onSave = { keys ->
                onSaveConfigSafely(
                    config = narrativeConfig,
                    isMale = isMale,
                    keys = keys,
                    onSave = onSaveNarrativeConfig
                )
                editingGenderPool = null
            },
            onDismiss = { editingGenderPool = null }
        )
    }

    if (addingCharacter) {
        AddCharacterDialog(
            onAdd = { name, gender, archetype ->
                onAddCharacter(name, gender, archetype)
                addingCharacter = false
            },
            onDismiss = { addingCharacter = false }
        )
    }

    pendingVerificationDiff?.let { diff ->
        VerificationDiffDialog(
            diff = diff,
            onApply = { applyGender, applyMerges, applyRemovals, approvedAdditions, applyAliasAdditions, allowRemovingApproved ->
                onApplyVerificationDiff(
                    diff,
                    applyGender,
                    applyMerges,
                    applyRemovals,
                    approvedAdditions,
                    applyAliasAdditions,
                    allowRemovingApproved
                )
            },
            onDismiss = onDismissVerificationDiff
        )
    }

    pendingChapterScriptDiff?.let { chapterDiff ->
        ChapterScriptDiffDialog(
            result = chapterDiff,
            onApply = { replaceApproved ->
                onApplyChapterScriptDiff(chapterDiff, replaceApproved)
            },
            onDismiss = onDismissChapterScriptDiff
        )
    }
}

private fun onSaveConfigSafely(
    config: CastNarrativeConfig,
    isMale: Boolean,
    keys: List<String>,
    onSave: (CastNarrativeConfig) -> Unit
) {
    onSave(
        if (isMale) config.copy(selectedMaleVoiceKeys = keys)
        else config.copy(selectedFemaleVoiceKeys = keys)
    )
}

@Composable
private fun VoicePoolAndPovCard(
    config: CastNarrativeConfig,
    sortedCast: List<BookCharacterEntity>,
    narrator: BookCharacterEntity?,
    onSaveConfig: (CastNarrativeConfig) -> Unit,
    onPickNarratorVoice: () -> Unit,
    onTestNarrator: () -> Unit,
    onEditMalePool: () -> Unit,
    onEditFemalePool: () -> Unit
) {
    var povMenuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Main POV dropdown (sorted most appearing -> least appearing)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Main POV",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(end = 12.dp)
                )
                Box {
                    OutlinedButton(
                        onClick = { povMenuExpanded = true },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("main_pov_selector")
                    ) {
                        Text(
                            text = config.firstPersonProtagonistName.ifBlank { "None / Third-person" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            Icons.Default.ArrowDropDown,
                            contentDescription = "Choose Main POV character",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = povMenuExpanded,
                        onDismissRequest = { povMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("None / Third-person") },
                            onClick = {
                                povMenuExpanded = false
                                onSaveConfig(
                                    config.copy(
                                        firstPersonProtagonistName = "",
                                        firstPersonProtagonistGender = Gender.UNKNOWN
                                    )
                                )
                            }
                        )
                        sortedCast.forEach { character ->
                            val label = "${character.canonicalName} (${character.mentionCount})"
                            DropdownMenuItem(
                                text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                onClick = {
                                    povMenuExpanded = false
                                    val parsedGender = when (character.gender.uppercase(Locale.ROOT)) {
                                        "MALE" -> Gender.MALE
                                        "FEMALE" -> Gender.FEMALE
                                        else -> Gender.NEUTRAL
                                    }
                                    onSaveConfig(
                                        config.copy(
                                            firstPersonProtagonistName = character.canonicalName,
                                            firstPersonProtagonistGender = parsedGender
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            // Narrator voice row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Narrator", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = narrator?.localVoiceName?.ifBlank { "Automatic" } ?: "Automatic",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (narrator != null) {
                    IconButton(onClick = onTestNarrator, modifier = Modifier.testTag("test_narrator_voice")) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Hear narrator voice", modifier = Modifier.size(20.dp))
                    }
                }
                TextButton(
                    onClick = onPickNarratorVoice,
                    modifier = Modifier.testTag("pick_narrator_voice_button")
                ) {
                    Text("Change")
                }
            }

            HorizontalDivider()

            // Male voices control: Unify + Select pool
            GenderPoolControlRow(
                label = "Male voices",
                unified = config.unifyMaleVoices,
                selectedCount = config.selectedMaleVoiceKeys.size,
                switchTag = "unify_male_voices_switch",
                buttonTag = "select_male_voices_button",
                onToggleUnified = { onSaveConfig(config.copy(unifyMaleVoices = it)) },
                onSelectPool = onEditMalePool
            )

            // Female voices control: Unify + Select pool
            GenderPoolControlRow(
                label = "Female voices",
                unified = config.unifyFemaleVoices,
                selectedCount = config.selectedFemaleVoiceKeys.size,
                switchTag = "unify_female_voices_switch",
                buttonTag = "select_female_voices_button",
                onToggleUnified = { onSaveConfig(config.copy(unifyFemaleVoices = it)) },
                onSelectPool = onEditFemalePool
            )
        }
    }
}

@Composable
private fun GenderPoolControlRow(
    label: String,
    unified: Boolean,
    selectedCount: Int,
    switchTag: String,
    buttonTag: String,
    onToggleUnified: (Boolean) -> Unit,
    onSelectPool: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(
                text = if (unified) "One shared voice" else "Rotate across pool",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(
            onClick = onSelectPool,
            modifier = Modifier.testTag(buttonTag)
        ) {
            Text(if (selectedCount == 0) "All voices" else "$selectedCount selected")
        }
        Switch(
            checked = unified,
            onCheckedChange = onToggleUnified,
            modifier = Modifier.testTag(switchTag)
        )
    }
}

@Composable
private fun CharacterCastRow(
    character: BookCharacterEntity,
    onPickVoice: () -> Unit,
    onUpdate: (BookCharacterEntity) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    var genderMenuExpanded by remember { mutableStateOf(false) }
    val genderShort = when (character.gender.uppercase(Locale.ROOT)) {
        CharacterVoiceCatalog.GENDER_MALE -> "M"
        CharacterVoiceCatalog.GENDER_FEMALE -> "F"
        else -> "N"
    }
    val voiceDisplay = character.localVoiceName.ifBlank { "Auto" }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cast_row_${character.canonicalName}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = runCatching { Color(android.graphics.Color.parseColor(character.colorHex)) }
                    .getOrDefault(MaterialTheme.colorScheme.primary),
                shape = CircleShape,
                modifier = Modifier.size(10.dp)
            ) {}

            // Readable two-line stack: Name (M/F/N) on line 1, = Voice on line 2.
            // Keeps long character names and voice IDs legible beside Play/Delete buttons.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, end = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = character.canonicalName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "($genderShort)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { genderMenuExpanded = true }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .testTag("gender_picker_${character.id}")
                        )
                        DropdownMenu(
                            expanded = genderMenuExpanded,
                            onDismissRequest = { genderMenuExpanded = false }
                        ) {
                            listOf(
                                CharacterVoiceCatalog.GENDER_MALE to "Male (M)",
                                CharacterVoiceCatalog.GENDER_FEMALE to "Female (F)",
                                CharacterVoiceCatalog.GENDER_NEUTRAL to "Neutral (N)"
                            ).forEach { (value, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        genderMenuExpanded = false
                                        onUpdate(character.copy(gender = value, isUserCustomized = true))
                                    }
                                )
                            }
                        }
                    }
                    if (character.confidence < 0.9f) {
                        Text(
                            text = "${(character.confidence * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }

                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onPickVoice)
                        .testTag("pick_local_voice_${character.id}")
                ) {
                    Text(
                        text = "= $voiceDisplay",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            IconButton(onClick = onTest, modifier = Modifier.testTag("test_voice_${character.id}")) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "Hear ${character.canonicalName}",
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.testTag("delete_character_${character.id}")) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Remove ${character.canonicalName}",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
