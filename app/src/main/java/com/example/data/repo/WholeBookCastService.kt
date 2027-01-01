package com.example.data.repo

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.LexiVoiceApplication
import com.example.MainActivity
import com.example.R
import com.example.data.db.BookEntity
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs "Analyse characters in book" as a foreground service.
 *
 * A whole-book scan reads and analyses every chapter twice, which on a long novel is
 * minutes of work and on a very long one is hours. In a view-model scope it died the moment
 * the reader left the screen, and the process could be killed in the background with
 * nothing to show for it. As a foreground service it holds a partial wake lock for the
 * whole run — no timeout — shows a live progress notification with a Cancel action, and
 * keeps going while the reader is in another screen or another app.
 *
 * The scan itself is untouched: this class only decides where it runs and what the user
 * sees while it does.
 *
 * `stopWithTask="false"` in the manifest means swiping the app out of Recents does not stop
 * it either. Nothing is written until the scan reaches the end, so being killed anyway costs
 * the run and nothing else.
 */
class WholeBookCastService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scanJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var request: Request? = null

    /** What to scan. Small enough to carry in the intent, so no global hand-off is needed. */
    private data class Request(
        val bookId: Long,
        val fileKey: String,
        val isDirectPath: Boolean,
        val bookTitle: String,
        val forceReanalyze: Boolean
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "LexiVoice::CharacterScanWakeLock"
        )
        observeProgress()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val next = intent.toRequest()
                if (next == null) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                request = next
                // Foreground immediately: Android gives a started service a few seconds to
                // post this before it kills the process.
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(WholeBookCastStateHolder.state.value, next.bookTitle)
                )
                startScan(next)
            }

            ACTION_CANCEL -> {
                scanJob?.cancel()
                WholeBookCastStateHolder.cancel()
                showFinished(
                    title = "Analysis cancelled",
                    text = "The previous cast and chapter scripts are unchanged."
                )
                finish()
            }
        }
        return START_NOT_STICKY
    }

    private fun startScan(next: Request) {
        scanJob?.cancel()
        val job = serviceScope.launch {
            // Held for as long as the scan runs, with no timeout. A 5,000-chapter book can
            // take hours, and any deadline would just be an arbitrary failure point in the
            // middle of a run the reader was told would finish. Android releases a wake
            // lock when the process dies, so a crash cannot leave the device awake.
            wakeLock?.let { lock -> if (!lock.isHeld) lock.acquire() }
            try {
                val app = application as LexiVoiceApplication
                val tts = TtsStateHolder.state.value
                val voices = tts.allMultiEngineVoices.ifEmpty { tts.availableVoices }
                val outcome = app.characterVoiceRepository.analyzeWholeBook(
                    bookId = next.bookId,
                    fileKey = next.fileKey,
                    isDirectPath = next.isDirectPath,
                    bookTitle = next.bookTitle,
                    availableLocalVoices = voices,
                    localeTag = tts.selectedLocaleTag,
                    forceReanalyze = next.forceReanalyze
                )
                when (outcome) {
                    is WholeBookCastOutcome.Completed -> {
                        if (!outcome.upToDate) {
                            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
                        }
                        showFinished(
                            title = if (outcome.upToDate) "Already analysed" else "Cast ready",
                            text = "${outcome.characters} characters in ${outcome.chapters} chapters" +
                                if (outcome.candidates > 0) {
                                    " · ${outcome.candidates} to review"
                                } else {
                                    ""
                                }
                        )
                    }

                    is WholeBookCastOutcome.Failed -> showFinished(
                        title = "Analysis stopped",
                        text = outcome.message
                    )

                    WholeBookCastOutcome.Cancelled -> showFinished(
                        title = "Analysis cancelled",
                        text = "The previous cast and chapter scripts are unchanged."
                    )
                }
            } finally {
                wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
                finish()
            }
        }
        WholeBookCastStateHolder.attach(job)
        scanJob = job
    }

    /** Mirrors the scan state into the notification, one update per chapter at most. */
    private fun observeProgress() {
        serviceScope.launch {
            var lastPhase = ""
            var lastDone = -1
            WholeBookCastStateHolder.state.collect { state ->
                if (!state.isRunning) return@collect
                if (state.phaseLabel == lastPhase && state.chaptersDone == lastDone) return@collect
                lastPhase = state.phaseLabel
                lastDone = state.chaptersDone
                val manager = getSystemService(NotificationManager::class.java) ?: return@collect
                manager.notify(
                    NOTIFICATION_ID,
                    buildNotification(state, request?.bookTitle.orEmpty())
                )
            }
        }
    }

    private fun buildNotification(state: WholeBookCastState, fallbackTitle: String): Notification {
        val text = buildString {
            append(state.bookTitle.ifBlank { fallbackTitle }.ifBlank { "This book" })
            if (state.phaseLabel.isNotBlank()) {
                append(" · ")
                append(state.phaseLabel)
            }
            if (state.chaptersTotal > 0) {
                append(" · ")
                append(state.progressLabel)
            }
        }
        val builder = NotificationCompat.Builder(this, LexiVoiceApplication.CHANNEL_CHARACTER_SCAN)
            .setSmallIcon(R.drawable.ic_notification_lexivoice)
            .setContentTitle("Finding the characters")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent())
            .addAction(0, "Cancel", cancelIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)

        val fraction = state.fraction
        if (fraction != null) {
            builder.setProgress(1000, (fraction * 1000f).toInt().coerceIn(0, 1000), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun showFinished(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID)
        val notification = NotificationCompat.Builder(this, LexiVoiceApplication.CHANNEL_CHARACTER_SCAN)
            .setSmallIcon(R.drawable.ic_notification_lexivoice)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_DONE_ID, notification)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        601,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun cancelIntent(): PendingIntent = PendingIntent.getService(
        this,
        602,
        Intent(this, WholeBookCastService::class.java).setAction(ACTION_CANCEL),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scanJob?.cancel()
        wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
        serviceScope.cancel()
        // If the system took the service away mid-scan, the UI must stop claiming it is
        // still running. Nothing was written, so the previous result stands.
        if (WholeBookCastStateHolder.state.value.isRunning) {
            WholeBookCastStateHolder.cancel()
        }
        super.onDestroy()
    }

    private fun Intent.toRequest(): Request? {
        val bookId = getLongExtra(EXTRA_BOOK_ID, -1L)
        val fileKey = getStringExtra(EXTRA_FILE_KEY).orEmpty()
        if (bookId <= 0L || fileKey.isBlank()) return null
        return Request(
            bookId = bookId,
            fileKey = fileKey,
            isDirectPath = getBooleanExtra(EXTRA_IS_DIRECT_PATH, false),
            bookTitle = getStringExtra(EXTRA_TITLE).orEmpty(),
            forceReanalyze = getBooleanExtra(EXTRA_FORCE, false)
        )
    }

    companion object {
        private const val NOTIFICATION_ID = 4501
        private const val NOTIFICATION_DONE_ID = 4502

        private const val ACTION_START = "com.example.data.repo.CHARACTER_SCAN_START"
        private const val ACTION_CANCEL = "com.example.data.repo.CHARACTER_SCAN_CANCEL"
        private const val EXTRA_BOOK_ID = "bookId"
        private const val EXTRA_FILE_KEY = "fileKey"
        private const val EXTRA_IS_DIRECT_PATH = "isDirectPath"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_FORCE = "force"

        /**
         * Starts the scan in the background. A second request while one is running is
         * ignored, because two scans writing the same book would race at the save.
         */
        fun start(context: Context, book: BookEntity, forceReanalyze: Boolean = false) {
            if (WholeBookCastStateHolder.isRunning) return
            val intent = Intent(context, WholeBookCastService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_BOOK_ID, book.id)
                .putExtra(EXTRA_FILE_KEY, book.fileKey)
                .putExtra(EXTRA_IS_DIRECT_PATH, book.isDirectPath)
                .putExtra(EXTRA_TITLE, book.title)
                .putExtra(EXTRA_FORCE, forceReanalyze)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Cancels a running scan. Safe to call when nothing is running. */
        fun cancel(context: Context) {
            if (!WholeBookCastStateHolder.isRunning) return
            context.startService(
                Intent(context, WholeBookCastService::class.java).setAction(ACTION_CANCEL)
            )
        }
    }
}
