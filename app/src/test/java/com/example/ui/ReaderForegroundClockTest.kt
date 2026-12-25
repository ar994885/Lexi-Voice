package com.example.ui

import org.junit.Assert.*
import org.junit.Test

class ReaderForegroundClockTest {
    @Test fun pauseAndResumeNeverCountBackgroundOrDuplicateCheckpoint(){
        val clock=ReaderForegroundClock()
        assertEquals(0L,clock.checkpoint(1000,true))
        assertEquals(30_000L,clock.checkpoint(31_000,true))
        assertEquals(500L,clock.checkpoint(31_500,false))
        assertEquals(0L,clock.checkpoint(31_500,false))
        assertEquals(0L,clock.checkpoint(999_999,true))
        assertEquals(1_000L,clock.checkpoint(1_000_999,false))
        assertEquals(0L,clock.checkpoint(1_001_000,false))
    }

    @Test fun backwardsClockAndVeryLongStallsAreBounded(){
        val clock=ReaderForegroundClock()
        clock.checkpoint(1000,true)
        assertEquals(0L,clock.checkpoint(999,true))
        assertEquals(60_000L,clock.checkpoint(999_999,true))
    }
}
