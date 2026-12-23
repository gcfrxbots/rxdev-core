package com.keepebble.companion.clairvoyance

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.keepebble.companion.KeepebbleApplication
import java.util.concurrent.TimeUnit

/**
 * Clears the saved parking location after the selected car Bluetooth device stays
 * continuously connected for 2 minutes.
 */
class ParkingClearWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = ClairvoyancePreferences(applicationContext)
        val settings = prefs.load()
        val connectedSince = settings.parkingBtConnectedSinceMs
        if (!settings.hasSavedParking || connectedSince <= 0L) {
            return Result.success()
        }

        val elapsedMs = System.currentTimeMillis() - connectedSince
        if (elapsedMs < MIN_CLEAR_ELAPSED_MS) {
            return Result.success()
        }

        Log.i(TAG, "Clearing saved parking spot after continuous BT connection (${elapsedMs / 1000}s)")
        prefs.update {
            it.copy(
                savedParkingLat = null,
                savedParkingLon = null,
                savedParkingAtMs = 0L,
            )
        }
        (applicationContext as? KeepebbleApplication)?.clairvoyanceModule?.onParkingStateChanged()
        return Result.success()
    }

    companion object {
        private const val TAG = "ParkingClearWorker"
        private const val UNIQUE_WORK_NAME = "rxdev_clairvoyance_parking_clear"
        const val CLEAR_DELAY_MS = 120_000L
        private const val MIN_CLEAR_ELAPSED_MS = 115_000L

        fun schedule(context: Context, delayMs: Long = CLEAR_DELAY_MS) {
            val req = OneTimeWorkRequestBuilder<ParkingClearWorker>()
                .setInitialDelay(delayMs.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
