package com.example.export

import com.example.data.db.PronunciationRuleEntity
import com.example.epub.ReaderSentence
import com.example.tts.MappingRule
import com.example.tts.SpokenTextBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.BreakIterator
import java.util.Locale

enum class FailureStage(val label: String) {
    SOURCE_READ("Source Read"),
    PLAN_BUILD("Plan Build"),
    STORAGE_PREFLIGHT("Storage Preflight"),
    ENGINE_INIT("Engine Init"),
    TTS_SYNTHESIS("Speech Synthesis"),
    WAV_VERIFY("WAV Verification"),
    MP3_ENCODE("MP3 Encoding"),
    MP3_VERIFY("MP3 Verification"),
    SAF_WRITE("Storage Write"),
    SYNC_MAP_COMMIT("Sync Map Commit"),
    CANCELLED("Cancelled")
}

enum class FailureCode {
    SOURCE_FILE_MISSING,
    CHAPTER_ENTRY_MISSING,
    MISSING_CONTINUATION_FRAGMENT,
    MALFORMED_HTML,
    DUPLICATE_CHAPTER_IDENTITY,
    LOW_STORAGE,
    STORAGE_PERMISSION_DENIED,
    ENGINE_INIT_FAILED,
    CHARACTER_ENGINE_UNAVAILABLE,
    CHARACTER_VOICE_UNAVAILABLE,
    TTS_START_FAILED,
    TTS_ERROR_SYNTHESIS,
    TTS_ERROR_OUTPUT,
    TTS_ERROR_NETWORK,
    TTS_ERROR_NOT_INSTALLED,
    TTS_ERROR_SERVER,
    TTS_ERROR_INVALID_REQUEST,
    TTS_TIMEOUT,
    TRUNCATED_WAV,
    INVALID_WAV_HEADER,
    UNSUPPORTED_WAV_FORMAT,
    MP3_ENCODE_FAILED,
    MP3_ENCODE_FRAME_MISMATCH,
    MP3_VERIFY_CORRUPT,
    MP3_DURATION_MISMATCH,
    COVER_UNREADABLE,
    SAF_CREATE_FAILED,
    SAF_WRITE_FAILED,
    SAF_VERIFY_MISMATCH,
    SYNC_MAP_RENAME_REJECTED,
    SYNC_MAP_COMMIT_FAILED,
    INTERRUPTED_PROCESS,
    USER_CANCELLED,
    UNKNOWN
}

object ExportFailureMessages {
    fun isTransientTtsFailure(code: FailureCode): Boolean = when (code) {
        FailureCode.TTS_ERROR_SYNTHESIS,
        FailureCode.TTS_ERROR_OUTPUT,
        FailureCode.TTS_ERROR_NETWORK,
        FailureCode.TTS_ERROR_SERVER,
        FailureCode.TTS_TIMEOUT,
        FailureCode.TRUNCATED_WAV -> true
        else -> false
    }

    fun fromAndroidTtsError(errorCode: Int): FailureCode = when (errorCode) {
        android.speech.tts.TextToSpeech.ERROR_SYNTHESIS -> FailureCode.TTS_ERROR_SYNTHESIS
        android.speech.tts.TextToSpeech.ERROR_OUTPUT -> FailureCode.TTS_ERROR_OUTPUT
        android.speech.tts.TextToSpeech.ERROR_NETWORK,
        android.speech.tts.TextToSpeech.ERROR_NETWORK_TIMEOUT -> FailureCode.TTS_ERROR_NETWORK
        android.speech.tts.TextToSpeech.ERROR_NOT_INSTALLED_YET -> FailureCode.TTS_ERROR_NOT_INSTALLED
        android.speech.tts.TextToSpeech.ERROR_SERVICE -> FailureCode.TTS_ERROR_SERVER
        android.speech.tts.TextToSpeech.ERROR_INVALID_REQUEST -> FailureCode.TTS_ERROR_INVALID_REQUEST
        else -> FailureCode.TTS_ERROR_SYNTHESIS
    }

