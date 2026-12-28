package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.overlay.FloatingOverlayController
import com.example.epub.EpubParser
import com.example.export.ExportChaptersActivity
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsPlaybackState
import com.example.tts.TtsSourceType
import com.example.tts.TtsStateHolder
import com.example.ui.components.TtsControlsModalSheet
import com.example.ui.components.TtsDockedBar
import kotlinx.coroutines.launch

/**
 * Pure state resolver for Quick Listen's docked bar (C4).
 *
 * - Stopped / inactive sessions never leak stale EPUB titles or progress into Quick Listen;
 *   they present neutral scratchpad context ("Ready to Speak" or clip title, zero progress).
 * - Genuinely active SCRATCHPAD and BOOK sessions retain real live state and ownership.
 */
internal fun resolveQuickListenDockState(
    globalState: TtsPlaybackState,
    scratchpadTitle: String
): TtsPlaybackState {
    if (globalState.isActive &&
        (globalState.sourceType == TtsSourceType.SCRATCHPAD ||
            globalState.sourceType == TtsSourceType.BOOK)
    ) {
        return globalState
    }
    return globalState.clearedForInactiveSession().copy(
        bookTitle = scratchpadTitle.ifBlank { "Ready to Speak" }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasteAndSpeakScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Quick Listen always draws its docked TTS bar, so the floating bubble stands down for
    // the whole time this screen is on top.
    DisposableEffect(Unit) {
        FloatingOverlayController.setPlayerSurface("quick_listen_docked_bar", true)
        onDispose { FloatingOverlayController.setPlayerSurface("quick_listen_docked_bar", false) }
    }
    val app = context.applicationContext as LexiVoiceApplication
    val prefsRepo = app.preferencesRepository
    val scope = rememberCoroutineScope()

    val savedTitle by prefsRepo.scratchpadTitle.collectAsStateWithLifecycle(initialValue = "Quick Read")
    val savedText by prefsRepo.scratchpadText.collectAsStateWithLifecycle(initialValue = "")
    val ttsState by TtsStateHolder.state.collectAsStateWithLifecycle()

    var title by remember(savedTitle) { mutableStateOf(savedTitle) }
    var text by remember(savedText) { mutableStateOf(savedText) }
    var readAlongMode by remember { mutableStateOf(false) }
    var showTtsSheet by remember { mutableStateOf(false) }
    // The title only matters for the exported file and the player's label, so it sits
    // behind a collapsed row instead of above the text looking mandatory (8.10).
    var showClipDetails by remember { mutableStateOf(false) }

    val parsedChapter = remember(title, text) {
        EpubParser.parsePlainTextToChapter(title.ifBlank { "Quick Read" }, text)
    }
    val listState = rememberLazyListState()

    val isSpeakingScratchpad = ttsState.isActive && ttsState.sourceType == TtsSourceType.SCRATCHPAD
    val isActiveBookTransport = ttsState.isActive && ttsState.sourceType == TtsSourceType.BOOK
    val dockTtsState = remember(ttsState, title) {
        resolveQuickListenDockState(ttsState, title)
    }

    LaunchedEffect(Unit) {
        if (isSpeakingScratchpad) {
            readAlongMode = true
        }
    }

    LaunchedEffect(ttsState.sentenceIndex, isSpeakingScratchpad, readAlongMode, parsedChapter.paragraphs.size) {
        if (isSpeakingScratchpad && readAlongMode) {
            val activePara = ttsState.currentParagraphIndex
            if (activePara in parsedChapter.paragraphs.indices) {
                listState.animateScrollToItem(activePara)
            }
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.statusBarsPadding(),
                title = { Text("Quick Listen") },
                actions = {
                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) {
                                text = clip
                                scope.launch { prefsRepo.saveScratchpad(title, clip) }
                            }
                        },
                        modifier = Modifier.testTag("scratchpad_paste_button")
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = "Paste from Clipboard")
                    }

                    IconButton(
                        onClick = {
                            text = ""
                            readAlongMode = false
                            scope.launch { prefsRepo.saveScratchpad(title, "") }
                        },
                        modifier = Modifier.testTag("scratchpad_clear_button")
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Clear Text")
                    }

                }
            )
        },
        bottomBar = {
            Column(modifier = Modifier.navigationBarsPadding()) {
                if (isActiveBookTransport) {
                    Text(
                        text = "Playing book: ${ttsState.bookTitle.ifBlank { "Current book" }} · Tap Read aloud to switch to Quick Listen",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("scratchpad_active_book_label")
                    )
                }
                TtsDockedBar(
                    ttsState = dockTtsState,
                    onOpenControlsSheet = { showTtsSheet = true },
                    onPlayClick = {
                        when {
                            isSpeakingScratchpad || isActiveBookTransport -> {
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
                            }
                            text.isNotBlank() -> {
                                readAlongMode = true
                                scope.launch { prefsRepo.saveScratchpad(title, text) }
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_PLAY_SCRATCHPAD) {
                                    putExtra(TtsPlaybackService.EXTRA_TITLE, title.ifBlank { "Quick Read" })
                                    putExtra(TtsPlaybackService.EXTRA_TEXT, text)
                                    putExtra(TtsPlaybackService.EXTRA_SENTENCE_INDEX, 0)
                                }
                            }
                        }
                    }
                )
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(
                        selected = !readAlongMode,
                        onClick = { readAlongMode = false },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        icon = { Icon(Icons.Default.Edit, contentDescription = null) }
                    ) {
                        Text("Edit")
                    }
                    SegmentedButton(
                        selected = readAlongMode,
                        onClick = { readAlongMode = true },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) }
                    ) {
                        Text("Read Along")
                    }
                }

                val wordCount = remember(text) {
                    text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
                }
                Text(
                    text = "$wordCount words",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(10.dp))

            if (!readAlongMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showClipDetails = !showClipDetails }
                        .testTag("scratchpad_clip_details_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (showClipDetails) Icons.Default.Edit else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Clip details",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = title.ifBlank { "Untitled clip" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (showClipDetails) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = title,
                        onValueChange = {
                            title = it
                            scope.launch { prefsRepo.saveScratchpad(it, text) }
                        },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("scratchpad_title_input")
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        scope.launch { prefsRepo.saveScratchpad(title, it) }
                    },
                    placeholder = {
                        Text("Paste articles, notes, or copied text here to listen aloud or export to audio file...")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("scratchpad_text_input")
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (text.isBlank()) return@Button
                            readAlongMode = true
                            scope.launch { prefsRepo.saveScratchpad(title, text) }
                            TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_PLAY_SCRATCHPAD) {
                                putExtra(TtsPlaybackService.EXTRA_TITLE, title.ifBlank { "Quick Read" })
                                putExtra(TtsPlaybackService.EXTRA_TEXT, text)
                                putExtra(TtsPlaybackService.EXTRA_SENTENCE_INDEX, 0)
                            }
                        },
                        enabled = text.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("scratchpad_speak_button")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Read aloud")
                    }
                    OutlinedButton(
                        onClick = {
                            if (text.isNotBlank()) {
                                ExportChaptersActivity.launchForScratchpad(context, title, text)
                            }
                        },
                        enabled = text.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("scratchpad_export_mp3_button")
                    ) {
                        Icon(Icons.Default.AudioFile, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Export MP3")
                    }
                }
                Spacer(Modifier.height(10.dp))
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(parsedChapter.paragraphs, key = { it.index }) { para ->
                        val activeGlobalIdx = if (isSpeakingScratchpad) ttsState.sentenceIndex else -1
                        val highlightBg = MaterialTheme.colorScheme.primaryContainer
                        val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer

                        val annotated = remember(para, activeGlobalIdx, highlightBg, highlightFg) {
                            buildAnnotatedString {
                                var cursor = 0
                                for (s in para.sentences) {
                                    if (s.startInParagraph > cursor) {
                                        append(para.text.substring(cursor, s.startInParagraph))
                                    }
                                    if (s.globalIndex == activeGlobalIdx) {
                                        withStyle(
                                            SpanStyle(
                                                background = highlightBg,
                                                color = highlightFg,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        ) {
                                            append(para.text.substring(s.startInParagraph, s.endInParagraph))
                                        }
                                    } else {
                                        append(para.text.substring(s.startInParagraph, s.endInParagraph))
                                    }
                                    cursor = s.endInParagraph
                                }
                                if (cursor < para.text.length) {
                                    append(para.text.substring(cursor))
                                }
                            }
                        }

                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val firstSentence = para.sentences.firstOrNull()?.globalIndex ?: 0
                                    TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_PLAY_SCRATCHPAD) {
                                        putExtra(TtsPlaybackService.EXTRA_TITLE, title.ifBlank { "Quick Read" })
                                        putExtra(TtsPlaybackService.EXTRA_TEXT, text)
                                        putExtra(TtsPlaybackService.EXTRA_SENTENCE_INDEX, firstSentence)
                                    }
                                }
                        )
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
}
