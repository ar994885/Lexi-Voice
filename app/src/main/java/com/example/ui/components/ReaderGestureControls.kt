package com.example.ui.components

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.prefs.ReaderGestureEvent
import com.example.data.prefs.ReaderFooterAction
import com.example.data.prefs.ReaderGestureOptions
import com.example.data.prefs.ReaderGestureRecognizer
import com.example.data.prefs.ReaderGestureValue
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.ReaderTapAction
import kotlin.math.hypot

data class ReaderGestureControls(
    val options:ReaderGestureOptions,
    val brightness:Float,
    val fontSize:Float,
    val onPreview:(ReaderGestureValue)->Unit,
    val onFinished:(ReaderGestureValue?)->Unit
)

/** Native adapter shared by both renderer views; no new gesture overlay. */
internal class ReaderGestureHandler {
    private val recognizer=ReaderGestureRecognizer()
    fun handle(view:View,event:MotionEvent,controls:ReaderGestureControls?,blocked:Boolean,cancelNative:()->Unit):Boolean{
        if(controls==null)return false
        val action=when(event.actionMasked){
            MotionEvent.ACTION_DOWN->ReaderGestureEvent.DOWN
            MotionEvent.ACTION_MOVE->ReaderGestureEvent.MOVE
            MotionEvent.ACTION_POINTER_DOWN->ReaderGestureEvent.SECOND_DOWN
            MotionEvent.ACTION_POINTER_UP->ReaderGestureEvent.POINTER_UP
            MotionEvent.ACTION_UP->ReaderGestureEvent.UP
            MotionEvent.ACTION_CANCEL->ReaderGestureEvent.CANCEL
            else->return false
        }
        val span=if(event.pointerCount>=2)hypot(event.getX(1)-event.getX(0),event.getY(1)-event.getY(0)) else 0f
        val config=ViewConfiguration.get(view.context)
        val result=recognizer.handle(action,event.x,event.y,span,event.eventTime,view.width.toFloat(),view.height.toFloat(),
            config.scaledTouchSlop.toFloat().coerceAtLeast(1f),ViewConfiguration.getLongPressTimeout().toLong(),
            controls.options,controls.brightness,controls.fontSize,blocked)
        if(result.captureNow)cancelNative()
        result.preview?.let(controls.onPreview)
        if(result.finished)controls.onFinished(result.commit)
        return result.consumed
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderGestureOptionsControls(settings:ReaderSettings, update:((ReaderSettings)->ReaderSettings)->Unit){
    val g=settings.gestures
    fun modify(transform:(ReaderGestureOptions)->ReaderGestureOptions)=update{it.copy(gestures=transform(it.gestures))}
    Text("Reader gestures",style=MaterialTheme.typography.titleMedium)
    ReaderSwitchRow("Left edge brightness","Swipe vertically on the left 15% of the page",g.leftBrightness,"reader_gesture_brightness"){v->modify{it.copy(leftBrightness=v)}}
    ReaderSwitchRow("Right edge font size","Swipe vertically; apply text size when released",g.rightFontSize,"reader_gesture_font"){v->modify{it.copy(rightFontSize=v)}}
    ReaderSwitchRow("Pinch to resize text","Two fingers, apply typography after release",g.pinchFontSize,"reader_gesture_pinch"){v->modify{it.copy(pinchFontSize=v)}}
    if(settings.volumeKeysTurnPages) ReaderSwitchRow("Invert volume keys","Volume Up moves forward; Volume Down moves back",g.invertVolume,"reader_gesture_invert_volume"){v->modify{it.copy(invertVolume=v)}}
    ReaderSwitchRow("Page-turn haptics","A small tactile tick for committed page turns",g.turnHaptics,"reader_gesture_haptics"){v->modify{it.copy(turnHaptics=v)}}
    ReaderSwitchRow("Immersive reading","Hide phone status and navigation bars in the reader",g.immersive,"reader_gesture_immersive"){v->modify{it.copy(immersive=v)}}
    HorizontalDivider()
    Text("Tap zones",style=MaterialTheme.typography.titleMedium)
    ReaderSwitchRow("Custom tap zones","Off preserves LexiVoice's existing tap-anywhere controls",g.customTapZones,"reader_gesture_zones"){v->modify{it.copy(customTapZones=v)}}
    if(g.customTapZones){
        ReaderSwitchRow("Separate paged and scroll maps","Customize each reading mode independently",g.separateTapMaps,"reader_gesture_per_mode"){v->modify{
            if(v && !it.separateTapMaps && it.pagedMap==ReaderGestureOptions.defaultMap() && it.scrollMap==ReaderGestureOptions.defaultMap())
                it.copy(separateTapMaps=true,pagedMap=it.globalMap,scrollMap=it.globalMap)
            else it.copy(separateTapMaps=v)
        }}
        var paged by remember{mutableStateOf(settings.readingMode==com.example.data.prefs.ReaderMode.PAGED)}
        if(g.separateTapMaps)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=paged,onClick={paged=true},label={Text("Paged")})
            FilterChip(selected=!paged,onClick={paged=false},label={Text("Continuous")})
        }
        val map=g.mapFor(paged)
        for(row in 0..2)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for(col in 0..2){
                val index=row*3+col
                var menu by remember(index,paged){mutableStateOf(false)}
                Box(Modifier.weight(1f)){
                    OutlinedButton(
                        enabled=index!=4,onClick={menu=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("reader_tap_zone_$index"),
                        contentPadding=PaddingValues(5.dp)){
                        Text(map[index].label,textAlign=TextAlign.Center,style=MaterialTheme.typography.labelSmall)
                    }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        ReaderTapAction.entries.forEach{action->
                            DropdownMenuItem(text={Text(action.label)},onClick={modify{it.setZone(paged,index,action)};menu=false})
                        }
                    }
                }
            }
        }
        Text("Center always remains Menu. Links, highlights and text selection take priority over tap zones.",style=MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
    Text("Footer corner actions",style=MaterialTheme.typography.titleMedium)
    Text("Only the dedicated bottom status strip responds. Disabled when the footer is hidden.",
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    listOf("Left corner" to g.footerLeft,"Right corner" to g.footerRight).forEachIndexed{i,(label,chosen)->
        Text(label,style=MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            ReaderFooterAction.entries.forEach{action->
                FilterChip(selected=chosen==action,onClick={modify{if(i==0)it.copy(footerLeft=action)else it.copy(footerRight=action)}},
                    label={Text(action.label)})
            }
        }
    }
    OutlinedButton(onClick={modify{ReaderGestureOptions()}},modifier=Modifier.fillMaxWidth()){Text("Reset added gestures")}
}

@Composable
internal fun ReaderGesturePreview(value: State<ReaderGestureValue?>,modifier:Modifier=Modifier){
    val preview=value.value ?: return
    Surface(modifier=modifier,shape=androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        color=MaterialTheme.colorScheme.surfaceContainerHigh,shadowElevation=3.dp){
        Text(if(preview.kind==com.example.data.prefs.ReaderGestureKind.BRIGHTNESS)
            "Brightness ${(preview.value*100).toInt()}%" else "Font size ${preview.value.toInt()} sp",
            modifier=Modifier.padding(horizontal=16.dp,vertical=8.dp),style=MaterialTheme.typography.labelLarge)
    }
}
