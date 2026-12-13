package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.attribution.CastCandidate
import com.example.attribution.CastNarrativeConfig
import com.example.attribution.Gender
import com.example.data.db.BookCharacterEntity
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.TtsEngineCatalog
import com.example.tts.TtsVoiceOption
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Character Voices: the cast of the book on screen, and the voice each one speaks in.
 *
 * Everything here is local. A voice is an engine, a voice name, a language and a pitch,
 * all from engines already installed on the phone. A voice that needs the network is
 * labelled "Needs internet" rather than hidden, so an engine that only offers online
 * voices still appears — with the reason it may pause.
 *
 * Analysis is a button, never automatic: pressing it runs the offline engine on the
 * chapter on screen and writes a script the reader and the exporter then reuse.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CharacterCastSheet(
    bookTitle: String,
    characters: List<BookCharacterEntity>,
    availableVoices: List<TtsVoiceOption>,
    /** One row per installed engine the picker was built from, with its load status. */
    catalogs: List<TtsEngineCatalog> = emptyList(),
    /** Names the last analysis found but did not promote, for review. */
    candidates: List<CastCandidate> = emptyList(),
    multiVoiceEnabled: Boolean,
    /** Who narration is voicing right now, if anything is playing. */
    activeSpeakerName: String = "",
    isAnalyzing: Boolean,
    errorMessage: String,
    /** True while a whole-book scan is running, from either entry point. */
    isScanningWholeBook: Boolean = false,
    wholeBookProgressLabel: String = "",
    wholeBookMessage: String = "",
    wholeBookError: String = "",
    narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
    onToggleMultiVoice: (Boolean) -> Unit,
    onSaveNarrativeConfig: (CastNarrativeConfig) -> Unit = {},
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
    /** Hands the saved cast snapshot to the share sheet, for offline tuning. */
    onExportCast: () -> Unit = {},
    /** Merges a cast snapshot the reader picked from storage into this book. */
    onImportCast: () -> Unit = {},
    /** Deletes every character for this book, once the reader confirms. */
    onClearCast: () -> Unit = {},
    onTestVoice: (BookCharacterEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmingClear by remember { mutableStateOf(false) }
    var pickingFor by remember { mutableStateOf<BookCharacterEntity?>(null) }
    var addingCharacter by remember { mutableStateOf(false) }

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
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)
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
                    // The one place the live speaker is shown. The docked bar keeps its
                    // Phase 15 layout (speed and pitch chips), so a character chip would
                    // have to displace one of those; here it costs nothing.
                    if (activeSpeakerName.isNotBlank()) {
                        Text(
                            text = "Speaking now: $activeSpeakerName",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = onExportCast,
                            modifier = Modifier.testTag("export_cast_json")
                        ) {
                            Text("Share cast JSON", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = onImportCast,
                            modifier = Modifier.testTag("import_cast_json")
                        ) {
                            Text("Import cast JSON", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(
                        onClick = { confirmingClear = true },
                        modifier = Modifier.testTag("clear_cast_button")
                    ) {
                        Text(
                            text = "Delete all characters",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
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
                            text = "Each character speaks in their own voice. Off, the whole book is read in the voice chosen in the player.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    androidx.compose.material3.Switch(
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
                        shape = RoundedCornerShape(12.dp),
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
                NarrativeSetupSection(
                    config = narrativeConfig,
                    onSave = onSaveNarrativeConfig
                )
                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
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
                        Icon(Icons.Default.Shuffle, contentDescription = "Give every character a different voice", modifier = Modifier.size(18.dp))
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
                    Text(
                        text = "A chapter is analysed when you ask. The whole book is only scanned when you " +
                            "press the button above — never on import, on open, or on export. Until then it " +
                            "reads in the narrator's voice, and a saved analysis is reused every time after.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                }
            }

            if (characters.isEmpty()) {
                item {
                    Text(
                        text = "No cast yet. Analyze a chapter to find the characters in it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            items(characters, key = { it.id }) { character ->
                CharacterCastRow(
                    character = character,
                    availableVoices = availableVoices,
                    onPickVoice = { pickingFor = character },
                    onUpdate = onUpdateCharacter,
                    onTest = { onTestVoice(character) },
                    onDelete = { onDeleteCharacter(character) }
                )
            }

            if (candidates.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider(modifier = Modifier.padding(bottom = 8.dp))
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
                            ) { Text("Clean up cast") }
                        }
                        Text(
                            text = "Named in the text but never given a line. Nothing here is voiced until " +
                                "you add it. Clean up removes auto-detected characters that never speak and " +
                                "leaves your own characters and their voices alone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                items(candidates, key = { "candidate_${it.canonicalName}" }) { candidate ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cast_candidate_${candidate.canonicalName}")
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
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
                                            append("Mentioned ${candidate.mentionCount}×")
                                            if (candidate.aliases.isNotEmpty()) {
                                                append(" · also ")
                                                append(candidate.aliases.take(2).joinToString(", "))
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
                            // The line that put this name here, so the decision needs no guessing.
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
            character = target,
            availableVoices = availableVoices,
            catalogs = catalogs,
            onPick = { voice ->
                onUpdateCharacter(
                    target.copy(
                        localVoiceName = voice.name,
                        localEnginePackage = voice.enginePackage,
                        localLocaleTag = voice.localeTag,
                        isUserCustomized = true
                    )
                )
                pickingFor = null
            },
            onDismiss = { pickingFor = null }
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
}

/**
 * Narrator and first-person setup.
 *
 * Two facts the engine cannot infer from the text and that change every attribution after
 * them: who is telling the story, and — for a novel written as "I said" — which name that
 * "I" belongs to. Without the second one, every first-person line is left to the narrator.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NarrativeSetupSection(
    config: CastNarrativeConfig,
    onSave: (CastNarrativeConfig) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var narratorGender by remember(config) { mutableStateOf(config.narratorGender) }
    var protagonistName by remember(config) { mutableStateOf(config.firstPersonProtagonistName) }
    var protagonistGender by remember(config) { mutableStateOf(config.firstPersonProtagonistGender) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text("Narrator setup", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = if (protagonistName.isBlank()) {
                        "Narrator voice, and the name behind a first-person \"I\""
                    } else {
                        "Narrator: ${narratorGender.name.lowercase()} · I is $protagonistName"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.testTag("narrator_setup_toggle")
            ) { Text(if (expanded) "Hide" else "Set up") }
        }

        if (expanded) {
            Text("Narrator voice", style = MaterialTheme.typography.labelLarge)
            GenderChips(selected = narratorGender) { narratorGender = it }

            Text("First-person protagonist (optional)", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(
                value = protagonistName,
                onValueChange = { protagonistName = it },
                singleLine = true,
                label = { Text("Name used for \"I\"") },
                placeholder = { Text("e.g. Wei Wuxian") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("narrator_protagonist_name")
            )
            if (protagonistName.isNotBlank()) {
                GenderChips(selected = protagonistGender) { protagonistGender = it }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onSave(
                            config.copy(
                                narratorGender = narratorGender,
                                firstPersonProtagonistName = protagonistName.trim(),
                                firstPersonProtagonistGender = if (protagonistName.isBlank()) {
                                    Gender.UNKNOWN
                                } else {
                                    protagonistGender
                                }
                            )
                        )
                        expanded = false
                    },
                    modifier = Modifier.testTag("narrator_setup_save")
                ) { Text("Save setup") }
                TextButton(onClick = {
                    narratorGender = config.narratorGender
                    protagonistName = config.firstPersonProtagonistName
                    protagonistGender = config.firstPersonProtagonistGender
                    expanded = false
                }) { Text("Cancel") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenderChips(selected: Gender, onSelect: (Gender) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            Gender.MALE to "Male",
            Gender.FEMALE to "Female",
            Gender.NEUTRAL to "Neutral"
        ).forEach { (value, label) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(label) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterCastRow(
    character: BookCharacterEntity,
    availableVoices: List<TtsVoiceOption>,
    onPickVoice: () -> Unit,
    onUpdate: (BookCharacterEntity) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    val isNarrator = character.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)
    val engineLabel = remember(character.localEnginePackage, availableVoices) {
        availableVoices.firstOrNull { it.enginePackage == character.localEnginePackage }?.engineLabel
            ?: character.localEnginePackage.substringAfterLast('.')
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = runCatching { Color(android.graphics.Color.parseColor(character.colorHex)) }
                        .getOrDefault(MaterialTheme.colorScheme.primary),
                    shape = CircleShape,
                    modifier = Modifier.size(10.dp)
                ) {}
                Text(
                    text = character.canonicalName,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 8.dp).weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (character.confidence < 0.9f && !isNarrator) {
                    Text(
                        text = "${(character.confidence * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onTest, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Hear this voice", modifier = Modifier.size(20.dp))
                }
                if (!isNarrator) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove ${character.canonicalName}", modifier = Modifier.size(18.dp))
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    CharacterVoiceCatalog.GENDER_MALE to "Male",
                    CharacterVoiceCatalog.GENDER_FEMALE to "Female",
                    CharacterVoiceCatalog.GENDER_NEUTRAL to "Neutral"
                ).forEach { (value, label) ->
                    FilterChip(
                        selected = character.gender.equals(value, ignoreCase = true),
                        onClick = { onUpdate(character.copy(gender = value, isUserCustomized = true)) },
                        label = { Text(label) }
                    )
                }
            }

            OutlinedButton(
                onClick = onPickVoice,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pick_local_voice_${character.id}")
            ) {
                Column(horizontalAlignment = Alignment.Start, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Local voice" + if (engineLabel.isNotBlank()) " · $engineLabel" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = character.localVoiceName.ifBlank {
                            "Automatic (${String.format(Locale.US, "%.2fx", character.pitchOffset)})"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Speed, not pitch. Two voices from the same engine differ far more by rate than
            // by pitch, and a rate offset is what a reader actually hears as "this one talks
            // faster". The pitch offset is still honoured at playback and export; it is just
            // no longer the slider offered here.
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Speed",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = String.format(Locale.US, "%.2fx", character.rateOffset),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Slider(
                    value = character.rateOffset.coerceIn(0.70f, 1.40f),
                    onValueChange = { next ->
                        onUpdate(character.copy(rateOffset = next, isUserCustomized = true))
                    },
                    valueRange = 0.70f..1.40f,
                    modifier = Modifier.testTag("character_speed_${character.id}")
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalVoicePickerDialog(
    character: BookCharacterEntity,
    availableVoices: List<TtsVoiceOption>,
    catalogs: List<TtsEngineCatalog>,
    onPick: (TtsVoiceOption) -> Unit,
    onDismiss: () -> Unit
) {
    // The engine list is built from the catalog first and only then from the voices.
    // Building it from voices alone is why an engine whose voices all need the network,
    // or one that failed to start, disappeared from this dialog as if it were not
    // installed: it had no surviving voices to be named by.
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
    // Engines first, then voices by language, which is the order the review asked for:
    // "is my engine here?" is the first question, "which voice?" the second.
    val byLanguage = remember(visible) {
        visible.groupBy { it.localeTag.ifBlank { "und" } }
    }
    val activeCatalog = remember(catalogs, engineFilter) {
        catalogs.firstOrNull { it.enginePackage == engineFilter }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Voice · ${character.canonicalName}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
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

                // Why a chosen engine shows nothing. Silence used to be the only signal.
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
                                text = runCatching { java.util.Locale.forLanguageTag(localeTag).displayName }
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
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        voice.name.ifBlank { "Engine default" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1
                                    )
                                    Text(
                                        // A network voice is labelled, not hidden. Android engines
                                        // that only offer online voices still work, and the
                                        // reader deserves to know why a line may pause.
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
private fun AddCharacterDialog(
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
                    singleLine = true
                )
                OutlinedTextField(
                    value = tone,
                    onValueChange = { tone = it },
                    label = { Text("Tone (optional)") },
                    placeholder = { Text("e.g. calm, dry") },
                    singleLine = true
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
