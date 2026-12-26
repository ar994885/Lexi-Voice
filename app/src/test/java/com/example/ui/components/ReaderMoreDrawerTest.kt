package com.example.ui.components

import com.example.data.prefs.ReaderToolbarAction
import com.example.data.prefs.ReaderToolbarSettings
import com.example.data.prefs.ToolbarPlacement
import org.junit.Assert.*
import org.junit.Test

class ReaderMoreDrawerTest {
    @Test fun defaultSettingsCoverEveryActionExactlyOnce() {
        val defaults = ReaderToolbarSettings()
        val sections = buildMoreDrawerSections(defaults)

        assertEquals(defaults.top, sections.toolbarTop)
        assertEquals(defaults.bottom, sections.toolbarBottom)
        assertEquals(defaults.top.size + defaults.bottom.size, sections.toolbarShortcutCount)

        val listed = sections.allListedActions(includeHeaderCustomize = true)
        assertEquals(ReaderToolbarAction.entries.size, listed.size)
        assertEquals(ReaderToolbarAction.entries.toSet(), listed.toSet())
    }

    @Test fun movingActionsUpdatesDynamicGroupsAndPreservesOrder() {
        val custom = ReaderToolbarSettings()
            .move(ReaderToolbarAction.SEARCH, ToolbarPlacement.MENU)
            .move(ReaderToolbarAction.CAST, ToolbarPlacement.TOP)
            .move(ReaderToolbarAction.PRONUNCIATION, ToolbarPlacement.BOTTOM)
            .move(ReaderToolbarAction.CUSTOMIZE, ToolbarPlacement.BOTTOM)

        val sections = buildMoreDrawerSections(custom)
        assertTrue(sections.reading.contains(ReaderToolbarAction.SEARCH))
        assertFalse(sections.toolbarTop.contains(ReaderToolbarAction.SEARCH))
        assertTrue(sections.toolbarTop.contains(ReaderToolbarAction.CAST))
        assertFalse(sections.audio.contains(ReaderToolbarAction.CAST))
        assertTrue(sections.toolbarBottom.contains(ReaderToolbarAction.PRONUNCIATION))
        assertFalse(sections.audio.contains(ReaderToolbarAction.PRONUNCIATION))
        assertTrue(sections.toolbarBottom.contains(ReaderToolbarAction.CUSTOMIZE))
        assertFalse(sections.book.contains(ReaderToolbarAction.CUSTOMIZE))

        val listedNoDupHeader = sections.allListedActions(includeHeaderCustomize = false)
        assertEquals(ReaderToolbarAction.entries.size, listedNoDupHeader.size)
        assertEquals(ReaderToolbarAction.entries.toSet(), listedNoDupHeader.toSet())
    }

    @Test fun emptyBarsPlaceAllActionsIntoMenuGroupsWithZeroLoss() {
        val empty = ReaderToolbarSettings(top = emptyList(), bottom = emptyList(), showSeek = false)
        val sections = buildMoreDrawerSections(empty)
        assertEquals(0, sections.toolbarShortcutCount)
        assertTrue(sections.toolbarTop.isEmpty())
        assertTrue(sections.toolbarBottom.isEmpty())
        val listed = sections.allListedActions(includeHeaderCustomize = true)
        assertEquals(ReaderToolbarAction.entries.size, listed.size)
        assertEquals(ReaderToolbarAction.entries.toSet(), listed.toSet())
    }
}
