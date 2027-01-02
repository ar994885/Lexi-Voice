package com.example.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.input.nestedscroll.nestedScroll

import androidx.compose.ui.platform.LocalDensity

import com.example.data.prefs.isBottomEdge

import com.example.data.prefs.AppUiDensity

import com.example.ui.theme.bottomToolbarPadding

import com.example.ui.theme.LocalAppUiDensity


import com.example.ui.theme.chromeSpace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FormatAlignJustify
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.TabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import com.example.data.db.BookmarkEntity
import com.example.data.prefs.ReaderFontFamily
import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.ReaderTextAlign
import com.example.epub.EpubParser
import com.example.tts.TtsPlaybackState
import com.example.ui.theme.ReaderThemeMode
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ReaderAppearanceBottomBar(
    readerSettings: ReaderSettings,
    currentChapterIndex: Int,
    totalChapters: Int,
    currentPage: Int,
    totalPages: Int,
    isTtsActive: Boolean,
    /** Chapter number to show when the list holds front matter and continuation documents. */
    chapterNumberOverride: Int? = null,
    chapterTotalOverride: Int? = null,
    /** The open document is front matter: it has no chapter number at all. */
    isFrontMatterChapter: Boolean = false,
    onSelectChapter: (Int) -> Unit,
    onJumpToPage: (Int) -> Unit,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onOpenTypographySheet: () -> Unit,
    onReadAloudClick: () -> Unit = {},
    onOpenMore: () -> Unit = {},
    modifier: Modifier = Modifier,
    onOpenContents: () -> Unit = {},
    onOpenThemes: () -> Unit = onOpenTypographySheet,
    showSeek:Boolean=true,
    customShortcuts:List<ReaderToolbarItem>?=null
) {
    if(!showSeek && customShortcuts?.isEmpty()==true)return
    val theme = readerSettings.themeMode
    val isCustom = theme == ReaderThemeMode.CUSTOM
    val effectiveChromeBg = remember(theme, readerSettings.customThemeBgHex) {
        if (isCustom) {
            runCatching { Color(android.graphics.Color.parseColor(readerSettings.customThemeBgHex)) }
                .getOrDefault(theme.chromeBg)
        } else theme.chromeBg
    }
    val effectiveText = remember(theme, readerSettings.customThemeTextHex) {
        if (isCustom) {
            runCatching { Color(android.graphics.Color.parseColor(readerSettings.customThemeTextHex)) }
                .getOrDefault(theme.text)
        } else theme.text
    }
    val isPaged = readerSettings.readingMode == ReaderMode.PAGED
    val scrubByPage = isPaged && totalPages > 1
    val chapterPercent = (
        (currentChapterIndex + 1).toFloat() / totalChapters.coerceAtLeast(1) * 100f
        ).roundToInt().coerceIn(0, 100)

    BoxWithConstraints(modifier.fillMaxWidth()) {
    val density = LocalAppUiDensity.current
    val fontScale = LocalDensity.current.fontScale
    val edgeCount = customShortcuts?.count { it.action.isBottomEdge() } ?: 0
    val middleCount = customShortcuts?.count { !it.action.isBottomEdge() } ?: 6
    val horizontalPadding = bottomToolbarPadding(maxWidth.value,middleCount,edgeCount,fontScale,
        density == AppUiDensity.COMPACT)
    Surface(
        tonalElevation = 0.dp,
        shadowElevation = 2.dp,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, effectiveText.copy(alpha = 0.18f)),
        color = effectiveChromeBg,
        contentColor = effectiveText,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding.outer.dp, vertical = chromeSpace(4,8))
            .testTag("reader_appearance_bottom_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding.inner.dp, vertical = chromeSpace(3,8)),
            verticalArrangement = Arrangement.spacedBy(chromeSpace(2,4))
        ) {
            // Row 1 — chapter slider with prev/next and one progress label (8.5.3).
            if(showSeek) Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { if (currentChapterIndex > 0) onSelectChapter(currentChapterIndex - 1) },
                    enabled = currentChapterIndex > 0,
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("reader_prev_chapter_button")
                ) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "Previous chapter")
                }

                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val shownNumber = chapterNumberOverride ?: (currentChapterIndex + 1)
                    val shownTotal = chapterTotalOverride ?: totalChapters.coerceAtLeast(1)
                    val head = if (isFrontMatterChapter) {
                        "Front matter"
                    } else {
                        "Chapter $shownNumber of ${shownTotal.coerceAtLeast(1)}"
                    }
                    val progressLabel = if (scrubByPage) {
                        "$head · $chapterPercent% · Page ${currentPage + 1}/${totalPages.coerceAtLeast(1)}"
                    } else {
                        "$head · $chapterPercent%"
                    }
                    Text(
                        text = progressLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = theme.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("reader_progress_label")
                    )

                    // reader_progress_slider appears in both branches below on
                    // purpose: they are mutually exclusive, so only one is ever composed.
                    if (scrubByPage) {
                        var dragPage by remember(currentPage, totalPages) { mutableFloatStateOf(currentPage.toFloat()) }
                        Slider(
                            value = dragPage.coerceIn(0f, (totalPages - 1).coerceAtLeast(1).toFloat()),
                            onValueChange = { dragPage = it },
                            onValueChangeFinished = {
                                val target = dragPage.roundToInt().coerceIn(0, totalPages - 1)
                                if (target != currentPage) onJumpToPage(target)
                            },
                            valueRange = 0f..(totalPages - 1).coerceAtLeast(1).toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = theme.secondaryText.copy(alpha = 0.25f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(24.dp)
                                .testTag("reader_progress_slider")
                        )
                    } else if (totalChapters > 1) {
                        var dragChapter by remember(currentChapterIndex, totalChapters) {
                            mutableFloatStateOf(currentChapterIndex.toFloat())
                        }
                        Slider(
                            value = dragChapter.coerceIn(0f, (totalChapters - 1).toFloat()),
                            onValueChange = { dragChapter = it },
                            onValueChangeFinished = {
                                val target = dragChapter.roundToInt().coerceIn(0, totalChapters - 1)
                                if (target != currentChapterIndex) onSelectChapter(target)
                            },
                            valueRange = 0f..(totalChapters - 1).toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = theme.secondaryText.copy(alpha = 0.25f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(24.dp)
                                .testTag("reader_progress_slider")
                        )
                    }
                }

                IconButton(
                    onClick = { if (currentChapterIndex < totalChapters - 1) onSelectChapter(currentChapterIndex + 1) },
                    enabled = currentChapterIndex < totalChapters - 1,
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("reader_next_chapter_button")
                ) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Next chapter")
                }
            }

            // Six compact shortcuts in the existing LexiVoice capsule. All actions
            // enter the existing reader flows rather than starting duplicate players.
            if(customShortcuts!=null)ReaderBottomShortcuts(customShortcuts,effectiveText) else {
            val dark = if(isCustom) androidx.core.graphics.ColorUtils.calculateLuminance(
                effectiveChromeBg.toArgb()) < .42 else theme.isDark
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.SpaceEvenly) {
                ReaderBarShortcut(Icons.AutoMirrored.Filled.FormatListBulleted,"Contents",effectiveText,onOpenContents,Modifier.weight(1f),"reader_bottom_contents")
                ReaderBarShortcut(Icons.AutoMirrored.Filled.MenuBook,if(isPaged)"Paged" else "Flow",effectiveText,{
                    onUpdateSettings { it.copy(readingMode = if(it.readingMode==ReaderMode.PAGED)ReaderMode.SCROLL else ReaderMode.PAGED) }
                },Modifier.weight(1f),"reader_bottom_mode")
                ReaderBarShortcut(if(dark)Icons.Default.DarkMode else Icons.Default.BrightnessHigh,if(dark)"Night"else"Day",effectiveText,{
                    onUpdateSettings { current ->
                        val options=current.themeDecor
                        val preferred=if(dark)options.lastDayTheme else options.lastNightTheme
                        val candidate=runCatching{ReaderThemeMode.valueOf(preferred)}.getOrNull()
                        val candidateDark=if(candidate==ReaderThemeMode.CUSTOM)
                            runCatching{androidx.core.graphics.ColorUtils.calculateLuminance(android.graphics.Color.parseColor(current.customThemeBgHex))<.42}.getOrDefault(false)
                            else candidate?.isDark
                        val next=if(candidate!=null && candidateDark!=dark)candidate
                            else if(dark)ReaderThemeMode.WARM_SEPIA else ReaderThemeMode.DARK_SLATE
                        current.copy(themeMode=next,themeDecor=if(dark)options.copy(lastNightTheme=current.themeMode.name)
                            else options.copy(lastDayTheme=current.themeMode.name))
                    }
                },Modifier.weight(1f),"reader_bottom_day_night")
                ReaderBarShortcut(Icons.Default.Palette,"Themes",effectiveText,onOpenThemes,Modifier.weight(1f),"reader_bottom_themes")
                ReaderBarShortcut(if(isTtsActive)Icons.Default.Pause else Icons.Default.Headphones,"Listen",effectiveText,onReadAloudClick,Modifier.weight(1f),"reader_bottom_read_aloud_toggle")
                ReaderBarShortcut(Icons.Default.Tune,"Options",effectiveText,onOpenTypographySheet,Modifier.weight(1f),"reader_bottom_appearance_sheet_button")
            }

            }
        }
    }
    }
}

