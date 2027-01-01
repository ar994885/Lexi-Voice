package com.example.export

import android.content.Context
import com.example.audiobook.SyncMapChapterEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Durable app-private store for MP3 export run ledgers (`MAX_PERSISTED_RUNS = 10`) and
 * active SAF paired-commit transaction journals (E4/E5/E6).
 *
 * Survives activity recreation, navigation, source switches, and process restarts.
 */
class ExportRunStore(
    private val storeDir: File
) : ExportTxJournalSink {

    private val lock = Any()
    private val runsFile = File(storeDir, "export_run_ledgers.json")
    private val journalFile = File(storeDir, "export_tx_journal.json")
    @Volatile var journalLoadError: String? = null
        private set

    private val _ledgers = MutableStateFlow<List<ExportRunLedger>>(emptyList())
    val ledgers: StateFlow<List<ExportRunLedger>> = _ledgers.asStateFlow()

    private val _journalEntries = MutableStateFlow<List<ExportTxJournalEntry>>(emptyList())
    val journalEntries: StateFlow<List<ExportTxJournalEntry>> = _journalEntries.asStateFlow()

    init {
        storeDir.mkdirs()
        reloadFromDisk()
    }

    fun reloadFromDisk() {
        synchronized(lock) {
            val loadedRuns = readRunsLocked()
            val loadedJournal = readJournalLocked()
            _ledgers.value = loadedRuns
            _journalEntries.value = loadedJournal
        }
    }

    /**
     * Marks any previously `isActive == true` run as interrupted on fresh app launch so
     * no orphaned progress spinner or false "running" state survives process death, and
     * active chapters become retryable `NOT_ATTEMPTED`.
     *
     * Reconciles any active transaction journal entries using [SafTransactionCoordinator.reconcileTransaction]
     * if a [SafFolderGateway] is provided; otherwise retains entries in storage without blind discard.
     */
    fun reconcileInterruptedRunsOnStartup(gateway: SafFolderGateway? = null): List<ExportRunLedger> {
        synchronized(lock) {
            val current = _ledgers.value
            var changed = false
            val reconciled = current.map { ledger ->
                if (!ledger.isActive) {
                    ledger
                } else {
                    changed = true
                    ExportRunSummaryReducer.reduce(
                        ledger.copy(isActive = false, updatedAtMs = System.currentTimeMillis()),
                        interruptedRun = ledger.chapterResults.any { !it.status.isTerminalSuccessOrSkipped } || ledger.syncMapError != null
                    )
                }
            }
            if (changed) {
                writeRunsLocked(reconciled)
                _ledgers.value = reconciled
            }
            if (gateway != null) {
                val coordinator = SafTransactionCoordinator(gateway, this)
                val currentJournal = _journalEntries.value.toList()
                for (entry in currentJournal) {
                    coordinator.reconcileTransaction(entry)
                }
            }
            return _ledgers.value
        }
    }

    /** Reconcile only the entries captured at launch; never touch an in-process transaction. */
    fun reconcileStartupTransactions(gateway: SafFolderGateway, transactionIds: Set<String>): List<ExportRunLedger> {
        synchronized(lock) {
            if (journalLoadError == null) {
                val coordinator = SafTransactionCoordinator(gateway, this)
                _journalEntries.value.filter { it.txId in transactionIds }.forEach {
                    coordinator.reconcileTransaction(it)
                }
            }
            return _ledgers.value
        }
    }

    /** A destination with unrecovered writes must not be used for another export. */
    fun reconcileDestination(gateway: SafFolderGateway, folder: SafFolderHandle): String? {
        synchronized(lock) {
            journalLoadError?.let { return it }
            val coordinator = SafTransactionCoordinator(gateway, this)
            for (entry in _journalEntries.value.filter { it.folderUri == folder.uriString }) {
                val result = coordinator.reconcileTransaction(entry, folder)
                if (result is SafTransactionCoordinator.ReconcileResult.NeedsRepair) return result.reason
                if (_journalEntries.value.any { it.txId == entry.txId }) return "Verified export cleanup is pending; no new files were written."
            }
            return null
        }
    }

    override fun recordCommittedChapter(entry: ExportTxJournalEntry, chapter: SyncMapChapterEntry, fileUri: String): Boolean {
        synchronized(lock) {
            val existing = findByRunId(entry.runId) ?: return false
            val old = existing.chapterResults.firstOrNull { it.chapterIndex == entry.chapterIndex } ?: return false
            if (old.status == ChapterExportStatus.SUCCEEDED && old.fileUri == fileUri &&
                old.mp3Sha256 == entry.expectedMp3Sha256 && old.fileName == chapter.fileName) return true
            val replacement = old.copy(
                status = ChapterExportStatus.SUCCEEDED, fileName = chapter.fileName, fileUri = fileUri,
                mp3Sha256 = entry.expectedMp3Sha256, durationMs = chapter.durationMs,
                failureStage = null, failureCode = null, failureReason = null, failedChunkIndex = null,
                failedChunkCount = 0, isRetriable = false,
                attemptsOnChapter = if (old.status == ChapterExportStatus.SUCCEEDED) old.attemptsOnChapter else old.attemptsOnChapter + 1
            )
            val results = existing.chapterResults.map { if (it.chapterIndex == entry.chapterIndex) replacement else it }
            upsertLedger(existing.copy(
                actualFolderUri = entry.folderUri, syncMapCommitted = true, syncMapError = null,
                updatedAtMs = System.currentTimeMillis(),
                outcomeKind = if (results.all { it.status.isTerminalSuccessOrSkipped }) ExportRunOutcomeKind.COMPLETED_ALL else existing.outcomeKind,
                chapterResults = results
            ))
            return true
        }
    }

    override fun recordRecoveryProblem(entry: ExportTxJournalEntry, reason: String) {
        synchronized(lock) {
            val existing = findByRunId(entry.runId) ?: return
            // The active runner publishes its own failure. Startup recovery must make an
            // unresolved file transaction visible in the previous run's chapter ledger.
            if (existing.isActive) return
            upsertLedger(existing.copy(syncMapError = "Recovery required: $reason", updatedAtMs = System.currentTimeMillis(),
                chapterResults = existing.chapterResults.map {
                    if (it.chapterIndex == entry.chapterIndex) it.copy(
                        status = ChapterExportStatus.FAILED,
                        failureStage = FailureStage.SYNC_MAP_COMMIT,
                        failureCode = FailureCode.SYNC_MAP_COMMIT_FAILED,
                        failureReason = "Recovery required: $reason", isRetriable = true
                    ) else it
                }))
        }
    }

    fun upsertLedger(ledger: ExportRunLedger) {
        synchronized(lock) {
            val reduced = ExportRunSummaryReducer.reduce(
                ledger,
                cancelledRun = ledger.outcomeKind == ExportRunOutcomeKind.CANCELLED,
                interruptedRun = ledger.outcomeKind == ExportRunOutcomeKind.INTERRUPTED
            )
            val filtered = _ledgers.value.filterNot { it.runId == reduced.runId }
            val all = (listOf(reduced) + filtered).sortedByDescending { it.updatedAtMs }
            // Do not evict the only ledger that can finalize an outstanding transaction.
            // The visible Recent list still has its existing ten-row cap.
            val recoveryRunIds = _journalEntries.value.map { it.runId }.toSet()
            // A running targeted retry must revalidate its parent after storage
            // recovery even when that parent would otherwise be the eleventh row.
            val activeParentIds = all.filter { it.isActive }.mapNotNull { it.parentRunId }.toSet()
            val retained = all.take(MAX_PERSISTED_RUNS).map { it.runId }.toSet() +
                recoveryRunIds + activeParentIds
            val updated = all.filter { it.runId in retained }
            writeRunsLocked(updated)
            _ledgers.value = updated
        }
    }

    fun findByRunId(runId: String): ExportRunLedger? =
        _ledgers.value.firstOrNull { it.runId == runId }

    fun latestForSource(sourceKey: ExportDraftSourceKey?): ExportRunLedger? {
        if (sourceKey == null) return null
        return _ledgers.value.firstOrNull { it.sourceKey == sourceKey }
    }

    fun removeByRunId(runId: String) {
        synchronized(lock) {
            if (_journalEntries.value.any { it.runId == runId }) return
            val updated = _ledgers.value.filterNot { it.runId == runId }
            if (updated.size != _ledgers.value.size) {
                writeRunsLocked(updated)
                _ledgers.value = updated
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            if (journalLoadError != null) return
            val pendingRuns = _journalEntries.value.map { it.runId }.toSet()
            val retained = _ledgers.value.filter { it.runId in pendingRuns }
            writeRunsLocked(retained)
            _ledgers.value = retained
            // Clearing history must never discard an incomplete storage transaction.
        }
    }

    override fun recordBegin(entry: ExportTxJournalEntry) {
        synchronized(lock) {
            check(journalLoadError == null) { journalLoadError ?: "Recovery journal unavailable" }
            check(_journalEntries.value.none { it.txId == entry.txId }) { "Duplicate storage transaction ID" }
            val next = _journalEntries.value + entry
            writeJournalLocked(next)
            _journalEntries.value = next
        }
    }

    override fun recordState(txId: String, state: ExportTxState, detail: String?) {
        synchronized(lock) {
            check(journalLoadError == null && _journalEntries.value.any { it.txId == txId }) { "Storage transaction unavailable" }
            val next = _journalEntries.value.map {
                if (it.txId == txId) it.copy(state = state, detail = detail ?: it.detail, timestampMs = System.currentTimeMillis())
                else it
            }
            writeJournalLocked(next)
            _journalEntries.value = next
        }
    }

    override fun recordUpdate(txId: String, transform: (ExportTxJournalEntry) -> ExportTxJournalEntry) {
        synchronized(lock) {
            check(journalLoadError == null && _journalEntries.value.any { it.txId == txId }) { "Storage transaction unavailable" }
            val next = _journalEntries.value.map {
                if (it.txId == txId) transform(it) else it
            }
            writeJournalLocked(next)
            _journalEntries.value = next
        }
    }

    override fun getTx(txId: String): ExportTxJournalEntry? {
        synchronized(lock) {
            return _journalEntries.value.firstOrNull { it.txId == txId }
        }
    }

    override fun clearTx(txId: String) {
        synchronized(lock) {
            val next = _journalEntries.value.filterNot { it.txId == txId }
            if (next.size != _journalEntries.value.size) {
                writeJournalLocked(next)
                _journalEntries.value = next
            }
        }
    }

    private fun readRunsLocked(): List<ExportRunLedger> {
        if (!runsFile.exists()) return emptyList()
        return runCatching {
            val text = runsFile.readText(StandardCharsets.UTF_8)
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { i ->
                decodeLedger(arr.optJSONObject(i))
            }
        }.getOrDefault(emptyList())
    }

    private fun writeRunsLocked(list: List<ExportRunLedger>) {
        val arr = JSONArray()
        list.forEach { arr.put(encodeLedger(it)) }
        writeAtomicUtf8(runsFile, arr.toString())
    }

    private fun readJournalLocked(): List<ExportTxJournalEntry> {
        journalLoadError = null
        if (!journalFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(journalFile.readText(StandardCharsets.UTF_8))
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                require(obj.getString("txId").isNotBlank() && obj.getString("folderUri").isNotBlank())
                ExportTxJournalEntry(
                    txId = obj.optString("txId"),
                    runId = obj.optString("runId"),
                    chapterIndex = obj.optInt("chapterIndex", -1),
                    folderUri = obj.optString("folderUri"),
                    targetMp3Name = obj.optString("targetMp3Name"),
                    state = ExportTxState.valueOf(obj.getString("state")),
                    timestampMs = obj.optLong("timestampMs", 0L),
                    hadPriorMp3 = obj.optBoolean("hadPriorMp3", false),
                    priorMp3Name = obj.optString("priorMp3Name", "").takeIf { it.isNotBlank() },
                    priorMp3Uri = obj.optString("priorMp3Uri", "").takeIf { it.isNotBlank() },
                    priorMp3Sha256 = obj.optString("priorMp3Sha256", "").takeIf { it.isNotBlank() },
                    priorMp3Size = if (obj.has("priorMp3Size")) obj.optLong("priorMp3Size") else null,
                    backupMp3Name = obj.optString("backupMp3Name", "").takeIf { it.isNotBlank() },
                    backupMp3Uri = obj.optString("backupMp3Uri", "").takeIf { it.isNotBlank() },
                    hadPriorMap = obj.optBoolean("hadPriorMap", false),
                    priorMapName = obj.optString("priorMapName", "").takeIf { it.isNotBlank() },
                    priorMapUri = obj.optString("priorMapUri", "").takeIf { it.isNotBlank() },
                    priorMapSha256 = obj.optString("priorMapSha256", "").takeIf { it.isNotBlank() },
                    priorMapSize = if (obj.has("priorMapSize")) obj.optLong("priorMapSize") else null,
                    backupMapName = obj.optString("backupMapName", "").takeIf { it.isNotBlank() },
                    backupMapUri = obj.optString("backupMapUri", "").takeIf { it.isNotBlank() },
                    stagedMp3Name = obj.optString("stagedMp3Name", "").takeIf { it.isNotBlank() },
                    stagedMp3Uri = obj.optString("stagedMp3Uri", "").takeIf { it.isNotBlank() },
                    expectedMp3Sha256 = obj.optString("expectedMp3Sha256", "").takeIf { it.isNotBlank() },
                    expectedMp3Size = if (obj.has("expectedMp3Size")) obj.optLong("expectedMp3Size") else null,
                    promotedMp3Name = obj.optString("promotedMp3Name", "").takeIf { it.isNotBlank() },
                    promotedMp3Uri = obj.optString("promotedMp3Uri", "").takeIf { it.isNotBlank() },
                    stagedMapName = obj.optString("stagedMapName", "").takeIf { it.isNotBlank() },
                    stagedMapUri = obj.optString("stagedMapUri", "").takeIf { it.isNotBlank() },
                    expectedMapSha256 = obj.optString("expectedMapSha256", "").takeIf { it.isNotBlank() },
                    expectedMapSize = if (obj.has("expectedMapSize")) obj.optLong("expectedMapSize") else null,
                    promotedMapName = obj.optString("promotedMapName", "").takeIf { it.isNotBlank() },
                    promotedMapUri = obj.optString("promotedMapUri", "").takeIf { it.isNotBlank() },
                    detail = obj.optString("detail", "").takeIf { it.isNotBlank() }
                )
            }
        }.getOrElse {
            journalLoadError = "Export recovery journal could not be read. Existing audio and map files were left untouched."
            emptyList()
        }
    }

    private fun writeJournalLocked(list: List<ExportTxJournalEntry>) {
        val arr = JSONArray()
        list.forEach { entry ->
            arr.put(
                JSONObject().apply {
                    put("txId", entry.txId)
                    put("runId", entry.runId)
                    put("chapterIndex", entry.chapterIndex)
                    put("folderUri", entry.folderUri)
                    put("targetMp3Name", entry.targetMp3Name)
                    put("state", entry.state.name)
                    put("timestampMs", entry.timestampMs)
                    put("hadPriorMp3", entry.hadPriorMp3)
                    entry.priorMp3Name?.let { put("priorMp3Name", it) }
                    entry.priorMp3Uri?.let { put("priorMp3Uri", it) }
                    entry.priorMp3Sha256?.let { put("priorMp3Sha256", it) }
                    entry.priorMp3Size?.let { put("priorMp3Size", it) }
                    entry.backupMp3Name?.let { put("backupMp3Name", it) }
                    entry.backupMp3Uri?.let { put("backupMp3Uri", it) }
                    put("hadPriorMap", entry.hadPriorMap)
                    entry.priorMapName?.let { put("priorMapName", it) }
                    entry.priorMapUri?.let { put("priorMapUri", it) }
                    entry.priorMapSha256?.let { put("priorMapSha256", it) }
                    entry.priorMapSize?.let { put("priorMapSize", it) }
                    entry.backupMapName?.let { put("backupMapName", it) }
                    entry.backupMapUri?.let { put("backupMapUri", it) }
                    entry.stagedMp3Name?.let { put("stagedMp3Name", it) }
                    entry.stagedMp3Uri?.let { put("stagedMp3Uri", it) }
                    entry.expectedMp3Sha256?.let { put("expectedMp3Sha256", it) }
                    entry.expectedMp3Size?.let { put("expectedMp3Size", it) }
                    entry.promotedMp3Name?.let { put("promotedMp3Name", it) }
                    entry.promotedMp3Uri?.let { put("promotedMp3Uri", it) }
                    entry.stagedMapName?.let { put("stagedMapName", it) }
                    entry.stagedMapUri?.let { put("stagedMapUri", it) }
                    entry.expectedMapSha256?.let { put("expectedMapSha256", it) }
                    entry.expectedMapSize?.let { put("expectedMapSize", it) }
                    entry.promotedMapName?.let { put("promotedMapName", it) }
                    entry.promotedMapUri?.let { put("promotedMapUri", it) }
                    if (entry.detail != null) put("detail", entry.detail)
                }
            )
        }
        check(journalLoadError == null) { journalLoadError ?: "Recovery journal unavailable" }
        writeAtomicUtf8(journalFile, arr.toString())
    }

    private fun writeAtomicUtf8(target: File, content: String) {
        storeDir.mkdirs()
        val tmp = File(storeDir, "${target.name}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            // Same-directory atomic replace or fail without touching the old file.
            // A non-atomic fallback can destroy the only recoverable journal on disk.
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (tmp.exists()) {
                tmp.delete()
            }
        }
    }

    companion object {
        const val MAX_PERSISTED_RUNS = 10

        @Volatile
        private var instance: ExportRunStore? = null

        fun getInstance(context: Context): ExportRunStore {
            return instance ?: synchronized(this) {
                instance ?: ExportRunStore(File(context.applicationContext.filesDir, "export_runs")).also {
                    instance = it
                }
            }
        }

        internal fun setInstanceForTesting(testStore: ExportRunStore?) {
            synchronized(this) {
                instance = testStore
            }
        }

        fun encodeLedger(ledger: ExportRunLedger): JSONObject = JSONObject().apply {
            put("runId", ledger.runId)
            put("rootRunId", ledger.rootRunId)
            if (ledger.parentRunId != null) put("parentRunId", ledger.parentRunId)
            put("retryAttemptNumber", ledger.retryAttemptNumber)
            put("createdAtMs", ledger.createdAtMs)
            put("updatedAtMs", ledger.updatedAtMs)
            put("isActive", ledger.isActive)
            put("sourceTitle", ledger.sourceTitle)
            ledger.sourceKey?.let { sk ->
                put(
                    "sourceKey",
                    JSONObject().apply {
                        put("kind", sk.kind.name)
                        put("stableId", sk.stableId)
                    }
                )
            }
            put("bookFileKey", ledger.bookFileKey)
            put("isDirectPath", ledger.isDirectPath)
            if (ledger.coverPath != null) put("coverPath", ledger.coverPath)
            put("outputTreeUri", ledger.outputTreeUri)
            if (ledger.actualFolderUri != null) put("actualFolderUri", ledger.actualFolderUri)
            put("outputFolderName", ledger.outputFolderName)
            put("priorSucceededCount", ledger.priorSucceededCount)
            put("syncMapCommitted", ledger.syncMapCommitted)
            if (ledger.syncMapError != null) put("syncMapError", ledger.syncMapError)
            put("outcomeKind", ledger.outcomeKind.name)
            put("headline", ledger.headline)
            put("subheadline", ledger.subheadline)
            put("provenance", encodeProvenance(ledger.provenance))
            put(
                "selectedChapters",
                JSONArray().apply {
                    ledger.selectedChapters.forEach { put(encodeChapterReq(it)) }
                }
            )
            put("targetChapterIndices", JSONArray(ledger.targetChapterIndices))
            put(
                "chapterResults",
                JSONArray().apply {
                    ledger.chapterResults.forEach { put(encodeChapterResult(it)) }
                }
            )
        }

        fun decodeLedger(obj: JSONObject?): ExportRunLedger? {
            if (obj == null) return null
            return runCatching {
                val skObj = obj.optJSONObject("sourceKey")
                val sourceKey = if (skObj != null) {
                    ExportDraftSourceKey(
                        kind = ExportDraftSourceKind.valueOf(skObj.optString("kind")),
                        stableId = skObj.optString("stableId")
                    )
                } else null
                val provObj = obj.optJSONObject("provenance") ?: return null
                val provenance = decodeProvenance(provObj)
                val selectedArr = obj.optJSONArray("selectedChapters") ?: JSONArray()
                val selected = (0 until selectedArr.length()).mapNotNull { decodeChapterReq(selectedArr.optJSONObject(it)) }
                val targetArr = obj.optJSONArray("targetChapterIndices") ?: JSONArray()
                val targetIndices = (0 until targetArr.length()).map { targetArr.optInt(it) }
                val resultsArr = obj.optJSONArray("chapterResults") ?: JSONArray()
                val results = (0 until resultsArr.length()).mapNotNull { decodeChapterResult(resultsArr.optJSONObject(it)) }
                ExportRunLedger(
                    runId = obj.optString("runId"),
                    rootRunId = obj.optString("rootRunId"),
                    parentRunId = obj.optString("parentRunId", "").takeIf { it.isNotBlank() },
                    retryAttemptNumber = obj.optInt("retryAttemptNumber", 0),
                    createdAtMs = obj.optLong("createdAtMs", 0L),
                    updatedAtMs = obj.optLong("updatedAtMs", 0L),
                    isActive = obj.optBoolean("isActive", false),
                    sourceTitle = obj.optString("sourceTitle"),
                    sourceKey = sourceKey,
                    bookFileKey = obj.optString("bookFileKey"),
                    isDirectPath = obj.optBoolean("isDirectPath", false),
                    coverPath = obj.optString("coverPath", "").takeIf { it.isNotBlank() },
                    outputTreeUri = obj.optString("outputTreeUri"),
                    actualFolderUri = obj.optString("actualFolderUri", "").takeIf { it.isNotBlank() },
                    outputFolderName = obj.optString("outputFolderName"),
                    provenance = provenance,
                    selectedChapters = selected,
                    targetChapterIndices = targetIndices,
                    priorSucceededCount = obj.optInt("priorSucceededCount", 0),
                    chapterResults = results,
                    syncMapCommitted = obj.optBoolean("syncMapCommitted", false),
                    syncMapError = obj.optString("syncMapError", "").takeIf { it.isNotBlank() },
                    outcomeKind = runCatching {
                        ExportRunOutcomeKind.valueOf(obj.optString("outcomeKind"))
                    }.getOrDefault(ExportRunOutcomeKind.INCOMPLETE_FAILED),
                    headline = obj.optString("headline"),
                    subheadline = obj.optString("subheadline")
                )
            }.getOrNull()
        }

        private fun encodeProvenance(p: SourceProvenanceSnapshot) = JSONObject().apply {
            put("sourceKeyStableId", p.sourceKeyStableId)
            put("bookFileKey", p.bookFileKey)
            put("isDirectPath", p.isDirectPath)
            put("chapterSignatureHash", p.chapterSignatureHash)
            put("rulesHash", p.rulesHash)
            put("syncWithEpub", p.syncWithEpub)
            put("multiVoiceEnabled", p.multiVoiceEnabled)
            put("enginePackage", p.enginePackage)
            put("voiceName", p.voiceName)
            put("localeTag", p.localeTag)
            put("speechRate", p.speechRate.toDouble())
            put("pitch", p.pitch.toDouble())
            put("includeCover", p.includeCover)
            if (p.coverOverrideUri != null) put("coverOverrideUri", p.coverOverrideUri)
            if (p.coverPath != null) put("coverPath", p.coverPath)
            put("bookTitle", p.bookTitle)
            put("bookAuthor", p.bookAuthor)
            put("album", p.album)
            put("narrator", p.narrator)
            put("year", p.year)
            put("genre", p.genre)
        }

        private fun decodeProvenance(o: JSONObject) = SourceProvenanceSnapshot(
            sourceKeyStableId = o.optString("sourceKeyStableId"),
            bookFileKey = o.optString("bookFileKey"),
            isDirectPath = o.optBoolean("isDirectPath", false),
            chapterSignatureHash = o.optString("chapterSignatureHash"),
            rulesHash = o.optString("rulesHash"),
            syncWithEpub = o.optBoolean("syncWithEpub", true),
            multiVoiceEnabled = o.optBoolean("multiVoiceEnabled", false),
            enginePackage = o.optString("enginePackage"),
            voiceName = o.optString("voiceName"),
            localeTag = o.optString("localeTag"),
            speechRate = o.optDouble("speechRate", 1.0).toFloat(),
            pitch = o.optDouble("pitch", 1.0).toFloat(),
            includeCover = o.optBoolean("includeCover", true),
            coverOverrideUri = o.optString("coverOverrideUri", "").takeIf { it.isNotBlank() },
            coverPath = o.optString("coverPath", "").takeIf { it.isNotBlank() },
            bookTitle = o.optString("bookTitle"),
            bookAuthor = o.optString("bookAuthor"),
            album = o.optString("album"),
            narrator = o.optString("narrator", "LexiVoice TTS"),
            year = o.optString("year", "2026"),
            genre = o.optString("genre", "Audiobook")
        )

        private fun encodeChapterReq(ch: ExportChapterRequest) = JSONObject().apply {
            put("index", ch.index)
            put("originalTitle", ch.originalTitle)
            put("exportTitle", ch.exportTitle)
            put("href", ch.href)
            put("hrefs", JSONArray(ch.hrefs))
            put("wordCount", ch.wordCount)
            put("estimatedMinutes", ch.estimatedMinutes)
            // Keep persisted draft bounded: only retain short plain-text override if <= 64 KB.
            val override = ch.plainTextOverride
            if (override != null && override.length <= 64 * 1024) {
                put("plainTextOverride", override)
            }
        }

        private fun decodeChapterReq(o: JSONObject?): ExportChapterRequest? {
            if (o == null) return null
            val hrefsArr = o.optJSONArray("hrefs") ?: JSONArray()
            val hrefs = (0 until hrefsArr.length()).map { hrefsArr.optString(it) }
            return ExportChapterRequest(
                index = o.optInt("index"),
                originalTitle = o.optString("originalTitle"),
                exportTitle = o.optString("exportTitle"),
                href = o.optString("href"),
                hrefs = hrefs,
                wordCount = o.optInt("wordCount", 0),
                estimatedMinutes = o.optInt("estimatedMinutes", 1),
                plainTextOverride = if (o.has("plainTextOverride")) o.optString("plainTextOverride") else null
            )
        }

        private fun encodeChapterResult(r: ChapterExportResult) = JSONObject().apply {
            put("chapterIndex", r.chapterIndex)
            put("chapterNumber1Based", r.chapterNumber1Based)
            put("originalTitle", r.originalTitle)
            put("exportTitle", r.exportTitle)
            put("href", r.href)
            put("hrefs", JSONArray(r.hrefs))
            put("status", r.status.name)
            if (r.fileName != null) put("fileName", r.fileName)
            if (r.fileUri != null) put("fileUri", r.fileUri)
            if (r.mp3Sha256 != null) put("mp3Sha256", r.mp3Sha256)
            put("durationMs", r.durationMs)
            if (r.failureStage != null) put("failureStage", r.failureStage.name)
            if (r.failureCode != null) put("failureCode", r.failureCode.name)
            if (r.failureReason != null) put("failureReason", r.failureReason)
            if (r.failedChunkIndex != null) put("failedChunkIndex", r.failedChunkIndex)
            put("failedChunkCount", r.failedChunkCount)
            put("totalRequiredChunks", r.totalRequiredChunks)
            put("retriedChunks", r.retriedChunks)
            put("isRetriable", r.isRetriable)
            put("attemptsOnChapter", r.attemptsOnChapter)
        }

        private fun decodeChapterResult(o: JSONObject?): ChapterExportResult? {
            if (o == null) return null
            val hrefsArr = o.optJSONArray("hrefs") ?: JSONArray()
            val hrefs = (0 until hrefsArr.length()).map { hrefsArr.optString(it) }
            return ChapterExportResult(
                chapterIndex = o.optInt("chapterIndex"),
                chapterNumber1Based = o.optInt("chapterNumber1Based", 1),
                originalTitle = o.optString("originalTitle"),
                exportTitle = o.optString("exportTitle"),
                href = o.optString("href"),
                hrefs = hrefs,
                status = runCatching { ChapterExportStatus.valueOf(o.optString("status")) }
                    .getOrDefault(ChapterExportStatus.NOT_ATTEMPTED),
                fileName = o.optString("fileName", "").takeIf { it.isNotBlank() },
                fileUri = o.optString("fileUri", "").takeIf { it.isNotBlank() },
                mp3Sha256 = o.optString("mp3Sha256", "").takeIf { it.isNotBlank() },
                durationMs = o.optLong("durationMs", 0L),
                failureStage = o.optString("failureStage", "").takeIf { it.isNotBlank() }?.let {
                    runCatching { FailureStage.valueOf(it) }.getOrNull()
                },
                failureCode = o.optString("failureCode", "").takeIf { it.isNotBlank() }?.let {
                    runCatching { FailureCode.valueOf(it) }.getOrNull()
                },
                failureReason = o.optString("failureReason", "").takeIf { it.isNotBlank() },
                failedChunkIndex = if (o.has("failedChunkIndex")) o.optInt("failedChunkIndex") else null,
                failedChunkCount = o.optInt("failedChunkCount", 0),
                totalRequiredChunks = o.optInt("totalRequiredChunks", 0),
                retriedChunks = o.optInt("retriedChunks", 0),
                isRetriable = o.optBoolean("isRetriable", false),
                attemptsOnChapter = o.optInt("attemptsOnChapter", 0)
            )
        }
    }
}