    fun humanReadableReason(
        stage: FailureStage?,
        code: FailureCode?,
        detail: String? = null
    ): String {
        val clean = detail?.trim()?.takeIf { it.isNotBlank() }
        val effectiveCode = code ?: FailureCode.UNKNOWN
        val effectiveStage = stage ?: FailureStage.TTS_SYNTHESIS
        return when (effectiveCode) {
            FailureCode.SOURCE_FILE_MISSING -> clean ?: "Original EPUB source file is missing or unreadable."
            FailureCode.CHAPTER_ENTRY_MISSING -> clean ?: "Chapter XHTML file was not found inside the EPUB."
            FailureCode.MISSING_CONTINUATION_FRAGMENT -> clean ?: "A continuation fragment of this split chapter is missing from the EPUB."
            FailureCode.MALFORMED_HTML -> clean ?: "Chapter HTML could not be parsed cleanly."
            FailureCode.DUPLICATE_CHAPTER_IDENTITY -> clean ?: "Duplicate chapter entries were detected in selection."
            FailureCode.LOW_STORAGE -> clean ?: "Not enough storage space to continue exporting."
            FailureCode.STORAGE_PERMISSION_DENIED -> clean ?: "Destination folder permission was revoked or unavailable."
            FailureCode.ENGINE_INIT_FAILED -> clean ?: "Text-to-speech engine failed to initialize."
            FailureCode.CHARACTER_ENGINE_UNAVAILABLE -> clean ?: "Assigned character TTS engine is unavailable."
            FailureCode.CHARACTER_VOICE_UNAVAILABLE -> clean ?: "Assigned character voice could not be selected."
            FailureCode.TTS_START_FAILED -> clean ?: "TTS engine rejected the synthesis request."
            FailureCode.TTS_ERROR_SYNTHESIS -> clean ?: "TTS engine failed while synthesizing speech."
            FailureCode.TTS_ERROR_OUTPUT -> clean ?: "TTS engine could not write the temporary audio file."
            FailureCode.TTS_ERROR_NETWORK -> clean ?: "TTS voice requires network connectivity or timed out on network."
            FailureCode.TTS_ERROR_NOT_INSTALLED -> clean ?: "TTS voice data is not installed yet on this device."
            FailureCode.TTS_ERROR_SERVER -> clean ?: "TTS engine service crashed or disconnected."
            FailureCode.TTS_ERROR_INVALID_REQUEST -> clean ?: "TTS engine rejected this text chunk as invalid."
            FailureCode.TTS_TIMEOUT -> clean ?: "TTS engine timed out before finishing the speech chunk."
            FailureCode.TRUNCATED_WAV -> clean ?: "TTS produced an incomplete or truncated WAV file."
            FailureCode.INVALID_WAV_HEADER -> clean ?: "TTS wrote a corrupt WAV header."
            FailureCode.UNSUPPORTED_WAV_FORMAT -> clean ?: "TTS produced an unsupported WAV format."
            FailureCode.MP3_ENCODE_FAILED -> clean ?: "MP3 encoder failed to encode chapter audio."
            FailureCode.MP3_ENCODE_FRAME_MISMATCH -> clean ?: "MP3 encoder did not consume all expected PCM audio frames."
            FailureCode.MP3_VERIFY_CORRUPT -> clean ?: "Encoded MP3 failed full-stream decode verification."
            FailureCode.MP3_DURATION_MISMATCH -> clean ?: "Encoded MP3 duration does not match synthesized WAV audio."
            FailureCode.COVER_UNREADABLE -> clean ?: "Selected cover art could not be read."
            FailureCode.SAF_CREATE_FAILED -> clean ?: "Could not create the chapter file in the destination folder."
            FailureCode.SAF_WRITE_FAILED -> clean ?: "Could not write the complete chapter file to the destination folder."
            FailureCode.SAF_VERIFY_MISMATCH -> clean ?: "Destination file checksum did not match the verified MP3."
            FailureCode.SYNC_MAP_RENAME_REJECTED -> clean ?: "Storage provider renamed or rejected canonical sync_map.json."
            FailureCode.SYNC_MAP_COMMIT_FAILED -> clean ?: "Could not commit paired sync_map.json; chapter commit was rolled back."
            FailureCode.INTERRUPTED_PROCESS -> clean ?: "App or OS stopped before export finished."
            FailureCode.USER_CANCELLED -> clean ?: "Export was cancelled before this chapter ran."
            FailureCode.UNKNOWN -> clean ?: "Export failed during ${effectiveStage.label.lowercase(Locale.ROOT)}."
        }
    }
}

data class ChunkId(
    val chapterIndex: Int,
    val sentenceIndex: Int,
    val subChunkIndex: Int
) {
    val key: String get() = "$chapterIndex:$sentenceIndex:$subChunkIndex"
}

