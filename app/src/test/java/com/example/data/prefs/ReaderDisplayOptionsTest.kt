package com.example.data.prefs

import org.junit.Assert.*
import org.junit.Test

class ReaderDisplayOptionsTest {
    @Test fun missingOrBrokenOptionsKeepOriginalAppearance() {
        assertEquals(ReaderFooterSettings(), ReaderFooterSettings.decode(null))
        assertEquals(ReaderFooterSettings(), ReaderFooterSettings.decode("not json"))
        assertEquals(ReaderTypographySettings(), ReaderTypographySettings.decode(null))
        assertEquals("", ReaderTypographySettings().css())
    }
    @Test fun footerRoundTripAndClamps() {
        val full = ReaderFooterSettings(false,false,true,true,true,true,true,true,15,22)
        assertEquals(full,ReaderFooterSettings.decode(full.encode()))
        val invalid = ReaderFooterSettings.decode("""{"fontSize":100,"margin":-9}""")
        assertEquals(16,invalid.fontSize)
        assertEquals(4,invalid.margin)
    }
    @Test fun footerSlotsRoundTripLegacyFallbackAndCorruptIsolation() {
        val legacy = ReaderFooterSettings.decode("""{"enabled":true,"title":true,"chapterPages":true,"fontSize":12,"margin":18}""")
        assertEquals(ReaderFooterSlot.LEFT, legacy.titleSlot)
        assertEquals(ReaderFooterSlot.LEFT, legacy.chapterPagesSlot)
        assertEquals(ReaderFooterSlot.LEFT, legacy.bookPagesSlot)
        assertEquals(ReaderFooterSlot.LEFT, legacy.bookProgressSlot)
        assertEquals(ReaderFooterSlot.LEFT, legacy.batterySlot)
        assertEquals(ReaderFooterSlot.LEFT, legacy.clockSlot)

        val custom = ReaderFooterSettings(
            enabled = true,
            title = true,
            chapterPages = true,
            bookProgress = true,
            bookPages = true,
            battery = true,
            clock = true,
            titleSlot = ReaderFooterSlot.CENTER,
            chapterPagesSlot = ReaderFooterSlot.RIGHT,
            bookPagesSlot = ReaderFooterSlot.LEFT,
            bookProgressSlot = ReaderFooterSlot.RIGHT,
            batterySlot = ReaderFooterSlot.LEFT,
            clockSlot = ReaderFooterSlot.CENTER
        )
        assertEquals(custom, ReaderFooterSettings.decode(custom.encode()))

        // One corrupt slot falls back to LEFT without resetting valid sibling slots.
        val partialCorrupt = ReaderFooterSettings.decode(
            """{"titleSlot":"CENTER","chapterPagesSlot":"DIAGONAL","bookProgressSlot":"RIGHT","clockSlot":123}"""
        )
        assertEquals(ReaderFooterSlot.CENTER, partialCorrupt.titleSlot)
        assertEquals(ReaderFooterSlot.LEFT, partialCorrupt.chapterPagesSlot)
        assertEquals(ReaderFooterSlot.RIGHT, partialCorrupt.bookProgressSlot)
        assertEquals(ReaderFooterSlot.LEFT, partialCorrupt.clockSlot)

        // Disabling an item retains its placement for later re-enabling.
        val disabledRetained = custom.copy(title = false)
        assertEquals(ReaderFooterSlot.CENTER, ReaderFooterSettings.decode(disabledRetained.encode()).titleSlot)

        // Reset defaults every placement back to LEFT.
        val reset = ReaderFooterSettings()
        assertEquals(ReaderFooterSlot.LEFT, reset.titleSlot)
        assertEquals(ReaderFooterSlot.LEFT, reset.clockSlot)
    }
    @Test fun resolveFooterSlotsSharesTitleSlotAndPreservesApproxSemantics() {
        val off = resolveReaderFooterSlots(
            settings = ReaderFooterSettings(enabled = false, title = true, battery = true),
            title = "Chapter 1",
            chapterIndex = 0,
            chapterCount = 10,
            chapterRatio = 0.5f,
            currentPage = 1,
            totalPages = 5,
            pagesKnown = true,
            batteryText = "80%"
        )
        assertTrue(off.isEmpty)

        // Compatibility label shares titleSlot even when title toggle is off.
        val compatOnly = resolveReaderFooterSlots(
            settings = ReaderFooterSettings(
                title = false,
                chapterPages = true,
                bookPages = true,
                bookProgress = true,
                battery = true,
                clock = true,
                titleSlot = ReaderFooterSlot.RIGHT,
                chapterPagesSlot = ReaderFooterSlot.CENTER,
                bookPagesSlot = ReaderFooterSlot.CENTER,
                bookProgressSlot = ReaderFooterSlot.LEFT,
                batterySlot = ReaderFooterSlot.LEFT,
                clockSlot = ReaderFooterSlot.RIGHT
            ),
            title = "Hidden Title",
            chapterIndex = 2,
            chapterCount = 10,
            chapterRatio = 0.5f,
            currentPage = 1,
            totalPages = 4,
            pagesKnown = true,
            approximatePages = true,
            compatibilityLabel = "Vertical",
            batteryText = "75%",
            clockText = "09:15"
        )
        assertEquals("25% · 75%", compatOnly.left)
        assertEquals("~2/4 · ~10/40", compatOnly.center)
        assertEquals("Vertical · 09:15", compatOnly.right)

        // Unknown pages omit page counters cleanly with no dangling separators.
        val unknown = resolveReaderFooterSlots(
            settings = ReaderFooterSettings(title = true, chapterPages = true, bookPages = true),
            title = "Chapter 1",
            chapterIndex = 0,
            chapterCount = 10,
            chapterRatio = 0f,
            currentPage = 0,
            totalPages = 0,
            pagesKnown = false
        )
        assertEquals("Chapter 1", unknown.left)
        assertEquals("", unknown.center)
        assertEquals("", unknown.right)
    }
    @Test fun allocateFooterSlotsKeepsTrueCenterAndNeverOverlaps() {
        val wide = com.example.ui.components.allocateFooterSlots(
            totalWidth = 600, gap = 8,
            leftNatural = 40, centerNatural = 80, rightNatural = 120,
            hasLeft = true, hasCenter = true, hasRight = true
        )
        assertEquals(260, wide.centerX)
        assertTrue(wide.leftMax + 8 <= wide.centerX)
        assertTrue(wide.centerX + wide.centerMax + 8 <= 600 - wide.rightMax)

        val narrow = com.example.ui.components.allocateFooterSlots(
            totalWidth = 180, gap = 8,
            leftNatural = 140, centerNatural = 120, rightNatural = 110,
            hasLeft = true, hasCenter = true, hasRight = true
        )
        assertTrue(narrow.leftMax + 8 <= narrow.centerX)
        assertTrue(narrow.centerX + narrow.centerMax + 8 <= 180 - narrow.rightMax)

        val rightOnly = com.example.ui.components.allocateFooterSlots(
            totalWidth = 300, gap = 8,
            leftNatural = 0, centerNatural = 0, rightNatural = 70,
            hasLeft = false, hasCenter = false, hasRight = true
        )
        assertEquals(0, rightOnly.leftMax)
        assertEquals(0, rightOnly.centerMax)
        assertEquals(300, rightOnly.rightMax)
    }
    @Test fun everyStatusItemResolvesToExactlyOneChosenPhysicalSlot() {
        val onlyItem = listOf<(ReaderFooterSlot) -> ReaderFooterSettings>(
            { slot -> ReaderFooterSettings(titleSlot = slot) },
            { slot -> ReaderFooterSettings(title = false, chapterPages = true, chapterPagesSlot = slot) },
            { slot -> ReaderFooterSettings(title = false, bookPages = true, bookPagesSlot = slot) },
            { slot -> ReaderFooterSettings(title = false, bookProgress = true, bookProgressSlot = slot) },
            { slot -> ReaderFooterSettings(title = false, battery = true, batterySlot = slot) },
            { slot -> ReaderFooterSettings(title = false, clock = true, clockSlot = slot) }
        )
        val expected = listOf("Chapter", "1/5", "~1/50", "0%", "75%", "12:00")
        onlyItem.forEachIndexed { index, settingsForSlot ->
            ReaderFooterSlot.entries.forEach { slot ->
                val settings = settingsForSlot(slot)
                assertEquals(settings, ReaderFooterSettings.decode(settings.encode()))
                val slots = resolveReaderFooterSlots(
                    settings, "Chapter", 0, 10, 0f, 0, 5, true,
                    batteryText = "75%", clockText = "12:00"
                )
                val actual = listOf(slots.left, slots.center, slots.right)
                assertEquals(1, actual.count(String::isNotBlank))
                assertEquals(expected[index], actual[slot.ordinal])
            }
        }
    }

