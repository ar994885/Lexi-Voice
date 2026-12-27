package com.example.export

import de.sciss.jump3r.mp3.Jump3rBridge
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs

object Mp3AudioEncoder {

    data class WavHeader(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataOffset: Int,
        val dataSize: Int
    )

    data class ValidatedWavHeader(
        val audioFormat: Int,
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val blockAlign: Int,
        val byteRate: Int,
        val dataOffset: Long,
        val dataSize: Long,
        val frameCount: Long
    ) {
        val durationMs: Long
            get() = if (sampleRate <= 0) 0L else (frameCount * 1000L) / sampleRate.toLong()
    }

    sealed class WavValidationResult {
        data class Valid(val header: ValidatedWavHeader) : WavValidationResult()
        data class Invalid(
            val code: FailureCode,
            val reason: String
        ) : WavValidationResult()
    }

    sealed class ChapterEncodeResult {
        data class Verified(
            val mp3File: File,
            val sha256: String,
            val durationMs: Long,
            val mpegFrameCount: Int,
            val decodedSamples: Long,
            val sampleRate: Int,
            val inputPcmFramesConsumed: Long
        ) : ChapterEncodeResult()

        data class Failed(
            val stage: FailureStage,
            val code: FailureCode,
            val reason: String
        ) : ChapterEncodeResult()
    }

    sealed class Mp3VerifyResult {
        data class Valid(
            val sha256: String,
            val frameCount: Int,
            val frameDerivedDurationMs: Long,
            val decodedSamples: Long,
            val sampleRate: Int
        ) : Mp3VerifyResult()

        data class Invalid(
            val code: FailureCode,
            val reason: String
        ) : Mp3VerifyResult()
    }

    private val MPEG1_BITRATES_KBPS = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val MPEG2_BITRATES_KBPS = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val MPEG1_SAMPLE_RATES = intArrayOf(44100, 48000, 32000, 0)
    private val MPEG2_SAMPLE_RATES = intArrayOf(22050, 24000, 16000, 0)
    private val MPEG25_SAMPLE_RATES = intArrayOf(11025, 12000, 8000, 0)

