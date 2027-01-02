package com.keepebble.companion.core

import android.content.Context
import android.util.Log
import com.keepebble.companion.foodvisor.FoodvisorPreferences
import com.keepebble.companion.foodvisor.FoodvisorWidgetBridge
import com.keepebble.companion.healthlog.HealthLogPreferences
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Background companion bridge for the Slides of Time RX watchface.
 * Pushes Foodvisor remaining daily calories and HealthLog baseline/stress values
 * whenever the watchface opens, requests a sync, or either upstream module updates.
 */
class SlidesOfTimeModule(
    context: Context,
    private val foodvisorPrefs: FoodvisorPreferences,
    private val foodvisorWidgetBridge: FoodvisorWidgetBridge,
    private val healthLogPrefs: HealthLogPreferences,
    private val healthLogUiStateProvider: () -> HealthLogUiState,
    private val scope: CoroutineScope,
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val sendMutex = Mutex()

    @Volatile
    private var activeWatch: WatchIdentifier? = null

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = WATCHAPP_UUID

    private val _summaryFlow = MutableStateFlow(
        PebbleModuleSummary(
            id = MODULE_ID,
            name = "Slides of Time RX",
            subtitle = "Foodvisor & HealthLog bridge for watchface",
            watchappUuid = WATCHAPP_UUID,
            status = ModuleStatus.ACTIVE,
            statusLabel = "Active",
            detailMetric = "Watchface bridge",
            isEnabled = true,
        ),
    )
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    override fun isReadyForWatch(): Boolean = true

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        activeWatch = watch
        pushDataToWatch(watch)
        foodvisorWidgetBridge.requestWidgetRefresh()
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        if (activeWatch == watch) activeWatch = null
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (watch != null) activeWatch = watch
        pushDataToWatch(watch ?: activeWatch)
        foodvisorWidgetBridge.requestWidgetRefresh()
    }

    fun pushDataToWatchAsync() {
        scope.launch(Dispatchers.IO) {
            pushDataToWatch(activeWatch)
        }
    }

    suspend fun pushDataToWatch(targetWatch: WatchIdentifier? = activeWatch): Boolean {
        val dict = mutableMapOf<UInt, PebbleDictionaryItem>()

        // Foodvisor remaining calories (apply same midnight reset + goal override rules as FoodvisorModule)
        val fv = foodvisorPrefs.load()
        if (fv.enabled) {
            val today = FoodvisorPreferences.todayYmd(System.currentTimeMillis())
            val isToday = fv.capturedDateYmd == today && fv.capturedAtEpochMs > 0L
            val effectiveGoal = if (fv.goalOverrideKcal > 0) fv.goalOverrideKcal else fv.goalKcal
            val kcalValue: Int? = when {
                fv.autoResetAtMidnight && !isToday && effectiveGoal > 0 -> effectiveGoal
                fv.remainingKcal != null -> fv.remainingKcal
                else -> null
            }
            if (kcalValue != null) {
                dict[KEY_FOODVISOR_KCAL] = PebbleDictionaryItem.Int32(kcalValue.coerceIn(0, 9999))
            }
        }

        // HealthLog baseline + last verified stress reading
        val hlCfg = healthLogPrefs.load()
        val hlState = healthLogUiStateProvider()
        if (hlState.watchLastStress in 1..100) {
            dict[KEY_HL_STRESS] = PebbleDictionaryItem.UInt8(hlState.watchLastStress.toUByte())
        }
        val effectiveRestingHr = when {
            hlCfg.restingHrOverride in 45..95 -> hlCfg.restingHrOverride
            hlState.watchRestingHr in 40..120 -> hlState.watchRestingHr
            else -> 0
        }
        if (effectiveRestingHr > 0) {
            dict[KEY_HL_RESTING_HR] = PebbleDictionaryItem.UInt8(effectiveRestingHr.toUByte())
        }
        dict[KEY_HL_SENSITIVITY] = PebbleDictionaryItem.UInt8(hlCfg.sensitivity.coerceIn(0, 2).toUByte())

        if (dict.isEmpty()) return false

        return sendMutex.withLock {
            val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return@withLock false
            try {
                val res = sender.sendDataToPebble(watchappUuid, dict, targetWatch?.let { listOf(it) })
                val primaryOk = res != null && res.values.any { it is TransmissionResult.Success }
                if (primaryOk) return@withLock true
                if (targetWatch != null) {
                    val bcast = sender.sendDataToPebble(watchappUuid, dict, null)
                    return@withLock bcast != null && bcast.values.any { it is TransmissionResult.Success }
                }
                false
            } catch (t: Throwable) {
                Log.w(TAG, "Failed sending Slides of Time RX data", t)
                false
            } finally {
                runCatching { sender.close() }
            }
        }
    }

    companion object {
        const val MODULE_ID = "slides-of-time-rx"
        val WATCHAPP_UUID: UUID = UUID.fromString("511de50f-71ae-4c0e-982b-d02500b5b43e")

        const val KEY_FOODVISOR_KCAL = 63u
        const val KEY_HL_STRESS = 64u
        const val KEY_HL_RESTING_HR = 65u
        const val KEY_HL_SENSITIVITY = 66u

        private const val TAG = "SlidesOfTimeModule"
    }
}
