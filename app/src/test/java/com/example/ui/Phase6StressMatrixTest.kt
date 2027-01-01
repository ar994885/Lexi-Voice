package com.example.ui

import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderMode
import com.example.ui.components.ChapterPullDirection
import com.example.ui.components.EffectiveReaderRenderer
import com.example.ui.components.EffectiveTurnReason
import com.example.ui.components.LogicalRestoreTarget
import com.example.ui.components.PageTurnCoordinator
import com.example.ui.components.ReaderAxisState
import com.example.ui.components.ReaderDocumentAxis
import com.example.ui.components.TurnBackend
import com.example.ui.components.TurnDirection
import com.example.ui.components.TurnOutcome
import com.example.ui.components.TurnTargetKind
import com.example.ui.components.horizontalChapterPullOffsetDp
import com.example.ui.components.horizontalPullDirectionFor
import com.example.ui.components.resolveLogicalRestoreTarget
import com.example.ui.components.verticalPullEdges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

class Phase6StressMatrixTest {

    private companion object {
        const val EXPECTED_STRESS_BYTES = 13_510L
        const val EXPECTED_STRESS_SHA256 =
            "e9b41516189bd01d59badc5104ad6440b985c2dccaa5dfb2cac8b795186e1ba2"
    }

    private fun resolveRepoFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath)
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Required repository fixture not found: $relativePath (cwd=${File(".").absolutePath})")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun stressEpubIsByteIdenticalAndChaptersC01ToC11PreserveMarkersAndRoots() {
        val epubFile = resolveRepoFile("dev-epubs/LexiVoice-Reader-Compatibility-Stress.epub")
        assertEquals(EXPECTED_STRESS_BYTES, epubFile.length())
        assertEquals(EXPECTED_STRESS_SHA256, sha256(epubFile))

        ZipFile(epubFile).use { zip ->
            val opf = zip.getInputStream(zip.getEntry("OEBPS/package.opf")).bufferedReader().readText()
            val spineIds = Regex("""<itemref\s+idref="([^"]+)"""")
                .findAll(opf)
                .map { it.groupValues[1] }
                .toList()
            assertEquals((1..11).map { "c$it" }, spineIds)

            fun chapterText(index: Int): String {
                val name = "OEBPS/Text/c%02d.xhtml".format(index)
                return zip.getInputStream(zip.getEntry(name)).bufferedReader().readText()
            }

            fun assertOrderedMarkers(index: Int, pattern: String, expectedCount: Int) {
                val actual = Regex(pattern).findAll(chapterText(index))
                    .map { it.groupValues[1].toInt() }
                    .toList()
                assertEquals("c%02d markers mismatch".format(index), (1..expectedCount).toList(), actual)
            }

            assertOrderedMarkers(1, """CONTROL-A marker (\d+)""", 28)
            assertOrderedMarkers(2, """CONTROL-B marker (\d+)""", 27)
            assertOrderedMarkers(5, """IMAGE-PREV marker (\d+)""", 13)
            assertOrderedMarkers(9, """RTL-(\d+)""", 34)
            assertOrderedMarkers(10, """VERTICAL-(\d+)""", 34)
            assertOrderedMarkers(11, """CONTROL-C marker (\d+)""", 28)

            val c03Links = Regex("""<a[^>]*class="num"[^>]*>(\d+)</a>""")
                .findAll(chapterText(3))
                .map { it.groupValues[1].toInt() }
                .toList()
            assertEquals((1..120).toList(), c03Links)

            assertTrue(chapterText(4).contains("""id="panel""""))
            assertTrue(chapterText(4).contains("PANEL-01"))
            assertTrue(chapterText(5).contains("intrinsic-large.png"))
            assertTrue(zip.getEntry("OEBPS/Images/intrinsic-large.png") != null)
            assertTrue(chapterText(6).contains("WIDTH-01"))
            val c07 = chapterText(7)
            assertTrue(c07.contains("TABLE-01") && c07.contains("<table") && c07.contains("<pre") && c07.contains("<ruby"))

            val c08 = chapterText(8)
            assertTrue(Regex("""<body\s*>""").containsMatchIn(c08))
            assertTrue(c08.contains("""dir="rtl"""") && c08.contains("vertical-sample"))

            assertTrue(Regex("""<body[^>]*dir="rtl"""").containsMatchIn(chapterText(9)))
            assertTrue(Regex("""<body[^>]*writing-mode\s*:\s*vertical-rl""").containsMatchIn(chapterText(10)))
            assertTrue(Regex("""<body\s*>""").containsMatchIn(chapterText(11)))
        }
    }

    @Test
    fun axisTransitionMatrixC08ToC11PreservesPreferredModeAndIsolatesVerticalRoot() {
        val preferredMode = ReaderMode.PAGED

        val c08State = ReaderAxisState.resolve(preferredMode, ReaderDocumentAxis.fromJs("horizontal-ltr"))
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_PAGED, c08State.renderer)
        assertFalse(c08State.isTemporaryCompatibility)
        assertFalse(c08State.isRtlHorizontal)

        val c09State = ReaderAxisState.resolve(preferredMode, ReaderDocumentAxis.fromJs("horizontal-rtl"))
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_PAGED, c09State.renderer)
        assertTrue(c09State.isRtlHorizontal)
        assertFalse(c09State.isTemporaryCompatibility)

        val c10State = ReaderAxisState.resolve(preferredMode, ReaderDocumentAxis.fromJs("vertical-rl"))
        assertEquals(EffectiveReaderRenderer.LOGICAL_SCROLLER_X, c10State.renderer)
        assertTrue(c10State.isTemporaryCompatibility)
        assertTrue(c10State.isLogicalScrollerX)
        assertEquals("Vertical RTL", c10State.compatibilityLabel)

        val c11State = ReaderAxisState.resolve(preferredMode, ReaderDocumentAxis.fromJs("horizontal-ltr"))
        assertEquals(EffectiveReaderRenderer.HORIZONTAL_PAGED, c11State.renderer)
        assertFalse(c11State.isTemporaryCompatibility)
        assertNull(c11State.compatibilityLabel)

        // Vertical-rl root reports explicit unsupported Curl rather than silent Slide.
        val coord = PageTurnCoordinator()
        val id = coord.nextTurnIdentity(documentToken = 10L, presentedChapterToken = 10L, layoutRevision = 1, activeViewId = 1)
        val telemetry = coord.recordUnsupported(
            identity = id,
            selectedStyle = PageTurnStyle.CURL_SHADOW,
            direction = TurnDirection.NEXT,
            targetKind = TurnTargetKind.SAME_CHAPTER,
            fromPage = 0,
            toPage = 1,
            reason = EffectiveTurnReason.LOGICAL_SCROLLER_VERTICAL,
            backend = TurnBackend.LOGICAL_SCROLLER_X
        )
        assertEquals(PageTurnStyle.CURL_SHADOW, telemetry.selectedStyle)
        assertNull(telemetry.effectiveStyle)
        assertEquals(TurnOutcome.UNSUPPORTED, telemetry.outcome)
        assertEquals(EffectiveTurnReason.LOGICAL_SCROLLER_VERTICAL, telemetry.reason)
        assertEquals(TurnBackend.LOGICAL_SCROLLER_X, telemetry.backend)
    }

    @Test
    fun verticalEdgesAndRestoreOrderSupportEndReentryZeroRatioAndBackwardDirection() {
        assertEquals(true to false, verticalPullEdges(position = 0, maximum = 1170))
        assertEquals(false to false, verticalPullEdges(position = 585, maximum = 1170))
        assertEquals(false to true, verticalPullEdges(position = 1170, maximum = 1170))

        // vertical-rl: NEXT pulls right past end (dx > 0); PREV pulls left past start (dx < 0)
        assertEquals(
            ChapterPullDirection.NEXT,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_RL, dx = 80f, dy = 0f, atStart = false, atEnd = true, hasPrevChapter = true)
        )
        assertEquals(
            ChapterPullDirection.PREV,
            horizontalPullDirectionFor(ReaderDocumentAxis.VERTICAL_RL, dx = -80f, dy = 0f, atStart = true, atEnd = false, hasPrevChapter = true)
        )
        assertTrue(horizontalChapterPullOffsetDp(ReaderDocumentAxis.VERTICAL_RL, ChapterPullDirection.PREV, 1f) < 0f)
        assertTrue(horizontalChapterPullOffsetDp(ReaderDocumentAxis.VERTICAL_RL, ChapterPullDirection.NEXT, 1f) > 0f)

        // End re-entry from c11 -> c10 resolves End, explicit anchor wins over ratio, zero ratio maps to Start.
        assertEquals(
            LogicalRestoreTarget.End,
            resolveLogicalRestoreTarget(-1, "a1", 3, 2, true, 0.5f)
        )
        assertEquals(
            LogicalRestoreTarget.Anchor("a1"),
            resolveLogicalRestoreTarget(0, "a1", 3, 2, true, 0.5f)
        )
        assertEquals(
            LogicalRestoreTarget.Start,
            resolveLogicalRestoreTarget(0, null, null, -1, false, 0f)
        )

        // ReaderViewportSeed accepts ratio 0f cleanly without leaking across chapters.
        val sameZero = ReaderViewportSeed.forOpen(savedChapter = 8, targetChapter = 8, savedScrollOffset = 0, savedPagedRatio = 0f, explicitJump = false)
        assertEquals(0f, sameZero.pagedRatio)
        assertFalse(sameZero.hasVisualPosition)
        val crossChapter = ReaderViewportSeed.forOpen(savedChapter = 8, targetChapter = 9, savedScrollOffset = 420, savedPagedRatio = 0.72f, explicitJump = false)
        assertEquals(0, crossChapter.scrollOffset)
        assertEquals(0f, crossChapter.pagedRatio)
    }

    @Test
    fun offlineSyntheticIllustratedCardFixturePreservesExpectedStructureAndMarkers() {
        val html = resolveRepoFile("tools/fixtures/phase1-illustrated-cards.html").readText()
        val markers = Regex("""data-m="(MARKER-\d+)"""")
            .findAll(html)
            .map { it.groupValues[1] }
            .toList()
        assertEquals((1..16).map { "MARKER-%02d".format(it) }, markers)
        assertTrue(html.contains("div.sys.card.intro"))
        assertTrue(html.contains("width: 1%"))
        assertTrue(html.contains("width: 5.2em"))
        assertTrue(html.contains("max-width: none !important"))
        assertTrue(html.contains("""id="author-fixed-table"""") && html.contains("table-layout: fixed"))
        assertTrue(html.contains("""id="wide-data-table""""))
    }
}
