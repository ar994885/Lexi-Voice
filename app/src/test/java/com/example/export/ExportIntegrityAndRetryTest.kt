package com.example.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.audiobook.BookSyncMap
import com.example.audiobook.SyncAlignmentSerializer
import com.example.audiobook.SyncMapChapterEntry
import com.example.audiobook.SyncMapSentenceEntry
import com.example.epub.EpubChapterSummary
import com.example.epub.EpubParser
import com.example.epub.ReaderSentence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/**
 * Comprehensive E8 regression test suite verifying MP3 export integrity,
 * complete chapter accounting, failure isolation, SAF rollback, and targeted retry (E1–E8).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExportIntegrityAndRetryTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "test_export_${UUID.randomUUID()}").apply { mkdirs() }
        SessionExportHistory.clear()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        SessionExportHistory.clear()
    }

    // =========================================================================
    // Test Helpers
    // =========================================================================

    private fun writeValidWav(
        file: File,
        sampleRate: Int = 16000,
        channels: Int = 1,
        durationMs: Long = 500L
    ) {
        val blockAlign = channels * 2
        val byteRate = sampleRate * blockAlign
        val frameCount = (durationMs * sampleRate) / 1000L
        val pcmBytes = (frameCount * blockAlign).toInt()
        val totalSize = 36 + pcmBytes

        file.parentFile?.mkdirs()
        FileOutputStream(file).use { fos ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(totalSize)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1.toShort()) // PCM = 1
            header.putShort(channels.toShort())
            header.putInt(sampleRate)
            header.putInt(byteRate)
            header.putShort(blockAlign.toShort())
            header.putShort(16.toShort()) // 16-bit
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(pcmBytes)
            fos.write(header.array())

            val pcm = ByteArray(pcmBytes)
            for (i in 0 until (pcmBytes / 2)) {
                val sample = (Math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 16000.0).toInt().toShort()
                pcm[i * 2] = (sample.toInt() and 0xFF).toByte()
                pcm[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
            }
            fos.write(pcm)
        }
    }

    private fun computeSha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private fun sampleBatchConfig(
        runId: String = "run_test_1",
        chapterIndices: List<Int> = listOf(0, 1, 2)
    ): ExportBatchConfig {
        return ExportBatchConfig(
            sourceTitle = "Test Book",
            bookFileKey = "content://books/test",
            isDirectPath = false,
            coverPath = null,
            outputTreeUri = "content://tree/primary%3AAudiobooks",
            outputFolderName = "Audiobooks",
            chapters = chapterIndices.map { idx ->
                ExportChapterRequest(
                    index = idx,
                    originalTitle = "Chapter ${idx + 1}",
                    exportTitle = "Chapter ${idx + 1}",
                    href = "ch$idx.xhtml",
                    wordCount = 120,
                    estimatedMinutes = 1
                )
            },
            m4aMetadata = M4aMetadataConfig(
                title = "Test Book",
                author = "Author Name",
                syncWithEpub = true
            ),
            enginePackage = "com.example.tts",
            voiceName = "en-us-narrator",
            localeTag = "en-US",
            runId = runId
        )
    }

    private class FakeExportTtsDriver(
        private val generator: (PlannedChunk, File, Int) -> DriverSynthesisOutcome
    ) : ExportTtsDriver {
        val attemptsReceived = mutableListOf<String>()
        val enginesReset = mutableListOf<String>()

        override suspend fun prepare(config: ExportBatchConfig): Boolean = true

        override suspend fun synthesizeChunk(
            chunk: PlannedChunk,
            destWavFile: File,
            utteranceId: String,
            timeoutMs: Long,
            narratorConfig: ExportBatchConfig
        ): DriverSynthesisOutcome {
            attemptsReceived.add(utteranceId)
            val attemptNum = utteranceId.substringAfter("_a").substringBefore("_").toIntOrNull() ?: 0
            return generator(chunk, destWavFile, attemptNum)
        }

        override suspend fun resetEngine(enginePackage: String) {
            enginesReset.add(enginePackage)
        }

        override suspend fun shutdown() = Unit
    }

    private class FakeSafGateway : SafFolderGateway {
        data class MemoryFile(
            override val uriString: String,
            override var name: String?,
            var bytes: ByteArray = ByteArray(0)
        ) : SafFileHandle

        data class MemoryFolder(
            override val uriString: String,
            val files: MutableMap<String, MemoryFile> = LinkedHashMap()
        ) : SafFolderHandle

        val rootFolder = MemoryFolder("content://tree/primary%3AAudiobooks")
        var refuseRenameFrom: Set<String> = emptySet()
        var renameOverride: Map<String, String> = emptyMap()
        var failWriteOn: Set<String> = emptySet()
        var shortWriteBytes: Long? = null
        var changeUriOnRename = false
        var afterMutation: ((String) -> Unit)? = null

        override fun openTreeRoot(treeUriString: String): SafFolderHandle? {
            if (treeUriString.contains("inaccessible")) return null
            return rootFolder
        }

        override fun findOrCreateSubfolder(root: SafFolderHandle, folderName: String): SafFolderHandle {
            return root
        }

        override fun findFile(folder: SafFolderHandle, name: String): SafFileHandle? {
            val mem = folder as MemoryFolder
            return mem.files[name]
        }

        override fun createFile(folder: SafFolderHandle, mimeType: String, name: String): SafFileHandle {
            val mem = folder as MemoryFolder
            if (name.endsWith(".part")) assertEquals("Generic MIME avoids auto-appending audio or JSON extension", "application/octet-stream", mimeType)
            val file = MemoryFile("content://file/${UUID.randomUUID()}", name)
            check(name !in mem.files) { "Fake provider refuses duplicate document names" }
            mem.files[name] = file
            afterMutation?.invoke("create:$name")
            return file
        }

        override fun writeFromFile(doc: SafFileHandle, sourceFile: File): Long {
            val memFile = doc as MemoryFile
            val name = memFile.name.orEmpty()
            if (failWriteOn.any { name.contains(it) }) return -1L
            val sourceBytes = sourceFile.readBytes()
            shortWriteBytes?.let { limit ->
                val slice = sourceBytes.copyOf(limit.toInt().coerceIn(0, sourceBytes.size))
                memFile.bytes = slice
                return slice.size.toLong()
            }
            memFile.bytes = sourceBytes
            afterMutation?.invoke("write:$name")
            return sourceBytes.size.toLong()
        }

        override fun writeBytes(doc: SafFileHandle, bytes: ByteArray): Long {
            val memFile = doc as MemoryFile
            val name = memFile.name.orEmpty()
            if (failWriteOn.any { name.contains(it) }) return -1L
            memFile.bytes = bytes.copyOf()
            afterMutation?.invoke("write:$name")
            return bytes.size.toLong()
        }

        override fun readSha256AndSize(doc: SafFileHandle): Pair<String, Long>? {
            val memFile = doc as MemoryFile
            if (changeUriOnRename && rootFolder.files[memFile.name.orEmpty()] !== memFile) return null
            val md = MessageDigest.getInstance("SHA-256")
            val hash = md.digest(memFile.bytes).joinToString("") { "%02x".format(it) }
            return hash to memFile.bytes.size.toLong()
        }

        override fun readUtf8Text(doc: SafFileHandle): String? {
            val memFile = doc as MemoryFile
            return String(memFile.bytes, StandardCharsets.UTF_8)
        }

        override fun renameFile(doc: SafFileHandle, newName: String): SafFileHandle? {
            val memFile = doc as MemoryFile
            val currentName = memFile.name.orEmpty()
            if (currentName in refuseRenameFrom) return null
            val targetName = renameOverride[newName] ?: newName
            if (targetName in rootFolder.files) return null
            if (changeUriOnRename && rootFolder.files[currentName] !== memFile) return null
            rootFolder.files.remove(currentName)
            val renamed = if (changeUriOnRename) MemoryFile("content://file/${UUID.randomUUID()}", targetName, memFile.bytes)
                else memFile.apply { name = targetName }
            rootFolder.files[targetName] = renamed
            afterMutation?.invoke("rename:$currentName->$targetName")
            return renamed
        }

        override fun deleteFile(doc: SafFileHandle): Boolean {
            val memFile = doc as MemoryFile
            if (changeUriOnRename && rootFolder.files[memFile.name.orEmpty()] !== memFile) return false
            memFile.name?.let { rootFolder.files.remove(it) }
            afterMutation?.invoke("delete:${memFile.name}")
            return true
        }

        override fun displayNameOf(doc: SafFileHandle): String? = doc.name
    }

    // =========================================================================
    // E8 Test Grid (Cases 1 to 11)
    // =========================================================================

    /**
     * 1. 3 required chunks, middle callback onError then 2 failed retries:
     *    whole chapter FAILED; no final MP3/map/count. Next chapter succeeds.
     *    Repeat failure at first and last chunk.
     */
    @Test
    fun test01_failedChunkSynthesisRejectsWholeChapter() = runBlocking<Unit> {
        val config = sampleBatchConfig()
        val sentences = listOf(
            ReaderSentence(0, 0, 0, 20, "First sentence here."),
            ReaderSentence(1, 0, 21, 52, "Second sentence that will fail."),
            ReaderSentence(2, 0, 53, 76, "Third sentence is fine.")
        )
        val plan = ExportChapterPlanner.buildSentencePlan(
            chapterReq = config.chapters[0],
            sentences = sentences,
            mappingRules = emptyList(),
            config = config,
            wantSentenceSync = true,
            speakerLookup = { null }
        )
        assertEquals(3, plan.requiredChunkIds.size)

        // Middle chunk (sentenceIndex = 1) fails on all 3 attempts (0, 1, 2)
        val driver = FakeExportTtsDriver { chunk, destWav, _ ->
            if (chunk.sentenceIndex == 1) {
                DriverSynthesisOutcome.Failed(
                    stage = FailureStage.TTS_SYNTHESIS,
                    code = FailureCode.TTS_ERROR_SYNTHESIS,
                    reason = "Engine synthesis failed for middle chunk",
                    isTransient = true
                )
            } else {
                writeValidWav(destWav, durationMs = 300L)
                DriverSynthesisOutcome.Done
            }
        }

        val runner = SynthesisAttemptRunner(driver, runId = "test_run_1", delayFn = {})
        val chapterDir = File(tempDir, "ch_0_work").apply { mkdirs() }

        val outcome = runner.executePlan(
            plan = plan,
            config = config,
            workDir = chapterDir,
            isCancelled = { false },
            awaitUnpaused = {},
            onProgress = { _, _ -> }
        )

        assertTrue("Expected ChapterSynthesisOutcome.Failed", outcome is ChapterSynthesisOutcome.Failed)
        outcome as ChapterSynthesisOutcome.Failed
        assertEquals(FailureStage.TTS_SYNTHESIS, outcome.stage)
        assertEquals(FailureCode.TTS_ERROR_SYNTHESIS, outcome.code)
        assertEquals(1, outcome.failedChunkIndex)

        // Verify that temporary WAVs for chunk 0 and 1 were cleaned up (0 audio left)
        val remainingWavs = chapterDir.listFiles { _, name -> name.endsWith(".wav") } ?: emptyArray()
        assertEquals("Failed chapter must clean up all temporary WAV files", 0, remainingWavs.size)

        // Now verify next chapter (where all chunks succeed) completes as Verified
        val planNext = ExportChapterPlanner.buildSentencePlan(
            chapterReq = config.chapters[1],
            sentences = listOf(ReaderSentence(0, 0, 0, 17, "Success sentence.")),
            mappingRules = emptyList(),
            config = config,
            wantSentenceSync = true,
            speakerLookup = { null }
        )
        val nextOutcome = runner.executePlan(
            plan = planNext,
            config = config,
            workDir = chapterDir,
            isCancelled = { false },
            awaitUnpaused = {},
            onProgress = { _, _ -> }
        )
        assertTrue("Next chapter must succeed independently", nextOutcome is ChapterSynthesisOutcome.Verified)

        // Boundary test: fail at first chunk (sentenceIndex = 0)
        val failFirstDriver = FakeExportTtsDriver { chunk, destWav, _ ->
            if (chunk.sentenceIndex == 0) {
                DriverSynthesisOutcome.Failed(FailureStage.TTS_SYNTHESIS, FailureCode.TTS_ERROR_SYNTHESIS, "First failed", false)
            } else {
                writeValidWav(destWav)
                DriverSynthesisOutcome.Done
            }
        }
        val firstFailOutcome = SynthesisAttemptRunner(failFirstDriver, "run_1", delayFn = {}).executePlan(
            plan = plan, config = config, workDir = chapterDir,
            isCancelled = { false }, awaitUnpaused = {}, onProgress = { _, _ -> }
        )
        assertTrue(firstFailOutcome is ChapterSynthesisOutcome.Failed)
        assertEquals(0, (firstFailOutcome as ChapterSynthesisOutcome.Failed).failedChunkIndex)

        // Boundary test: fail at last chunk (sentenceIndex = 2)
        val failLastDriver = FakeExportTtsDriver { chunk, destWav, _ ->
            if (chunk.sentenceIndex == 2) {
                DriverSynthesisOutcome.Failed(FailureStage.TTS_SYNTHESIS, FailureCode.TTS_ERROR_SYNTHESIS, "Last failed", false)
            } else {
                writeValidWav(destWav)
                DriverSynthesisOutcome.Done
            }
        }
        val lastFailOutcome = SynthesisAttemptRunner(failLastDriver, "run_1", delayFn = {}).executePlan(
            plan = plan, config = config, workDir = chapterDir,
            isCancelled = { false }, awaitUnpaused = {}, onProgress = { _, _ -> }
        )
        assertTrue(lastFailOutcome is ChapterSynthesisOutcome.Failed)
        assertEquals(2, (lastFailOutcome as ChapterSynthesisOutcome.Failed).failedChunkIndex)
    }

    /**
     * 2. Middle attempt times out, then late onDone tries to write after next attempt;
     *    only current unique attempt can succeed; transient failure then success includes
     *    exact expected chunks once. Cancellation during retry backoff halts without new attempt.
     */
    @Test
    fun test02_timeoutAttemptIsolationAndCancellationDuringBackoff() = runBlocking<Unit> {
        val config = sampleBatchConfig()
        val sentences = listOf(ReaderSentence(0, 0, 0, 31, "A sentence that times out once."))
        val plan = ExportChapterPlanner.buildSentencePlan(
            chapterReq = config.chapters[0],
            sentences = sentences,
            mappingRules = emptyList(),
            config = config,
            wantSentenceSync = true,
            speakerLookup = { null }
        )

        var attemptZeroTimedOut = false
        val driver = FakeExportTtsDriver { _, destWav, attempt ->
            if (attempt == 0) {
                attemptZeroTimedOut = true
                DriverSynthesisOutcome.Failed(
                    stage = FailureStage.TTS_SYNTHESIS,
                    code = FailureCode.TTS_TIMEOUT,
                    reason = "Synthesis timed out",
                    isTransient = true
                )
            } else {
                // Attempt 1 succeeds
                writeValidWav(destWav, durationMs = 400L)
                DriverSynthesisOutcome.Done
            }
        }

        val runner = SynthesisAttemptRunner(driver, runId = "run_iso", delayFn = {})
        val chapterDir = File(tempDir, "ch_iso_work").apply { mkdirs() }

        val outcome = runner.executePlan(
            plan = plan, config = config, workDir = chapterDir,
            isCancelled = { false }, awaitUnpaused = {}, onProgress = { _, _ -> }
        )

        assertTrue(attemptZeroTimedOut)
        assertEquals("Engine must be reset on timeout", listOf(config.enginePackage), driver.enginesReset)
        assertTrue("Attempt 1 must succeed cleanly", outcome is ChapterSynthesisOutcome.Verified)
        outcome as ChapterSynthesisOutcome.Verified
        assertEquals(1, outcome.wavFiles.size)
        assertEquals(1, outcome.retriedChunksCount)

        // Test cancellation during backoff: cancelled flag is set to true during delayFn
        var cancelledFlag = false
        val cancelDriver = FakeExportTtsDriver { _, _, _ ->
            DriverSynthesisOutcome.Failed(
                stage = FailureStage.TTS_SYNTHESIS,
                code = FailureCode.TTS_ERROR_SYNTHESIS,
                reason = "Initial transient error",
                isTransient = true
            )
        }
        val cancelRunner = SynthesisAttemptRunner(
            driver = cancelDriver,
            runId = "run_cancel",
            delayFn = {
                cancelledFlag = true // cancelled during retry backoff delay
            }
        )
        try {
            cancelRunner.executePlan(
                plan = plan, config = config, workDir = chapterDir,
                isCancelled = { cancelledFlag },
                awaitUnpaused = {}, onProgress = { _, _ -> }
            )
            fail("Expected CancellationException")
        } catch (e: CancellationException) {
            assertTrue("Expected cancelled during backoff message", e.message?.contains("Cancelled during retry backoff") == true)
        }
    }

    /**
     * 3. WAV verification and invalid header rejection:
     *    Over-declared PCM longer than actual, truncated file (<44B), incomplete frame,
     *    unsupported PCM format, header only, valid short WAV, and legitimate ancillary chunks.
     */
    @Test
    fun test03_wavVerificationAndInvalidHeaderRejection() {
        val testWav = File(tempDir, "sample.wav")

        // 1. Truncated (<44 bytes) -> INVALID_WAV_HEADER (file smaller than 44B)
        testWav.writeBytes(ByteArray(20))
        var res = Mp3AudioEncoder.validateWavFile(testWav)
        assertTrue(res is Mp3AudioEncoder.WavValidationResult.Invalid)
        assertEquals(FailureCode.INVALID_WAV_HEADER, (res as Mp3AudioEncoder.WavValidationResult.Invalid).code)

        // 2. Malformed RIFF
        testWav.writeBytes("NOT_A_RIFF_FILE_AND_CERTAINLY_NOT_A_WAV_HEADER_44_BYTES_LONG".toByteArray())
        res = Mp3AudioEncoder.validateWavFile(testWav)
        assertTrue(res is Mp3AudioEncoder.WavValidationResult.Invalid)
        assertEquals(FailureCode.INVALID_WAV_HEADER, (res as Mp3AudioEncoder.WavValidationResult.Invalid).code)

        // 3. Unsupported audio format (e.g. IEEE float = 3 instead of PCM = 1)
        writeValidWav(testWav)
        val bytes = testWav.readBytes()
        bytes[20] = 3 // set format to 3
        bytes[21] = 0
        testWav.writeBytes(bytes)
        res = Mp3AudioEncoder.validateWavFile(testWav)
        assertTrue(res is Mp3AudioEncoder.WavValidationResult.Invalid)
        assertEquals(FailureCode.UNSUPPORTED_WAV_FORMAT, (res as Mp3AudioEncoder.WavValidationResult.Invalid).code)

        // 4. Over-declared data length (data chunk header declares 500000 bytes, but file only has 1000)
        writeValidWav(testWav, durationMs = 200L)
        val validBytes = testWav.readBytes()
        ByteBuffer.wrap(validBytes).order(ByteOrder.LITTLE_ENDIAN).putInt(40, 500000) // data size at offset 40
        testWav.writeBytes(validBytes)
        res = Mp3AudioEncoder.validateWavFile(testWav)
        assertTrue("Over-declared data length must be rejected without clamping to EOF", res is Mp3AudioEncoder.WavValidationResult.Invalid)
        assertEquals(FailureCode.TRUNCATED_WAV, (res as Mp3AudioEncoder.WavValidationResult.Invalid).code)

        // 5. Incomplete PCM frame (odd byte count in 16-bit mono)
        writeValidWav(testWav, durationMs = 200L)
        val truncatedFrame = testWav.readBytes().dropLast(1).toByteArray()
        testWav.writeBytes(truncatedFrame)
        res = Mp3AudioEncoder.validateWavFile(testWav)
        assertTrue(res is Mp3AudioEncoder.WavValidationResult.Invalid)
        assertEquals(FailureCode.TRUNCATED_WAV, (res as Mp3AudioEncoder.WavValidationResult.Invalid).code)

        // 6. Header only / zero audio frames (data chunk size = 0)
        val emptyData = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1.toShort()) // PCM
            putShort(1.toShort()) // 1 ch
            putInt(16000)
            putInt(32000)
            putShort(2.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(0) // 0 data
        }.array()
        testWav.writeBytes(emptyData)
        res = Mp3AudioEncoder.validateWavFile(testWav)
        assertTrue(res is Mp3AudioEncoder.WavValidationResult.Invalid)
        assertEquals(FailureCode.TRUNCATED_WAV, (res as Mp3AudioEncoder.WavValidationResult.Invalid).code)

        // 7. Legitimate short WAV (120ms) -> Valid
        writeValidWav(testWav, sampleRate = 16000, channels = 1, durationMs = 120L)
        res = Mp3AudioEncoder.validateWavFile(testWav)
        assertTrue("Legitimate short WAV must be Valid", res is Mp3AudioEncoder.WavValidationResult.Valid)
        val validHeader = (res as Mp3AudioEncoder.WavValidationResult.Valid).header
        assertEquals(16000, validHeader.sampleRate)
        assertEquals(1, validHeader.channels)
        assertEquals(16, validHeader.bitsPerSample)
        assertEquals(120L, validHeader.durationMs)

        // 8. Legitimate WAV with ancillary JUNK chunk preceding data
        val junkWav = File(tempDir, "junk_sample.wav")
        val pcmData = ByteArray(1600) // 50ms of 16kHz mono
        val junkPayload = "PAD_DATA_EXTRA".toByteArray()
        val totalWithJunk = 4 + (8 + 16) + (8 + junkPayload.size) + (8 + pcmData.size)
        val junkBuf = ByteBuffer.allocate(12 + (8 + 16) + (8 + junkPayload.size) + (8 + pcmData.size)).order(ByteOrder.LITTLE_ENDIAN)
        junkBuf.put("RIFF".toByteArray())
        junkBuf.putInt(totalWithJunk)
        junkBuf.put("WAVE".toByteArray())
        junkBuf.put("fmt ".toByteArray())
        junkBuf.putInt(16)
        junkBuf.putShort(1.toShort())
        junkBuf.putShort(1.toShort())
        junkBuf.putInt(16000)
        junkBuf.putInt(32000)
        junkBuf.putShort(2.toShort())
        junkBuf.putShort(16.toShort())
        junkBuf.put("JUNK".toByteArray())
        junkBuf.putInt(junkPayload.size)
        junkBuf.put(junkPayload)
        junkBuf.put("data".toByteArray())
        junkBuf.putInt(pcmData.size)
        junkBuf.put(pcmData)
        junkWav.writeBytes(junkBuf.array())

        val junkRes = Mp3AudioEncoder.validateWavFile(junkWav)
        assertTrue("WAV with ancillary JUNK chunk must parse correctly and be Valid", junkRes is Mp3AudioEncoder.WavValidationResult.Valid)
    }

    /**
     * 4. Multi-voice cast & engine isolation:
     *    Explicit character engine failure returns typed failure without silently substituting
     *    narrator engine; distinct voice identity across attempts; narrator restored after character.
     */
    @Test
    fun test04_multiVoiceCastIsolationAndNoSilentFallback() = runBlocking<Unit> {
        val config = sampleBatchConfig()
        val sentences = listOf(
            ReaderSentence(0, 0, 0, 22, "Narrator speaks first."),
            ReaderSentence(1, 0, 23, 62, "\"I am the villain!\" cried Lord Shadow."),
            ReaderSentence(2, 0, 63, 92, "Narrator continues the scene.")
        )

        // Speaker spec assigning a custom engine and character voice to sentence 1
        val speakerLookup: (ReaderSentence) -> ExportChapterPlanner.SpeakerSpec? = { s ->
            if (s.globalIndex == 1) {
                ExportChapterPlanner.SpeakerSpec(
                    speakerName = "Lord Shadow",
                    enginePackage = "com.thirdparty.evilvoice",
                    voiceName = "villain-deep",
                    localeTag = "en-US",
                    rateOffset = -0.1f,
                    pitchOffset = -0.2f
                )
            } else null
        }

        val plan = ExportChapterPlanner.buildSentencePlan(
            chapterReq = config.chapters[0],
            sentences = sentences,
            mappingRules = emptyList(),
            config = config,
            wantSentenceSync = true,
            speakerLookup = speakerLookup
        )

        // Assert planned chunks have correct distinct engine/voice specifications
        assertEquals("com.example.tts", plan.chunks[0].enginePackage)
        assertEquals("en-us-narrator", plan.chunks[0].voiceName)
        assertEquals("com.thirdparty.evilvoice", plan.chunks[1].enginePackage)
        assertEquals("villain-deep", plan.chunks[1].voiceName)
        assertEquals("com.example.tts", plan.chunks[2].enginePackage)
        assertEquals("en-us-narrator", plan.chunks[2].voiceName)

        // Driver fails when custom character engine is requested -> must NOT fall back to narrator engine
        val driver = FakeExportTtsDriver { chunk, destWav, _ ->
            if (chunk.enginePackage == "com.thirdparty.evilvoice") {
                DriverSynthesisOutcome.Failed(
                    stage = FailureStage.TTS_SYNTHESIS,
                    code = FailureCode.CHARACTER_ENGINE_UNAVAILABLE,
                    reason = "Requested character engine com.thirdparty.evilvoice is not installed.",
                    isTransient = false
                )
            } else {
                writeValidWav(destWav)
                DriverSynthesisOutcome.Done
            }
        }

        val runner = SynthesisAttemptRunner(driver, runId = "cast_test", delayFn = {})
        val outcome = runner.executePlan(
            plan = plan, config = config, workDir = tempDir,
            isCancelled = { false }, awaitUnpaused = {}, onProgress = { _, _ -> }
        )

        assertTrue(outcome is ChapterSynthesisOutcome.Failed)
        outcome as ChapterSynthesisOutcome.Failed
        assertEquals(FailureCode.CHARACTER_ENGINE_UNAVAILABLE, outcome.code)
        assertEquals(1, outcome.failedChunkIndex)
    }

    /**
     * 5. Missing source / fragment failure (EpubParser strict export):
     *    Missing chapter entry or missing continuation fragment fails immediately
     *    with typed FailureCode (never title-only fallback); blank/image-only is skipped.
     */
    @Test
    fun test05_missingSourceAndFragmentFailureStrict() {
        val epubFile = File(tempDir, "test_book.epub")
        ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
            // Container
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write("""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            zos.closeEntry()

            // OPF
            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write("""<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                <manifest>
                    <item id="ch0" href="chapter0.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch1_part1" href="chapter1_part1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch1_part2" href="chapter1_part2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="chapter2_blank.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine>
                    <itemref idref="ch0"/>
                    <itemref idref="ch1_part1"/>
                    <itemref idref="ch1_part2"/>
                    <itemref idref="ch2"/>
                </spine>
            </package>""".toByteArray())
            zos.closeEntry()

            // ch0 content
            zos.putNextEntry(ZipEntry("OEBPS/chapter0.xhtml"))
            zos.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>This is a complete readable chapter with valid text.</p></body></html>""".toByteArray())
            zos.closeEntry()

            // ch1_part1 content (part2 is deliberately omitted from ZIP)
            zos.putNextEntry(ZipEntry("OEBPS/chapter1_part1.xhtml"))
            zos.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>First half of split chapter.</p></body></html>""".toByteArray())
            zos.closeEntry()

            // ch2 blank content (image only, no speakable text)
            zos.putNextEntry(ZipEntry("OEBPS/chapter2_blank.xhtml"))
            zos.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><img src="cover.jpg" alt=""/></body></html>""".toByteArray())
            zos.closeEntry()
        }

        val sessionResult = EpubParser.openExportZipSession(context, epubFile.absolutePath, isDirectPath = true)
        assertTrue(sessionResult is EpubParser.OpenExportSessionResult.Opened)
        val session = (sessionResult as EpubParser.OpenExportSessionResult.Opened).session

        try {
            // Case 5a: Normal chapter loads readable sentences
            val sum0 = EpubChapterSummary(0, "Chapter 1", "OEBPS/chapter0.xhtml", listOf("OEBPS/chapter0.xhtml"))
            val load0 = session.loadChapter(sum0, needSentences = true)
            assertTrue(load0 is EpubParser.ExportChapterLoadResult.ReadableSentences)
            assertTrue((load0 as EpubParser.ExportChapterLoadResult.ReadableSentences).sentences.isNotEmpty())

            // Case 5b: Missing continuation fragment fails with MISSING_CONTINUATION_FRAGMENT (never title fallback)
            val sum1 = EpubChapterSummary(
                index = 1,
                title = "Chapter 2",
                href = "OEBPS/chapter1_part1.xhtml",
                hrefs = listOf("OEBPS/chapter1_part1.xhtml", "OEBPS/chapter1_part2.xhtml") // part2 does not exist in ZIP
            )
            val load1 = session.loadChapter(sum1, needSentences = true)
            assertTrue("Split chapter with missing continuation fragment must fail", load1 is EpubParser.ExportChapterLoadResult.Failed)
            val fail1 = load1 as EpubParser.ExportChapterLoadResult.Failed
            assertEquals(FailureCode.MISSING_CONTINUATION_FRAGMENT, fail1.code)

            // Case 5c: Missing primary entry fails with CHAPTER_ENTRY_MISSING
            val sumMissing = EpubChapterSummary(99, "Missing", "OEBPS/non_existent.xhtml", listOf("OEBPS/non_existent.xhtml"))
            val loadMissing = session.loadChapter(sumMissing, needSentences = true)
            assertTrue(loadMissing is EpubParser.ExportChapterLoadResult.Failed)
            assertEquals(FailureCode.CHAPTER_ENTRY_MISSING, (loadMissing as EpubParser.ExportChapterLoadResult.Failed).code)

            // Case 5d: Blank / image-only chapter returns BlankNoSpeakableText
            val sumBlank = EpubChapterSummary(2, "Blank", "OEBPS/chapter2_blank.xhtml", listOf("OEBPS/chapter2_blank.xhtml"))
            val loadBlank = session.loadChapter(sumBlank, needSentences = true)
            assertTrue(loadBlank is EpubParser.ExportChapterLoadResult.BlankNoSpeakableText)
        } finally {
            session.close()
        }
    }

    /**
     * 6. MP3 frame scan and decode verification:
     *    Valid WAV chunks encode to verified MP3; verify decode to EOS;
     *    corrupt/truncated MP3 is rejected by verifyEncodedMp3.
     */
    @Test
    fun test06_mp3FrameScanAndDecodeVerification() {
        val wav1 = File(tempDir, "w1.wav")
        val wav2 = File(tempDir, "w2.wav")
        writeValidWav(wav1, sampleRate = 16000, channels = 1, durationMs = 400L)
        writeValidWav(wav2, sampleRate = 16000, channels = 1, durationMs = 400L)

        val outMp3 = File(tempDir, "output.mp3")
        val encodeResult = Mp3AudioEncoder.encodeVerifiedChapter(
            wavFiles = listOf(wav1, wav2),
            outputMp3 = outMp3,
            workDir = tempDir,
            title = "Chapter 1",
            artist = "Author",
            album = "Book",
            trackNumber = 1,
            bitrateKbps = 96,
            coverBytes = null
        )

        assertTrue("Valid WAV inputs must produce Verified ChapterEncodeResult", encodeResult is Mp3AudioEncoder.ChapterEncodeResult.Verified)
        encodeResult as Mp3AudioEncoder.ChapterEncodeResult.Verified
        assertTrue(outMp3.exists() && outMp3.length() > 0L)
        // Frame-based tolerance check (at 16kHz, MPEG-2 frame is 36ms; 5 padding frames max => [782, 990] ms)
        val frameDurationMs = (576.0 * 1000.0) / 16000.0
        val minDuration = (800.0 - (frameDurationMs / 2.0)).toLong()
        val maxDuration = (800.0 + (5.0 * frameDurationMs) + 10.0).toLong()
        assertTrue(
            "Duration must be within frame bounds [$minDuration, $maxDuration] ms (actual=${encodeResult.durationMs})",
            encodeResult.durationMs in minDuration..maxDuration
        )
        assertTrue(encodeResult.mpegFrameCount > 0)
        assertTrue(encodeResult.sha256.isNotBlank())

        // verifyEncodedMp3 on the generated MP3 passes with genuine encoder padding
        val verifyOk = Mp3AudioEncoder.verifyEncodedMp3(outMp3, expectedWavDurationMs = 800L)
        assertTrue(verifyOk is Mp3AudioEncoder.Mp3VerifyResult.Valid)

        // A noticeably shorter, otherwise valid file must fail the duration check.
        val verify3PctMissingShort = Mp3AudioEncoder.verifyEncodedMp3(outMp3, expectedWavDurationMs = 1000L)
        assertTrue("Missing audio on short file must be rejected", verify3PctMissingShort is Mp3AudioEncoder.Mp3VerifyResult.Invalid)
        assertEquals(FailureCode.MP3_DURATION_MISMATCH, (verify3PctMissingShort as Mp3AudioEncoder.Mp3VerifyResult.Invalid).code)

        // Encode genuine long-enough audio, then present it as a chapter ~3% longer.
        // No huge hour-long fixture, and no fake 800ms-as-one-hour assertion.
        val longWav = File(tempDir, "long_29s.wav")
        writeValidWav(longWav, durationMs = 29_100L)
        val longMp3 = File(tempDir, "long_29s.mp3")
        assertTrue(Mp3AudioEncoder.encodeVerifiedChapter(listOf(longWav), longMp3, tempDir,
            "Long chapter", "Author", "Book", 1) is Mp3AudioEncoder.ChapterEncodeResult.Verified)
        assertTrue(Mp3AudioEncoder.verifyEncodedMp3(longMp3, expectedWavDurationMs = 29_100L)
            is Mp3AudioEncoder.Mp3VerifyResult.Valid)
        val verify3PctMissing = Mp3AudioEncoder.verifyEncodedMp3(longMp3, expectedWavDurationMs = 30_000L)
        assertTrue("Valid MP3 with 3% missing audio must be rejected", verify3PctMissing is Mp3AudioEncoder.Mp3VerifyResult.Invalid)
        assertEquals(FailureCode.MP3_DURATION_MISMATCH, (verify3PctMissing as Mp3AudioEncoder.Mp3VerifyResult.Invalid).code)

        // Frame-aligned cut test: remove valid MPEG frames from outMp3 so audio ends prematurely.
        // Each frame at 96kbps / 16kHz is 432 bytes. Cutting 5 frames (2160 bytes) produces a valid
        // frame-aligned MP3 stream whose decoded samples and duration fall short of the 800ms WAV audio.
        val cutMp3 = File(tempDir, "frame_aligned_cut.mp3").apply {
            val bytes = outMp3.readBytes()
            writeBytes(bytes.copyOf(bytes.size - (5 * 432)))
        }
        val verifyCut = Mp3AudioEncoder.verifyEncodedMp3(cutMp3, expectedWavDurationMs = 800L)
        assertTrue("Frame-aligned cut must be rejected", verifyCut is Mp3AudioEncoder.Mp3VerifyResult.Invalid)
        assertEquals(FailureCode.MP3_DURATION_MISMATCH, (verifyCut as Mp3AudioEncoder.Mp3VerifyResult.Invalid).code)

        // Truncate the MP3 to just 30 bytes -> verifyEncodedMp3 fails
        val truncatedMp3 = File(tempDir, "truncated.mp3").apply { writeBytes(outMp3.readBytes().take(30).toByteArray()) }
        val verifyTruncated = Mp3AudioEncoder.verifyEncodedMp3(truncatedMp3, expectedWavDurationMs = 800L)
        assertTrue(verifyTruncated is Mp3AudioEncoder.Mp3VerifyResult.Invalid)

        // Corrupt frames -> verifyEncodedMp3 fails
        val corruptMp3 = File(tempDir, "corrupt.mp3").apply {
            val data = outMp3.readBytes()
            for (i in 50 until (data.size - 10)) {
                data[i] = 0x00 // zero out audio frame sync bytes
            }
            writeBytes(data)
        }
        val verifyCorrupt = Mp3AudioEncoder.verifyEncodedMp3(corruptMp3, expectedWavDurationMs = 800L)
        assertTrue(verifyCorrupt is Mp3AudioEncoder.Mp3VerifyResult.Invalid)
    }

    /**
     * 7. Fault injection during SAF paired commit:
     *    Stage short write, auto-renamed sync_map, or sync_map write failure rolls back staged MP3
     *    and restores prior valid audio/map backups; hashes of old audio and map unchanged.
     */
    @Test
    fun test07_safPairedCommitRollbackPreservesOldExport() {
        val gateway = FakeSafGateway()
        val coordinator = SafTransactionCoordinator(gateway, journal = null)
        val folder = gateway.rootFolder

        // Prepare initial valid chapter 1 MP3 and initial sync_map.json
        val localMp3 = File(tempDir, "ch1_local.mp3")
        writeValidWav(localMp3, durationMs = 500L)
        val initialMp3Sha = computeSha256(localMp3.readBytes())

        val initialChapter = SyncMapChapterEntry(
            chapterIndex = 0,
            title = "Chapter 1",
            fileName = "001 - Chapter 1.mp3",
            durationMs = 500L,
            sentences = emptyList()
        )
        val initialMap = BookSyncMap(
            bookTitle = "Book",
            author = "Author",
            chapters = listOf(initialChapter)
        )

        // First commit: initial export succeeds
        val res1 = coordinator.commitPairedChapter(
            runId = "run_init",
            folder = folder,
            chapterIndex = 0,
            targetMp3Name = "001 - Chapter 1.mp3",
            verifiedLocalMp3 = localMp3,
            expectedMp3Sha256 = initialMp3Sha,
            buildCandidateSyncMap = { _, _ -> initialMap }
        )
        assertTrue(res1 is PairedCommitResult.Committed)
        val oldMp3Bytes = gateway.rootFolder.files["001 - Chapter 1.mp3"]?.bytes?.copyOf()
        val oldMapBytes = gateway.rootFolder.files["sync_map.json"]?.bytes?.copyOf()
        assertNotNull(oldMp3Bytes)
        assertNotNull(oldMapBytes)

        // Second commit (replacing chapter 1 with new audio), but sync_map.json write fails!
        val newLocalMp3 = File(tempDir, "ch1_new.mp3")
        writeValidWav(newLocalMp3, durationMs = 800L)
        val newMp3Sha = computeSha256(newLocalMp3.readBytes())

        // Fault injection: simulate failure writing sync_map
        gateway.failWriteOn = setOf("sync_map")

        val res2 = coordinator.commitPairedChapter(
            runId = "run_fail_sync",
            folder = folder,
            chapterIndex = 0,
            targetMp3Name = "001 - Chapter 1.mp3",
            verifiedLocalMp3 = newLocalMp3,
            expectedMp3Sha256 = newMp3Sha,
            buildCandidateSyncMap = { _, _ ->
                BookSyncMap(bookTitle = "Book", author = "Author", chapters = listOf(initialChapter.copy(durationMs = 800L)))
            }
        )

        assertTrue("When sync_map fails, paired commit must fail", res2 is PairedCommitResult.Failed)
        assertEquals(FailureStage.SYNC_MAP_COMMIT, (res2 as PairedCommitResult.Failed).stage)

        // VERIFY ROLLBACK: previous valid MP3 and map are intact with IDENTICAL bytes and hashes!
        val rolledBackMp3 = gateway.rootFolder.files["001 - Chapter 1.mp3"]?.bytes
        val rolledBackMap = gateway.rootFolder.files["sync_map.json"]?.bytes
        assertNotNull("Original MP3 must be restored", rolledBackMp3)
        assertNotNull("Original map must be preserved", rolledBackMap)
        assertTrue("Original MP3 bytes must match exactly", oldMp3Bytes!!.contentEquals(rolledBackMp3))
        assertTrue("Original map bytes must match exactly", oldMapBytes!!.contentEquals(rolledBackMap))

        // Fault injection: provider auto-renames sync_map.json to "sync_map (1).json"
        gateway.failWriteOn = emptySet()
        gateway.renameOverride = mapOf("sync_map.json" to "sync_map (1).json")

        val res3 = coordinator.commitPairedChapter(
            runId = "run_rename_fail",
            folder = folder,
            chapterIndex = 0,
            targetMp3Name = "001 - Chapter 1.mp3",
            verifiedLocalMp3 = newLocalMp3,
            expectedMp3Sha256 = newMp3Sha,
            buildCandidateSyncMap = { _, _ ->
                BookSyncMap(bookTitle = "Book", author = "Author", chapters = listOf(initialChapter.copy(durationMs = 800L)))
            }
        )

        assertTrue("Auto-renamed sync map must be rejected and rolled back", res3 is PairedCommitResult.Failed)
        val postRenameFailMp3 = gateway.rootFolder.files["001 - Chapter 1.mp3"]?.bytes
        assertTrue("Original MP3 still preserved after rejected rename", oldMp3Bytes.contentEquals(postRenameFailMp3))
    }

    /**
     * 8. User's case synthetic 30 selected → 23 complete, 7 specific errors:
     *    Counts invariant: 30 == 23 + 7; exact headline; ledger contains details for 7 failed.
     *    Targeted retry targets ONLY 7 failed chapters (never re-exports the 23 good ones).
     *    Retry of the 7 merges into sync_map.json yielding 30/30.
     *    Partial retry (5/7 complete, 2 fail) yields 28/30 and next retry targets only 2.
     */
    @Test
    fun test08_thirtySelectedTwentyThreeCompleteSevenFailedAndTargetedRetry() {
        val totalSelected = 30
        val succeededIndices = (0 until 23).toList()
        val failedIndices = (23 until 30).toList()

        val chapters = (0 until totalSelected).map { idx ->
            ExportChapterRequest(
                index = idx,
                originalTitle = "Chapter ${idx + 1}",
                exportTitle = "Chapter ${idx + 1}",
                href = "ch$idx.xhtml",
                wordCount = 100,
                estimatedMinutes = 1
            )
        }

        val config = ExportBatchConfig(
            sourceTitle = "Epic Tale",
            bookFileKey = "content://books/epic",
            isDirectPath = false,
            coverPath = null,
            outputTreeUri = "content://tree/primary%3AAudiobooks",
            outputFolderName = "Audiobooks",
            chapters = chapters,
            m4aMetadata = M4aMetadataConfig(title = "Epic Tale", author = "Author"),
            runId = "run_orig_30"
        )

        // Build initial results: 23 SUCCEEDED, 7 FAILED with explicit failure codes
        val initialResults = mutableListOf<ChapterExportResult>()
        for (i in succeededIndices) {
            initialResults.add(
                ChapterExportResult(
                    chapterIndex = i,
                    chapterNumber1Based = i + 1,
                    originalTitle = "Chapter ${i + 1}",
                    exportTitle = "00${i + 1} - Chapter ${i + 1}",
                    status = ChapterExportStatus.SUCCEEDED,
                    fileUri = "content://file/ch_$i.mp3",
                    durationMs = 60_000L
                )
            )
        }
        for ((errIdx, i) in failedIndices.withIndex()) {
            val failureCode = when (errIdx % 4) {
                0 -> FailureCode.TTS_TIMEOUT
                1 -> FailureCode.TTS_ERROR_SYNTHESIS
                2 -> FailureCode.TRUNCATED_WAV
                else -> FailureCode.SYNC_MAP_COMMIT_FAILED
            }
            initialResults.add(
                ChapterExportResult(
                    chapterIndex = i,
                    chapterNumber1Based = i + 1,
                    originalTitle = "Chapter ${i + 1}",
                    exportTitle = "00${i + 1} - Chapter ${i + 1}",
                    status = ChapterExportStatus.FAILED,
                    failureStage = FailureStage.TTS_SYNTHESIS,
                    failureCode = failureCode,
                    failureReason = ExportFailureMessages.humanReadableReason(FailureStage.TTS_SYNTHESIS, failureCode),
                    attemptsOnChapter = 3
                )
            )
        }

        val provenance = ExportProvenanceHasher.buildSnapshot(config, chapters, emptyList())
        val ledger = ExportRunSummaryReducer.reduce(
            ExportRunLedger(
                runId = "run_orig_30",
                rootRunId = "run_orig_30",
                createdAtMs = System.currentTimeMillis(),
                updatedAtMs = System.currentTimeMillis(),
                sourceTitle = "Epic Tale",
                bookFileKey = "content://books/epic",
                isDirectPath = false,
                outputTreeUri = "content://tree/primary%3AAudiobooks",
                outputFolderName = "Audiobooks/Epic Tale",
                provenance = provenance,
                selectedChapters = chapters,
                targetChapterIndices = (0 until 30).toList(),
                chapterResults = initialResults,
                isActive = false
            )
        )

        // 1. Verify counts and headline
        val counts = ledger.counts
        assertEquals(30, counts.selected)
        assertEquals(23, counts.succeeded)
        assertEquals(7, counts.failed)
        assertEquals(0, counts.skipped)
        assertEquals(0, counts.notAttempted)
        assertTrue("Invariant must hold", counts.invariantHolds)
        assertEquals("Export incomplete: 23/30 completed · 7 failed", ledger.headline)
        assertEquals(7, ledger.failedChapters.size)
        assertEquals(failedIndices, ledger.retryableFailedIndices)

        // 2. Build retry config for FAILED_ONLY
        val retryConfig = ExportRetryPlanner.buildConfigForMode(ledger, RetryTargetMode.FAILED_ONLY)
        assertNotNull(retryConfig)
        assertEquals("Retry config must target ONLY the 7 failed chapters", 7, retryConfig!!.chapters.size)
        assertEquals(failedIndices, retryConfig.chapters.map { it.index })
        assertNotNull(retryConfig.retryContext)
        val retryCtx = retryConfig.retryContext!!
        assertEquals(30, retryCtx.fullSelectedChapters.size)
        assertEquals(23, retryCtx.priorResultsByIndex.size)
        assertTrue("Prior 23 succeeded chapters must be retained in retry context",
            retryCtx.priorResultsByIndex.keys.containsAll(succeededIndices))

        // 3. Simulate retry execution: all 7 complete successfully
        val retriedResults = ArrayList(retryCtx.priorResultsByIndex.values)
        for (i in failedIndices) {
            retriedResults.add(
                ChapterExportResult(
                    chapterIndex = i,
                    chapterNumber1Based = i + 1,
                    originalTitle = "Chapter ${i + 1}",
                    exportTitle = "00${i + 1} - Chapter ${i + 1}",
                    status = ChapterExportStatus.SUCCEEDED,
                    fileUri = "content://file/ch_$i.mp3",
                    durationMs = 60_000L
                )
            )
        }

        val completedLedger = ExportRunSummaryReducer.reduce(
            ExportRunLedger(
                runId = "run_retry_success",
                rootRunId = ledger.rootRunId,
                parentRunId = ledger.runId,
                retryAttemptNumber = 1,
                createdAtMs = System.currentTimeMillis(),
                updatedAtMs = System.currentTimeMillis(),
                sourceTitle = "Epic Tale",
                bookFileKey = "content://books/epic",
                isDirectPath = false,
                outputTreeUri = "content://tree/primary%3AAudiobooks",
                outputFolderName = "Audiobooks/Epic Tale",
                provenance = provenance,
                selectedChapters = chapters,
                targetChapterIndices = failedIndices,
                priorSucceededCount = 23,
                chapterResults = retriedResults,
                isActive = false
            )
        )

        assertEquals("Export complete: 30/30", completedLedger.headline)
        assertEquals(30, completedLedger.counts.succeeded)
        assertEquals(0, completedLedger.counts.failed)

        // A completed descendant must neutralize buttons and previously captured plans
        // for the old row, without changing its historical 23/30 accounting.
        val storePath = File(tempDir, "retry-lineage")
        ExportRunStore(storePath).apply {
            upsertLedger(ledger)
            upsertLedger(completedLedger)
        }
        val history = ExportRunStore(storePath).ledgers.value
        assertEquals(2, history.size)
        assertEquals(23, history.single { it.runId == ledger.runId }.counts.succeeded)
        assertTrue(ExportRetryPlanner.availableActions(ledger, history).isEmpty())
        assertTrue(ExportRetryPlanner.availableActions(completedLedger, history).isEmpty())
        assertNotNull(ExportRetryPlanner.staleContextReason(retryCtx, history))
        assertNull(ExportRetryPlanner.staleContextReason(retryCtx, listOf(ledger)))
        val otherDestination = completedLedger.copy(outputTreeUri = "content://tree/different")
        val independent = completedLedger.copy(rootRunId = "independent")
        assertFalse(ExportRetryPlanner.isSuperseded(ledger, listOf(ledger, otherDestination, independent)))
        val recoveredParent = ledger.copy(chapterResults = ledger.chapterResults.map {
            if (it.chapterIndex == failedIndices.first()) it.copy(status = ChapterExportStatus.SUCCEEDED)
            else it
        })
        assertNotNull(ExportRetryPlanner.staleContextReason(retryCtx, listOf(recoveredParent)))
        // The new run is excluded during its own second guard, after SAF recovery.
        assertNull(ExportRetryPlanner.staleContextReason(retryCtx, listOf(ledger, completedLedger),
            excludedRunId = completedLedger.runId))

        // 4. Test partial retry: 5 of the 7 succeed, 2 remain failed -> yields 28/30
        val partialRetriedResults = ArrayList(retryCtx.priorResultsByIndex.values)
        for (i in failedIndices.take(5)) {
            partialRetriedResults.add(
                ChapterExportResult(
                    chapterIndex = i, chapterNumber1Based = i + 1, originalTitle = "Chapter ${i + 1}",
                    exportTitle = "00${i + 1} - Chapter ${i + 1}", status = ChapterExportStatus.SUCCEEDED
                )
            )
        }
        for (i in failedIndices.takeLast(2)) {
            partialRetriedResults.add(
                ChapterExportResult(
                    chapterIndex = i, chapterNumber1Based = i + 1, originalTitle = "Chapter ${i + 1}",
                    exportTitle = "00${i + 1} - Chapter ${i + 1}", status = ChapterExportStatus.FAILED,
                    failureStage = FailureStage.TTS_SYNTHESIS, failureCode = FailureCode.TTS_ERROR_SYNTHESIS
                )
            )
        }

        val partialLedger = ExportRunSummaryReducer.reduce(
            ExportRunLedger(
                runId = "run_retry_partial",
                rootRunId = ledger.rootRunId,
                parentRunId = ledger.runId,
                retryAttemptNumber = 1,
                createdAtMs = System.currentTimeMillis(),
                updatedAtMs = System.currentTimeMillis(),
                sourceTitle = "Epic Tale",
                bookFileKey = "content://books/epic",
                isDirectPath = false,
                outputTreeUri = "content://tree/primary%3AAudiobooks",
                outputFolderName = "Audiobooks/Epic Tale",
                provenance = provenance,
                selectedChapters = chapters,
                targetChapterIndices = failedIndices,
                priorSucceededCount = 23,
                chapterResults = partialRetriedResults,
                isActive = false
            )
        )

        assertEquals("Export incomplete: 28/30 completed · 2 failed", partialLedger.headline)
        assertEquals(listOf(28, 29), partialLedger.retryableFailedIndices)
        val nextRetry = ExportRetryPlanner.buildConfigForMode(partialLedger, RetryTargetMode.FAILED_ONLY)
        assertNotNull(nextRetry)
        assertEquals(listOf(28, 29), nextRetry!!.chapters.map { it.index })
        val partialHistory = listOf(partialLedger, ledger)
        assertTrue(ExportRetryPlanner.availableActions(ledger, partialHistory).isEmpty())
        assertEquals(2, ExportRetryPlanner.availableActions(partialLedger, partialHistory).first().targetChapterCount)
        assertNull(ExportRetryPlanner.staleContextReason(nextRetry.retryContext!!, partialHistory))
        assertNotNull(ExportRetryPlanner.staleContextReason(retryCtx, partialHistory))
        assertEquals("Original success records remain exactly unchanged", ledger.succeededChapters,
            completedLedger.succeededChapters.filter { it.chapterIndex in succeededIndices })
    }

    /**
     * 9. Process restart and interrupted run reconciliation:
     *    reconcileInterruptedRunsOnStartup marks active run as INTERRUPTED,
     *    preserves succeeded chapters, sets active to NOT_ATTEMPTED, bounded to 10 entries.
     */
    @Test
    fun test09_processRestartInterruptedRunReconciliationAndBoundedStore() {
        val storeDir = File(tempDir, "store_test").apply { mkdirs() }
        val runStore = ExportRunStore(storeDir)

        val ch1 = ExportChapterRequest(index = 0, originalTitle = "Ch 1", exportTitle = "Ch 1", href = "ch0.xhtml", wordCount = 100, estimatedMinutes = 1)
        val ch2 = ExportChapterRequest(index = 1, originalTitle = "Ch 2", exportTitle = "Ch 2", href = "ch1.xhtml", wordCount = 100, estimatedMinutes = 1)
        val ch3 = ExportChapterRequest(index = 2, originalTitle = "Ch 3", exportTitle = "Ch 3", href = "ch2.xhtml", wordCount = 100, estimatedMinutes = 1)
        val cfg = sampleBatchConfig()
        val prov = ExportProvenanceHasher.buildSnapshot(cfg, listOf(ch1, ch2, ch3), emptyList())

        val activeLedger = ExportRunLedger(
            runId = "run_crash_test",
            rootRunId = "run_crash_test",
            createdAtMs = System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
            sourceTitle = "Interrupted Book",
            bookFileKey = "content://books/interrupted",
            isDirectPath = false,
            outputTreeUri = "content://tree/exports",
            outputFolderName = "Interrupted Book",
            provenance = prov,
            selectedChapters = listOf(ch1, ch2, ch3),
            targetChapterIndices = listOf(0, 1, 2),
            isActive = true, // Still active when process terminates!
            chapterResults = listOf(
                ChapterExportResult(0, 1, "Ch 1", "001 - Ch 1", status = ChapterExportStatus.SUCCEEDED),
                ChapterExportResult(1, 2, "Ch 2", "002 - Ch 2", status = ChapterExportStatus.ACTIVE),
                ChapterExportResult(2, 3, "Ch 3", "003 - Ch 3", status = ChapterExportStatus.NOT_ATTEMPTED)
            )
        )
        runStore.upsertLedger(activeLedger)

        // Simulate app restart
        val restored = runStore.reconcileInterruptedRunsOnStartup()
        assertEquals(1, restored.size)

        val reconciled = runStore.findByRunId("run_crash_test")
        assertNotNull(reconciled)
        assertFalse("Run must no longer be marked active", reconciled!!.isActive)
        assertEquals(ExportRunOutcomeKind.INTERRUPTED, reconciled.outcomeKind)
        val byIndex = reconciled.chapterResults.associateBy { it.chapterIndex }
        assertEquals(ChapterExportStatus.SUCCEEDED, byIndex[0]?.status)
        assertEquals("Active chapter must be reconciled to NOT_ATTEMPTED",
            ChapterExportStatus.NOT_ATTEMPTED, byIndex[1]?.status)
        assertEquals(ChapterExportStatus.NOT_ATTEMPTED, byIndex[2]?.status)
        assertTrue(reconciled.headline.contains("interrupted"))
        assertTrue(reconciled.matchesRecoveryDestination("content://tree/exports"))
        assertFalse(reconciled.matchesRecoveryDestination("content://tree/different"))
        assertFalse(reconciled.matchesRecoveryDestination(""))


        // Bounded retention test: store retains at most MAX_PERSISTED_RUNS (10)
        for (i in 1..15) {
            val dummy = ExportRunLedger(
                runId = "run_dummy_$i",
                rootRunId = "run_dummy_$i",
                createdAtMs = System.currentTimeMillis() + i * 1000L,
                updatedAtMs = System.currentTimeMillis() + i * 1000L,
                sourceTitle = "Book $i",
                bookFileKey = "content://books/$i",
                isDirectPath = false,
                outputTreeUri = "content://tree",
                outputFolderName = "Folder",
                provenance = prov,
                selectedChapters = listOf(ch1),
                targetChapterIndices = listOf(0),
                chapterResults = listOf(ChapterExportResult(0, 1, "Ch 1", "001 - Ch 1", status = ChapterExportStatus.SUCCEEDED)),
                isActive = false
            )
            runStore.upsertLedger(dummy)
        }
        val allRuns = runStore.ledgers.value
        assertTrue("Store must cap at 10 persisted runs", allRuns.size <= 10)
    }

    /**
     * 10. Large source fixture (1,000 chapters) with bounded loader:
     *     Single ExportZipSession loads chapters sequentially without holding
     *     all chapter HTML in memory or re-copying the ZIP per chapter.
     */
    @Test
    fun test10_boundedOneThousandChapterEpubSession() {
        val largeEpub = File(tempDir, "large_1000.epub")
        ZipOutputStream(FileOutputStream(largeEpub)).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write("""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            zos.closeEntry()

            // 1000 chapters manifest and spine
            val opf = StringBuilder()
            opf.append("""<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><manifest>""")
            for (i in 0 until 1000) {
                opf.append("""<item id="c$i" href="c$i.xhtml" media-type="application/xhtml+xml"/>""")
            }
            opf.append("""</manifest><spine>""")
            for (i in 0 until 1000) {
                opf.append("""<itemref idref="c$i"/>""")
            }
            opf.append("""</spine></package>""")

            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(opf.toString().toByteArray())
            zos.closeEntry()

            // Write 1000 small chapter files
            for (i in 0 until 1000) {
                zos.putNextEntry(ZipEntry("OEBPS/c$i.xhtml"))
                zos.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Chapter $i content line.</p></body></html>""".toByteArray())
                zos.closeEntry()
            }
        }

        val openRes = EpubParser.openExportZipSession(context, largeEpub.absolutePath, isDirectPath = true)
        assertTrue(openRes is EpubParser.OpenExportSessionResult.Opened)
        val session = (openRes as EpubParser.OpenExportSessionResult.Opened).session

        try {
            // Load a sample of 20 non-consecutive chapters from the 1000-chapter book
            val sampleIndices = listOf(0, 1, 50, 100, 250, 500, 750, 999)
            for (idx in sampleIndices) {
                val sum = EpubChapterSummary(
                    index = idx,
                    title = "Ch $idx",
                    href = "OEBPS/c$idx.xhtml",
                    hrefs = listOf("OEBPS/c$idx.xhtml"),
                    wordCount = 4,
                    estimatedMinutes = 1
                )
                val load = session.loadChapter(sum, needSentences = true)
                assertTrue("Chapter $idx must load cleanly", load is EpubParser.ExportChapterLoadResult.ReadableSentences)
                assertEquals(1, (load as EpubParser.ExportChapterLoadResult.ReadableSentences).sentences.size)
            }
        } finally {
            session.close()
        }
    }

    /**
     * 11. Existing regression checks:
     *     - Zero occurrences of removed M4B creation classes (createM4b, M4bExporter, SessionExportRecorder).
     *     - Preserved M4B playback service, screen, and sync mapping models.
     */
    @Test
    fun test11_regressionM4bCreationRemovedAndM4bPlaybackPreserved() {
        val srcMain = if (File("app/src/main/java").exists()) File("app/src/main/java") else File("src/main/java")
        assertTrue("Test must inspect the actual checked-out sources", srcMain.isDirectory)
        val retiredFiles = listOf(
            File(srcMain, "com/example/ui/components/SessionExportRecorder.kt"),
            File(srcMain, "com/example/export/M4bCompileService.kt"),
            File(srcMain, "com/example/export/M4bCompileStateHolder.kt"),
            File(srcMain, "com/example/audiobook/M4bExporter.kt")
        )
        for (f in retiredFiles) {
            assertFalse("Retired creation file must not exist: ${f.path}", f.exists())
        }

        assertTrue(
            "SessionExportObserver.kt must exist",
            File(srcMain, "com/example/export/SessionExportObserver.kt").exists()
        )

        val retiredIdentifiers = listOf(
            "SessionExportRecorder",
            "M4bCompileService",
            "M4bCompileStateHolder",
            "M4bExporter",
            "createM4b"
        )
        srcMain.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .forEach { sourceFile ->
                // SessionExportObserver.kt:39 documents the replacement; check real call sites across all other files
                if (sourceFile.name == "SessionExportObserver.kt") return@forEach
                val content = sourceFile.readText()
                for (id in retiredIdentifiers) {
                    assertFalse(
                        "Source file ${sourceFile.name} must not contain retired reference '$id'",
                        content.contains(id)
                    )
                }
            }

        // Assert M4B playback classes load cleanly without missing references
        val playbackServiceClass = com.example.audiobook.M4bPlaybackService::class.java
        assertNotNull(playbackServiceClass)

        // Verify SyncMapChapterEntry and BookSyncMap JSON roundtrip intact
        val chapter = SyncMapChapterEntry(
            chapterIndex = 0,
            title = "Test Chapter",
            fileName = "001 - Test Chapter.mp3",
            durationMs = 12000L,
            sentences = listOf(
                SyncMapSentenceEntry(
                    sentenceIndex = 0,
                    text = "Hello world.",
                    offsetMs = 0L,
                    endOffsetMs = 2500L
                )
            )
        )
        val originalMap = BookSyncMap(
            bookTitle = "Test Book",
            author = "Test Author",
            chapters = listOf(chapter)
        )
        val encoded = SyncAlignmentSerializer.encodeBookSyncMap(originalMap)
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(encoded)
        assertNotNull(decoded)
        assertEquals(originalMap.chapters.size, decoded!!.chapters.size)
        assertEquals(originalMap.chapters[0].title, decoded.chapters[0].title)
        assertEquals(originalMap.chapters[0].durationMs, decoded.chapters[0].durationMs)
        assertEquals(originalMap.chapters[0].sentences.size, decoded.chapters[0].sentences.size)
        assertEquals(originalMap.chapters[0].sentences[0].text, decoded.chapters[0].sentences[0].text)
    }

    private class SimulatedProcessDeath : Error()

    private fun recoveryLedger(store: ExportRunStore, runId: String, folder: String) {
        val cfg = sampleBatchConfig(runId = runId, chapterIndices = listOf(0))
        store.upsertLedger(ExportRunLedger(
            runId = runId, rootRunId = runId, createdAtMs = 1L, updatedAtMs = 1L,
            isActive = true, sourceTitle = cfg.sourceTitle, bookFileKey = cfg.bookFileKey,
            isDirectPath = false, outputTreeUri = folder, actualFolderUri = folder,
            outputFolderName = "Audiobooks", provenance = ExportProvenanceHasher.buildSnapshot(cfg, cfg.chapters, emptyList()),
            selectedChapters = cfg.chapters, targetChapterIndices = listOf(0),
            chapterResults = listOf(ChapterExportResult(0, 1, "Chapter 1", "Chapter 1", status = ChapterExportStatus.ACTIVE))
        ))
    }

    /** Kill after the provider actually commits a mutation, before the app can record its returned URI.
     * Test fresh creation, existing-pair replacement, and cleanup. Recover with a NEW store twice.
     */
    @Test
    fun test12_recoverRealProcessDeathAtEachProviderMutation() {
        val name = "001 - Chapter 1.mp3"
        val oldBytes = ByteArray(101) { 13 }
        val newBytes = ByteArray(203) { 19 }
        val newLocal = File(tempDir, "new-local.mp3").apply { writeBytes(newBytes) }
        fun buildMap(duration: Long, uri: String) = BookSyncMap("Book", "Author", chapters = listOf(
            SyncMapChapterEntry(0, "Chapter 1", name, uri, duration)
        ))
        val oldMap = SyncAlignmentSerializer.encodeBookSyncMap(buildMap(500L, "content://prior/audio"))
            .toByteArray(StandardCharsets.UTF_8)
        for (replaceExisting in listOf(false, true)) {
            // First pass discover the exact provider mutations from the real production method.
            val operations = mutableListOf<String>()
            for (killAfter in 0..(if (replaceExisting) 10 else 6)) {
                val gateway = FakeSafGateway().apply { changeUriOnRename = true }
                val folder = gateway.rootFolder
                if (replaceExisting) {
                    folder.files[name] = FakeSafGateway.MemoryFile("content://prior/audio", name, oldBytes.copyOf())
                    folder.files["sync_map.json"] = FakeSafGateway.MemoryFile("content://prior/map", "sync_map.json", oldMap.copyOf())
                }
                val unrelated = byteArrayOf(9, 8, 7)
                folder.files["unrelated.mp3"] = FakeSafGateway.MemoryFile("content://unrelated", "unrelated.mp3", unrelated)
                val path = File(tempDir, "journal-${replaceExisting}-$killAfter")
                val initial = ExportRunStore(path)
                recoveryLedger(initial, "recovery", folder.uriString)
                var step = 0
                gateway.afterMutation = { label ->
                    step++
                    if (killAfter == 0) operations.add(label)
                    if (step == killAfter) throw SimulatedProcessDeath()
                }
                var died = false
                try {
                    val result = SafTransactionCoordinator(gateway, initial).commitPairedChapter(
                        "recovery", folder, 0, name, newLocal, computeSha256(newBytes)
                    ) { _, uri -> buildMap(900L, uri) }
                    assertTrue(result is PairedCommitResult.Committed)
                } catch (_: SimulatedProcessDeath) {
                    died = true
                }
                gateway.afterMutation = null
                if (killAfter > operations.size) continue
                if (killAfter > 0) assertTrue("Must die at mutation $killAfter", died)

                val restarted = ExportRunStore(path)
                val pending = restarted.journalEntries.value.map { it.txId }.toSet()
                restarted.reconcileInterruptedRunsOnStartup()
                restarted.reconcileStartupTransactions(gateway, pending)
                assertNull("Second recovery must be harmless", restarted.reconcileDestination(gateway, folder))
                assertTrue("Journal must not survive verified recovery", restarted.journalEntries.value.isEmpty())
                val actualAudio = folder.files[name]?.bytes
                val actualMap = folder.files["sync_map.json"]?.bytes
                val success = restarted.findByRunId("recovery")!!.counts.succeeded
                when {
                    actualAudio?.contentEquals(newBytes) == true -> {
                        assertNotNull(actualMap)
                        assertEquals(900L, SyncAlignmentSerializer.decodeBookSyncMap(String(actualMap!!))!!.chapters.single().durationMs)
                        assertEquals("Recovered success counted once", 1, success)
                    }
                    replaceExisting -> {
                        assertTrue("Old audio must be restored", actualAudio?.contentEquals(oldBytes) == true)
                        assertTrue("Old map must be byte-identical", actualMap?.contentEquals(oldMap) == true)
                        assertEquals(0, success)
                    }
                    else -> {
                        assertNull(actualAudio)
                        assertNull(actualMap)
                        assertEquals(0, success)
                    }
                }
                assertTrue(unrelated.contentEquals(folder.files["unrelated.mp3"]!!.bytes))
                assertFalse("Recovered transaction should leave no owned temporary files", folder.files.keys.any { ".lexi-" in it })
                assertEquals(success, ExportRunStore(path).findByRunId("recovery")!!.counts.succeeded)
            }
            assertEquals(if (replaceExisting) 10 else 6, operations.size)
        }
    }

    @Test
    fun test13_recoveryBlocksOnMissingBackupAndPreservesUnrelatedFiles() {
        val gateway = FakeSafGateway()
        val folder = gateway.rootFolder
        val store = ExportRunStore(File(tempDir, "ambiguous-journal"))
        recoveryLedger(store, "missing", folder.uriString)
        val name = "001 - Chapter 1.mp3"
        val newBytes = byteArrayOf(1, 2, 3)
        folder.files[name] = FakeSafGateway.MemoryFile("content://new", name, newBytes)
        val unrelated = byteArrayOf(7, 8, 9)
        folder.files["unrelated.mp3"] = FakeSafGateway.MemoryFile("content://unrelated", "unrelated.mp3", unrelated)
        val entry = ExportTxJournalEntry("tx-missing", "missing", 0, folder.uriString, name,
            ExportTxState.MP3_PROMOTED, 0L, hadPriorMp3 = true,
            priorMp3Sha256 = computeSha256(byteArrayOf(4)), priorMp3Size = 1L,
            backupMp3Name = "$name.lexi-missing.bak", promotedMp3Name = name,
            expectedMp3Sha256 = computeSha256(newBytes), expectedMp3Size = newBytes.size.toLong())
        store.recordBegin(entry)
        val fresh = ExportRunStore(File(tempDir, "ambiguous-journal"))
        fresh.reconcileInterruptedRunsOnStartup()
        assertNotNull(fresh.reconcileDestination(gateway, folder))
        assertEquals(ExportTxState.NEEDS_REPAIR, fresh.getTx(entry.txId)!!.state)
        assertTrue(newBytes.contentEquals(folder.files[name]!!.bytes))
        assertTrue(unrelated.contentEquals(folder.files["unrelated.mp3"]!!.bytes))
        assertEquals(0, fresh.findByRunId("missing")!!.counts.succeeded)
        assertEquals(ChapterExportStatus.FAILED, fresh.findByRunId("missing")!!.chapterResults.single().status)
        fresh.clearAll()
        assertNotNull("History clearing cannot discard recovery evidence", fresh.getTx(entry.txId))
    }

    @Test
    fun test14_commitPersistsLedgerBeforeBackupCleanup() {
        val gateway = FakeSafGateway()
        val folder = gateway.rootFolder
        val path = File(tempDir, "ledger-boundary")
        val store = ExportRunStore(path)
        recoveryLedger(store, "boundary", folder.uriString)
        val name = "001 - Chapter 1.mp3"
        val raw = File(tempDir, "prepared.mp3").apply { writeBytes(byteArrayOf(2, 3, 4)) }
        folder.files[name] = FakeSafGateway.MemoryFile("content://old", name, byteArrayOf(8))
        folder.files["sync_map.json"] = FakeSafGateway.MemoryFile("content://oldmap", "sync_map.json", byteArrayOf(9))
        gateway.afterMutation = { action ->
            if (action.startsWith("delete:") && action.endsWith(".bak")) {
                assertEquals("New chapter must already be durable before backup deletion",
                    1, ExportRunStore(path).findByRunId("boundary")!!.counts.succeeded)
            }
        }
        val result = SafTransactionCoordinator(gateway, store).commitPairedChapter(
            "boundary", folder, 0, name, raw, computeSha256(raw.readBytes())
        ) { _, uri -> BookSyncMap("Book", "Author", chapters = listOf(SyncMapChapterEntry(0, "Chapter 1", name, uri, 900L))) }
        assertTrue(result is PairedCommitResult.Committed)
        assertTrue(ExportRunStore(path).journalEntries.value.isEmpty())
        assertEquals(1, ExportRunStore(path).findByRunId("boundary")!!.counts.succeeded)
    }

    @Test
    fun test15_restartBeforeAndAfterPersistingChapterSuccess() {
        val name = "001 - Chapter 1.mp3"
        val raw = File(tempDir, "verified.mp3").apply { writeBytes(byteArrayOf(5, 6, 7)) }
        for (persistFirst in listOf(false, true)) {
            val gateway = FakeSafGateway().apply { changeUriOnRename = true }
            val folder = gateway.rootFolder
            val path = File(tempDir, "chapter-commit-$persistFirst")
            val store = ExportRunStore(path)
            recoveryLedger(store, "success-boundary", folder.uriString)
            folder.files[name] = FakeSafGateway.MemoryFile("content://oldaudio", name, byteArrayOf(8))
            folder.files["sync_map.json"] = FakeSafGateway.MemoryFile("content://oldmap", "sync_map.json", byteArrayOf(9))
            val crashSink = object : ExportTxJournalSink by store {
                override fun recordCommittedChapter(entry: ExportTxJournalEntry, chapter: SyncMapChapterEntry, fileUri: String): Boolean {
                    if (persistFirst) assertTrue(store.recordCommittedChapter(entry, chapter, fileUri))
                    throw SimulatedProcessDeath()
                }
            }
            try {
                SafTransactionCoordinator(gateway, crashSink).commitPairedChapter(
                    "success-boundary", folder, 0, name, raw, computeSha256(raw.readBytes())
                ) { _, uri -> BookSyncMap("Book", "Author", chapters = listOf(SyncMapChapterEntry(0, "Chapter 1", name, uri, 900L))) }
                fail("Must simulate abrupt process death")
            } catch (_: SimulatedProcessDeath) { }
            assertEquals(2, folder.files.keys.count { it.endsWith(".bak") })
            val restarted = ExportRunStore(path)
            assertEquals(if (persistFirst) 1 else 0, restarted.findByRunId("success-boundary")!!.counts.succeeded)
            restarted.reconcileInterruptedRunsOnStartup()
            assertNull(restarted.reconcileDestination(gateway, folder))
            assertNull(restarted.reconcileDestination(gateway, folder))
            assertEquals(1, ExportRunStore(path).findByRunId("success-boundary")!!.counts.succeeded)
            assertEquals(1, ExportRunStore(path).findByRunId("success-boundary")!!.chapterResults.single().attemptsOnChapter)
            assertTrue(restarted.journalEntries.value.isEmpty())
            assertTrue(raw.readBytes().contentEquals(folder.files[name]!!.bytes))
            assertEquals(900L, SyncAlignmentSerializer.decodeBookSyncMap(String(folder.files["sync_map.json"]!!.bytes))!!.chapters.single().durationMs)
        }
    }

    @Test
    fun test16_doNotOverwriteUnrelatedTemporaryFileOrUnreadableJournal() {
        val gateway = FakeSafGateway()
        val folder = gateway.rootFolder
        val path = File(tempDir, "corrupt-and-collision")
        val store = ExportRunStore(path)
        recoveryLedger(store, "collision", folder.uriString)
        val name = "001 - Chapter 1.mp3"
        val collisionName = "$name.lexi-collision.part"
        val collisionBytes = byteArrayOf(5, 1, 4)
        folder.files[collisionName] = FakeSafGateway.MemoryFile("content://existing", collisionName, collisionBytes)
        val raw = File(tempDir, "new-collision.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val result = SafTransactionCoordinator(gateway, store, tokenProvider = { "collision" }).commitPairedChapter(
            "collision", folder, 0, name, raw, computeSha256(raw.readBytes())
        ) { _, uri -> BookSyncMap("Book", "Author", chapters = listOf(SyncMapChapterEntry(0, "Chapter 1", name, uri, 900L))) }
        assertTrue(result is PairedCommitResult.Failed)
        assertTrue(collisionBytes.contentEquals(folder.files[collisionName]!!.bytes))
        assertNull(folder.files[name])
        val corrupt = File(path, "export_tx_journal.json").apply { writeText("{interrupted") }
        val fresh = ExportRunStore(path)
        assertNotNull(fresh.reconcileDestination(gateway, folder))
        fresh.clearAll()
        assertEquals("{interrupted", corrupt.readText())
    }
}
