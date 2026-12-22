package com.keepebble.companion.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.keepebble.companion.KeepebbleApplication
import com.keepebble.companion.R
import com.keepebble.companion.ui.MainActivity
import java.util.concurrent.TimeUnit

/**
 * Periodically checks GitHub Releases/manifest.json for newer RxDev Pebble Core
 * or Pebble watchapp (.pbw) versions and notifies the user once per release.
 */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? KeepebbleApplication ?: return Result.success()
        val manager = app.updateManager
        if (!manager.uiState.value.autoCheckEnabled) {
            cancel(applicationContext)
            return Result.success()
        }

        val checkResult = manager.checkForUpdates(silent = true)
        val manifest = checkResult.getOrNull() ?: run {
            Log.d(TAG, "Background update check skipped or failed: ${checkResult.exceptionOrNull()?.message}")
            return Result.success()
        }

        val state = manager.uiState.value
        if (state.totalAvailableUpdates > 0 && manager.shouldNotifyForManifest(manifest)) {
            postUpdateNotification(state.totalAvailableUpdates, state.coreUpdateAvailable, state.availableWatchappUpdateCount)
            manager.recordNotifiedManifest(manifest)
        }
        return Result.success()
    }

    private fun postUpdateNotification(
        totalUpdates: Int,
        coreAvailable: Boolean,
        watchappUpdates: Int,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            nm.getNotificationChannel(CHANNEL_ID) == null
        ) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Software Updates",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Alerts when new RxDev Pebble Core or Pebble watchapp versions are on GitHub"
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, MainActivity.ROUTE_UPDATES)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            REQUEST_CODE_UPDATES,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val detail = buildList {
            if (coreAvailable) add("RxDev Pebble Core APK")
            if (watchappUpdates > 0) add("$watchappUpdates Pebble app(s)")
        }.joinToString(" + ").ifBlank { "$totalUpdates update(s)" }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("RxDev Update Available")
            .setContentText("$detail ready to install from GitHub")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val TAG = "RxUpdateCheckWorker"
        private const val WORK_NAME = "rxdev_github_update_check"
        private const val CHANNEL_ID = "rxdev_updates"
        private const val NOTIFICATION_ID = 4201
        private const val REQUEST_CODE_UPDATES = 4202

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                12, TimeUnit.HOURS,
                2, TimeUnit.HOURS,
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
