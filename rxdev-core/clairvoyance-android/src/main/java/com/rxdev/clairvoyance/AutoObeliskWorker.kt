package com.rxdev.clairvoyance

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class AutoObeliskWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val store = ClairvoyanceStore(applicationContext)
        val st = store.load()
        if (!st.autoObeliskEnabled) return Result.success()

        val repo = (applicationContext as? ClairvoyanceApp)?.repository ?: return Result.success()
        val items = repo.runAutoObeliskCheck()
        if (items.isEmpty()) return Result.success()

        // Non-intrusive notification summarizing the highest-importance discovered quests
        val sorted = items.sortedByDescending { it.importance }
        val summary = when (sorted.size) {
            1 -> "${sorted[0].title} (P${sorted[0].importance})"
            2 -> "${sorted[0].title}, ${sorted[1].title}"
            else -> "${sorted[0].title}, ${sorted[1].title} (+${sorted.size - 2} more)"
        }

        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Obelisk Discoveries", NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
            val openIntent = Intent(applicationContext, ClairvoyanceMainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_OBELISK_SUGGESTIONS, true)
            }
            val pi = PendingIntent.getActivity(
                applicationContext,
                NOTIF_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("The Obelisk found new quests for you")
                .setContentText(summary)
                .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIF_ID, notif)
        }

        // Also push to Pebble so connected watches pop into ModeOracle with the new quests
        repo.pushOracleSuggestionsToWatch(sorted)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "clairvoyance_auto_obelisk"
        private const val CHANNEL_ID = "clairvoyance_obelisk"
        private const val NOTIF_ID = 4201
        const val EXTRA_OPEN_OBELISK_SUGGESTIONS = "open_obelisk_suggestions"

        val ALLOWED_HOURS = listOf(3, 6, 24, 48)

        fun scheduleOrCancel(context: Context, enabled: Boolean, intervalHours: Int) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val hours = if (intervalHours in ALLOWED_HOURS) intervalHours else 6
            val req = PeriodicWorkRequestBuilder<AutoObeliskWorker>(hours.toLong(), TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
