package com.example.ui.components

import com.example.ui.theme.chromeSpace

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.export.ExportStateHolder
import com.example.overlay.FloatingOverlayController
import com.example.overlay.FloatingOverlayState
import com.example.overlay.OverlayStyleHelper
import com.example.overlay.UnifiedOverlaySource
import com.example.tts.SleepTimerMode
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsPlaybackState
import com.example.tts.TtsSourceType
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

// ---- speed / pitch on the docked bar (Phase 15.1) -------------------------------
// Presets for the long-press cycle. Both lists stay inside the ranges the service
// already clamps to (rate 0.5–3.0, pitch 0.5–2.0), so a long press can never send a
// value the engine would silently drop.
private val SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
private val PITCH_PRESETS = listOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f)

/** Next preset after [current], wrapping. A value that is not a preset starts at the first. */
private fun nextPreset(current: Float, presets: List<Float>): Float {
    val i = presets.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
    return if (i < 0) presets.first() else presets[(i + 1) % presets.size]
}

/** "1.0" / "0.75" / "1.25" — two decimals at most, never a bare trailing dot. */
private fun formatTtsValue(v: Float): String {
    val s = String.format(Locale.US, "%.2f", v).trimEnd('0')
    return if (s.endsWith('.')) s + "0" else s
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TtsValueChip(
    label: String,
    testTag: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag(testTag)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun TtsDockedBar(
    ttsState: TtsPlaybackState,
    onOpenControlsSheet: () -> Unit,
    onPlayClick: () -> Unit,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            if (ttsState.isActive && ttsState.totalSentencesInChapter > 0) {
                LinearProgressIndicator(
                    progress = {
                        ((ttsState.sentenceIndex + 1).toFloat() / ttsState.totalSentencesInChapter.toFloat())
                            .coerceIn(0f, 1f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                )
                Spacer(Modifier.height(8.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val barContext = LocalContext.current
                val barApp = barContext.applicationContext as LexiVoiceApplication
                val barPrefs = barApp.preferencesRepository
                val barScope = rememberCoroutineScope()
                var showSpeedPopup by remember { mutableStateOf(false) }
                var showPitchPopup by remember { mutableStateOf(false) }

                // Same write path as the controls sheet: the service action changes the
                // engine now, the prefs write makes it survive leaving the reader. No new
                // preference keys (Phase 15.1).
                val writeRate: (Float) -> Unit = { rate ->
                    TtsPlaybackService.sendAction(barContext, TtsPlaybackService.ACTION_SET_RATE) {
                        putExtra(TtsPlaybackService.EXTRA_FLOAT, rate)
                    }
                    barScope.launch { barPrefs.updateTtsSettings { it.copy(speechRate = rate) } }
                }
                val writePitch: (Float) -> Unit = { pitch ->
                    TtsPlaybackService.sendAction(barContext, TtsPlaybackService.ACTION_SET_PITCH) {
                        putExtra(TtsPlaybackService.EXTRA_FLOAT, pitch)
                    }
                    barScope.launch { barPrefs.updateTtsSettings { it.copy(pitch = pitch) } }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ttsState.chapterTitle.ifBlank { ttsState.bookTitle.ifBlank { "Ready to Speak" } },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // The title keeps the tap-through to the controls sheet; the chips
                        // sit outside this so a chip press cannot also open the sheet.
                        modifier = Modifier.clickable { onOpenControlsSheet() }
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            TtsValueChip(
                                label = formatTtsValue(ttsState.speechRate) + "×",
                                testTag = "tts_speed_chip",
                                onClick = { showSpeedPopup = true },
                                onLongClick = { writeRate(nextPreset(ttsState.speechRate, SPEED_PRESETS)) }
                            )
                            DropdownMenu(
                                expanded = showSpeedPopup,
                                onDismissRequest = { showSpeedPopup = false }
                            ) {
                                Column(
                                    modifier = Modifier
                                        .width(220.dp)
                                        .padding(horizontal = 12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Speech rate", style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            text = formatTtsValue(ttsState.speechRate) + "×",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Slider(
                                        value = ttsState.speechRate,
                                        onValueChange = { writeRate(it) },
                                        valueRange = 0.5f..3.0f,
                                        modifier = Modifier.testTag("tts_speed_slider")
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Box {
                            TtsValueChip(
                                label = "Pitch " + formatTtsValue(ttsState.pitch),
                                testTag = "tts_pitch_chip",
                                onClick = { showPitchPopup = true },
                                onLongClick = { writePitch(nextPreset(ttsState.pitch, PITCH_PRESETS)) }
                            )
                            DropdownMenu(
                                expanded = showPitchPopup,
                                onDismissRequest = { showPitchPopup = false }
                            ) {
                                Column(
                                    modifier = Modifier
                                        .width(220.dp)
                                        .padding(horizontal = 12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Voice pitch", style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            text = formatTtsValue(ttsState.pitch),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Slider(
                                        value = ttsState.pitch,
                                        onValueChange = { writePitch(it) },
                                        valueRange = 0.5f..2.0f,
                                        // Not "tts_pitch_slider": the controls sheet already
                                        // uses that tag for its own pitch slider, and renaming
                                        // an existing tag is not allowed (Phase 15.1).
                                        modifier = Modifier.testTag("tts_bar_pitch_slider")
                                    )
                                }
                            }
                        }
                    }
                    val caption = buildString {
                        if (ttsState.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER) {
                            append("Sleep: Ch End")
                        } else if (ttsState.sleepTimerMode == SleepTimerMode.MINUTES) {
                            val mins = (ttsState.sleepRemainingMs / 60000L) + 1
                            append("Sleep: ${mins}m")
                        }
                        if (ttsState.selectedLocaleTag.isNotBlank()) {
                            if (isNotEmpty()) append(" • ")
                            append(ttsState.selectedLocaleTag)
                        }
                    }
                    if (caption.isNotEmpty()) {
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val ctx = LocalContext.current
                val compactBtnMod = if (onClose != null) Modifier.size(34.dp) else Modifier
                if (ttsState.sourceType == TtsSourceType.BOOK) {
                    IconButton(
                        onClick = { TtsPlaybackService.sendAction(ctx, TtsPlaybackService.ACTION_PREV_CHAPTER) },
                        modifier = compactBtnMod.testTag("tts_prev_chapter_button")
                    ) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Previous Chapter")
                    }
                }
                IconButton(
                    onClick = { TtsPlaybackService.sendAction(ctx, TtsPlaybackService.ACTION_PREV_SENTENCE) },
                    modifier = compactBtnMod.testTag("tts_prev_sentence_button")
                ) {
                    Icon(Icons.Default.FastRewind, contentDescription = "Previous Sentence")
                }

                FilledIconButton(
                    onClick = onPlayClick,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("tts_play_pause_button")
                ) {
                    Icon(
                        imageVector = if (ttsState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (ttsState.isPlaying) "Pause TTS" else "Play TTS"
                    )
                }

                IconButton(
                    onClick = { TtsPlaybackService.sendAction(ctx, TtsPlaybackService.ACTION_NEXT_SENTENCE) },
                    modifier = compactBtnMod.testTag("tts_next_sentence_button")
                ) {
                    Icon(Icons.Default.FastForward, contentDescription = "Next Sentence")
                }

                if (ttsState.sourceType == TtsSourceType.BOOK) {
                    IconButton(
                        onClick = { TtsPlaybackService.sendAction(ctx, TtsPlaybackService.ACTION_NEXT_CHAPTER) },
                        modifier = compactBtnMod.testTag("tts_next_chapter_button")
                    ) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next Chapter")
                    }
                }

                IconButton(
                    onClick = onOpenControlsSheet,
                    modifier = compactBtnMod.testTag("tts_open_settings_sheet_button")
                ) {
                    Icon(Icons.Default.Tune, contentDescription = "Engine, Language, Voice & Sleep Timer")
                }

                if (onClose != null) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("reader_close_audio_bar_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Stop and close TTS player"
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TtsControlsModalSheet(
    ttsState: TtsPlaybackState,
    onDismiss: () -> Unit,
    voiceOnly: Boolean = false
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val prefsRepo = app.preferencesRepository
    val scope = rememberCoroutineScope()

    var showEngineDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showVoiceDialog by remember { mutableStateOf(false) }
    var showExportTtsConflictDialog by remember { mutableStateOf(false) }
    var customMinutesInput by remember { mutableStateOf("20") }
    val overlayState by FloatingOverlayController.state.collectAsStateWithLifecycle()
    val exportProgress by ExportStateHolder.state.collectAsStateWithLifecycle()
    val canDrawOverlay = remember(overlayState.userEnabled) {
        Settings.canDrawOverlays(context)
    }

    // Filtered voices strictly matching the chosen Language / Locale
    val filteredVoices = remember(ttsState.availableVoices, ttsState.selectedLocaleTag) {
        val tag = ttsState.selectedLocaleTag
        if (tag.isBlank()) {
            ttsState.availableVoices
        } else {
            val exact = ttsState.availableVoices.filter { it.localeTag.equals(tag, ignoreCase = true) }
            if (exact.isNotEmpty()) exact
            else {
                val baseLang = tag.substringBefore('-').substringBefore('_')
                ttsState.availableVoices.filter {
                    it.localeTag.startsWith(baseLang, ignoreCase = true)
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = chromeSpace(12,20))
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = if (voiceOnly) "Narrator voice" else "Speech engine & playback controls",
                style = MaterialTheme.typography.titleLarge
            )
            if (exportProgress.isRunning) {
                Spacer(Modifier.height(chromeSpace(6,10)))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tts_sheet_export_warning_card")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = "Audio export running (${exportProgress.batchProgressPercent}%) — avoid playing TTS so both don't collide on the speech engine.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
            Spacer(Modifier.height(chromeSpace(8,14)))

            if (!voiceOnly) {
                // Transport row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_PREV_CHAPTER) }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Prev Chapter")
                    }
                    IconButton(onClick = { TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_PREV_SENTENCE) }) {
                        Icon(Icons.Default.FastRewind, contentDescription = "Back Sentence")
                    }
                    FilledIconButton(
                        onClick = {
                            if (exportProgress.isRunning && !ttsState.isPlaying) {
                                showExportTtsConflictDialog = true
                            } else {
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
                            }
                        },
                        modifier = Modifier.size(56.dp)
                    ) {
                        Icon(
                            if (ttsState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play or Pause"
                        )
                    }
                    IconButton(onClick = { TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_NEXT_SENTENCE) }) {
                        Icon(Icons.Default.FastForward, contentDescription = "Next Sentence")
                    }
                    IconButton(onClick = { TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_NEXT_CHAPTER) }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next Chapter")
                    }
                }

                Spacer(Modifier.height(chromeSpace(8,14)))
                HorizontalDivider()
                Spacer(Modifier.height(chromeSpace(8,14)))

                // Speech Rate
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Speech Rate", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = String.format(Locale.US, "%.2fx", ttsState.speechRate),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = ttsState.speechRate,
                    onValueChange = { rate ->
                        TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_RATE) {
                            putExtra(TtsPlaybackService.EXTRA_FLOAT, rate)
                        }
                        scope.launch { prefsRepo.updateTtsSettings { it.copy(speechRate = rate) } }
                    },
                    valueRange = 0.5f..3.0f,
                    modifier = Modifier.testTag("tts_rate_slider")
                )

                // Pitch
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Voice Pitch", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = String.format(Locale.US, "%.2fx", ttsState.pitch),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = ttsState.pitch,
                    onValueChange = { pitch ->
                        TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_PITCH) {
                            putExtra(TtsPlaybackService.EXTRA_FLOAT, pitch)
                        }
                        scope.launch { prefsRepo.updateTtsSettings { it.copy(pitch = pitch) } }
                    },
                    valueRange = 0.5f..2.0f,
                    modifier = Modifier.testTag("tts_pitch_slider")
                )

                Spacer(Modifier.height(chromeSpace(6,10)))
                HorizontalDivider()
                Spacer(Modifier.height(chromeSpace(6,12)))

            }

            // Step 1 -> Step 2 -> Step 3: Engine -> Language -> Voice Hierarchy
            Text("Speech engine", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            // A switched-off engine is still named here — the reader chose it, and the
            // Settings switch that turned it off lives elsewhere — but it is marked, so
            // the label never claims a silenced engine is the one narrating.
            val selectedEngine = ttsState.availableEngines
                .firstOrNull { it.packageName == ttsState.selectedEnginePackage }
            val selectedEngineLabel = when {
                selectedEngine == null ->
                    ttsState.selectedEnginePackage.ifBlank { "System Default TTS Engine" }
                !selectedEngine.isEnabled -> "${selectedEngine.label} (off)"
                else -> selectedEngine.label
            }
            OutlinedButton(
                onClick = {
                    TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_INIT_ENGINES)
                    showEngineDialog = true
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tts_select_engine_button")
            ) {
                Icon(Icons.Default.RecordVoiceOver, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(selectedEngineLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Spacer(Modifier.height(chromeSpace(6,10)))
            Text("Language / locale", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            val selectedLangLabel = ttsState.availableLanguages
                .firstOrNull { it.localeTag.equals(ttsState.selectedLocaleTag, ignoreCase = true) }
                ?.let { "${it.displayName} (${it.voiceCount} voices)" }
                ?: ttsState.selectedLocaleTag.ifBlank { "Choose Language" }
            OutlinedButton(
                onClick = { showLanguageDialog = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tts_select_language_button")
            ) {
                Icon(Icons.Default.Language, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(selectedLangLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Spacer(Modifier.height(chromeSpace(6,10)))
            Text("Voice (${filteredVoices.size} in selected language)", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            val voiceDisplay = filteredVoices
                .firstOrNull { it.name == ttsState.selectedVoiceName }
                ?.let { "${it.displayLocale} • ${it.name.takeLast(18)}" }
                ?: "Default Voice (${filteredVoices.size} available)"
            OutlinedButton(
                onClick = { showVoiceDialog = true },
                enabled = filteredVoices.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tts_select_voice_button")
            ) {
                Text(voiceDisplay, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            if (!voiceOnly) {
                Spacer(Modifier.height(chromeSpace(8,14)))
                HorizontalDivider()
                Spacer(Modifier.height(chromeSpace(8,14)))

                // Sleep Timer
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Bedtime, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Sleep Timer", style = MaterialTheme.typography.titleSmall)
                    if (ttsState.sleepTimerMode == SleepTimerMode.MINUTES) {
                        Spacer(Modifier.width(8.dp))
                        val mins = ttsState.sleepRemainingMs / 60000L
                        val secs = (ttsState.sleepRemainingMs % 60000L) / 1000L
                        Text(
                            text = String.format(Locale.US, "(%02d:%02d left)", mins, secs),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = ttsState.sleepTimerMode == SleepTimerMode.OFF,
                        onClick = {
                            TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_SLEEP_TIMER) {
                                putExtra(TtsPlaybackService.EXTRA_STRING, SleepTimerMode.OFF.name)
                            }
                        },
                        label = { Text("Off") }
                    )
                    FilterChip(
                        selected = ttsState.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER,
                        onClick = {
                            TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_SLEEP_TIMER) {
                                putExtra(TtsPlaybackService.EXTRA_STRING, SleepTimerMode.END_OF_CHAPTER.name)
                            }
                        },
                        label = { Text("End of Chapter") }
                    )
                    listOf(15, 30, 45).forEach { mins ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                customMinutesInput = mins.toString()
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_SLEEP_TIMER) {
                                    putExtra(TtsPlaybackService.EXTRA_STRING, SleepTimerMode.MINUTES.name)
                                    putExtra(TtsPlaybackService.EXTRA_INT, mins)
                                }
                            },
                            label = { Text("${mins}m") }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customMinutesInput,
                        onValueChange = { input ->
                            customMinutesInput = input.filter { it.isDigit() }.take(3)
                        },
                        label = { Text("Custom minutes") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sleep_timer_minutes_input")
                    )
                    Button(
                        onClick = {
                            val mins = customMinutesInput.toIntOrNull()?.coerceIn(1, 600) ?: 15
                            TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_SLEEP_TIMER) {
                                putExtra(TtsPlaybackService.EXTRA_STRING, SleepTimerMode.MINUTES.name)
                                putExtra(TtsPlaybackService.EXTRA_INT, mins)
                            }
                        },
                        modifier = Modifier.testTag("sleep_timer_set_button")
                    ) {
                        Text("Set Timer")
                    }
                }

                Spacer(Modifier.height(chromeSpace(8,14)))
                HorizontalDivider()
                Spacer(Modifier.height(chromeSpace(8,14)))

                // Compact Floating Overlay Mode
                Text("Compact Floating Overlay", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Two different jobs, kept apart (9.2, bug 3):
                    //  - the Settings switch decides whether the feature exists at all;
                    //  - this button hides it for now, and cannot contradict that switch.
                    // Before, this button flipped the same flag Settings owned, which is how a
                    // user could turn the feature on in Settings and still get nothing.
                    val hiddenForNow = overlayState.isTemporarilyHidden
                    Button(
                        onClick = {
                            if (!overlayState.masterEnabled) {
                                // Explicit user action in the surface that shows the bar, so
                                // turning it on here is the same as turning it on in Settings.
                                FloatingOverlayController.setVisible(context, true)
                            } else {
                                FloatingOverlayController.setTemporarilyHidden(!hiddenForNow)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("toggle_floating_popup_button")
                    ) {
                        Icon(Icons.Default.PictureInPictureAlt, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                !overlayState.masterEnabled -> "Show Floating Bar"
                                hiddenForNow -> "Show Floating Bar"
                                else -> "Hide Floating Bar"
                            }
                        )
                    }

                    if (!canDrawOverlay) {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            }
                        ) {
                            Text("Allow Overlay")
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(16.dp))
                LexiPrimaryButton("Done", onDismiss, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    // Step 1 Dialog: Engine
    if (showEngineDialog) {
        AlertDialog(
            onDismissRequest = { showEngineDialog = false },
            title = { Text("Select TTS Engine") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    // Only engines that can narrate are offered here. Disabled ones stay
                    // visible in Settings, where their switch lives, and out of voice
                    // selection, which is the one place a silent engine would be a trap.
                    items(ttsState.availableEngines.filter { it.isEnabled }, key = { it.packageName }) { engine ->
                        val selected = engine.packageName == ttsState.selectedEnginePackage
                        LexiChoiceRow(
                            title = engine.label,
                            detail = engine.packageName,
                            selected = selected,
                            modifier = Modifier.padding(vertical = 3.dp),
                            onClick = {
                                showEngineDialog = false
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_ENGINE) {
                                    putExtra(TtsPlaybackService.EXTRA_STRING, engine.packageName)
                                }
                                scope.launch {
                                    prefsRepo.updateTtsSettings {
                                        it.copy(enginePackage = engine.packageName, voiceName = "", localeTag = "")
                                    }
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showEngineDialog = false }) { Text("Close") }
            }
        )
    }

    // Step 2 Dialog: Scrollable Language / Locale Picker (Device default + English pinned at top)
    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text("Select Language") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(ttsState.availableLanguages, key = { it.localeTag }) { lang ->
                        val selected = lang.localeTag.equals(ttsState.selectedLocaleTag, ignoreCase = true)
                        LexiChoiceRow(
                            title = lang.displayName,
                            detail = "${lang.localeTag} · ${lang.voiceCount} voice(s)",
                            selected = selected,
                            modifier = Modifier.padding(vertical = 3.dp),
                            onClick = {
                                showLanguageDialog = false
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_LANGUAGE) {
                                    putExtra(TtsPlaybackService.EXTRA_LOCALE, lang.localeTag)
                                }
                                scope.launch {
                                    prefsRepo.updateTtsSettings {
                                        it.copy(localeTag = lang.localeTag, voiceName = "")
                                    }
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) { Text("Close") }
            }
        )
    }

    // Step 3 Dialog: Scrollable Voice Picker strictly filtered to selected Language
    if (showVoiceDialog) {
        AlertDialog(
            onDismissRequest = { showVoiceDialog = false },
            title = { Text("Select Voice (${ttsState.selectedLocaleTag})") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(filteredVoices, key = { it.name }) { voice ->
                        val selected = voice.name == ttsState.selectedVoiceName
                        LexiChoiceRow(
                            title = voice.name,
                            detail = "${voice.displayLocale} · " + if (voice.isNetworkRequired) "Network voice" else "Offline local voice",
                            selected = selected,
                            modifier = Modifier.padding(vertical = 3.dp),
                            onClick = {
                                showVoiceDialog = false
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_SET_VOICE) {
                                    putExtra(TtsPlaybackService.EXTRA_STRING, voice.name)
                                    putExtra(TtsPlaybackService.EXTRA_LOCALE, voice.localeTag)
                                }
                                scope.launch {
                                    prefsRepo.updateTtsSettings {
                                        it.copy(voiceName = voice.name, localeTag = voice.localeTag)
                                    }
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVoiceDialog = false }) { Text("Close") }
            }
        )
    }

    if (showExportTtsConflictDialog) {
        AlertDialog(
            onDismissRequest = { showExportTtsConflictDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Audio Export in Progress") },
            text = {
                Text(
                    "Background audio export and live TTS playback share the Android TextToSpeech engine. " +
                        "Starting TTS now may degrade exported audio quality or skip sentences."
                )
            },
            confirmButton = {
                TextButton(onClick = { showExportTtsConflictDialog = false }) {
                    Text("Wait for Export")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showExportTtsConflictDialog = false
                        TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
                    }
                ) {
                    Text("Play Anyway")
                }
            }
        )
    }
}

/**
 * Compact T2S-style in-app floating overlay fallback when SYSTEM_ALERT_WINDOW is not granted:
 * Universal across live TTS and Audiobook playback, supports custom background/border colors,
 * draggable 48dp circular Bubble Minimize mode, clickable 2-line sentence preview (12sp)
 * that jumps to Reader or Synced Audiobook Read-Along, Minimize + Close, and 36dp controls.
 */
@Composable
fun InAppFloatingTtsPopup(
    overlayState: FloatingOverlayState,
    onTapSentence: (FloatingOverlayState) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // The original precedence, restored: the system bubble is the player whenever Android
    // lets it draw, and this popup is the fallback for a device without that permission.
    // With the permission granted the bubble floats over LexiVoice too, so mounting this
    // one as well would put two players on the screen.
    val context = LocalContext.current
    if (Settings.canDrawOverlays(context)) return
    // Nothing to play means nothing to show: without this the popup mounted a placeholder
    // card ("Open an EPUB or Audiobook to play") on every screen and sat on their headers
    // (Phase 10, bug 2). A paused session still resolves to a source, so pausing keeps the
    // popup; only a stop takes it away.
    if (!overlayState.userEnabled) return
    if (overlayState.activeSource == UnifiedOverlaySource.NONE) return
    // One transport per screen: a screen drawing its own docked bar or full player holds
    // this flag, and the fallback stays down while it does.
    if (overlayState.playerSurfaceActive) return

    val resolvedColors = remember(overlayState.appearanceSettings) {
        OverlayStyleHelper.resolveColors(overlayState.appearanceSettings)
    }
    val bgColor = Color(resolvedColors.backgroundArgb)
    val borderStroke = if (resolvedColors.borderWidthDp > 0) {
        BorderStroke(resolvedColors.borderWidthDp.dp, Color(resolvedColors.borderArgb))
    } else null
    val primaryTextColor = Color(resolvedColors.primaryTextArgb)
    val secondaryIconColor = Color(resolvedColors.secondaryIconArgb)

    // Seeded from the controller, not from a constant: the position outlives this
    // composition, so leaving the screen and coming back puts the popup where it was left.
    // The offsets are measured from the top-left of the screen, the way the original popup
    // placed itself (24, 140), and not from a bottom-end anchor — an anchored popup lands on
    // top of the docked mini bar, which is the one place it must never start.
    // A position saved in landscape can be off-screen in portrait, so it is clamped to the
    // current bounds on the way in.
    val screenCfg = LocalConfiguration.current
    val screenDensity = LocalDensity.current
    val maxOffsetX = with(screenDensity) { (screenCfg.screenWidthDp * 0.9f).dp.toPx() }
    val maxOffsetY = with(screenDensity) { (screenCfg.screenHeightDp * 0.85f).dp.toPx() }
    fun clampX(value: Float) = value.coerceIn(0f, maxOffsetX)
    fun clampY(value: Float) = value.coerceIn(0f, maxOffsetY)
    var offsetX by remember {
        mutableFloatStateOf(clampX(FloatingOverlayController.popupOffset(false).first))
    }
    var offsetY by remember {
        mutableFloatStateOf(clampY(FloatingOverlayController.popupOffset(false).second))
    }
    var bubbleOffsetX by remember {
        mutableFloatStateOf(clampX(FloatingOverlayController.popupOffset(true).first))
    }
    var bubbleOffsetY by remember {
        mutableFloatStateOf(clampY(FloatingOverlayController.popupOffset(true).second))
    }

    if (overlayState.isTemporarilyHidden) {
        Box(
            modifier = modifier
                .offset { IntOffset(bubbleOffsetX.roundToInt(), bubbleOffsetY.roundToInt()) }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragEnd = {
                            FloatingOverlayController.setPopupOffset(bubbleOffsetX, bubbleOffsetY, true)
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        bubbleOffsetX += dragAmount.x
                        bubbleOffsetY += dragAmount.y
                    }
                }
        ) {
            Surface(
                color = bgColor,
                shape = CircleShape,
                border = borderStroke,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .size(48.dp)
                    .clickable {
                        FloatingOverlayController.setTemporarilyHidden(false)
                    }
                    .testTag("floating_popup_restore_tab")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (overlayState.isPlaying) Icons.Default.GraphicEq else Icons.Rounded.PlayArrow,
                        contentDescription = "Expand floating playback bubble",
                        tint = primaryTextColor,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    } else {
        Box(
            modifier = modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragEnd = {
                            FloatingOverlayController.setPopupOffset(offsetX, offsetY, false)
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        offsetX += dragAmount.x
                        offsetY += dragAmount.y
                    }
                }
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = bgColor,
                border = borderStroke,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .width(260.dp)
                    .testTag("in_app_floating_tts_popup")
            ) {
                Column(modifier = Modifier.padding(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val canJump = overlayState.activeSource != UnifiedOverlaySource.NONE
                        Text(
                            text = overlayState.displayText,
                            color = primaryTextColor,
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(4.dp))
                                .clickable(enabled = canJump) {
                                    onTapSentence(overlayState)
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                .testTag("floating_popup_sentence_text")
                        )
                        IconButton(
                            onClick = {
                                FloatingOverlayController.setTemporarilyHidden(true)
                            },
                            modifier = Modifier
                                .size(28.dp)
                                .testTag("floating_popup_temp_hide_button")
                        ) {
                            Icon(
                                Icons.Default.Remove,
                                contentDescription = "Minimize to floating bubble",
                                tint = secondaryIconColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                FloatingOverlayController.setVisible(context, false)
                            },
                            modifier = Modifier
                                .size(28.dp)
                                .testTag("floating_popup_close_button")
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Close overlay",
                                tint = secondaryIconColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // The overlay permission is what lets the bubble leave the app. Without
                    // it setVisibleInternal used to do nothing at all, so the feature failed
                    // silently (Phase 11A, bug 1). One prompt, where the player is.
                    if (!Settings.canDrawOverlays(context)) {
                        TextButton(
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("floating_popup_allow_overlay_button")
                        ) {
                            Text(
                                text = "Allow the bubble over other apps",
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryIconColor
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { FloatingOverlayController.skipPrevious(context) },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("floating_popup_back_button")
                        ) {
                            Icon(
                                Icons.Rounded.SkipPrevious,
                                contentDescription = "Previous",
                                tint = primaryTextColor,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .clickable {
                                    FloatingOverlayController.togglePlayPause(context)
                                }
                                .testTag("floating_popup_play_button")
                        ) {
                            Icon(
                                imageVector = if (overlayState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (overlayState.isPlaying) "Pause" else "Play",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                        IconButton(
                            onClick = { FloatingOverlayController.skipNext(context) },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("floating_popup_front_button")
                        ) {
                            Icon(
                                Icons.Rounded.SkipNext,
                                contentDescription = "Next",
                                tint = primaryTextColor,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
