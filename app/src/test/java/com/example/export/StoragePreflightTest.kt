package com.example.export

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.BookEntity
import com.example.data.db.LexiDatabase
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.BackupSyncRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StoragePreflightTest {

    private val context: Context by lazy { ApplicationProvider.getApplicationContext() }
    private val tempRoots = mutableListOf<File>()

    @After
    fun tearDown() {
        StoragePreflight.backendOverride = null
        tempRoots.forEach { it.deleteRecursively() }
        tempRoots.clear()
    }

    private fun newTempDir(prefix: String): File {
        val dir = kotlin.io.path.createTempDirectory(prefix).toFile()
        tempRoots.add(dir)
        return dir
    }

    private fun installBackend(
        sameVolumeResult: Boolean = true,
        declaredSizes: Map<String, Long?> = emptyMap(),
        probeForDir: (File?) -> SpaceProbe = { SpaceProbe.Unknown },
        probeForUri: (Uri?) -> SpaceProbe = { SpaceProbe.Unknown }
    ) {
        StoragePreflight.backendOverride = object : StoragePreflight.ProbeBackend {
            override fun probeDirectory(dir: File?): SpaceProbe = probeForDir(dir)
            override fun probeUriVolume(context: Context, uri: Uri?): SpaceProbe = probeForUri(uri)
            override fun sameVolume(context: Context, dirA: File?, dirB: File?): Boolean = sameVolumeResult
            override fun queryDeclaredSize(context: Context, uri: Uri?): Long? =
                uri?.toString()?.let { declaredSizes[it] }
        }
    }

    private fun buildMinimalEpubFile(target: File, title: String = "Test Novel"): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            val mimetypeBytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype").apply { method = ZipEntry.STORED }
            zos.putNextEntry(mimeEntry.apply {
                size = mimetypeBytes.size.toLong()
                compressedSize = mimetypeBytes.size.toLong()
                crc = java.util.zip.CRC32().apply { update(mimetypeBytes) }.value
            })
            zos.write(mimetypeBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>""".toByteArray(StandardCharsets.UTF_8)
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:test-123</dc:identifier>
    <dc:title>$title</dc:title>
    <dc:language>en</dc:language>
  </metadata>
  <manifest>
    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="c1"/>
  </spine>
</package>""".toByteArray(StandardCharsets.UTF_8)
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>Ch 1</title></head>
<body><p>Hello world in the original book.</p></body>
</html>""".toByteArray(StandardCharsets.UTF_8)
            )
            zos.closeEntry()
        }
        val bytes = baos.toByteArray()
        target.writeBytes(bytes)
        return bytes
    }

    @Test
    fun checkSpace_typedKnownAndUnknownAndZero() {
        val mb = 1024L * 1024L
        assertEquals(SpaceCheck.Allowed, StoragePreflight.checkSpace(SpaceProbe.Known(30 * mb), 5 * mb))
        assertEquals(
            SpaceCheck.Insufficient(need = 25 * mb, available = 10 * mb),
            StoragePreflight.checkSpace(SpaceProbe.Known(10 * mb), 5 * mb)
        )
        assertEquals(
            SpaceCheck.Insufficient(need = 25 * mb, available = 0L),
            StoragePreflight.checkSpace(SpaceProbe.Known(0L), 5 * mb)
        )
        // Unknown must never fabricate 0 or fail check.
        assertEquals(SpaceCheck.Unknown, StoragePreflight.checkSpace(SpaceProbe.Unknown, 500 * mb))
    }

    @Test
    fun math_addAndMulSaturateAtLongMax() {
        assertEquals(Long.MAX_VALUE, StoragePreflight.addSafe(Long.MAX_VALUE - 10L, 100L))
        assertEquals(Long.MAX_VALUE, StoragePreflight.mulSafe(Long.MAX_VALUE / 2L, 4L))
        assertEquals(0L, StoragePreflight.mulSafe(-5L, 100L))
    }

    @Test
    fun preflightVolumes_combinesPeakOnSameVolumeAndSplitsDifferentVolumes() {
        val dirA = newTempDir("volA")
        val dirB = newTempDir("volB")
        val mb = 1024L * 1024L

        // Same volume with 50 MB free cannot fit 20 MB cache + 20 MB output + 20 MB cushion = 60 MB.
        installBackend(
            sameVolumeResult = true,
            probeForDir = { SpaceProbe.Known(50 * mb) }
        )
        val sameVolVerdict = StoragePreflight.preflightVolumes(
            context = context,
            cacheDir = dirA,
            cacheBytes = 20 * mb,
            outputDir = dirB,
            outputUri = null,
            outputBytes = 20 * mb
        ) { where, need, avail -> "$where:$need:$avail" }
        assertTrue(sameVolVerdict is PreflightVerdict.Insufficient)

        // Different volumes with 50 MB each can fit 20+20=40 MB on cache and 20+20=40 MB on out.
        installBackend(
            sameVolumeResult = false,
            probeForDir = { SpaceProbe.Known(50 * mb) }
        )
        val splitVolVerdict = StoragePreflight.preflightVolumes(
            context = context,
            cacheDir = dirA,
            cacheBytes = 20 * mb,
            outputDir = dirB,
            outputUri = null,
            outputBytes = 20 * mb
        ) { where, need, avail -> "$where:$need:$avail" }
        assertTrue(splitVolVerdict is PreflightVerdict.Proceeding)
    }

    @Test
    fun rescueBackupUsesSmallCushionWhileOrdinaryExportsRequireLargeCushion() {
        val dir = newTempDir("cushion")
        val mb = 1024L * 1024L
        val threeMb = 3L * mb
        installBackend(
            sameVolumeResult = true,
            probeForDir = { SpaceProbe.Known(threeMb) },
            probeForUri = { SpaceProbe.Known(threeMb) }
        )

        val backupVerdict = StoragePreflight.preflightBackupFile(dir, 64 * 1024L)
        assertTrue(backupVerdict is PreflightVerdict.Proceeding)

        val bgVerdict = StoragePreflight.preflightBackgroundImport(dir)
        assertTrue(bgVerdict is PreflightVerdict.Insufficient)

        val epubCheckDlVerdict = StoragePreflight.preflightEpubCheckDownload(context)
        assertTrue(epubCheckDlVerdict is PreflightVerdict.Insufficient)
    }

    @Test
    fun safContentUriProbesAsUnknownAndReviewSnapshotDisclosesHonestNote() {
        val safUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADownload")
        assertEquals(SpaceProbe.Unknown, StoragePreflight.probeUriVolume(context, safUri))

        val key = ExportDraftSourceKey.forEpub("book-saf", isDirectPath = true)
        var draft = ExportDraftReducer.initialize(key, "SAF Book", "Author", null)
        draft = ExportDraftReducer.applyLoadedChapters(
            draft,
            listOf(SelectableExportChapter(index = 0, originalTitle = "Ch 1", exportTitle = "Ch 1", href = "ch1.xhtml", hrefs = listOf("ch1.xhtml"), wordCount = 1000, estimatedMinutes = 10, isSelected = true))
        )
        draft = draft.copy(selectedFolderUri = safUri.toString(), selectedFolderName = "Download")
        val snapshot = ExportReviewSnapshotBuilder.build(
            draft,
            ExportVoiceParams("pkg", "voice", "en-US", 1f, 1f, false),
            ExportVoiceDisplayLabels("TTS", "English", "Voice")
        )!!
        assertTrue(snapshot.sizeNote.contains("Destination free space could not be checked."))
    }

    @Test
    fun isOutOfSpaceError_detectsErrnoEnospcAndNestedAndCyclicCauses() {
        val enospc = ErrnoException("write", OsConstants.ENOSPC)
        assertTrue(StoragePreflight.isOutOfSpaceError(IOException("wrap", enospc)))
        assertTrue(StoragePreflight.isOutOfSpaceError(LowStorageException("full")))
        assertTrue(StoragePreflight.isOutOfSpaceError(IOException("No space left on device")))
        assertFalse(StoragePreflight.isOutOfSpaceError(IOException("Permission denied")))

        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertFalse(StoragePreflight.isOutOfSpaceError(a))
    }

    @Test
    fun audioEstimateUsesSingleChapterPeakWavPlusTotalMp3() {
        val chapters = listOf(
            ExportChapterRequest(index = 0, originalTitle = "Ch 1", exportTitle = "Ch 1", href = "c1.xhtml", hrefs = listOf("c1.xhtml"), wordCount = 1500, estimatedMinutes = 10),
            ExportChapterRequest(index = 1, originalTitle = "Ch 2", exportTitle = "Ch 2", href = "c2.xhtml", hrefs = listOf("c2.xhtml"), wordCount = 1500, estimatedMinutes = 10),
            ExportChapterRequest(index = 2, originalTitle = "Ch 3", exportTitle = "Ch 3", href = "c3.xhtml", hrefs = listOf("c3.xhtml"), wordCount = 1500, estimatedMinutes = 10)
        )
        val est = StoragePreflight.estimateAudioExportBytes(chapters, speechRate = 1.0f, includeCover = false, includeSyncMap = true)
        // Total output: 30 min * 60s * 12_000 B/s = 21.6 MB + sync map (~256 KB).
        // Cache temp peak: single chapter (10 min * 60s = 600s) * (48_000 + 12_000) + 1 MB = ~37 MB,
        // NOT 3x (~110 MB).
        assertTrue(est.expectedOutputBytes in 20_000_000L..25_000_000L)
        assertTrue(est.peakCacheTempBytes in 35_000_000L..42_000_000L)
    }

    @Test
    fun epubExporterLowSpacePreservesExistingDestinationAndSourceWithoutLeftoverTemp() = runBlocking<Unit> {
        val dir = newTempDir("epub_low_space")
        val sourceFile = File(dir, "source.epub")
        val destFile = File(dir, "edited.epub")
        val sourceBytes = buildMinimalEpubFile(sourceFile, "Source Book")
        val sentinelDestBytes = "EXISTING_VALID_EDITED_EPUB".toByteArray(StandardCharsets.UTF_8)
        destFile.writeBytes(sentinelDestBytes)

        installBackend(
            sameVolumeResult = true,
            probeForDir = { SpaceProbe.Known(512 * 1024L) },
            probeForUri = { SpaceProbe.Known(512 * 1024L) }
        )

        val result = EpubExporter.exportEditedEpubToUri(
            context = context,
            sourceFileKey = sourceFile.absolutePath,
            isDirectPath = true,
            bookId = 1L,
            visualRules = emptyList(),
            destinationUri = Uri.fromFile(destFile)
        )

        assertFalse(result.success)
        assertTrue(result.errorMessage.orEmpty().contains("Not enough storage", ignoreCase = true))
        assertArrayEquals(sourceBytes, sourceFile.readBytes())
        assertArrayEquals(sentinelDestBytes, destFile.readBytes())
        val leftovers = dir.listFiles().orEmpty().filter { it.name.contains(".tmp") }
        assertTrue("Expected zero .tmp files, found $leftovers", leftovers.isEmpty())
    }

    @Test
    fun backupSyncRepository_lowSpaceBlocksSafelyWhileThreeMbAllowsRescueBackup() = runBlocking<Unit> {
        val dir = newTempDir("backup_low_space")
        val outFile = File(dir, "manual_backup.json")
        val previousBackup = """{"version":2,"sentinel":"keep"}""".toByteArray(StandardCharsets.UTF_8)
        outFile.writeBytes(previousBackup)

        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java).allowMainThreadQueries().build()
        try {
            val prefs = PreferencesRepository(context)
            val bookId = db.bookDao().upsertBook(
                BookEntity(
                    fileKey = "/books/demo.epub",
                    folderKey = "/books",
                    isDirectPath = true,
                    title = "Demo",
                    author = "Author",
                    chapterCount = 5
                )
            )
            db.pronunciationRuleDao().insertRule(
                PronunciationRuleEntity(
                    findText = "foo",
                    replaceWith = "bar",
                    scope = PronunciationScope.BOOK,
                    bookId = bookId
                )
            )
            val repo = BackupSyncRepository(context, db, prefs)

            // Seed existing internal mirror sentinel so we can verify it stays intact under critical low space.
            val internalMirror = File(context.filesDir, BackupSyncRepository.AUTO_MIRROR_FILENAME)
            val mirrorSentinel = """{"sentinel":"mirror-intact"}""".toByteArray(StandardCharsets.UTF_8)
            internalMirror.writeBytes(mirrorSentinel)

            // 1. Critical low space (256 KB < 2 MB rescue cushion): both export & mirror refuse, existing files intact.
            installBackend(
                sameVolumeResult = true,
                probeForDir = { SpaceProbe.Known(256 * 1024L) },
                probeForUri = { SpaceProbe.Known(256 * 1024L) }
            )
            val failResult = repo.exportToUriChecked(Uri.fromFile(outFile))
            assertTrue(failResult.isFailure)
            assertTrue(failResult.exceptionOrNull() is LowStorageException)
            assertArrayEquals(previousBackup, outFile.readBytes())

            val mirrorFail = repo.mirrorToConfiguredExportFolder()
            assertFalse(mirrorFail)
            assertArrayEquals(mirrorSentinel, internalMirror.readBytes())

            // 2. Rescue space (3 MB > 2 MB rescue cushion + ~2 KB JSON): backup succeeds & import still works!
            val threeMb = 3L * 1024L * 1024L
            installBackend(
                sameVolumeResult = true,
                probeForDir = { SpaceProbe.Known(threeMb) },
                probeForUri = { SpaceProbe.Known(threeMb) }
            )
            val rescueResult = repo.exportToUriChecked(Uri.fromFile(outFile))
            assertTrue(rescueResult.isSuccess)
            val savedText = outFile.readText(StandardCharsets.UTF_8)
            assertTrue(savedText.contains("\"findText\": \"foo\""))

            val restoreResult = repo.importFromUri(Uri.fromFile(outFile))
            assertTrue(restoreResult.isSuccess)

            // 3. Oversized declared backup file is rejected cleanly without OOM.
            installBackend(
                declaredSizes = mapOf(Uri.fromFile(outFile).toString() to BackupSyncRepository.MAX_BACKUP_IMPORT_BYTES + 1L)
            )
            val oversizedResult = repo.importFromUri(Uri.fromFile(outFile))
            assertTrue(oversizedResult.isFailure)

            val leftovers = dir.listFiles().orEmpty().filter { it.name.contains(".tmp") || it.name.contains(".bak") }
            assertTrue("Expected zero leftover temp files, found $leftovers", leftovers.isEmpty())
            internalMirror.delete()
        } finally {
            db.close()
        }
    }
}