data class PlannedChunk(
    val chunkId: ChunkId,
    val sequenceNumber: Int,
    val rawDisplayText: String,
    val spokenText: String,
    val sentenceIndex: Int,
    val paragraphIndex: Int,
    val speakerName: String?,
    val enginePackage: String,
    val voiceName: String,
    val localeTag: String,
    val speechRate: Float,
    val pitch: Float,
    val isExplicitEngineAssignment: Boolean,
    val isExplicitVoiceAssignment: Boolean,
    val requiresAudio: Boolean
)

data class ChapterExecutionPlan(
    val chapterRequest: ExportChapterRequest,
    val targetFileName: String,
    val chunks: List<PlannedChunk>,
    val requiredChunkIds: List<ChunkId>,
    val sentences: List<ReaderSentence>,
    val wantSentenceSync: Boolean,
    val isPlainTextScratchpad: Boolean
) {
    val hasSpeakableContent: Boolean get() = requiredChunkIds.isNotEmpty()
}

sealed class ChunkResult {
    abstract val chunkId: ChunkId

    data class Verified(
        override val chunkId: ChunkId,
        val wavPath: String,
        val durationMs: Long,
        val frameCount: Long,
        val sampleRate: Int,
        val channels: Int,
        val attemptsUsed: Int,
        val suspectedTruncated: Boolean = false
    ) : ChunkResult()

    data class Failed(
        override val chunkId: ChunkId,
        val stage: FailureStage,
        val code: FailureCode,
        val reason: String,
        val isTransient: Boolean,
        val attemptsUsed: Int
    ) : ChunkResult()

    data class NotRequired(
        override val chunkId: ChunkId
    ) : ChunkResult()
}

enum class ChapterExportStatus {
    NOT_ATTEMPTED,
    ACTIVE,
    SUCCEEDED,
    FAILED,
    SKIPPED_NO_SPEAKABLE_TEXT,
    CANCELLED;

    val isTerminalSuccessOrSkipped: Boolean
        get() = this == SUCCEEDED || this == SKIPPED_NO_SPEAKABLE_TEXT

    val isActionableIncomplete: Boolean
        get() = this == FAILED || this == NOT_ATTEMPTED || this == CANCELLED
}

data class ChapterExportResult(
    val chapterIndex: Int,
    val chapterNumber1Based: Int,
    val originalTitle: String,
    val exportTitle: String,
    val href: String = "",
    val hrefs: List<String> = emptyList(),
    val status: ChapterExportStatus,
    val fileName: String? = null,
    val fileUri: String? = null,
    val mp3Sha256: String? = null,
    val durationMs: Long = 0L,
    val failureStage: FailureStage? = null,
    val failureCode: FailureCode? = null,
    val failureReason: String? = null,
    val failedChunkIndex: Int? = null,
    val failedChunkCount: Int = 0,
    val totalRequiredChunks: Int = 0,
    val retriedChunks: Int = 0,
    val isRetriable: Boolean = false,
    val attemptsOnChapter: Int = 0
)

data class ChapterCounts(
    val selected: Int,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
    val cancelled: Int,
    val notAttempted: Int,
    val active: Int
) {
    val totalAccounted: Int
        get() = succeeded + failed + skipped + cancelled + notAttempted + active

    val invariantHolds: Boolean
        get() = selected >= 0 && selected == totalAccounted
}

enum class ExportRunOutcomeKind {
    ACTIVE,
    COMPLETED_ALL,
    COMPLETED_WITH_SKIPPED,
    INCOMPLETE_FAILED,
    CANCELLED,
    INTERRUPTED
}

data class SourceProvenanceSnapshot(
    val sourceKeyStableId: String,
    val bookFileKey: String,
    val isDirectPath: Boolean,
    val chapterSignatureHash: String,
    val rulesHash: String,
    val syncWithEpub: Boolean,
    val multiVoiceEnabled: Boolean,
    val enginePackage: String,
    val voiceName: String,
    val localeTag: String,
    val speechRate: Float,
    val pitch: Float,
    val includeCover: Boolean,
    val coverOverrideUri: String?,
    val coverPath: String?,
    val bookTitle: String,
    val bookAuthor: String,
    val album: String,
    val narrator: String,
    val year: String,
    val genre: String
)

