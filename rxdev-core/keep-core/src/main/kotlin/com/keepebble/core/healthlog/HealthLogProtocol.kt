package com.keepebble.core.healthlog

import java.util.UUID

/**
 * Shared AppMessage protocol, settings bounds, and VitalGauge-style HRV + stationary HR
 * stress scoring helpers for the standalone HealthLog Pebble Time 2 watchapp.
 *
 * Must stay in sync with `healthlog-app/src/c/protocol.h`.
 */
object HealthLogProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("c38e6254-bf71-4d0e-9a92-5b2e7d1f6005")

    // AppMessage keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_ACCENT_COLOR8: UInt = 2u
    const val KEY_DEFAULT_WINDOW_HRS: UInt = 3u
    const val KEY_SENSITIVITY: UInt = 4u
    const val KEY_RESTING_HR_OVERRIDE: UInt = 5u
    const val KEY_BASELINE_RMSSD_OVERRIDE: UInt = 6u
    const val KEY_BG_WORKER_ENABLED: UInt = 7u
    const val KEY_HRV_SCAN_COOLDOWN_MIN: UInt = 8u
    const val KEY_WATCH_STATUS_FLAGS: UInt = 9u
    const val KEY_WATCH_RESTING_HR: UInt = 10u
    const val KEY_WATCH_RMSSD_MS: UInt = 11u
    const val KEY_WATCH_LAST_STRESS: UInt = 12u

    // Opcodes
    const val MSG_W2P_INIT: UByte = 1u
    const val MSG_P2W_CONFIG: UByte = 10u

    // Watch status flags
    const val STATUS_WORKER_RUNNING: Int = 1 shl 0
    const val STATUS_HAS_CALIBRATION: Int = 1 shl 1

    // Sensitivity levels
    const val SENSITIVITY_CALM = 0
    const val SENSITIVITY_BALANCED = 1
    const val SENSITIVITY_SENSITIVE = 2

    const val WINDOW_7D_HRS = 168
    val VALID_WINDOWS_HRS: List<Int> = listOf(3, 6, 12, 24, WINDOW_7D_HRS)
    val VALID_COOLDOWNS_MIN: List<Int> = listOf(15, 30, 60)

    const val DEFAULT_WINDOW_HRS = 6
    const val DEFAULT_SENSITIVITY = SENSITIVITY_BALANCED
    const val DEFAULT_RESTING_HR = 65
    const val DEFAULT_BASELINE_RMSSD = 45
    const val DEFAULT_COOLDOWN_MIN = 30

    const val RESTING_HR_MIN = 45
    const val RESTING_HR_MAX = 95
    const val RMSSD_MIN = 20
    const val RMSSD_MAX = 100

    fun clampWindowHours(hours: Int): Int = when {
        hours >= 100 -> WINDOW_7D_HRS
        hours <= 3 -> 3
        hours <= 6 -> 6
        hours <= 12 -> 12
        else -> 24
    }

    fun windowLabel(hours: Int): String = if (hours >= 100) "7d" else "${hours}h"

    fun clampSensitivity(level: Int): Int =
        if (level in SENSITIVITY_CALM..SENSITIVITY_SENSITIVE) level else SENSITIVITY_BALANCED

    fun clampRestingHrOverride(bpm: Int): Int =
        if (bpm <= 0) 0 else bpm.coerceIn(RESTING_HR_MIN, RESTING_HR_MAX)

    fun clampBaselineRmssdOverride(ms: Int): Int =
        if (ms <= 0) 0 else ms.coerceIn(RMSSD_MIN, RMSSD_MAX)

    fun clampCooldownMin(minutes: Int): Int = when {
        minutes <= 15 -> 15
        minutes <= 30 -> 30
        else -> 60
    }

    fun sensitivityLabel(level: Int): String = when (clampSensitivity(level)) {
        SENSITIVITY_CALM -> "Calm"
        SENSITIVITY_SENSITIVE -> "Sensitive"
        else -> "Balanced"
    }

    /**
     * Reference Kotlin mirror of `hl_compute_hrv_stress()` in `healthlog-app/src/c/protocol.h`.
     */
    fun computeStressScore(
        rmssdMs: Int,
        hrBpm: Int,
        restingHr: Int = DEFAULT_RESTING_HR,
        baselineRmssd: Int = DEFAULT_BASELINE_RMSSD,
        sensitivity: Int = DEFAULT_SENSITIVITY,
    ): Int {
        val baseRmssd = if (baselineRmssd < 15) DEFAULT_BASELINE_RMSSD else baselineRmssd
        val restHr = if (restingHr < 40) DEFAULT_RESTING_HR else restingHr

        val hrvDropPct = (((baseRmssd - rmssdMs) * 100) / baseRmssd).coerceIn(-35, 100)
        val hrvScore = (24 + (hrvDropPct * 82) / 100).coerceIn(5, 100)

        val hrExcess = (hrBpm - restHr).coerceAtLeast(0)
        val hrScore = (15 + (hrExcess * 22) / 10).coerceIn(5, 100)

        val composite = (hrvScore * 65 + hrScore * 35) / 100
        val scale = when (clampSensitivity(sensitivity)) {
            SENSITIVITY_CALM -> 85
            SENSITIVITY_SENSITIVE -> 118
            else -> 100
        }
        return ((composite * scale) / 100).coerceIn(1, 100)
    }

    fun stressLabel(score: Int): String = when {
        score <= 28 -> "Calm"
        score <= 52 -> "Steady"
        score <= 74 -> "Tense"
        else -> "High"
    }
}
