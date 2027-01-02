package com.example.ui

import com.example.data.prefs.AutoBackupFrequency
import com.example.data.prefs.AutoBackupState
import com.example.data.prefs.ONBOARDING_SCHEMA_VERSION
import com.example.data.prefs.OnboardingState
import com.example.data.prefs.OnboardingStep
import com.example.data.prefs.buildOnboardingSteps
import com.example.data.prefs.shouldRunStartupBackgroundSync
import com.example.data.prefs.shouldShowOnboarding
import com.example.data.repo.AutoBackupEngine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class OnboardingAndAutoBackupTest {

    @Test
    fun buildOnboardingSteps_gatesAllFilesToProAndNotificationsToApi33() {
        val proApi34 = buildOnboardingSteps(hasAllFilesScanCapability = true, apiLevel = 34)
        assertTrue(OnboardingStep.ALL_FILES in proApi34)
        assertTrue(OnboardingStep.NOTIFICATIONS in proApi34)
        assertEquals(OnboardingStep.WELCOME, proApi34.first())
        assertEquals(OnboardingStep.DONE, proApi34.last())
        assertEquals(9, proApi34.size)

        val standardApi34 = buildOnboardingSteps(hasAllFilesScanCapability = false, apiLevel = 34)
        assertFalse(OnboardingStep.ALL_FILES in standardApi34)
        assertTrue(OnboardingStep.NOTIFICATIONS in standardApi34)
        assertEquals(8, standardApi34.size)

        val fossApi28 = buildOnboardingSteps(hasAllFilesScanCapability = false, apiLevel = 28)
        assertFalse(OnboardingStep.ALL_FILES in fossApi28)
        assertFalse(OnboardingStep.NOTIFICATIONS in fossApi28)
        assertTrue(OnboardingStep.AUTO_BACKUP in fossApi28)
        assertEquals(7, fossApi28.size)
    }

    @Test
    fun shouldShowOnboarding_onlyShowsOnCleanInstall() {
        assertTrue(shouldShowOnboarding(storedCompletedVersion = 0, hasExistingUserData = false))
        assertFalse(shouldShowOnboarding(storedCompletedVersion = 0, hasExistingUserData = true))
        assertFalse(shouldShowOnboarding(storedCompletedVersion = ONBOARDING_SCHEMA_VERSION, hasExistingUserData = false))
        assertFalse(shouldShowOnboarding(storedCompletedVersion = ONBOARDING_SCHEMA_VERSION + 1, hasExistingUserData = false))
    }

    @Test
    fun shouldShowOnboarding_resumesInterruptedEvenIfDataAppearsAndIgnoresCompleted() {
        assertTrue(
            shouldShowOnboarding(
                storedCompletedVersion = 0,
                hasExistingUserData = false,
                inProgress = true
            )
        )
        assertTrue(
            shouldShowOnboarding(
                storedCompletedVersion = 0,
                hasExistingUserData = true,
                inProgress = true
            )
        )
        assertFalse(
            shouldShowOnboarding(
                storedCompletedVersion = ONBOARDING_SCHEMA_VERSION,
                hasExistingUserData = false,
                inProgress = true
            )
        )
    }

    @Test
    fun shouldRunStartupBackgroundSync_blocksFreshAndInProgressButAllowsExistingAndCompleted() {
        assertFalse(shouldRunStartupBackgroundSync(OnboardingState(), hasExistingUserData = false))
        assertFalse(
            shouldRunStartupBackgroundSync(
                OnboardingState(completedVersion = 0, currentStep = OnboardingStep.AUDIO_MEDIA, inProgress = true),
                hasExistingUserData = true
            )
        )
        assertTrue(
            shouldRunStartupBackgroundSync(
                OnboardingState(completedVersion = 0, inProgress = false),
                hasExistingUserData = true
            )
        )
        assertTrue(
            shouldRunStartupBackgroundSync(
                OnboardingState(completedVersion = ONBOARDING_SCHEMA_VERSION, inProgress = false),
                hasExistingUserData = false
            )
        )
    }

    @Test
    fun autoBackupState_roundTripsAndHandlesCorruptJsonSafely() {
        val original = AutoBackupState(
            enabled = true,
            treeUri = "content://provider/tree/backup",
            folderDisplayName = "LexiBackups",
            frequency = AutoBackupFrequency.EVERY_6_HOURS,
            lastSuccessEpochMs = 1_700_000_000_000L,
            lastSuccessFileName = "LexiVoice_Backup_2027-01-02_04-56-24.json",
            lastSuccessDocUri = "content://provider/doc/1",
            lastSuccessBytes = 4096L,
            lastError = "Retry later",
            lastErrorIsPermissionRevoked = false,
            pendingCleanupOldUri = "content://provider/doc/0",
            pendingCleanupWarning = "Old file remains",
            lastAttemptEpochMs = 1_700_000_005_000L
        )
        assertTrue(original.isScheduled)
        assertEquals(original, AutoBackupState.decode(original.encode()))
        assertEquals(AutoBackupState(), AutoBackupState.decode("{bad json"))
        assertEquals(AutoBackupFrequency.EVERY_DAY, AutoBackupState().frequency)
        assertFalse(original.copy(frequency = AutoBackupFrequency.OFF).isScheduled)
    }

    @Test
    fun formatAutoBackupFilename_isSortableSafeAndSupportsCollisionSuffix() {
        val ts = 1_798_865_784_000L // 2027-01-02T04:56:24Z
        val name = AutoBackupEngine.formatAutoBackupFilename(ts, ZoneOffset.UTC)
        assertEquals("LexiVoice_Backup_2027-01-02_04-56-24.json", name)

        val suffixed = AutoBackupEngine.formatAutoBackupFilename(ts, ZoneOffset.UTC, collisionSuffix = "ab/12*cd")
        assertEquals("LexiVoice_Backup_2027-01-02_04-56-24_ab12cd.json", suffixed)
    }

    @Test
    fun publishAndRotate_commitsBeforeDeletingOldAndNeverTouchesManualFiles() {
        val ops = FakeBackupOps()
        val manualId = ops.seedFile("manual_export.json", validPayload(1))
        val events = mutableListOf<String>()
        var committedId = ""
        var committedName = ""

        val first = AutoBackupEngine.publishAndRotate(
            jsonBytes = validPayload(10),
            previousCommittedDocId = "",
            previousCleanupPendingDocId = "",
            epochMs = 1_798_865_784_000L,
            zoneId = ZoneOffset.UTC,
            ops = ops,
            onCommitLatest = { id, name, _, _ ->
                events += "commit:$name"
                committedId = id
                committedName = name
            }
        )
        assertTrue(first is AutoBackupEngine.PublishResult.Success)
        assertNotNull(ops.findById(manualId))
        assertNotNull(ops.findById(committedId))

        val prevId = committedId
        val second = AutoBackupEngine.publishAndRotate(
            jsonBytes = validPayload(20),
            previousCommittedDocId = prevId,
            previousCleanupPendingDocId = "",
            epochMs = 1_798_869_384_000L,
            zoneId = ZoneOffset.UTC,
            ops = ops,
            onCommitLatest = { id, name, _, _ ->
                // Old file MUST still exist when new latest URI is durably committed!
                assertNotNull("Previous backup must survive until commit", ops.findById(prevId))
                events += "commit:$name"
                committedId = id
                committedName = name
            }
        )
        assertTrue(second is AutoBackupEngine.PublishResult.Success)
        assertNull("Old auto backup should be deleted after commit", ops.findById(prevId))
        assertNotNull("New auto backup must remain", ops.findById(committedId))
        assertNotNull("Manual JSON must never be deleted", ops.findById(manualId))
        assertTrue(committedName.startsWith("LexiVoice_Backup_2027-01-02_05-56-24"))
    }

    @Test
    fun publishAndRotate_preservesOldBackupOnLowStorageCorruptReadbackAndRevokedPermission() {
        val ops = FakeBackupOps()
        val oldId = ops.seedFile("LexiVoice_Backup_2027-01-02_04-00-00.json", validPayload(1))

        // Low storage
        ops.hasEnoughSpace = false
        var committed = false
        val low = AutoBackupEngine.publishAndRotate(
            jsonBytes = validPayload(2),
            previousCommittedDocId = oldId,
            previousCleanupPendingDocId = "",
            epochMs = 1_798_865_784_000L,
            zoneId = ZoneOffset.UTC,
            ops = ops,
            onCommitLatest = { _, _, _, _ -> committed = true }
        )
        assertTrue(low is AutoBackupEngine.PublishResult.LowStorage)
        assertFalse(committed)
        assertNotNull(ops.findById(oldId))

        // Corrupt readback
        ops.hasEnoughSpace = true
        ops.corruptReadback = true
        val corrupt = AutoBackupEngine.publishAndRotate(
            jsonBytes = validPayload(3),
            previousCommittedDocId = oldId,
            previousCleanupPendingDocId = "",
            epochMs = 1_798_865_784_000L,
            zoneId = ZoneOffset.UTC,
            ops = ops,
            onCommitLatest = { _, _, _, _ -> committed = true }
        )
        assertTrue(corrupt is AutoBackupEngine.PublishResult.VerificationFailed)
        assertFalse(committed)
        assertNotNull(ops.findById(oldId))
        assertEquals("No temp files left behind", 1, ops.files.size)

        // Permission revoked
        ops.corruptReadback = false
        ops.writable = false
        val revoked = AutoBackupEngine.publishAndRotate(
            jsonBytes = validPayload(4),
            previousCommittedDocId = oldId,
            previousCleanupPendingDocId = "",
            epochMs = 1_798_865_784_000L,
            zoneId = ZoneOffset.UTC,
            ops = ops,
            onCommitLatest = { _, _, _, _ -> committed = true }
        )
        assertTrue(revoked is AutoBackupEngine.PublishResult.PermissionRevoked)
        assertTrue((revoked as AutoBackupEngine.PublishResult.Failure).isPermissionRevoked)
        assertFalse(committed)
        assertNotNull(ops.findById(oldId))
    }

    @Test
    fun publishAndRotate_handlesNoRenameProviderAndRetriesPendingOldDelete() {
        val ops = FakeBackupOps().apply {
            allowRename = false
            failDeleteIds.add("doc_1")
        }
        val oldId = ops.seedFile("LexiVoice_Backup_2027-01-02_03-00-00.json", validPayload(1))
        assertEquals("doc_1", oldId)

        var recordedPending = ""
        var latestId = ""
        val first = AutoBackupEngine.publishAndRotate(
            jsonBytes = validPayload(2),
            previousCommittedDocId = oldId,
            previousCleanupPendingDocId = "",
            epochMs = 1_798_865_784_000L,
            zoneId = ZoneOffset.UTC,
            ops = ops,
            onCommitLatest = { id, _, _, _ -> latestId = id },
            onRecordPendingCleanup = { id, _ -> recordedPending = id }
        )
        assertTrue(first is AutoBackupEngine.PublishResult.Success)
        assertTrue((first as AutoBackupEngine.PublishResult.Success).usedRenameFallback)
        assertEquals(oldId, recordedPending)
        assertTrue(first.cleanupWarning.isNotBlank())
        assertNotNull(ops.findById(oldId))
        assertNotNull(ops.findById(latestId))

        // Next run clears the pending old file once deletion succeeds.
        ops.failDeleteIds.clear()
        var cleared = false
        val second = AutoBackupEngine.publishAndRotate(
            jsonBytes = validPayload(3),
            previousCommittedDocId = latestId,
            previousCleanupPendingDocId = recordedPending,
            epochMs = 1_798_869_384_000L,
            zoneId = ZoneOffset.UTC,
            ops = ops,
            onCommitLatest = { id, _, _, _ -> latestId = id },
            onClearPendingCleanup = { cleared = true }
        )
        assertTrue(second is AutoBackupEngine.PublishResult.Success)
        assertTrue(cleared)
        assertNull(ops.findById(oldId))
        assertNotNull(ops.findById(latestId))
    }

    private fun validPayload(seed: Int): ByteArray = JSONObject()
        .put("version", 3)
        .put("exportedAt", 1_798_865_784_000L + seed)
        .put("pronunciationRules", JSONArray())
        .put("bookmarks", JSONArray())
        .toString()
        .toByteArray(Charsets.UTF_8)

    private class FakeBackupOps : AutoBackupEngine.Ops<String> {
        data class Entry(var name: String, var bytes: ByteArray)
        val files = linkedMapOf<String, Entry>()
        private var seq = 1
        var writable = true
        var hasEnoughSpace = true
        var corruptReadback = false
        var allowRename = true
        val failDeleteIds = mutableSetOf<String>()

        fun seedFile(name: String, bytes: ByteArray): String {
            val id = "doc_${seq++}"
            files[id] = Entry(name, bytes.copyOf())
            return id
        }

        override fun canWrite(): Boolean = writable
        override fun preflightFits(neededBytes: Long, keepExistingBytes: Long): Boolean = hasEnoughSpace
        override fun findByName(name: String): String? = files.entries.firstOrNull { it.value.name == name }?.key
        override fun createDocument(name: String, mimeType: String): String? =
            if (!writable) null else seedFile(name, ByteArray(0))
        override fun writeAllBytes(doc: String, bytes: ByteArray): Long {
            val entry = files[doc] ?: return -1L
            entry.bytes = bytes.copyOf()
            return bytes.size.toLong()
        }
        override fun readAllBytes(doc: String): ByteArray? {
            val entry = files[doc] ?: return null
            if (corruptReadback) return entry.bytes.copyOf(maxOf(1, entry.bytes.size - 3))
            return entry.bytes.copyOf()
        }
        override fun renameDocument(doc: String, newName: String): String? {
            if (!allowRename) return null
            val entry = files[doc] ?: return null
            // Simulate SAF rename changing the URI!
            files.remove(doc)
            val newId = "doc_${seq++}"
            files[newId] = Entry(newName, entry.bytes.copyOf())
            return newId
        }
        override fun deleteDocument(doc: String): Boolean {
            if (doc in failDeleteIds) return false
            return files.remove(doc) != null
        }
        override fun displayNameOf(doc: String): String? = files[doc]?.name
        override fun idOf(doc: String): String = doc
        override fun findById(id: String): String? = if (id in files) id else null
    }
}
