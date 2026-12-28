package com.example.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.ReaderViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FootnoteHandlingTest {

    @Test
    fun `extractNoteFromHtml resolves targeted note strips backlink and isolates siblings`() {
        val html = """
            <html><body>
              <section epub:type="endnotes">
                <aside id="en1" epub:type="endnote">
                  <p>First note paragraph. <a epub:type="backlink" href="ch1.xhtml#ref1">↩</a></p>
                </aside>
                <aside id="en2" epub:type="endnote">
                  <p>Second note only.</p>
                </aside>
              </section>
            </body></html>
        """.trimIndent()

        val resolved = EpubParser.extractNoteFromHtml(
            html = html,
            anchorId = "en2",
            rawHref = "notes.xhtml#en2",
            defaultLabel = "Note 2"
        )
        assertTrue(resolved.found)
        assertEquals("Note 2", resolved.label)
        assertEquals("Second note only.", resolved.bodyText)
        assertFalse(resolved.bodyText.contains("First note"))
        assertFalse(resolved.isComplexMediaOrLong)

        val resolvedFirst = EpubParser.extractNoteFromHtml(
            html = html,
            anchorId = "en1",
            defaultLabel = "Note 1"
        )
        assertTrue(resolvedFirst.found)
        assertEquals("First note paragraph.", resolvedFirst.bodyText)
        assertFalse(resolvedFirst.bodyText.contains("↩"))
    }

    @Test
    fun `extractNoteFromHtml handles special selector chars in id and complex media safely`() {
        val html = """
            <html><body>
              <div id="fn:1.2[special]" class="footnote">
                <p>Note text with <img src="chart.png" alt="chart"/> diagram.</p>
                <table><tr><td>A</td></tr></table>
              </div>
            </body></html>
        """.trimIndent()

        val res = EpubParser.extractNoteFromHtml(html, anchorId = "fn:1.2[special]", defaultLabel = "Note *")
        assertTrue(res.found)
        assertTrue(res.isComplexMediaOrLong)
        assertTrue(res.bodyText.contains("Note text with"))
    }

    @Test
    fun `extractNoteFromHtml truncates overly long notes cleanly`() {
        val longSentence = "word ".repeat(700)
        val html = """<html><body><p id="fn_long" class="footnote">$longSentence</p></body></html>"""
        val res = EpubParser.extractNoteFromHtml(html, anchorId = "fn_long", maxTextChars = 200)
        assertTrue(res.found)
        assertTrue(res.isTruncated)
        assertTrue(res.bodyText.length <= 205)
        assertTrue(res.bodyText.endsWith("…"))
    }

    @Test
    fun `resolveCrossChapterNote enforces archive path safety and 256KiB cap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epubFile = File(context.cacheDir, "footnote_cap_test.epub")
        try {
            ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
                zos.putNextEntry(ZipEntry("OEBPS/notes.xhtml"))
                zos.write(
                    """<html><body><aside id="en3" epub:type="endnote"><p>Cross-chapter endnote text <a href="ch1.xhtml#r3">↩</a></p></aside></body></html>"""
                        .toByteArray(StandardCharsets.UTF_8)
                )
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("OEBPS/huge_notes.xhtml"))
                val hugeHtml = "<html><body><p id=\"en99\">" + "A".repeat(300 * 1024) + "</p></body></html>"
                zos.write(hugeHtml.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }

            val ok = EpubParser.resolveCrossChapterNote(
                context = context,
                fileKey = epubFile.absolutePath,
                isDirectPath = true,
                candidatePaths = listOf("OEBPS/notes.xhtml"),
                rawHref = "notes.xhtml#en3",
                anchorId = "en3",
                defaultLabel = "Note 3"
            )
            assertTrue(ok.found)
            assertEquals("Cross-chapter endnote text", ok.bodyText)

            val huge = EpubParser.resolveCrossChapterNote(
                context = context,
                fileKey = epubFile.absolutePath,
                isDirectPath = true,
                candidatePaths = listOf("OEBPS/huge_notes.xhtml"),
                rawHref = "huge_notes.xhtml#en99",
                anchorId = "en99",
                maxEntryBytes = 256 * 1024
            )
            assertFalse(huge.found)
            assertTrue(huge.isComplexMediaOrLong)

            val traversal = EpubParser.resolveCrossChapterNote(
                context = context,
                fileKey = epubFile.absolutePath,
                isDirectPath = true,
                candidatePaths = listOf("../../etc/passwd"),
                rawHref = "../../etc/passwd",
                anchorId = null
            )
            assertFalse(traversal.found)
        } finally {
            epubFile.delete()
        }
    }

    @Test
    fun `candidate note archive path builder resolves relative and parent paths`() {
        val paths = ReaderViewModel.buildCandidateNoteArchivePaths(
            rawHref = "../Notes/endnotes.xhtml#en_4",
            currentChapterHref = "OEBPS/Text/chapter1.xhtml",
            matchedChapter = EpubChapterSummary(index = 2, title = "Notes", href = "OEBPS/Notes/endnotes.xhtml")
        )
        assertTrue(paths.contains("OEBPS/Notes/endnotes.xhtml"))
        assertFalse(paths.any { it.contains("..") })
    }
}
