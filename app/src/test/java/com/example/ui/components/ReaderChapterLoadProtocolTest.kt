package com.example.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChapterLoadProtocolTest {
    @Test fun stampOnlyAddsMarkerToRenderCopy() {
        val html = "<!doctype html><html><head><title>Book</title></head><body><span data-idx=\"7\">Text</span></body></html>"
        val marker = "<meta name=\"lexi-chapter-load\" content=\"9\">"
        val stamped = stampReaderChapterDocument(html, 9)
        assertTrue(stamped.contains("<head>$marker<title>"))
        assertEquals(html, stamped.replace(marker, ""))
    }

    @Test fun fallbackDocumentWithNoHeadStillHasMarker() {
        assertEquals(
            "<html><head><meta name=\"lexi-chapter-load\" content=\"2\"></head><body>Text</body></html>",
            stampReaderChapterDocument("<html><body>Text</body></html>", 2)
        )
    }
}
