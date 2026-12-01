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
import com.example.attribution.CastNarrativeConfig
import com.example.attribution.Gender
import com.example.data.db.BookCharacterEntity
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.TtsVoiceOption
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Character Voices: the cast of the book on screen, and the voice each one speaks in.
 *
 * Everything here is local. A voice is an engine, a voice name, a language and a pitch,
 * all from engines already installed on the phone, and the picker never offers one that
 * needs the network.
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
    multiVoiceEnabled: Boolean,
    /** Who narration is voicing right now, if anything is playing. */
    activeSpeakerName: String = "",
    isAnalyzing: Boolean,
    errorMessage: String,
    narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
    onToggleMultiVoice: (Boolean) -> Unit,
    onSaveNarrativeConfig: (CastNarrativeConfig) -> Unit = {},
    onAnalyzeChapter: () -> Unit,
    onAutoReassignVoices: () -> Unit,
    onUpdateCharacter: (BookCharacterEntity) -> Unit,
    onAddCharacter: (name: String, gender: String, archetype: String) -> Unit,
    onDeleteCharacter: (BookCharacterEntity) -> Unit,
    onTestVoice: (BookCharacterEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pickingFor by remember { mutableStateOf<BookCharacterEntity?>(null) }
    var addingCharacter by remember { mutableStateOf(false) }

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
                Text(
                    text = "A chapter is analysed when you ask. Until then it reads in the narrator's voice, and a saved analysis is reused every time after.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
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
    onPick: (TtsVoiceOption) -> Unit,
    onDismiss: () -> Unit
) {
    // Only engines that are actually installed can appear here, because the list is built
    // from the engines the device reported, and the pool already dropped network voices.
    val engines = remember(availableVoices) {
        availableVoices.map { it.enginePackage to it.engineLabel }.distinct()
    }
    var engineFilter by remember { mutableStateOf<String?>(null) }
    val visible = remember(availableVoices, engineFilter) {
        if (engineFilter == null) availableVoices
        else availableVoices.filter { it.enginePackage == engineFilter }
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
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(visible, key = { "${it.enginePackage}::${it.name}" }) { voice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(voice.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                Text(
                                    text = "${voice.displayLocale} · ${voice.engineLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = { onPick(voice) }) { Text("Use") }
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
