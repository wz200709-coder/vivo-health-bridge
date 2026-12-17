package dev.akari.pulse.bridge.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Schedule definition for the bridge.
 *
 * One periodic job, one hour apart, with no network constraint: the whole point of this app is
 * that it never opens a socket, so a `NetworkType.CONNECTED` constraint would make the sync
 * dependent on something it does not use (and would silently stop on airplane mode).
 */
object SyncScheduler {
    const val PERIODIC_WORK_NAME = "vivo-health-bridge-periodic"
    const val MANUAL_WORK_NAME = "vivo-health-bridge-manual"

    private const val PERIOD_HOURS = 1L
    private const val BACKOFF_MINUTES = 15L

    fun ensurePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<HealthSyncWorker>(PERIOD_HOURS, TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<HealthSyncWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            MANUAL_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
