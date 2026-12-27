package com.example.export

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.tts.MultiEngineTtsPool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed class DriverSynthesisOutcome {
    data object Done : DriverSynthesisOutcome()
    data class Failed(
        val stage: FailureStage,
        val code: FailureCode,
        val reason: String,
        val isTransient: Boolean
    ) : DriverSynthesisOutcome()
}

interface ExportTtsDriver {
    suspend fun prepare(config: ExportBatchConfig): Boolean
    suspend fun synthesizeChunk(
        chunk: PlannedChunk,
        destWavFile: File,
        utteranceId: String,
        timeoutMs: Long,
        narratorConfig: ExportBatchConfig
    ): DriverSynthesisOutcome
    suspend fun resetEngine(enginePackage: String)
    suspend fun shutdown()
}

/**
 * Production TTS driver owning an export-dedicated primary [TextToSpeech] and [MultiEngineTtsPool].
 * Never stops or mutates live playback [com.example.tts.TtsPlaybackService], never falls back
 * silently from an explicitly assigned character engine, and re-asserts narrator voice/rate/pitch
 * after character utterances shared on the primary engine.
 */
class AndroidExportTtsDriver(
    private val appContext: Context
) : ExportTtsDriver {

    private var primaryTts: TextToSpeech? = null
    private var pool: MultiEngineTtsPool? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<MainOutcome>>()
    @Volatile
    private var primaryDirtyWithCharacterVoice = false
    private var preparedConfig: ExportBatchConfig? = null

    private sealed class MainOutcome {
        data object Done : MainOutcome()
        data class Error(val errorCode: Int, val interrupted: Boolean = false) : MainOutcome()
    }

    override suspend fun prepare(config: ExportBatchConfig): Boolean {
        preparedConfig = config
        pool = MultiEngineTtsPool(appContext)
        return initPrimaryEngine(config)
    }

    private suspend fun initPrimaryEngine(config: ExportBatchConfig): Boolean = withContext(Dispatchers.Main) {
        val ready = CompletableDeferred<Boolean>()
        var created: TextToSpeech? = null
        val listener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = created
                if (engine != null) {
                    applyMainNarratorSettings(engine, config)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            utteranceId?.let { pending.remove(it)?.complete(MainOutcome.Done) }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            utteranceId?.let { pending.remove(it)?.complete(MainOutcome.Error(TextToSpeech.ERROR)) }
                        }
                        override fun onError(utteranceId: String?, errorCode: Int) {
                            utteranceId?.let { pending.remove(it)?.complete(MainOutcome.Error(errorCode)) }
                        }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            utteranceId?.let {
                                pending.remove(it)?.complete(MainOutcome.Error(TextToSpeech.ERROR, interrupted = true))
                            }
                        }
                    })
                    ready.complete(true)
                } else {
                    ready.complete(false)
                }
            } else {
                ready.complete(false)
            }
        }
        created = if (config.enginePackage.isNotBlank()) {
            TextToSpeech(appContext, listener, config.enginePackage)
        } else {
            TextToSpeech(appContext, listener)
        }
        primaryTts = created
        val ok = withTimeoutOrNull(15_000L) { ready.await() } ?: false
        if (!ok) {
            runCatching {
                created.stop()
                created.shutdown()
            }
            primaryTts = null
        } else {
            primaryDirtyWithCharacterVoice = false
        }
        ok
    }

    private fun applyMainNarratorSettings(engine: TextToSpeech, config: ExportBatchConfig) {
        engine.setSpeechRate(config.speechRate.coerceIn(0.5f, 3.0f))
        engine.setPitch(config.pitch.coerceIn(0.5f, 2.0f))
        if (config.voiceName.isNotBlank()) {
            runCatching {
                engine.voices?.firstOrNull { it.name == config.voiceName }?.let { engine.voice = it }
            }
        } else if (config.localeTag.isNotBlank()) {
            runCatching { engine.language = Locale.forLanguageTag(config.localeTag) }
        }
    }

    override suspend fun synthesizeChunk(
        chunk: PlannedChunk,
        destWavFile: File,
        utteranceId: String,
        timeoutMs: Long,
        narratorConfig: ExportBatchConfig
    ): DriverSynthesisOutcome {
        // Explicit different engine package routes strictly through MultiEngineTtsPool without fallback.
        if (chunk.isExplicitEngineAssignment && chunk.enginePackage.isNotBlank()) {
            val activePool = pool ?: return DriverSynthesisOutcome.Failed(
                stage = FailureStage.ENGINE_INIT,
                code = FailureCode.CHARACTER_ENGINE_UNAVAILABLE,
                reason = "Multi-engine pool is not initialized.",
                isTransient = false
            )
            return when (
                val res = activePool.synthesizeToFileStrict(
                    text = chunk.spokenText,
                    enginePackage = chunk.enginePackage,
                    voiceName = chunk.voiceName,
                    localeTag = chunk.localeTag,
                    speechRate = chunk.speechRate,
                    pitch = chunk.pitch,
                    destFile = destWavFile,
                    utteranceId = utteranceId,
                    requireExactEngine = true,
                    requireExactVoice = chunk.isExplicitVoiceAssignment,
                    timeoutMs = timeoutMs
                )
            ) {
                is MultiEngineTtsPool.PoolSynthesisResult.Success -> DriverSynthesisOutcome.Done
                is MultiEngineTtsPool.PoolSynthesisResult.Failure -> DriverSynthesisOutcome.Failed(
                    stage = FailureStage.TTS_SYNTHESIS,
                    code = res.code,
                    reason = res.reason,
                    isTransient = res.isTransient
                )
            }
        }

        val engine = primaryTts ?: return DriverSynthesisOutcome.Failed(
            stage = FailureStage.ENGINE_INIT,
            code = FailureCode.ENGINE_INIT_FAILED,
            reason = "Export speech engine is unavailable.",
            isTransient = false
        )

        val deferred = CompletableDeferred<MainOutcome>()
        pending[utteranceId] = deferred

        val startError: DriverSynthesisOutcome.Failed? = withContext(Dispatchers.Main) {
            if (chunk.speakerName != null) {
                if (chunk.isExplicitVoiceAssignment && chunk.voiceName.isNotBlank()) {
                    val voices = runCatching { engine.voices }.getOrNull()
                    val match = voices?.firstOrNull { it.name == chunk.voiceName }
                    if (match != null) {
                        val setRes = runCatching { engine.setVoice(match) }.getOrDefault(TextToSpeech.ERROR)
                        if (setRes != TextToSpeech.SUCCESS) {
                            return@withContext DriverSynthesisOutcome.Failed(
                                stage = FailureStage.TTS_SYNTHESIS,
                                code = FailureCode.CHARACTER_VOICE_UNAVAILABLE,
                                reason = "Character voice '${chunk.voiceName}' could not be applied.",
                                isTransient = false
                            )
                        }
                    } else if (!voices.isNullOrEmpty()) {
                        return@withContext DriverSynthesisOutcome.Failed(
                            stage = FailureStage.TTS_SYNTHESIS,
                            code = FailureCode.CHARACTER_VOICE_UNAVAILABLE,
                            reason = "Character voice '${chunk.voiceName}' is not available on selected engine.",
                            isTransient = false
                        )
                    } else if (chunk.localeTag.isNotBlank()) {
                        runCatching { engine.language = Locale.forLanguageTag(chunk.localeTag) }
                    }
                } else if (chunk.localeTag.isNotBlank()) {
                    runCatching { engine.language = Locale.forLanguageTag(chunk.localeTag) }
                }
                engine.setSpeechRate(chunk.speechRate.coerceIn(0.5f, 3.0f))
                engine.setPitch(chunk.pitch.coerceIn(0.5f, 2.0f))
                primaryDirtyWithCharacterVoice = true
            } else if (primaryDirtyWithCharacterVoice) {
                // Always restore main narrator voice/rate/pitch after a character chunk shared this engine.
                applyMainNarratorSettings(engine, narratorConfig)
                primaryDirtyWithCharacterVoice = false
            }

            val res = engine.synthesizeToFile(chunk.spokenText, Bundle(), destWavFile, utteranceId)
            if (res == TextToSpeech.SUCCESS) null
            else DriverSynthesisOutcome.Failed(
                stage = FailureStage.TTS_SYNTHESIS,
                code = FailureCode.TTS_START_FAILED,
                reason = "TTS engine rejected synthesis request (code=$res).",
                isTransient = true
            )
        }

        if (startError != null) {
            pending.remove(utteranceId)
            return startError
        }

        val outcome = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pending.remove(utteranceId)

        return when (outcome) {
            null -> {
                withContext(Dispatchers.Main) {
                    runCatching { engine.stop() }
                }
                DriverSynthesisOutcome.Failed(
                    stage = FailureStage.TTS_SYNTHESIS,
                    code = FailureCode.TTS_TIMEOUT,
                    reason = "TTS timed out after ${timeoutMs / 1000L}s on chunk #${chunk.sequenceNumber + 1}.",
                    isTransient = true
                )
            }
            is MainOutcome.Error -> {
                val code = if (outcome.interrupted) {
                    FailureCode.TTS_ERROR_SYNTHESIS
                } else {
                    ExportFailureMessages.fromAndroidTtsError(outcome.errorCode)
                }
                DriverSynthesisOutcome.Failed(
                    stage = FailureStage.TTS_SYNTHESIS,
                    code = code,
                    reason = ExportFailureMessages.humanReadableReason(FailureStage.TTS_SYNTHESIS, code),
                    isTransient = ExportFailureMessages.isTransientTtsFailure(code)
                )
            }
            MainOutcome.Done -> DriverSynthesisOutcome.Done
        }
    }

    override suspend fun resetEngine(enginePackage: String) {
        val cleanPkg = enginePackage.trim()
        val narratorPkg = preparedConfig?.enginePackage?.trim().orEmpty()
        if (cleanPkg.isNotEmpty() && cleanPkg != narratorPkg) {
            pool?.resetEngine(cleanPkg)
            return
        }
        withContext(Dispatchers.Main) {
            pending.values.forEach { it.complete(MainOutcome.Error(TextToSpeech.ERROR, interrupted = true)) }
            pending.clear()
            runCatching {
                primaryTts?.stop()
                primaryTts?.shutdown()
            }
            primaryTts = null
        }
        preparedConfig?.let { initPrimaryEngine(it) }
    }

    override suspend fun shutdown() {
        pending.values.forEach { it.complete(MainOutcome.Error(TextToSpeech.ERROR, interrupted = true)) }
        pending.clear()
        withContext(Dispatchers.Main) {
            runCatching {
                primaryTts?.stop()
                primaryTts?.shutdown()
            }
            primaryTts = null
        }
        pool?.shutdownAll()
        pool = null
    }
}