@Composable
private fun ReaderBarShortcut(icon:ImageVector,label:String,textColor:Color,onClick:()->Unit,modifier:Modifier,tag:String) {
    Column(modifier.heightIn(min=52.dp).clip(RoundedCornerShape(12.dp))
        .clickable(role=androidx.compose.ui.semantics.Role.Button,onClick=onClick).testTag(tag)
        .padding(vertical=5.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
        Icon(icon,contentDescription=null,tint=textColor,modifier=Modifier.size(21.dp))
        Spacer(Modifier.height(3.dp))
        Text(label,style=MaterialTheme.typography.labelSmall,color=textColor,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}


@Composable
fun ReaderAudioPlayerDockedBar(
    ttsState: TtsPlaybackState,
    onOpenControlsSheet: () -> Unit,
    onPlayClick: () -> Unit,
    onStopAndClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    TtsDockedBar(
        ttsState = ttsState,
        onOpenControlsSheet = onOpenControlsSheet,
        onPlayClick = onPlayClick,
        onClose = onStopAndClose,
        modifier = modifier.fillMaxWidth()
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReaderTypographySheet(
    readerSettings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onOpenCustomCssDialog: () -> Unit,
    onOpenCustomThemeDialog: () -> Unit = {},
    onPickCustomFont: () -> Unit,
    importedFonts: List<String> = emptyList(),
    publisherFontInventory:com.example.epub.EpubPublisherFontInventory?=null,
    publisherFontLoading:Boolean=false,
    onScanPublisherFonts:()->Unit={},
    onSelectImportedFont: (String) -> Unit = {},
    onDeleteImportedFont: (String) -> Unit = {},
    onDismiss: () -> Unit,
    onExportMetadata: () -> Unit = {},
    onPickBackground: () -> Unit = {},
    onUseCoverBackground: (() -> Unit)? = null,
    backgroundImportRunning: Boolean = false,
    autoScrollActive: Boolean = false,
    onToggleAutoScroll: (Boolean) -> Unit = {},
    onOpenTts: () -> Unit = {},
    initialTab: Int = 0,
    onDiagnostics: () -> Unit = {},
    performanceHudEnabled: Boolean = false,
    onTogglePerformanceHud: () -> Unit = {},
    onCopyBenchmark: () -> Unit = {},
    onRunBenchmark: () -> Unit = {},
    onRunChapterTransitionBenchmark: () -> Unit = {},
    onExportReadingBackup: () -> Unit = {},
    onRestoreReadingBackup: () -> Unit = {},
    onCustomizeToolbars: () -> Unit = {},
    isNaturalVerticalChapter: Boolean = false,
    isFixedLayoutVertical: Boolean = false
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        val tabs = listOf("Visual", "Themes", "Status", "Focus", "Gestures", "Misc")
        var selected by remember(initialTab) { mutableStateOf(initialTab.coerceIn(0,5)) }
        val scrollStates = tabs.map { rememberScrollState() }
        // Consume leftover vertical scroll/fling deltas inside the tab body so scrolling or
        // overscrolling content never drags or dismisses the ModalBottomSheet. The drag handle,
        // Done button, and Back still dismiss normally; horizontal drags/sliders stay unaffected.
        val blockSheetVerticalDrag = remember {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                override fun onPostScroll(
                    consumed: androidx.compose.ui.geometry.Offset,
                    available: androidx.compose.ui.geometry.Offset,
                    source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
                ): androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset(0f, available.y)

                override suspend fun onPostFling(
                    consumed: androidx.compose.ui.unit.Velocity,
                    available: androidx.compose.ui.unit.Velocity
                ): androidx.compose.ui.unit.Velocity = androidx.compose.ui.unit.Velocity(0f, available.y)
            }
        }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.75f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Reader options", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Done") }
            }
            ScrollableTabRow(selectedTabIndex = selected, edgePadding = 8.dp) {
                tabs.forEachIndexed { index, title ->
                    Tab(selected = index == selected, onClick = { selected = index }, text = { Text(title) })
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(blockSheetVerticalDrag)
                    .verticalScroll(scrollStates[selected])
                    .padding(chromeSpace(12,20)),
                verticalArrangement = Arrangement.spacedBy(chromeSpace(8,14))
            ) {
                when (selected) {
                    0 -> {
                        ReaderSwitchRow("Use typography for this book", "Keep this book’s typography separate from global reader settings",
                            readerSettings.bookTypographyEnabled, "reader_book_typography") { enabled ->
                            onUpdateSettings { it.copy(bookTypographyEnabled = enabled) }
                        }
                        ReaderSwitchRow("EPUB default typography", "Use the original font, size, line-height and alignment as your base; reader geometry and custom CSS still apply.",
                            readerSettings.typography.publisherTypography, "type_publisher_default") { enabled ->
                            onUpdateSettings {
                                it.copy(
                                    typography = it.typography.copy(
                                        publisherTypography = enabled,
                                        originalOverrides = if (enabled) emptySet() else it.typography.originalOverrides
                                    )
                                )
                            }
                        }
                        if (readerSettings.typography.publisherTypography && !readerSettings.usePublisherStyling) {
                            Text(
                                text = "Book formatting is currently off in Display & Theme; turn it on to use EPUB defaults.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        // Mode and page-turn live at the top of the panel the reader opens most often.
                        // Switching does not reload the chapter: both surfaces restore from the same
                        // chapter-ratio, so the place survives the switch.
                        ReadingModeSection(
                            readerSettings = readerSettings,
                            onUpdateSettings = onUpdateSettings,
                            showVerticalLayoutToggle = isNaturalVerticalChapter,
                            isNaturalVerticalChapter = isNaturalVerticalChapter,
                            isFixedLayoutVertical = isFixedLayoutVertical
                        )
                        HorizontalDivider()

                        // Font Size Slider + Steppers (12sp..36sp)
                        val publisherBaseSizeUi =
                            readerSettings.usePublisherStyling && readerSettings.typography.publisherTypography
                        val publisherFontSizeActive = isPublisherFontSizeActive(readerSettings)
                        val fontSizeLabel = formatFontSizeLabel(readerSettings)
                        val savedSp = readerSettings.fontSizeSp.roundToInt()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            ) {
                                Text("Font Size", style = MaterialTheme.typography.titleSmall)
                                if (publisherBaseSizeUi) {
                                    Text(
                                        text = fontSizeLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("sheet_font_size_label")
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        onUpdateSettings {
                                            it.copy(
                                                fontSizeSp = (it.fontSizeSp - 1f).coerceIn(12f, 36f),
                                                typography = it.typography.copy(overrideTextSize = true)
                                                    .withExplicitOverride(com.example.data.prefs.TypographyOverrideField.TEXT_SIZE)
                                            )
                                        }
                                    },
                                    modifier = Modifier.testTag("sheet_font_minus")
                                ) {
                                    Icon(Icons.Default.Remove, contentDescription = "Decrease Font Size")
                                }
                                Text(
                                    text = "$savedSp sp",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (publisherFontSizeActive) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    modifier = if (!publisherBaseSizeUi) {
                                        Modifier.testTag("sheet_font_size_label")
                                    } else {
                                        Modifier
                                    }
                                )
                                IconButton(
                                    onClick = {
                                        onUpdateSettings {
                                            it.copy(
                                                fontSizeSp = (it.fontSizeSp + 1f).coerceIn(12f, 36f),
                                                typography = it.typography.copy(overrideTextSize = true)
                                                    .withExplicitOverride(com.example.data.prefs.TypographyOverrideField.TEXT_SIZE)
                                            )
                                        }
                                    },
                                    modifier = Modifier.testTag("sheet_font_plus")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Increase Font Size")
                                }
                            }
                        }
                        ReaderSettledSlider(
                            value = readerSettings.fontSizeSp.coerceIn(12f, 36f),
                            onValueChange = { sz ->
                                onUpdateSettings {
                                    it.copy(
                                        fontSizeSp = sz,
                                        typography = it.typography.copy(overrideTextSize = true)
                                            .withExplicitOverride(com.example.data.prefs.TypographyOverrideField.TEXT_SIZE)
                                    )
                                }
                            },
                            valueRange = 12f..36f,
                            modifier = Modifier.testTag("sheet_font_size_slider")
                        )

            // Font Family & Custom Font Picker Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Story font", style = MaterialTheme.typography.titleSmall)
                OutlinedButton(
                    onClick = onPickCustomFont,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("pick_custom_font_button")
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import font")
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReaderFontFamily.entries.forEach { family ->
                    FilterChip(
                        selected = readerSettings.fontFamily == family,
                        onClick = {
                            onUpdateSettings {
                                it.copy(
                                    fontFamily = family,
                                    typography = it.typography.withOverrideState(
                                        com.example.data.prefs.TypographyOverrideField.STORY_FONT,
                                        family != ReaderFontFamily.ORIGINAL
                                    )
                                )
                            }
                        },
                        leadingIcon = if (readerSettings.fontFamily == family) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        label = {
                            Text(
                                if (family == ReaderFontFamily.CUSTOM && readerSettings.customFontName.isNotBlank())
                                    readerSettings.customFontName
                                else family.label
                            )
                        },
                        modifier = Modifier.testTag("font_family_${family.name.lowercase()}")
                    )
                }
            }
            if (importedFonts.isNotEmpty()) {
                Text(
                    text = "Imported Font Files",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    importedFonts.forEach { fontName ->
                        val isActiveFont = readerSettings.fontFamily == ReaderFontFamily.CUSTOM &&
                            readerSettings.customFontName == fontName
                        FilterChip(
                            selected = isActiveFont,
                            onClick = { onSelectImportedFont(fontName) },
                            label = { Text(fontName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Delete $fontName",
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { onDeleteImportedFont(fontName) }
                                )
                            },
                            modifier = Modifier.testTag("imported_font_chip_$fontName")
                        )
                    }
                }
            }

            ReaderRoleFontControls(readerSettings, importedFonts, onUpdateSettings)
            ReaderPublisherFontControls(readerSettings,importedFonts,publisherFontInventory,publisherFontLoading,
                onScanPublisherFonts,onUpdateSettings)

            // Line Spacing (1.0x..2.2x)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Line Spacing", style = MaterialTheme.typography.titleSmall)
                Text(String.format(Locale.US, "%.2fx", readerSettings.lineSpacing), style = MaterialTheme.typography.labelLarge)
            }
            ReaderSettledSlider(
                value = readerSettings.lineSpacing.coerceIn(1.0f, 2.2f),
                onValueChange = { sp ->
                    onUpdateSettings {
                        it.copy(
                            lineSpacing = sp,
                            typography = it.typography.withExplicitOverride(com.example.data.prefs.TypographyOverrideField.LINE_SPACING)
                        )
                    }
                },
                valueRange = 1.0f..2.2f
            )

            // Paragraph Spacing (0.0em..2.0em)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Paragraph Spacing", style = MaterialTheme.typography.titleSmall)
                Text(String.format(Locale.US, "%.2f em", readerSettings.paragraphSpacingEm), style = MaterialTheme.typography.labelLarge)
            }
            ReaderSettledSlider(
                value = readerSettings.paragraphSpacingEm.coerceIn(0f, 2.0f),
                onValueChange = { ps ->
                    onUpdateSettings {
                        it.copy(
                            paragraphSpacingEm = ps,
                            typography = it.typography.copy(overrideParagraphSpacing = true)
                                .withExplicitOverride(com.example.data.prefs.TypographyOverrideField.PARAGRAPH_SPACING)
                        )
                    }
                },
                valueRange = 0.0f..2.0f
            )

            if (!readerSettings.typography.layout.independentMargins) {
            // Horizontal Margins (8dp..48dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Horizontal Margins", style = MaterialTheme.typography.titleSmall)
                Text("${readerSettings.horizontalMarginDp} dp", style = MaterialTheme.typography.labelLarge)
            }
            ReaderSettledSlider(
                value = readerSettings.horizontalMarginDp.toFloat().coerceIn(8f, 48f),
                onValueChange = { m -> onUpdateSettings { it.copy(horizontalMarginDp = m.roundToInt()) } },
                valueRange = 8f..48f
            )

            }
            ReaderLayoutOptionControls(readerSettings,onUpdateSettings)

            // Text Alignment
            Text("Text Alignment", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReaderTextAlign.entries.forEach { align ->
                    FilterChip(
                        selected = readerSettings.textAlign == align,
                        onClick = {
                            onUpdateSettings {
                                it.copy(
                                    textAlign = align,
                                    typography = it.typography.withOverrideState(
                                        com.example.data.prefs.TypographyOverrideField.TEXT_ALIGN,
                                        align != ReaderTextAlign.PUBLISHER
                                    )
                                )
                            }
                        },
                        leadingIcon = {
                            val icon = when (align) {
                                ReaderTextAlign.JUSTIFY -> Icons.Default.FormatAlignJustify
                                else -> Icons.AutoMirrored.Filled.FormatAlignLeft
                            }
                            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text(align.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }

            HorizontalDivider()

            ReaderAdvancedTypographyControls(readerSettings, onUpdateSettings)
            // Custom CSS Editor Button
            OutlinedButton(
                onClick = onOpenCustomCssDialog,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("reader_open_custom_css_button")
            ) {
                Icon(Icons.Default.Code, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                val hasCss = readerSettings.customCss.isNotBlank()
                Text(if (hasCss) "Edit Custom CSS (Active)" else "Custom CSS Editor")
            }
                    }
                    1 -> {
                        // Follow Original Book Styling toggle
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Column {
                                        Text(
                                            text = "Use the book's own formatting",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = "Keep EPUB CSS, embedded fonts, drop caps & tables while adapting theme colors",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = readerSettings.usePublisherStyling,
                        onCheckedChange = { checked ->
                            onUpdateSettings { it.copy(usePublisherStyling = checked) }
                        },
                        modifier = Modifier.testTag("reader_publisher_styling_switch")
                    )
                }
            }

            // Screen and system-bar behaviour, next to the other reading settings.



            HorizontalDivider()

            // Theme: the seven dots from the old bottom bar, as a 3x2 grid plus a
            // Custom row (8.6). The bottom bar keeps one Display control instead.
            Text("Theme", style = MaterialTheme.typography.titleSmall)
            ReaderThemeMode.entries.filter { it != ReaderThemeMode.CUSTOM }.chunked(3).forEach { rowModes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    rowModes.forEach { mode ->
                        val selected = readerSettings.themeMode == mode
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { onUpdateSettings { it.copy(themeMode = mode) } }
                                .padding(vertical = 10.dp)
                                .testTag("reader_theme_preset_${mode.name.lowercase()}")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(mode.background)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    repeat(3 - rowModes.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
            val customSelected = readerSettings.themeMode == ReaderThemeMode.CUSTOM
            OutlinedButton(
                onClick = { onUpdateSettings { it.copy(themeMode = ReaderThemeMode.CUSTOM) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reader_theme_preset_custom")
            ) {
                Text(if (customSelected) "Custom theme (selected)" else "Custom theme")
            }
            OutlinedButton(
                onClick = onOpenCustomThemeDialog,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reader_custom_theme_button")
            ) {
                Text("Edit custom theme colours")
            }
            ReaderThemeDecorControls(readerSettings, onUpdateSettings, onPickBackground, onUseCoverBackground, backgroundImportRunning)

                    }
                    2 -> {
                        OutlinedButton(onClick=onCustomizeToolbars,modifier=Modifier.fillMaxWidth().testTag("reader_options_toolbars")) {
                            Icon(Icons.Default.Tune,null)
                            Spacer(Modifier.width(8.dp))
                            Text("Customize top and bottom bars")
                        }
                        ReaderFooterControls(readerSettings.footer) { transform -> onUpdateSettings { it.copy(footer = transform(it.footer)) } }
                    }
                    3 -> {
                        ReaderFocusControls(readerSettings, onUpdateSettings, autoScrollActive, onToggleAutoScroll, onOpenTts)
                        HorizontalDivider()
                        // Screen Brightness
                        val isSystemBrightness = readerSettings.brightnessLevel < 0f
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSystemBrightness) Icons.Default.BrightnessAuto else Icons.Default.BrightnessHigh,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("Brightness", style = MaterialTheme.typography.titleSmall)
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = if (isSystemBrightness) "System" else "${(readerSettings.brightnessLevel * 100f).roundToInt()}%",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                FilterChip(
                                    selected = isSystemBrightness,
                                    onClick = {
                                        onUpdateSettings {
                                            it.copy(brightnessLevel = if (isSystemBrightness) 0.7f else -1f)
                                        }
                                    },
                                    label = { Text("Auto") }
                                )
                            }
                        }
                        ReaderSettledSlider(
                            value = if (isSystemBrightness) 0.7f else readerSettings.brightnessLevel.coerceIn(0.05f, 1.0f),
                            onValueChange = { b -> onUpdateSettings { it.copy(brightnessLevel = b) } },
                            valueRange = 0.05f..1.0f
                        )

                        ReaderSwitchRow("Keep Screen Awake", "Stop the screen from sleeping while a book is open",
                            readerSettings.keepScreenAwake, "reader_misc_keep_awake") { checked ->
                            onUpdateSettings { it.copy(keepScreenAwake = checked) }
                        }
                    }
                    4 -> {
                        ReaderSwitchRow("Volume keys turn pages", "Use Volume Down / Up to turn pages or scroll while reading",
                            readerSettings.volumeKeysTurnPages, "reader_control_volume_keys") { checked ->
                            onUpdateSettings { it.copy(volumeKeysTurnPages = checked) }
                        }
                        ReaderSwitchRow("Page Turn Sound", "A short paper rustle when a page turns",
                            readerSettings.pageTurnSound, "reader_control_page_turn_sound") { checked ->
                            onUpdateSettings { it.copy(pageTurnSound = checked) }
                        }
                        ReaderSwitchRow("Show System Notification Bar", "Keep the status bar visible while reading",
                            readerSettings.showSystemStatusBar, "reader_misc_status_bar") { checked ->
                            onUpdateSettings { it.copy(showSystemStatusBar = checked) }
                        }
                        HorizontalDivider()
                        ReaderGestureOptionsControls(readerSettings, onUpdateSettings)
                    }
                    5 -> {
                        Text("Reading backup", style = MaterialTheme.typography.titleMedium)
                        Text("Reading progress, bookmarks, notes, text and pronunciation rules, portable display options and book details. Original books, audio and custom assets are not included.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = onExportReadingBackup, modifier = Modifier.fillMaxWidth()
                            .testTag("reader_export_backup")) { Text("Export reading backup (.json)") }
                        OutlinedButton(onClick = onRestoreReadingBackup, modifier = Modifier.fillMaxWidth()
                            .testTag("reader_restore_backup")) { Text("Restore reading backup") }
                        HorizontalDivider()
                        Text("Reading files", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = onExportMetadata, modifier = Modifier.fillMaxWidth()) {
                            Text("Export edited EPUB / metadata")
                        }
                        HorizontalDivider()
                        Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = onDiagnostics, modifier = Modifier.fillMaxWidth()
                            .testTag("reader_diagnostics")) { Text("Diagnostics & recent exits") }
                        ReaderSwitchRow("Performance HUD", "Measure actual frame time while reading",
                            performanceHudEnabled, "reader_misc_performance") { onTogglePerformanceHud() }
                        OutlinedButton(onClick = onCopyBenchmark,modifier=Modifier.fillMaxWidth().testTag("reader_copy_frame_report")) {
                            Text("Copy frame report (JSON)")
                        }
                        OutlinedButton(
                            onClick = onRunBenchmark,
                            modifier = Modifier.fillMaxWidth().testTag("reader_run_benchmark")
                        ) {
                            Text("Run 7-mode benchmark")
                        }
                        OutlinedButton(
                            onClick = onRunChapterTransitionBenchmark,
                            modifier = Modifier.fillMaxWidth().testTag("reader_run_chapter_benchmark")
                        ) {
                            Text("Run chapter-load benchmark (7 modes, no edge animation)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CustomThemeCreatorDialog(
    initialBg: String,
    initialText: String,
    initialLink: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var bgHex by remember { mutableStateOf(initialBg) }
    var textHex by remember { mutableStateOf(initialText) }
    var linkHex by remember { mutableStateOf(initialLink) }

    val bgPresets = listOf("#FFFDF9", "#F7F1E3", "#FAF5E8", "#E6EFE2", "#1B1E24", "#000000")
    val textPresets = listOf("#171A21", "#2B2118", "#37474F", "#E6EAF0", "#D7DCE2", "#C9D1D9")
    val linkPresets = listOf("#1D60A6", "#8B4513", "#2E7D32", "#7C4DFF", "#8CC4FF", "#FFB74D")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Custom Theme") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = bgHex,
                    onValueChange = { bgHex = it },
                    label = { Text("Background Hex (e.g. #FFFDF9)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    bgPresets.forEach { hex ->
                        val c = remember(hex) { Color(android.graphics.Color.parseColor(hex)) }
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    width = if (bgHex.equals(hex, ignoreCase = true)) 2.5.dp else 1.dp,
                                    color = if (bgHex.equals(hex, ignoreCase = true)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape
                                )
                                .clickable { bgHex = hex }
                        )
                    }
                }
                OutlinedTextField(
                    value = textHex,
                    onValueChange = { textHex = it },
                    label = { Text("Text Color Hex (e.g. #171A21)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    textPresets.forEach { hex ->
                        val c = remember(hex) { Color(android.graphics.Color.parseColor(hex)) }
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    width = if (textHex.equals(hex, ignoreCase = true)) 2.5.dp else 1.dp,
                                    color = if (textHex.equals(hex, ignoreCase = true)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape
                                )
                                .clickable { textHex = hex }
                        )
                    }
                }
                OutlinedTextField(
                    value = linkHex,
                    onValueChange = { linkHex = it },
                    label = { Text("Link Color Hex (e.g. #1D60A6)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    linkPresets.forEach { hex ->
                        val c = remember(hex) { Color(android.graphics.Color.parseColor(hex)) }
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    width = if (linkHex.equals(hex, ignoreCase = true)) 2.5.dp else 1.dp,
                                    color = if (linkHex.equals(hex, ignoreCase = true)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape
                                )
                                .clickable { linkHex = hex }
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("Preview:", style = MaterialTheme.typography.labelMedium)
                val previewBg = runCatching { Color(android.graphics.Color.parseColor(bgHex.ifBlank { "#FFFDF9" })) }.getOrDefault(Color(0xFFFFFDF9))
                val previewText = runCatching { Color(android.graphics.Color.parseColor(textHex.ifBlank { "#171A21" })) }.getOrDefault(Color(0xFF171A21))
                val previewLink = runCatching { Color(android.graphics.Color.parseColor(linkHex.ifBlank { "#1D60A6" })) }.getOrDefault(Color(0xFF1D60A6))

                Surface(
                    color = previewBg,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, previewText.copy(alpha = 0.2f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Sample Heading", style = MaterialTheme.typography.titleMedium, color = previewText)
                        Spacer(Modifier.height(4.dp))
                        Text("This is how body text and links will look in your custom reading theme.", style = MaterialTheme.typography.bodyMedium, color = previewText)
                        Spacer(Modifier.height(4.dp))
                        Text("Sample Link", style = MaterialTheme.typography.bodyMedium, color = previewLink)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(bgHex, textHex, linkHex) },
                modifier = Modifier.testTag("custom_theme_save_button")
            ) {
                Text("Save & Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomCssEditorDialog(
    initialCss: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var draftCss by remember(initialCss) { mutableStateOf(initialCss) }

    val snippets = listOf(
        "Paragraph Indent" to "p {\n  text-indent: 1.5em;\n  margin-bottom: 0.35em;\n}",
        "Drop Caps" to "p:first-of-type::first-letter {\n  font-size: 2.8em;\n  float: left;\n  line-height: 0.9;\n  padding-right: 6px;\n  font-weight: bold;\n}",
        "Justify Text" to "p, li {\n  text-align: justify;\n  hyphens: auto;\n}",
        "Image Max-Width" to "img, svg {\n  max-width: 100% !important;\n  height: auto !important;\n}"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Code, contentDescription = null) },
        title = { Text("Custom book styling (advanced)") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Applied as high-priority styles on top of every chapter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Quick Snippets:", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    snippets.forEach { (label, snippet) ->
                        AssistChip(
                            onClick = {
                                draftCss = if (draftCss.isBlank()) snippet else "$draftCss\n\n$snippet"
                            },
                            label = { Text(label, maxLines = 1) }
                        )
                    }
                }
                OutlinedTextField(
                    value = draftCss,
                    onValueChange = { draftCss = it },
                    placeholder = { Text("/* e.g. p { text-indent: 1.5em; } */") },
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    ),
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_css_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(draftCss) },
                modifier = Modifier.testTag("custom_css_save_button")
            ) {
                Text("Save CSS")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (draftCss.isNotBlank()) {
                    TextButton(
                        onClick = { draftCss = "" },
                        modifier = Modifier.testTag("custom_css_clear_button")
                    ) {
                        Text("Clear")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextSelectionActionBar(
    selectedText: String,
    canReadFromHere: Boolean,
    onHighlightColor: (String) -> Unit,
    onAddNote: () -> Unit = {},
    onReadAloudFromHere: () -> Unit,
    onDefineSelection: () -> Unit,
    onAddPronunciationRule: () -> Unit,
    /** When set, the Edit button opens the Edited Terms editor instead. */
    onEditSelectedText: (() -> Unit)? = null,
    onCopySelection: () -> Unit = {},
    onSelectAll: () -> Unit = {},
    onShareSelection: () -> Unit = {},
    onShareChapter: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    defaultHighlightColor: String = "#FFEB3B"
) {
    val existingSwatches = listOf(
        "#FFEB3B" to "Yellow",
        "#A5D6A7" to "Green",
        "#90CAF9" to "Blue",
        "#F48FB1" to "Pink"
    )
    val selectedColor = com.example.data.prefs.readerColorHex(defaultHighlightColor) ?: "#FFEB3B"
    val defaultSwatch = existingSwatches.firstOrNull { it.first == selectedColor } ?: (selectedColor to "Default")
    val highlightSwatches = listOf(defaultSwatch) + existingSwatches.filterNot { it.first == selectedColor }
    var showMoreMenu by remember { mutableStateOf(false) }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 2.dp,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = modifier
            .widthIn(max = 360.dp)
            .testTag("reader_text_selection_bar")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(start = chromeSpace(4,8), end = 2.dp, top = 4.dp, bottom = 4.dp)
        ) {
            // Keep the action strip scrollable, but never scroll the overflow itself.
            // fill=false lets short strips wrap content instead of expanding to max width.
            Row(
                modifier = Modifier.weight(1f, fill = false)
                    .horizontalScroll(rememberScrollState())
                    .testTag("selection_scrollable_actions"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
            highlightSwatches.forEach { (hex, label) ->
                val swatchColor = remember(hex) { Color(android.graphics.Color.parseColor(hex)) }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable { onHighlightColor(hex) }
                        .testTag("highlight_color_${label.lowercase()}")
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), CircleShape)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .width(1.dp)
                    .height(20.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )

            if (canReadFromHere) {
                // Note sits next to Highlight, the way Moon+ orders its menu:
                // the colour swatches highlight, this one highlights and opens a note.
                TextButton(
                    onClick = onAddNote,
                    contentPadding = PaddingValues(horizontal = chromeSpace(6,8), vertical = 4.dp),
                    modifier = Modifier.testTag("selection_add_note_button")
                ) {
                    Text("Note", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }

                Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable { onReadAloudFromHere() }
            .padding(horizontal = 6.dp, vertical = 5.dp) // Total width = 27.dp (~2 letters wide)
            .testTag("selection_read_aloud_button")
    ) {
        Icon(
            imageVector = Icons.Default.PlayArrow,
            contentDescription = "Read from here",
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(15.dp)
        )
                    }
                
            }

            if (selectedText.length <= 280) {
                TextButton(
                    onClick = onDefineSelection,
                    contentPadding = PaddingValues(horizontal = chromeSpace(6,8), vertical = 4.dp),
                    modifier = Modifier.testTag("selection_define_button")
                ) {
                    Text("Define", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }

                TextButton(
                    onClick = onEditSelectedText ?: onAddPronunciationRule,
                    contentPadding = PaddingValues(horizontal = chromeSpace(6,8), vertical = 4.dp),
                    modifier = Modifier.testTag("reader_add_rule_from_selection_button")
                ) {
                    Text("Edit", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }

            } // end scrolling actions

            Box {
                IconButton(
                    onClick = { showMoreMenu = true },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("selection_more_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "More selection actions",
                        modifier = Modifier.size(18.dp)
                    )
                }
                DropdownMenu(
                    expanded = showMoreMenu,
                    onDismissRequest = { showMoreMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = {
                            Icon(Icons.Default.ContentCopy, contentDescription = null)
                        },
                        onClick = {
                            showMoreMenu = false
                            onCopySelection()
                        },
                        modifier = Modifier.testTag("selection_copy_item")
                    )
                    DropdownMenuItem(
                        text = { Text("Select All") },
                        leadingIcon = {
                            Icon(Icons.Default.SelectAll, contentDescription = null)
                        },
                        onClick = {
                            showMoreMenu = false
                            onSelectAll()
                        },
                        modifier = Modifier.testTag("selection_select_all_item")
                    )
                    DropdownMenuItem(
                        text = { Text("Share") },
                        leadingIcon = {
                            Icon(Icons.Default.Share, contentDescription = null)
                        },
                        onClick = {
                            showMoreMenu = false
                            onShareSelection()
                        },
                        modifier = Modifier.testTag("selection_share_item")
                    )
                    HorizontalDivider()
                    if (canReadFromHere) {
                        DropdownMenuItem(text = { Text("Add note") }, onClick = {
                            showMoreMenu = false
                            onAddNote()
                        }, modifier = Modifier.testTag("selection_more_note"))
                        DropdownMenuItem(text = { Text("Read from here") }, onClick = {
                            showMoreMenu = false
                            onReadAloudFromHere()
                        }, modifier = Modifier.testTag("selection_more_read"))
                    }
                    if (selectedText.length <= 280) {
                        DropdownMenuItem(text = { Text("Define") }, onClick = {
                            showMoreMenu = false
                            onDefineSelection()
                        }, modifier = Modifier.testTag("selection_more_define"))
                        DropdownMenuItem(text = { Text("Edit") }, onClick = {
                            showMoreMenu = false
                            (onEditSelectedText ?: onAddPronunciationRule)()
                        }, modifier = Modifier.testTag("selection_more_edit"))
                        DropdownMenuItem(
                            text = { Text("Pronunciation rule") },
                            leadingIcon = {
                                Icon(Icons.Default.RecordVoiceOver, contentDescription = null)
                            },
                            onClick = {
                                showMoreMenu = false
                                onAddPronunciationRule()
                            },
                            modifier = Modifier.testTag("selection_more_pronunciation_rule")
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Share chap.") },
                        leadingIcon = {
                            Icon(Icons.Default.Share, contentDescription = null)
                        },
                        onClick = {
                            showMoreMenu = false
                            onShareChapter()
                        },
                        modifier = Modifier.testTag("selection_more_share_chapter")
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksAndHighlightsSheet(
    items: List<BookmarkEntity>,
    onJumpToItem: (BookmarkEntity) -> Unit,
    onDeleteItem: (Long) -> Unit,
    onDismiss: () -> Unit,
    title: String = "Bookmarks & highlights"
) {
    var tabIndex by remember { mutableStateOf(0) }
    val bookmarks = items.filter { it.type == "BOOKMARK" }
    val highlights = items.filter { it.type == "HIGHLIGHT" }
    val shown = if (tabIndex == 0) bookmarks else highlights

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "$title (${items.size})",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            TabRow(selectedTabIndex = tabIndex, modifier = Modifier.testTag("bookmarks_tabs")) {
                Tab(
                    selected = tabIndex == 0,
                    onClick = { tabIndex = 0 },
                    text = { Text("Bookmarks (${bookmarks.size})") },
                    modifier = Modifier.testTag("bookmarks_tab_bookmarks")
                )
                Tab(
                    selected = tabIndex == 1,
                    onClick = { tabIndex = 1 },
                    text = { Text("Highlights (${highlights.size})") },
                    modifier = Modifier.testTag("bookmarks_tab_highlights")
                )
            }
            Spacer(Modifier.height(12.dp))
            if (shown.isEmpty()) {
                Text(
                    text = if (tabIndex == 0) {
                        "No bookmarks yet. Tap the bookmark icon while reading to save your place."
                    } else {
                        "No highlights yet. Select a passage and tap Highlight to keep it."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(min = 120.dp, max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(shown, key = { it.id }) { entry ->
                        val accent = remember(entry.colorHex) {
                            runCatching { Color(android.graphics.Color.parseColor(entry.colorHex)) }
                                .getOrDefault(Color(0xFFFFEB3B))
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToItem(entry) }
                                .testTag("bookmark_item_${entry.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(6.dp)
                                        .height(42.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(accent)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (entry.type == "BOOKMARK") {
                                            Icon(
                                                imageVector = Icons.Default.Bookmark,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                        Text(
                                            text = "Ch ${entry.chapterIndex + 1} • ${if (entry.type == "BOOKMARK") "Bookmark" else "Highlight"}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = entry.selectedText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (entry.note.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = entry.note,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onDeleteItem(entry.id) },
                                    modifier = Modifier.testTag("delete_bookmark_${entry.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Delete"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InBookSearchSheet(
    query: String,
    isSearching: Boolean,
    results: List<EpubParser.InBookSearchResult>,
    onQueryChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onJumpToResult: (EpubParser.InBookSearchResult) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Search in Book",
                style = MaterialTheme.typography.titleLarge
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("Enter at least 2 characters...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("in_book_search_input")
                )
                Button(
                    onClick = onSearchSubmit,
                    enabled = query.trim().length >= 2 && !isSearching,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("in_book_search_submit_button")
                ) {
                    Text("Find")
                }
            }
            if (isSearching) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (!isSearching && results.isEmpty() && query.trim().length >= 2) {
                Text(
                    text = "No matches found in this book.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else if (results.isNotEmpty()) {
                Text(
                    text = "${results.size} match(es)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                LazyColumn(
                    modifier = Modifier.heightIn(min = 120.dp, max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(results) { hit ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToResult(hit) }
                                .testTag("search_hit_${hit.chapterIndex}_${hit.sentenceIndex}")
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "Ch ${hit.chapterIndex + 1} • ${hit.chapterTitle}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = hit.snippet,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun isPublisherFontSizeActive(settings: ReaderSettings): Boolean =
    settings.usePublisherStyling &&
        settings.typography.publisherTypography &&
        !settings.typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.TEXT_SIZE)

internal fun formatFontSizeLabel(settings: ReaderSettings): String {
    val savedSp = settings.fontSizeSp.roundToInt()
    return when {
        isPublisherFontSizeActive(settings) -> "Publisher default • saved $savedSp sp"
        settings.usePublisherStyling && settings.typography.publisherTypography -> "Override $savedSp sp"
        else -> "$savedSp sp"
    }
}
