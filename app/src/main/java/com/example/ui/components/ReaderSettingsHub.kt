package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderSettings
import kotlin.math.roundToInt

/** The four panels the reader's own settings hub opens. */
enum class ReaderSettingsPanel(val title: String, val subtitle: String) {
    VISUAL("Visual", "Theme, font, size, spacing, reading mode"),
    CONTROL("Control", "Page turn sound, volume keys, screen behaviour"),
    METADATA("Metadata", "Title, author and synopsis for the exported EPUB"),
    MISCELLANEOUS("Miscellaneous", "Status bar, keep awake")
}

/**
 * The reader's settings hub, opened from the three-dot menu and the headphones
 * area. Deliberately separate from the app's Settings screen: everything here is
 * about reading, and the metadata panel only affects an export, never the file on
 * disk or the library record.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSettingsHubSheet(
    onDismiss: () -> Unit,
    onOpenPanel: (ReaderSettingsPanel) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Display settings",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            ReaderSettingsPanel.entries.forEachIndexed { index, panel ->
                if (index != 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenPanel(panel) }
                        .padding(vertical = 12.dp)
                        .testTag("reader_settings_${panel.name.lowercase()}"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = when (panel) {
                            ReaderSettingsPanel.VISUAL -> Icons.Default.Palette
                            ReaderSettingsPanel.CONTROL -> Icons.Default.Tune
                            ReaderSettingsPanel.METADATA -> Icons.Default.Edit
                            ReaderSettingsPanel.MISCELLANEOUS -> Icons.Default.Settings
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(panel.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = panel.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        Icons.Default.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Reading mode and, when Paged is chosen, how a page turns.
 *
 * One composable, mounted in three places: the reader's control sheet, the reader's
 * settings hub, and the app-wide Settings screen. A mode is a preference, not a
 * per-session choice, so it has to be reachable without opening a book.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReadingModeSection(
    readerSettings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
    showVerticalLayoutToggle: Boolean = false,
    isNaturalVerticalChapter: Boolean = true,
    isFixedLayoutVertical: Boolean = false
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Reading Mode", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ReaderMode.entries.forEach { mode ->
                val selected = readerSettings.readingMode == mode
                FilterChip(
                    selected = selected,
                    onClick = { onUpdateSettings { it.copy(readingMode = mode) } },
                    label = { Text(mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("reading_mode_${mode.name.lowercase()}")
                )
            }
        }
        Text(
            text = if (readerSettings.readingMode == ReaderMode.PAGED) {
                "Pages turn with a gesture, the edge scrubber or the controls."
            } else {
                "One continuous column; chapters follow each other as you scroll."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (readerSettings.readingMode == ReaderMode.PAGED) {
            Text("Page Turn", style = MaterialTheme.typography.labelLarge)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PageTurnStyle.entries.forEach { style ->
                    FilterChip(
                        selected = readerSettings.pageTurnStyle == style,
                        onClick = { onUpdateSettings { it.copy(pageTurnStyle = style) } },
                        label = { Text(style.label) },
                        modifier = Modifier.testTag("page_turn_style_${style.name.lowercase()}")
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Speed ${readerSettings.pageTurnSpeedMs} ms",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
            }
            ReaderSettledSlider(
                value = readerSettings.pageTurnSpeedMs.toFloat(),
                onValueChange = { ms ->
                    onUpdateSettings { it.copy(pageTurnSpeedMs = ms.roundToInt().coerceIn(150, 600)) }
                },
                valueRange = 150f..600f,
                modifier = Modifier.testTag("page_turn_speed_slider")
            )
        }
        if (showVerticalLayoutToggle) {
            val verticalToggleEnabled = !isFixedLayoutVertical && isNaturalVerticalChapter
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Horizontal layout for vertical chapters",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = when {
                            isFixedLayoutVertical ->
                                "Fixed-layout vertical chapters keep their original layout."
                            readerSettings.horizontalForVerticalChapters ->
                                "Reflows vertical chapters horizontally by default. Turn off to read in original vertical columns."
                            else ->
                                "Using the chapter’s original vertical columns. Turn on to read horizontally."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = if (isFixedLayoutVertical) false else readerSettings.horizontalForVerticalChapters,
                    enabled = verticalToggleEnabled,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(horizontalForVerticalChapters = checked) }
                    },
                    modifier = Modifier.testTag("vertical_chapter_horizontal_toggle")
                )
            }
        }
    }
}

/** Screen-behaviour switches: everything that is not typography. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderControlSheet(
    readerSettings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onDismiss: () -> Unit,
    isNaturalVerticalChapter: Boolean = false,
    isFixedLayoutVertical: Boolean = false
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Control", style = MaterialTheme.typography.titleLarge)
            ReadingModeSection(
                readerSettings = readerSettings,
                onUpdateSettings = onUpdateSettings,
                showVerticalLayoutToggle = isNaturalVerticalChapter,
                isNaturalVerticalChapter = isNaturalVerticalChapter,
                isFixedLayoutVertical = isFixedLayoutVertical
            )
            HorizontalDivider()
            ReaderSwitchRow(
                title = "Volume keys turn pages",
                subtitle = "Use Volume Down / Up to turn pages or scroll while reading",
                checked = readerSettings.volumeKeysTurnPages,
                testTag = "reader_control_volume_keys",
                onCheckedChange = { checked ->
                    onUpdateSettings { it.copy(volumeKeysTurnPages = checked) }
                }
            )
            ReaderSwitchRow(
                title = "Page Turn Sound",
                subtitle = "A short paper rustle when a page turns",
                checked = readerSettings.pageTurnSound,
                testTag = "reader_control_page_turn_sound",
                onCheckedChange = { checked ->
                    onUpdateSettings { it.copy(pageTurnSound = checked) }
                }
            )
        }
    }
}

/** Status bar and screen-on, kept out of the typography panel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderMiscSheet(
    readerSettings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Miscellaneous", style = MaterialTheme.typography.titleLarge)
            ReaderSwitchRow(
                title = "Show System Notification Bar",
                subtitle = "Keep the status bar visible while reading. Off hides it for the page only.",
                checked = readerSettings.showSystemStatusBar,
                testTag = "reader_misc_status_bar",
                onCheckedChange = { checked ->
                    onUpdateSettings { it.copy(showSystemStatusBar = checked) }
                }
            )
            ReaderSwitchRow(
                title = "Keep Screen Awake",
                subtitle = "Stop the screen from sleeping while a book is open",
                checked = readerSettings.keepScreenAwake,
                testTag = "reader_misc_keep_awake",
                onCheckedChange = { checked ->
                    onUpdateSettings { it.copy(keepScreenAwake = checked) }
                }
            )
        }
    }
}

@Composable
internal fun ReaderSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