sealed class ChapterSynthesisOutcome {
    data class Verified(
        val wavFiles: List<File>,
        val chunkResults: List<ChunkResult>,
        val sentenceTimings: List<com.example.audiobook.SyncMapSentenceEntry>,
        val totalDurationMs: Long,
        val retriedChunksCount: Int
    ) : ChapterSynthesisOutcome()

    data class Failed(
        val stage: FailureStage,
        val code: FailureCode,
        val reason: String,
        val failedChunkIndex: Int?,
        val failedChunkCount: Int,
        val totalRequiredChunks: Int,
        val retriedChunksCount: Int
    ) : ChapterSynthesisOutcome()
}

/**
 * Executes a chapter's ordered [ChapterExecutionPlan] chunk-by-chunk with unique attempt-owned
 * utterance IDs & WAV paths, strict post-attempt WAV validation, transient bounded retries with
 * pause-aware cancellable backoff, and a hard all-required-chunks verification gate (E2).
 */
class SynthesisAttemptRunner(
    private val driver: ExportTtsDriver,
    private val runId: String,
    private val attemptTimeoutMs: Long = 90_000L,
    private val maxRetries: Int = 2,
    private val retryBackoffsMs: List<Long> = listOf(500L, 1500L),
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    suspend fun executePlan(
        plan: ChapterExecutionPlan,
        config: ExportBatchConfig,
        workDir: File,
        isCancelled: () -> Boolean,
        awaitUnpaused: suspend () -> Unit,
        onProgress: (completedChunks: Int, totalChunks: Int) -> Unit
    ): ChapterSynthesisOutcome {
        val totalChunks = plan.chunks.size
        val verifiedChunks = ArrayList<ChunkResult.Verified>(plan.requiredChunkIds.size)
        val allResults = ArrayList<ChunkResult>(totalChunks)
        val sentenceDurationsBySentenceIdx = LinkedHashMap<Int, Pair<Long, Long>>()
        var retriedChunksCount = 0
        var chapterCursorMs = 0L

        for ((idx, chunk) in plan.chunks.withIndex()) {
            if (isCancelled()) throw CancellationException("Cancelled by user")
            awaitUnpaused()

            if (!chunk.requiresAudio) {
                allResults.add(ChunkResult.NotRequired(chunk.chunkId))
                onProgress(idx + 1, totalChunks)
                continue
            }

            var finalResult: ChunkResult? = null
            var hadRetry = false

            for (attempt in 0..maxRetries) {
                if (isCancelled()) throw CancellationException("Cancelled by user")
                awaitUnpaused()
                if (attempt > 0) hadRetry = true

                val uttId = "exp_${runId.take(6)}_c${chunk.chunkId.chapterIndex}_s${chunk.chunkId.sentenceIndex}_k${chunk.chunkId.subChunkIndex}_a${attempt}_${UUID.randomUUID().toString().take(8)}"
                val attemptWav = File(
                    workDir,
                    "c_${chunk.chunkId.chapterIndex}_s_${chunk.chunkId.sentenceIndex}_k_${chunk.chunkId.subChunkIndex}_a${attempt}.wav"
                )
                if (attemptWav.exists()) attemptWav.delete()

                val outcome = driver.synthesizeChunk(
                    chunk = chunk,
                    destWavFile = attemptWav,
                    utteranceId = uttId,
                    timeoutMs = attemptTimeoutMs,
                    narratorConfig = config
                )

                if (outcome is DriverSynthesisOutcome.Done) {
                    when (val wavCheck = Mp3AudioEncoder.validateWavFile(attemptWav)) {
                        is Mp3AudioEncoder.WavValidationResult.Valid -> {
                            val header = wavCheck.header
                            val suspectedTruncated = isSuspectedTruncatedAudio(
                                spokenText = chunk.spokenText,
                                durationMs = header.durationMs
                            )
                            if (suspectedTruncated && attempt < maxRetries) {
                                attemptWav.delete()
                                waitCancellableRetryBackoff(attempt, isCancelled, awaitUnpaused)
                                continue
                            }
                            finalResult = ChunkResult.Verified(
                                chunkId = chunk.chunkId,
                                wavPath = attemptWav.absolutePath,
                                durationMs = header.durationMs,
                                frameCount = header.frameCount,
                                sampleRate = header.sampleRate,
                                channels = header.channels,
                                attemptsUsed = attempt + 1,
                                suspectedTruncated = suspectedTruncated
                            )
                            break
                        }
                        is Mp3AudioEncoder.WavValidationResult.Invalid -> {
                            attemptWav.delete()
                            val transient = attempt < maxRetries
                            if (transient) {
                                waitCancellableRetryBackoff(attempt, isCancelled, awaitUnpaused)
                            } else {
                                finalResult = ChunkResult.Failed(
                                    chunkId = chunk.chunkId,
                                    stage = FailureStage.WAV_VERIFY,
                                    code = wavCheck.code,
                                    reason = wavCheck.reason,
                                    isTransient = true,
                                    attemptsUsed = attempt + 1
                                )
                            }
                        }
                    }
                } else {
                    outcome as DriverSynthesisOutcome.Failed
                    attemptWav.delete()
                    val canRetry = outcome.isTransient &&
                        attempt < maxRetries &&
                        !isCancelled()
                    if (canRetry) {
                        if (outcome.code == FailureCode.TTS_TIMEOUT) {
                            driver.resetEngine(chunk.enginePackage)
                        }
                        waitCancellableRetryBackoff(attempt, isCancelled, awaitUnpaused)
                    } else {
                        finalResult = ChunkResult.Failed(
                            chunkId = chunk.chunkId,
                            stage = outcome.stage,
                            code = outcome.code,
                            reason = outcome.reason,
                            isTransient = outcome.isTransient,
                            attemptsUsed = attempt + 1
                        )
                        break
                    }
                }
            }

            if (hadRetry) retriedChunksCount++

            val resolved = finalResult ?: ChunkResult.Failed(
                chunkId = chunk.chunkId,
                stage = FailureStage.TTS_SYNTHESIS,
                code = FailureCode.TTS_ERROR_SYNTHESIS,
                reason = "Chunk synthesis did not produce a verified result.",
                isTransient = false,
                attemptsUsed = maxRetries + 1
            )
            allResults.add(resolved)

            if (resolved is ChunkResult.Failed) {
                // Strict chapter integrity: delete temp WAVs and fail whole chapter immediately.
                verifiedChunks.forEach { File(it.wavPath).delete() }
                return ChapterSynthesisOutcome.Failed(
                    stage = resolved.stage,
                    code = resolved.code,
                    reason = resolved.reason,
                    failedChunkIndex = chunk.sequenceNumber,
                    failedChunkCount = 1,
                    totalRequiredChunks = plan.requiredChunkIds.size,
                    retriedChunksCount = retriedChunksCount
                )
            } else if (resolved is ChunkResult.Verified) {
                verifiedChunks.add(resolved)
                val startMs = chapterCursorMs
                val endMs = startMs + resolved.durationMs
                chapterCursorMs = endMs
                val prev = sentenceDurationsBySentenceIdx[chunk.sentenceIndex]
                sentenceDurationsBySentenceIdx[chunk.sentenceIndex] = if (prev == null) {
                    startMs to endMs
                } else {
                    prev.first to endMs
                }
            }

            onProgress(idx + 1, totalChunks)
        }

        // Strict completeness check: ordered verified ChunkIds must match ordered requiredChunkIds.
        val verifiedIds = verifiedChunks.map { it.chunkId }
        if (verifiedIds != plan.requiredChunkIds) {
            verifiedChunks.forEach { File(it.wavPath).delete() }
            return ChapterSynthesisOutcome.Failed(
                stage = FailureStage.TTS_SYNTHESIS,
                code = FailureCode.TTS_ERROR_SYNTHESIS,
                reason = "Chapter verified chunks (${verifiedIds.size}) do not match required chunks (${plan.requiredChunkIds.size}).",
                failedChunkIndex = null,
                failedChunkCount = (plan.requiredChunkIds.size - verifiedIds.size).coerceAtLeast(1),
                totalRequiredChunks = plan.requiredChunkIds.size,
                retriedChunksCount = retriedChunksCount
            )
        }

        val sentenceEntries = if (plan.wantSentenceSync) {
            plan.sentences.mapNotNull { sentence ->
                val bounds = sentenceDurationsBySentenceIdx[sentence.globalIndex]
                    ?: return@mapNotNull null
                val startMs = bounds.first
                val endMs = bounds.second.coerceAtLeast(startMs + 50L)
                val wordOffsets = com.example.audiobook.WordTimingEstimator.offsetsMsFor(
                    text = sentence.text,
                    startMs = startMs,
                    endMs = endMs
                )
                com.example.audiobook.SyncMapSentenceEntry(
                    sentenceIndex = sentence.globalIndex,
                    text = sentence.text,
                    offsetMs = startMs,
                    endOffsetMs = endMs,
                    wordOffsetsMs = wordOffsets,
                    wordMethod = com.example.audiobook.WordSyncMethod.ESTIMATED,
                    paragraphIndex = sentence.paragraphIndex
                )
            }
        } else {
            emptyList()
        }

        return ChapterSynthesisOutcome.Verified(
            wavFiles = verifiedChunks.map { File(it.wavPath) },
            chunkResults = allResults,
            sentenceTimings = sentenceEntries,
            totalDurationMs = chapterCursorMs,
            retriedChunksCount = retriedChunksCount
        )
    }

    private suspend fun waitCancellableRetryBackoff(
        attempt: Int,
        isCancelled: () -> Boolean,
        awaitUnpaused: suspend () -> Unit
    ) {
        val backoff = retryBackoffsMs.getOrElse(attempt) { retryBackoffsMs.lastOrNull() ?: 1500L }
        delayFn(backoff)
        if (isCancelled()) throw CancellationException("Cancelled during retry backoff")
        awaitUnpaused()
    }

    companion object {
        /**
         * Conservative heuristic: only flags extreme truncation when a substantial multi-word
         * chunk (60+ alphanumeric chars) produces implausibly tiny audio (< 120ms).
         */
        fun isSuspectedTruncatedAudio(spokenText: String, durationMs: Long): Boolean {
            val alnum = spokenText.count { it.isLetterOrDigit() }
            return alnum >= 60 && durationMs < 120L
        }
    }
}
