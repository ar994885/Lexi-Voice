package com.example.ui.components

import org.junit.Assert.*
import org.junit.Test

class PagedTapTrackerTest {
    private fun tap(tracker: PagedTapTracker, x: Float, y: Float, w: Int, h: Int, at: Long): Int? {
        tracker.down(x,y,w,h,at,false)
        tracker.up(x,y,w,h,at+50,12f,500,false)
        return tracker.consume(at+60)
    }

    @Test fun allNinePhysicalZonesAreIndependentOfPageAndScreenScale() {
        val tracker=PagedTapTracker()
        for ((w,h) in listOf(360 to 800,1080 to 2400,800 to 360,1200 to 900)) {
            for(row in 0..2) for(col in 0..2) {
                val x = w * (col + .5f) / 3f
                val y = h * (row + .5f) / 3f
                assertEquals(row*3+col,tap(tracker,x,y,w,h,1000L+row*300+col*100))
            }
        }
    }

    @Test fun aTapIsOneShotAndExpiredTapCannotOpenContents() {
        val t=PagedTapTracker()
        assertEquals(4,tap(t,180f,400f,360,800,1000))
        assertNull(t.consume(1070))
        t.down(20f,20f,360,800,2000,false)
        t.up(20f,20f,360,800,2050,12f,500,false)
        assertNull(t.consume(2900))
        assertNull(t.consume(2901))
        assertEquals(4,PagedTapTracker().consume(1000)) // keyboard / accessibility
    }

    @Test fun swipeEvenReturningToStartNeverBecomesTap() {
        val t=PagedTapTracker()
        t.down(180f,400f,360,800,1000,false)
        t.move(20f,400f,1010,12f,false)
        t.move(180f,400f,1020,12f,false)
        t.up(180f,400f,360,800,1030,12f,500,false)
        assertNull(t.consume(1040))
        assertEquals(5,tap(t,340f,400f,360,800,2000))
    }

    @Test fun cancellationLongPressPinchResizeAndSelectionDoNotDispatch() {
        val t=PagedTapTracker()
        t.down(180f,400f,360,800,1000,false)
        t.cancel(1010)
        t.up(180f,400f,360,800,1020,12f,500,false)
        assertNull(t.consume(1030))
        t.down(180f,400f,360,800,2000,false)
        t.up(180f,400f,360,800,2600,12f,500,false)
        assertNull(t.consume(2610))
        t.down(180f,400f,360,800,3000,true)
        t.up(180f,400f,360,800,3050,12f,500,false)
        assertNull(t.consume(3060))
        t.down(180f,400f,360,800,4000,false)
        t.up(180f,400f,400,800,4050,12f,500,false)
        assertNull(t.consume(4060))
    }

    @Test fun genuineTopLeftTapStillWorksAndBoundaryIsNotDefaulted() {
        val t=PagedTapTracker()
        assertEquals(0,tap(t,0f,0f,360,800,1000))
        assertEquals(1,tap(t,120f,80f,360,800,2000))
        assertEquals(8,tap(t,359f,799f,360,800,3000))
        assertNull(tap(t,360f,800f,360,800,4000))
    }
}