    @Test fun allocationRemainsBoundedForAllOccupancyPatternsAtTinyWidths() {
        for (width in listOf(0, 1, 2, 3, 4, 7, 8, 16, 35, 180, 390, 1080)) {
            for (mask in 1..7) {
                for (left in listOf(5, 70, 1500)) for (center in listOf(2, 95, 1900)) for (right in listOf(7, 120, 2000)) {
                    val l = mask and 1 != 0
                    val c = mask and 2 != 0
                    val r = mask and 4 != 0
                    val a = com.example.ui.components.allocateFooterSlots(width, 8, left, center, right, l, c, r)
                    val lw = minOf(left, a.leftMax)
                    val cw = minOf(center, a.centerMax)
                    val rw = minOf(right, a.rightMax)
                    assertTrue(a.leftMax in 0..width)
                    assertTrue(a.centerMax in 0..width)
                    assertTrue(a.rightMax in 0..width)
                    assertTrue(a.centerX in 0..width)
                    if (l && c) assertTrue("width $width mask $mask $a", lw <= a.centerX)
                    if (c && r) assertTrue("width $width mask $mask $a", a.centerX + cw <= width - rw)
                    if (l && r && !c) assertTrue("width $width mask $mask $a", lw <= width - rw)
                    if (c && !l && !r) assertEquals((width - cw) / 2, a.centerX)
                }
            }
        }
    }
    @Test fun typographyRoundTrips() {
        val type=ReaderTypographySettings(.03f,.09f,2f,700,true,true,true,true,false,true, overrideTextSize=true, overrideParagraphSpacing=true)
        assertEquals(type,ReaderTypographySettings.decode(type.encode()))
        val css=type.css()
        assertTrue(css.contains("letter-spacing:0.030em"))
        assertTrue(css.contains("word-spacing:0.090em"))
        assertTrue(css.contains("text-indent:2.000em"))
        assertTrue(css.contains("hyphens:auto"))
        assertTrue(css.contains("body p:empty"))
        assertFalse(css.contains("text-shadow"))
        assertFalse(css.contains("lexi-s"))
        assertTrue(type.shadowCss().contains("text-shadow:none !important"))
    }
    @Test fun shadowDefaultsOnWithoutSyntheticShadowAndOffOverridesPublisherMode() {
        val fresh = ReaderTypographySettings.decode("{}")
        assertTrue(fresh.shadow)
        assertEquals("", fresh.shadowCss())
        assertFalse(fresh.css().contains("text-shadow"))

        val explicitOff = ReaderTypographySettings.decode("""{"shadow":false,"publisherTypography":true}""")
        assertFalse(explicitOff.shadow)
        assertEquals("", explicitOff.css())
        assertTrue(explicitOff.shadowCss().contains("text-shadow:none !important"))
        assertFalse(explicitOff.shadowCss().contains("lexi-tts-word"))
        assertFalse(explicitOff.shadowCss().contains("box-shadow"))

        val explicitOn = ReaderTypographySettings.decode("""{"shadow":true,"publisherTypography":false}""")
        assertTrue(explicitOn.shadow)
        assertEquals("", explicitOn.shadowCss())
        assertFalse(explicitOn.css().contains("text-shadow"))
    }
    @Test fun publisherDefaultSuppressesAdvancedOverridesWithoutDeletingThem() {
        val type=ReaderTypographySettings(letterSpacing=.07f,weight=700,dropCapMode=DropCapMode.ADD,publisherTypography=true)
        assertEquals("",type.css())
        assertEquals(type,ReaderTypographySettings.decode(type.encode()))
        assertTrue(type.copy(publisherTypography=false).css().contains("first-letter"))
    }
    @Test fun legacyDropCapBooleanMigratesAndPerFieldOverridesStayIndependent() {
        val legacyTrue = ReaderTypographySettings.decode("""{"dropCap":true}""")
        assertEquals(DropCapMode.ADD, legacyTrue.dropCapMode)
        val legacyFalse = ReaderTypographySettings.decode("""{"dropCap":false}""")
        assertEquals(DropCapMode.ORIGINAL, legacyFalse.dropCapMode)

        val baseWithDormant = ReaderTypographySettings(
            letterSpacing = 0.08f,
            wordSpacing = 0.12f,
            indent = 2.0f,
            weight = 700,
            italic = true,
            hangingPunctuation = true,
            dropCapMode = DropCapMode.CLAMP,
            publisherTypography = true,
            originalOverrides = setOf(TypographyOverrideField.FIRST_LINE_INDENT)
        )
        assertEquals(baseWithDormant, ReaderTypographySettings.decode(baseWithDormant.encode()))
        val css = baseWithDormant.css()
        assertTrue(css.contains("data-lexi-prose-indent"))
        assertTrue(css.contains("text-indent:2.000em"))
        assertFalse(css.contains("letter-spacing"))
        assertFalse(css.contains("word-spacing"))
        assertFalse(css.contains("font-weight"))
        assertFalse(css.contains("font-style"))
        assertFalse(css.contains("first-letter"))
        assertFalse(css.contains("data-lexi-drop-letter"))
        assertFalse(css.contains("hanging-punctuation"))
        assertFalse(css.contains("--lexi-hang-indent"))

        // Deliberate zero indent when FIRST_LINE_INDENT is explicitly active emits 0.000em
        val explicitZero = baseWithDormant.copy(indent = 0f)
        assertTrue(explicitZero.css().contains("text-indent:0.000em"))
        // Clearing overrides returns clean empty CSS without erasing saved slider values
        val cleared = baseWithDormant.clearOriginalOverrides()
        assertEquals("", cleared.css())
        assertEquals(2.0f, cleared.indent, 0.001f)
    }
    @Test fun invalidValuesAreBoundedAndFinite() {
        val css=ReaderTypographySettings(Float.NaN,99f,-1f,999).css()
        assertFalse(css.contains("NaN"))
        assertTrue(css.contains("word-spacing:0.300em"))
        assertFalse(css.contains("text-indent"))
        assertFalse(css.contains("font-weight"))
    }
    @Test fun chapterProgressIsBounded() {
        assertEquals(0,readerBookPercent(0,0,1f))
        assertEquals(0,readerBookPercent(0,100,Float.NaN))
        assertEquals(50,readerBookPercent(49,100,1f))
        assertEquals(100,readerBookPercent(99,100,1f))
    }
    @Test fun scrollScreenfulsHandleShortAndPartialLastPage() {
        assertNull(readerScreenfuls(0,0,100))
        assertEquals(0 to 1,readerScreenfuls(0,100,90))
        assertEquals(0 to 3,readerScreenfuls(0,100,250))
        assertEquals(1 to 3,readerScreenfuls(100,100,250))
        assertEquals(2 to 3,readerScreenfuls(150,100,250))
        assertEquals(0 to Int.MAX_VALUE,readerScreenfuls(0,1,Int.MAX_VALUE))
    }
}
