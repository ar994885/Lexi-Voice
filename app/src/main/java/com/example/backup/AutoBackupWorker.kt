package com.example.backup

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.LexiVoiceApplication
import com.example.data.prefs.AutoBackupState
import java.util.concurrent.TimeUnit

/**
 * Single unique WorkManager worker for periodic, best-effort automatic JSON backups.
 *
 * Never uses exact alarms or foreground-service escalation. Distinguishes revoked SAF
 * permissions (no infinite retry) from transient storage/provider failures (bounded backoff).
 */
class AutoBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? LexiVoiceApplication ?: return Result.failure()
        val outcome = app.backupSyncRepository.runAutomaticBackupOnce()
        return when {
            outcome.succeeded -> Result.success()
            outcome.skippedDisabled -> Result.success()
            outcome.permissionRevoked -> Result.failure()
            runAttemptCount >= MAX_RETRY_ATTEMPTS -> Result.failure()
            else -> Result.retry()
        }
    }

    companion object {
        const val PERIODIC_WORK_NAME = "lexivoice_periodic_auto_backup"
        const val IMMEDIATE_WORK_NAME = "lexivoice_immediate_auto_backup"
        private const val MAX_RETRY_ATTEMPTS = 3

        fun reconcileSchedule(context: Context, state: AutoBackupState) {
            val wm = WorkManager.getInstance(context)
            val hours = state.frequency.hours
            if (!state.enabled || state.treeUri.isBlank() || hours == null) {
                wm.cancelUniqueWork(PERIODIC_WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(hours, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun enqueueImmediate(context: Context) {
            val request = OneTimeWorkRequestBuilder<AutoBackupWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5L, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
