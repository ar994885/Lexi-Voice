package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.data.prefs.ReaderAnnotationStyle
import com.example.data.prefs.ReaderFocusOptions
import com.example.data.prefs.ReaderLookup
import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderRulerStyle
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.readerColorHex
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderFocusControls(settings: ReaderSettings, update: ((ReaderSettings)->ReaderSettings)->Unit,
    autoScrollActive: Boolean, onToggleAutoScroll:(Boolean)->Unit, onOpenTts:()->Unit) {
    val focus=settings.focus
    fun modify(transform:(ReaderFocusOptions)->ReaderFocusOptions)=update{it.copy(focus=transform(it.focus))}
    Text("Read aloud",style=MaterialTheme.typography.titleMedium)
    OutlinedButton(onClick=onOpenTts,modifier=Modifier.fillMaxWidth()){Text("Open existing TTS controls")}
    HorizontalDivider()
    Text("Reading aids",style=MaterialTheme.typography.titleMedium)
    ReaderSwitchRow("Bionic reading","Emphasize leading letters without changing the book text",focus.bionic,"reader_focus_bionic"){v->modify{it.copy(bionic=v)}}
    ReaderSwitchRow("Highlight first word","Tint the opening word of each prose paragraph",focus.firstWord,"reader_focus_first_word"){v->modify{it.copy(firstWord=v)}}
    if(settings.readingMode==ReaderMode.SCROLL){
        ReaderSwitchRow("Auto-scroll","Starts after closing settings; touch the page to stop",autoScrollActive,"reader_focus_autoscroll",onToggleAutoScroll)
        Text("Scroll speed: ${focus.scrollSpeed}/10")
        ReaderSettledSlider(focus.scrollSpeed.toFloat(),{v->modify{it.copy(scrollSpeed=v.roundToInt())}},1f..10f)
    }else Text("Auto-scroll is available in Continuous Flow.",style=MaterialTheme.typography.bodySmall)
    HorizontalDivider()
    Text("Highlights & lookup",style=MaterialTheme.typography.titleMedium)
    Text("Style for new highlights",style=MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        ReaderAnnotationStyle.entries.forEach{style->
            FilterChip(selected=focus.annotationStyle==style,onClick={modify{it.copy(annotationStyle=style)}},label={Text(style.label)})
        }
    }
    Text("Default color for new notes and highlights",style=MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        listOf("#FFEB3B","#A5D6A7","#90CAF9","#F48FB1","#C084FC").forEach{hex->
            FilterChip(selected=focus.annotationColor==hex,onClick={modify{it.copy(annotationColor=hex)}},
                label={Box(Modifier.size(18.dp).background(Color(android.graphics.Color.parseColor(hex)),RoundedCornerShape(4.dp)))})
        }
    }
    var hex by remember(focus.annotationColor){mutableStateOf(focus.annotationColor)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedTextField(hex,{hex=it.take(7)},label={Text("Custom color (#RRGGBB)")},singleLine=true,modifier=Modifier.weight(1f))
        TextButton(enabled=readerColorHex(hex)!=null,onClick={readerColorHex(hex)?.let{c->modify{it.copy(annotationColor=c)}}}){Text("Apply")}
    }
    Text("Preferred lookup",style=MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        ReaderLookup.entries.forEach{lookup->
            FilterChip(selected=focus.lookup==lookup,onClick={modify{it.copy(lookup=lookup)}},label={Text(lookup.label)})
        }
    }
    HorizontalDivider()
    Text("Reading ruler",style=MaterialTheme.typography.titleMedium)
    ReaderSwitchRow("Reading ruler overlay","Drag the small guide handle to move the ruler",focus.ruler,"reader_focus_ruler"){v->modify{it.copy(ruler=v)}}
    if(focus.ruler){
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            ReaderRulerStyle.entries.forEach{style->FilterChip(selected=focus.rulerStyle==style,onClick={modify{it.copy(rulerStyle=style)}},label={Text(style.label)})}
        }
        Text("Ruler height: ${focus.rulerHeight} dp")
        ReaderSettledSlider(focus.rulerHeight.toFloat(),{v->modify{it.copy(rulerHeight=v.roundToInt())}},28f..130f)
        Text("Ruler opacity: ${focus.rulerOpacity}%")
        ReaderSettledSlider(focus.rulerOpacity.toFloat(),{v->modify{it.copy(rulerOpacity=v.roundToInt())}},8f..80f)
        Text("Ruler position: ${(focus.rulerPosition*100).roundToInt()}%")
        ReaderSettledSlider(focus.rulerPosition,{v->modify{it.copy(rulerPosition=v)}},0.05f..0.95f)
    }
    OutlinedButton(onClick={onToggleAutoScroll(false);modify{ReaderFocusOptions()}},modifier=Modifier.fillMaxWidth()){
        Text("Reset reading aids")
    }
}

/** Paint-only guide. Only the small edge handle consumes a vertical drag. */
@Composable
internal fun ReaderRulerOverlay(focus: ReaderFocusOptions, onMove:(Float)->Unit, modifier:Modifier=Modifier) {
    if(!focus.ruler)return
    var position by remember(focus.rulerPosition){mutableFloatStateOf(focus.rulerPosition.coerceIn(.05f,.95f))}
    val move by rememberUpdatedState(onMove)
    val accent=MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier) {
        val h=constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val y = maxHeight*position
        Canvas(Modifier.matchParentSize()) {
            val center=size.height*position
            val opacity=focus.rulerOpacity.coerceIn(8,80)/100f
            if(focus.rulerStyle==ReaderRulerStyle.BAND) {
                val half=focus.rulerHeight.dp.toPx()/2
                val top=(center-half).coerceIn(0f,size.height)
                val bottom=(center+half).coerceIn(0f,size.height)
                drawRect(Color.Black.copy(alpha=opacity),size=Size(size.width,top))
                drawRect(Color.Black.copy(alpha=opacity),topLeft=Offset(0f,bottom),size=Size(size.width,size.height-bottom))
            }else {
                drawLine(accent.copy(alpha=opacity),Offset(0f,center),Offset(size.width,center),strokeWidth=3.dp.toPx())
            }
        }
        Box(Modifier.align(Alignment.TopEnd).offset(y=(y-16.dp).coerceIn(0.dp,(maxHeight-32.dp).coerceAtLeast(0.dp)))
            .size(width=16.dp,height=32.dp).background(accent.copy(alpha=.82f),RoundedCornerShape(topStart=8.dp,bottomStart=8.dp))
            .testTag("reader_ruler_drag_handle").semantics { contentDescription="Move reading ruler" }
            .pointerInput(h) {
                detectVerticalDragGestures(onDragEnd={move(position)},onDragCancel={move(position)}){change,amount->
                    change.consume()
                    position=(position+amount/h).coerceIn(.05f,.95f)
                }
            })
    }
}
