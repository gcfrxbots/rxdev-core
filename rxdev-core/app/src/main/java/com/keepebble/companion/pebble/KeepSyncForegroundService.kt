package com.keepebble.companion.pebble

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
import com.keepebble.companion.KeepebbleApplication
import com.keepebble.companion.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lightweight START_STICKY foreground service that keeps Keepebble responsive to
 * watch requests when Android restricts background execution. Does not poll on its own —
 * Google Keep syncs only happen when Keepebble is open on the watch.
 */
class KeepSyncForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var stopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        val action = intent?.action ?: ACTION_START_ALWAYS_ON

        // Call startForeground immediately on every start command to satisfy Android 15/16 FGS timing.
        val notification = buildNotification(alwaysOn = isAlwaysOnMode() || action == ACTION_START_ALWAYS_ON)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to promote foreground service", t)
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_STOP -> {
                stopJob?.cancel()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_ALWAYS_ON -> {
                stopJob?.cancel()
            }
            ACTION_START_WATCH_SESSION -> {
                stopJob?.cancel()
                if (!isAlwaysOnMode()) {
                    val intervalMs = (
                        (application as? KeepebbleApplication)
                            ?.credentialStore
                            ?.getWatchPreferences()
                            ?.syncIntervalSeconds ?: 15
                        ).coerceAtLeast(15) * 1000L
                    scheduleSelfStop(maxOf(SESSION_INACTIVITY_STOP_MS, intervalMs + 20_000L))
                }
            }
            ACTION_SCHEDULE_SESSION_STOP -> {
                if (!isAlwaysOnMode()) {
                    scheduleSelfStop(SESSION_CLOSE_STOP_MS)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun isAlwaysOnMode(): Boolean =
        (application as? KeepebbleApplication)
            ?.credentialStore
            ?.getWatchPreferences()
            ?.keepAliveServiceEnabled == true

    private fun scheduleSelfStop(delayMs: Long) {
        stopJob?.cancel()
        stopJob = serviceScope.launch {
            delay(delayMs)
            if (!isAlwaysOnMode()) {
                ServiceCompat.stopForeground(
                    this@KeepSyncForegroundService,
                    ServiceCompat.STOP_FOREGROUND_REMOVE,
                )
                stopSelf()
            }
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Watch Sync Service",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Keeps RxDev Pebble apps connected reliably with your Pebble smartwatch"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(alwaysOn: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (alwaysOn) {
            "Ready for RxDev Pebble apps"
        } else {
            "Active Pebble app sync session"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("RxDev Pebble Core")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "KeepSyncFgs"
        private const val CHANNEL_ID = "keepebble_sync_channel"
        private const val NOTIFICATION_ID = 4102

        private const val SESSION_INACTIVITY_STOP_MS = 45_000L
        private const val SESSION_CLOSE_STOP_MS = 15_000L

        const val ACTION_START_ALWAYS_ON = "com.keepebble.companion.action.START_ALWAYS_ON"
        const val ACTION_START_WATCH_SESSION = "com.keepebble.companion.action.START_WATCH_SESSION"
        const val ACTION_SCHEDULE_SESSION_STOP = "com.keepebble.companion.action.SCHEDULE_SESSION_STOP"
        const val ACTION_STOP = "com.keepebble.companion.action.STOP"

        fun startAlwaysOn(context: Context) {
            startSafe(context, ACTION_START_ALWAYS_ON)
        }

        fun startWatchSession(context: Context) {
            startSafe(context, ACTION_START_WATCH_SESSION)
        }

        fun scheduleSessionStop(context: Context) {
            startSafe(context, ACTION_SCHEDULE_SESSION_STOP)
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, KeepSyncForegroundService::class.java))
            } catch (t: Throwable) {
                Log.d(TAG, "Stop FGS ignored: ${t.message}")
            }
        }

        private fun startSafe(context: Context, action: String) {
            try {
                val intent = Intent(context, KeepSyncForegroundService::class.java).apply {
                    this.action = action
                }
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to start KeepSyncForegroundService ($action): ${t.message}")
            }
        }
    }
}
