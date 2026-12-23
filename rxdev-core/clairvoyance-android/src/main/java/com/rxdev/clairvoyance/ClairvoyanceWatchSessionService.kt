package com.rxdev.clairvoyance

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Strictly on-demand short-lived foreground service that keeps the Clairvoyance
 * process un-frozen while handling Pebble watch requests (Gemini Obelisk / Voice
 * Quest / live sync). Auto-stops as soon as activity finishes — zero idle battery draw.
 */
class ClairvoyanceWatchSessionService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var stopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val action = intent?.action ?: ACTION_KEEP_ALIVE
        val durationMs = intent?.getLongExtra(EXTRA_DURATION_MS, DEFAULT_KEEP_ALIVE_MS)
            ?: DEFAULT_KEEP_ALIVE_MS

        try {
            val notif = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to promote watch session FGS", t)
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_STOP_SOON -> scheduleStopInternal(CLOSE_GRACE_MS)
            else -> scheduleStopInternal(durationMs.coerceIn(5_000L, 60_000L))
        }
        return START_NOT_STICKY
    }

    private fun scheduleStopInternal(delayMs: Long) {
        stopJob?.cancel()
        stopJob = serviceScope.launch {
            delay(delayMs)
            ServiceCompat.stopForeground(this@ClairvoyanceWatchSessionService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        stopJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Watch Sync", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                },
            )
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, ClairvoyanceMainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            NOTIF_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Clairvoyance watch connected")
            .setContentText("Handling watch request…")
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "CvWatchSessionSvc"
        private const val CHANNEL_ID = "clairvoyance_watch_session"
        private const val NOTIF_ID = 4209
        private const val ACTION_KEEP_ALIVE = "com.rxdev.clairvoyance.WATCH_KEEP_ALIVE"
        private const val ACTION_STOP_SOON = "com.rxdev.clairvoyance.WATCH_STOP_SOON"
        private const val EXTRA_DURATION_MS = "duration_ms"
        const val DEFAULT_KEEP_ALIVE_MS = 45_000L
        private const val CLOSE_GRACE_MS = 5_000L

        fun startWatchActivity(context: Context, durationMs: Long = DEFAULT_KEEP_ALIVE_MS) {
            runCatching {
                val intent = Intent(context, ClairvoyanceWatchSessionService::class.java).apply {
                    action = ACTION_KEEP_ALIVE
                    putExtra(EXTRA_DURATION_MS, durationMs)
                }
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.w(TAG, "Failed to start watch session service", err)
            }
        }

        fun scheduleStop(context: Context) {
            runCatching {
                val intent = Intent(context, ClairvoyanceWatchSessionService::class.java).apply {
                    action = ACTION_STOP_SOON
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
