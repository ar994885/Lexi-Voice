package com.example.ui.components

import com.example.ui.theme.chromeSpace
import com.example.ui.theme.shortcutSlotWidth
import com.example.ui.theme.shortcutsNeedScroll
import com.example.ui.theme.topShortcutStripWidth
import com.example.ui.theme.topShortcutCapacity
import com.example.ui.theme.bottomMiddleCapacity
import androidx.compose.ui.platform.LocalDensity

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.prefs.ReaderToolbarAction
import com.example.data.prefs.ReaderToolbarSettings
import com.example.data.prefs.ToolbarPlacement
import com.example.data.prefs.isBottomEdge

data class ReaderToolbarItem(
    val action:ReaderToolbarAction,
    val icon:ImageVector,
    val label:String,
    val title:String=action.title,
    val description:String?=null,
    val enabled:Boolean=true,
    val onClick:()->Unit
)

fun ReaderToolbarAction.toolbarIcon():ImageVector=when(this){
    ReaderToolbarAction.SEARCH->Icons.Default.Search
    ReaderToolbarAction.IMAGES->Icons.Default.Image
    ReaderToolbarAction.BOOKMARK->Icons.Default.BookmarkAdd
    ReaderToolbarAction.CONTENTS->Icons.AutoMirrored.Filled.FormatListBulleted
    ReaderToolbarAction.MODE->Icons.AutoMirrored.Filled.MenuBook
    ReaderToolbarAction.DAY_NIGHT->Icons.Default.BrightnessHigh
    ReaderToolbarAction.THEMES->Icons.Default.Palette
    ReaderToolbarAction.LISTEN->Icons.Default.Headphones
    ReaderToolbarAction.OPTIONS->Icons.Default.Tune
    ReaderToolbarAction.PREVIOUS->Icons.Default.ChevronLeft
    ReaderToolbarAction.NEXT->Icons.Default.ChevronRight
    ReaderToolbarAction.MARKS->Icons.Default.Bookmarks
    ReaderToolbarAction.NOTES,ReaderToolbarAction.EDIT_TEXT->Icons.Default.Edit
    ReaderToolbarAction.AUTO_SCROLL->Icons.Default.KeyboardArrowDown
    ReaderToolbarAction.CAST,ReaderToolbarAction.PRONUNCIATION->Icons.Default.RecordVoiceOver
    ReaderToolbarAction.READ_ALONG->Icons.Default.Headphones
    ReaderToolbarAction.EXPORT_BOOK->Icons.AutoMirrored.Filled.MenuBook
    ReaderToolbarAction.CREATE_AUDIO->Icons.Default.AudioFile
    ReaderToolbarAction.SHARE_CHAPTER->Icons.Default.Share
    ReaderToolbarAction.BOOK_DETAILS->Icons.Default.Info
    ReaderToolbarAction.PERFORMANCE->Icons.Default.Tune
    ReaderToolbarAction.CUSTOMIZE->Icons.Default.Settings
    ReaderToolbarAction.BACK_LIBRARY->Icons.AutoMirrored.Filled.ArrowBack
}

private fun ReaderToolbarAction.topTag():String=when(this){
    ReaderToolbarAction.SEARCH->"reader_search_button"
    ReaderToolbarAction.IMAGES->"reader_top_images"
    ReaderToolbarAction.BOOKMARK->"reader_top_bookmark"
    else->"reader_top_${name.lowercase()}"
}
private fun ReaderToolbarAction.bottomTag():String=when(this){
    ReaderToolbarAction.DAY_NIGHT->"reader_bottom_day_night"
    ReaderToolbarAction.LISTEN->"reader_bottom_read_aloud_toggle"
    ReaderToolbarAction.OPTIONS->"reader_bottom_appearance_sheet_button"
    else->"reader_bottom_${name.lowercase()}"
}
fun ReaderToolbarAction.moreTag():String=when(this){
    ReaderToolbarAction.AUTO_SCROLL->"reader_menu_autoscroll"
    ReaderToolbarAction.MARKS->"reader_menu_bookmarks"
    ReaderToolbarAction.EDIT_TEXT->"reader_menu_term_edits"
    ReaderToolbarAction.PRONUNCIATION->"reader_menu_pronunciation_rules"
    ReaderToolbarAction.READ_ALONG->"reader_menu_open_audiobook"
    ReaderToolbarAction.EXPORT_BOOK->"reader_export_edited_epub_button"
    ReaderToolbarAction.CREATE_AUDIO->"reader_export_audio_button"
    ReaderToolbarAction.SHARE_CHAPTER->"reader_menu_share_chapter"
    ReaderToolbarAction.OPTIONS->"reader_menu_settings"
    ReaderToolbarAction.BOOK_DETAILS->"reader_menu_book_details"
    ReaderToolbarAction.BACK_LIBRARY->"reader_menu_bookshelf"
    ReaderToolbarAction.BOOKMARK->"reader_bookmark_button"
    else->"reader_menu_${name.lowercase()}"
}