    /**
     * Strictly validates a synthesized WAV file on disk using bounded Long bounds.
     * Never clamps over-declared data sizes or skips truncated headers/frames.
     */
    fun validateWavFile(wavFile: File): WavValidationResult {
        if (!wavFile.exists() || !wavFile.isFile) {
            return WavValidationResult.Invalid(
                FailureCode.TRUNCATED_WAV,
                "WAV file does not exist: ${wavFile.name}"
            )
        }
        val fileLen = wavFile.length()
        if (fileLen < 44L) {
            return WavValidationResult.Invalid(
                FailureCode.INVALID_WAV_HEADER,
                "WAV file '${wavFile.name}' is smaller than 44 bytes ($fileLen B)."
            )
        }

        return try {
            RandomAccessFile(wavFile, "r").use { raf ->
                val riffBuf = ByteArray(12)
                raf.readFully(riffBuf)
                if (riffBuf[0] != 'R'.code.toByte() ||
                    riffBuf[1] != 'I'.code.toByte() ||
                    riffBuf[2] != 'F'.code.toByte() ||
                    riffBuf[3] != 'F'.code.toByte() ||
                    riffBuf[8] != 'W'.code.toByte() ||
                    riffBuf[9] != 'A'.code.toByte() ||
                    riffBuf[10] != 'V'.code.toByte() ||
                    riffBuf[11] != 'E'.code.toByte()
                ) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.INVALID_WAV_HEADER,
                        "Invalid RIFF/WAVE signature in '${wavFile.name}'."
                    )
                }

                val declaredRiffPayload = readUInt32Le(riffBuf, 4)
                val declaredRiffEnd = 8L + declaredRiffPayload
                if (declaredRiffPayload < 36L) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.INVALID_WAV_HEADER,
                        "RIFF size too small ($declaredRiffPayload) in '${wavFile.name}'."
                    )
                }
                if (declaredRiffEnd > fileLen) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.TRUNCATED_WAV,
                        "RIFF container declares $declaredRiffEnd bytes but file has $fileLen bytes."
                    )
                }

                var pos = 12L
                var foundFmt = false
                var audioFormat = 0
                var channels = 0
                var sampleRate = 0
                var byteRate = 0
                var blockAlign = 0
                var bitsPerSample = 0

                var dataOffset = -1L
                var dataSize = 0L

                val chunkHeader = ByteArray(8)
                while (pos + 8L <= fileLen) {
                    raf.seek(pos)
                    raf.readFully(chunkHeader)
                    val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                    val chunkSize = readUInt32Le(chunkHeader, 4)
                    val payloadPos = pos + 8L
                    if (payloadPos + chunkSize > fileLen) {
                        return@use WavValidationResult.Invalid(
                            FailureCode.TRUNCATED_WAV,
                            "Chunk '$chunkId' declares $chunkSize bytes past EOF ($fileLen B)."
                        )
                    }

                    if (chunkId == "fmt ") {
                        if (chunkSize < 16L) {
                            return@use WavValidationResult.Invalid(
                                FailureCode.INVALID_WAV_HEADER,
                                "fmt chunk too small ($chunkSize B)."
                            )
                        }
                        val fmtBytes = ByteArray(16)
                        raf.readFully(fmtBytes)
                        val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                        audioFormat = bb.short.toInt() and 0xFFFF
                        channels = bb.short.toInt() and 0xFFFF
                        sampleRate = bb.int
                        byteRate = bb.int
                        blockAlign = bb.short.toInt() and 0xFFFF
                        bitsPerSample = bb.short.toInt() and 0xFFFF
                        foundFmt = true
                    } else if (chunkId == "data") {
                        dataOffset = payloadPos
                        dataSize = chunkSize
                        break
                    }

                    val paddedStep = 8L + chunkSize + (chunkSize and 1L)
                    if (paddedStep <= 8L && chunkSize < 0L) {
                        return@use WavValidationResult.Invalid(
                            FailureCode.INVALID_WAV_HEADER,
                            "Invalid WAV chunk size for '$chunkId'."
                        )
                    }
                    pos += paddedStep
                }

                if (!foundFmt) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.INVALID_WAV_HEADER,
                        "Missing fmt chunk in '${wavFile.name}'."
                    )
                }
                if (audioFormat != 1) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.UNSUPPORTED_WAV_FORMAT,
                        "Unsupported WAV audio format $audioFormat (PCM=1 required)."
                    )
                }
                if (channels !in 1..2) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.UNSUPPORTED_WAV_FORMAT,
                        "Unsupported WAV channel count $channels (must be 1 or 2)."
                    )
                }
                if (bitsPerSample != 16) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.UNSUPPORTED_WAV_FORMAT,
                        "Unsupported WAV bit depth $bitsPerSample (16-bit PCM required)."
                    )
                }
                if (sampleRate !in 8000..192000) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.UNSUPPORTED_WAV_FORMAT,
                        "Unsupported WAV sample rate $sampleRate Hz."
                    )
                }
                val expectedBlockAlign = channels * (bitsPerSample / 8)
                if (blockAlign != expectedBlockAlign) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.INVALID_WAV_HEADER,
                        "WAV blockAlign $blockAlign != expected $expectedBlockAlign."
                    )
                }
                val expectedByteRate = sampleRate.toLong() * expectedBlockAlign.toLong()
                if (byteRate.toLong() != expectedByteRate) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.INVALID_WAV_HEADER,
                        "WAV byteRate $byteRate != expected $expectedByteRate."
                    )
                }
                if (dataOffset < 44L || dataSize <= 0L) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.TRUNCATED_WAV,
                        "WAV data chunk missing or empty in '${wavFile.name}'."
                    )
                }
                if (dataOffset + dataSize > fileLen) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.TRUNCATED_WAV,
                        "WAV data payload truncated ($dataSize declared, ${fileLen - dataOffset} present)."
                    )
                }
                if (dataSize % expectedBlockAlign.toLong() != 0L) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.TRUNCATED_WAV,
                        "WAV data length $dataSize is not a multiple of frame size $expectedBlockAlign."
                    )
                }

                val frameCount = dataSize / expectedBlockAlign.toLong()
                if (frameCount <= 0L) {
                    return@use WavValidationResult.Invalid(
                        FailureCode.TRUNCATED_WAV,
                        "WAV contains zero audio frames."
                    )
                }

                WavValidationResult.Valid(
                    ValidatedWavHeader(
                        audioFormat = audioFormat,
                        sampleRate = sampleRate,
                        channels = channels,
                        bitsPerSample = bitsPerSample,
                        blockAlign = expectedBlockAlign,
                        byteRate = byteRate,
                        dataOffset = dataOffset,
                        dataSize = dataSize,
                        frameCount = frameCount
                    )
                )
            }
        } catch (e: Exception) {
            WavValidationResult.Invalid(
                FailureCode.INVALID_WAV_HEADER,
                "Failed reading WAV '${wavFile.name}': ${e.message ?: "I/O error"}"
            )
        }
    }

    /**
     * Backward-compatible batch API routed strictly through [encodeVerifiedChapter].
     */
    fun mergeWavChunksToMp3(
        wavFiles: List<File>,
        outputMp3: File,
        title: String,
        artist: String,
        album: String,
        trackNumber: Int,
        bitrateKbps: Int = 96,
        coverBytes: ByteArray? = null
    ): Boolean {
        val workDir = outputMp3.parentFile ?: return false
        return encodeVerifiedChapter(
            wavFiles = wavFiles,
            outputMp3 = outputMp3,
            workDir = workDir,
            title = title,
            artist = artist,
            album = album,
            trackNumber = trackNumber,
            bitrateKbps = bitrateKbps,
            coverBytes = coverBytes
        ) is ChapterEncodeResult.Verified
    }

    /**
     * Strictly validates every input WAV, streams PCM frames cleanly into Jump3r without loading
     * all chunks into heap memory, rewrites ID3v2 + cover via bounded streaming, and verifies the
     * final MP3 with a full MPEG frame scan + full MPGLib decode to EOS + duration coherence check.
     */
    fun encodeVerifiedChapter(
        wavFiles: List<File>,
        outputMp3: File,
        workDir: File,
        title: String,
        artist: String,
        album: String,
        trackNumber: Int,
        bitrateKbps: Int = 96,
        coverBytes: ByteArray? = null
    ): ChapterEncodeResult {
        if (wavFiles.isEmpty()) {
            return ChapterEncodeResult.Failed(
                stage = FailureStage.MP3_ENCODE,
                code = FailureCode.MP3_ENCODE_FAILED,
                reason = "No verified WAV chunks provided for chapter encoding."
            )
        }

        val validatedWavs = ArrayList<Pair<File, ValidatedWavHeader>>(wavFiles.size)
        for (wav in wavFiles) {
            when (val validation = validateWavFile(wav)) {
                is WavValidationResult.Invalid -> {
                    return ChapterEncodeResult.Failed(
                        stage = FailureStage.WAV_VERIFY,
                        code = validation.code,
                        reason = validation.reason
                    )
                }
                is WavValidationResult.Valid -> {
                    validatedWavs.add(wav to validation.header)
                }
            }
        }

        val baseHeader = validatedWavs.first().second
        val baseSampleRate = baseHeader.sampleRate
        val baseChannels = baseHeader.channels

        var expectedTotalInputFramesAtBaseRate = 0L
        var actualConsumedInputFramesAtBaseRate = 0L

        val stagedRawMp3 = File(workDir, "${outputMp3.name}.raw.${System.nanoTime()}.tmp")
        var bridge: Jump3rBridge? = null
        try {
            val out = BufferedOutputStream(FileOutputStream(stagedRawMp3), 32 * 1024)
            bridge = Jump3rBridge(
                out,
                baseSampleRate,
                baseChannels,
                bitrateKbps,
                title,
                artist,
                album,
                trackNumber
            )

            // Stream each WAV chunk sequentially in 8192-frame windows.
            val windowFrames = 8192
            for ((wavFile, header) in validatedWavs) {
                val frameByteBuf = ByteArray(windowFrames * header.blockAlign)
                val isNativeFormat = header.sampleRate == baseSampleRate && header.channels == baseChannels
                val expectedFramesForWav = if (isNativeFormat) {
                    header.frameCount
                } else {
                    ((header.frameCount.toDouble() * baseSampleRate.toDouble()) / header.sampleRate.toDouble())
                        .toLong()
                        .coerceAtLeast(1L)
                }
                var framesReadFromThisWav = 0L
                var framesFedForThisWav = 0L

                FileInputStream(wavFile).use { fis ->
                    skipFully(fis, header.dataOffset)
                    var remainingBytes = header.dataSize
                    while (remainingBytes > 0L) {
                        val toRead = remainingBytes.coerceAtMost(frameByteBuf.size.toLong()).toInt()
                        val actuallyRead = readFullyUpTo(fis, frameByteBuf, toRead)
                        if (actuallyRead != toRead) {
                            throw IllegalStateException(
                                "Unexpected EOF streaming '${wavFile.name}': expected $toRead, got $actuallyRead"
                            )
                        }
                        remainingBytes -= actuallyRead
                        val windowSamplesCount = actuallyRead / 2
                        val srcFrames = actuallyRead / header.blockAlign
                        framesReadFromThisWav += srcFrames.toLong()

                        val rawShorts = ShortArray(windowSamplesCount)
                        ByteBuffer.wrap(frameByteBuf, 0, actuallyRead)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer()
                            .get(rawShorts)

                        val normalized = if (isNativeFormat) {
                            rawShorts
                        } else {
                            convertPcm(rawShorts, header.sampleRate, header.channels, baseSampleRate, baseChannels)
                        }
                        val outFrames = normalized.size / baseChannels
                        if (outFrames > 0) {
                            bridge.encodePcm16(normalized, outFrames * baseChannels)
                            framesFedForThisWav += outFrames.toLong()
                        }
                    }
                }

                if (framesReadFromThisWav != header.frameCount) {
                    return ChapterEncodeResult.Failed(
                        stage = FailureStage.MP3_ENCODE,
                        code = FailureCode.MP3_ENCODE_FRAME_MISMATCH,
                        reason = "Read $framesReadFromThisWav frames from '${wavFile.name}' instead of ${header.frameCount}."
                    )
                }
                if (isNativeFormat) {
                    expectedTotalInputFramesAtBaseRate += header.frameCount
                    actualConsumedInputFramesAtBaseRate += framesFedForThisWav
                } else {
                    expectedTotalInputFramesAtBaseRate += expectedFramesForWav
                    actualConsumedInputFramesAtBaseRate += framesFedForThisWav
                }
            }

            bridge.close()
            bridge = null
        } catch (e: Exception) {
            runCatching { bridge?.close() }
            runCatching { stagedRawMp3.delete() }
            return ChapterEncodeResult.Failed(
                stage = FailureStage.MP3_ENCODE,
                code = if (StoragePreflight.isOutOfSpaceError(e)) FailureCode.LOW_STORAGE else FailureCode.MP3_ENCODE_FAILED,
                reason = e.message ?: "MP3 encoding failed."
            )
        }

        if (actualConsumedInputFramesAtBaseRate <= 0L ||
            abs(actualConsumedInputFramesAtBaseRate - expectedTotalInputFramesAtBaseRate) > validatedWavs.size.toLong() * 2L
        ) {
            runCatching { stagedRawMp3.delete() }
            return ChapterEncodeResult.Failed(
                stage = FailureStage.MP3_ENCODE,
                code = FailureCode.MP3_ENCODE_FRAME_MISMATCH,
                reason = "MP3 encoder consumed $actualConsumedInputFramesAtBaseRate frames; expected $expectedTotalInputFramesAtBaseRate."
            )
        }

        if (!stagedRawMp3.exists() || stagedRawMp3.length() <= 0L) {
            runCatching { stagedRawMp3.delete() }
            return ChapterEncodeResult.Failed(
                stage = FailureStage.MP3_ENCODE,
                code = FailureCode.MP3_ENCODE_FAILED,
                reason = "Encoded raw MP3 file is empty."
            )
        }

        // Metadata / cover rewrite via bounded streaming (never loads full MP3 into memory).
        val targetReady = if (coverBytes != null && coverBytes.isNotEmpty()) {
            val rewriteOk = rewriteId3v2Streaming(
                sourceMp3 = stagedRawMp3,
                destMp3 = outputMp3,
                workDir = workDir,
                title = title,
                artist = artist,
                album = album,
                trackNumber = trackNumber,
                coverJpegBytes = coverBytes
            )
            runCatching { stagedRawMp3.delete() }
            rewriteOk
        } else {
            runCatching {
                if (outputMp3.exists()) outputMp3.delete()
                if (!stagedRawMp3.renameTo(outputMp3)) {
                    stagedRawMp3.copyTo(outputMp3, overwrite = true)
                    stagedRawMp3.delete()
                }
                true
            }.getOrElse {
                runCatching { stagedRawMp3.delete() }
                false
            }
        }

        if (!targetReady || !outputMp3.exists() || outputMp3.length() <= 0L) {
            runCatching { outputMp3.delete() }
            return ChapterEncodeResult.Failed(
                stage = FailureStage.MP3_ENCODE,
                code = FailureCode.MP3_ENCODE_FAILED,
                reason = "Failed writing final MP3 metadata/cover container."
            )
        }

        val expectedWavDurationMs = (expectedTotalInputFramesAtBaseRate * 1000L) / baseSampleRate.toLong()
        return when (val verified = verifyEncodedMp3(outputMp3, expectedWavDurationMs, expectedTotalInputFramesAtBaseRate, baseSampleRate)) {
            is Mp3VerifyResult.Invalid -> {
                runCatching { outputMp3.delete() }
                ChapterEncodeResult.Failed(
                    stage = FailureStage.MP3_VERIFY,
                    code = verified.code,
                    reason = verified.reason
                )
            }
            is Mp3VerifyResult.Valid -> {
                ChapterEncodeResult.Verified(
                    mp3File = outputMp3,
                    sha256 = verified.sha256,
                    durationMs = verified.frameDerivedDurationMs.coerceAtLeast(100L),
                    mpegFrameCount = verified.frameCount,
                    decodedSamples = verified.decodedSamples,
                    sampleRate = verified.sampleRate,
                    inputPcmFramesConsumed = actualConsumedInputFramesAtBaseRate
                )
            }
        }
    }

    private fun rewriteId3v2Streaming(
        sourceMp3: File,
        destMp3: File,
        workDir: File,
        title: String,
        artist: String,
        album: String,
        trackNumber: Int,
        coverJpegBytes: ByteArray
    ): Boolean {
        val tempTagged = File(workDir, "${destMp3.name}.id3.${System.nanoTime()}.tmp")
        return try {
            val fileLen = sourceMp3.length()
            val headerProbe = ByteArray(10)
            val audioStartOffset: Long = FileInputStream(sourceMp3).use { fis ->
                val n = readFullyUpTo(fis, headerProbe, 10)
                if (n == 10 &&
                    headerProbe[0] == 'I'.code.toByte() &&
                    headerProbe[1] == 'D'.code.toByte() &&
                    headerProbe[2] == '3'.code.toByte()
                ) {
                    val tagSize = (((headerProbe[6].toInt() and 0x7F) shl 21) or
                        ((headerProbe[7].toInt() and 0x7F) shl 14) or
                        ((headerProbe[8].toInt() and 0x7F) shl 7) or
                        (headerProbe[9].toInt() and 0x7F)).toLong()
                    (10L + tagSize).coerceAtMost(fileLen)
                } else {
                    0L
                }
            }

            fun textFrame(id: String, value: String): ByteArray {
                val textBytes = value.toByteArray(Charsets.UTF_8)
                val payloadSize = 1 + textBytes.size
                val buf = ByteBuffer.allocate(10 + payloadSize).order(ByteOrder.BIG_ENDIAN)
                buf.put(id.toByteArray(Charsets.US_ASCII))
                buf.putInt(payloadSize)
                buf.putShort(0)
                buf.put(3) // UTF-8 encoding
                buf.put(textBytes)
                return buf.array()
            }

            val mimeBytes = "image/jpeg".toByteArray(Charsets.US_ASCII)
            val apicPayloadSize = 1 + mimeBytes.size + 1 + 1 + 1 + coverJpegBytes.size
            val apicBuf = ByteBuffer.allocate(10 + apicPayloadSize).order(ByteOrder.BIG_ENDIAN)
            apicBuf.put("APIC".toByteArray(Charsets.US_ASCII))
            apicBuf.putInt(apicPayloadSize)
            apicBuf.putShort(0)
            apicBuf.put(0) // ISO-8859-1
            apicBuf.put(mimeBytes)
            apicBuf.put(0) // null terminator
            apicBuf.put(3) // Front Cover picture type
            apicBuf.put(0) // empty description
            apicBuf.put(coverJpegBytes)

            val frames = listOf(
                textFrame("TIT2", title),
                textFrame("TPE1", artist),
                textFrame("TALB", album),
                textFrame("TRCK", trackNumber.toString()),
                apicBuf.array()
            )
            val totalTagPayload = frames.sumOf { it.size }
            val id3Header = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
                put("ID3".toByteArray(Charsets.US_ASCII))
                put(3) // ID3v2.3
                put(0)
                put(0)
                put(((totalTagPayload shr 21) and 0x7F).toByte())
                put(((totalTagPayload shr 14) and 0x7F).toByte())
                put(((totalTagPayload shr 7) and 0x7F).toByte())
                put((totalTagPayload and 0x7F).toByte())
            }.array()

            BufferedOutputStream(FileOutputStream(tempTagged), 32 * 1024).use { out ->
                out.write(id3Header)
                for (f in frames) out.write(f)
                FileInputStream(sourceMp3).use { src ->
                    skipFully(src, audioStartOffset)
                    val copyBuf = ByteArray(16 * 1024)
                    while (true) {
                        val r = src.read(copyBuf)
                        if (r <= 0) break
                        out.write(copyBuf, 0, r)
                    }
                }
                out.flush()
            }

            if (destMp3.exists()) destMp3.delete()
            if (!tempTagged.renameTo(destMp3)) {
                tempTagged.copyTo(destMp3, overwrite = true)
                tempTagged.delete()
            }
            true
        } catch (_: Exception) {
            runCatching { tempTagged.delete() }
            false
        }
    }

    /**
     * Full post-metadata MP3 verification (E3):
     * 1. Parses optional ID3v2 tag accurately.
     * 2. Scans ALL MPEG frames across the file, verifying sync word, bitrate/sampleRate, and exact
     *    frame bounds with zero trailing corrupt bytes.
     * 3. Decodes the entire stream through MPGLib to EOS and verifies header + decoded PCM > 0.
     * 4. Verifies frame-derived duration is within tight tolerance of expected WAV duration.
     * 5. Computes SHA-256 hex checksum of the final file.
     */
    fun verifyEncodedMp3(
        mp3File: File,
        expectedWavDurationMs: Long? = null,
        expectedPcmFrames: Long? = null,
        expectedPcmSampleRate: Int? = null
    ): Mp3VerifyResult {
        if (!mp3File.exists() || !mp3File.isFile) {
            return Mp3VerifyResult.Invalid(FailureCode.MP3_VERIFY_CORRUPT, "MP3 file is missing.")
        }
        val fileLen = mp3File.length()
        if (fileLen < 16L) {
            return Mp3VerifyResult.Invalid(FailureCode.MP3_VERIFY_CORRUPT, "MP3 file is too small ($fileLen B).")
        }

        val scanResult = try {
            RandomAccessFile(mp3File, "r").use { raf ->
                var audioStart = 0L
                val id3Probe = ByteArray(10)
                raf.seek(0L)
                if (raf.read(id3Probe) == 10 &&
                    id3Probe[0] == 'I'.code.toByte() &&
                    id3Probe[1] == 'D'.code.toByte() &&
                    id3Probe[2] == '3'.code.toByte()
                ) {
                    val synch = ((id3Probe[6].toInt() and 0x7F) shl 21) or
                        ((id3Probe[7].toInt() and 0x7F) shl 14) or
                        ((id3Probe[8].toInt() and 0x7F) shl 7) or
                        (id3Probe[9].toInt() and 0x7F)
                    val flags = id3Probe[5].toInt() and 0xFF
                    val footerSize = if ((flags and 0x10) != 0) 10L else 0L
                    audioStart = 10L + synch.toLong() + footerSize
                    if (audioStart >= fileLen) {
                        return@use ScanOutcome.Invalid("ID3v2 header size exceeds file length ($audioStart >= $fileLen).")
                    }
                }

                // Check for optional trailing ID3v1 128-byte tag ("TAG").
                var audioLimit = fileLen
                if (fileLen - audioStart >= 128L) {
                    val tail3 = ByteArray(3)
                    raf.seek(fileLen - 128L)
                    raf.readFully(tail3)
                    if (tail3[0] == 'T'.code.toByte() && tail3[1] == 'A'.code.toByte() && tail3[2] == 'G'.code.toByte()) {
                        audioLimit = fileLen - 128L
                    }
                }

                var pos = audioStart
                var frameCount = 0
                var totalSamples = 0L
                var firstSampleRate = 0
                val hdr = ByteArray(4)

                while (pos < audioLimit) {
                    if (pos + 4L > audioLimit) {
                        return@use ScanOutcome.Invalid("Truncated MPEG frame header at byte $pos.")
                    }
                    raf.seek(pos)
                    raf.readFully(hdr)
                    val b0 = hdr[0].toInt() and 0xFF
                    val b1 = hdr[1].toInt() and 0xFF
                    val b2 = hdr[2].toInt() and 0xFF

                    // 11-bit sync word 0xFFE
                    if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) {
                        return@use ScanOutcome.Invalid("Lost MPEG frame sync at byte $pos (frame #$frameCount).")
                    }
                    val versionBits = (b1 ushr 3) and 0x03 // 3=MPEG1, 2=MPEG2, 0=MPEG2.5, 1=reserved
                    val layerBits = (b1 ushr 1) and 0x03   // 1=Layer III
                    val bitrateIdx = (b2 ushr 4) and 0x0F
                    val sampleRateIdx = (b2 ushr 2) and 0x03
                    val padding = (b2 ushr 1) and 0x01

                    if (versionBits == 1 || layerBits != 1 || bitrateIdx == 0 || bitrateIdx == 15 || sampleRateIdx == 3) {
                        return@use ScanOutcome.Invalid("Invalid MPEG header fields at byte $pos (frame #$frameCount).")
                    }

                    val bitrateKbps = if (versionBits == 3) {
                        MPEG1_BITRATES_KBPS[bitrateIdx]
                    } else {
                        MPEG2_BITRATES_KBPS[bitrateIdx]
                    }
                    val sampleRate = when (versionBits) {
                        3 -> MPEG1_SAMPLE_RATES[sampleRateIdx]
                        2 -> MPEG2_SAMPLE_RATES[sampleRateIdx]
                        else -> MPEG25_SAMPLE_RATES[sampleRateIdx]
                    }
                    if (bitrateKbps <= 0 || sampleRate <= 0) {
                        return@use ScanOutcome.Invalid("Unsupported MPEG bitrate/rate at byte $pos.")
                    }

                    val samplesPerFrame = if (versionBits == 3) 1152 else 576
                    val coefficient = if (versionBits == 3) 144_000L else 72_000L
                    val frameSize = ((coefficient * bitrateKbps.toLong()) / sampleRate.toLong()) + padding.toLong()
                    if (frameSize < 4L || pos + frameSize > audioLimit) {
                        return@use ScanOutcome.Invalid("Truncated MPEG frame at byte $pos (need $frameSize B, avail ${audioLimit - pos} B).")
                    }

                    if (firstSampleRate == 0) firstSampleRate = sampleRate
                    else if (sampleRate != firstSampleRate) {
                        return@use ScanOutcome.Invalid("MPEG sample rate changed at frame #$frameCount.")
                    }
                    totalSamples += samplesPerFrame.toLong()
                    frameCount++
                    pos += frameSize
                }

                if (frameCount <= 0 || firstSampleRate <= 0) {
                    return@use ScanOutcome.Invalid("No valid MPEG frames found in MP3.")
                }

                val durationMs = (totalSamples * 1000L) / firstSampleRate.toLong()
                ScanOutcome.Valid(
                    audioStart = audioStart,
                    frameCount = frameCount,
                    durationMs = durationMs,
                    sampleRate = firstSampleRate,
                    totalSamples = totalSamples
                )
            }
        } catch (e: Exception) {
            return Mp3VerifyResult.Invalid(
                FailureCode.MP3_VERIFY_CORRUPT,
                "Failed scanning MP3 frames: ${e.message ?: "I/O error"}"
            )
        }

        if (scanResult is ScanOutcome.Invalid) {
            return Mp3VerifyResult.Invalid(FailureCode.MP3_VERIFY_CORRUPT, scanResult.reason)
        }
        scanResult as ScanOutcome.Valid

        // Full-stream decode verification via MPGLib.
        val decodeOutcome = try {
            BufferedInputStream(FileInputStream(mp3File), 16 * 1024).use { bis ->
                Jump3rBridge.verifyDecodeStream(bis, scanResult.audioStart)
            }
        } catch (e: Exception) {
            return Mp3VerifyResult.Invalid(
                FailureCode.MP3_VERIFY_CORRUPT,
                "Failed decoding MP3 stream: ${e.message ?: "decode exception"}"
            )
        }
        if (!decodeOutcome.ok) {
            return Mp3VerifyResult.Invalid(
                FailureCode.MP3_VERIFY_CORRUPT,
                "MP3 stream decode verification failed: ${decodeOutcome.error ?: "corrupt stream"}"
            )
        }

        val samplesPerMpegFrame = if (scanResult.sampleRate >= 32000) 1152 else 576
        val maxPaddingFrames = if (samplesPerMpegFrame == 1152) 4 else 5
        val frameDurationMs = (samplesPerMpegFrame.toDouble() * 1000.0) / scanResult.sampleRate.toDouble()

        // MPGLib may omit a leading Xing/info frame and buffer a frame while
        // decoding; the scan must otherwise agree with decoded samples. The
        // encoder's padding allowance is fixed, never a percentage of a chapter.
        if (decodeOutcome.sampleRate != scanResult.sampleRate ||
            decodeOutcome.decodedSamples > scanResult.totalSamples ||
            scanResult.totalSamples - decodeOutcome.decodedSamples > 2L * samplesPerMpegFrame) {
            return Mp3VerifyResult.Invalid(FailureCode.MP3_VERIFY_CORRUPT,
                "Decoded sample count/rate disagrees with the MPEG frame scan.")
        }
        val targetPcmFrames = expectedPcmFrames?.let { frames ->
            val rate = expectedPcmSampleRate ?: scanResult.sampleRate
            if (rate <= 0) return Mp3VerifyResult.Invalid(FailureCode.MP3_DURATION_MISMATCH, "Invalid expected PCM sample rate.")
            // Compare in the output sample-rate domain, even when LAME resamples.
            ((frames.toDouble() * scanResult.sampleRate) / rate).toLong()
        } ?: expectedWavDurationMs?.let {
            if (it > 0L) (it * scanResult.sampleRate.toLong()) / 1000L else null
        }

        if (targetPcmFrames != null && targetPcmFrames > 0L) {
            // Reject any file where decoded sample count falls short of input PCM audio:
            // decoded audio must never be less than input audio minus fractional frame rounding.
            val minAllowedSamples = targetPcmFrames - (samplesPerMpegFrame / 4)
            val maxAllowedSamples = targetPcmFrames + (maxPaddingFrames.toLong() * samplesPerMpegFrame.toLong())

            if (decodeOutcome.decodedSamples < minAllowedSamples) {
                return Mp3VerifyResult.Invalid(
                    FailureCode.MP3_DURATION_MISMATCH,
                    "MP3 decoded samples (${decodeOutcome.decodedSamples}) falls short of input PCM frames ($targetPcmFrames, minAllowed $minAllowedSamples). Lost audio detected."
                )
            }
            if (decodeOutcome.decodedSamples > maxAllowedSamples) {
                return Mp3VerifyResult.Invalid(
                    FailureCode.MP3_DURATION_MISMATCH,
                    "MP3 decoded samples (${decodeOutcome.decodedSamples}) exceeds allowed encoder padding for $targetPcmFrames frames (maxAllowed $maxAllowedSamples)."
                )
            }
        }

        if (expectedWavDurationMs != null && expectedWavDurationMs > 0L) {
            val minDurationMs = (expectedWavDurationMs.toDouble() - (frameDurationMs / 2.0)).toLong().coerceAtLeast(0L)
            val maxDurationMs = (expectedWavDurationMs.toDouble() + (maxPaddingFrames.toDouble() * frameDurationMs) + 10.0).toLong()

            if (scanResult.durationMs < minDurationMs || scanResult.durationMs > maxDurationMs) {
                return Mp3VerifyResult.Invalid(
                    FailureCode.MP3_DURATION_MISMATCH,
                    "Encoded MP3 duration (${scanResult.durationMs}ms) outside frame tolerance [$minDurationMs, $maxDurationMs] ms for WAV audio (${expectedWavDurationMs}ms)."
                )
            }
        }

        val sha256 = computeSha256Hex(mp3File)
        return Mp3VerifyResult.Valid(
            sha256 = sha256,
            frameCount = scanResult.frameCount,
            frameDerivedDurationMs = scanResult.durationMs,
            decodedSamples = decodeOutcome.decodedSamples,
            sampleRate = scanResult.sampleRate
        )
    }

    private sealed class ScanOutcome {
        data class Valid(
            val audioStart: Long,
            val frameCount: Int,
            val durationMs: Long,
            val sampleRate: Int,
            val totalSamples: Long
        ) : ScanOutcome()
        data class Invalid(val reason: String) : ScanOutcome()
    }

    fun computeSha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeWavDurationMs(wavFile: File): Long {
        return when (val v = validateWavFile(wavFile)) {
            is WavValidationResult.Valid -> v.header.durationMs
            is WavValidationResult.Invalid -> 0L
        }
    }

    fun parseWavHeader(bytes: ByteArray): WavHeader? {
        if (bytes.size < 44) return null
        if (String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null

        var pos = 12L
        var foundFmt = false
        var audioFormat = 0
        var sampleRate = 0
        var channels = 0
        var bitsPerSample = 0
        var blockAlign = 0
        var byteRate = 0
        var dataOffset = -1L
        var dataSize = 0L

        while (pos + 8L <= bytes.size.toLong()) {
            val idx = pos.toInt()
            val chunkId = String(bytes, idx, 4)
            val chunkSize = readUInt32Le(bytes, idx + 4)
            val payloadPos = pos + 8L
            if (payloadPos + chunkSize > bytes.size.toLong()) return null

            if (chunkId == "fmt ") {
                if (chunkSize < 16L) return null
                val bb = ByteBuffer.wrap(bytes, idx + 8, 16).order(ByteOrder.LITTLE_ENDIAN)
                audioFormat = bb.short.toInt() and 0xFFFF
                channels = bb.short.toInt() and 0xFFFF
                sampleRate = bb.int
                byteRate = bb.int
                blockAlign = bb.short.toInt() and 0xFFFF
                bitsPerSample = bb.short.toInt() and 0xFFFF
                foundFmt = true
            } else if (chunkId == "data") {
                dataOffset = payloadPos
                dataSize = chunkSize
                break
            }
            pos += 8L + chunkSize + (chunkSize and 1L)
        }

        if (!foundFmt || audioFormat != 1 || channels !in 1..2 || bitsPerSample != 16) return null
        if (sampleRate !in 8000..192000 || blockAlign != channels * 2 || byteRate.toLong() != sampleRate.toLong() * blockAlign.toLong()) return null
        if (dataOffset < 44L || dataSize <= 0L || dataOffset + dataSize > bytes.size.toLong()) return null
        if (dataSize % blockAlign.toLong() != 0L) return null
        return WavHeader(sampleRate, channels, bitsPerSample, dataOffset.toInt(), dataSize.toInt())
    }

    private fun readUInt32Le(bytes: ByteArray, offset: Int): Long {
        val b0 = bytes[offset].toLong() and 0xFFL
        val b1 = (bytes[offset + 1].toLong() and 0xFFL) shl 8
        val b2 = (bytes[offset + 2].toLong() and 0xFFL) shl 16
        val b3 = (bytes[offset + 3].toLong() and 0xFFL) shl 24
        return b0 or b1 or b2 or b3
    }

    private fun skipFully(fis: FileInputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val scratch = ByteArray(1024)
        while (remaining > 0L) {
            val skipped = fis.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val r = fis.read(scratch, 0, remaining.coerceAtMost(scratch.size.toLong()).toInt())
                if (r < 0) throw IllegalStateException("Unexpected EOF while skipping $bytesToSkip bytes")
                remaining -= r
            }
        }
    }

    private fun readFullyUpTo(fis: FileInputStream, dst: ByteArray, len: Int): Int {
        var total = 0
        while (total < len) {
            val r = fis.read(dst, total, len - total)
            if (r <= 0) break
            total += r
        }
        return total
    }

    private fun convertPcm(
        input: ShortArray,
        srcRate: Int,
        srcCh: Int,
        dstRate: Int,
        dstCh: Int
    ): ShortArray {
        val srcFrames = input.size / srcCh.coerceAtLeast(1)
        if (srcFrames == 0) return ShortArray(0)

        val mono = if (srcCh == 1) {
            input
        } else {
            ShortArray(srcFrames) { f ->
                var sum = 0
                for (c in 0 until srcCh) sum += input[f * srcCh + c].toInt()
                (sum / srcCh).toShort()
            }
        }

        val resampled = if (srcRate == dstRate) {
            mono
        } else {
            val dstFrames = ((srcFrames.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
            val ratio = srcRate.toDouble() / dstRate.toDouble()
            ShortArray(dstFrames) { i ->
                val p = i * ratio
                val i0 = p.toInt().coerceIn(0, srcFrames - 1)
                val i1 = (i0 + 1).coerceIn(0, srcFrames - 1)
                val frac = p - i0
                ((mono[i0] * (1.0 - frac)) + (mono[i1] * frac)).toInt().toShort()
            }
        }

        return if (dstCh == 1) {
            resampled
        } else {
            ShortArray(resampled.size * dstCh) { idx -> resampled[idx / dstCh] }
        }
    }
}
