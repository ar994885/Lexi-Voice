package com.example.data.prefs

import com.example.data.db.BookEntity

/** Ahead-only comparison for the new explicit reader restore. Within a chapter,
 * chapter-level percentage is not a position: compare real stored anchors. */
internal object ReaderBackupProgress {
    fun isAhead(local:BookEntity,chapter:Int,sentence:Int,offset:Int,pagedRatio:Float):Boolean {
        if(chapter!=local.currentChapterIndex)return chapter>local.currentChapterIndex
        val incomingRatio=pagedRatio.takeIf{it.isFinite()&&it in 0f..1f}
        val currentRatio=local.pagedRatio.takeIf{it.isFinite()&&it in 0f..1f}
        if(incomingRatio!=null&&currentRatio!=null){
            if(kotlin.math.abs(incomingRatio-currentRatio)>.0001f)return incomingRatio>currentRatio
        }
        if(sentence!=local.currentSentenceIndex)return sentence>local.currentSentenceIndex
        // Pixel offsets may differ with fonts/devices. Use only when no better
        // normalized/sentence anchor distinguishes these saved locations.
        if(incomingRatio==null || currentRatio==null)return offset>local.scrollOffset
        return false
    }
}