data class ExportRunLedger(
    val runId: String,
    val rootRunId: String,
    val parentRunId: String? = null,
    val retryAttemptNumber: Int = 0,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val isActive: Boolean,
    val sourceTitle: String,
    val sourceKey: ExportDraftSourceKey? = null,
    val bookFileKey: String,
    val isDirectPath: Boolean,
    val coverPath: String? = null,
    val outputTreeUri: String,
    val actualFolderUri: String? = null,
    val outputFolderName: String,
    val provenance: SourceProvenanceSnapshot,
    val selectedChapters: List<ExportChapterRequest>,
    val targetChapterIndices: List<Int>,
    val priorSucceededCount: Int = 0,
    val chapterResults: List<ChapterExportResult>,
    val syncMapCommitted: Boolean = false,
    val syncMapError: String? = null,
    val outcomeKind: ExportRunOutcomeKind = ExportRunOutcomeKind.ACTIVE,
    val headline: String = "",
    val subheadline: String = ""
) {
    /** An old failure is recoverable in this wizard only for its original selected root. */
    fun matchesRecoveryDestination(selectedFolderUri: String): Boolean =
        selectedFolderUri.isNotBlank() && outputTreeUri == selectedFolderUri

    val counts: ChapterCounts
        get() = ExportRunSummaryReducer.computeCounts(chapterResults)

    val failedChapters: List<ChapterExportResult>
        get() = chapterResults.filter { it.status == ChapterExportStatus.FAILED }

    val skippedChapters: List<ChapterExportResult>
        get() = chapterResults.filter { it.status == ChapterExportStatus.SKIPPED_NO_SPEAKABLE_TEXT }

    val notAttemptedChapters: List<ChapterExportResult>
        get() = chapterResults.filter { it.status == ChapterExportStatus.NOT_ATTEMPTED }

    val cancelledChapters: List<ChapterExportResult>
        get() = chapterResults.filter { it.status == ChapterExportStatus.CANCELLED }

    val succeededChapters: List<ChapterExportResult>
        get() = chapterResults.filter { it.status == ChapterExportStatus.SUCCEEDED }

    val remainingChapters: List<ChapterExportResult>
        get() = chapterResults.filter {
            it.status == ChapterExportStatus.NOT_ATTEMPTED || it.status == ChapterExportStatus.CANCELLED
        }

    val failedAndRemainingIndices: List<Int>
        get() = chapterResults
            .filter { it.status.isActionableIncomplete }
            .map { it.chapterIndex }

    val retryableFailedIndices: List<Int>
        get() = failedChapters.map { it.chapterIndex }

    val remainingChapterIndices: List<Int>
        get() = remainingChapters.map { it.chapterIndex }

    val hasAnyFailedOrRemaining: Boolean
        get() = failedChapters.isNotEmpty() || remainingChapters.isNotEmpty()
}

object ExportChapterPlanner {
    fun splitTextIntoSafeTtsChunks(text: String, maxChunkChars: Int = 1400): List<String> {
        val clean = text.trim()
        if (clean.length <= maxChunkChars) return if (clean.isEmpty()) emptyList() else listOf(clean)

        val chunks = mutableListOf<String>()
        val boundary = BreakIterator.getSentenceInstance(Locale.getDefault())
        boundary.setText(clean)
        var start = boundary.first()
        val current = StringBuilder()

        var end = boundary.next()
        while (end != BreakIterator.DONE) {
            val sentence = clean.substring(start, end)
            if (current.length + sentence.length > maxChunkChars && current.isNotEmpty()) {
                chunks.add(current.toString().trim())
                current.clear()
            }
            if (sentence.length > maxChunkChars) {
                if (current.isNotEmpty()) {
                    chunks.add(current.toString().trim())
                    current.clear()
                }
                var offset = 0
                while (offset < sentence.length) {
                    var sliceEnd = (offset + maxChunkChars).coerceAtMost(sentence.length)
                    if (sliceEnd < sentence.length) {
                        val spaceBack = sentence.lastIndexOf(' ', sliceEnd - 1)
                        if (spaceBack > offset + (maxChunkChars / 2)) sliceEnd = spaceBack + 1
                    }
                    chunks.add(sentence.substring(offset, sliceEnd).trim())
                    offset = sliceEnd
                }
            } else {
                current.append(sentence)
            }
            start = end
            end = boundary.next()
        }
        if (current.isNotBlank()) chunks.add(current.toString().trim())
        return chunks.filter { it.isNotBlank() }
    }

