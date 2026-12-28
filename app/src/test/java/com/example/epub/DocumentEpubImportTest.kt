package com.example.epub

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test

class DocumentEpubImportTest {
    @Test
    fun txtProducesOrderedReadableEpubAndEscapedText() {
        val book = DocumentEpubImport.decode(DocumentEpubImport.Format.TXT, "Novel.txt",
            "Chapter 1\nOne < two & three.\nChapter 2\nFinal.".toByteArray())
        assertEquals(listOf("Chapter 1","Chapter 2"), book.chapters.map { it.title })
        val stream = ByteArrayOutputStream()
        DocumentEpubImport.writeEpub(book, "urn:test", stream)
        val contents = linkedMapOf<String,String>()
        ZipInputStream(stream.toByteArray().inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (contents.isEmpty()) assertEquals(0, e.method)
                contents[e.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals("application/epub+zip", contents["mimetype"])
        assertTrue(contents["OEBPS/ch1.xhtml"]!!.contains("One &lt; two &amp; three."))
        assertTrue(contents["OEBPS/ch2.xhtml"]!!.contains("Final."))
        assertTrue(contents["OEBPS/content.opf"]!!.contains("idref=\"ch2\""))
    }

    @Test
    fun fb2MetadataAndNestedSectionsInOrder() {
        val fb = """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><book-title>Fable</book-title><author><first-name>A</first-name><last-name>B</last-name></author></title-info></description><body><section><title><p>First</p></title><p>Alpha.</p><section><title><p>Nested</p></title><p>Beta.</p></section><p>Gamma.</p></section></body></FictionBook>"""
        val book = DocumentEpubImport.decode(DocumentEpubImport.Format.FB2,"book.fb2",fb.toByteArray())
        assertEquals("Fable", book.title)
        assertTrue(book.author.contains("A") && book.author.contains("B"))
        assertTrue(book.chapters[0].body.contains("Alpha"))
        assertTrue(book.chapters[1].body.contains("Beta"))
        assertTrue(book.chapters[2].body.contains("Gamma"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesFb2EntityDefinitions() {
        DocumentEpubImport.decode(DocumentEpubImport.Format.FB2,"book.fb2",
            """<!DOCTYPE FictionBook [<!ENTITY ext SYSTEM "file:///secret">]><FictionBook/>""".toByteArray())
    }

    @Test
    fun palmDocDecodesLiteralAndRepeatedMatch() {
        assertEquals("abcabc", String(DocumentEpubImport.palmDoc(byteArrayOf(97,98,99,0x80.toByte(),0x18),32)))
        assertEquals(" A", String(DocumentEpubImport.palmDoc(byteArrayOf(0xc1.toByte()),32)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidMobiBackReference() {
        DocumentEpubImport.palmDoc(byteArrayOf(0x80.toByte(),0x18),32)
    }

    private fun mobi(encryption: Int = 0): ByteArray {
        val html = "<html><head><title>Mobi book</title></head><body><p>Page one</p></body></html>".toByteArray()
        val h = 96
        val data = h+64
        val buf = ByteBuffer.allocate(data+html.size)
        buf.position(60); buf.put("BOOKMOBI".toByteArray())
        buf.putShort(76,2); buf.putInt(78,h); buf.putInt(86,data)
        buf.putShort(h,1); buf.putInt(h+4,html.size); buf.putShort(h+8,1)
        buf.putShort(h+12,encryption.toShort())
        buf.position(h+16); buf.put("MOBI".toByteArray())
        buf.putInt(h+20,48); buf.putInt(h+28,65001); buf.putInt(h+36,6)
        buf.position(data); buf.put(html)
        return buf.array()
    }

    @Test
    fun drmFreeMobiProducesReadableContent() {
        val book = DocumentEpubImport.decode(DocumentEpubImport.Format.MOBI,"book.mobi",mobi())
        assertEquals("Mobi book",book.title)
        assertTrue(book.chapters.single().body.contains("Page one"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun encryptedMobiRejected() {
        DocumentEpubImport.decode(DocumentEpubImport.Format.MOBI,"book.mobi",mobi(1))
    }

    @Test
    fun mimeRecognizesOpaqueDocumentUris() {
        assertEquals(DocumentEpubImport.Format.FB2,DocumentEpubImport.format("opaque","application/x-fictionbook+xml"))
        assertEquals(DocumentEpubImport.Format.MOBI,DocumentEpubImport.format("opaque","application/x-mobipocket-ebook"))
        assertEquals(DocumentEpubImport.Format.TXT,DocumentEpubImport.format("opaque","text/plain"))
        assertEquals(DocumentEpubImport.Format.EPUB,DocumentEpubImport.format("novel.epub","text/plain"))
    }
}
