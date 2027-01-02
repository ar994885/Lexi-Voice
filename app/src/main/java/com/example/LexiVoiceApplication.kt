package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import com.example.data.db.LexiDatabase
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.AudiobookRepository
import com.example.data.repo.BackupSyncRepository
import com.example.data.repo.CharacterVoiceRepository
import com.example.data.repo.LibraryRepository
import com.example.data.repo.PronunciationRepository
import com.example.epub.ChapterIndexMigrator
import com.example.library.FolderSyncWorker
import com.example.overlay.FloatingOverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class LexiVoiceApplication : Application(), Configuration.Provider, ImageLoaderFactory {

    /**
     * Work that must outlive the screen that started it. Today that is the edited-book
     * export: it used to run in the screen's own `rememberCoroutineScope`, so navigating
     * away cancelled it mid-write — a partial file, no record, and nothing said.
     *
     * Main.immediate because the jobs write Compose state as they progress; the actual
     * file work inside them switches to IO itself.
     */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * How many of this app's Activities are started right now.
     *
     * The overlay's "am I in front?" flag used to be driven by MainActivity's own lifecycle.
     * ExportChaptersActivity is a second Activity: when it comes forward MainActivity gets
     * ON_STOP, the flag went false while the user was still inside LexiVoice, and the system
     * bubble was drawn over the wizard (Phase 13, bug 2). Counting here makes it a process
     * fact, and any Activity added later inherits it as long as it calls [activityStarted]
     * and [activityStopped].
     */
    private var startedActivities: Int = 0

    @Synchronized
    fun activityStarted() {
        startedActivities++
        FloatingOverlayController.setAppActive(true)
    }

    @Synchronized
    fun activityStopped() {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities == 0) FloatingOverlayController.setAppActive(false)
    }

    /**
     * The edited-book export in flight, if any. Held here rather than in the wizard
     * because the wizard's own flag dies with its composition: without this, leaving the
     * screen mid-export and coming back let a second export start into the same
     * destination.
     */
    @Volatile
    var editedBookExportJob: Job? = null

    /**
     * App-scoped state machine for the single in-process edited EPUB export and its
     * post-write validation lifecycle.
     */
    val editedBookExportCoordinator: com.example.export.EditedBookExportCoordinator by lazy {
        com.example.export.EditedBookExportCoordinator(appScope)
    }

    /**
     * Single process-lifetime observer for active and terminal export states across
     * MP3 audio export and edited EPUB export.
     */
    val sessionExportObserver: com.example.export.SessionExportObserver by lazy {
        com.example.export.SessionExportObserver(
            scope = appScope,
            audioStateFlow = com.example.export.ExportStateHolder.state,
            epubStateFlow = editedBookExportCoordinator.state
        )
    }

    val database: LexiDatabase by lazy { LexiDatabase.getInstance(this) }
    val preferencesRepository: PreferencesRepository by lazy { PreferencesRepository(this) }
    val mediaIdentityCoordinator: com.example.data.repo.MediaIdentityCoordinator by lazy {
        com.example.data.repo.MediaIdentityCoordinator(database)
    }
    val libraryRepository: LibraryRepository by lazy {
        LibraryRepository(
            context = this,
            bookDao = database.bookDao(),
            folderDao = database.folderDao(),
            identityCoordinator = mediaIdentityCoordinator,
            mediaAliasDao = database.mediaAliasDao(),
            folderScopeDao = database.folderScopeDao(),
            uriGrantDao = database.uriGrantDao()
        )
    }
    val audiobookRepository: AudiobookRepository by lazy {
        AudiobookRepository(
            context = this,
            audiobookDao = database.audiobookDao(),
            folderDao = database.folderDao(),
            preferencesRepository = preferencesRepository,
            libraryRepository = libraryRepository,
            identityCoordinator = mediaIdentityCoordinator,
            folderScopeDao = database.folderScopeDao(),
            uriGrantDao = database.uriGrantDao()
        )
    }
    val backupSyncRepository: BackupSyncRepository by lazy {
        BackupSyncRepository(
            context = this,
            database = database,
            preferencesRepository = preferencesRepository
        )
    }
    val pronunciationRepository: PronunciationRepository by lazy {
        PronunciationRepository(
            dao = database.pronunciationRuleDao(),
            onDataChanged = { backupSyncRepository.scheduleAutoMirror() }
        )
    }

    /**
     * The per-book cast and the per-chapter speaker scripts. Offline only: the engine that
     * fills them is plain Kotlin, and every voice it assigns comes from an engine already
     * installed on the phone.
     */
    val characterVoiceRepository: CharacterVoiceRepository by lazy {
        CharacterVoiceRepository(
            dao = database.characterVoiceDao(),
            context = this,
            // A whole-book save is one transaction; without the database it could only be
            // a sequence of writes that a failure part-way would leave half-done.
            database = database
        )
    }

    /**
     * LexiVoice is offline-first by design, but it is no longer offline-only: the
     * app declares INTERNET and REQUEST_INSTALL_PACKAGES because of two features
     * the reader has to ask for.
     *
     *   - The in-app updater (data/update/UpdateChecker.kt) reads
     *     api.github.com and downloads a release asset.
     *   - The optional EPUBCheck engine (export/EpubCheckRunner.kt) downloads its
     *     modules from unpkg.com or cdn.jsdelivr.net the first time a reader asks
     *     for a conformance check, and keeps them in filesDir afterwards.
     *
     * Nothing else opens a socket. In particular no cover, font or stylesheet is
     * ever fetched over the network: this ImageLoader still enforces that at
     * request level, so a cover href that happens to be an http(s) URL inside an
     * imported EPUB fails fast with a clear error rather than attempting a request
     * the reader never asked for.
     *
     * Note: Coil 2.7.0 declares OkHttp as an api dependency of coil-base, so
     * OkHttp cannot be excluded from the graph without replacing Coil itself.
     * R8 removes the parts that are never reached; the remaining bytes are the
     * price of the library. Moving to Coil 3 (where the network layer is a
     * separate artifact) would remove it entirely.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components {
                add(LocalOnlyImageInterceptor())
            }
            .crossfade(true)
            .build()

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(Log.INFO)
            .build()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        FloatingOverlayController.attachPreferences(preferencesRepository)
        runCatching {
            val store = com.example.export.ExportRunStore.getInstance(this)
            val reconciled = store.reconcileInterruptedRunsOnStartup()
            val pendingIds = store.journalEntries.value.map { it.txId }.toSet()
            com.example.export.SessionExportHistory.hydrateFromLedgers(reconciled)
            if (pendingIds.isNotEmpty()) appScope.launch {
                val recovered = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    store.reconcileStartupTransactions(com.example.export.AndroidSafFolderGateway(this@LexiVoiceApplication), pendingIds)
                }
                recovered.filterNot { it.isActive }.forEach {
                    com.example.export.SessionExportHistory.attachRunLedger(it.runId, it)
                }
            }
        }
        sessionExportObserver.start()
        appScope.launch {
            runCatching {
                val onboarding = preferencesRepository.getOnboardingStateOnce()
                val existingUserData = onboarding.completedVersion >= com.example.data.prefs.ONBOARDING_SCHEMA_VERSION ||
                    hasExistingUserData()
                if (com.example.data.prefs.shouldRunStartupBackgroundSync(onboarding, existingUserData)) {
                    FolderSyncWorker.schedulePeriodic(this@LexiVoiceApplication)
                }
                val autoBackup = preferencesRepository.getAutoBackupStateOnce()
                com.example.backup.AutoBackupWorker.reconcileSchedule(this@LexiVoiceApplication, autoBackup)
            }
        }
        // Post-open idempotent B1–B3 backfill (mirrors DataStore export folders into
        // folder_scopes + uri_grants and backfills provable canonical keys/aliases).
        appScope.launch {
            runCatching {
                val report = mediaIdentityCoordinator.runPostOpenBackfill(preferencesRepository)
                Log.i(
                    TAG,
                    "media identity backfill: books=${report.booksBackfilled}, " +
                        "audiobooks=${report.audiobooksBackfilled}, " +
                        "scopes=${report.folderScopesBackfilled}, " +
                        "exports=${report.exportFoldersMirrored}, " +
                        "aliases=${report.aliasesBackfilled}"
                )
            }.onFailure { Log.w(TAG, "media identity backfill failed", it) }
        }
        // One-time, and only once: chapters are now one entry per real chapter instead of one per
        // spine document, so every stored chapter index — reading position, bookmarks, cast
        // scripts, audiobook sync maps — has to be translated before a book is opened again.
        // It records a version when it finishes, so every later start is a single preference read.
        appScope.launch {
            runCatching {
                val report = ChapterIndexMigrator(
                    context = this@LexiVoiceApplication,
                    database = database,
                    preferencesRepository = preferencesRepository,
                    audiobookRepository = audiobookRepository
                ).migrateIfNeeded()
                Log.i(
                    TAG,
                    "chapter index migration: ${report.booksMigrated} migrated, " +
                        "${report.booksSkipped} already current, " +
                        "${report.booksUnreadable} unreadable, " +
                        "${report.audiobooksRemapped} sync maps remapped, " +
                        "${report.audiobooksUnlinked} audiobooks unlinked"
                )
            }.onFailure { Log.w(TAG, "chapter index migration failed", it) }
        }
    }

    /**
     * True when this install already holds genuine user-authored or user-configured data.
     * Excludes startup migration flags and Downloads files staged by the debug EPUB seeder.
     */
    suspend fun hasExistingUserData(): Boolean {
        if (preferencesRepository.hasExistingUserPreferenceSignals()) return true
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            database.bookDao().getAllBooksOnce().isNotEmpty() ||
                database.audiobookDao().getAllAudiobooksOnce().isNotEmpty() ||
                database.bookmarkDao().getAllBookmarksOnce().isNotEmpty() ||
                database.pronunciationRuleDao().getAllRulesOnce().isNotEmpty() ||
                database.shelfDao().getAllShelvesOnce().isNotEmpty() ||
                database.folderScopeDao().getAllScopesOnce().isNotEmpty()
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return

            val ttsChannel = NotificationChannel(
                CHANNEL_TTS_PLAYBACK,
                getString(R.string.notification_channel_tts),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent media controls for text-to-speech playback"
                setShowBadge(false)
            }

            val exportChannel = NotificationChannel(
                CHANNEL_AUDIO_EXPORT,
                getString(R.string.notification_channel_export),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Real-time progress notifications for MP3 audiobook export"
                setShowBadge(false)
            }

            val m4bChannel = NotificationChannel(
                CHANNEL_M4B_PLAYBACK,
                getString(R.string.notification_channel_m4b),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background playback controls for M4B audiobooks"
                setShowBadge(false)
            }

            // The floating overlay is a foreground service so it survives while
            // the user is in other apps; this channel carries its persistent,
            // minimal-importance notification.
            val overlayChannel = NotificationChannel(
                CHANNEL_OVERLAY,
                getString(R.string.notification_channel_overlay),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Keeps the floating reader overlay available over other apps"
                setShowBadge(false)
            }

            // A whole-book character scan is long enough that it has to survive the
            // reader leaving the app, so it runs as a foreground service and reports
            // here. LOW: visible with a progress bar, silent.
            val castScanChannel = NotificationChannel(
                CHANNEL_CHARACTER_SCAN,
                getString(R.string.notification_channel_cast_scan),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Progress of the whole-book character analysis"
                setShowBadge(false)
            }

            manager.createNotificationChannel(ttsChannel)
            manager.createNotificationChannel(exportChannel)
            manager.createNotificationChannel(m4bChannel)
            manager.createNotificationChannel(overlayChannel)
            manager.createNotificationChannel(castScanChannel)
        }
    }

    companion object {
        private const val TAG = "LexiVoiceApp"

        const val CHANNEL_TTS_PLAYBACK = "lexivoice_tts_playback"
        const val CHANNEL_AUDIO_EXPORT = "lexivoice_audio_export"
        const val CHANNEL_M4B_PLAYBACK = "lexivoice_m4b_playback"
        const val CHANNEL_OVERLAY = "lexivoice_overlay"
        const val CHANNEL_CHARACTER_SCAN = "lexivoice_character_scan"
    }
}

/**
 * Rejects any image request that is not backed by a local source.
 *
 * Decorative and cover images in LexiVoice are always a File, a content:// or
 * resource Uri, a resource id, a Drawable or a Bitmap. A String is accepted only
 * when it is not an http(s) URL.
 */
private class LocalOnlyImageInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val isLocal = when (val data = request.data) {
            is java.io.File, is android.graphics.Bitmap, is android.graphics.drawable.Drawable -> true
            is android.net.Uri -> !data.toString().startsWith("http", ignoreCase = true)
            is Int -> true
            is String -> !data.startsWith("http://", ignoreCase = true) &&
                !data.startsWith("https://", ignoreCase = true)
            else -> false
        }
        if (!isLocal) {
            // Positional arguments: Coil declares drawable as nullable, and this
            // avoids depending on the parameter names of a library constructor.
            return ErrorResult(
                null,
                request,
                IllegalArgumentException(
                    "LexiVoice loads images from local sources only; refusing " +
                        request.data?.javaClass?.simpleName
                )
            )
        }
        return chain.proceed(request)
    }
}
