package com.example.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.epub.EpubParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class EpubExporterMetadataAndCoverTest {

    private val minimalPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte()
    )

    private val minimalJpg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        0xFF.toByte(), 0xD9.toByte()
    )

    private fun writeZip(target: File, entries: LinkedHashMap<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            val mime = entries["mimetype"] ?: "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply { update(mime) }.value
            zos.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mime.size.toLong()
                compressedSize = mime.size.toLong()
                this.crc = crc
            })
            zos.write(mime)
            zos.closeEntry()
            entries.forEach { (name, bytes) ->
                if (name == "mimetype") return@forEach
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun epub3MetadataUpdate_placesMainTitleFirst_preservesSubtitleAndAttributes_andIsIdempotentOnReexport() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val src = File.createTempFile("e1_epub3_src_", ".epub", ctx.cacheDir).apply { deleteOnExit() }
        val out1 = File.createTempFile("e1_epub3_out1_", ".epub", ctx.cacheDir).apply { deleteOnExit() }
        val out2 = File.createTempFile("e1_epub3_out2_", ".epub", ctx.cacheDir).apply { deleteOnExit() }

        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <metadata>
                <dc:identifier id="uid">urn:uuid:old-123</dc:identifier>
                <dc:title id="t-sub">Old Subtitle</dc:title>
                <meta refines="#t-sub" property="title-type">subtitle</meta>
                <dc:title id="t-main">Old Main Title</dc:title>
                <meta refines="#t-main" property="title-type">main</meta>
                <dc:creator id="cre" opf:role="aut" xmlns:opf="http://www.idpf.org/2007/opf">Old Author</dc:creator>
                <dc:subject id="subj1">Old Tag</dc:subject>
                <meta refines="#subj1" property="term">old</meta>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>""".trimIndent()

        writeZip(
            src,
            linkedMapOf(
                "META-INF/container.xml" to """<?xml version="1.0" encoding="utf-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/nested/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
                "OPS/alt.opf" to "<package version=\"3.0\"><metadata><dc:title>Decoy</dc:title></metadata><manifest/><spine/></package>".toByteArray(),
                "OPS/nested/book.opf" to opf.toByteArray(),
                "OPS/nested/ch1.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch1</title></head><body><p>Hello world</p></body></html>""".toByteArray(),
                "OPS/nested/nav.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Nav</title></head><body><nav epub:type="toc"><ol><li><a href="ch1.xhtml">Ch 1</a></li></ol></nav></body></html>""".toByteArray()
            )
        )
        val srcHashBefore = sha256(src)

        val meta1 = EpubMetadataOverride(
            title = "Edited Main Title",
            subtitle = "First Updated Subtitle",
            author = "Edited Author",
            publisher = "Lexi Press",
            language = "en",
            date = "2026-05-01",
            identifier = "urn:uuid:new-456",
            rights = "CC-BY",
            series = "Chronicles",
            seriesIndex = "2",
            subjects = listOf("Sci-Fi", "Audio"),
            synopsis = "A test synopsis.",
            coverBytes = minimalPng
        )

        ZipFile(src).use { zip ->
            FileOutputStream(out1).use { fos ->
                val res = EpubExporter.exportEditedEpubToStream(zip, null, emptyList(), fos, meta1)
                assertTrue(res.success)
            }
        }
        assertEquals(srcHashBefore, sha256(src))

        val report1 = EpubValidator.validateFile(out1)
        assertTrue("Expected clean validation, got: ${report1.errors}", report1.isClean)

        ZipFile(out1).use { z1 ->
            val idx1 = EpubParser.indexZipForLibrary(z1, "out1.epub") as EpubParser.EpubIndexResult.Valid
            assertEquals("Edited Main Title", idx1.metadata.title)
            assertEquals("Edited Author", idx1.metadata.author)

            // Non-active decoy OPF must stay untouched.
            val decoyXml = z1.getInputStream(z1.getEntry("OPS/alt.opf")).bufferedReader().readText()
            assertTrue(decoyXml.contains("Decoy"))

            val activeOpfXml = z1.getInputStream(z1.getEntry("OPS/nested/book.opf")).bufferedReader().readText()
            assertTrue(activeOpfXml.indexOf("Edited Main Title") < activeOpfXml.indexOf("First Updated Subtitle"))
            assertTrue(activeOpfXml.contains("id=\"uid\">urn:uuid:new-456<"))
            assertTrue(activeOpfXml.contains("opf:role=\"aut\""))
            assertTrue(activeOpfXml.contains("media-type=\"image/png\""))
            assertTrue(activeOpfXml.contains("properties=\"cover-image\""))
            assertFalse(activeOpfXml.contains("Old Tag"))
            assertNotNull(z1.getEntry("OPS/nested/lexi-cover.png"))
        }

        // Re-export the already exported EPUB with a changed subtitle -> must update existing subtitle without duplicating.
        ZipFile(out1).use { z1 ->
            FileOutputStream(out2).use { fos ->
                val res = EpubExporter.exportEditedEpubToStream(
                    z1,
                    null,
                    emptyList(),
                    fos,
                    EpubMetadataOverride(subtitle = "Second Updated Subtitle")
                )
                assertTrue(res.success)
            }
        }
        val report2 = EpubValidator.validateFile(out2)
        assertTrue("Expected clean validation on re-export, got: ${report2.errors}", report2.isClean)
        ZipFile(out2).use { z2 ->
            val opfXml2 = z2.getInputStream(z2.getEntry("OPS/nested/book.opf")).bufferedReader().readText()
            assertEquals(1, Regex("Second Updated Subtitle").findAll(opfXml2).count())
            assertFalse(opfXml2.contains("First Updated Subtitle"))
            val idx2 = EpubParser.indexZipForLibrary(z2, "out2.epub") as EpubParser.EpubIndexResult.Valid
            assertEquals("Edited Main Title", idx2.metadata.title)
        }
    }

    @Test
    fun epub2CoverReplacement_changesJpgToPngAcrossManifestAndHtml_andOmitsEpub3Attributes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val src = File.createTempFile("e1_epub2_src_", ".epub", ctx.cacheDir).apply { deleteOnExit() }
        val out = File.createTempFile("e1_epub2_out_", ".epub", ctx.cacheDir).apply { deleteOnExit() }

        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">id-epub2</dc:identifier>
                <dc:title>EPUB2 Book</dc:title>
                <meta content="cov-item" name="cover"/>
              </metadata>
              <manifest>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                <item id="cov-item" href="images/cover+main%20art.jpg" media-type="image/jpeg"/>
                <item id="coverpage" href="text/cover.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine toc="ncx"><itemref idref="coverpage"/></spine>
            </package>""".trimIndent()

        val coverXhtml = """<?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:xlink="http://www.w3.org/1999/xlink">
              <head><title>Cover</title></head>
              <body>
                <img src="../images/cover+main%20art.jpg" alt="Cover"/>
                <svg><image xlink:href="../images/cover+main%20art.jpg" width="100" height="100"/></svg>
              </body>
            </html>""".trimIndent()

        val ncx = """<?xml version="1.0" encoding="utf-8"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head/><docTitle><text>EPUB2 Book</text></docTitle><navMap><navPoint id="n1" playOrder="1"><navLabel><text>Cover</text></navLabel><content src="text/cover.xhtml"/></navPoint></navMap></ncx>"""

        writeZip(
            src,
            linkedMapOf(
                "META-INF/container.xml" to """<?xml version="1.0" encoding="utf-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
                "OEBPS/content.opf" to opf.toByteArray(),
                "OEBPS/toc.ncx" to ncx.toByteArray(),
                "OEBPS/images/cover+main art.jpg" to minimalJpg,
                "OEBPS/text/cover.xhtml" to coverXhtml.toByteArray()
            )
        )

        ZipFile(src).use { zip ->
            FileOutputStream(out).use { fos ->
                val res = EpubExporter.exportEditedEpubToStream(
                    zip = zip,
                    bookId = null,
                    visualRules = emptyList(),
                    outputStream = fos,
                    metadata = EpubMetadataOverride(
                        subtitle = "EPUB2 Sub",
                        coverBytes = minimalPng
                    )
                )
                assertTrue(res.success)
            }
        }

        val report = EpubValidator.validateFile(out)
        assertTrue("Expected valid EPUB2 after PNG cover swap, got: ${report.errors}", report.isClean)

        ZipFile(out).use { zOut ->
            assertNull(zOut.getEntry("OEBPS/images/cover+main art.jpg"))
            val newCoverEntry = zOut.getEntry("OEBPS/images/cover+main art.png")
            assertNotNull(newCoverEntry)
            assertArrayEquals(minimalPng, zOut.getInputStream(newCoverEntry).readBytes())

            val opfXml = zOut.getInputStream(zOut.getEntry("OEBPS/content.opf")).bufferedReader().readText()
            assertTrue(opfXml.contains("media-type=\"image/png\""))
            assertTrue(opfXml.contains("images/cover+main%20art.png"))
            assertTrue(opfXml.contains("calibre:subtitle"))
            assertFalse(opfXml.contains("refines="))
            assertFalse(opfXml.contains("properties=\"cover-image\""))

            val html = zOut.getInputStream(zOut.getEntry("OEBPS/text/cover.xhtml")).bufferedReader().readText()
            assertTrue(html.contains("../images/cover+main%20art.png"))
            assertFalse(html.contains("cover+main%20art.jpg"))
        }
    }

    @Test
    fun coverAndMetadataExport_escapesPercentSpaceUnicodeHash_preservesSvgAndDifferentDirectoryImages() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val src = File.createTempFile("e1_escape_", ".epub", ctx.cacheDir).apply { deleteOnExit() }
        val out = File.createTempFile("e1_escape_out_", ".epub", ctx.cacheDir).apply { deleteOnExit() }

        val minimalJpg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01
        )
        val minimalPng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
        )

        val opfEntry = "ops+dir/my book.opf"
        val oldCoverEntry = "ops+dir/img/100% cover+art (café) #1.jpg"
        val unrelatedEntry = "ops+dir/other/100% cover+art (café) #1.jpg"

        val containerXml = """<?xml version="1.0" encoding="utf-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="ops+dir/my%20book.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>""".trimIndent()

        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">urn:uuid:escape-1</dc:identifier>
                <dc:title>Original Title</dc:title>
              </metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="cov" href="img/100%25%20cover+art%20(caf%C3%A9)%20%231.jpg" media-type="image/jpeg" properties="cover-image"/>
                <item id="other-img" href="other/100%25%20cover+art%20(caf%C3%A9)%20%231.jpg" media-type="image/jpeg"/>
                <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>""".trimIndent()

        val ch1Xhtml = """<?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:xlink="http://www.w3.org/1999/xlink">
              <head><title>Cover Page</title></head>
              <body>
                <img src="../img/100%25%20cover+art%20(caf%C3%A9)%20%231.jpg" alt="cover"/>
                <img src="../other/100%25%20cover+art%20(caf%C3%A9)%20%231.jpg" alt="unrelated"/>
                <svg viewBox="0 0 10 10">
                  <image xlink:href="../img/100%25%20cover+art%20(caf%C3%A9)%20%231.jpg"/>
                  <image href="../img/100%25%20cover+art%20(caf%C3%A9)%20%231.jpg"/>
                </svg>
              </body>
            </html>""".trimIndent()

        val navXhtml = """<?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <head><title>Nav</title></head>
              <body><nav epub:type="toc"><ol><li><a href="text/ch1.xhtml">Cover</a></li></ol></nav></body>
            </html>""".trimIndent()

        writeZip(
            src,
            linkedMapOf(
                "META-INF/container.xml" to containerXml.toByteArray(),
                opfEntry to opf.toByteArray(),
                oldCoverEntry to minimalJpg,
                unrelatedEntry to minimalJpg,
                "ops+dir/text/ch1.xhtml" to ch1Xhtml.toByteArray(),
                "ops+dir/nav.xhtml" to navXhtml.toByteArray()
            )
        )

        ZipFile(src).use { zip ->
            FileOutputStream(out).use { fos ->
                val res = EpubExporter.exportEditedEpubToStream(
                    zip = zip,
                    bookId = null,
                    visualRules = emptyList(),
                    outputStream = fos,
                    metadata = EpubMetadataOverride(
                        title = "Escaped Export",
                        coverBytes = minimalPng
                    )
                )
                assertTrue(res.success)
            }
        }

        val report = EpubValidator.validateFile(out)
        assertTrue("Expected valid EPUB after escaped cover swap, got: ${report.errors}", report.isClean)

        val expectedEncodedName = "100%25%20cover+art%20(caf%C3%A9)%20%231.png"
        ZipFile(out).use { zOut ->
            assertNull(zOut.getEntry(oldCoverEntry))
            assertNotNull(zOut.getEntry(unrelatedEntry))
            assertNotNull(zOut.getEntry("ops+dir/img/100% cover+art (café) #1.png"))

            val opfOut = zOut.getInputStream(zOut.getEntry(opfEntry)).bufferedReader().readText()
            assertTrue(opfOut.contains("href=\"img/$expectedEncodedName\""))
            assertFalse(opfOut.contains("href=\"img/100% cover"))

            val htmlOut = zOut.getInputStream(zOut.getEntry("ops+dir/text/ch1.xhtml")).bufferedReader().readText()
            assertTrue(htmlOut.contains("src=\"../img/$expectedEncodedName\""))
            assertTrue(htmlOut.contains("xlink:href=\"../img/$expectedEncodedName\""))
            assertTrue(htmlOut.contains("href=\"../img/$expectedEncodedName\""))
            // Same-basename image in ../other/ MUST NOT be touched!
            assertTrue(htmlOut.contains("src=\"../other/100%25%20cover+art%20(caf%C3%A9)%20%231.jpg\""))

            val indexed = EpubParser.indexZipForLibrary(zOut, "out.epub")
            assertTrue(indexed is EpubParser.EpubIndexResult.Valid)
            assertEquals("Escaped Export", (indexed as EpubParser.EpubIndexResult.Valid).metadata.title)
        }
    }

    @Test
    fun emptyMetadataOverride_keepsSourceOpfUntouched() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val src = File.createTempFile("e1_unchanged_", ".epub", ctx.cacheDir).apply { deleteOnExit() }
        val out = File.createTempFile("e1_unchanged_out_", ".epub", ctx.cacheDir).apply { deleteOnExit() }
        val opfBytes = """<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="u"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="u">1</dc:identifier><dc:title>Exact</dc:title></metadata><manifest><item id="c" href="c.xhtml" media-type="application/xhtml+xml"/><item id="n" href="n.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine><itemref idref="c"/></spine></package>""".toByteArray()

        writeZip(
            src,
            linkedMapOf(
                "META-INF/container.xml" to """<?xml version="1.0" encoding="utf-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
                "content.opf" to opfBytes,
                "c.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>C</title></head><body><p>Body</p></body></html>""".toByteArray(),
                "n.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>N</title></head><body><nav epub:type="toc"><ol><li><a href="c.xhtml">C</a></li></ol></nav></body></html>""".toByteArray()
            )
        )

        ZipFile(src).use { zip ->
            FileOutputStream(out).use { fos ->
                assertTrue(EpubExporter.exportEditedEpubToStream(zip, null, emptyList(), fos, EpubMetadataOverride()).success)
            }
        }

        ZipFile(out).use { zOut ->
            assertArrayEquals(opfBytes, zOut.getInputStream(zOut.getEntry("content.opf")).readBytes())
        }
    }
}
