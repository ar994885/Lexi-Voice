package com.example.ui.components

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.db.BookmarkEntity
import com.example.data.prefs.readerColorHex
import com.example.epub.EpubChapterSummary
import com.example.epub.EpubGalleryImage
import com.example.epub.EpubGallerySession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ReaderDrawerTab(val label:String){ CONTENTS("Contents"), MARKS("Marks"), NOTES("Notes"), IMAGES("Images") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoxScope.ReaderNavigationDrawer(
    visible:Boolean,
    initialTab:ReaderDrawerTab,
    chapters:List<EpubChapterSummary>,
    currentChapter:Int,
    bookmarks:List<BookmarkEntity>,
    fileKey:String,
    directPath:Boolean,
    chapterLabel:(EpubChapterSummary)->String,
    onClose:()->Unit,
    onChapter:(Int)->Unit,
    onMark:(BookmarkEntity)->Unit,
    onEditNote:(Long)->Unit,
    onDeleteMark:(Long)->Unit
){
    BackHandler(enabled=visible,onBack=onClose)
    if(visible)Box(Modifier.matchParentSize().background(Color.Black.copy(alpha=.42f))
        .clickable(onClick=onClose).testTag("reader_drawer_scrim"))
    AnimatedVisibility(visible=visible,enter=slideInHorizontally{-it}+fadeIn(),exit=slideOutHorizontally{-it}+fadeOut(),
        modifier=Modifier.align(Alignment.CenterStart).fillMaxHeight().widthIn(max=440.dp).fillMaxWidth(.88f)){
        Surface(color=MaterialTheme.colorScheme.surface,shadowElevation=12.dp,
            shape=RoundedCornerShape(topEnd=20.dp,bottomEnd=20.dp),
            modifier=Modifier.fillMaxSize().testTag("reader_navigation_drawer")
                .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}) {
            ReaderNavigationPanel(initialTab,chapters,currentChapter,bookmarks,fileKey,directPath,
                chapterLabel,onClose,onChapter,onMark,onEditNote,onDeleteMark)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderNavigationPanel(initialTab:ReaderDrawerTab,chapters:List<EpubChapterSummary>,
    currentChapter:Int,bookmarks:List<BookmarkEntity>,fileKey:String,directPath:Boolean,
    chapterLabel:(EpubChapterSummary)->String,onClose:()->Unit,onChapter:(Int)->Unit,
    onMark:(BookmarkEntity)->Unit,onEditNote:(Long)->Unit,onDeleteMark:(Long)->Unit) {
    var tab by remember(initialTab){mutableStateOf(initialTab)}
    var galleryStarted by remember{mutableStateOf(initialTab==ReaderDrawerTab.IMAGES)}
    var isExporting by remember{mutableStateOf(false)}
    var gallery by remember(fileKey){mutableStateOf<EpubGallerySession?>(null)}
    var images by remember(fileKey){mutableStateOf<List<EpubGalleryImage>>(emptyList())}
    var scan by remember(fileKey){mutableStateOf<Pair<Int,Int>?>(null)}
    var error by remember(fileKey){mutableStateOf<String?>(null)}
    var skipped by remember(fileKey){mutableIntStateOf(0)}
    var ready by remember(fileKey){mutableStateOf(false)}
    val context=LocalContext.current
    LaunchedEffect(tab){if(tab==ReaderDrawerTab.IMAGES)galleryStarted=true}
    LaunchedEffect(galleryStarted,fileKey,directPath) {
        if(!galleryStarted || fileKey.isBlank())return@LaunchedEffect
        // Keep the acquired reference even if cancellation happens during SAF copy.
        var opened:EpubGallerySession?=null
        try {
            withContext(Dispatchers.IO){opened=EpubGallerySession.open(context,fileKey,directPath)}
            val session=opened
            if(session==null){error="Could not open this EPUB";ready=true;return@LaunchedEffect}
            gallery=session
            images=withContext(Dispatchers.IO){session.listImages()}
            ready=true
            if(images.isNotEmpty()){
                scan=0 to chapters.size
                try {
                    val result=session.associateChapters(images,chapters){done,total->
                        withContext(Dispatchers.Main.immediate){scan=done to total}
                    }
                    images=result.images;skipped=result.skippedDocuments
                }catch(c:CancellationException){throw c}
                catch(_:Exception){error="Some chapter references could not be mapped. Original images are still available."}
                finally{scan=null}
            }
            // Retain the one archive/index across tab switches, release only when drawer closes.
            awaitCancellation()
        }catch(c:CancellationException){throw c}
        catch(_:Exception){error="Could not read EPUB images";scan=null;ready=true;gallery=null}
        finally{withContext(NonCancellable+Dispatchers.IO){opened?.close()}}
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal=12.dp)){
        Row(Modifier.fillMaxWidth().padding(top=6.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically){
            Text("Navigate book",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            IconButton(onClick=onClose){Icon(Icons.Default.Close,contentDescription="Close reader drawer")}
        }
        ScrollableTabRow(selectedTabIndex=tab.ordinal,edgePadding=0.dp){
            ReaderDrawerTab.entries.forEach{entry->
                Tab(selected=entry==tab,onClick={tab=entry},enabled=!isExporting || entry==ReaderDrawerTab.IMAGES,
                    text={Text(entry.label,maxLines=1)},modifier=Modifier.testTag("reader_drawer_${entry.name.lowercase()}"))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()){
            when(tab){
                ReaderDrawerTab.CONTENTS->ContentsPane(chapters,currentChapter,chapterLabel,onChapter)
                ReaderDrawerTab.MARKS->MarksPane(bookmarks,false,chapterLabel,chapters,onMark,onEditNote,onDeleteMark)
                ReaderDrawerTab.NOTES->MarksPane(bookmarks,true,chapterLabel,chapters,onMark,onEditNote,onDeleteMark)
                ReaderDrawerTab.IMAGES->GalleryPane(gallery,images,ready,scan,error,skipped,chapters,currentChapter,chapterLabel,onChapter){isExporting=it}
            }
        }
    }
}

@Composable
private fun ContentsPane(chapters:List<EpubChapterSummary>,current:Int,label:(EpubChapterSummary)->String,onChapter:(Int)->Unit){
    var query by remember{mutableStateOf("")};var reversed by remember{mutableStateOf(false)}
    val filtered=remember(chapters,query,reversed){
        chapters.filter{query.isBlank()||it.title.contains(query,true)|| (it.index+1).toString()==query.trim()}
            .let{if(reversed)it.asReversed()else it}
    }
    val numbers=remember(chapters){var n=0;chapters.associate{it.index to if(it.isFrontMatter)null else ++n}}
    val state=rememberLazyListState(initialFirstVisibleItemIndex=filtered.indexOfFirst{it.index==current}.coerceAtLeast(0))
    LaunchedEffect(current,reversed){if(query.isBlank())filtered.indexOfFirst{it.index==current}.takeIf{it>=0}?.let{state.scrollToItem(it)}}
    var jumpToCurrent by remember{mutableIntStateOf(0)}
    LaunchedEffect(jumpToCurrent,filtered) {
        if(jumpToCurrent>0 && query.isBlank())filtered.indexOfFirst{it.index==current}.takeIf{it>=0}?.let{state.scrollToItem(it)}
    }
    Column(Modifier.fillMaxSize()){
        OutlinedTextField(query,{query=it},label={Text("Search chapters")},singleLine=true,modifier=Modifier.fillMaxWidth().padding(top=8.dp))
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text("${filtered.size} chapters",style=MaterialTheme.typography.labelMedium)
            TextButton(onClick={reversed=!reversed}){Text(if(reversed)"Last first" else "First first")}
            TextButton(onClick={query="";jumpToCurrent++}){Text("Current")}
        }
        LazyColumn(state=state,modifier=Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            items(filtered,key={it.index},contentType={"chapter"}){ch->
                val active=ch.index==current
                Surface(color=if(active)MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    shape=RoundedCornerShape(8.dp),modifier=Modifier.fillMaxWidth().clickable{onChapter(ch.index)}.testTag("reader_drawer_chapter_${ch.index}")){
                    Row(Modifier.padding(horizontal=8.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(numbers[ch.index]?.toString() ?: "·",style=MaterialTheme.typography.labelMedium,
                            modifier=Modifier.width(40.dp),color=if(active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(label(ch),style=MaterialTheme.typography.bodyMedium,maxLines=3,overflow=TextOverflow.Ellipsis,
                            color=if(active)MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun MarksPane(items:List<BookmarkEntity>,notesOnly:Boolean,label:(EpubChapterSummary)->String,
    chapters:List<EpubChapterSummary>,onJump:(BookmarkEntity)->Unit,onEdit:(Long)->Unit,onDelete:(Long)->Unit){
    var query by remember{mutableStateOf("")};var mode by remember{mutableIntStateOf(0)};var chronological by remember{mutableStateOf(true)}
    var deleteTarget by remember{mutableStateOf<BookmarkEntity?>(null)}
    val visible=remember(items,notesOnly,query,mode,chronological){
        items.filter{entry->
            (if(notesOnly)entry.type=="HIGHLIGHT" && (entry.note.isNotBlank()||entry.noteImage.isNotBlank())
            else mode==0 || mode==1 && entry.type=="BOOKMARK" || mode==2 && entry.type=="HIGHLIGHT") &&
                (query.isBlank()||entry.selectedText.contains(query,true)||entry.note.contains(query,true))
        }.let{if(chronological)it.sortedWith(compareBy<BookmarkEntity>{it.chapterIndex}.thenBy{it.sentenceIndex}.thenBy{it.id})else it.sortedByDescending{it.createdAt}}
    }
    Column(Modifier.fillMaxSize()){
        OutlinedTextField(query,{query=it},label={Text(if(notesOnly)"Search notes" else "Search marks")},singleLine=true,modifier=Modifier.fillMaxWidth().padding(top=8.dp))
        if(!notesOnly)Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
            listOf("All","Bookmarks","Highlights").forEachIndexed{i,t->FilterChip(selected=mode==i,onClick={mode=i},label={Text(t,style=MaterialTheme.typography.labelSmall)})}
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text("${visible.size} items",style=MaterialTheme.typography.labelMedium)
            TextButton(onClick={chronological=!chronological}){Text(if(chronological)"Chapter order" else "Newest first")}
        }
        if(visible.isEmpty())Text(if(notesOnly)"Notes you add will appear here." else "No matching bookmarks or highlights.",color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(vertical=12.dp))
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
            items(visible,key={it.id},contentType={it.type}){entry->
                val color=readerColorHex(entry.colorHex)?.let{Color(android.graphics.Color.parseColor(it))}?:MaterialTheme.colorScheme.primary
                Surface(color=MaterialTheme.colorScheme.surfaceContainer,shape=RoundedCornerShape(10.dp),
                    modifier=Modifier.fillMaxWidth().clickable{onJump(entry)}.testTag("reader_drawer_mark_${entry.id}")){
                    Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.width(4.dp).height(48.dp).background(color,RoundedCornerShape(2.dp)))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)){
                            Text(chapters.getOrNull(entry.chapterIndex)?.let(label) ?: "Chapter ${entry.chapterIndex+1}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(entry.selectedText,style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                            if(entry.note.isNotBlank())Text(entry.note,style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
                            if(entry.noteImage.isNotBlank())Text("Image note",style=MaterialTheme.typography.labelSmall)
                        }
                        if(entry.type=="HIGHLIGHT")IconButton(onClick={onEdit(entry.id)},modifier=Modifier.size(36.dp)){Icon(Icons.Default.Edit,contentDescription="Edit note")}
                        IconButton(onClick={deleteTarget=entry},modifier=Modifier.size(36.dp)){Icon(Icons.Default.DeleteOutline,contentDescription="Delete mark")}
                    }
                }
            }
        }
    }
    deleteTarget?.let{entry->AlertDialog(onDismissRequest={deleteTarget=null},title={Text("Remove this mark?")},
        text={Text("This removes the saved bookmark or highlight and its note, not book text.")},
        confirmButton={TextButton(onClick={onDelete(entry.id);deleteTarget=null}){Text("Remove")}},
        dismissButton={TextButton(onClick={deleteTarget=null}){Text("Cancel")}})}
}

@Composable
private fun GalleryPane(session:EpubGallerySession?,images:List<EpubGalleryImage>,ready:Boolean,scan:Pair<Int,Int>?,error:String?,skipped:Int,
    chapters:List<EpubChapterSummary>,currentChapter:Int,label:(EpubChapterSummary)->String,onChapter:(Int)->Unit,
    onExportingChanged:(Boolean)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var selected by remember{mutableStateOf<String?>(null)}
    var currentOnly by remember{mutableStateOf(false)}
    var expandedGallery by remember{mutableStateOf(false)}
    var sortByChapter by remember{mutableStateOf(true)}
    var pendingExport by remember{mutableStateOf<List<EpubGalleryImage>>(emptyList())}
    var exportState by remember{mutableStateOf<Pair<Int,Int>?>(null)}
    var exportMessage by remember{mutableStateOf<String?>(null)}
    var exportJob by remember{mutableStateOf<Job?>(null)}
    val shown=remember(images,currentOnly,currentChapter,sortByChapter){
        val filtered=if(currentOnly)images.filter{currentChapter in it.chapters}else images
        if(sortByChapter)filtered.sortedWith(compareBy<EpubGalleryImage>{it.chapters.firstOrNull()?:Int.MAX_VALUE}.thenBy{it.path.lowercase()})
        else filtered.sortedBy{it.name.lowercase()}
    }
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        val local=session
        val requested=pendingExport
        pendingExport=emptyList()
        if(uri!=null&&local!=null&&requested.isNotEmpty()&&exportJob?.isActive!=true){
            onExportingChanged(true);exportState=0 to requested.size;exportMessage=null
            exportJob=scope.launch{
                try{
                    val result=local.export(context,uri,requested){done,total->
                        withContext(Dispatchers.Main.immediate){exportState=done to total}
                    }
                    exportMessage="Exported ${result.exported} original images"+if(result.failed>0)" · ${result.failed} failed" else ""
                }catch(c:CancellationException){exportMessage="Stopped. Completed images were kept.";throw c}
                catch(_:Exception){exportMessage="Could not export to this folder"}
                finally{exportState=null;onExportingChanged(false)}
            }
        }
    }
    fun export(list:List<EpubGalleryImage>){
        if(list.isEmpty()||session==null||exportJob?.isActive==true)return
        pendingExport=list;selected=null;exportLauncher.launch(null)
    }
    val content: @Composable () -> Unit = {
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={sortByChapter=!sortByChapter}) {Text(if(sortByChapter)"Chapter order" else "Filename")}
            if(!expandedGallery)TextButton(onClick={expandedGallery=true}){Text("Full gallery")}
        }
        Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text("${images.size} images",style=MaterialTheme.typography.labelMedium)
            FilterChip(selected=currentOnly,onClick={currentOnly=!currentOnly},label={Text("This chapter")},enabled=scan==null)
        }
        if(!ready && error==null){LinearProgressIndicator(Modifier.fillMaxWidth());Text("Opening image index…",style=MaterialTheme.typography.bodySmall)}
        scan?.let{(done,total)->LinearProgressIndicator(progress={if(total>0)done.toFloat()/total else 0f},modifier=Modifier.fillMaxWidth());Text("Mapping chapter locations $done/$total",style=MaterialTheme.typography.bodySmall)}
        if(skipped>0)Text("$skipped large or unavailable documents could not be mapped. Original assets remain available.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        if(exportState!=null){
            val (done,total)=exportState!!
            LinearProgressIndicator(progress={done.toFloat()/total.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
            Row(verticalAlignment=Alignment.CenterVertically){Text("Exporting $done/$total",modifier=Modifier.weight(1f));TextButton(onClick={exportJob?.cancel()}){Text("Cancel")}}
        }else OutlinedButton(onClick={export(images)},enabled=images.isNotEmpty()&&session!=null,modifier=Modifier.fillMaxWidth()){Text("Export all original images")}
        exportMessage?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
        if(ready&&shown.isEmpty()&&error==null)Text(if(currentOnly)"No indexed images in this chapter." else "No EPUB image assets.",modifier=Modifier.padding(vertical=8.dp))
        LazyVerticalGrid(columns=GridCells.Adaptive(110.dp),modifier=Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            gridItems(shown,key={it.path},contentType={"epub-image"}){image->
                Surface(shape=RoundedCornerShape(10.dp),color=MaterialTheme.colorScheme.surfaceContainer,
                    modifier=Modifier.fillMaxWidth().clickable{selected=image.path}.testTag("reader_gallery_image")){
                    Column(Modifier.padding(5.dp)){
                        GalleryBitmap(session,image,320,Modifier.fillMaxWidth().height(100.dp))
                        Text(image.name,style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(image.chapters.firstOrNull()?.let{ (chapters.getOrNull(it)?.let(label) ?: "Chapter ${it+1}")+if(image.chapters.size>1)" +${image.chapters.size-1}" else ""}?: "Standalone asset",
                            style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    }
    if (expandedGallery) Dialog(onDismissRequest={expandedGallery=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal=12.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("Image gallery",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                    IconButton(onClick={expandedGallery=false}){Icon(Icons.Default.Close,contentDescription="Close gallery")}
                }
                Box(Modifier.weight(1f)){content()}
            }
        }
    } else content()
    images.firstOrNull{it.path==selected}?.let{image->
        Dialog(onDismissRequest={selected=null}){
            Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surface,modifier=Modifier.fillMaxWidth()){
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){Text(image.name,modifier=Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleMedium)
                        IconButton(onClick={selected=null}){Icon(Icons.Default.Close,contentDescription="Close image")}}
                    GalleryBitmap(session,image,1080,Modifier.fillMaxWidth().heightIn(min=160.dp,max=360.dp).height(280.dp))
                    Text(if(image.size>=0)"Original · ${image.size/1024} KB" else "Original image",style=MaterialTheme.typography.bodySmall)
                    if(image.chapters.isNotEmpty()){
                        var menu by remember{mutableStateOf(false)}
                        OutlinedButton(onClick={if(image.chapters.size==1){selected=null;onChapter(image.chapters[0])} else menu=true},modifier=Modifier.fillMaxWidth()){Text("Go to chapter"+if(image.chapters.size>1)" (${image.chapters.size})" else "")}
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                            image.chapters.take(40).forEach{index->DropdownMenuItem(text={Text(chapters.getOrNull(index)?.let(label)?:"Chapter ${index+1}",maxLines=2,overflow=TextOverflow.Ellipsis)},onClick={menu=false;selected=null;onChapter(index)})}
                            if(image.chapters.size>40)DropdownMenuItem(text={Text("More references; use Contents",style=MaterialTheme.typography.bodySmall)},onClick={menu=false})
                        }
                    }
                    Button(onClick={export(listOf(image))},enabled=exportState==null,modifier=Modifier.fillMaxWidth()){Text("Export original image")}
                }
            }
        }
    }
}

@Composable
private fun GalleryBitmap(session:EpubGallerySession?,image:EpubGalleryImage,edge:Int,modifier:Modifier){
    val result by produceState<Pair<Boolean,Bitmap?>>(false to null,session,image.path,edge){
        if(session!=null)value=true to session.preview(image,edge)
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant,RoundedCornerShape(6.dp)),contentAlignment=Alignment.Center){
        val bmp=result.second
        if(bmp!=null)Image(remember(bmp){bmp.asImageBitmap()},contentDescription=image.name,modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else if(!result.first)CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)
        else Column(horizontalAlignment=Alignment.CenterHorizontally){Icon(Icons.Default.Image,contentDescription=null);Text(if(image.mime=="image/svg+xml")"SVG · export original" else "Preview unavailable",style=MaterialTheme.typography.labelSmall)}
    }
}
