package com.example.ui

/**
 * Monotonic foreground time only, independent of saved progress and audio duration.
 * The caller supplies uptime (excludes device deep sleep). A stalled UI cannot add
 * hours in one checkpoint, and cancellation/duplicate pause events do not double-count.
 */
internal class ReaderForegroundClock {
    private var runningSince:Long?=null

    fun checkpoint(now:Long,active:Boolean):Long {
        val previous=runningSince
        runningSince=if(active)now else null
        return if(previous==null || now<previous)0L else (now-previous).coerceAtMost(60_000L)
    }
}
