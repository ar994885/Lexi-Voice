package com.example.data.prefs
import org.junit.Assert.*
import org.junit.Test

class ReaderGestureOptionsTest {
    private val opts=ReaderGestureOptions(leftBrightness=true,rightFontSize=true,pinchFontSize=true)
    private fun ReaderGestureRecognizer.event(event:ReaderGestureEvent,x:Float=20f,y:Float=300f,span:Float=0f,time:Long=0,
        config:ReaderGestureOptions=opts,blocked:Boolean=false)=handle(event,x,y,span,time,400f,800f,12f,400,config,.5f,20f,blocked)
    @Test fun defaultsPreserveOldControlsAndMapsHaveMenuRecovery(){
        val defaults=ReaderGestureOptions()
        assertEquals(defaults,ReaderGestureOptions.decode(null))
        assertFalse(defaults.customTapZones)
        assertFalse(defaults.leftBrightness)
        assertFalse(defaults.rightFontSize)
        assertFalse(defaults.pinchFontSize)
        val changed=defaults.copy(customTapZones=true).setZone(false,4,ReaderTapAction.NONE)
        assertEquals(ReaderTapAction.MENU,changed.mapFor(false)[4])
        val malformed=ReaderGestureOptions.decode("""{"customTapZones":true,"global":["NONE","NONE","NONE","NONE","NONE","NONE","NONE","NONE","NONE"]}""")
        assertEquals(ReaderTapAction.MENU,malformed.mapFor(true)[4])
    }
    @Test fun perModeMapsAreSeparateAndRoundtrip(){
        val g=opts.copy(customTapZones=true,separateTapMaps=true,invertVolume=true,immersive=true,turnHaptics=true)
            .setZone(true,0,ReaderTapAction.TTS).setZone(false,0,ReaderTapAction.BOOKMARK)
        assertEquals(ReaderTapAction.TTS,g.mapFor(true)[0])
        assertEquals(ReaderTapAction.BOOKMARK,g.mapFor(false)[0])
        assertEquals(g,ReaderGestureOptions.decode(g.encode()))
    }
    @Test fun edgeRequiresVerticalSlopAndCommitsOnlyOnRelease(){
        val r=ReaderGestureRecognizer()
        assertFalse(r.event(ReaderGestureEvent.DOWN).consumed)
        assertFalse(r.event(ReaderGestureEvent.MOVE,y=295f,time=20).consumed)
        val capture=r.event(ReaderGestureEvent.MOVE,y=260f,time=50)
        assertTrue(capture.captureNow)
        assertTrue(capture.consumed)
        assertEquals(ReaderGestureKind.BRIGHTNESS,capture.preview!!.kind)
        assertTrue(capture.preview!!.value>.5f)
        assertNull(capture.commit)
        val finish=r.event(ReaderGestureEvent.UP,y=260f,time=60)
        assertTrue(finish.finished)
        assertEquals(capture.preview,finish.commit)
    }
    @Test fun horizontalLongPressAndSelectionRemainWithRenderer(){
        val r=ReaderGestureRecognizer()
        r.event(ReaderGestureEvent.DOWN)
        assertFalse(r.event(ReaderGestureEvent.MOVE,x=90f,y=303f,time=20).consumed)
        assertFalse(r.event(ReaderGestureEvent.MOVE,y=200f,time=30).consumed)
        r.event(ReaderGestureEvent.DOWN,time=500)
        assertFalse(r.event(ReaderGestureEvent.MOVE,y=180f,time=950).consumed)
        r.event(ReaderGestureEvent.DOWN,blocked=true)
        assertFalse(r.event(ReaderGestureEvent.MOVE,y=150f,time=80,blocked=true).consumed)
    }
    @Test fun pinchDrainsRemainingPointerAndCancelNeverCommits(){
        val r=ReaderGestureRecognizer()
        r.event(ReaderGestureEvent.DOWN,x=200f)
        r.event(ReaderGestureEvent.SECOND_DOWN,x=200f,span=100f,time=10)
        val small=r.event(ReaderGestureEvent.MOVE,x=200f,span=105f,time=20)
        assertFalse(small.consumed)
        val large=r.event(ReaderGestureEvent.MOVE,x=200f,span=140f,time=30)
        assertTrue(large.captureNow)
        assertEquals(28f,large.preview!!.value,0.001f)
        val finish=r.event(ReaderGestureEvent.POINTER_UP,x=200f,span=140f,time=40)
        assertEquals(large.preview,finish.commit)
        assertTrue(r.event(ReaderGestureEvent.MOVE,x=200f,time=50).consumed)
        assertTrue(r.event(ReaderGestureEvent.UP,x=200f,time=60).consumed)
        r.event(ReaderGestureEvent.DOWN,x=380f)
        assertTrue(r.event(ReaderGestureEvent.MOVE,x=380f,y=235f,time=70).captureNow)
        val cancel=r.event(ReaderGestureEvent.CANCEL)
        assertTrue(cancel.finished);assertNull(cancel.commit)
    }

    @Test fun footerCornersAndOptionsTapZoneRoundTripWithoutChangingDefaults(){
        val old=ReaderGestureOptions.decode("{}")
        assertEquals(ReaderFooterAction.NONE,old.footerLeft)
        assertEquals(ReaderFooterAction.NONE,old.footerRight)
        val changed=old.copy(footerLeft=ReaderFooterAction.BOOK_INFO,footerRight=ReaderFooterAction.CONTENTS,
            globalMap=old.globalMap.mapIndexed{i,v->if(i==0)ReaderTapAction.OPTIONS else v})
        assertEquals(changed,ReaderGestureOptions.decode(changed.encode()))
        assertEquals(ReaderTapAction.MENU,changed.mapFor(true)[4])
    }
}
