package com.keepebble.companion.foodvisor

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FoodvisorConfig(
    val enabled: Boolean = true,
    val boundWidgetId: Int = -1,
    val boundWidgetProvider: String? = null,
    val remainingKcal: Int? = null,
    val goalKcal: Int = 0,
    val eatenKcal: Int = 0,
    val burnedKcal: Int = 0,
    val goalOverrideKcal: Int = 0,
    val autoResetAtMidnight: Boolean = false,
    val capturedAtEpochMs: Long = 0L,
    val capturedDateYmd: String = "",
    val source: String = "",
    val lastRawTokens: String = "",
    val lastWidgetBitmapHash: String = "",
)

class FoodvisorPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): FoodvisorConfig = FoodvisorConfig(
        enabled = prefs.getBoolean(KEY_ENABLED, true),
        boundWidgetId = prefs.getInt(KEY_BOUND_WIDGET_ID, -1),
        boundWidgetProvider = prefs.getString(KEY_BOUND_WIDGET_PROVIDER, null),
        remainingKcal = if (prefs.contains(KEY_REMAINING_KCAL)) prefs.getInt(KEY_REMAINING_KCAL, 0) else null,
        goalKcal = prefs.getInt(KEY_GOAL_KCAL, 0).coerceAtLeast(0),
        eatenKcal = prefs.getInt(KEY_EATEN_KCAL, 0).coerceAtLeast(0),
        burnedKcal = prefs.getInt(KEY_BURNED_KCAL, 0).coerceAtLeast(0),
        goalOverrideKcal = prefs.getInt(KEY_GOAL_OVERRIDE_KCAL, 0).coerceAtLeast(0),
        autoResetAtMidnight = prefs.getBoolean(KEY_AUTO_RESET_MIDNIGHT, false),
        capturedAtEpochMs = prefs.getLong(KEY_CAPTURED_AT_MS, 0L),
        capturedDateYmd = prefs.getString(KEY_CAPTURED_DATE_YMD, "").orEmpty(),
        source = prefs.getString(KEY_SOURCE, "").orEmpty(),
        lastRawTokens = prefs.getString(KEY_LAST_RAW_TOKENS, "").orEmpty(),
        lastWidgetBitmapHash = prefs.getString(KEY_LAST_WIDGET_BITMAP_HASH, "").orEmpty(),
    )

    fun update(transform: (FoodvisorConfig) -> FoodvisorConfig): FoodvisorConfig {
        val next = transform(load())
        prefs.edit().apply {
            putBoolean(KEY_ENABLED, next.enabled)
            putInt(KEY_BOUND_WIDGET_ID, next.boundWidgetId)
            putString(KEY_BOUND_WIDGET_PROVIDER, next.boundWidgetProvider)
            if (next.remainingKcal != null) {
                putInt(KEY_REMAINING_KCAL, next.remainingKcal)
            } else {
                remove(KEY_REMAINING_KCAL)
            }
            putInt(KEY_GOAL_KCAL, next.goalKcal.coerceAtLeast(0))
            putInt(KEY_EATEN_KCAL, next.eatenKcal.coerceAtLeast(0))
            putInt(KEY_BURNED_KCAL, next.burnedKcal.coerceAtLeast(0))
            putInt(KEY_GOAL_OVERRIDE_KCAL, next.goalOverrideKcal.coerceAtLeast(0))
            putBoolean(KEY_AUTO_RESET_MIDNIGHT, next.autoResetAtMidnight)
            putLong(KEY_CAPTURED_AT_MS, next.capturedAtEpochMs)
            putString(KEY_CAPTURED_DATE_YMD, next.capturedDateYmd)
            putString(KEY_SOURCE, next.source)
            putString(KEY_LAST_RAW_TOKENS, next.lastRawTokens.take(600))
            putString(KEY_LAST_WIDGET_BITMAP_HASH, next.lastWidgetBitmapHash)
            apply()
        }
        return next
    }

    companion object {
        private const val PREFS_NAME = "rxdev_foodvisor_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_BOUND_WIDGET_ID = "bound_widget_id"
        private const val KEY_BOUND_WIDGET_PROVIDER = "bound_widget_provider"
        private const val KEY_REMAINING_KCAL = "remaining_kcal"
        private const val KEY_GOAL_KCAL = "goal_kcal"
        private const val KEY_EATEN_KCAL = "eaten_kcal"
        private const val KEY_BURNED_KCAL = "burned_kcal"
        private const val KEY_GOAL_OVERRIDE_KCAL = "goal_override_kcal"
        private const val KEY_AUTO_RESET_MIDNIGHT = "auto_reset_midnight"
        private const val KEY_CAPTURED_AT_MS = "captured_at_ms"
        private const val KEY_CAPTURED_DATE_YMD = "captured_date_ymd"
        private const val KEY_SOURCE = "source"
        private const val KEY_LAST_RAW_TOKENS = "last_raw_tokens"
        private const val KEY_LAST_WIDGET_BITMAP_HASH = "last_widget_bitmap_hash"

        fun todayYmd(nowMs: Long = System.currentTimeMillis()): String =
            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
    }
}
