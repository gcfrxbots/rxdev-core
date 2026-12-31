package com.keepebble.companion.pebble

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.keepebble.companion.KeepebbleApplication
import java.util.concurrent.TimeUnit

/**
 * Self-healing 15-minute WorkManager backup ensuring KeepSyncForegroundService stays alive
 * and the Pebble app receives a silent wake probe if HyperOS killed our process.
 */
class PebbleWatchdogWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val cfg = PebbleWatchdogPreferences(applicationContext).loadConfig()
        if (!cfg.enabled) {
            cancel(applicationContext)
            return Result.success()
        }

        KeepSyncForegroundService.startAlwaysOn(applicationContext)
        (applicationContext as? KeepebbleApplication)
            ?.pebbleWatchdogManager
            ?.triggerKeepWarmProbeFromWorker()
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "rxdev_pebble_watchdog_keepalive"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<PebbleWatchdogWorker>(
                15, TimeUnit.MINUTES,
            ).build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }
}