    fun formatChapterFileName(chapterIndex: Int, exportTitle: String, originalTitle: String): String {
        val fileOrderNum = (chapterIndex + 1).coerceAtLeast(1)
        val safeTitle = sanitizeExportFileName(exportTitle.ifBlank { originalTitle })
        val prefix = String.format(Locale.US, "%03d", fileOrderNum)
        return "$prefix - $safeTitle.mp3"
    }

    fun sanitizeExportFileName(name: String): String =
        sanitizePlannedExportName(name)

    fun buildSentencePlan(
        chapterReq: ExportChapterRequest,
        sentences: List<ReaderSentence>,
        mappingRules: List<MappingRule>,
        config: ExportBatchConfig,
        wantSentenceSync: Boolean,
        speakerLookup: (ReaderSentence) -> SpeakerSpec?
    ): ChapterExecutionPlan {
        val targetFileName = formatChapterFileName(chapterReq.index, chapterReq.exportTitle, chapterReq.originalTitle)
        val planned = mutableListOf<PlannedChunk>()
        val requiredIds = mutableListOf<ChunkId>()
        var seq = 0

        sentences.forEach { sentence ->
            val subChunks = splitTextIntoSafeTtsChunks(sentence.text, maxChunkChars = 1400)
            val speaker = speakerLookup(sentence)
            subChunks.forEachIndexed { subIdx, subText ->
                val cleanRaw = subText.trim()
                val spoken = SpokenTextBuilder.build(
                    display = cleanRaw,
                    rules = mappingRules,
                    buildMap = false,
                    sanitize = false
                ).text.trim()
                val chunkId = ChunkId(
                    chapterIndex = chapterReq.index,
                    sentenceIndex = sentence.globalIndex,
                    subChunkIndex = subIdx
                )
                val requiresAudio = spoken.isNotBlank() && hasSpeakableCharacters(spoken)
                val pkg = speaker?.enginePackage?.ifBlank { config.enginePackage } ?: config.enginePackage
                val voice = speaker?.voiceName?.ifBlank { config.voiceName } ?: config.voiceName
                val locale = speaker?.localeTag?.ifBlank { config.localeTag } ?: config.localeTag
                val rate = ((speaker?.rateOffset ?: 1.0f) * config.speechRate).coerceIn(0.5f, 3.0f)
                val pitch = ((speaker?.pitchOffset ?: 1.0f) * config.pitch).coerceIn(0.5f, 2.0f)
                val explicitEngine = speaker != null &&
                    speaker.enginePackage.isNotBlank() &&
                    speaker.enginePackage != config.enginePackage
                val explicitVoice = speaker != null && speaker.voiceName.isNotBlank()
                planned.add(
                    PlannedChunk(
                        chunkId = chunkId,
                        sequenceNumber = seq++,
                        rawDisplayText = cleanRaw,
                        spokenText = spoken,
                        sentenceIndex = sentence.globalIndex,
                        paragraphIndex = sentence.paragraphIndex,
                        speakerName = speaker?.speakerName,
                        enginePackage = pkg,
                        voiceName = voice,
                        localeTag = locale,
                        speechRate = rate,
                        pitch = pitch,
                        isExplicitEngineAssignment = explicitEngine,
                        isExplicitVoiceAssignment = explicitVoice,
                        requiresAudio = requiresAudio
                    )
                )
                if (requiresAudio) requiredIds.add(chunkId)
            }
        }

        return ChapterExecutionPlan(
            chapterRequest = chapterReq,
            targetFileName = targetFileName,
            chunks = planned,
            requiredChunkIds = requiredIds,
            sentences = sentences,
            wantSentenceSync = wantSentenceSync,
            isPlainTextScratchpad = chapterReq.plainTextOverride != null
        )
    }

