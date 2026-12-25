package com.example.data.prefs

import org.junit.Assert.*
import org.junit.Test

class ReaderToolbarSettingsTest {
    @Test fun defaultMatchesRequestedScreenshot(){
        val original=ReaderToolbarSettings()
        assertEquals(listOf(ReaderToolbarAction.SEARCH,ReaderToolbarAction.CONTENTS,ReaderToolbarAction.BOOKMARK),original.top)
        assertEquals(listOf(ReaderToolbarAction.PREVIOUS,ReaderToolbarAction.MODE,ReaderToolbarAction.THEMES,
            ReaderToolbarAction.LISTEN,ReaderToolbarAction.OPTIONS,ReaderToolbarAction.NEXT),original.bottom)
        assertFalse(original.showSeek)
    }
    @Test fun moveBetweenBarsAndMenuNeverDuplicatesOrLosesAction(){
        var layout=ReaderToolbarSettings()
        for(action in ReaderToolbarAction.entries)layout=layout.move(action,ToolbarPlacement.TOP)
        assertEquals(ReaderToolbarAction.entries.size,layout.top.size)
        assertTrue(layout.bottom.isEmpty())
        for(action in ReaderToolbarAction.entries)layout=layout.move(action,ToolbarPlacement.MENU)
        assertTrue(layout.top.isEmpty());assertTrue(layout.bottom.isEmpty())
        assertEquals(ReaderToolbarAction.entries.toSet(),layout.menuOnly().toSet())
        layout=layout.move(ReaderToolbarAction.SEARCH,ToolbarPlacement.BOTTOM)
            .move(ReaderToolbarAction.PRONUNCIATION,ToolbarPlacement.BOTTOM)
            .move(ReaderToolbarAction.SEARCH,ToolbarPlacement.TOP)
        assertEquals(listOf(ReaderToolbarAction.SEARCH),layout.top)
        assertEquals(listOf(ReaderToolbarAction.PRONUNCIATION),layout.bottom)
    }
    @Test fun customOrderAndEmptyBarsAndHiddenSeekRoundTrip(){
        val empty=ReaderToolbarSettings(emptyList(),emptyList(),false)
        assertEquals(empty,ReaderToolbarSettings.decode(empty.encode()))
        val custom=ReaderToolbarSettings().move(ReaderToolbarAction.SEARCH,ToolbarPlacement.BOTTOM)
            .reorder(ReaderToolbarAction.SEARCH,-3).copy(showSeek=false)
        assertEquals(ReaderToolbarAction.SEARCH,custom.bottom[2])
        assertEquals(custom,ReaderToolbarSettings.decode(custom.encode()))
    }
    @Test fun bottomNavigationStaysAtEdgesWhenMiddleActionsMoveOrMultiply(){
        val initial=ReaderToolbarSettings(top=emptyList(), bottom=listOf(
            ReaderToolbarAction.NEXT,ReaderToolbarAction.SEARCH,ReaderToolbarAction.PREVIOUS,
            ReaderToolbarAction.IMAGES,ReaderToolbarAction.CONTENTS,ReaderToolbarAction.THEMES,
            ReaderToolbarAction.LISTEN,ReaderToolbarAction.OPTIONS))
        val normalized=initial.normalized()
        assertEquals(ReaderToolbarAction.PREVIOUS,normalized.bottom.first())
        assertEquals(ReaderToolbarAction.NEXT,normalized.bottom.last())
        assertEquals(initial.bottom.toSet(),normalized.bottom.toSet())
        assertEquals(normalized,normalized.reorder(ReaderToolbarAction.NEXT,-9))
        assertEquals(normalized,normalized.reorder(ReaderToolbarAction.PREVIOUS,9))
        val moved=normalized.reorder(ReaderToolbarAction.SEARCH,99)
        assertEquals(ReaderToolbarAction.SEARCH,moved.bottom[moved.bottom.lastIndex-1])
        assertEquals(ReaderToolbarAction.NEXT,moved.bottom.last())
        val withoutPrevious=moved.move(ReaderToolbarAction.PREVIOUS,ToolbarPlacement.MENU)
        assertFalse(withoutPrevious.bottom.contains(ReaderToolbarAction.PREVIOUS))
        val restored=withoutPrevious.move(ReaderToolbarAction.PREVIOUS,ToolbarPlacement.BOTTOM)
        assertEquals(ReaderToolbarAction.PREVIOUS,restored.bottom.first())
        val top=restored.move(ReaderToolbarAction.NEXT,ToolbarPlacement.TOP)
        assertTrue(top.top.contains(ReaderToolbarAction.NEXT))
        assertFalse(top.bottom.contains(ReaderToolbarAction.NEXT))
        assertEquals(restored,ReaderToolbarSettings.decode(restored.encode()))
    }
    @Test fun previouslySavedLayoutAndSeekAreNotOverwritten(){
        val saved = """{"top":["SEARCH","IMAGES","BOOKMARK"],"bottom":["CONTENTS","MODE","DAY_NIGHT","THEMES","LISTEN","OPTIONS"],"showSeek":true}"""
        val layout = ReaderToolbarSettings.decode(saved)
        assertEquals(ReaderToolbarAction.IMAGES, layout.top[1])
        assertEquals(ReaderToolbarAction.DAY_NIGHT, layout.bottom[2])
        assertTrue(layout.showSeek)
        assertEquals(layout, ReaderToolbarSettings.decode(layout.encode()))
        assertEquals(ReaderToolbarSettings(), ReaderToolbarSettings.decode(null))
    }
    @Test fun malformedAndFutureActionIdsAreSafe(){
        val raw="""{"top":["SEARCH","SEARCH","FUTURE"],"bottom":["SEARCH","THEMES"],"showSeek":false}"""
        val decoded=ReaderToolbarSettings.decode(raw)
        assertEquals(listOf(ReaderToolbarAction.SEARCH),decoded.top)
        assertEquals(listOf(ReaderToolbarAction.THEMES),decoded.bottom)
        assertFalse(decoded.showSeek)
        assertEquals(ReaderToolbarSettings(),ReaderToolbarSettings.decode("broken"))
        assertTrue(decoded.menuOnly().contains(ReaderToolbarAction.CUSTOMIZE))
    }
}
