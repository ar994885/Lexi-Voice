package com.example.export

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.audiobook.BookSyncMap
import com.example.audiobook.SyncAlignmentSerializer
import com.example.audiobook.SyncMapChapterEntry
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

interface SafFolderHandle {
    val uriString: String
}

interface SafFileHandle {
    val uriString: String
    val name: String?
}

interface SafFolderGateway {
    fun openTreeRoot(treeUriString: String): SafFolderHandle?
    fun findOrCreateSubfolder(root: SafFolderHandle, folderName: String): SafFolderHandle?
    fun findFile(folder: SafFolderHandle, name: String): SafFileHandle?
    fun createFile(folder: SafFolderHandle, mimeType: String, name: String): SafFileHandle?
    fun writeFromFile(doc: SafFileHandle, sourceFile: File): Long
    fun writeBytes(doc: SafFileHandle, bytes: ByteArray): Long
    fun readSha256AndSize(doc: SafFileHandle): Pair<String, Long>?
    fun readUtf8Text(doc: SafFileHandle): String?
    fun renameFile(doc: SafFileHandle, newName: String): SafFileHandle?
    fun deleteFile(doc: SafFileHandle): Boolean
    fun displayNameOf(doc: SafFileHandle): String?
}

class AndroidSafFolderGateway(
    context: Context
) : SafFolderGateway {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    data class AndroidFolder(val doc: DocumentFile) : SafFolderHandle {
        override val uriString: String get() = doc.uri.toString()
    }

    data class AndroidFile(val doc: DocumentFile) : SafFileHandle {
        override val uriString: String get() = doc.uri.toString()
        override val name: String? get() = doc.name
    }

    override fun openTreeRoot(treeUriString: String): SafFolderHandle? {
        if (treeUriString.isBlank()) return null
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return null
        val doc = DocumentFile.fromTreeUri(appContext, treeUri) ?: return null
        if (!doc.isDirectory || !doc.canRead() || !doc.canWrite()) return null
        return AndroidFolder(doc)
    }

    override fun findOrCreateSubfolder(root: SafFolderHandle, folderName: String): SafFolderHandle? {
        val folderDoc = (root as? AndroidFolder)?.doc ?: return null
        val existing = folderDoc.findFile(folderName)?.takeIf { it.isDirectory }
        if (existing != null) return AndroidFolder(existing)
        val created = runCatching { folderDoc.createDirectory(folderName) }.getOrNull() ?: return null
        return AndroidFolder(created)
    }

    override fun findFile(folder: SafFolderHandle, name: String): SafFileHandle? {
        val folderDoc = (folder as? AndroidFolder)?.doc ?: return null
        val found = folderDoc.findFile(name) ?: return null
        return AndroidFile(found)
    }

    override fun createFile(folder: SafFolderHandle, mimeType: String, name: String): SafFileHandle? {
        val folderDoc = (folder as? AndroidFolder)?.doc ?: return null
        val created = runCatching { folderDoc.createFile(mimeType, name) }.getOrNull() ?: return null
        return AndroidFile(created)
    }

    override fun writeFromFile(doc: SafFileHandle, sourceFile: File): Long {
        val docFile = (doc as? AndroidFile)?.doc ?: return -1L
        return try {
            var written = 0L
            resolver.openOutputStream(docFile.uri, "wt")?.use { out ->
                FileInputStream(sourceFile).use { fis ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val read = fis.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        written += read
                    }
                    out.flush()
                }
            } ?: return -1L
            written
        } catch (t: Throwable) {
            if (StoragePreflight.isOutOfSpaceError(t)) throw LowStorageException("No space left on SAF destination", t)
            -1L
        }
    }

    override fun writeBytes(doc: SafFileHandle, bytes: ByteArray): Long {
        val docFile = (doc as? AndroidFile)?.doc ?: return -1L
        return try {
            resolver.openOutputStream(docFile.uri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: return -1L
            bytes.size.toLong()
        } catch (t: Throwable) {
            if (StoragePreflight.isOutOfSpaceError(t)) throw LowStorageException("No space left on SAF destination", t)
            -1L
        }
    }

    override fun readSha256AndSize(doc: SafFileHandle): Pair<String, Long>? {
        val docFile = (doc as? AndroidFile)?.doc ?: return null
        return try {
            var size = 0L
            val md = MessageDigest.getInstance("SHA-256")
            resolver.openInputStream(docFile.uri)?.use { inp ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val read = inp.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                    size += read
                }
            } ?: return null
            val hash = md.digest().joinToString("") { "%02x".format(it) }
            hash to size
        } catch (_: Throwable) {
            null
        }
    }

    override fun readUtf8Text(doc: SafFileHandle): String? {
        val docFile = (doc as? AndroidFile)?.doc ?: return null
        return try {
            resolver.openInputStream(docFile.uri)?.use { inp ->
                inp.bufferedReader(StandardCharsets.UTF_8).readText()
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun renameFile(doc: SafFileHandle, newName: String): SafFileHandle? {
        val docFile = (doc as? AndroidFile)?.doc ?: return null
        val ok = runCatching { docFile.renameTo(newName) }.getOrDefault(false)
        return if (ok) AndroidFile(docFile) else null
    }

    override fun deleteFile(doc: SafFileHandle): Boolean {
        val docFile = (doc as? AndroidFile)?.doc ?: return false
        return runCatching { docFile.delete() }.getOrDefault(false)
    }

    override fun displayNameOf(doc: SafFileHandle): String? {
        val docFile = (doc as? AndroidFile)?.doc ?: return doc.name
        return docFile.name
    }
}

sealed class PairedCommitResult {
    data class Committed(
        val mp3FileName: String,
        val mp3Uri: String,
        val syncMapUri: String,
        val committedSyncMap: BookSyncMap
    ) : PairedCommitResult()

    data class Failed(
        val stage: FailureStage,
        val code: FailureCode,
        val reason: String,
        val rolledBackCleanly: Boolean = false
    ) : PairedCommitResult() {
        constructor(stage: FailureStage, code: FailureCode, reason: String) : this(stage, code, reason, true)
    }
}

interface ExportTxJournalSink {
    fun recordBegin(entry: ExportTxJournalEntry)
    fun recordState(txId: String, state: ExportTxState, detail: String? = null)
    fun recordUpdate(txId: String, transform: (ExportTxJournalEntry) -> ExportTxJournalEntry)
    fun clearTx(txId: String)
    fun getTx(txId: String): ExportTxJournalEntry? = null
    /** Persist the verified chapter result before relinquishing either recovery backup. */
    fun recordCommittedChapter(entry: ExportTxJournalEntry, chapter: SyncMapChapterEntry, fileUri: String): Boolean
    fun recordRecoveryProblem(entry: ExportTxJournalEntry, reason: String)
}

enum class ExportTxState {
    INITIALIZED,
    STAGING_MP3,
    MP3_STAGED_VERIFIED,
    MP3_BACKED_UP,
    MP3_PROMOTED,
    STAGING_MAP,
    MAP_STAGED_VERIFIED,
    MAP_BACKED_UP,
    MAP_PROMOTED,
    COMMITTED,
    ROLLING_BACK,
    ROLLED_BACK,
    NEEDS_REPAIR;

    companion object {
        val STAGING = STAGING_MP3
    }
}

data class ExportTxJournalEntry(
    val txId: String,
    val runId: String,
    val chapterIndex: Int,
    val folderUri: String,
    val targetMp3Name: String,
    val state: ExportTxState,
    val timestampMs: Long,
    val hadPriorMp3: Boolean = false,
    val priorMp3Name: String? = null,
    val priorMp3Uri: String? = null,
    val priorMp3Sha256: String? = null,
    val priorMp3Size: Long? = null,
    val backupMp3Name: String? = null,
    val backupMp3Uri: String? = null,
    val hadPriorMap: Boolean = false,
    val priorMapName: String? = null,
    val priorMapUri: String? = null,
    val priorMapSha256: String? = null,
    val priorMapSize: Long? = null,
    val backupMapName: String? = null,
    val backupMapUri: String? = null,
    val stagedMp3Name: String? = null,
    val stagedMp3Uri: String? = null,
    val expectedMp3Sha256: String? = null,
    val expectedMp3Size: Long? = null,
    val promotedMp3Name: String? = null,
    val promotedMp3Uri: String? = null,
    val stagedMapName: String? = null,
    val stagedMapUri: String? = null,
    val expectedMapSha256: String? = null,
    val expectedMapSize: Long? = null,
    val promotedMapName: String? = null,
    val promotedMapUri: String? = null,
    val detail: String? = null
)

/**
 * Recoverable paired SAF publication. A provider rename is not a filesystem transaction:
 * names and expected hashes must be saved BEFORE making a change, and the returned URI
 * (which may differ from the old URI) must be saved afterwards. Recovery never treats
 * absence of a recorded backup as proof that the original file survived.
 */
class SafTransactionCoordinator(
    private val gateway: SafFolderGateway,
    private val journal: ExportTxJournalSink? = null,
    private val tokenProvider: () -> String = { UUID.randomUUID().toString().replace("-", "").take(12) }
) {
    sealed class ReconcileResult {
        data class Committed(val detail: String) : ReconcileResult()
        data class RolledBack(val detail: String) : ReconcileResult()
        data class NeedsRepair(val reason: String) : ReconcileResult()
    }

    private class PublishFailure(val stage: FailureStage, val code: FailureCode, message: String) :
        Exception(message)

    private inline fun <T> recoverableAttempt(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: Exception) {
            Result.failure(e)
        }

    private fun fail(stage: FailureStage, code: FailureCode, reason: String): Nothing =
        throw PublishFailure(stage, code, reason)

    private fun matches(doc: SafFileHandle?, sha: String?, size: Long?): Boolean =
        doc != null && sha != null && size != null && gateway.readSha256AndSize(doc) == (sha to size)

    private fun exactName(doc: SafFileHandle): String? = gateway.displayNameOf(doc) ?: doc.name

    private fun allocateUniqueTempName(folder: SafFolderHandle, name: String, suffix: String): String {
        repeat(8) {
            val token = tokenProvider().trim().ifBlank { UUID.randomUUID().toString().replace("-", "").take(12) }
            val candidate = "$name.lexi-$token.$suffix"
            if (gateway.findFile(folder, candidate) == null) return candidate
        }
        fail(FailureStage.SAF_WRITE, FailureCode.SAF_CREATE_FAILED, "No unused staging name for '$name'.")
    }

    /**
     * The journal's last successful write is the recovery authority. Keep it even if a
     * journal write, storage operation, or history write fails after provider mutation.
     */
    fun commitPairedChapter(
        runId: String,
        folder: SafFolderHandle,
        chapterIndex: Int,
        targetMp3Name: String,
        verifiedLocalMp3: File,
        expectedMp3Sha256: String,
        buildCandidateSyncMap: (finalMp3Name: String, finalMp3Uri: String) -> BookSyncMap
    ): PairedCommitResult {
        val mp3Size = verifiedLocalMp3.length()
        if (mp3Size <= 0L || expectedMp3Sha256.isBlank()) {
            return PairedCommitResult.Failed(FailureStage.SAF_WRITE, FailureCode.SAF_VERIFY_MISMATCH, "Verified MP3 missing or empty.")
        }
        val oldMp3 = gateway.findFile(folder, targetMp3Name)
        val oldMap = gateway.findFile(folder, MAP_NAME)
        val oldMp3Hash = oldMp3?.let(gateway::readSha256AndSize)
        val oldMapHash = oldMap?.let(gateway::readSha256AndSize)
        if ((oldMp3 != null && oldMp3Hash == null) || (oldMap != null && oldMapHash == null)) {
            return PairedCommitResult.Failed(FailureStage.SAF_WRITE, FailureCode.SAF_VERIFY_MISMATCH,
                "Cannot verify existing audio or map. Previous files were not changed.")
        }

        var entry = ExportTxJournalEntry(
            txId = "${runId.take(8)}_${chapterIndex}_${UUID.randomUUID()}",
            runId = runId, chapterIndex = chapterIndex, folderUri = folder.uriString,
            targetMp3Name = targetMp3Name, state = ExportTxState.INITIALIZED,
            timestampMs = System.currentTimeMillis(),
            hadPriorMp3 = oldMp3 != null, priorMp3Name = targetMp3Name, priorMp3Uri = oldMp3?.uriString,
            priorMp3Sha256 = oldMp3Hash?.first, priorMp3Size = oldMp3Hash?.second,
            hadPriorMap = oldMap != null, priorMapName = MAP_NAME, priorMapUri = oldMap?.uriString,
            priorMapSha256 = oldMapHash?.first, priorMapSize = oldMapHash?.second,
            expectedMp3Sha256 = expectedMp3Sha256, expectedMp3Size = mp3Size
        )
        fun save(next: ExportTxJournalEntry) {
            val stamped = next.copy(timestampMs = System.currentTimeMillis())
            journal?.recordUpdate(entry.txId) { stamped }
            entry = stamped
        }

        var stage = FailureStage.SAF_WRITE
        var began = false
        try {
            journal?.recordBegin(entry)
            began = true

            // Stage and verify the complete MP3 first. Record each intended name before
            // create/rename, not only after the provider reports success.
            val mp3PartName = allocateUniqueTempName(folder, targetMp3Name, "part")
            save(entry.copy(state = ExportTxState.STAGING_MP3, stagedMp3Name = mp3PartName))
            // AOSP providers append the MIME extension when the display name does
            // not match it. Use the generic type for *.part to keep staged files
            // out of audiobook scanning and make the journaled name deterministic.
            val mp3Part = gateway.createFile(folder, "application/octet-stream", mp3PartName)
                ?: fail(stage, FailureCode.SAF_CREATE_FAILED, "Cannot create audio staging file.")
            val actualMp3Part = exactName(mp3Part)
            if (actualMp3Part != mp3PartName) fail(stage, FailureCode.SAF_CREATE_FAILED, "Provider changed audio staging name; unverified file left untouched.")
            save(entry.copy(stagedMp3Name = actualMp3Part, stagedMp3Uri = mp3Part.uriString))
            if (gateway.writeFromFile(mp3Part, verifiedLocalMp3) != mp3Size ||
                !matches(mp3Part, expectedMp3Sha256, mp3Size)) {
                fail(stage, FailureCode.SAF_VERIFY_MISMATCH, "Incomplete or mismatched audio staging write.")
            }
            save(entry.copy(state = ExportTxState.MP3_STAGED_VERIFIED))

            if (oldMp3 != null) {
                val backupName = allocateUniqueTempName(folder, targetMp3Name, "bak")
                save(entry.copy(backupMp3Name = backupName))
                val backup = gateway.renameFile(oldMp3, backupName)
                    ?: fail(stage, FailureCode.SAF_WRITE_FAILED, "Cannot back up the original MP3.")
                save(entry.copy(backupMp3Name = exactName(backup), backupMp3Uri = backup.uriString,
                    state = ExportTxState.MP3_BACKED_UP))
                if (exactName(backup) != backupName || !matches(backup, oldMp3Hash?.first, oldMp3Hash?.second)) {
                    fail(stage, FailureCode.SAF_VERIFY_MISMATCH, "Original audio backup could not be verified.")
                }
            }

            if (gateway.findFile(folder, targetMp3Name) != null) {
                fail(stage, FailureCode.SAF_WRITE_FAILED, "Audio destination is unexpectedly occupied.")
            }
            save(entry.copy(promotedMp3Name = targetMp3Name))
            val audio = gateway.renameFile(mp3Part, targetMp3Name) ?: run {
                // Some document providers cannot rename. Only use direct creation if the
                // original remains safely backed up and the intended destination is absent.
                if (gateway.findFile(folder, targetMp3Name) != null ||
                    !matches(gateway.findFile(folder, mp3PartName), expectedMp3Sha256, mp3Size)) {
                    fail(stage, FailureCode.SAF_WRITE_FAILED, "Audio rename had an ambiguous outcome.")
                }
                val direct = gateway.createFile(folder, "audio/mpeg", targetMp3Name)
                    ?: fail(stage, FailureCode.SAF_CREATE_FAILED, "Cannot create final MP3.")
                save(entry.copy(promotedMp3Name = exactName(direct), promotedMp3Uri = direct.uriString))
                if (exactName(direct) != targetMp3Name || gateway.writeFromFile(direct, verifiedLocalMp3) != mp3Size) {
                    fail(stage, FailureCode.SAF_WRITE_FAILED, "Final audio write failed or was renamed.")
                }
                direct
            }
            save(entry.copy(promotedMp3Name = exactName(audio), promotedMp3Uri = audio.uriString))
            if (exactName(audio) != targetMp3Name || !matches(audio, expectedMp3Sha256, mp3Size)) {
                fail(stage, FailureCode.SAF_VERIFY_MISMATCH, "Final MP3 name or checksum mismatch.")
            }
            save(entry.copy(state = ExportTxState.MP3_PROMOTED))

            stage = FailureStage.SYNC_MAP_COMMIT
            val candidateMap = buildCandidateSyncMap(targetMp3Name, audio.uriString)
            val mapChapter = candidateMap.chapters.singleOrNull { it.chapterIndex == chapterIndex && it.fileName == targetMp3Name }
                ?: fail(stage, FailureCode.SYNC_MAP_COMMIT_FAILED, "The new map does not identify the exported chapter.")
            val mapBytes = SyncAlignmentSerializer.encodeBookSyncMap(candidateMap).toByteArray(StandardCharsets.UTF_8)
            val mapHash = sha256Hex(mapBytes)
            val mapSize = mapBytes.size.toLong()
            val mapPartName = allocateUniqueTempName(folder, MAP_NAME, "part")
            save(entry.copy(state = ExportTxState.STAGING_MAP, stagedMapName = mapPartName,
                expectedMapSha256 = mapHash, expectedMapSize = mapSize))
            val mapPart = gateway.createFile(folder, "application/octet-stream", mapPartName)
                ?: fail(stage, FailureCode.SYNC_MAP_COMMIT_FAILED, "Cannot create map staging file.")
            val actualMapPart = exactName(mapPart)
            if (actualMapPart != mapPartName) fail(stage, FailureCode.SAF_CREATE_FAILED, "Provider changed map staging name; unverified file left untouched.")
            save(entry.copy(stagedMapName = actualMapPart, stagedMapUri = mapPart.uriString))
            if (gateway.writeBytes(mapPart, mapBytes) != mapSize ||
                !matches(mapPart, mapHash, mapSize)) {
                fail(stage, FailureCode.SAF_VERIFY_MISMATCH, "Incomplete or mismatched map staging write.")
            }
            save(entry.copy(state = ExportTxState.MAP_STAGED_VERIFIED))

            if (oldMap != null) {
                val backupName = allocateUniqueTempName(folder, MAP_NAME, "bak")
                save(entry.copy(backupMapName = backupName))
                val backup = gateway.renameFile(oldMap, backupName)
                    ?: fail(stage, FailureCode.SYNC_MAP_COMMIT_FAILED, "Cannot back up the original map.")
                save(entry.copy(backupMapName = exactName(backup), backupMapUri = backup.uriString, state = ExportTxState.MAP_BACKED_UP))
                if (exactName(backup) != backupName || !matches(backup, oldMapHash?.first, oldMapHash?.second)) {
                    fail(stage, FailureCode.SAF_VERIFY_MISMATCH, "Original map backup could not be verified.")
                }
            }
            if (gateway.findFile(folder, MAP_NAME) != null) {
                fail(stage, FailureCode.SYNC_MAP_COMMIT_FAILED, "Map destination is unexpectedly occupied.")
            }
            save(entry.copy(promotedMapName = MAP_NAME))
            val map = gateway.renameFile(mapPart, MAP_NAME) ?: run {
                if (gateway.findFile(folder, MAP_NAME) != null || !matches(gateway.findFile(folder, mapPartName), mapHash, mapSize)) {
                    fail(stage, FailureCode.SYNC_MAP_COMMIT_FAILED, "Map rename had an ambiguous outcome.")
                }
                val direct = gateway.createFile(folder, "application/json", MAP_NAME)
                    ?: fail(stage, FailureCode.SYNC_MAP_COMMIT_FAILED, "Cannot create final map.")
                save(entry.copy(promotedMapName = exactName(direct), promotedMapUri = direct.uriString))
                if (exactName(direct) != MAP_NAME || gateway.writeBytes(direct, mapBytes) != mapSize) {
                    fail(stage, FailureCode.SYNC_MAP_RENAME_REJECTED, "Final map write failed or was renamed.")
                }
                direct
            }
            save(entry.copy(promotedMapName = exactName(map), promotedMapUri = map.uriString))
            if (exactName(map) != MAP_NAME || !matches(map, mapHash, mapSize)) {
                fail(stage, FailureCode.SYNC_MAP_RENAME_REJECTED, "Final map name or checksum mismatch.")
            }
            save(entry.copy(state = ExportTxState.MAP_PROMOTED))
            // No backup cleanup or success until the durable chapter ledger includes the
            // verified new pair. If history writing fails, leave the pair and journal for recovery.
            if (journal != null && !journal.recordCommittedChapter(entry, mapChapter, audio.uriString)) {
                return repairFailure(entry, "Verified audio and map; saving chapter history failed.")
            }
            save(entry.copy(state = ExportTxState.COMMITTED))
            recoverableAttempt { if (cleanup(folder, entry)) journal?.clearTx(entry.txId) }
            // Cleanup failure keeps the COMMITTED journal for another safe recovery pass.
            return PairedCommitResult.Committed(targetMp3Name, audio.uriString, map.uriString, candidateMap)
        } catch (cancelled: CancellationException) {
            if (began) recoverableAttempt { recover(folder, entry) }
            throw cancelled
        } catch (error: Exception) {
            val code = (error as? PublishFailure)?.code ?: if (StoragePreflight.isOutOfSpaceError(error))
                FailureCode.LOW_STORAGE else FailureCode.SAF_WRITE_FAILED
            val failedStage = (error as? PublishFailure)?.stage ?: stage
            val reason = error.message ?: "Paired export failed."
            if (!began) return PairedCommitResult.Failed(failedStage, code, reason, rolledBackCleanly = true)
            val recovery = recoverableAttempt { recover(folder, entry) }.getOrElse {
                ReconcileResult.NeedsRepair("Recovery could not be completed: ${it.message}")
            }
            return when (recovery) {
                is ReconcileResult.Committed -> {
                    // A provider or journal error may have occurred just after the pair was
                    // durably published. Recover the actual verified result instead of failing it.
                    val recoveredAudio = gateway.findFile(folder, targetMp3Name)
                    val recoveredMap = gateway.findFile(folder, MAP_NAME)
                    val decoded = recoveredMap?.let(gateway::readUtf8Text)?.let(SyncAlignmentSerializer::decodeBookSyncMap)
                    if (recoveredAudio != null && recoveredMap != null && decoded != null)
                        PairedCommitResult.Committed(targetMp3Name, recoveredAudio.uriString, recoveredMap.uriString, decoded)
                    else repairFailure(entry, "Committed files could not be reopened.")
                }
                is ReconcileResult.RolledBack -> PairedCommitResult.Failed(failedStage, code, "$reason Previous pair restored.", true)
                is ReconcileResult.NeedsRepair -> repairFailure(entry, "$reason ${recovery.reason}", failedStage, code)
            }
        }
    }

    private fun repairFailure(entry: ExportTxJournalEntry, reason: String,
        stage: FailureStage = FailureStage.SYNC_MAP_COMMIT,
        code: FailureCode = FailureCode.SYNC_MAP_COMMIT_FAILED): PairedCommitResult.Failed {
        markRepair(entry, reason)
        return PairedCommitResult.Failed(stage, code, "Recovery required: $reason", false)
    }

    private fun markRepair(entry: ExportTxJournalEntry, reason: String): ReconcileResult.NeedsRepair {
        recoverableAttempt {
            val state = if (entry.state == ExportTxState.COMMITTED) ExportTxState.COMMITTED else ExportTxState.NEEDS_REPAIR
            journal?.recordState(entry.txId, state, reason)
        }
        recoverableAttempt { journal?.recordRecoveryProblem(entry, reason) }
        return ReconcileResult.NeedsRepair(reason)
    }

    fun reconcileTransaction(entry: ExportTxJournalEntry, exactFolder: SafFolderHandle? = null): ReconcileResult {
        return try {
            val folder = exactFolder ?: gateway.openTreeRoot(entry.folderUri)
            if (folder == null || folder.uriString != entry.folderUri) {
                markRepair(entry, "Exact destination folder is inaccessible; reselect it to recover the export.")
            } else recover(folder, entry)
        } catch (e: Exception) {
            markRepair(entry, "Recovery could not be completed: ${e.message}")
        }
    }

    private fun recover(folder: SafFolderHandle, entry: ExportTxJournalEntry): ReconcileResult {
        val audio = gateway.findFile(folder, entry.targetMp3Name)
        val map = gateway.findFile(folder, MAP_NAME)
        val verifiedNewPair = matches(audio, entry.expectedMp3Sha256, entry.expectedMp3Size) &&
            matches(map, entry.expectedMapSha256, entry.expectedMapSize)
        if (verifiedNewPair && audio != null && map != null) {
            val decoded = gateway.readUtf8Text(map)?.let(SyncAlignmentSerializer::decodeBookSyncMap)
            val chapter = decoded?.chapters?.singleOrNull {
                it.chapterIndex == entry.chapterIndex && it.fileName == entry.targetMp3Name
            }
            if (chapter == null) return markRepair(entry, "Verified map does not identify this chapter.")
            if (journal != null && !journal.recordCommittedChapter(entry, chapter, audio.uriString)) {
                return markRepair(entry, "Verified pair exists but its chapter history could not be saved.")
            }
            journal?.recordState(entry.txId, ExportTxState.COMMITTED)
            val cleaned = recoverableAttempt {
                if (!cleanup(folder, entry)) false else {
                    journal?.clearTx(entry.txId)
                    true
                }
            }.getOrDefault(false)
            // The pair and count are durable. Destination preflight blocks further writes
            // if this journal remains, without changing this verified chapter into a failure.
            return ReconcileResult.Committed(if (cleaned) "Verified pair and chapter history recovered."
                else "Verified chapter saved; transaction cleanup still pending.")
        }
        if (entry.state == ExportTxState.COMMITTED) {
            return markRepair(entry, "Committed files changed or disappeared; no backup was silently discarded.")
        }

        val mp3 = RecoveryTarget(entry.targetMp3Name, entry.hadPriorMp3, entry.priorMp3Sha256, entry.priorMp3Size,
            entry.backupMp3Name, entry.expectedMp3Sha256, entry.expectedMp3Size, entry.promotedMp3Name, entry.promotedMp3Uri)
        val sync = RecoveryTarget(MAP_NAME, entry.hadPriorMap, entry.priorMapSha256, entry.priorMapSize,
            entry.backupMapName, entry.expectedMapSha256, entry.expectedMapSize, entry.promotedMapName, entry.promotedMapUri)
        // Check BOTH old files can be restored before changing either. Missing backup name
        // or missing backup file is never a successful rollback unless the old hash is present.
        if (!canRestore(folder, mp3) || !canRestore(folder, sync)) {
            return markRepair(entry, "Cannot verify the original pair or identify transaction-owned replacements. Files retained.")
        }
        journal?.recordState(entry.txId, ExportTxState.ROLLING_BACK)
        if (!restore(folder, mp3) || !restore(folder, sync) ||
            !isPriorState(folder, mp3) || !isPriorState(folder, sync)) {
            return markRepair(entry, "Original audio/map restoration not verified. Recovery files retained.")
        }
        if (!cleanup(folder, entry)) return markRepair(entry, "Prior pair verified; transaction cleanup still pending.")
        journal?.recordState(entry.txId, ExportTxState.ROLLED_BACK)
        journal?.clearTx(entry.txId)
        return ReconcileResult.RolledBack("Original audio and map verified after rollback.")
    }

    private data class RecoveryTarget(
        val canonicalName: String, val hadPrior: Boolean, val oldSha: String?, val oldSize: Long?,
        val backupName: String?, val newSha: String?, val newSize: Long?,
        val promotedName: String?, val promotedUri: String?
    )

    private fun isPriorState(folder: SafFolderHandle, target: RecoveryTarget): Boolean {
        val canonical = gateway.findFile(folder, target.canonicalName)
        return if (target.hadPrior) matches(canonical, target.oldSha, target.oldSize) else canonical == null
    }

    private fun isOwnReplacement(doc: SafFileHandle, target: RecoveryTarget): Boolean =
        (target.promotedUri != null && doc.uriString == target.promotedUri) ||
            (target.promotedName == target.canonicalName && matches(doc, target.newSha, target.newSize))

    private fun canRestore(folder: SafFolderHandle, target: RecoveryTarget): Boolean {
        if (isPriorState(folder, target)) return true
        val canonical = gateway.findFile(folder, target.canonicalName)
        if (canonical != null && !isOwnReplacement(canonical, target)) return false
        if (!target.hadPrior) return true
        val backup = target.backupName?.let { gateway.findFile(folder, it) }
        return matches(backup, target.oldSha, target.oldSize)
    }

    private fun restore(folder: SafFolderHandle, target: RecoveryTarget): Boolean {
        if (isPriorState(folder, target)) return true
        if (!canRestore(folder, target)) return false
        val current = gateway.findFile(folder, target.canonicalName)
        if (current != null && (!isOwnReplacement(current, target) || !gateway.deleteFile(current))) return false
        if (target.hadPrior) {
            val backup = target.backupName?.let { gateway.findFile(folder, it) } ?: return false
            if (!matches(backup, target.oldSha, target.oldSize)) return false
            val restored = gateway.renameFile(backup, target.canonicalName) ?: return false
            if (exactName(restored) != target.canonicalName) return false
        }
        return isPriorState(folder, target)
    }

    /** Only remove exact transaction-created names/identities; verify backups before deleting. */
    private fun cleanup(folder: SafFolderHandle, entry: ExportTxJournalEntry): Boolean {
        fun removeIfOwned(name: String?, uri: String?, sha: String?, size: Long?, reservedStage: Boolean = false, requireHash: Boolean = false): Boolean {
            if (name == null) return true
            val doc = gateway.findFile(folder, name) ?: return true
            // A reserved stage name was checked vacant and journaled before create. For
            // replacements/backups require document identity or expected bytes instead.
            val identityMatches = uri != null && doc.uriString == uri
            val bytesMatch = matches(doc, sha, size)
            val emptyReservedStage = reservedStage && uri == null && gateway.readSha256AndSize(doc)?.second == 0L
            if (requireHash && !bytesMatch) return false
            if (!identityMatches && !bytesMatch && !emptyReservedStage) return false
            return gateway.deleteFile(doc) && gateway.findFile(folder, name) == null
        }
        // Never delete a canonical filename even if a provider auto-renamed a staging/
        // backup document to it. Recovery must verify the canonical pair independently.
        fun temporary(name: String?) = name?.takeUnless { it == MAP_NAME || it == entry.targetMp3Name }
        return removeIfOwned(temporary(entry.stagedMp3Name), entry.stagedMp3Uri, entry.expectedMp3Sha256, entry.expectedMp3Size, true) &&
            removeIfOwned(temporary(entry.stagedMapName), entry.stagedMapUri, entry.expectedMapSha256, entry.expectedMapSize, true) &&
            removeIfOwned(temporary(entry.promotedMp3Name), entry.promotedMp3Uri, entry.expectedMp3Sha256, entry.expectedMp3Size) &&
            removeIfOwned(temporary(entry.promotedMapName), entry.promotedMapUri, entry.expectedMapSha256, entry.expectedMapSize) &&
            removeIfOwned(temporary(entry.backupMp3Name), entry.backupMp3Uri, entry.priorMp3Sha256, entry.priorMp3Size, requireHash = true) &&
            removeIfOwned(temporary(entry.backupMapName), entry.backupMapUri, entry.priorMapSha256, entry.priorMapSize, requireHash = true)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object { const val MAP_NAME = "sync_map.json" }
}
