package com.rxdev.clairvoyance

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class ArrivalCheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val questId = inputData.getString(KEY_QUEST_ID) ?: return Result.success()
        val questTitle = inputData.getString(KEY_QUEST_TITLE) ?: return Result.success()
        val locLabel = inputData.getString(KEY_LOC_LABEL) ?: "your destination"

        val st = ClairvoyanceStore(applicationContext).load()
        if (!st.arrivalNotifyEnabled || st.activeQuestId != questId) return Result.success()
        if (locLabel.equals("Home", ignoreCase = true)) return Result.success()

        val nm = applicationContext.getSystemService(NotificationManager::class.java)
            ?: return Result.success()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Quest Arrivals", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val openIntent = Intent(applicationContext, ClairvoyanceMainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_COMPLETE_PROMPT_QUEST_ID, questId)
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            questId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Quest Nearby: $questTitle")
            .setContentText("You've been at $locLabel for 5 min. Did you complete it?")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(questId.hashCode(), notif)
        return Result.success()
    }

    companion object {
        private const val CHANNEL_ID = "clairvoyance_arrivals"
        private const val KEY_QUEST_ID = "quest_id"
        private const val KEY_QUEST_TITLE = "quest_title"
        private const val KEY_LOC_LABEL = "loc_label"
        const val EXTRA_COMPLETE_PROMPT_QUEST_ID = "complete_prompt_quest_id"

        fun scheduleFiveMinPrompt(context: Context, questId: String, questTitle: String, locLabel: String) {
            val req = OneTimeWorkRequestBuilder<ArrivalCheckWorker>()
                .setInitialDelay(5L, TimeUnit.MINUTES)
                .setInputData(
                    Data.Builder()
                        .putString(KEY_QUEST_ID, questId)
                        .putString(KEY_QUEST_TITLE, questTitle)
                        .putString(KEY_LOC_LABEL, locLabel)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "arrival_$questId",
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}
