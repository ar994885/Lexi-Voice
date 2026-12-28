package com.example.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafPromoteHelperTest {

    private class FakeSafOps(
        initialFiles: Map<String, ByteArray> = emptyMap(),
        var failCreateNames: Set<String> = emptySet(),
        var failWriteNames: Set<String> = emptySet(),
        var partialWriteBytes: Long? = null,
        var refuseRenameFrom: Set<String> = emptySet(),
        var refuseRenameTo: Set<String> = emptySet(),
        var renameOverride: Map<String, String> = emptyMap(),
        var payloadBytes: ByteArray = "NEW_AUDIO".toByteArray()
    ) : SafPromoteHelper.Ops<String> {
        val files = LinkedHashMap<String, ByteArray>(initialFiles)
        private var nextId = 1
        private val docToName = LinkedHashMap<String, String>()

        init {
            files.keys.forEach { name ->
                val id = "doc_${nextId++}"
                docToName[id] = name
            }
        }

        override fun findByName(name: String): String? =
            docToName.entries.firstOrNull { it.value == name }?.key

        override fun createDocument(name: String): String? {
            if (name in failCreateNames) return null
            val id = "doc_${nextId++}"
            docToName[id] = name
            files[name] = ByteArray(0)
            return id
        }

        override fun writeAllBytes(doc: String): Long {
            val name = docToName[doc] ?: return -1L
            if (name in failWriteNames) return 0L
            partialWriteBytes?.let { partial ->
                files[name] = payloadBytes.copyOf(partial.toInt().coerceIn(0, payloadBytes.size))
                return partial
            }
            files[name] = payloadBytes.copyOf()
            return payloadBytes.size.toLong()
        }

        override fun renameDocument(doc: String, newName: String): String? {
            val currentName = docToName[doc] ?: return null
            if (currentName in refuseRenameFrom || newName in refuseRenameTo) return null
            val effectiveName = renameOverride[newName] ?: newName
            if (files.containsKey(effectiveName)) return null
            val data = files.remove(currentName) ?: return null
            files[effectiveName] = data
            docToName[doc] = effectiveName
            return doc
        }

        override fun deleteDocument(doc: String): Boolean {
            val name = docToName.remove(doc) ?: return false
            files.remove(name)
            return true
        }

        override fun displayNameOf(doc: String): String? = docToName[doc]
    }

    @Test
    fun nullStagingCreate_returnsFailedAndPreservesExisting() {
        val ops = FakeSafOps(
            initialFiles = mapOf("001.mp3" to "OLD".toByteArray()),
            failCreateNames = setOf("001.mp3.lexi-tok1.part")
        )
        val res = SafPromoteHelper.writeAndPromote(
            displayName = "001.mp3",
            ops = ops,
            expectedBytes = ops.payloadBytes.size.toLong(),
            tokenProvider = { "tok1" }
        )
        assertTrue(res is SafPromoteHelper.Result.Failed)
        assertEquals("OLD", String(ops.files["001.mp3"]!!))
    }

    @Test
    fun failedStagingWrite_cleansStagingAndPreservesExisting() {
        val ops = FakeSafOps(
            initialFiles = mapOf("001.mp3" to "OLD".toByteArray()),
            failWriteNames = setOf("001.mp3.lexi-tok1.part")
        )
        val res = SafPromoteHelper.writeAndPromote(
            displayName = "001.mp3",
            ops = ops,
            expectedBytes = ops.payloadBytes.size.toLong(),
            tokenProvider = { "tok1" }
        )
        assertTrue(res is SafPromoteHelper.Result.Failed)
        assertFalse(ops.files.containsKey("001.mp3.lexi-tok1.part"))
        assertEquals("OLD", String(ops.files["001.mp3"]!!))
    }

    @Test
    fun partialWrite_rejectedAndCleansStagingAndPreservesExisting() {
        val ops = FakeSafOps(
            initialFiles = mapOf("001.mp3" to "OLD".toByteArray()),
            partialWriteBytes = 4L
        )
        val res = SafPromoteHelper.writeAndPromote(
            displayName = "001.mp3",
            ops = ops,
            expectedBytes = ops.payloadBytes.size.toLong(),
            tokenProvider = { "tok1" }
        )
        assertTrue(res is SafPromoteHelper.Result.Failed)
        assertFalse(ops.files.containsKey("001.mp3.lexi-tok1.part"))
        assertEquals("OLD", String(ops.files["001.mp3"]!!))
    }

    @Test
    fun preExistingUnknownPartAndBakFiles_areNeverDeleted() {
        val ops = FakeSafOps(
            initialFiles = mapOf(
                "001.mp3" to "OLD".toByteArray(),
                "001.mp3.part" to "UNKNOWN_PART".toByteArray(),
                "001.mp3.bak" to "UNKNOWN_BAK".toByteArray()
            )
        )
        val res = SafPromoteHelper.writeAndPromote(
            displayName = "001.mp3",
            ops = ops,
            expectedBytes = ops.payloadBytes.size.toLong(),
            tokenProvider = { "tx99" }
        )
        assertTrue(res is SafPromoteHelper.Result.Saved)
        assertEquals("NEW_AUDIO", String(ops.files["001.mp3"]!!))
        assertEquals("UNKNOWN_PART", String(ops.files["001.mp3.part"]!!))
        assertEquals("UNKNOWN_BAK", String(ops.files["001.mp3.bak"]!!))
    }

    @Test
    fun newFile_renameSuccess_savesCleanly() {
        val ops = FakeSafOps()
        val res = SafPromoteHelper.writeAndPromote("001.mp3", ops, expectedBytes = ops.payloadBytes.size.toLong())
        assertTrue(res is SafPromoteHelper.Result.Saved)
        res as SafPromoteHelper.Result.Saved
        assertEquals("001.mp3", res.fileName)
        assertFalse(res.usedAlternateName)
        assertEquals("NEW_AUDIO", String(ops.files["001.mp3"]!!))
        assertEquals(1, ops.files.size)
    }

    @Test
    fun newFile_providerRenamesWithSuffix_reportsActualFinalName() {
        val ops = FakeSafOps(
            renameOverride = mapOf("001.mp3" to "001 (1).mp3")
        )
        val res = SafPromoteHelper.writeAndPromote("001.mp3", ops, expectedBytes = ops.payloadBytes.size.toLong())
        assertTrue(res is SafPromoteHelper.Result.Saved)
        res as SafPromoteHelper.Result.Saved
        assertEquals("001 (1).mp3", res.fileName)
        assertTrue(res.usedAlternateName)
        assertEquals("NEW_AUDIO", String(ops.files["001 (1).mp3"]!!))
    }

    @Test
    fun newFile_refusedRename_directFallbackSuccess() {
        val ops = FakeSafOps(refuseRenameTo = setOf("001.mp3"))
        val res = SafPromoteHelper.writeAndPromote("001.mp3", ops, expectedBytes = ops.payloadBytes.size.toLong())
        assertTrue(res is SafPromoteHelper.Result.Saved)
        assertEquals("NEW_AUDIO", String(ops.files["001.mp3"]!!))
        assertEquals(1, ops.files.size)
    }

    @Test
    fun existingFile_refusedRenameAndFailedFallback_restoresOriginalIntact() {
        val ops = FakeSafOps(
            initialFiles = mapOf("001.mp3" to "ORIGINAL_VALID".toByteArray()),
            refuseRenameFrom = setOf("001.mp3.lexi-tok1.part"),
            failWriteNames = setOf("001.mp3")
        )
        val res = SafPromoteHelper.writeAndPromote(
            displayName = "001.mp3",
            ops = ops,
            expectedBytes = ops.payloadBytes.size.toLong(),
            tokenProvider = { "tok1" }
        )
        assertTrue(res is SafPromoteHelper.Result.Failed)
        assertTrue((res as SafPromoteHelper.Result.Failed).preservedPreviousFile)
        assertEquals("ORIGINAL_VALID", String(ops.files["001.mp3"]!!))
        assertEquals(1, ops.files.size)
    }

    @Test
    fun existingFile_failedRestore_preservesRecoveryBackupFile() {
        val ops = FakeSafOps(
            initialFiles = mapOf("001.mp3" to "ORIGINAL_VALID".toByteArray()),
            refuseRenameFrom = setOf("001.mp3.lexi-tok1.part", "001.mp3.lexi-tok1.bak"),
            failWriteNames = setOf("001.mp3")
        )
        val res = SafPromoteHelper.writeAndPromote(
            displayName = "001.mp3",
            ops = ops,
            expectedBytes = ops.payloadBytes.size.toLong(),
            tokenProvider = { "tok1" }
        )
        assertTrue(res is SafPromoteHelper.Result.Failed)
        res as SafPromoteHelper.Result.Failed
        assertFalse(res.preservedPreviousFile)
        assertEquals("001.mp3.lexi-tok1.bak", res.recoveryBackupName)
        assertEquals("ORIGINAL_VALID", String(ops.files["001.mp3.lexi-tok1.bak"]!!))
    }

    @Test
    fun existingFile_refusedBackupRename_savesAlternateWithoutDestroyingOriginal() {
        val ops = FakeSafOps(
            initialFiles = mapOf("001.mp3" to "KEEP_ME".toByteArray()),
            refuseRenameFrom = setOf("001.mp3")
        )
        val res = SafPromoteHelper.writeAndPromote("001.mp3", ops, expectedBytes = ops.payloadBytes.size.toLong())
        assertTrue(res is SafPromoteHelper.Result.Saved)
        res as SafPromoteHelper.Result.Saved
        assertTrue(res.usedAlternateName)
        assertEquals("001 (2).mp3", res.fileName)
        assertEquals("KEEP_ME", String(ops.files["001.mp3"]!!))
        assertEquals("NEW_AUDIO", String(ops.files["001 (2).mp3"]!!))
    }

    @Test
    fun canonicalSyncMap_refusedBackupRename_failsSafelyWithoutCreatingAlternate() {
        val ops = FakeSafOps(
            initialFiles = mapOf("sync_map.json" to "{\"old\":true}".toByteArray()),
            refuseRenameFrom = setOf("sync_map.json"),
            payloadBytes = "{\"new\":true}".toByteArray()
        )
        val res = SafPromoteHelper.writeAndPromote(
            displayName = "sync_map.json",
            ops = ops,
            expectedBytes = ops.payloadBytes.size.toLong(),
            allowAlternateName = false
        )
        assertTrue(res is SafPromoteHelper.Result.Failed)
        assertTrue((res as SafPromoteHelper.Result.Failed).preservedPreviousFile)
        assertEquals("{\"old\":true}", String(ops.files["sync_map.json"]!!))
        assertEquals(1, ops.files.size)
    }

    @Test
    fun existingFile_normalReplace_replacesAndRemovesBackup() {
        val ops = FakeSafOps(
            initialFiles = mapOf("001.mp3" to "OLD".toByteArray())
        )
        val res = SafPromoteHelper.writeAndPromote("001.mp3", ops, expectedBytes = ops.payloadBytes.size.toLong())
        assertTrue(res is SafPromoteHelper.Result.Saved)
        assertEquals("NEW_AUDIO", String(ops.files["001.mp3"]!!))
        assertEquals(1, ops.files.size)
    }
}
