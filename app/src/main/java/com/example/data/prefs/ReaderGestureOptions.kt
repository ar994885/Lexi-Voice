package com.example.data.prefs

import org.json.JSONArray
import org.json.JSONObject

enum class ReaderTapAction(val label: String) {
    MENU("Menu"), PREVIOUS_PAGE("Prev page"), NEXT_PAGE("Next page"),
    CONTENTS("Contents"), MARKS("Marks"), BOOKMARK("Bookmark"),
    PREVIOUS_CHAPTER("Prev chapter"), NEXT_CHAPTER("Next chapter"), TTS("Read aloud"), OPTIONS("Options"), NONE("None")
}

enum class ReaderFooterAction(val label:String) {
    NONE("Disabled"), BOOK_INFO("Book info"), MARKS("Marks"), CONTENTS("Contents")
}

/** All new gesture handling starts off, preserving the legacy all-area center tap. */
data class ReaderGestureOptions(
    val leftBrightness: Boolean = false,
    val rightFontSize: Boolean = false,
    val pinchFontSize: Boolean = false,
    val invertVolume: Boolean = false,
    val turnHaptics: Boolean = false,
    val immersive: Boolean = false,
    val customTapZones: Boolean = false,
    val separateTapMaps: Boolean = false,
    val globalMap: List<ReaderTapAction> = defaultMap(),
    val pagedMap: List<ReaderTapAction> = defaultMap(),
    val scrollMap: List<ReaderTapAction> = defaultMap(),
    val footerLeft: ReaderFooterAction = ReaderFooterAction.NONE,
    val footerRight: ReaderFooterAction = ReaderFooterAction.NONE
) {
    fun mapFor(paged:Boolean):List<ReaderTapAction> = normalizeMap(if(!separateTapMaps)globalMap else if(paged)pagedMap else scrollMap)
    fun setZone(paged:Boolean, index:Int, action:ReaderTapAction):ReaderGestureOptions {
        if(index !in 0..8 || index==4) return this
        val next=mapFor(paged).toMutableList().apply{set(index,action)}.toList()
        return if(!separateTapMaps)copy(globalMap=next) else if(paged)copy(pagedMap=next) else copy(scrollMap=next)
    }
    fun encode():String=JSONObject().put("left",leftBrightness).put("right",rightFontSize)
        .put("pinch",pinchFontSize).put("invertVolume",invertVolume).put("haptics",turnHaptics)
        .put("immersive",immersive).put("customTapZones",customTapZones).put("separate",separateTapMaps)
        .put("global",JSONArray(normalizeMap(globalMap).map{it.name}))
        .put("paged",JSONArray(normalizeMap(pagedMap).map{it.name}))
        .put("scroll",JSONArray(normalizeMap(scrollMap).map{it.name}))
        .put("footerLeft",footerLeft.name).put("footerRight",footerRight.name).toString()
    companion object {
        fun defaultMap():List<ReaderTapAction> = listOf(
            ReaderTapAction.CONTENTS,ReaderTapAction.MENU,ReaderTapAction.MARKS,
            ReaderTapAction.PREVIOUS_PAGE,ReaderTapAction.MENU,ReaderTapAction.NEXT_PAGE,
            ReaderTapAction.PREVIOUS_CHAPTER,ReaderTapAction.MENU,ReaderTapAction.NEXT_CHAPTER)
        fun normalizeMap(value:List<ReaderTapAction>):List<ReaderTapAction> =
            if(value.size!=9)defaultMap() else value.mapIndexed{i,v->if(i==4)ReaderTapAction.MENU else v}
        fun decode(raw:String?):ReaderGestureOptions=runCatching{
            val j=JSONObject(raw ?: "{}")
            fun map(key:String):List<ReaderTapAction>{
                val arr=j.optJSONArray(key) ?: return defaultMap()
                return normalizeMap((0 until arr.length().coerceAtMost(10)).map{i->
                    runCatching{ReaderTapAction.valueOf(arr.optString(i))}.getOrDefault(ReaderTapAction.MENU)})
            }
            ReaderGestureOptions(j.optBoolean("left"),j.optBoolean("right"),j.optBoolean("pinch"),
                j.optBoolean("invertVolume"),j.optBoolean("haptics"),j.optBoolean("immersive"),
                j.optBoolean("customTapZones"),j.optBoolean("separate"),map("global"),map("paged"),map("scroll"),
                ReaderFooterAction.entries.firstOrNull{it.name==j.optString("footerLeft")} ?: ReaderFooterAction.NONE,
                ReaderFooterAction.entries.firstOrNull{it.name==j.optString("footerRight")} ?: ReaderFooterAction.NONE)
        }.getOrDefault(ReaderGestureOptions())
    }
}

