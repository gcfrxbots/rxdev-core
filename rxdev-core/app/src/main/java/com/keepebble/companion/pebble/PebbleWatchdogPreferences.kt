package com.keepebble.companion.pebble

import android.content.Context
import android.content.SharedPreferences
import com.keepebble.core.watchdog.WatchdogConfig
import com.keepebble.core.watchdog.WatchdogRecoveryMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class WatchdogEventRecord(
    val timestampMs: Long,
    val trigger: String,
    val stage: String,
    val outcome: String,
)

data class WatchdogPersistedStats(
    val totalRecoveries: Int = 0,
    val silentRecoveries: Int = 0,
    val lastDisconnectAtMs: Long = 0L,
    val lastRecoveryAtMs: Long = 0L,
    val lastConnectedWatchName: String? = null,
    val lastConnectedWatchAtMs: Long = 0L,
    val recentEvents: List<WatchdogEventRecord> = emptyList(),
)

class PebbleWatchdogPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun loadConfig(): WatchdogConfig {
        val modeName = prefs.getString(KEY_RECOVERY_MODE, WatchdogRecoveryMode.SMART_AUTO_LAUNCH.name)
        val mode = runCatching { WatchdogRecoveryMode.valueOf(modeName ?: "") }
            .getOrDefault(WatchdogRecoveryMode.SMART_AUTO_LAUNCH)
        return WatchdogConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            keepWarmEnabled = prefs.getBoolean(KEY_KEEP_WARM_ENABLED, true),
            keepWarmIntervalSec = prefs.getInt(KEY_KEEP_WARM_INTERVAL_SEC, 180).coerceIn(30, 1800),
            gracePeriodSec = prefs.getInt(KEY_GRACE_PERIOD_SEC, 15).coerceIn(0, 600),
            silentVerifySec = prefs.getInt(KEY_SILENT_VERIFY_SEC, 12).coerceIn(3, 120),
            recoveryMode = mode,
            autoReturnToBackground = prefs.getBoolean(KEY_AUTO_RETURN, true),
            targetPebblePackage = prefs.getString(KEY_TARGET_PACKAGE, "").orEmpty(),
            targetWatchBtAddress = prefs.getString(KEY_TARGET_BT_ADDRESS, "").orEmpty(),
            notifyOnRecovery = prefs.getBoolean(KEY_NOTIFY_ON_RECOVERY, false),
        )
    }

    fun updateConfig(transform: (WatchdogConfig) -> WatchdogConfig): WatchdogConfig {
        val next = transform(loadConfig())
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putBoolean(KEY_KEEP_WARM_ENABLED, next.keepWarmEnabled)
            .putInt(KEY_KEEP_WARM_INTERVAL_SEC, next.keepWarmIntervalSec.coerceIn(30, 1800))
            .putInt(KEY_GRACE_PERIOD_SEC, next.gracePeriodSec.coerceIn(0, 600))
            .putInt(KEY_SILENT_VERIFY_SEC, next.silentVerifySec.coerceIn(3, 120))
            .putString(KEY_RECOVERY_MODE, next.recoveryMode.name)
            .putBoolean(KEY_AUTO_RETURN, next.autoReturnToBackground)
            .putString(KEY_TARGET_PACKAGE, next.targetPebblePackage.trim())
            .putString(KEY_TARGET_BT_ADDRESS, next.targetWatchBtAddress.trim())
            .putBoolean(KEY_NOTIFY_ON_RECOVERY, next.notifyOnRecovery)
            .apply()
        return next
    }

    fun loadStats(): WatchdogPersistedStats {
        val rawEvents = prefs.getString(KEY_RECENT_EVENTS, null)
        val events = if (rawEvents.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { json.decodeFromString<List<WatchdogEventRecord>>(rawEvents) }
                .getOrDefault(emptyList())
        }
        return WatchdogPersistedStats(
            totalRecoveries = prefs.getInt(KEY_TOTAL_RECOVERIES, 0),
            silentRecoveries = prefs.getInt(KEY_SILENT_RECOVERIES, 0),
            lastDisconnectAtMs = prefs.getLong(KEY_LAST_DISCONNECT_MS, 0L),
            lastRecoveryAtMs = prefs.getLong(KEY_LAST_RECOVERY_MS, 0L),
            lastConnectedWatchName = prefs.getString(KEY_LAST_WATCH_NAME, null)?.takeIf { it.isNotBlank() },
            lastConnectedWatchAtMs = prefs.getLong(KEY_LAST_WATCH_CONNECTED_MS, 0L),
            recentEvents = events,
        )
    }

    fun recordConnectedWatch(name: String?, nowMs: Long): WatchdogPersistedStats {
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
        val ed = prefs.edit().putLong(KEY_LAST_WATCH_CONNECTED_MS, nowMs)
        if (cleanName != null) ed.putString(KEY_LAST_WATCH_NAME, cleanName)
        ed.apply()
        return loadStats()
    }

    fun recordDisconnect(nowMs: Long): WatchdogPersistedStats {
        prefs.edit().putLong(KEY_LAST_DISCONNECT_MS, nowMs).apply()
        return loadStats()
    }

    fun recordRecovery(silent: Boolean, nowMs: Long): WatchdogPersistedStats {
        val cur = loadStats()
        prefs.edit()
            .putInt(KEY_TOTAL_RECOVERIES, cur.totalRecoveries + 1)
            .putInt(KEY_SILENT_RECOVERIES, cur.silentRecoveries + if (silent) 1 else 0)
            .putLong(KEY_LAST_RECOVERY_MS, nowMs)
            .apply()
        return loadStats()
    }

    fun appendEvent(
        trigger: String,
        stage: String,
        outcome: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): WatchdogPersistedStats {
        val cur = loadStats()
        val updated = (listOf(WatchdogEventRecord(timestampMs, trigger, stage, outcome)) + cur.recentEvents)
            .take(MAX_HISTORY_EVENTS)
        runCatching {
            prefs.edit().putString(KEY_RECENT_EVENTS, json.encodeToString(updated)).apply()
        }
        return loadStats()
    }

    fun clearHistory(): WatchdogPersistedStats {
        prefs.edit().remove(KEY_RECENT_EVENTS).apply()
        return loadStats()
    }

    companion object {
        private const val PREFS_NAME = "pebble_watchdog_prefs"
        private const val MAX_HISTORY_EVENTS = 12

        private const val KEY_ENABLED = "watchdog_enabled"
        private const val KEY_KEEP_WARM_ENABLED = "keep_warm_enabled"
        private const val KEY_KEEP_WARM_INTERVAL_SEC = "keep_warm_interval_sec"
        private const val KEY_GRACE_PERIOD_SEC = "grace_period_sec"
        private const val KEY_SILENT_VERIFY_SEC = "silent_verify_sec"
        private const val KEY_RECOVERY_MODE = "recovery_mode"
        private const val KEY_AUTO_RETURN = "auto_return_to_background"
        private const val KEY_TARGET_PACKAGE = "target_pebble_package"
        private const val KEY_TARGET_BT_ADDRESS = "target_watch_bt_address"
        private const val KEY_NOTIFY_ON_RECOVERY = "notify_on_recovery"

        private const val KEY_TOTAL_RECOVERIES = "total_recoveries"
        private const val KEY_SILENT_RECOVERIES = "silent_recoveries"
        private const val KEY_LAST_DISCONNECT_MS = "last_disconnect_ms"
        private const val KEY_LAST_RECOVERY_MS = "last_recovery_ms"
        private const val KEY_LAST_WATCH_NAME = "last_watch_name"
        private const val KEY_LAST_WATCH_CONNECTED_MS = "last_watch_connected_ms"
        private const val KEY_RECENT_EVENTS = "recent_events_json"
    }
}