    fun buildPlainTextPlan(
        chapterReq: ExportChapterRequest,
        rawText: String,
        mappingRules: List<MappingRule>,
        config: ExportBatchConfig
    ): ChapterExecutionPlan {
        val targetFileName = formatChapterFileName(chapterReq.index, chapterReq.exportTitle, chapterReq.originalTitle)
        val rawChunks = splitTextIntoSafeTtsChunks(rawText, maxChunkChars = 1500)
        val planned = mutableListOf<PlannedChunk>()
        val requiredIds = mutableListOf<ChunkId>()
        rawChunks.forEachIndexed { chunkIdx, chunkText ->
            val spoken = SpokenTextBuilder.build(
                display = chunkText,
                rules = mappingRules,
                buildMap = false,
                sanitize = false
            ).text.trim()
            val chunkId = ChunkId(
                chapterIndex = chapterReq.index,
                sentenceIndex = 0,
                subChunkIndex = chunkIdx
            )
            val requiresAudio = spoken.isNotBlank() && hasSpeakableCharacters(spoken)
            planned.add(
                PlannedChunk(
                    chunkId = chunkId,
                    sequenceNumber = chunkIdx,
                    rawDisplayText = chunkText,
                    spokenText = spoken,
                    sentenceIndex = 0,
                    paragraphIndex = 0,
                    speakerName = null,
                    enginePackage = config.enginePackage,
                    voiceName = config.voiceName,
                    localeTag = config.localeTag,
                    speechRate = config.speechRate.coerceIn(0.5f, 3.0f),
                    pitch = config.pitch.coerceIn(0.5f, 2.0f),
                    isExplicitEngineAssignment = false,
                    isExplicitVoiceAssignment = false,
                    requiresAudio = requiresAudio
                )
            )
            if (requiresAudio) requiredIds.add(chunkId)
        }
        return ChapterExecutionPlan(
            chapterRequest = chapterReq,
            targetFileName = targetFileName,
            chunks = planned,
            requiredChunkIds = requiredIds,
            sentences = emptyList(),
            wantSentenceSync = false,
            isPlainTextScratchpad = chapterReq.plainTextOverride != null
        )
    }

    fun hasSpeakableCharacters(text: String): Boolean =
        text.any { it.isLetterOrDigit() }

    data class SpeakerSpec(
        val speakerName: String,
        val enginePackage: String,
        val voiceName: String,
        val localeTag: String,
        val rateOffset: Float,
        val pitchOffset: Float
    )
}

object ExportProvenanceHasher {
    fun buildSnapshot(
        config: ExportBatchConfig,
        chapters: List<ExportChapterRequest>,
        rules: List<PronunciationRuleEntity>
    ): SourceProvenanceSnapshot {
        val stableId = config.sourceKey?.stableId ?: config.bookFileKey
        return SourceProvenanceSnapshot(
            sourceKeyStableId = stableId,
            bookFileKey = config.bookFileKey,
            isDirectPath = config.isDirectPath,
            chapterSignatureHash = computeChapterSignature(chapters),
            rulesHash = computeRulesHash(rules),
            syncWithEpub = config.m4aMetadata.syncWithEpub,
            multiVoiceEnabled = config.multiVoiceEnabled,
            enginePackage = config.enginePackage,
            voiceName = config.voiceName,
            localeTag = config.localeTag,
            speechRate = config.speechRate,
            pitch = config.pitch,
            includeCover = config.m4aMetadata.includeCover,
            coverOverrideUri = config.m4aMetadata.coverOverrideUri,
            coverPath = config.coverPath,
            bookTitle = config.m4aMetadata.title.ifBlank { config.sourceTitle },
            bookAuthor = config.m4aMetadata.author.ifBlank { "Unknown Author" },
            album = config.m4aMetadata.album,
            narrator = config.m4aMetadata.narrator.ifBlank { "LexiVoice TTS" },
            year = config.m4aMetadata.year,
            genre = config.m4aMetadata.genre
        )
    }

    fun computeChapterSignature(chapters: List<ExportChapterRequest>): String {
        val payload = JSONArray().apply {
            chapters.forEach { ch ->
                put(
                    JSONObject().apply {
                        put("index", ch.index)
                        put("originalTitle", ch.originalTitle)
                        put("exportTitle", ch.exportTitle)
                        put("href", ch.href)
                        put("hrefs", JSONArray(ch.hrefs))
                        put("wordCount", ch.wordCount)
                    }
                )
            }
        }.toString()
        return sha256(payload)
    }

    fun computeRulesHash(rules: List<PronunciationRuleEntity>): String {
        val payload = JSONArray().apply {
            rules.filter { it.isEnabled && it.applyToAudio }
                .sortedWith(compareBy({ it.scope.name }, { it.bookId ?: -1L }, { it.id }))
                .forEach { r ->
                    put(
                        JSONObject().apply {
                            put("find", r.findText)
                            put("replace", r.replaceWith)
                            put("scope", r.scope.name)
                            put("bookId", r.bookId ?: -1L)
                            put("case", r.matchCase)
                            put("word", r.wholeWordOnly)
                        }
                    )
                }
        }.toString()
        return sha256(payload)
    }

    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

object ExportRunSummaryReducer {