enum class ReaderGestureKind { BRIGHTNESS,FONT_SIZE }
data class ReaderGestureValue(val kind:ReaderGestureKind,val value:Float)
internal enum class ReaderGestureEvent { DOWN,MOVE,SECOND_DOWN,POINTER_UP,UP,CANCEL }
internal data class ReaderGestureResult(val consumed:Boolean=false,val captureNow:Boolean=false,
    val preview:ReaderGestureValue?=null,val finished:Boolean=false,val commit:ReaderGestureValue?=null)

/**
 * Input-only recognizer. Candidate drags remain normal WebView gestures until
 * vertical or pinch slop is crossed. Long presses and horizontal swipes yield;
 * a captured two-finger gesture drains the remaining finger after commit.
 */
internal class ReaderGestureRecognizer {
    private enum class Candidate { LEFT, RIGHT, PINCH }
    private var candidate:Candidate?=null
    private var startX=0f;private var startY=0f;private var startSpan=0f;private var startTime=0L
    private var startBrightness=.7f;private var startFont=19f
    private var active=false; private var draining=false; private var last:ReaderGestureValue?=null
    fun handle(event:ReaderGestureEvent,x:Float,y:Float,span:Float,time:Long,width:Float,height:Float,slop:Float,
        longPressMs:Long, options:ReaderGestureOptions,brightness:Float,fontSize:Float,blocked:Boolean):ReaderGestureResult {
        if(event==ReaderGestureEvent.DOWN) {
            candidate=null;active=false;draining=false;last=null
            startX=x;startY=y;startTime=time;startBrightness=brightness.coerceIn(.05f,1f);startFont=fontSize.coerceIn(12f,36f)
            if(!blocked && width>0f) candidate=when{
                options.leftBrightness && x<=width*.15f->Candidate.LEFT
                options.rightFontSize && x>=width*.85f->Candidate.RIGHT
                else->null
            }
            return ReaderGestureResult()
        }
        if(draining) {
            if(event==ReaderGestureEvent.UP||event==ReaderGestureEvent.CANCEL)draining=false
            return ReaderGestureResult(consumed=true)
        }
        if(blocked || event==ReaderGestureEvent.CANCEL) {
            val was=active;active=false;candidate=null;last=null
            return ReaderGestureResult(consumed=was,finished=was)
        }
        if(event==ReaderGestureEvent.SECOND_DOWN) {
            if(active && candidate!=Candidate.PINCH) {
                active=false;candidate=null;last=null;draining=true
                return ReaderGestureResult(consumed=true,finished=true)
            }
            if(!active && options.pinchFontSize && span>0f) {candidate=Candidate.PINCH;startSpan=span;startFont=fontSize.coerceIn(12f,36f)}
            else if(!active)candidate=null
            return ReaderGestureResult(consumed=active)
        }
        if(event==ReaderGestureEvent.UP || event==ReaderGestureEvent.POINTER_UP) {
            val was=active;val value=last;active=false;candidate=null;last=null
            if(was && event==ReaderGestureEvent.POINTER_UP)draining=true
            return ReaderGestureResult(consumed=was,finished=was,commit=if(was)value else null)
        }
        if(event!=ReaderGestureEvent.MOVE || candidate==null)return ReaderGestureResult()
        var capture=false
        val dx=x-startX;val dy=y-startY
        val c=candidate!!
        if(!active) {
            if(c==Candidate.PINCH) {
                if(span<=0f || kotlin.math.abs(span-startSpan)<slop)return ReaderGestureResult()
            } else {
                if(time-startTime>=longPressMs || kotlin.math.abs(dx)>slop && kotlin.math.abs(dx)>kotlin.math.abs(dy)*1.1f) {
                    candidate=null;return ReaderGestureResult()
                }
                if(kotlin.math.abs(dy)<slop || kotlin.math.abs(dy)<kotlin.math.abs(dx)*1.2f)return ReaderGestureResult()
            }
            active=true;capture=true
        }
        val value=when(c) {
            Candidate.LEFT->ReaderGestureValue(ReaderGestureKind.BRIGHTNESS,(startBrightness-dy/(height*.8f).coerceAtLeast(1f)).coerceIn(.05f,1f))
            Candidate.RIGHT->ReaderGestureValue(ReaderGestureKind.FONT_SIZE,(startFont-dy/(height*.65f).coerceAtLeast(1f)*24f).coerceIn(12f,36f))
            Candidate.PINCH->ReaderGestureValue(ReaderGestureKind.FONT_SIZE,(startFont*span/startSpan.coerceAtLeast(1f)).coerceIn(12f,36f))
        }
        last=value
        return ReaderGestureResult(consumed=true,captureNow=capture,preview=value)
    }
}
