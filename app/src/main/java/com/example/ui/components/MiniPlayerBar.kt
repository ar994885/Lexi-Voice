package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audiobook.M4bPlaybackService
import com.example.overlay.FloatingOverlayController
import com.example.overlay.FloatingOverlayState
import com.example.overlay.UnifiedOverlaySource
import com.example.tts.TtsPlaybackService

sealed interface MiniPlayerOpenAction {
    data class OpenAudiobook(val audiobookId: Long) : MiniPlayerOpenAction
    data class OpenReader(
        val bookId: Long,
        val chapterIndex: Int,
        val sentenceIndex: Int
    ) : MiniPlayerOpenAction
    data object OpenQuickListen : MiniPlayerOpenAction
    data object None : MiniPlayerOpenAction
}

fun resolveMiniPlayerOpenAction(snapshot: FloatingOverlayState): MiniPlayerOpenAction =
    when (snapshot.activeSource) {
        UnifiedOverlaySource.AUDIOBOOK ->
            if (snapshot.audiobookId > 0L) {
                MiniPlayerOpenAction.OpenAudiobook(snapshot.audiobookId)
            } else {
                MiniPlayerOpenAction.None
            }
        UnifiedOverlaySource.TTS ->
            if (snapshot.bookId > 0L) {
                MiniPlayerOpenAction.OpenReader(
                    bookId = snapshot.bookId,
                    chapterIndex = snapshot.chapterIndex.coerceAtLeast(0),
                    sentenceIndex = snapshot.sentenceIndex.coerceAtLeast(0)
                )
            } else {
                MiniPlayerOpenAction.OpenQuickListen
            }
        UnifiedOverlaySource.NONE -> MiniPlayerOpenAction.None
    }

/**
 * S18 — the in-app mini bar.
 *
 * One surface for both kinds of playback, driven by [FloatingOverlayController]'s state,
 * which already resolves a single active source (TTS or audiobook, playing first). Using
 * the same state the system bubble uses is what makes "only one player surface" true by
 * construction: starting TTS or an audiobook replaces the bar's source, it never stacks a
 * second bar.
 *
 * 56 dp, pinned above the bottom navigation. Tap returns to the source (the player for an
 * audiobook, the reader at the live sentence for book TTS, or Quick Listen for scratchpad
 * TTS); close stops that source, which is what makes the bar go away.
 *
 * The reader does not mount this bar — it already has its own docked player with the
 * expand-into-controls chevron, and stacking both would break the same rule.
 */
@Composable
fun MiniPlayerBar(
    onOpen: (FloatingOverlayState) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val overlay by FloatingOverlayController.state.collectAsStateWithLifecycle()

    // Deliberately not gated on the floating-overlay setting: this bar is docked chrome,
    // part of the screen like the navigation bar, not a floating surface. That setting
    // governs the bubble over other apps and the floating popup, and its label says so.
    if (overlay.activeSource == UnifiedOverlaySource.NONE) return

    val isAudiobook = overlay.activeSource == UnifiedOverlaySource.AUDIOBOOK
    val title = overlay.subtitleText.ifBlank {
        if (isAudiobook) "Audiobook" else "Read aloud"
    }
    val subtitle = overlay.displayText.ifBlank {
        if (isAudiobook) "Ready to play" else "Ready to read"
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("mini_player")
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isAudiobook) Icons.Default.Headphones else Icons.AutoMirrored.Filled.MenuBook,
                    contentDescription = if (isAudiobook) "Audiobook" else "Read aloud",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            // Sample the live state at tap time so a rapid source switch
                            // cannot route using a stale frame snapshot.
                            val current = FloatingOverlayController.state.value
                            if (resolveMiniPlayerOpenAction(current) != MiniPlayerOpenAction.None) {
                                onOpen(current)
                            }
                        }
                        .testTag("mini_player_open")
                        .padding(vertical = 8.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    IconButton(
                        onClick = { FloatingOverlayController.togglePlayPause(context) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("mini_player_play_pause")
                    ) {
                        Icon(
                            imageVector = if (overlay.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (overlay.isPlaying) "Pause" else "Play",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            val current = FloatingOverlayController.state.value
                            if (current.activeSource == UnifiedOverlaySource.AUDIOBOOK) {
                                M4bPlaybackService.sendAction(context, M4bPlaybackService.ACTION_STOP)
                            } else if (current.activeSource == UnifiedOverlaySource.TTS) {
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_STOP)
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("mini_player_close")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Stop and close the player")
                    }
                }
            }
        }
    }
}