    fun deduplicateAndValidateSelection(chapters: List<ExportChapterRequest>): List<ExportChapterRequest> {
        val seenIndices = HashSet<Int>()
        val seenPrimaryKeys = HashSet<String>()
        val out = ArrayList<ExportChapterRequest>(chapters.size)
        for (ch in chapters) {
            if (!seenIndices.add(ch.index)) continue
            val normalizedHrefs = (if (ch.hrefs.isNotEmpty()) ch.hrefs else listOf(ch.href))
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
            val primaryKey = if (ch.plainTextOverride != null) {
                "plain:${ch.index}:${ch.exportTitle}"
            } else {
                "href:${ch.index}:${normalizedHrefs.joinToString("|")}"
            }
            if (!seenPrimaryKeys.add(primaryKey)) continue
            out.add(ch.copy(hrefs = normalizedHrefs.ifEmpty { listOf(ch.href) }))
        }
        return out
    }

    fun initialResultsForSelection(
        chapters: List<ExportChapterRequest>,
        priorResultsByIndex: Map<Int, ChapterExportResult> = emptyMap()
    ): List<ChapterExportResult> = chapters.mapIndexed { ordinal, req ->
        val prior = priorResultsByIndex[req.index]
        if (prior != null && prior.status.isTerminalSuccessOrSkipped) {
            prior.copy(
                chapterNumber1Based = ordinal + 1,
                exportTitle = req.exportTitle,
                originalTitle = req.originalTitle
            )
        } else {
            ChapterExportResult(
                chapterIndex = req.index,
                chapterNumber1Based = ordinal + 1,
                originalTitle = req.originalTitle,
                exportTitle = req.exportTitle,
                href = req.href,
                hrefs = req.hrefs,
                status = ChapterExportStatus.NOT_ATTEMPTED
            )
        }
    }

    fun computeCounts(results: List<ChapterExportResult>): ChapterCounts {
        var succeeded = 0
        var failed = 0
        var skipped = 0
        var cancelled = 0
        var notAttempted = 0
        var active = 0
        for (r in results) {
            when (r.status) {
                ChapterExportStatus.SUCCEEDED -> succeeded++
                ChapterExportStatus.FAILED -> failed++
                ChapterExportStatus.SKIPPED_NO_SPEAKABLE_TEXT -> skipped++
                ChapterExportStatus.CANCELLED -> cancelled++
                ChapterExportStatus.NOT_ATTEMPTED -> notAttempted++
                ChapterExportStatus.ACTIVE -> active++
            }
        }
        return ChapterCounts(
            selected = results.size,
            succeeded = succeeded,
            failed = failed,
            skipped = skipped,
            cancelled = cancelled,
            notAttempted = notAttempted,
            active = active
        )
    }

    fun reduce(
        ledger: ExportRunLedger,
        cancelledRun: Boolean = false,
        interruptedRun: Boolean = false
    ): ExportRunLedger {
        val normalizedResults = normalizeResults(ledger.selectedChapters, ledger.chapterResults, interruptedRun, cancelledRun)
        val counts = computeCounts(normalizedResults)
        require(counts.invariantHolds) {
            "Chapter accounting invariant violated: selected=${counts.selected}, accounted=${counts.totalAccounted}"
        }

        val effectiveRemaining = counts.notAttempted + counts.cancelled
        val outcomeKind = when {
            interruptedRun -> ExportRunOutcomeKind.INTERRUPTED
            cancelledRun -> ExportRunOutcomeKind.CANCELLED
            counts.active > 0 -> ExportRunOutcomeKind.ACTIVE
            counts.failed == 0 && effectiveRemaining == 0 && counts.skipped == 0 && ledger.syncMapError == null ->
                ExportRunOutcomeKind.COMPLETED_ALL
            counts.failed == 0 && effectiveRemaining == 0 && counts.skipped > 0 && ledger.syncMapError == null ->
                ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED
            else -> ExportRunOutcomeKind.INCOMPLETE_FAILED
        }

        val headline = formatHeadline(
            outcomeKind = outcomeKind,
            counts = counts,
            syncMapError = ledger.syncMapError
        )
        val subheadline = formatSubheadline(
            ledger = ledger.copy(chapterResults = normalizedResults, outcomeKind = outcomeKind),
            counts = counts
        )

        return ledger.copy(
            chapterResults = normalizedResults,
            outcomeKind = outcomeKind,
            headline = headline,
            subheadline = subheadline
        )
    }

