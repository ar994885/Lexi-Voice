package com.example.epub

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubPublisherFontScannerTest {
    @get:Rule val tmp=TemporaryFolder()
    @Test fun lexicalScanHandlesCommentsQuotedCommasAndNestedRules(){
        val css="""
            /* font-family: Ignored; */
            @font-face {font-family: 'Book Serif';src:url('font.woff2');}
            p {font-family: "Book Serif", Georgia, serif;color:blue}
            @media (min-width:300px) {.heading{font-family: "Display, Family", sans-serif!important;}}
            .other { content:"font-family: NotAFont;";font-family: var(--unknown); }
            .code {font-family: monospace}
            .x {font-family: initial;}
        """.trimIndent()
        assertEquals(listOf("Book Serif","Display, Family","monospace"),EpubPublisherFontScanner.families(css))
        assertEquals("Book Serif",EpubPublisherFontScanner.primaryFamily("'Book Serif', serif !important"))
        assertNull(EpubPublisherFontScanner.primaryFamily("var(--font)"))
        assertNull(EpubPublisherFontScanner.primaryFamily("a\\ b"))
    }
    @Test fun scanOnlyStylesheetsAndSelectedChapterInlineDeclarations(){
        val epub=tmp.newFile("book.epub")
        ZipOutputStream(epub.outputStream()).use{zip->
            fun put(name:String,text:String){zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray());zip.closeEntry()}
            put("OPS/styles/main.css","p{font-family: Story Serif,serif}")
            put("OPS/one.xhtml","<html><head><style>h1{font-family:Title Face}</style></head><body><p style='font-family: Inline Face'>text</p></body></html>")
            put("OPS/two.xhtml","<p style='font-family: Not Scanned'>other chapter</p>")
        }
        val before=epub.readBytes()
        ZipFile(epub).use{zip->
            val inventory=EpubPublisherFontScanner.scan(zip,listOf("OPS/one.xhtml"))
            assertEquals(listOf("Story Serif","Title Face","Inline Face"),inventory.families)
            assertFalse(inventory.limited)
            val stopped=EpubPublisherFontScanner.scan(zip,listOf("OPS/one.xhtml"),shouldContinue={false})
            assertTrue(stopped.families.isEmpty());assertTrue(stopped.limited)
        }
        assertArrayEquals(before,epub.readBytes())
    }
    @Test fun oversizeStylesheetsSkippedInsteadOfReadingUnboundedContent(){
        val epub=tmp.newFile("large.epub")
        ZipOutputStream(epub.outputStream()).use{zip->
            zip.putNextEntry(ZipEntry("large.css"));zip.write(ByteArray(2*1024*1024+20));zip.closeEntry()
            zip.putNextEntry(ZipEntry("small.css"));zip.write("p{font-family: Small Face}".toByteArray());zip.closeEntry()
        }
        ZipFile(epub).use{
            val result=EpubPublisherFontScanner.scan(it,emptyList())
            assertTrue(result.limited);assertEquals(listOf("Small Face"),result.families)
        }
    }
}
