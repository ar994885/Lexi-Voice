package com.example.export

import java.util.UUID

/**
 * Pure, testable staging-and-promotion algorithm for SAF writes (F02).
 *
 * Unlike predictable `$name.part` / `$name.bak` handling, this implementation:
 * 1. Allocates unique transaction-owned staging and backup names and never deletes
 *    pre-existing unknown files.
 * 2. Verifies the full expected byte count was written before promoting.
 * 3. Reads back provider-returned actual filenames after create/rename so callers
 *    record the real saved name if a provider appends a collision suffix.
 * 4. Preserves the recovery backup untouched if restoring the original file fails.
 */
object SafPromoteHelper {

    /**
     * Abstraction over a SAF folder so JVM unit tests can inject null creates,
     * refused renames, partial writes, provider renames, and failed restores.
     */
    interface Ops<UriT> {
        fun findByName(name: String): UriT?
        fun createDocument(name: String): UriT?
        /** Writes full payload and returns number of bytes written (<= 0 means failure). */
        fun writeAllBytes(doc: UriT): Long
        fun renameDocument(doc: UriT, newName: String): UriT?
        fun deleteDocument(doc: UriT): Boolean
        /** Optional provider-reported display name for [doc] after create/rename. */
        fun displayNameOf(doc: UriT): String? = null
    }

    sealed class Result<out UriT> {
        data class Saved<UriT>(
            val uri: UriT,
            val fileName: String,
            val bytesWritten: Long,
            val usedAlternateName: Boolean = false
        ) : Result<UriT>()

        data class Failed(
            val reason: String,
            val preservedPreviousFile: Boolean = false,
            val recoveryBackupName: String? = null
        ) : Result<Nothing>()
    }

