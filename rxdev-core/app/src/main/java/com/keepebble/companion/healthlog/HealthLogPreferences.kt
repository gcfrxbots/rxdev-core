package com.keepebble.companion.healthlog

import android.content.Context
import android.content.SharedPreferences
import com.keepebble.core.healthlog.HealthLogProtocol
import com.keepebble.core.launchpad.LaunchpadProtocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class HealthLogSettings(
    val enabled: Boolean = true,
    val accentColor8: Int = LaunchpadProtocol.ACCENT_CRIMSON,
    val defaultWindowHours: Int = HealthLogProtocol.DEFAULT_WINDOW_HRS,
    val sensitivity: Int = HealthLogProtocol.DEFAULT_SENSITIVITY,
    val restingHrOverride: Int = 0,       // 0 = Auto-calibrate from watch
    val baselineRmssdOverride: Int = 0,   // 0 = Auto-calibrate (7-day) from watch
    val bgWorkerEnabled: Boolean = true, // Enabled by default for VitalGauge background profiling
    val hrvScanCooldownMin: Int = HealthLogProtocol.DEFAULT_COOLDOWN_MIN,
)

class HealthLogPreferences(context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): HealthLogSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null) ?: return HealthLogSettings()
        val decoded = runCatching { json.decodeFromString<HealthLogSettings>(raw) }
            .getOrDefault(HealthLogSettings())
        return normalize(decoded)
    }

    fun update(transform: (HealthLogSettings) -> HealthLogSettings): HealthLogSettings {
        val next = normalize(transform(load()))
        prefs.edit().putString(KEY_SETTINGS_JSON, json.encodeToString(next)).apply()
        return next
    }

    private fun normalize(s: HealthLogSettings): HealthLogSettings = s.copy(
        accentColor8 = LaunchpadProtocol.findAccentPreset(s.accentColor8).color8,
        defaultWindowHours = HealthLogProtocol.clampWindowHours(s.defaultWindowHours),
        sensitivity = HealthLogProtocol.clampSensitivity(s.sensitivity),
        restingHrOverride = HealthLogProtocol.clampRestingHrOverride(s.restingHrOverride),
        baselineRmssdOverride = HealthLogProtocol.clampBaselineRmssdOverride(s.baselineRmssdOverride),
        hrvScanCooldownMin = HealthLogProtocol.clampCooldownMin(s.hrvScanCooldownMin),
    )

    companion object {
        private const val PREFS_NAME = "rxdev_healthlog_prefs"
        private const val KEY_SETTINGS_JSON = "settings_json"
    }
}