@Composable
fun ReaderTopShortcuts(items:List<ReaderToolbarItem>){
    // Fixed back + More remain reachable. Additional shortcuts scroll, not squeeze
    // the chapter title into zero width or silently disappear.
    val width=topShortcutStripWidth(LocalConfiguration.current.screenWidthDp.toFloat()).dp
    if(items.isNotEmpty()) Row(Modifier.widthIn(max=width).horizontalScroll(rememberScrollState())){
        items.forEach { item ->
            Box(Modifier.then(if(item.action==ReaderToolbarAction.SEARCH)Modifier.testTag("reader_top_search")else Modifier)){
                IconButton(onClick=item.onClick,enabled=item.enabled,
                    modifier=Modifier.size(width=48.dp,height=48.dp).testTag(item.action.topTag())){
                    Icon(item.icon,contentDescription=item.title, modifier=Modifier.size(chromeSpace(20,24)))
                }
            }
        }
    }
}

/** Only the center strip scrolls. Previous and Next are independent 48 dp buttons. */
@Composable
fun ReaderBottomShortcuts(items:List<ReaderToolbarItem>,color:Color) {
    if(items.isEmpty())return
    val previous = items.firstOrNull { it.action == ReaderToolbarAction.PREVIOUS }
    val next = items.firstOrNull { it.action == ReaderToolbarAction.NEXT }
    val middle = items.filterNot { it.action.isBottomEdge() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val edgeCount = listOfNotNull(previous,next).size
        val centerWidth = (maxWidth.value - 48 * edgeCount).coerceAtLeast(0f)
        val scroll = shortcutsNeedScroll(middle.size,centerWidth,fontScale)
        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
            previous?.let { ReaderBottomEdgeButton(it,color) }
            if (middle.isEmpty()) {
                Spacer(Modifier.weight(1f))
            } else {
                Row(
                    Modifier.weight(1f).then(if(scroll)Modifier.horizontalScroll(rememberScrollState())else Modifier)
                        .testTag("reader_bottom_center_shortcuts"),
                    verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.SpaceEvenly
                ) {
                    middle.forEach { item ->
                        Column(
                            Modifier.then(if(scroll)Modifier.width(maxOf(68,shortcutSlotWidth(fontScale)).dp)else Modifier.weight(1f))
                                .heightIn(min=chromeSpace(48,52)).clip(RoundedCornerShape(12.dp))
                                .clickable(enabled=item.enabled,role=Role.Button,onClick=item.onClick)
                                .testTag(item.action.bottomTag()).padding(vertical=chromeSpace(3,5)),
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center
                        ) {
                            val tint=if(item.enabled)color else color.copy(alpha=.38f)
                            Icon(item.icon,contentDescription=item.title,tint=tint,modifier=Modifier.size(chromeSpace(20,22)))
                            Text(item.label,color=tint,style=MaterialTheme.typography.labelSmall,
                                maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            next?.let { ReaderBottomEdgeButton(it,color) }
        }
    }
}

@Composable
private fun ReaderBottomEdgeButton(item: ReaderToolbarItem, color: Color) {
    IconButton(
        onClick=item.onClick,enabled=item.enabled,
        modifier=Modifier.size(48.dp).testTag(item.action.bottomTag())
    ) {
        Icon(item.icon,contentDescription=item.title,
            tint=if(item.enabled)color else color.copy(alpha=.38f),
            modifier=Modifier.size(chromeSpace(22,24)))
    }
}

@Composable
private fun ToolbarFitHint(bar: String, count: Int, capacity: Int, fixedHint: String) {
    val remaining = capacity - count
    val message = when {
        remaining < 0 -> "$bar: shortcuts will scroll. $fixedHint"
        remaining == 0 -> "$bar: one more shortcut will make the strip scroll."
        remaining == 1 -> "$bar: one more shortcut fits before scrolling."
        else -> "$bar: $remaining more shortcuts fit before scrolling."
    }
    Text(
        message,
        style = MaterialTheme.typography.bodySmall,
        color = if (remaining <= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 2.dp).testTag("toolbar_fit_${bar.lowercase()}")
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderToolbarSettingsSheet(settings:ReaderToolbarSettings,onApply:(ReaderToolbarSettings)->Unit,onDismiss:()->Unit){
    var draft by remember(settings){mutableStateOf(settings.normalized())}
    // A draft is saved only at Apply: reordering can never trigger page rendering or
    // repeated DataStore writes while the user moves controls.
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().fillMaxHeight(.82f).padding(horizontal=16.dp)){
            Text("Customize toolbars",style=MaterialTheme.typography.titleLarge)
            Text("Move controls between the top and bottom bars, or keep them in More. Previous and Next stay at the bottom edges when placed there. Every item is always in More.",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,
                modifier=Modifier.padding(vertical=6.dp))
            ListItem(headlineContent={Text("Seek bar")},
                supportingContent={Text("Chapter/page slider and previous/next arrows")},
                trailingContent={Switch(checked=draft.showSeek,onCheckedChange={draft=draft.copy(showSeek=it)},
                    modifier=Modifier.testTag("toolbar_show_seek"))})
            // This is a live fit prediction from the same width/minimum-slot rules used
            // by the reader. It is advisory, never a limit on customization.
            val width = LocalConfiguration.current.screenWidthDp.toFloat()
            val fontScale = LocalDensity.current.fontScale
            val topCapacity = topShortcutCapacity(width)
            val bottomEdgeCount = draft.bottom.count { it.isBottomEdge() }
            val bottomCount = draft.bottom.count { !it.isBottomEdge() }
            val bottomCapacity = bottomMiddleCapacity(width,bottomEdgeCount,fontScale)
            ToolbarFitHint("Top",draft.top.size,topCapacity,"Back and More stay fixed.")
            ToolbarFitHint("Bottom",bottomCount,bottomCapacity,"Chapter arrows stay fixed at the edges.")
            HorizontalDivider()
            val groups=listOf(ToolbarPlacement.TOP to draft.top,ToolbarPlacement.BOTTOM to draft.bottom,ToolbarPlacement.MENU to draft.menuOnly())
            LazyColumn(Modifier.weight(1f)){
                groups.forEach { (placement,actions)->
                    item(key="section_${placement.name}"){
                        Text(when(placement){ToolbarPlacement.TOP->"Top bar";ToolbarPlacement.BOTTOM->"Bottom bar";ToolbarPlacement.MENU->"Menu only"},
                            style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.primary,
                            modifier=Modifier.padding(vertical=10.dp))
                        if(actions.isEmpty())Text("No shortcuts",style=MaterialTheme.typography.bodySmall,
                            modifier=Modifier.padding(bottom=8.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    itemsIndexed(actions,key={_,action->action.name}){_,action->
                        val reorderableActions = if (placement == ToolbarPlacement.BOTTOM)
                            actions.filterNot { it.isBottomEdge() } else actions
                        val orderIndex = reorderableActions.indexOf(action)
                        var menuOpen by remember(action){mutableStateOf(false)}
                        ListItem(
                            leadingContent={Icon(action.toolbarIcon(),null)},
                            headlineContent={Text(action.title,maxLines=2,overflow=TextOverflow.Ellipsis)},
                            supportingContent=if(placement==ToolbarPlacement.MENU){
                                {Text("Available in More",style=MaterialTheme.typography.labelSmall)}
                            } else null,
                            trailingContent={
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    if(placement!=ToolbarPlacement.MENU && orderIndex >= 0){
                                        IconButton(onClick={draft=draft.reorder(action,-1)},enabled=orderIndex>0,modifier=Modifier.size(32.dp)){
                                            Icon(Icons.Default.KeyboardArrowUp,"Move up")
                                        }
                                        IconButton(onClick={draft=draft.reorder(action,1)},enabled=orderIndex<reorderableActions.lastIndex,modifier=Modifier.size(32.dp)){
                                            Icon(Icons.Default.KeyboardArrowDown,"Move down")
                                        }
                                    }
                                    Box{
                                        TextButton(onClick={menuOpen=true},modifier=Modifier.testTag("toolbar_move_${action.name.lowercase()}")){Text("Move")}
                                        DropdownMenu(expanded=menuOpen,onDismissRequest={menuOpen=false}){
                                            ToolbarPlacement.entries.forEach{target->
                                                DropdownMenuItem(text={Text(when(target){ToolbarPlacement.TOP->"Top bar";ToolbarPlacement.BOTTOM->"Bottom bar";ToolbarPlacement.MENU->"Menu only"})},
                                                    enabled=target!=placement,onClick={draft=draft.move(action,target);menuOpen=false})
                                            }
                                        }
                                    }
                                }
                            }
                        )
                        HorizontalDivider()
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={draft=ReaderToolbarSettings()},modifier=Modifier.weight(1f)){Text("Reset")}
                Button(onClick={onApply(draft.normalized())},modifier=Modifier.weight(1f).testTag("toolbar_apply")){Text("Apply")}
            }
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}
