package com.example.data.repo

import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Pure, deterministic safe-publish and rotation engine for periodic automatic JSON backups.
 *
 * Guarantees:
 * - Never truncates or overwrites the previous verified backup.
 * - Never deletes the previous backup before the new file is written, flushed, read back,
 *   SHA-256 + schema verified, published under its final dated name, and durably committed.
 * - Never glob-deletes unrelated or manual JSON files.
 * - Handles providers where rename is unavailable by publishing under a unique dated name directly.
 * - Records leftover old-file cleanup truthfully if deleting the previous automatic document fails.
 */
object AutoBackupEngine {
    const val FILENAME_PREFIX = "LexiVoice_Backup_"
    const val FILENAME_SUFFIX = ".json"

    private val FILENAME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.US)

    fun formatAutoBackupFilename(
        epochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        collisionSuffix: String = ""
    ): String {
        val stamp = FILENAME_FORMATTER.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))
        val safeSuffix = collisionSuffix
            .filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(16)
        return if (safeSuffix.isEmpty()) {
            "$FILENAME_PREFIX$stamp$FILENAME_SUFFIX"
        } else {
            "${FILENAME_PREFIX}${stamp}_$safeSuffix$FILENAME_SUFFIX"
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(bytes)
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            out.append(String.format(Locale.US, "%02x", b))
        }
        return out.toString()
    }

    fun validateBackupJsonReadback(
        readBytes: ByteArray,
        expectedBytes: Long,
        expectedSha256: String,
        minSchemaVersion: Int = 2
    ): Boolean {
        if (readBytes.size.toLong() != expectedBytes || expectedBytes <= 0L) return false
        if (sha256Hex(readBytes) != expectedSha256) return false
        return runCatching {
            val root = JSONObject(String(readBytes, Charsets.UTF_8))
            root.optInt("version", 0) >= minSchemaVersion &&
                root.has("exportedAt") &&
                root.optJSONArray("pronunciationRules") != null &&
                root.optJSONArray("bookmarks") != null
        }.getOrDefault(false)
    }

    interface Ops<D> {
        fun canWrite(): Boolean
        fun preflightFits(neededBytes: Long, keepExistingBytes: Long): Boolean
        fun findByName(name: String): D?
        fun createDocument(name: String, mimeType: String): D?
        fun writeAllBytes(doc: D, bytes: ByteArray): Long
        fun readAllBytes(doc: D): ByteArray?
        fun renameDocument(doc: D, newName: String): D?
        fun deleteDocument(doc: D): Boolean
        fun displayNameOf(doc: D): String?
        fun idOf(doc: D): String
        fun findById(id: String): D?
        fun isSameDoc(a: D, b: D): Boolean = idOf(a) == idOf(b)
    }

    sealed class PublishResult {
        data class Success(
            val committedDocId: String,
            val committedFileName: String,
            val bytesWritten: Long,
            val sha256: String,
            val cleanupPendingOldUri: String = "",
            val cleanupWarning: String = "",
            val usedRenameFallback: Boolean = false
        ) : PublishResult()

        sealed class Failure(
            val message: String,
            val isPermissionRevoked: Boolean = false
        ) : PublishResult()

        class LowStorage(message: String) : Failure(message)
        class PermissionRevoked(message: String) : Failure(message, isPermissionRevoked = true)
        class WriteFailed(message: String) : Failure(message)
        class VerificationFailed(message: String) : Failure(message)
        class PublishFailed(message: String) : Failure(message)
    }

    fun <D> publishAndRotate(
        jsonBytes: ByteArray,
        previousCommittedDocId: String,
        previousCleanupPendingDocId: String,
        epochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        ops: Ops<D>,
        onCommitLatest: (docId: String, fileName: String, bytesWritten: Long, epochMs: Long) -> Unit,
        onClearPendingCleanup: () -> Unit = {},
        onRecordPendingCleanup: (oldDocId: String, warning: String) -> Unit = { _, _ -> }
    ): PublishResult {
        if (!ops.canWrite()) {
            return PublishResult.PermissionRevoked(
                "Backup folder access was revoked or is no longer writable. Choose the folder again in Settings."
            )
        }
        val expectedBytes = jsonBytes.size.toLong()
        val expectedHash = sha256Hex(jsonBytes)

        // Check space while keeping the existing verified file intact until commit completes.
        if (!ops.preflightFits(neededBytes = expectedBytes, keepExistingBytes = expectedBytes)) {
            return PublishResult.LowStorage(
                "Not enough free storage to create a new verified backup while keeping the previous file."
            )
        }

        // First retry cleaning up any previously committed-away old automatic backup if safe.
        if (previousCleanupPendingDocId.isNotBlank() &&
            previousCleanupPendingDocId != previousCommittedDocId
        ) {
            val stale = ops.findById(previousCleanupPendingDocId)
            if (stale == null || ops.deleteDocument(stale)) {
                onClearPendingCleanup()
            }
        }

        // Choose a collision-free final dated filename.
        var finalName = formatAutoBackupFilename(epochMs, zoneId)
        if (ops.findByName(finalName) != null) {
            val token = UUID.randomUUID().toString().replace("-", "").take(6)
            finalName = formatAutoBackupFilename(epochMs, zoneId, collisionSuffix = token)
            if (ops.findByName(finalName) != null) {
                return PublishResult.PublishFailed("Could not choose a unique filename for the new backup.")
            }
        }

        val tempToken = UUID.randomUUID().toString().replace("-", "").take(8)
        val tempName = ".${finalName}.$tempToken.tmp"

        // Try creating a temporary candidate document first; if unavailable, fall back cleanly
        // to writing directly under the unique final dated filename (never overwriting old file).
        var usedRenameFallback = false
        var candidateDoc: D? = ops.createDocument(tempName, "application/json")
        var candidateIsFinalName = false
        if (candidateDoc == null) {
            usedRenameFallback = true
            candidateDoc = ops.createDocument(finalName, "application/json")
            candidateIsFinalName = true
        }
        if (candidateDoc == null) {
            return PublishResult.WriteFailed("Could not create a backup file in the selected folder.")
        }

        val written = try {
            ops.writeAllBytes(candidateDoc, jsonBytes)
        } catch (_: Throwable) {
            -1L
        }
        if (written != expectedBytes) {
            runCatching { ops.deleteDocument(candidateDoc) }
            return PublishResult.WriteFailed("Backup write was incomplete. Your previous backup was kept.")
        }

        // Reopen and validate the candidate bytes before publishing/renaming.
        val readback = runCatching { ops.readAllBytes(candidateDoc) }.getOrNull()
        if (readback == null || !validateBackupJsonReadback(readback, expectedBytes, expectedHash)) {
            runCatching { ops.deleteDocument(candidateDoc) }
            return PublishResult.VerificationFailed("Backup readback verification failed. Your previous backup was kept.")
        }

        // Promote temp candidate to final dated filename if needed.
        val publishedDoc: D
        val publishedName: String
        if (candidateIsFinalName) {
            publishedDoc = candidateDoc
            publishedName = ops.displayNameOf(candidateDoc)?.takeIf { it.isNotBlank() } ?: finalName
        } else {
            val renamed = runCatching { ops.renameDocument(candidateDoc, finalName) }.getOrNull()
            if (renamed != null) {
                publishedDoc = renamed
                publishedName = ops.displayNameOf(renamed)?.takeIf { it.isNotBlank() } ?: finalName
                // SAF rename can change the URI; verify the final published document directly.
                val renamedBytes = runCatching { ops.readAllBytes(publishedDoc) }.getOrNull()
                if (renamedBytes == null || !validateBackupJsonReadback(renamedBytes, expectedBytes, expectedHash)) {
                    runCatching { ops.deleteDocument(publishedDoc) }
                    return PublishResult.VerificationFailed(
                        "Published backup verification failed after rename. Your previous backup was kept."
                    )
                }
            } else {
                // Provider does not support rename: create a new uniquely named final document directly.
                usedRenameFallback = true
                val fallbackFinal = ops.createDocument(finalName, "application/json")
                if (fallbackFinal == null) {
                    runCatching { ops.deleteDocument(candidateDoc) }
                    return PublishResult.PublishFailed("Could not publish the final backup file. Your previous backup was kept.")
                }
                val fallbackWritten = runCatching { ops.writeAllBytes(fallbackFinal, jsonBytes) }.getOrDefault(-1L)
                val fallbackBytes = if (fallbackWritten == expectedBytes) {
                    runCatching { ops.readAllBytes(fallbackFinal) }.getOrNull()
                } else null
                if (fallbackBytes == null || !validateBackupJsonReadback(fallbackBytes, expectedBytes, expectedHash)) {
                    runCatching { ops.deleteDocument(fallbackFinal) }
                    runCatching { ops.deleteDocument(candidateDoc) }
                    return PublishResult.VerificationFailed(
                        "Backup verification failed during publish. Your previous backup was kept."
                    )
                }
                // Remove temporary candidate only after final copy is verified.
                runCatching { ops.deleteDocument(candidateDoc) }
                publishedDoc = fallbackFinal
                publishedName = ops.displayNameOf(fallbackFinal)?.takeIf { it.isNotBlank() } ?: finalName
            }
        }

        val committedId = ops.idOf(publishedDoc)
        // Durably commit the new latest-success pointer BEFORE touching the previous backup.
        onCommitLatest(committedId, publishedName, expectedBytes, epochMs)

        // Delete ONLY the exact previously committed app-owned automatic backup document.
        var cleanupPendingOld = ""
        var cleanupWarning = ""
        if (previousCommittedDocId.isNotBlank() && previousCommittedDocId != committedId) {
            val prevDoc = ops.findById(previousCommittedDocId)
            if (prevDoc != null && !ops.isSameDoc(prevDoc, publishedDoc)) {
                val deleted = runCatching { ops.deleteDocument(prevDoc) }.getOrDefault(false)
                if (!deleted) {
                    cleanupPendingOld = previousCommittedDocId
                    cleanupWarning = "New backup saved, but the previous automatic backup could not be deleted yet. An extra old file remains."
                    onRecordPendingCleanup(previousCommittedDocId, cleanupWarning)
                }
            }
        }

        return PublishResult.Success(
            committedDocId = committedId,
            committedFileName = publishedName,
            bytesWritten = expectedBytes,
            sha256 = expectedHash,
            cleanupPendingOldUri = cleanupPendingOld,
            cleanupWarning = cleanupWarning,
            usedRenameFallback = usedRenameFallback
        )
    }
}
