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


    // A PalmDOC literal-only encoder: arbitrary control and multibyte bytes
    // are included as literal data rather than interpreted as opcodes.
    private fun palmDocLiterals(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            bytes.asList().chunked(8).forEach { chunk ->
                write(chunk.size)
                chunk.forEach { write(it.toInt() and 255) }
            }
        }.toByteArray()

    private fun classicMobi(
        records: List<ByteArray>,
        textLength: Int,
        headerLength: Int = 0xe4,
        version: Int = 6,
        extraFlags: Int = 0,
        padding: Int = 0,
        compression: Int = 2,
        encryption: Int = 0
    ): ByteArray {
        val count = records.size + 1
        val h = 78 + count * 8 + 2
        val data = h + 16 + headerLength + padding
        val buf = ByteBuffer.allocate(data + records.sumOf { it.size })
        buf.position(60); buf.put("BOOKMOBI".toByteArray())
        buf.putShort(76, count.toShort())
        buf.putInt(78, h)
        var offset = data
        records.forEachIndexed { i, record ->
            buf.putInt(86 + i * 8, offset)
            offset += record.size
        }
        buf.putShort(h, compression.toShort())
        buf.putInt(h + 4, textLength)
        buf.putShort(h + 8, records.size.toShort())
        buf.putShort(h + 10, 4096)
        buf.putShort(h + 12, encryption.toShort())
        buf.position(h + 16); buf.put("MOBI".toByteArray())
        buf.putInt(h + 20, headerLength)
        buf.putInt(h + 28, 65001)
        buf.putInt(h + 36, version)
        if (data >= h + 0xf4) buf.putShort(h + 0xf2, extraFlags.toShort())
        buf.position(data)
        records.forEach { buf.put(it) }
        return buf.array()
    }

    @Test
    fun compressedClassicMobiStripsTrailingDataAndMultibyteOverlap() {
        // The first 4096-byte text record ends just after the leading UTF-8
        // byte of €; its two continuation bytes are physically repeated
        // outside compression as an overlap and inside the next record.
        val prefix = "<html><head><title>Classic</title></head><body><h1>First</h1><p>Alpha "
        val fill = "a".repeat(4095 - prefix.toByteArray().size)
        val html = (prefix + fill + "€</p><h1>Middle</h1><p>Beta.</p>" +
            "<h1>Last</h1><p>Omega.</p></body></html>").toByteArray()
        val firstText = html.copyOfRange(0, 4096)
        val secondText = html.copyOfRange(4096, html.size)

        // Opaque indexing trailers include their size as a backward varint.
        // 130 payload bytes + a two-byte encoding of 132 = 0x81, 0x04.
        // If passed into PalmDOC by mistake, the final literal is truncated.
        val trailing = ByteArray(130) { 0x41 }.apply { this[129] = 1 } +
            byteArrayOf(0x81.toByte(), 0x04)
        val first = palmDocLiterals(firstText) + secondText.copyOfRange(0, 2) +
            byteArrayOf(2) + trailing
        val second = palmDocLiterals(secondText) + byteArrayOf(0) + trailing
        val expected = listOf(
            DocumentEpubImport.Chapter("First", "<h1>First</h1><p>Alpha ${fill}€</p>"),
            DocumentEpubImport.Chapter("Middle", "<h1>Middle</h1><p>Beta.</p>"),
            DocumentEpubImport.Chapter("Last", "<h1>Last</h1><p>Omega.</p>")
        )
        for (headerLength in listOf(0xe4, 0xe8, 0xf4)) {
            for (version in listOf(5, 6)) {
                val source = classicMobi(listOf(first, second), html.size,
                    headerLength = headerLength, version = version, extraFlags = 3)
                val original = source.clone()
                val book = DocumentEpubImport.decode(DocumentEpubImport.Format.MOBI, "classic.mobi", source)
                assertEquals("Classic", book.title)
                assertEquals(expected, book.chapters)
                assertArrayEquals(original, source)
            }
        }
    }

    @Test
    fun compressedClassicMobiStripsMultipleTrailingEntries() {
        val text = "<p>Readable.</p>".toByteArray()
        val firstTrailer = byteArrayOf(0x41, 0x82.toByte())
        val secondTrailer = byteArrayOf(0x42, 0x43, 0x83.toByte())
        val record = palmDocLiterals(text) + byteArrayOf(0) + firstTrailer + secondTrailer
        val book = DocumentEpubImport.decode(DocumentEpubImport.Format.MOBI, "classic.mobi",
            classicMobi(listOf(record), text.size, extraFlags = 7))
        assertEquals("<p>Readable.</p>", book.chapters.single().body)
    }

    @Test
    fun preV5AndShortHeadersDoNotInterpretPaddingAsExtraFlags() {
        val html = "<p>Readable.</p>".toByteArray()
        val records = listOf(palmDocLiterals(html))
        // Earlier MOBI versions do not define this field even if the record
        // has enough bytes. Shorter v6 headers can have subsequent metadata.
        val older = classicMobi(records, html.size, headerLength = 0xf4, version = 4, extraFlags = 3)
        val short = classicMobi(records, html.size, headerLength = 0xe0, padding = 8, extraFlags = 3)
        for (source in listOf(older, short)) {
            assertEquals("<p>Readable.</p>", DocumentEpubImport.decode(
                DocumentEpubImport.Format.MOBI, "classic.mobi", source).chapters.single().body)
        }
    }

    @Test
    fun rejectsMalformedRecordTrailersRatherThanSilentlyTruncatingText() {
        for ((record, flags, message) in listOf(
            Triple(byteArrayOf(0x41, 0x85.toByte()), 2, "Invalid MOBI trailing data"),
            Triple(byteArrayOf(0), 2, "Truncated MOBI trailing data"),
            Triple(byteArrayOf(0x41, 3), 1, "Invalid MOBI overlap"),
            Triple(byteArrayOf(4, 0x41), 0, "Truncated PalmDOC literal"),
            Triple(byteArrayOf(0x80.toByte()), 0, "Truncated PalmDOC back-reference")
        )) {
            val ex = assertThrows(IllegalArgumentException::class.java) {
                DocumentEpubImport.decode(DocumentEpubImport.Format.MOBI, "invalid.mobi",
                    classicMobi(listOf(record), 1, headerLength = 0xf4, extraFlags = flags))
            }
            assertEquals(message, ex.message)
        }
    }

    @Test
    fun compressedMobiRejectsDrmKf8AndUnsupportedCompression() {
        val html = "<p>Readable.</p>".toByteArray()
        val records = listOf(palmDocLiterals(html))
        for ((source, message) in listOf(
            classicMobi(records, html.size, encryption = 2) to "DRM/encrypted MOBI is not supported",
            classicMobi(records, html.size, version = 8) to "KF8/AZW3 MOBI is not supported",
            classicMobi(records, html.size, compression = 17480) to
                "Only uncompressed and PalmDOC MOBI are supported"
        )) {
            val ex = assertThrows(IllegalArgumentException::class.java) {
                DocumentEpubImport.decode(DocumentEpubImport.Format.MOBI, "invalid.mobi", source)
            }
            assertEquals(message, ex.message)
        }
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
