package com.example.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class EpubIndexValidationTest {

    private fun makeZip(entries: Map<String, String>): File {
        val f = File.createTempFile("epub_idx_test", ".epub")
        f.deleteOnExit()
        ZipOutputStream(FileOutputStream(f)).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return f
    }

    @Test
    fun validEpub3_andImperfectHtmlOnlyBook_indexAsValid() {
        val valid = makeZip(
            mapOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
                "content.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Real Book</dc:title></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""",
                "ch1.xhtml" to "<html><body><p>Once upon a time.</p></body></html>"
            )
        )
        ZipFile(valid).use { zip ->
            val res = EpubParser.indexZipForLibrary(zip, "real.epub")
            assertTrue(res is EpubParser.EpubIndexResult.Valid)
            assertEquals("Real Book", (res as EpubParser.EpubIndexResult.Valid).metadata.title)
            assertEquals("Unknown Author", res.metadata.author)
        }

        val imperfect = makeZip(
            mapOf("chapter1.html" to "<html><body><p>Recoverable chapter</p></body></html>")
        )
        ZipFile(imperfect).use { zip ->
            val res = EpubParser.indexZipForLibrary(zip, "imperfect.epub")
            assertTrue(res is EpubParser.EpubIndexResult.Valid)
        }
    }

    @Test
    fun emptyZip_andNonBookZip_indexAsInvalid() {
        val emptyZip = makeZip(emptyMap())
        ZipFile(emptyZip).use { zip ->
            val res = EpubParser.indexZipForLibrary(zip, "empty.epub")
            assertTrue(res is EpubParser.EpubIndexResult.Invalid)
        }

        val nonBook = makeZip(
            mapOf("notes.txt" to "Not an EPUB at all", "META-INF/container.xml" to "<broken")
        )
        ZipFile(nonBook).use { zip ->
            val res = EpubParser.indexZipForLibrary(zip, "fake.epub")
            assertTrue(res is EpubParser.EpubIndexResult.Invalid)
        }
    }

    @Test
    fun libraryScanGuard_blocksPruningOnIncompleteTraversalOrErrors() {
        val partial = com.example.data.repo.FolderTraversalResult(completed = false, unavailableCount = 1)
        assertTrue(
            !com.example.data.repo.LibraryScanGuard.shouldPruneMissing(
                traversal = partial,
                activeKeysCount = 0,
                skippedInvalidCount = 0,
                unavailableCount = 1
            )
        )
        assertTrue(
            !com.example.data.repo.LibraryScanGuard.shouldPruneMissing(
                traversal = partial,
                activeKeysCount = 3,
                skippedInvalidCount = 0,
                unavailableCount = 0
            )
        )

        val completeWithInvalid = com.example.data.repo.FolderTraversalResult(completed = true, unavailableCount = 0)
        assertTrue(
            !com.example.data.repo.LibraryScanGuard.shouldPruneMissing(
                traversal = completeWithInvalid,
                activeKeysCount = 0,
                skippedInvalidCount = 1,
                unavailableCount = 0
            )
        )
        assertTrue(
            com.example.data.repo.LibraryScanGuard.shouldPruneMissing(
                traversal = completeWithInvalid,
                activeKeysCount = 0,
                skippedInvalidCount = 0,
                unavailableCount = 0
            )
        )
        assertTrue(
            com.example.data.repo.LibraryScanGuard.shouldPruneMissing(
                traversal = completeWithInvalid,
                activeKeysCount = 2,
                skippedInvalidCount = 0,
                unavailableCount = 0
            )
        )
    }

    @Test
    fun libraryScanGuard_detectsSuspectFallbackRowsAndDirectTraversalWorks() {
        val suspect = com.example.data.db.BookEntity(
            fileKey = "/tmp/fake.epub",
            folderKey = "/tmp",
            isDirectPath = true,
            title = "fake",
            author = "Unknown Author",
            chapterCount = 1,
            coverPath = null,
            language = ""
        )
        assertTrue(com.example.data.repo.LibraryScanGuard.isSuspectFallbackRow(suspect))
        assertTrue(!com.example.data.repo.LibraryScanGuard.isSuspectFallbackRow(suspect.copy(chapterCount = 2)))
        assertTrue(!com.example.data.repo.LibraryScanGuard.isSuspectFallbackRow(suspect.copy(author = "Real Author")))

        val missingDir = File(System.getProperty("java.io.tmpdir"), "lexi_missing_${System.nanoTime()}")
        val res = com.example.data.repo.LibraryScanGuard.traverseDirectTree(missingDir) {}
        assertTrue(!res.completed)
        assertTrue(res.unavailableCount > 0)
    }

    @Test
    fun malformedContainerOrOpf_isRejectedEvenWhenHtmlExists_andPlusHrefResolvesCleanly() {
        // 1. Trailing malformed XML after <rootfile/> inside container.xml must reject even if ch1.xhtml exists.
        val trailingMalformedContainer = makeZip(
            mapOf(
                "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf"/></rootfiles></container><broken>""",
                "content.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Book</dc:title></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""",
                "ch1.xhtml" to "<html><body><p>Hello</p></body></html>"
            )
        )
        ZipFile(trailingMalformedContainer).use { zip ->
            assertTrue(EpubParser.indexZipForLibrary(zip, "trailing.epub") is EpubParser.EpubIndexResult.Invalid)
        }

        // 2. Valid container.xml with no rootfile + HTML present -> Invalid.
        val missingRootfileWithHtml = makeZip(
            mapOf(
                "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles/></container>""",
                "ch1.xhtml" to "<html><body><p>Hello</p></body></html>"
            )
        )
        ZipFile(missingRootfileWithHtml).use { zip ->
            assertTrue(EpubParser.indexZipForLibrary(zip, "noroot.epub") is EpubParser.EpubIndexResult.Invalid)
        }

        // 3. Container names missing OPF + HTML present -> Invalid.
        val missingNamedOpfWithHtml = makeZip(
            mapOf(
                "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/missing.opf"/></rootfiles></container>""",
                "OEBPS/ch1.xhtml" to "<html><body><p>Hello</p></body></html>"
            )
        )
        ZipFile(missingNamedOpfWithHtml).use { zip ->
            assertTrue(EpubParser.indexZipForLibrary(zip, "missing_opf.epub") is EpubParser.EpubIndexResult.Invalid)
        }

        // 4. Malformed OPF XML + HTML present -> Invalid.
        val malformedOpfWithHtml = makeZip(
            mapOf(
                "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""",
                "content.opf" to """<package><metadata><dc:title>Broken</package>""",
                "ch1.xhtml" to "<html><body><p>Hello</p></body></html>"
            )
        )
        ZipFile(malformedOpfWithHtml).use { zip ->
            assertTrue(EpubParser.indexZipForLibrary(zip, "bad_opf.epub") is EpubParser.EpubIndexResult.Invalid)
        }

        // 5. Valid container/OPF with '+' and '%20' in paths decodes cleanly without converting '+' to space.
        val plusHrefValid = makeZip(
            mapOf(
                "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="ops+dir/my%20book+1.opf"/></rootfiles></container>""",
                "ops+dir/my book+1.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Plus Book</dc:title></metadata><manifest><item id="c1" href="ch+1%20a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""",
                "ops+dir/ch+1 a.xhtml" to "<html><body><p>Plus content</p></body></html>"
            )
        )
        ZipFile(plusHrefValid).use { zip ->
            val indexed = EpubParser.indexZipForLibrary(zip, "plus.epub")
            assertTrue(indexed is EpubParser.EpubIndexResult.Valid)
            assertEquals("Plus Book", (indexed as EpubParser.EpubIndexResult.Valid).metadata.title)
        }
    }
    @Test
    fun unclosedPackageOrEmptyPackageNeverIndexesEvenWithHtml() {
        for (opf in listOf("<package>", "<package/>", "<package><metadata><title>Incomplete</title></metadata></package>")) {
            val file = makeZip(mapOf(
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""",
                "content.opf" to opf,
                "ch1.xhtml" to "<html><body>Fallback text is not proof of a valid package</body></html>"
            ))
            ZipFile(file).use { zip ->
                assertTrue(EpubParser.indexZipForLibrary(zip, "invalid.epub") is EpubParser.EpubIndexResult.Invalid)
            }
        }
    }

    @Test
    fun repairablePublisherMetadataIsReadWithoutMutatingArchive() {
        val file = makeZip(mapOf(
            "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""",
            "content.opf" to """<package><metadata><title>Books &amp; Tales &mdash; 1</title></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""",
            "ch1.xhtml" to "<html><body>Chapter one</body></html>"
        ))
        val before = file.readBytes()
        ZipFile(file).use { zip ->
            val result = EpubParser.indexZipForLibrary(zip, "repairable.epub")
            assertTrue(result is EpubParser.EpubIndexResult.Valid)
            assertEquals("Books & Tales — 1", (result as EpubParser.EpubIndexResult.Valid).metadata.title)
        }
        assertTrue(before.contentEquals(file.readBytes()))
        assertEquals(
            """<title>A &amp; B &#160; &amp; <![CDATA[C & D]]><!-- x & y --></title>""",
            EpubParser.repairPackageXmlText("""<title>A & B &nbsp; &amp; <![CDATA[C & D]]><!-- x & y --></title>""")
        )
        val declared = """<!DOCTYPE package SYSTEM "file:///not-read"><package>&unknown;</package>"""
        assertEquals(declared, EpubParser.repairPackageXmlText(declared))
    }

}
