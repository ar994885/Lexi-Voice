package com.example.export

import android.content.Context
import com.example.audiobook.BookSyncMap
import com.example.audiobook.SyncAlignmentSerializer
import com.example.audiobook.SyncMapChapterEntry
import com.example.data.db.PronunciationRuleEntity
import com.example.epub.EpubChapterSummary
import com.example.epub.EpubParser
import com.example.epub.ReaderSentence
import com.example.tts.MappingRule
import com.example.tts.PronunciationProcessor
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Unified, production export pipeline runner shared by [AudioExportService] and E8 integration tests.
 *
 * Implements the full E1–E7 reliability contract:
 * - Bounded sequential per-chapter EPUB loading via single opened [EpubParser.ExportZipSession]
 * - Ordered per-chapter [ChapterExecutionPlan] from [ExportChapterPlanner]
 * - Isolated per-attempt TTS synthesis via [SynthesisAttemptRunner] (never falls back on failed cast)
 * - Strict WAV validation, streaming Jump3r encode, frame verification, streaming cover tagging, and full decode verify
 * - Atomic paired `(MP3 + sync_map.json)` SAF commit via [SafTransactionCoordinator] with rollback
 * - Total per-chapter accounting in [ExportRunLedger] persisted via [ExportRunStore]
 */
