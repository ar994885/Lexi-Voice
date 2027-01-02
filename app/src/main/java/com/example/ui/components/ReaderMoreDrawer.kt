package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.prefs.ReaderToolbarAction
import com.example.data.prefs.ReaderToolbarSettings
import com.example.data.prefs.ToolbarPlacement

internal enum class MoreActionGroup(val title: String) {
    READING("Reading"),
    BOOK("Book"),
    AUDIO("Audio")
}

internal fun ReaderToolbarAction.moreGroup(): MoreActionGroup = when (this) {
    ReaderToolbarAction.SEARCH,
    ReaderToolbarAction.BOOKMARK,
    ReaderToolbarAction.CONTENTS,
    ReaderToolbarAction.MODE,
    ReaderToolbarAction.DAY_NIGHT,
    ReaderToolbarAction.THEMES,
    ReaderToolbarAction.OPTIONS,
    ReaderToolbarAction.PREVIOUS,
    ReaderToolbarAction.NEXT,
    ReaderToolbarAction.AUTO_SCROLL -> MoreActionGroup.READING

    ReaderToolbarAction.IMAGES,
    ReaderToolbarAction.MARKS,
    ReaderToolbarAction.NOTES,
    ReaderToolbarAction.EDIT_TEXT,
    ReaderToolbarAction.EXPORT_BOOK,
    ReaderToolbarAction.SHARE_CHAPTER,
    ReaderToolbarAction.BOOK_DETAILS,
    ReaderToolbarAction.PERFORMANCE,
    ReaderToolbarAction.CUSTOMIZE,
    ReaderToolbarAction.BACK_LIBRARY -> MoreActionGroup.BOOK

    ReaderToolbarAction.LISTEN,
    ReaderToolbarAction.CAST,
    ReaderToolbarAction.PRONUNCIATION,
    ReaderToolbarAction.READ_ALONG,
    ReaderToolbarAction.CREATE_AUDIO -> MoreActionGroup.AUDIO
}

internal data class MoreDrawerSections(
    val toolbarTop: List<ReaderToolbarAction>,
    val toolbarBottom: List<ReaderToolbarAction>,
    val reading: List<ReaderToolbarAction>,
    val book: List<ReaderToolbarAction>,
    val audio: List<ReaderToolbarAction>
) {
    val toolbarShortcutCount: Int get() = toolbarTop.size + toolbarBottom.size

    fun allListedActions(includeHeaderCustomize: Boolean = true): List<ReaderToolbarAction> = buildList {
        if (includeHeaderCustomize) add(ReaderToolbarAction.CUSTOMIZE)
        addAll(reading)
        addAll(book)
        addAll(audio)
        addAll(toolbarTop)
        addAll(toolbarBottom)
    }
}

/**
 * Pure dynamic grouping for the right-side More drawer.
 * - Toolbar-assigned actions stay in [toolbarTop] / [toolbarBottom] in their exact effective order.
 * - Unassigned (menu-only) actions are grouped into Reading, Book, and Audio.
 * - [ReaderToolbarAction.CUSTOMIZE] is omitted from menu-only groups because it is always pinned in the header.
 */
internal fun buildMoreDrawerSections(settings: ReaderToolbarSettings): MoreDrawerSections {
    val normalized = settings.normalized()
    val menuOnly = normalized.menuOnly().filterNot { it == ReaderToolbarAction.CUSTOMIZE }
    return MoreDrawerSections(
        toolbarTop = normalized.top,
        toolbarBottom = normalized.bottom,
        reading = menuOnly.filter { it.moreGroup() == MoreActionGroup.READING },
        book = menuOnly.filter { it.moreGroup() == MoreActionGroup.BOOK },
        audio = menuOnly.filter { it.moreGroup() == MoreActionGroup.AUDIO }
    )
}

