package com.example.ui.components

import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.json.JSONObject

/**
 * Opt-in native Window frame metrics, coalesced to one report per second.
 * No continuous polling, no JS bridge traffic, and not represented as
 * physical WebView compositor FPS or measure of TTS engine latency.
 */
@Composable
internal fun ReaderPerformanceHud(window:Window?,modifier:Modifier=Modifier,onSample:(ReaderFrameSummary)->Unit = {}) {
    val latestSample by rememberUpdatedState(onSample)
    var report by remember(window){mutableStateOf(if(window==null)"UI frame metrics unavailable" else "Collecting UI frames…")}
    DisposableEffect(window){
        if(window==null)return@DisposableEffect onDispose{}
        var count=0;var slow=0;var dropped=0;var duration=0.0
        val startTime=android.os.SystemClock.elapsedRealtime()
        var start=startTime
        val session=ReaderFrameAccumulator()
        val listener=Window.OnFrameMetricsAvailableListener{_,metrics,droppedReports->
            val ns=metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            session.add(ns,droppedReports)
            if(ns>0){
                val ms=ns/1_000_000.0
                // Conservative 16.7 ms reference, explicitly labelled rather than
                // a claim about the actual refresh rate of a variable-refresh panel.
                count++;duration+=ms;if(ms>16.7)slow++
            }
            dropped+=droppedReports
            val now=android.os.SystemClock.elapsedRealtime()
            if(now-start>=1000 && count>0){
                report=String.format(Locale.US,"UI avg %.1f ms · >16.7 ms %d/%d · missed reports %d",duration/count,slow,count,dropped)
                latestSample(session.snapshot(now-startTime))
                count=0;slow=0;dropped=0;duration=0.0;start=now
            }
        }
        val registered=runCatching{window.addOnFrameMetricsAvailableListener(listener,Handler(Looper.getMainLooper()))}.isSuccess
        if(!registered)report="UI frame metrics unavailable"
        onDispose{if(registered)runCatching{window.removeOnFrameMetricsAvailableListener(listener)}}
    }
    Surface(modifier=modifier.testTag("reader_performance_hud"),shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh){
        Text(report,style=MaterialTheme.typography.labelSmall,modifier=Modifier.padding(horizontal=8.dp,vertical=5.dp))
    }
}


internal data class ReaderFrameSummary(val elapsedMillis:Long,val frames:Long,val averageMs:Double,
    val p95UpperMs:Int,val slowFrames:Long,val droppedReports:Long) {
    fun toJson(mode:String):String=JSONObject().put("mode",mode).put("source","Android Window.FrameMetrics")
        .put("elapsedMillis",elapsedMillis).put("frames",frames).put("averageMs",averageMs)
        .put("p95UpperMs",p95UpperMs).put("p95Overflow",p95UpperMs==251)
        .put("referenceMs",16.7).put("overReference",slowFrames).put("missedReports",droppedReports)
        .put("note","Window UI frame metric, not measured WebView compositor FPS. Percentile bucket 251 denotes >250 ms.").toString(2)
}

/** Fixed-size histogram, O(1) per frame, one percentile scan at most once per second. */
internal class ReaderFrameAccumulator {
    private val bins=LongArray(252)
    private var count=0L
    private var slow=0L
    private var drops=0L
    private var total=0.0
    fun add(durationNs:Long,dropped:Int) {
        drops+=dropped.coerceAtLeast(0)
        if(durationNs<=0L)return
        val ms=durationNs/1_000_000.0
        count++;total+=ms;if(ms>16.7)slow++
        bins[kotlin.math.ceil(ms).toInt().coerceIn(1,251)]++
    }
    fun snapshot(elapsed:Long):ReaderFrameSummary {
        val target=kotlin.math.ceil(count*.95).toLong()
        var sum=0L
        var p95=0
        if(count>0)for(i in bins.indices){sum+=bins[i];if(sum>=target){p95=i;break}}
        return ReaderFrameSummary(elapsed.coerceAtLeast(0),count,if(count==0L)0.0 else total/count,p95,slow,drops)
    }
}