class AudioExportPipelineRunner(
    private val context: Context,
    private val ttsDriver: ExportTtsDriver,
    private val safGateway: SafFolderGateway,
    private val runStore: ExportRunStore,
    private val epubSessionOpener: (Context, String, Boolean) -> EpubParser.OpenExportSessionResult =
        { ctx, key, direct -> EpubParser.openExportZipSession(ctx, key, direct) },
    private val rulesLoader: suspend (ExportBatchConfig) -> Pair<Long?, List<PronunciationRuleEntity>>,
    private val speakerLookupFactory: suspend (
        bookId: Long?,
        chapterIndex: Int,
        sentences: List<ReaderSentence>,
        multiVoiceEnabled: Boolean
    ) -> ((ReaderSentence) -> ExportChapterPlanner.SpeakerSpec?),
    private val coverResolver: (ExportBatchConfig) -> Pair<ByteArray?, String?>,
    private val folderRegistrar: suspend (folderUri: String, syncMap: BookSyncMap) -> Unit,
    private val storagePreflightAll: (List<ExportChapterRequest>, ExportBatchConfig, Boolean) -> PreflightVerdict = { chapters, cfg, wantSync ->
        StoragePreflight.preflightAudioExport(
            context = context,
            chapters = chapters,
            speechRate = cfg.speechRate,
            includeCover = cfg.m4aMetadata.includeCover,
            includeSyncMap = wantSync,
            outputTreeUri = cfg.outputTreeUri
        )
    },
    private val storagePreflightRemaining: (List<ExportChapterRequest>, ExportBatchConfig, Boolean) -> PreflightVerdict = { chapters, cfg, wantSync ->
        StoragePreflight.preflightAudioChapter(
            context = context,
            currentAndRemainingChapters = chapters,
            speechRate = cfg.speechRate,
            includeCover = cfg.m4aMetadata.includeCover,
            includeSyncMap = wantSync,
            outputTreeUri = cfg.outputTreeUri
        )
    },
    private val attemptTimeoutMs: Long = 90_000L,
    private val maxRetries: Int = 2,
    private val retryBackoffsMs: List<Long> = listOf(500L, 1500L),
    private val delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }
) {
    suspend fun execute(
        rawConfig: ExportBatchConfig,
        workDir: File,
        isCancelled: () -> Boolean,
        awaitUnpaused: suspend () -> Unit,
        onStateUpdate: (ExportProgressState) -> Unit
    ): ExportRunLedger {
        val config = rawConfig.normalizedForRun(rawConfig.runId)
        val runId = config.runId
        val retryCtx = config.retryContext
        // Also cover service/observer entry points carrying a delayed, stale plan.
        retryCtx?.let {
            ExportRetryPlanner.staleContextReason(it, runStore.ledgers.value)
                ?.let { reason -> throw StaleRetryPlanException(reason) }
        }

        val deduplicatedTargets = ExportRunSummaryReducer.deduplicateAndValidateSelection(config.chapters)
        val fullSelection = if (retryCtx != null && retryCtx.fullSelectedChapters.isNotEmpty()) {
            ExportRunSummaryReducer.deduplicateAndValidateSelection(retryCtx.fullSelectedChapters)
        } else {
            deduplicatedTargets
        }
        val targetIndexSet = deduplicatedTargets.map { it.index }.toSet()
        val priorVerifiedMap = retryCtx?.priorResultsByIndex.orEmpty()
            .filterValues { it.status.isTerminalSuccessOrSkipped && it.chapterIndex !in targetIndexSet }

        val bookTitle = config.m4aMetadata.title.ifBlank { config.sourceTitle }
        val bookAuthor = config.m4aMetadata.author.ifBlank { "Unknown Author" }
        val bookFolderName = ExportChapterPlanner.sanitizeExportFileName(bookTitle)
        val plannedFolderLabel = "${config.outputFolderName}/$bookFolderName"
        val wantSentenceSync = config.bookFileKey.isNotBlank() && config.m4aMetadata.syncWithEpub

        val (matchedBookId, activeRules) = rulesLoader(config)
        val mappingRules: List<MappingRule> = PronunciationProcessor.mappingRulesFor(activeRules, matchedBookId)
        val provenance = ExportProvenanceHasher.buildSnapshot(config, fullSelection, activeRules)

        val nowMs = System.currentTimeMillis()
        var ledger = ExportRunSummaryReducer.reduce(
            ExportRunLedger(
                runId = runId,
                rootRunId = retryCtx?.rootRunId ?: runId,
                parentRunId = retryCtx?.parentRunId,
                retryAttemptNumber = retryCtx?.retryAttemptNumber ?: 0,
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
                isActive = true,
                sourceTitle = config.sourceTitle,
                sourceKey = config.sourceKey,
                bookFileKey = config.bookFileKey,
                isDirectPath = config.isDirectPath,
                coverPath = config.coverPath,
                outputTreeUri = config.outputTreeUri,
                actualFolderUri = null,
                outputFolderName = plannedFolderLabel,
                provenance = provenance,
                selectedChapters = fullSelection,
                targetChapterIndices = deduplicatedTargets.map { it.index },
                priorSucceededCount = priorVerifiedMap.values.count { it.status == ChapterExportStatus.SUCCEEDED },
                chapterResults = ExportRunSummaryReducer.initialResultsForSelection(fullSelection, priorVerifiedMap),
                syncMapCommitted = false,
                outcomeKind = ExportRunOutcomeKind.ACTIVE
            )
        )
        runStore.upsertLedger(ledger)

        val resultsByIndex = ledger.chapterResults.associateBy { it.chapterIndex }.toMutableMap()
        var actualFolderUri: String? = null
        var currentSyncMap: BookSyncMap? = null
        var zipSession: EpubParser.ExportZipSession? = null
        var wasCancelled = false

        fun updateLedgerAndEmit(
            currentChapterNumber: Int,
            activeChapterIndex: Int,
            currentChapterTitle: String,
            chapterPercent: Int,
            isActive: Boolean = true,
            cancelled: Boolean = false
        ) {
            val orderedResults = fullSelection.mapNotNull { resultsByIndex[it.index] }
            ledger = ExportRunSummaryReducer.reduce(
                ledger.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    isActive = isActive,
                    actualFolderUri = actualFolderUri,
                    chapterResults = orderedResults
                ),
                cancelledRun = cancelled
            )
            runStore.upsertLedger(ledger)

            val counts = ledger.counts
            val verifiedUris = orderedResults
                .filter { it.status == ChapterExportStatus.SUCCEEDED && !it.fileUri.isNullOrBlank() }
                .mapNotNull { it.fileUri }
            val completedInTotal = counts.succeeded + counts.skipped
            val batchPct = if (counts.selected > 0) {
                (((completedInTotal + (chapterPercent / 100f)) / counts.selected.toFloat()) * 100f)
                    .toInt()
                    .coerceIn(0, 100)
            } else 100

            val isCleanComplete = !isActive && !cancelled &&
                (ledger.outcomeKind == ExportRunOutcomeKind.COMPLETED_ALL ||
                    ledger.outcomeKind == ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED)

            onStateUpdate(
                ExportProgressState(
                    runId = runId,
                    sourceKey = config.sourceKey,
                    isRunning = isActive,
                    isCompleted = isCleanComplete,
                    isCancelled = cancelled,
                    isPaused = false,
                    errorMessage = if (!isActive && !cancelled && !isCleanComplete) ledger.headline else null,
                    currentChapterTitle = currentChapterTitle,
                    currentChapterProgressPercent = chapterPercent,
                    currentChapterNumber = currentChapterNumber,
                    activeChapterIndex = activeChapterIndex,
                    totalChapters = fullSelection.size,
                    requestedChaptersCount = fullSelection.size,
                    batchProgressPercent = if (isCleanComplete) 100 else batchPct,
                    savedChaptersCount = counts.succeeded,
                    exportedFilesCount = counts.succeeded,
                    outputFolderName = plannedFolderLabel,
                    outputFolderUri = actualFolderUri,
                    baseFolderTreeUri = config.outputTreeUri.ifBlank { null },
                    isFolderDestination = true,
                    savedArtifactUris = verifiedUris,
                    m4aCreatedName = null,
                    runLedger = ledger
                )
            )
        }

        fun failRemainingTargets(
            remaining: List<ExportChapterRequest>,
            stage: FailureStage,
            code: FailureCode,
            reason: String
        ) {
            for (ch in remaining) {
                val prev = resultsByIndex[ch.index] ?: continue
                if (!prev.status.isTerminalSuccessOrSkipped) {
                    resultsByIndex[ch.index] = prev.copy(
                        status = ChapterExportStatus.FAILED,
                        failureStage = stage,
                        failureCode = code,
                        failureReason = reason,
                        isRetriable = code != FailureCode.LOW_STORAGE,
                        attemptsOnChapter = prev.attemptsOnChapter + 1
                    )
                }
            }
        }

        try {
            // 1. Initial batch preflight
            when (val preflight = storagePreflightAll(deduplicatedTargets, config, wantSentenceSync)) {
                is PreflightVerdict.Insufficient -> {
                    val first = deduplicatedTargets.firstOrNull()
                    if (first != null) {
                        resultsByIndex[first.index] = resultsByIndex[first.index]!!.copy(
                            status = ChapterExportStatus.FAILED,
                            failureStage = FailureStage.STORAGE_PREFLIGHT,
                            failureCode = FailureCode.LOW_STORAGE,
                            failureReason = preflight.message,
                            isRetriable = true,
                            attemptsOnChapter = 1
                        )
                    }
                    updateLedgerAndEmit(0, -1, "Storage space low", 0, isActive = false)
                    return ledger
                }
                is PreflightVerdict.Proceeding -> Unit
            }

            updateLedgerAndEmit(0, -1, "Initializing speech engine...", 0, isActive = true)

            // 2. Prepare TTS driver
            val driverReady = ttsDriver.prepare(config)
            if (!driverReady) {
                failRemainingTargets(
                    deduplicatedTargets,
                    FailureStage.ENGINE_INIT,
                    FailureCode.ENGINE_INIT_FAILED,
                    "Unable to initialize TextToSpeech engine for export."
                )
                updateLedgerAndEmit(0, -1, "Speech engine unavailable", 0, isActive = false)
                return ledger
            }

            // 3. Prepare SAF destination
            val outputRoot = safGateway.openTreeRoot(config.outputTreeUri)
            if (outputRoot == null) {
                failRemainingTargets(
                    deduplicatedTargets,
                    FailureStage.SAF_WRITE,
                    FailureCode.STORAGE_PERMISSION_DENIED,
                    "Cannot access or write to selected export folder. Re-select the folder and retry."
                )
                updateLedgerAndEmit(0, -1, "Destination unavailable", 0, isActive = false)
                return ledger
            }
            val bookSubfolder = safGateway.findOrCreateSubfolder(outputRoot, bookFolderName)
            if (bookSubfolder == null) {
                failRemainingTargets(
                    deduplicatedTargets,
                    FailureStage.SAF_WRITE,
                    FailureCode.SAF_CREATE_FAILED,
                    "Could not create export folder '$bookFolderName' inside '${config.outputFolderName}'."
                )
                updateLedgerAndEmit(0, -1, "Destination folder error", 0, isActive = false)
                return ledger
            }
            actualFolderUri = bookSubfolder.uriString

            // Complete interrupted storage transactions before reading the canonical map.
            // Loading a pre-recovery map would reintroduce stale timing entries on the next write.
            val recoveryError = runStore.reconcileDestination(safGateway, bookSubfolder)
            if (recoveryError != null) {
                ledger = ledger.copy(syncMapError = recoveryError)
                failRemainingTargets(deduplicatedTargets.take(1), FailureStage.SYNC_MAP_COMMIT,
                    FailureCode.SYNC_MAP_COMMIT_FAILED, recoveryError)
                updateLedgerAndEmit(0, -1, "Export recovery required", 0, isActive = false)
                return ledger
            }
            // A retry may have been prepared before startup recovered a completed chapter.
            // Do not regenerate it using a stale retry plan.
            val staleReason = retryCtx?.let {
                ExportRetryPlanner.staleContextReason(it, runStore.ledgers.value, excludedRunId = runId)
            }
            if (staleReason != null) {
                // No new chapter write has started. Discard only this unexecuted
                // attempt's placeholder ledger, not the recovered parent or audio.
                // Persisting it as a new failure would supersede the now-authoritative
                // recovered ledger and allow the same stale chapters to be retried.
                runStore.removeByRunId(runId)
                throw StaleRetryPlanException(staleReason)
            }

            // 4. Resolve cover art strictly without silent fallback
            val (coverBytes, savedCoverPath) = try {
                coverResolver(config)
            } catch (e: Exception) {
                failRemainingTargets(
                    deduplicatedTargets,
                    FailureStage.PLAN_BUILD,
                    FailureCode.COVER_UNREADABLE,
                    e.message ?: "Selected cover image could not be read."
                )
                updateLedgerAndEmit(0, -1, "Cover image error", 0, isActive = false)
                return ledger
            }

            // 5. Load prior canonical sync_map.json if present (essential for targeted retry merges!)
            val existingMap = safGateway.findFile(bookSubfolder, "sync_map.json")
            currentSyncMap = existingMap?.let { safGateway.readUtf8Text(it) }
                ?.let { runCatching { SyncAlignmentSerializer.decodeBookSyncMap(it) }.getOrNull() }
            if (existingMap != null && currentSyncMap == null) {
                val reason = "Existing sync_map.json is unreadable or invalid. Existing audio and timings were not overwritten."
                ledger = ledger.copy(syncMapError = reason)
                failRemainingTargets(deduplicatedTargets.take(1), FailureStage.SYNC_MAP_COMMIT,
                    FailureCode.SYNC_MAP_COMMIT_FAILED, reason)
                updateLedgerAndEmit(0, -1, "Existing sync map unavailable", 0, isActive = false)
                return ledger
            }

            // 6. Open EPUB archive ONCE for the entire run if any chapter uses an EPUB href
            val needsEpub = deduplicatedTargets.any { it.plainTextOverride == null } && config.bookFileKey.isNotBlank()
            if (needsEpub) {
                when (val opened = epubSessionOpener(context, config.bookFileKey, config.isDirectPath)) {
                    is EpubParser.OpenExportSessionResult.Opened -> {
                        zipSession = opened.session
                    }
                    is EpubParser.OpenExportSessionResult.Failed -> {
                        val nonScratchTargets = deduplicatedTargets.filter { it.plainTextOverride == null }
                        failRemainingTargets(nonScratchTargets, FailureStage.SOURCE_READ, opened.code, opened.reason)
                        updateLedgerAndEmit(0, -1, "Source EPUB unavailable", 0, isActive = false)
                        return ledger
                    }
                }
            }

            val attemptRunner = SynthesisAttemptRunner(
                driver = ttsDriver,
                runId = runId,
                attemptTimeoutMs = attemptTimeoutMs,
                maxRetries = maxRetries,
                retryBackoffsMs = retryBackoffsMs,
                delayFn = delayFn
            )
            val txCoordinator = SafTransactionCoordinator(gateway = safGateway, journal = runStore)

            // 7. Sequential bounded chapter processing loop
            for ((targetOrdinal, chapterReq) in deduplicatedTargets.withIndex()) {
                if (isCancelled()) throw CancellationException("Cancelled by user")
                awaitUnpaused()

                val chapterNum1Based = resultsByIndex[chapterReq.index]?.chapterNumber1Based ?: (targetOrdinal + 1)
                val chapterWorkDir = File(workDir, "ch_${chapterReq.index}").apply { mkdirs() }

                try {
                    val remainingTargets = deduplicatedTargets.drop(targetOrdinal)
                    when (val pre = storagePreflightRemaining(remainingTargets, config, wantSentenceSync)) {
                        is PreflightVerdict.Insufficient -> {
                            val prev = resultsByIndex[chapterReq.index]!!
                            resultsByIndex[chapterReq.index] = prev.copy(
                                status = ChapterExportStatus.FAILED,
                                failureStage = FailureStage.STORAGE_PREFLIGHT,
                                failureCode = FailureCode.LOW_STORAGE,
                                failureReason = pre.message,
                                isRetriable = true,
                                attemptsOnChapter = prev.attemptsOnChapter + 1
                            )
                            break
                        }
                        is PreflightVerdict.Proceeding -> Unit
                    }

                    // Mark active
                    resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                        status = ChapterExportStatus.ACTIVE,
                        failureStage = null,
                        failureCode = null,
                        failureReason = null
                    )
                    updateLedgerAndEmit(
                        currentChapterNumber = chapterNum1Based,
                        activeChapterIndex = chapterReq.index,
                        currentChapterTitle = chapterReq.exportTitle,
                        chapterPercent = 0,
                        isActive = true
                    )

                    // E1: Load single chapter from single-opened EPUB session (never falls back to chapter title!)
                    val plan: ChapterExecutionPlan? = if (chapterReq.plainTextOverride != null) {
                        val plain = chapterReq.plainTextOverride
                        if (!ExportChapterPlanner.hasSpeakableCharacters(plain)) {
                            null
                        } else if (wantSentenceSync) {
                            val parsed = EpubParser.parsePlainTextToChapter(chapterReq.exportTitle, plain)
                            ExportChapterPlanner.buildSentencePlan(
                                chapterReq = chapterReq,
                                sentences = parsed.sentences,
                                mappingRules = mappingRules,
                                config = config,
                                wantSentenceSync = false,
                                speakerLookup = { null }
                            )
                        } else {
                            ExportChapterPlanner.buildPlainTextPlan(
                                chapterReq = chapterReq,
                                rawText = plain,
                                mappingRules = mappingRules,
                                config = config
                            )
                        }
                    } else {
                        val session = zipSession
                        if (session == null) {
                            resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                                status = ChapterExportStatus.FAILED,
                                failureStage = FailureStage.SOURCE_READ,
                                failureCode = FailureCode.SOURCE_FILE_MISSING,
                                failureReason = "EPUB archive session is not open.",
                                isRetriable = true,
                                attemptsOnChapter = resultsByIndex[chapterReq.index]!!.attemptsOnChapter + 1
                            )
                            continue
                        }
                        val summary = EpubChapterSummary(
                            index = chapterReq.index,
                            title = chapterReq.originalTitle,
                            href = chapterReq.href,
                            hrefs = chapterReq.hrefs
                        )
                        when (val load = session.loadChapter(summary, needSentences = wantSentenceSync)) {
                            is EpubParser.ExportChapterLoadResult.Failed -> {
                                resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                                    status = ChapterExportStatus.FAILED,
                                    failureStage = load.stage,
                                    failureCode = load.code,
                                    failureReason = load.reason,
                                    isRetriable = true,
                                    attemptsOnChapter = resultsByIndex[chapterReq.index]!!.attemptsOnChapter + 1
                                )
                                continue
                            }
                            is EpubParser.ExportChapterLoadResult.BlankNoSpeakableText -> {
                                null
                            }
                            is EpubParser.ExportChapterLoadResult.ReadableSentences -> {
                                val speakerLookup = speakerLookupFactory(
                                    matchedBookId,
                                    chapterReq.index,
                                    load.sentences,
                                    config.multiVoiceEnabled
                                )
                                ExportChapterPlanner.buildSentencePlan(
                                    chapterReq = chapterReq,
                                    sentences = load.sentences,
                                    mappingRules = mappingRules,
                                    config = config,
                                    wantSentenceSync = wantSentenceSync,
                                    speakerLookup = speakerLookup
                                )
                            }
                            is EpubParser.ExportChapterLoadResult.ReadablePlainText -> {
                                ExportChapterPlanner.buildPlainTextPlan(
                                    chapterReq = chapterReq,
                                    rawText = load.plainText,
                                    mappingRules = mappingRules,
                                    config = config
                                )
                            }
                        }
                    }

                    if (plan == null || !plan.hasSpeakableContent) {
                        resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                            status = ChapterExportStatus.SKIPPED_NO_SPEAKABLE_TEXT,
                            failureStage = null,
                            failureCode = null,
                            failureReason = "No speakable text in chapter.",
                            isRetriable = false,
                            attemptsOnChapter = resultsByIndex[chapterReq.index]!!.attemptsOnChapter + 1
                        )
                        updateLedgerAndEmit(chapterNum1Based, chapterReq.index, chapterReq.exportTitle, 100, isActive = true)
                        continue
                    }

                    // E2: Synthesize every required chunk with retry & strict ordered verification gate
                    var lastReportedPct = 0
                    val synthOutcome = attemptRunner.executePlan(
                        plan = plan,
                        config = config,
                        workDir = chapterWorkDir,
                        isCancelled = isCancelled,
                        awaitUnpaused = awaitUnpaused,
                        onProgress = { completedChunks, totalChunks ->
                            val pct = if (totalChunks > 0) ((completedChunks * 85) / totalChunks).coerceIn(1, 85) else 85
                            if (pct - lastReportedPct >= 8 || completedChunks == totalChunks) {
                                lastReportedPct = pct
                                val counts = ExportRunSummaryReducer.computeCounts(
                                    fullSelection.mapNotNull { resultsByIndex[it.index] }
                                )
                                val doneTotal = counts.succeeded + counts.skipped
                                val batchPct = if (fullSelection.isNotEmpty()) {
                                    (((doneTotal + (pct / 100f)) / fullSelection.size.toFloat()) * 100f).toInt().coerceIn(0, 99)
                                } else pct
                                val verifiedUris = fullSelection.mapNotNull { resultsByIndex[it.index] }
                                    .filter { it.status == ChapterExportStatus.SUCCEEDED && !it.fileUri.isNullOrBlank() }
                                    .mapNotNull { it.fileUri }
                                onStateUpdate(
                                    ExportProgressState(
                                        runId = runId,
                                        sourceKey = config.sourceKey,
                                        isRunning = true,
                                        currentChapterTitle = chapterReq.exportTitle,
                                        currentChapterProgressPercent = pct,
                                        currentChapterNumber = chapterNum1Based,
                                        activeChapterIndex = chapterReq.index,
                                        totalChapters = fullSelection.size,
                                        requestedChaptersCount = fullSelection.size,
                                        batchProgressPercent = batchPct,
                                        savedChaptersCount = counts.succeeded,
                                        exportedFilesCount = counts.succeeded,
                                        outputFolderName = plannedFolderLabel,
                                        outputFolderUri = actualFolderUri,
                                        baseFolderTreeUri = config.outputTreeUri.ifBlank { null },
                                        isFolderDestination = true,
                                        savedArtifactUris = verifiedUris,
                                        runLedger = ledger
                                    )
                                )
                            }
                        }
                    )

                    if (synthOutcome is ChapterSynthesisOutcome.Failed) {
                        resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                            status = ChapterExportStatus.FAILED,
                            failureStage = synthOutcome.stage,
                            failureCode = synthOutcome.code,
                            failureReason = synthOutcome.reason,
                            failedChunkIndex = synthOutcome.failedChunkIndex,
                            failedChunkCount = synthOutcome.failedChunkCount,
                            totalRequiredChunks = synthOutcome.totalRequiredChunks,
                            retriedChunks = synthOutcome.retriedChunksCount,
                            isRetriable = true,
                            attemptsOnChapter = resultsByIndex[chapterReq.index]!!.attemptsOnChapter + 1
                        )
                        updateLedgerAndEmit(chapterNum1Based, chapterReq.index, chapterReq.exportTitle, 0, isActive = true)
                        continue
                    }

                    synthOutcome as ChapterSynthesisOutcome.Verified

                    // E3: Encode & verify MP3 strictly (post-ID3 MPEG scan + MPGLib full decode + duration check)
                    val tempMp3 = File(chapterWorkDir, plan.targetFileName)
                    val fileOrderNum = (chapterReq.index + 1).coerceAtLeast(1)
                    val encodeOutcome = Mp3AudioEncoder.encodeVerifiedChapter(
                        wavFiles = synthOutcome.wavFiles,
                        outputMp3 = tempMp3,
                        workDir = chapterWorkDir,
                        title = chapterReq.exportTitle,
                        artist = bookAuthor,
                        album = config.m4aMetadata.album.ifBlank { bookTitle },
                        trackNumber = fileOrderNum,
                        bitrateKbps = 96,
                        coverBytes = coverBytes
                    )
                    // Immediately release WAV temp storage right after encoding (E7)
                    synthOutcome.wavFiles.forEach { runCatching { it.delete() } }

                    if (encodeOutcome is Mp3AudioEncoder.ChapterEncodeResult.Failed) {
                        runCatching { tempMp3.delete() }
                        resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                            status = ChapterExportStatus.FAILED,
                            failureStage = encodeOutcome.stage,
                            failureCode = encodeOutcome.code,
                            failureReason = encodeOutcome.reason,
                            totalRequiredChunks = plan.requiredChunkIds.size,
                            retriedChunks = synthOutcome.retriedChunksCount,
                            isRetriable = true,
                            attemptsOnChapter = resultsByIndex[chapterReq.index]!!.attemptsOnChapter + 1
                        )
                        updateLedgerAndEmit(chapterNum1Based, chapterReq.index, chapterReq.exportTitle, 0, isActive = true)
                        if (encodeOutcome.code == FailureCode.LOW_STORAGE) break
                        continue
                    }

                    encodeOutcome as Mp3AudioEncoder.ChapterEncodeResult.Verified

                    // E4: Paired SAF commit (MP3 + canonical sync_map.json with rollback)
                    val commitOutcome = txCoordinator.commitPairedChapter(
                        runId = runId,
                        folder = bookSubfolder,
                        chapterIndex = chapterReq.index,
                        targetMp3Name = plan.targetFileName,
                        verifiedLocalMp3 = encodeOutcome.mp3File,
                        expectedMp3Sha256 = encodeOutcome.sha256
                    ) { finalMp3Name, finalMp3Uri ->
                        val chapterEntry = SyncMapChapterEntry(
                            chapterIndex = chapterReq.index,
                            title = chapterReq.exportTitle,
                            fileName = finalMp3Name,
                            fileUri = finalMp3Uri,
                            durationMs = encodeOutcome.durationMs.coerceAtLeast(100L),
                            isDirectPath = false,
                            sentences = if (wantSentenceSync) synthOutcome.sentenceTimings else emptyList()
                        )
                        SyncAlignmentSerializer.mergeChapterIntoSyncMap(
                            existing = currentSyncMap,
                            newChapter = chapterEntry,
                            bookTitle = bookTitle,
                            author = bookAuthor,
                            narrator = config.m4aMetadata.narrator.ifBlank { "LexiVoice TTS" },
                            year = config.m4aMetadata.year,
                            genre = config.m4aMetadata.genre,
                            coverPath = savedCoverPath ?: config.coverPath,
                            sourceEpubKey = config.bookFileKey.takeIf { it.isNotBlank() && wantSentenceSync },
                            sourceEpubIsDirect = config.isDirectPath
                        )
                    }
                    runCatching { tempMp3.delete() }

                    when (commitOutcome) {
                        is PairedCommitResult.Committed -> {
                            currentSyncMap = commitOutcome.committedSyncMap
                            val dirUri = actualFolderUri ?: bookSubfolder.uriString
                            runCatching {
                                folderRegistrar(dirUri, commitOutcome.committedSyncMap)
                            }
                            ledger = ledger.copy(syncMapCommitted = true, syncMapError = null)
                            resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                                status = ChapterExportStatus.SUCCEEDED,
                                fileName = commitOutcome.mp3FileName,
                                fileUri = commitOutcome.mp3Uri,
                                mp3Sha256 = encodeOutcome.sha256,
                                durationMs = encodeOutcome.durationMs,
                                failureStage = null,
                                failureCode = null,
                                failureReason = null,
                                failedChunkIndex = null,
                                failedChunkCount = 0,
                                totalRequiredChunks = plan.requiredChunkIds.size,
                                retriedChunks = synthOutcome.retriedChunksCount,
                                isRetriable = false,
                                attemptsOnChapter = resultsByIndex[chapterReq.index]!!.attemptsOnChapter + 1
                            )
                            updateLedgerAndEmit(chapterNum1Based, chapterReq.index, chapterReq.exportTitle, 100, isActive = true)
                            if (runStore.journalEntries.value.any { it.folderUri == bookSubfolder.uriString }) {
                                ledger = ledger.copy(syncMapError = "Verified chapter saved; storage recovery cleanup is pending.")
                                break
                            }
                        }
                        is PairedCommitResult.Failed -> {
                            ledger = if (commitOutcome.stage == FailureStage.SYNC_MAP_COMMIT) {
                                ledger.copy(syncMapError = commitOutcome.reason)
                            } else ledger
                            resultsByIndex[chapterReq.index] = resultsByIndex[chapterReq.index]!!.copy(
                                status = ChapterExportStatus.FAILED,
                                failureStage = commitOutcome.stage,
                                failureCode = commitOutcome.code,
                                failureReason = commitOutcome.reason,
                                totalRequiredChunks = plan.requiredChunkIds.size,
                                retriedChunks = synthOutcome.retriedChunksCount,
                                isRetriable = true,
                                attemptsOnChapter = resultsByIndex[chapterReq.index]!!.attemptsOnChapter + 1
                            )
                            updateLedgerAndEmit(chapterNum1Based, chapterReq.index, chapterReq.exportTitle, 0, isActive = true)
                            if (!commitOutcome.rolledBackCleanly || commitOutcome.code == FailureCode.LOW_STORAGE ||
                                commitOutcome.code == FailureCode.STORAGE_PERMISSION_DENIED
                            ) {
                                break
                            }
                        }
                    }
                } finally {
                    chapterWorkDir.deleteRecursively()
                }
            }
        } catch (_: CancellationException) {
            wasCancelled = true
        } finally {
            runCatching { zipSession?.close() }
            runCatching { ttsDriver.shutdown() }
        }

        val finalTitle = when {
            wasCancelled -> "Export cancelled"
            else -> {
                val counts = ExportRunSummaryReducer.computeCounts(fullSelection.mapNotNull { resultsByIndex[it.index] })
                if (counts.failed == 0 && counts.notAttempted == 0 && counts.cancelled == 0 && ledger.syncMapError == null) {
                    "Export complete"
                } else {
                    "Export incomplete"
                }
            }
        }
        updateLedgerAndEmit(
            currentChapterNumber = fullSelection.size,
            activeChapterIndex = -1,
            currentChapterTitle = finalTitle,
            chapterPercent = if (finalTitle == "Export complete") 100 else 0,
            isActive = false,
            cancelled = wasCancelled
        )
        return ledger
    }
}