    private fun normalizeResults(
        selected: List<ExportChapterRequest>,
        current: List<ChapterExportResult>,
        interruptedRun: Boolean,
        cancelledRun: Boolean
    ): List<ChapterExportResult> {
        val byIndex = current.associateBy { it.chapterIndex }
        return selected.mapIndexed { ordinal, req ->
            val existing = byIndex[req.index]
            val result = existing ?: ChapterExportResult(
                chapterIndex = req.index,
                chapterNumber1Based = ordinal + 1,
                originalTitle = req.originalTitle,
                exportTitle = req.exportTitle,
                href = req.href,
                hrefs = req.hrefs,
                status = ChapterExportStatus.NOT_ATTEMPTED
            )
            when {
                result.status == ChapterExportStatus.ACTIVE && interruptedRun -> result.copy(
                    status = ChapterExportStatus.NOT_ATTEMPTED,
                    failureStage = FailureStage.CANCELLED,
                    failureCode = FailureCode.INTERRUPTED_PROCESS,
                    failureReason = ExportFailureMessages.humanReadableReason(
                        FailureStage.CANCELLED,
                        FailureCode.INTERRUPTED_PROCESS
                    ),
                    isRetriable = true
                )
                result.status == ChapterExportStatus.ACTIVE && cancelledRun -> result.copy(
                    status = ChapterExportStatus.CANCELLED,
                    failureStage = FailureStage.CANCELLED,
                    failureCode = FailureCode.USER_CANCELLED,
                    failureReason = ExportFailureMessages.humanReadableReason(
                        FailureStage.CANCELLED,
                        FailureCode.USER_CANCELLED
                    ),
                    isRetriable = true
                )
                else -> result.copy(chapterNumber1Based = ordinal + 1)
            }
        }
    }

    fun formatHeadline(
        outcomeKind: ExportRunOutcomeKind,
        counts: ChapterCounts,
        syncMapError: String? = null
    ): String {
        val n = counts.selected
        val done = counts.succeeded
        val failed = counts.failed
        val skipped = counts.skipped
        val remaining = counts.notAttempted + counts.cancelled

        return when (outcomeKind) {
            ExportRunOutcomeKind.ACTIVE ->
                "Exporting: $done/$n completed"
            ExportRunOutcomeKind.COMPLETED_ALL ->
                "Export complete: $done/$n"
            ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED ->
                "Export complete · $done/$n completed · $skipped skipped (no speakable text)"
            ExportRunOutcomeKind.CANCELLED -> buildString {
                append("Export cancelled: $done/$n completed")
                if (failed > 0) append(" · $failed failed")
                if (remaining > 0) append(" · $remaining not attempted")
                if (skipped > 0) append(" · $skipped skipped (no speakable text)")
            }
            ExportRunOutcomeKind.INTERRUPTED -> buildString {
                append("Export interrupted: $done/$n completed")
                if (failed > 0) append(" · $failed failed")
                if (remaining > 0) append(" · $remaining not attempted")
                if (skipped > 0) append(" · $skipped skipped (no speakable text)")
            }
            ExportRunOutcomeKind.INCOMPLETE_FAILED -> buildString {
                append("Export incomplete: $done/$n completed")
                if (failed > 0) append(" · $failed failed")
                if (remaining > 0) append(" · $remaining not attempted")
                if (skipped > 0) append(" · $skipped skipped (no speakable text)")
                if (failed == 0 && remaining == 0 && !syncMapError.isNullOrBlank()) {
                    append(" · sync map failed")
                }
            }
        }
    }

    private fun formatSubheadline(ledger: ExportRunLedger, counts: ChapterCounts): String {
        val parts = mutableListOf<String>()
        if (ledger.retryAttemptNumber > 0 && ledger.priorSucceededCount > 0) {
            parts.add("Includes ${ledger.priorSucceededCount} prior verified chapter(s)")
        }
        val firstFailure = ledger.chapterResults.firstOrNull { it.status == ChapterExportStatus.FAILED }
        if (firstFailure?.failureReason != null) {
            parts.add("${firstFailure.exportTitle}: ${firstFailure.failureReason}")
        } else if (!ledger.syncMapError.isNullOrBlank()) {
            parts.add(ledger.syncMapError)
        } else if (counts.selected == counts.succeeded && counts.selected > 0) {
            parts.add("All selected chapters verified in ${ledger.outputFolderName}")
        }
        return parts.joinToString(" · ")
    }
}
