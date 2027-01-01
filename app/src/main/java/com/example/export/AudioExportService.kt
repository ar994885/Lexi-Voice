package com.example.export

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.LexiVoiceApplication
import com.example.MainActivity
import com.example.R
import com.example.attribution.ChapterScriptSupport
import com.example.data.db.BookCharacterEntity
import com.example.epub.ReaderSentence
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.SentenceSpeakerAssignment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class AudioExportService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var exportJob: Job? = null
    private var activeDriver: AndroidExportTtsDriver? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var isCancelledFlag = false

    @Volatile
    private var timedOutFlag = false

    private val pauseSignal = MutableStateFlow(false)

    @Volatile
    private var activeRunId: String? = null

    @Volatile
    private var activeStartId: Int = -1

    private val serviceLock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LexiVoice::AudioExportWakeLock")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_EXPORT -> {
                val requestedRunId = intent.getStringExtra(EXTRA_RUN_ID)?.takeIf { it.isNotBlank() }
                if (requestedRunId == null) {
                    if (exportJob?.isActive != true && activeRunId == null) {
                        stopSelfResult(startId)
                    }
                    return START_NOT_STICKY
                }
                val config = ExportStateHolder.consumeReservedConfig(requestedRunId)
                if (config == null) {
                    if (exportJob?.isActive != true && activeRunId == null) {
                        stopSelfResult(startId)
                    }
                    return START_NOT_STICKY
                }
                val canStart = synchronized(serviceLock) {
                    if (exportJob?.isActive == true || activeRunId != null) {
                        false
                    } else {
                        activeRunId = config.runId
                        activeStartId = startId
                        isCancelledFlag = false
                        timedOutFlag = false
                        pauseSignal.value = false
                        true
                    }
                }
                if (!canStart) {
                    return START_NOT_STICKY
                }
                val totalDisplay = config.retryContext?.fullSelectedChapters?.size
                    ?.takeIf { it > 0 } ?: config.chapters.size
                startForeground(
                    NOTIFICATION_ID,
                    buildDualProgressNotification(
                        chapterTitle = "Initializing speech engine...",
                        chapterPercent = 0,
                        currentChapterNum = 0,
                        totalChapters = totalDisplay,
                        batchPercent = 0
                    )
                )
                startExportPipeline(config, ownedStartId = startId)
            }

            ACTION_PAUSE_EXPORT -> {
                val runId = activeRunId ?: return START_NOT_STICKY
                pauseSignal.value = true
                wakeLock?.let { if (it.isHeld) it.release() }
                ExportStateHolder.updateForRun(runId) {
                    it.copy(isPaused = true)
                }
                refreshProgressNotification()
            }

            ACTION_RESUME_EXPORT -> {
                val runId = activeRunId ?: return START_NOT_STICKY
                pauseSignal.value = false
                ExportStateHolder.updateForRun(runId) { it.copy(isPaused = false) }
                wakeLock?.let { if (!it.isHeld) it.acquire(4 * 60 * 60 * 1000L) }
                refreshProgressNotification()
            }

            ACTION_CANCEL_EXPORT -> {
                val runId: String?
                val ownedStart: Int
                val jobActive: Boolean
                synchronized(serviceLock) {
                    runId = activeRunId
                    ownedStart = activeStartId
                    isCancelledFlag = true
                    jobActive = exportJob?.isActive == true
                    exportJob?.cancel()
                }
                if (runId != null) {
                    ExportStateHolder.updateForRun(runId) {
                        it.copy(
                            isRunning = false,
                            isCancelled = true,
                            isPaused = false,
                            currentChapterTitle = "Export cancelled"
                        )
                    }
                }
                if (!jobActive) {
                    if (runId != null) {
                        synchronized(serviceLock) {
                            if (activeRunId == runId && activeStartId == ownedStart) {
                                activeRunId = null
                                activeStartId = -1
                            }
                        }
                        ExportStateHolder.releaseReservation(runId)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    if (ownedStart > 0) stopSelfResult(ownedStart) else stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun awaitUnpaused() {
        if (!pauseSignal.value) return
        pauseSignal.first { !it }
    }

    private fun startExportPipeline(rawConfig: ExportBatchConfig, ownedStartId: Int) {
        val config = rawConfig.normalizedForRun(rawConfig.runId)
        val runId = config.runId
        val runStore = ExportRunStore.getInstance(applicationContext)

        exportJob = serviceScope.launch {
            var workDir: File? = null
            var completedCleanly = false
            val driver = AndroidExportTtsDriver(applicationContext)
            activeDriver = driver

            try {
                val app = applicationContext as LexiVoiceApplication
                wakeLock?.let { if (!it.isHeld) it.acquire(4 * 60 * 60 * 1000L) }
                workDir = File(cacheDir, "export_${runId.take(8)}_${System.currentTimeMillis()}").apply { mkdirs() }

                val runner = AudioExportPipelineRunner(
                    context = applicationContext,
                    ttsDriver = driver,
                    safGateway = AndroidSafFolderGateway(applicationContext),
                    runStore = runStore,
                    rulesLoader = { cfg ->
                        val matchedBookId = if (cfg.bookFileKey.isNotBlank()) {
                            app.libraryRepository.getBookByFileKey(cfg.bookFileKey)?.id
                        } else null
                        val rules = app.pronunciationRepository.getEnabledRulesForPlayback(matchedBookId)
                        matchedBookId to rules
                    },
                    speakerLookupFactory = { bookId, chapterIndex, sentences, multiVoiceEnabled ->
                        if (!multiVoiceEnabled || bookId == null) {
                            { null }
                        } else {
                            val expectedHash = ChapterScriptSupport.computeChapterContentFingerprint(sentences)
                            val legacyHash = ChapterScriptSupport.computeLegacyChapterFingerprint(sentences)
                            val assignments: Map<Int, SentenceSpeakerAssignment> =
                                app.characterVoiceRepository.getSavedChapterScriptOrNull(
                                    bookId = bookId,
                                    chapterIndex = chapterIndex,
                                    expectedContentHash = expectedHash,
                                    expectedLegacyContentHash = legacyHash
                                )?.assignments.orEmpty()
                            val castByName: Map<String, BookCharacterEntity> =
                                app.characterVoiceRepository.getCharactersForBook(bookId)
                                    .associateBy { it.canonicalName.lowercase(Locale.ROOT) }
                            val narrator = castByName[CharacterVoiceCatalog.NARRATOR_NAME.lowercase(Locale.ROOT)]
                            { sentence: ReaderSentence ->
                                if (castByName.isEmpty()) {
                                    null
                                } else {
                                    val wanted = assignments[sentence.globalIndex]?.speakerName
                                        ?.trim()?.lowercase(Locale.ROOT).orEmpty()
                                    val entity = castByName[wanted] ?: narrator
                                    entity?.let {
                                        ExportChapterPlanner.SpeakerSpec(
                                            speakerName = it.canonicalName,
                                            enginePackage = it.localEnginePackage,
                                            voiceName = it.localVoiceName,
                                            localeTag = it.localLocaleTag,
                                            rateOffset = it.rateOffset,
                                            pitchOffset = it.pitchOffset
                                        )
                                    }
                                }
                            }
                        }
                    },
                    coverResolver = { cfg -> resolveCoverArtBytes(cfg) },
                    folderRegistrar = { folderUri, syncMap ->
                        app.audiobookRepository.registerExportedMp3Folder(
                            folderUri = folderUri,
                            isDirectPath = false,
                            syncMap = syncMap
                        )
                    }
                )

                var finalLedger = runner.execute(
                    rawConfig = config,
                    workDir = workDir,
                    isCancelled = { isCancelledFlag },
                    awaitUnpaused = { awaitUnpaused() },
                    onStateUpdate = { nextState ->
                        val stateWithPause = nextState.copy(isPaused = pauseSignal.value && nextState.isRunning)
                        val updated = ExportStateHolder.updateForRun(runId) { stateWithPause }
                        if (updated && stateWithPause.isRunning) {
                            val manager = getSystemService(NotificationManager::class.java)
                            manager?.notify(
                                NOTIFICATION_ID,
                                buildDualProgressNotification(
                                    chapterTitle = stateWithPause.currentChapterTitle,
                                    chapterPercent = stateWithPause.currentChapterProgressPercent,
                                    currentChapterNum = stateWithPause.currentChapterNumber,
                                    totalChapters = stateWithPause.totalChapters,
                                    batchPercent = stateWithPause.batchProgressPercent,
                                    paused = stateWithPause.isPaused
                                )
                            )
                        }
                    }
                )

                if (timedOutFlag) {
                    val interrupted = ExportRunSummaryReducer.reduce(
                        finalLedger.copy(isActive = false, updatedAtMs = System.currentTimeMillis()),
                        interruptedRun = true
                    )
                    runStore.upsertLedger(interrupted)
                    finalLedger = interrupted
                    val verifiedUris = interrupted.succeededChapters.mapNotNull { it.fileUri }
                    ExportStateHolder.updateForRun(runId) {
                        it.copy(
                            isRunning = false,
                            isCompleted = false,
                            isCancelled = false,
                            isPaused = false,
                            errorMessage = "Export stopped: Android's background time limit was reached. Use Export remaining chapters to finish.",
                            savedChaptersCount = interrupted.counts.succeeded,
                            exportedFilesCount = interrupted.counts.succeeded,
                            savedArtifactUris = verifiedUris,
                            currentChapterTitle = "Export interrupted",
                            runLedger = interrupted
                        )
                    }
                    showCompletionNotification(
                        title = "Export Interrupted",
                        text = buildNotificationBody(interrupted)
                    )
                    return@launch
                }

                when (finalLedger.outcomeKind) {
                    ExportRunOutcomeKind.COMPLETED_ALL,
                    ExportRunOutcomeKind.COMPLETED_WITH_SKIPPED -> {
                        completedCleanly = true
                        showCompletionNotification(
                            title = finalLedger.headline,
                            text = buildNotificationBody(finalLedger)
                        )
                    }
                    ExportRunOutcomeKind.INCOMPLETE_FAILED,
                    ExportRunOutcomeKind.INTERRUPTED -> {
                        showCompletionNotification(
                            title = if (finalLedger.counts.succeeded > 0) "Export Incomplete" else "Export Failed",
                            text = buildNotificationBody(finalLedger)
                        )
                    }
                    ExportRunOutcomeKind.CANCELLED,
                    ExportRunOutcomeKind.ACTIVE -> Unit
                }
            } catch (_: CancellationException) {
                if (timedOutFlag) {
                    runStore.findByRunId(runId)?.let { existing ->
                        val interrupted = ExportRunSummaryReducer.reduce(
                            existing.copy(isActive = false, updatedAtMs = System.currentTimeMillis()),
                            interruptedRun = true
                        )
                        runStore.upsertLedger(interrupted)
                        ExportStateHolder.updateForRun(runId) {
                            it.copy(
                                isRunning = false,
                                isCompleted = false,
                                isCancelled = false,
                                isPaused = false,
                                errorMessage = "Export stopped: Android's background time limit was reached. Use Export remaining chapters to finish.",
                                runLedger = interrupted
                            )
                        }
                        showCompletionNotification(
                            title = "Export Interrupted",
                            text = buildNotificationBody(interrupted)
                        )
                    }
                }
            } catch (e: StaleRetryPlanException) {
                val reason = e.message ?: "Retry selection changed. Open Recent exports."
                ExportStateHolder.updateForRun(runId) {
                    it.copy(
                        isRunning = false, isCompleted = false, isPaused = false,
                        errorMessage = reason, runLedger = null
                    )
                }
                showCompletionNotification(title = "Refresh retry selection", text = reason)
            } catch (e: Exception) {
                val existing = runStore.findByRunId(runId)
                val friendlyError = if (StoragePreflight.isOutOfSpaceError(e)) {
                    "Not enough storage space to finish the audio export. Free up storage and try again."
                } else {
                    e.message ?: "Export failed"
                }
                val updatedLedger = existing?.let { cur ->
                    val failedChapters = cur.chapterResults.map { res ->
                        if (res.status == ChapterExportStatus.ACTIVE || res.status == ChapterExportStatus.NOT_ATTEMPTED) {
                            res.copy(
                                status = ChapterExportStatus.FAILED,
                                failureStage = FailureStage.ENGINE_INIT,
                                failureCode = if (StoragePreflight.isOutOfSpaceError(e)) FailureCode.LOW_STORAGE else FailureCode.UNKNOWN,
                                failureReason = friendlyError,
                                isRetriable = true,
                                attemptsOnChapter = res.attemptsOnChapter + 1
                            )
                        } else res
                    }
                    ExportRunSummaryReducer.reduce(
                        cur.copy(isActive = false, updatedAtMs = System.currentTimeMillis(), chapterResults = failedChapters)
                    ).also { runStore.upsertLedger(it) }
                }
                ExportStateHolder.updateForRun(runId) {
                    it.copy(
                        isRunning = false,
                        isCompleted = false,
                        isPaused = false,
                        errorMessage = updatedLedger?.headline ?: friendlyError,
                        runLedger = updatedLedger ?: it.runLedger
                    )
                }
                showCompletionNotification(
                    title = "Export Failed",
                    text = updatedLedger?.let { buildNotificationBody(it) } ?: friendlyError
                )
            } finally {
                workDir?.deleteRecursively()
                val ownsService = synchronized(serviceLock) {
                    val owns = activeRunId == runId && activeStartId == ownedStartId
                    if (owns) {
                        activeDriver = null
                        wakeLock?.let { if (it.isHeld) it.release() }
                        activeRunId = null
                        activeStartId = -1
                    }
                    owns
                }
                runCatching { runBlocking { driver.shutdown() } }
                ExportStateHolder.releaseReservation(runId)
                if (ownsService) {
                    stopForeground(if (completedCleanly) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
                    stopSelfResult(ownedStartId)
                }
            }
        }
    }

    private fun buildNotificationBody(ledger: ExportRunLedger): String {
        return buildString {
            append(ledger.headline)
            if (ledger.subheadline.isNotBlank()) {
                append(" · ")
                append(ledger.subheadline)
            } else if (ledger.outputFolderName.isNotBlank()) {
                append(" · ")
                append(ledger.outputFolderName)
            }
        }
    }

    private fun resolveCoverArtBytes(config: ExportBatchConfig): Pair<ByteArray?, String?> {
        if (!config.m4aMetadata.includeCover) return null to null

        val overrideUri = config.m4aMetadata.coverOverrideUri
        if (!overrideUri.isNullOrBlank()) {
            val bytes = runCatching {
                contentResolver.openInputStream(Uri.parse(overrideUri))?.use { input ->
                    val raw = input.readBytes()
                    if (raw.isEmpty()) return@use null
                    normalizeToJpeg(raw)
                }
            }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                throw IllegalStateException(
                    "Chosen custom cover image could not be read. Re-select it, or switch to the book's cover or no cover."
                )
            }
            val coversDir = File(filesDir, "covers").apply { mkdirs() }
            val savedFile = File(coversDir, "custom_cover_${System.currentTimeMillis()}.jpg")
            FileOutputStream(savedFile).use { it.write(bytes) }
            return bytes to savedFile.absolutePath
        }

        val epubCover = config.coverPath?.let { path ->
            runCatching { File(path).takeIf { it.exists() }?.readBytes() }.getOrNull()
        }
        return normalizeToJpeg(epubCover) to config.coverPath
    }

    private fun normalizeToJpeg(raw: ByteArray?): ByteArray? {
        if (raw == null || raw.isEmpty()) return null
        return runCatching {
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
            val maxDim = 800
            val scale = minOf(1f, maxDim.toFloat() / maxOf(bmp.width, bmp.height).coerceAtLeast(1))
            val scaled = if (scale < 0.99f) {
                Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bmp
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            out.toByteArray()
        }.getOrDefault(raw)
    }

    private fun refreshProgressNotification() {
        val state = ExportStateHolder.state.value
        if (!state.isRunning) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            NOTIFICATION_ID,
            buildDualProgressNotification(
                chapterTitle = state.currentChapterTitle,
                chapterPercent = state.currentChapterProgressPercent,
                currentChapterNum = state.currentChapterNumber,
                totalChapters = state.totalChapters,
                batchPercent = state.batchProgressPercent,
                paused = state.isPaused
            )
        )
    }

    private fun buildDualProgressNotification(
        chapterTitle: String,
        chapterPercent: Int,
        currentChapterNum: Int,
        totalChapters: Int,
        batchPercent: Int,
        paused: Boolean = false
    ): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            99,
            Intent(this, AudioExportService::class.java).setAction(ACTION_CANCEL_EXPORT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseOrResumeIntent = PendingIntent.getService(
            this,
            98,
            Intent(this, AudioExportService::class.java)
                .setAction(if (paused) ACTION_RESUME_EXPORT else ACTION_PAUSE_EXPORT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).putExtra(EXTRA_OPEN_RECENT_EXPORTS, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val remoteViews = RemoteViews(packageName, R.layout.notification_export_progress).apply {
            setTextViewText(R.id.tv_current_chapter, chapterTitle)
            setTextViewText(R.id.tv_chapter_percent, "$chapterPercent%")
            setProgressBar(R.id.pb_chapter_progress, 100, chapterPercent.coerceIn(0, 100), false)
            setTextViewText(R.id.tv_batch_status, "Chapter $currentChapterNum of $totalChapters")
            setProgressBar(R.id.pb_batch_progress, 100, batchPercent.coerceIn(0, 100), false)
            setOnClickPendingIntent(R.id.btn_pause_export, pauseOrResumeIntent)
            setTextViewText(
                R.id.btn_pause_export,
                getString(if (paused) R.string.resume else R.string.pause)
            )
            setOnClickPendingIntent(R.id.btn_cancel_export, cancelIntent)
        }

        return NotificationCompat.Builder(this, LexiVoiceApplication.CHANNEL_AUDIO_EXPORT)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Exporting Audio: $chapterTitle")
            .setContentText("Chapter $currentChapterNum of $totalChapters ($chapterPercent%)")
            .setCustomContentView(remoteViews)
            .setCustomBigContentView(remoteViews)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun showCompletionNotification(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val openRecentIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java).putExtra(EXTRA_OPEN_RECENT_EXPORTS, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, LexiVoiceApplication.CHANNEL_AUDIO_EXPORT)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openRecentIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_COMPLETE_ID, notif)
    }

    override fun onDestroy() {
        exportJob?.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onTimeout(startId: Int) {
        Log.w(TAG, "Audio export reached the foreground service time limit; stopping cleanly")
        val runId: String?
        val ownedStart: Int
        val jobActive: Boolean
        synchronized(serviceLock) {
            runId = activeRunId
            ownedStart = activeStartId
            isCancelledFlag = true
            timedOutFlag = true
            jobActive = exportJob?.isActive == true
            exportJob?.cancel()
        }
        if (runId != null && !jobActive) {
            val runStore = ExportRunStore.getInstance(applicationContext)
            val interrupted = runStore.findByRunId(runId)?.let { cur ->
                ExportRunSummaryReducer.reduce(
                    cur.copy(isActive = false, updatedAtMs = System.currentTimeMillis()),
                    interruptedRun = true
                ).also { runStore.upsertLedger(it) }
            }
            ExportStateHolder.updateForRun(runId) {
                it.copy(
                    isRunning = false,
                    isCompleted = false,
                    isCancelled = false,
                    isPaused = false,
                    errorMessage = "Export stopped: Android's background time limit was reached. Use Export remaining chapters to finish.",
                    runLedger = interrupted ?: it.runLedger
                )
            }
            synchronized(serviceLock) {
                if (activeRunId == runId && activeStartId == ownedStart) {
                    activeRunId = null
                    activeStartId = -1
                }
            }
            ExportStateHolder.releaseReservation(runId)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
        }
    }

    companion object {
        private const val TAG = "AudioExportService"
        private const val NOTIFICATION_ID = 4201
        private const val NOTIFICATION_COMPLETE_ID = 4202
        private const val EXTRA_RUN_ID = "com.example.export.EXTRA_RUN_ID"
        const val EXTRA_OPEN_RECENT_EXPORTS = "com.example.export.EXTRA_OPEN_RECENT_EXPORTS"

        const val ACTION_START_EXPORT = "com.example.export.START"
        const val ACTION_CANCEL_EXPORT = "com.example.export.CANCEL"
        const val ACTION_PAUSE_EXPORT = "com.example.export.PAUSE"
        const val ACTION_RESUME_EXPORT = "com.example.export.RESUME"

        fun startExport(context: Context, config: ExportBatchConfig): ExportReservationResult {
            config.retryContext?.let { retry ->
                ExportRetryPlanner.staleContextReason(retry, ExportRunStore.getInstance(context).ledgers.value)
                    ?.let { return ExportReservationResult.RejectedInvalid(it) }
            }
            val reservation = ExportStateHolder.tryReserveRun(config)
            if (reservation is ExportReservationResult.Accepted) {
                val intent = Intent(context, AudioExportService::class.java)
                    .setAction(ACTION_START_EXPORT)
                    .putExtra(EXTRA_RUN_ID, reservation.config.runId)
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (t: Throwable) {
                    ExportStateHolder.releaseReservation(reservation.config.runId)
                    throw t
                }
            }
            return reservation
        }

        fun cancelExport(context: Context) {
            val intent = Intent(context, AudioExportService::class.java).setAction(ACTION_CANCEL_EXPORT)
            context.startService(intent)
        }

        fun pauseExport(context: Context) {
            val intent = Intent(context, AudioExportService::class.java).setAction(ACTION_PAUSE_EXPORT)
            context.startService(intent)
        }

        fun resumeExport(context: Context) {
            val intent = Intent(context, AudioExportService::class.java).setAction(ACTION_RESUME_EXPORT)
            context.startService(intent)
        }
    }
}
