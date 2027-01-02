package com.example.data.prefs

import org.json.JSONObject

const val ONBOARDING_SCHEMA_VERSION = 1

enum class OnboardingStep(val title: String) {
    WELCOME("Welcome"),
    NOTIFICATIONS("Notifications"),
    ALL_FILES("All files access"),
    AUDIO_MEDIA("Audio access"),
    FOLDER_EXCLUSIONS("Folder exclusions"),
    FLOATING_PLAYER("Floating player"),
    BATTERY("Battery restrictions"),
    AUTO_BACKUP("Automatic backup"),
    DONE("All set");

    companion object {
        fun fromStored(raw: String?): OnboardingStep =
            entries.firstOrNull { it.name == raw } ?: WELCOME
    }
}

/**
 * Computes the ordered welcome steps for the current edition and Android API level.
 * Standard and FOSS editions never include [OnboardingStep.ALL_FILES].
 */
fun buildOnboardingSteps(
    hasAllFilesScanCapability: Boolean,
    apiLevel: Int
): List<OnboardingStep> = buildList {
    add(OnboardingStep.WELCOME)
    if (apiLevel >= 33) {
        add(OnboardingStep.NOTIFICATIONS)
    }
    if (hasAllFilesScanCapability && apiLevel >= 30) {
        add(OnboardingStep.ALL_FILES)
    }
    add(OnboardingStep.AUDIO_MEDIA)
    add(OnboardingStep.FOLDER_EXCLUSIONS)
    add(OnboardingStep.FLOATING_PLAYER)
    add(OnboardingStep.BATTERY)
    add(OnboardingStep.AUTO_BACKUP)
    add(OnboardingStep.DONE)
}

/**
 * Determines whether the first-launch wizard should appear.
 * - Completed installs (`storedCompletedVersion >= currentVersion`) never replay the wizard.
 * - Interrupted installs (`inProgress == true`) always resume even if data or prefs appeared mid-setup.
 * - Unstarted installs with genuine existing user data auto-complete silently.
 */
fun shouldShowOnboarding(
    storedCompletedVersion: Int,
    currentVersion: Int = ONBOARDING_SCHEMA_VERSION,
    hasExistingUserData: Boolean,
    inProgress: Boolean = false
): Boolean {
    if (storedCompletedVersion >= currentVersion) return false
    if (inProgress) return true
    if (hasExistingUserData) return false
    return true
}

/**
 * Determines whether background library/folder scanning may run on startup.
 * Never scans while the welcome wizard is still in progress.
 */
fun shouldRunStartupBackgroundSync(
    onboarding: OnboardingState,
    hasExistingUserData: Boolean,
    currentVersion: Int = ONBOARDING_SCHEMA_VERSION
): Boolean {
    if (onboarding.completedVersion >= currentVersion) return true
    if (onboarding.inProgress) return false
    return hasExistingUserData
}

data class OnboardingState(
    val completedVersion: Int = 0,
    val currentStep: OnboardingStep = OnboardingStep.WELCOME,
    val inProgress: Boolean = false
)

enum class AutoBackupFrequency(val hours: Long?, val label: String) {
    EVERY_HOUR(1L, "Every hour"),
    EVERY_6_HOURS(6L, "Every 6 hours"),
    EVERY_12_HOURS(12L, "Every 12 hours"),
    EVERY_DAY(24L, "Every day"),
    EVERY_WEEK(168L, "Every week"),
    OFF(null, "Off");

    companion object {
        fun fromStored(raw: String?): AutoBackupFrequency =
            entries.firstOrNull { it.name == raw } ?: EVERY_DAY
    }
}

data class AutoBackupState(
    val enabled: Boolean = false,
    val treeUri: String = "",
    val folderDisplayName: String = "",
    val frequency: AutoBackupFrequency = AutoBackupFrequency.EVERY_DAY,
    val lastSuccessEpochMs: Long = 0L,
    val lastSuccessFileName: String = "",
    val lastSuccessDocUri: String = "",
    val lastSuccessBytes: Long = 0L,
    val lastError: String = "",
    val lastErrorIsPermissionRevoked: Boolean = false,
    val pendingCleanupOldUri: String = "",
    val pendingCleanupWarning: String = "",
    val lastAttemptEpochMs: Long = 0L
) {
    val isScheduled: Boolean
        get() = enabled && treeUri.isNotBlank() && frequency.hours != null

    fun encode(): String = JSONObject()
        .put("enabled", enabled)
        .put("treeUri", treeUri)
        .put("folderDisplayName", folderDisplayName)
        .put("frequency", frequency.name)
        .put("lastSuccessEpochMs", lastSuccessEpochMs)
        .put("lastSuccessFileName", lastSuccessFileName)
        .put("lastSuccessDocUri", lastSuccessDocUri)
        .put("lastSuccessBytes", lastSuccessBytes)
        .put("lastError", lastError)
        .put("lastErrorIsPermissionRevoked", lastErrorIsPermissionRevoked)
        .put("pendingCleanupOldUri", pendingCleanupOldUri)
        .put("pendingCleanupWarning", pendingCleanupWarning)
        .put("lastAttemptEpochMs", lastAttemptEpochMs)
        .toString()

    companion object {
        fun decode(raw: String?): AutoBackupState {
            if (raw.isNullOrBlank()) return AutoBackupState()
            return runCatching {
                val j = JSONObject(raw)
                AutoBackupState(
                    enabled = j.optBoolean("enabled", false),
                    treeUri = j.optString("treeUri", ""),
                    folderDisplayName = j.optString("folderDisplayName", ""),
                    frequency = AutoBackupFrequency.fromStored(j.optString("frequency", AutoBackupFrequency.EVERY_DAY.name)),
                    lastSuccessEpochMs = j.optLong("lastSuccessEpochMs", 0L).coerceAtLeast(0L),
                    lastSuccessFileName = j.optString("lastSuccessFileName", ""),
                    lastSuccessDocUri = j.optString("lastSuccessDocUri", ""),
                    lastSuccessBytes = j.optLong("lastSuccessBytes", 0L).coerceAtLeast(0L),
                    lastError = j.optString("lastError", ""),
                    lastErrorIsPermissionRevoked = j.optBoolean("lastErrorIsPermissionRevoked", false),
                    pendingCleanupOldUri = j.optString("pendingCleanupOldUri", ""),
                    pendingCleanupWarning = j.optString("pendingCleanupWarning", ""),
                    lastAttemptEpochMs = j.optLong("lastAttemptEpochMs", 0L).coerceAtLeast(0L)
                )
            }.getOrDefault(AutoBackupState())
        }
    }
}