@Composable
internal fun BoxScope.ReaderMoreDrawer(
    visible: Boolean,
    toolbarPreferences: ReaderToolbarSettings,
    toolbarItems: Map<ReaderToolbarAction, ReaderToolbarItem>,
    onClose: () -> Unit
) {
    BackHandler(enabled = visible, onBack = onClose)
    if (visible) {
        Box(
            Modifier
                .matchParentSize()
                .background(Color.Black.copy(alpha = 0.42f))
                .clickable(onClick = onClose)
                .testTag("reader_more_scrim")
        )
    }
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally { it } + fadeIn(),
        exit = slideOutHorizontally { it } + fadeOut(),
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .widthIn(max = 440.dp)
            .fillMaxWidth(0.88f)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 12.dp,
            shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
            modifier = Modifier
                .fillMaxSize()
                .testTag("reader_more_menu")
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
        ) {
            ReaderMorePanel(
                toolbarPreferences = toolbarPreferences,
                toolbarItems = toolbarItems,
                onClose = onClose
            )
        }
    }
}

@Composable
private fun ReaderMorePanel(
    toolbarPreferences: ReaderToolbarSettings,
    toolbarItems: Map<ReaderToolbarAction, ReaderToolbarItem>,
    onClose: () -> Unit
) {
    val sections = remember(toolbarPreferences) { buildMoreDrawerSections(toolbarPreferences) }
    var toolbarShortcutsExpanded by remember { mutableStateOf(false) }
    val customizeItem = toolbarItems[ReaderToolbarAction.CUSTOMIZE]
    val customizePinned = toolbarPreferences.placement(ReaderToolbarAction.CUSTOMIZE) != ToolbarPlacement.MENU

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "More",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            if (customizeItem != null) {
                TextButton(
                    onClick = customizeItem.onClick,
                    enabled = customizeItem.enabled,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(
                            if (customizePinned) "reader_more_customize_header"
                            else ReaderToolbarAction.CUSTOMIZE.moreTag()
                        )
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Toolbars", maxLines = 1)
                }
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Close more menu")
            }
        }
        HorizontalDivider()

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (sections.reading.isNotEmpty()) {
                item(key = "hdr_reading") { MoreSectionHeader(MoreActionGroup.READING.title) }
                items(sections.reading, key = { it.name }) { action ->
                    toolbarItems[action]?.let { MoreDrawerRow(it, placementLabel = null) }
                }
            }
            if (sections.book.isNotEmpty()) {
                item(key = "hdr_book") { MoreSectionHeader(MoreActionGroup.BOOK.title) }
                items(sections.book, key = { it.name }) { action ->
                    toolbarItems[action]?.let { MoreDrawerRow(it, placementLabel = null) }
                }
            }
            if (sections.audio.isNotEmpty()) {
                item(key = "hdr_audio") { MoreSectionHeader(MoreActionGroup.AUDIO.title) }
                items(sections.audio, key = { it.name }) { action ->
                    toolbarItems[action]?.let { MoreDrawerRow(it, placementLabel = null) }
                }
            }
            if (sections.toolbarShortcutCount > 0) {
                item(key = "hdr_toolbar_toggle") {
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { toolbarShortcutsExpanded = !toolbarShortcutsExpanded }
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                            .testTag("reader_more_toolbar_shortcuts_toggle"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Toolbar shortcuts (${sections.toolbarShortcutCount})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (toolbarShortcutsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (toolbarShortcutsExpanded) "Collapse toolbar shortcuts" else "Expand toolbar shortcuts",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item(key = "toolbar_shortcuts_body") {
                    AnimatedVisibility(
                        visible = toolbarShortcutsExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (sections.toolbarTop.isNotEmpty()) {
                                MoreSubGroupHeader("Top")
                                sections.toolbarTop.forEach { action ->
                                    toolbarItems[action]?.let { MoreDrawerRow(it, placementLabel = "Top") }
                                }
                            }
                            if (sections.toolbarBottom.isNotEmpty()) {
                                MoreSubGroupHeader("Bottom")
                                sections.toolbarBottom.forEach { action ->
                                    toolbarItems[action]?.let { MoreDrawerRow(it, placementLabel = "Bottom") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 2.dp)
    )
}

@Composable
private fun MoreSubGroupHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 2.dp)
    )
}

@Composable
private fun MoreDrawerRow(
    item: ReaderToolbarItem,
    placementLabel: String?
) {
    val contentAlpha = if (item.enabled) 1f else 0.4f
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = item.enabled, onClick = item.onClick)
            .testTag(item.action.moreTag())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!item.description.isNullOrBlank()) {
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (placementLabel != null) {
                Text(
                    text = placementLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
                )
            }
        }
    }
}
