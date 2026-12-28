package com.example.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class EpubValidatorAndCheckTest {

    private fun buildEpub(
        containerXml: String?,
        opfContent: String?,
        opfPath: String = "OEBPS/content.opf",
        chapters: Map<String, String> = mapOf(
            "OEBPS/ch1.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch1</title></head><body><p>Hello&nbsp;world.</p></body></html>""",
            "OEBPS/nav.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Nav</title></head><body><nav epub:type="toc"><ol><li><a href="ch1.xhtml">Ch 1</a></li></ol></nav></body></html>"""
        )
    ): File {
        val file = File.createTempFile("lexi-val-test", ".epub")
        file.deleteOnExit()
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(mimeBytes) }.value
            zos.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                this.crc = crc
            })
            zos.write(mimeBytes)
            zos.closeEntry()

            if (containerXml != null) {
                zos.putNextEntry(ZipEntry("META-INF/container.xml"))
                zos.write(containerXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            if (opfContent != null) {
                zos.putNextEntry(ZipEntry(opfPath))
                zos.write(opfContent.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            chapters.forEach { (name, body) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return file
    }

    private fun validOpf(prefixed: Boolean = false): String = if (prefixed) {
        """<?xml version="1.0" encoding="utf-8"?>
        <opf:package xmlns:opf="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
          <opf:metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="uid">urn:uuid:1234</dc:identifier>
            <dc:title>Prefixed Book</dc:title>
          </opf:metadata>
          <opf:manifest>
            <opf:item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
            <opf:item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
          </opf:manifest>
          <opf:spine><opf:itemref idref="ch1"/></opf:spine>
        </opf:package>"""
    } else {
        """<?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="uid">urn:uuid:1234</dc:identifier>
            <dc:title>Default NS Book</dc:title>
          </metadata>
          <manifest>
            <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
          </manifest>
          <spine><itemref idref="ch1"/></spine>
        </package>"""
    }

    @Test
    fun validator_acceptsDefaultAndPrefixedNamespaces_withRealEntryCount() {
        val defaultContainer = """<?xml version="1.0" encoding="utf-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val prefixedContainer = """<?xml version="1.0" encoding="utf-8"?>
            <ocf:container version="1.0" xmlns:ocf="urn:oasis:names:tc:opendocument:xmlns:container">
              <ocf:rootfiles><ocf:rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></ocf:rootfiles>
            </ocf:container>"""

        val r1 = EpubValidator.validateFile(buildEpub(defaultContainer, validOpf(prefixed = false)))
        assertTrue("Expected clean default NS report, got: ${r1.errors}", r1.isClean)
        assertEquals(5, r1.checkedEntries)
        assertEquals("No problems found in 5 entries", r1.summary())

        val r2 = EpubValidator.validateFile(buildEpub(prefixedContainer, validOpf(prefixed = true)))
        assertTrue("Expected clean prefixed NS report, got: ${r2.errors}", r2.isClean)
        assertEquals(5, r2.checkedEntries)
        assertTrue(r2.warnings.isEmpty())
    }

    @Test
    fun validator_distinguishesMalformedContainerFromMissingRootfile() {
        val malformed = buildEpub("<container><broken", validOpf())
        val rMalformed = EpubValidator.validateFile(malformed)
        assertFalse(rMalformed.isClean)
        assertTrue(rMalformed.errors.any { it.message.contains("not well-formed XML", ignoreCase = true) })

        val noRootfile = buildEpub(
            """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles/></container>""",
            validOpf()
        )
        val rNoRoot = EpubValidator.validateFile(noRootfile)
        assertFalse(rNoRoot.isClean)
        assertTrue(rNoRoot.errors.any { it.message.contains("names no rootfile", ignoreCase = true) })

        val blankRootfile = buildEpub(
            """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="   "/></rootfiles></container>""",
            validOpf()
        )
        val rBlank = EpubValidator.validateFile(blankRootfile)
        assertFalse(rBlank.isClean)
        assertTrue(rBlank.errors.any { it.message.contains("names no rootfile", ignoreCase = true) })
    }

    @Test
    fun validator_blocksExternalEntityExpansion() {
        val xxeContainer = """<?xml version="1.0"?>
            <!DOCTYPE container [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="&xxe;" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val report = EpubValidator.validateFile(buildEpub(xxeContainer, validOpf()))
        assertFalse(report.isClean)
        assertFalse(report.errors.any { it.message.contains("root:") })
    }

    @Test
    fun officialEpubCheck_reportsCleanWithoutZeroEntries_andNeverMasksInvalid() {
        val clean = EpubCheckRunner.parse("""{"ok":true,"engine":"5.4.0","result":{"valid":true,"messages":[]}}""")
        assertTrue(clean.valid)
        val cleanReport = clean.asReport()
        assertTrue(cleanReport.isClean)
        assertNull(cleanReport.checkedEntries)
        assertEquals("No problems reported by EPUBCheck 5.4.0", cleanReport.summary())
        assertFalse(cleanReport.summary().contains("0 entries"))

        val invalidWithEmptyMsgs = EpubCheckRunner.parse("""{"ok":true,"engine":"5.4.0","result":{"valid":false,"messages":[]}}""")
        assertFalse(invalidWithEmptyMsgs.valid)
        val invalidReport = invalidWithEmptyMsgs.asReport()
        assertFalse(invalidReport.isClean)
        assertEquals(1, invalidReport.errors.size)
        assertFalse(invalidReport.summary().contains("No problems"))

        val invalidWithErrors = EpubCheckRunner.parse(
            """{"ok":true,"engine":"5.4.0","result":{"valid":false,"messages":[{"severity":"ERROR","id":"RSC-005","message":"bad opf"}]}}"""
        )
        val errReport = invalidWithErrors.asReport()
        assertFalse(errReport.isClean)
        assertEquals(1, errReport.errors.size)
        assertEquals("RSC-005: bad opf", errReport.errors.single().message)

        val warningsOnly = EpubCheckRunner.parse(
            """{"ok":true,"engine":"5.4.0","result":{"valid":true,"messages":[{"severity":"WARNING","id":"OPF-014","message":"warn"}]}}"""
        )
        val warnReport = warningsOnly.asReport()
        assertTrue(warnReport.isClean)
        assertEquals(1, warnReport.warnings.size)
        assertEquals("1 warning(s), no errors", warnReport.summary())

        val missingValid = EpubCheckRunner.parse("""{"ok":true,"engine":"5.4.0","result":{"messages":[]}}""")
        assertFalse(missingValid.valid)
        assertFalse(missingValid.failure.isNullOrBlank())

        val malformedValid = EpubCheckRunner.parse("""{"ok":true,"engine":"5.4.0","result":{"valid":"yes","messages":[]}}""")
        assertFalse(malformedValid.valid)
        assertFalse(malformedValid.failure.isNullOrBlank())
    }

    @Test
    fun validator_handlesAndroidDocumentBuilderUnsupportedOperationException_andPlusHrefs() {
        val container = """<?xml version="1.0" encoding="utf-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val opfPlus = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">urn:uuid:plus</dc:identifier>
                <dc:title>Plus Book</dc:title>
              </metadata>
              <manifest>
                <item id="ch1" href="ch+1%20part.xhtml" media-type="application/xhtml+xml"/>
                <item id="nav" href="nav+toc.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>"""
        val epub = buildEpub(
            containerXml = container,
            opfContent = opfPlus,
            chapters = mapOf(
                "OEBPS/ch+1 part.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch+1</title></head><body><p>Plus</p></body></html>""",
                "OEBPS/nav+toc.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Nav</title></head><body><nav epub:type="toc"><ol><li><a href="ch+1%20part.xhtml">Ch 1</a></li></ol></nav></body></html>"""
            )
        )

        val delegate = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        val androidStubFactory = object : javax.xml.parsers.DocumentBuilderFactory() {
            override fun newDocumentBuilder() = delegate.apply { isNamespaceAware = isNamespaceAware }.newDocumentBuilder()
            override fun setAttribute(name: String?, value: Any?) { delegate.setAttribute(name, value) }
            override fun getAttribute(name: String?) = delegate.getAttribute(name)
            override fun setFeature(name: String?, value: Boolean) {
                throw UnsupportedOperationException("Unknown version 0.0")
            }
            override fun getFeature(name: String?) = false
            override fun setXIncludeAware(state: Boolean) {
                throw UnsupportedOperationException("Unknown version 0.0")
            }
            override fun setExpandEntityReferences(expandEntityRef: Boolean) {
                throw UnsupportedOperationException("Unknown version 0.0")
            }
            override fun setNamespaceAware(awareness: Boolean) {
                super.setNamespaceAware(awareness)
                delegate.isNamespaceAware = awareness
            }
        }

        val previous = EpubValidator.documentBuilderFactoryProvider
        try {
            EpubValidator.documentBuilderFactoryProvider = { androidStubFactory }
            val clean = EpubValidator.validateFile(epub)
            assertTrue("Expected clean validation despite Android UOE, got: ${clean.errors}", clean.isClean)

            // XXE must still be blocked even when parser feature setters throw UOE.
            val xxeEpub = buildEpub(
                """<?xml version="1.0"?><!DOCTYPE container [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""",
                opfPlus
            )
            val xxeReport = EpubValidator.validateFile(xxeEpub)
            assertFalse(xxeReport.isClean)
        } finally {
            EpubValidator.documentBuilderFactoryProvider = previous
        }
    }

    @Test
    fun validator_distinguishesParserConfigFailureFromMalformedXml() {
        val validContainer = """<?xml version="1.0" encoding="utf-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val epub = buildEpub(validContainer, validOpf())
        val failingFactory = object : javax.xml.parsers.DocumentBuilderFactory() {
            override fun newDocumentBuilder(): javax.xml.parsers.DocumentBuilder {
                throw javax.xml.parsers.ParserConfigurationException("Parser init failed")
            }
            override fun setAttribute(name: String?, value: Any?) = Unit
            override fun getAttribute(name: String?): Any? = null
            override fun setFeature(name: String?, value: Boolean) = Unit
            override fun getFeature(name: String?) = false
        }
        val previous = EpubValidator.documentBuilderFactoryProvider
        try {
            EpubValidator.documentBuilderFactoryProvider = { failingFactory }
            val report = EpubValidator.validateFile(epub)
            assertFalse(report.isClean)
            assertTrue(report.errors.any { it.message.contains("XML parser error", ignoreCase = true) })
            assertFalse(report.errors.any { it.message.contains("not well-formed XML", ignoreCase = true) })
        } finally {
            EpubValidator.documentBuilderFactoryProvider = previous
        }
    }

    @Test
    fun validator_decodesPercentEncodedContainerRootfile_withoutDoubleDecodingOrBreakingPlus() {
        val container = """<?xml version="1.0" encoding="utf-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS+1/my%20book%20100%25.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>"""
        val opf = """<?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">urn:uuid:pct</dc:identifier>
                <dc:title>Percent Book</dc:title>
              </metadata>
              <manifest>
                <item id="ch1" href="ch%2520+1%23a.xhtml" media-type="application/xhtml+xml"/>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>"""
        val epub = buildEpub(
            containerXml = container,
            opfContent = opf,
            opfPath = "OEBPS+1/my book 100%.opf",
            chapters = mapOf(
                "OEBPS+1/ch%20+1#a.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch</title></head><body><p>Ok</p></body></html>""",
                "OEBPS+1/nav.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Nav</title></head><body><nav epub:type="toc"><ol><li><a href="ch%2520+1%23a.xhtml">Ch</a></li></ol></nav></body></html>"""
            )
        )

        val report = EpubValidator.validateFile(epub)
        assertTrue("Expected valid encoded rootfile EPUB, got: ${report.errors}", report.isClean)
    }
}