    fun <UriT> writeAndPromote(
        displayName: String,
        ops: Ops<UriT>,
        expectedBytes: Long = -1L,
        allowAlternateName: Boolean = true,
        tokenProvider: () -> String = { UUID.randomUUID().toString().replace("-", "").take(12) }
    ): Result<UriT> {
        if (expectedBytes == 0L) {
            return Result.Failed("Refusing to write empty payload for '$displayName'.")
        }

        val stagingName = allocateUniqueTempName(displayName, "part", ops, tokenProvider)
            ?: return Result.Failed("Could not allocate a unique temporary file name for '$displayName'.")
        val stagingDoc = ops.createDocument(stagingName)
            ?: return Result.Failed("Could not create temporary file '$stagingName'.")

        val stagedBytes = ops.writeAllBytes(stagingDoc)
        if (!isCompleteWrite(stagedBytes, expectedBytes)) {
            ops.deleteDocument(stagingDoc)
            return Result.Failed("Failed writing complete data to temporary file '$stagingName'.")
        }

        val existingFinal = ops.findByName(displayName)
        if (existingFinal == null) {
            // Fast path: no previous final file exists.
            val renamed = ops.renameDocument(stagingDoc, displayName)
            if (renamed != null) {
                val actualName = resolveActualName(renamed, displayName, ops)
                return Result.Saved(
                    uri = renamed,
                    fileName = actualName,
                    bytesWritten = stagedBytes,
                    usedAlternateName = actualName != displayName
                )
            }
            // Provider refused rename: try writing directly to final name before removing staging.
            val directFinal = ops.createDocument(displayName)
            if (directFinal != null) {
                val directBytes = ops.writeAllBytes(directFinal)
                if (isCompleteWrite(directBytes, expectedBytes)) {
                    val actualName = resolveActualName(directFinal, displayName, ops)
                    if (allowAlternateName || actualName == displayName) {
                        ops.deleteDocument(stagingDoc)
                        return Result.Saved(
                            uri = directFinal,
                            fileName = actualName,
                            bytesWritten = directBytes,
                            usedAlternateName = actualName != displayName
                        )
                    }
                    ops.deleteDocument(directFinal)
                } else {
                    ops.deleteDocument(directFinal)
                }
            }
            ops.deleteDocument(stagingDoc)
            return Result.Failed("Could not save '$displayName' in the selected folder.")
        }

        // Previous valid file exists! Never delete it until replacement is safely in place.
        val backupName = allocateUniqueTempName(displayName, "bak", ops, tokenProvider)
        if (backupName == null) {
            ops.deleteDocument(stagingDoc)
            return Result.Failed(
                reason = "Could not allocate a unique backup name for '$displayName'; previous file was preserved.",
                preservedPreviousFile = true
            )
        }
        val movedBackup = ops.renameDocument(existingFinal, backupName)

        if (movedBackup != null) {
            val actualBackupName = resolveActualName(movedBackup, backupName, ops)
            val promoted = ops.renameDocument(stagingDoc, displayName)
            if (promoted != null) {
                val actualName = resolveActualName(promoted, displayName, ops)
                if (allowAlternateName || actualName == displayName) {
                    ops.deleteDocument(movedBackup)
                    return Result.Saved(
                        uri = promoted,
                        fileName = actualName,
                        bytesWritten = stagedBytes,
                        usedAlternateName = actualName != displayName
                    )
                }
                // Canonical target required, but provider renamed the promoted file.
                ops.deleteDocument(promoted)
                val restored = ops.renameDocument(movedBackup, displayName) != null
                return Result.Failed(
                    reason = if (restored) {
                        "Provider renamed '$displayName' to '$actualName'; kept previous file."
                    } else {
                        "Provider renamed '$displayName' to '$actualName'; previous file kept as '$actualBackupName'."
                    },
                    preservedPreviousFile = restored,
                    recoveryBackupName = if (restored) null else actualBackupName
                )
            }
            // Rename of staged file failed: try fallback copy into final name while backup still exists.
            val fallbackFinal = ops.createDocument(displayName)
            if (fallbackFinal != null) {
                val fallbackBytes = ops.writeAllBytes(fallbackFinal)
                if (isCompleteWrite(fallbackBytes, expectedBytes)) {
                    val actualName = resolveActualName(fallbackFinal, displayName, ops)
                    if (allowAlternateName || actualName == displayName) {
                        ops.deleteDocument(stagingDoc)
                        ops.deleteDocument(movedBackup)
                        return Result.Saved(
                            uri = fallbackFinal,
                            fileName = actualName,
                            bytesWritten = fallbackBytes,
                            usedAlternateName = actualName != displayName
                        )
                    }
                    ops.deleteDocument(fallbackFinal)
                } else {
                    ops.deleteDocument(fallbackFinal)
                }
            }
            // Restore original file intact; never delete movedBackup if restore fails.
            ops.deleteDocument(stagingDoc)
            val restored = ops.renameDocument(movedBackup, displayName) != null
            return Result.Failed(
                reason = if (restored) {
                    "Could not replace existing '$displayName'; kept previous file."
                } else {
                    "Could not replace existing '$displayName'; recovery copy preserved as '$actualBackupName'."
                },
                preservedPreviousFile = restored,
                recoveryBackupName = if (restored) null else actualBackupName
            )
        }

        // Provider refused renaming the existing file to backup: keep the existing file untouched.
        if (!allowAlternateName) {
            ops.deleteDocument(stagingDoc)
            return Result.Failed(
                reason = "Could not safely replace existing '$displayName'; previous file was preserved.",
                preservedPreviousFile = true
            )
        }

        // Attempt a safe distinct filename so neither old nor new audio is destroyed.
        val altName = alternateFileName(displayName, ops)
        val altDoc = ops.renameDocument(stagingDoc, altName)
        if (altDoc != null) {
            val actualName = resolveActualName(altDoc, altName, ops)
            return Result.Saved(altDoc, actualName, stagedBytes, usedAlternateName = true)
        }
        val altCreate = ops.createDocument(altName)
        if (altCreate != null) {
            val altBytes = ops.writeAllBytes(altCreate)
            if (isCompleteWrite(altBytes, expectedBytes)) {
                val actualName = resolveActualName(altCreate, altName, ops)
                ops.deleteDocument(stagingDoc)
                return Result.Saved(altCreate, actualName, altBytes, usedAlternateName = true)
            }
            ops.deleteDocument(altCreate)
        }
        ops.deleteDocument(stagingDoc)
        return Result.Failed(
            reason = "Could not replace existing '$displayName'; previous file was preserved.",
            preservedPreviousFile = true
        )
    }

    private fun isCompleteWrite(written: Long, expectedBytes: Long): Boolean {
        if (written <= 0L) return false
        return expectedBytes < 0L || written == expectedBytes
    }

    private fun <UriT> resolveActualName(doc: UriT, requestedName: String, ops: Ops<UriT>): String =
        ops.displayNameOf(doc)?.takeIf { it.isNotBlank() } ?: requestedName

    private fun <UriT> allocateUniqueTempName(
        displayName: String,
        roleSuffix: String,
        ops: Ops<UriT>,
        tokenProvider: () -> String
    ): String? {
        repeat(8) {
            val token = tokenProvider().trim().ifBlank { UUID.randomUUID().toString().replace("-", "").take(12) }
            val candidate = "$displayName.lexi-$token.$roleSuffix"
            if (ops.findByName(candidate) == null) return candidate
        }
        return null
    }

    private fun <UriT> alternateFileName(displayName: String, ops: Ops<UriT>): String {
        val dot = displayName.lastIndexOf('.')
        val stem = if (dot > 0) displayName.substring(0, dot) else displayName
        val ext = if (dot > 0) displayName.substring(dot) else ""
        for (attempt in 2..20) {
            val candidate = "$stem ($attempt)$ext"
            if (ops.findByName(candidate) == null) return candidate
        }
        return "$stem (${System.currentTimeMillis()})$ext"
    }
}
