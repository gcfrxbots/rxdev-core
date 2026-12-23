package com.keepebble.companion.pebble

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.keepebble.companion.KeepebbleApplication
import com.keepebble.core.auth.KeepAuthException
import java.util.concurrent.TimeUnit

/**
 * Battery-friendly hourly background sync worker so the encrypted Keep cache and
 * OAuth access token stay warm before the user opens Keepebble on their watch.
 */
class KeepPeriodicSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? KeepebbleApplication ?: return Result.success()
        if (!app.keepRepository.isSignedIn()) {
            cancel(applicationContext)
            return Result.success()
        }

        val syncRes = app.keepRepository.syncNow(forceFull = false, silent = true)
        app.keepRepository.flushPendingSnapshotSave()

        if (syncRes.isSuccess) {
            Log.d(TAG, "Hourly Keep background sync completed")
            return Result.success()
        }

        val err = syncRes.exceptionOrNull()
        if (err is KeepAuthException) {
            Log.w(TAG, "Hourly Keep background sync skipped: auth expired", err)
            return Result.success()
        }

        Log.w(TAG, "Hourly Keep background sync attempt ${runAttemptCount + 1} failed", err)
        return if (runAttemptCount < 2) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "KeepPeriodicSyncWorker"
        private const val WORK_NAME = "keepebble_hourly_keep_sync"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<KeepPeriodicSyncWorker>(
                1, TimeUnit.HOURS,
                15, TimeUnit.MINUTES,
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }
}
