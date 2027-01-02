package com.keepebble.companion.core

import android.content.Context
import android.util.Log
import com.keepebble.companion.healthlog.HealthLogPreferences
import com.keepebble.companion.healthlog.HealthLogSettings
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.core.healthlog.HealthLogProtocol
import com.keepebble.core.launchpad.LaunchpadProtocol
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class HealthLogUiState(
    val settings: HealthLogSettings = HealthLogSettings(),
    val watchRestingHr: Int = 0,
    val watchBaselineRmssd: Int = 0,
    val watchLastStress: Int = 0,
    val watchWorkerRunning: Boolean = false,
    val watchHasCalibration: Boolean = false,
    val lastStatusNote: String? = null,
)

/**
 * Settings-only companion bridge for HealthLog.
 * All physiological tracking (HR, HRV RMSSD, activity, outlier detection) runs natively on Pebble.
 */
class HealthLogModule(
    context: Context,
    private val prefs: HealthLogPreferences,
    private val scope: CoroutineScope,
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val sendMutex = Mutex()

    @Volatile
    private var activeWatch: WatchIdentifier? = null

    var onHealthLogUpdated: (() -> Unit)? = null

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = HealthLogProtocol.WATCHAPP_UUID

    private val _uiState = MutableStateFlow(HealthLogUiState(settings = prefs.load()))
    val uiState: StateFlow<HealthLogUiState> = _uiState.asStateFlow()

    private val _summaryFlow = MutableStateFlow(buildSummary(_uiState.value))
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    init {
        scope.launch {
            uiState.collect { st -> _summaryFlow.value = buildSummary(st) }
        }
    }

    override fun isReadyForWatch(): Boolean = prefs.load().enabled

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        activeWatch = watch
        if (!isReadyForWatch()) return
        pushConfigToWatch(watch)
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        if (activeWatch == watch) activeWatch = null
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (watch != null) activeWatch = watch
        if (!prefs.load().enabled) return

        val msgType = data.getUInt(HealthLogProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        if (msgType == HealthLogProtocol.MSG_W2P_INIT) {
            val statusFlags = data.getUInt(HealthLogProtocol.KEY_WATCH_STATUS_FLAGS)?.toInt() ?: 0
            val restHr = data.getUInt(HealthLogProtocol.KEY_WATCH_RESTING_HR)?.toInt() ?: 0
            val rmssd = data.getUInt(HealthLogProtocol.KEY_WATCH_RMSSD_MS)?.toInt() ?: 0
            val lastStress = data.getUInt(HealthLogProtocol.KEY_WATCH_LAST_STRESS)?.toInt() ?: 0

            _uiState.update {
                it.copy(
                    watchWorkerRunning = (statusFlags and HealthLogProtocol.STATUS_WORKER_RUNNING) != 0,
                    watchHasCalibration = (statusFlags and HealthLogProtocol.STATUS_HAS_CALIBRATION) != 0,
                    watchRestingHr = restHr,
                    watchBaselineRmssd = rmssd,
                    watchLastStress = lastStress,
                )
            }
            pushConfigToWatch(watch ?: activeWatch)
            onHealthLogUpdated?.invoke()
        }
    }

    fun setEnabled(enabled: Boolean) {
        val next = prefs.update { it.copy(enabled = enabled) }
        _uiState.update {
            it.copy(
                settings = next,
                lastStatusNote = if (enabled) "HealthLog config bridge enabled" else "HealthLog config bridge paused",
            )
        }
    }

    fun setAccentColor(color8: Int) {
        val preset = LaunchpadProtocol.findAccentPreset(color8)
        updateAndPush("Accent set to ${preset.name}") { it.copy(accentColor8 = preset.color8) }
    }

    fun setDefaultWindowHours(hours: Int) {
        val clamped = HealthLogProtocol.clampWindowHours(hours)
        updateAndPush("Default graph window: ${clamped}h") { it.copy(defaultWindowHours = clamped) }
    }

    fun setSensitivity(level: Int) {
        val clamped = HealthLogProtocol.clampSensitivity(level)
        updateAndPush("Sensitivity: ${HealthLogProtocol.sensitivityLabel(clamped)}") {
            it.copy(sensitivity = clamped)
        }
        onHealthLogUpdated?.invoke()
    }

    fun setRestingHrOverride(bpm: Int) {
        val clamped = HealthLogProtocol.clampRestingHrOverride(bpm)
        val label = if (clamped == 0) "Auto-calibrate" else "$clamped bpm"
        updateAndPush("Resting HR baseline: $label") { it.copy(restingHrOverride = clamped) }
        onHealthLogUpdated?.invoke()
    }

    fun setBaselineRmssdOverride(ms: Int) {
        val clamped = HealthLogProtocol.clampBaselineRmssdOverride(ms)
        val label = if (clamped == 0) "Auto-calibrate" else "$clamped ms"
        updateAndPush("HRV RMSSD baseline: $label") { it.copy(baselineRmssdOverride = clamped) }
    }

    fun setBgWorkerEnabled(enabled: Boolean) {
        updateAndPush(
            if (enabled) "Background HRV monitor enabled" else "Background HRV monitor off",
        ) { it.copy(bgWorkerEnabled = enabled) }
    }

    fun setHrvScanCooldownMin(minutes: Int) {
        val clamped = HealthLogProtocol.clampCooldownMin(minutes)
        updateAndPush("Scan cooldown: ${clamped}m") { it.copy(hrvScanCooldownMin = clamped) }
    }

    private fun updateAndPush(note: String, transform: (HealthLogSettings) -> HealthLogSettings) {
        val next = prefs.update(transform)
        _uiState.update { it.copy(settings = next, lastStatusNote = note) }
        scope.launch(Dispatchers.IO) { pushConfigToWatch(activeWatch) }
    }

    suspend fun pushConfigToWatch(targetWatch: WatchIdentifier? = activeWatch): Boolean {
        val st = prefs.load()
        if (!st.enabled) return false

        val dict: PebbleDictionary = mapOf<UInt, PebbleDictionaryItem>(
            HealthLogProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(HealthLogProtocol.MSG_P2W_CONFIG),
            HealthLogProtocol.KEY_ACCENT_COLOR8 to PebbleDictionaryItem.UInt8(st.accentColor8.toUByte()),
            HealthLogProtocol.KEY_DEFAULT_WINDOW_HRS to PebbleDictionaryItem.UInt8(st.defaultWindowHours.toUByte()),
            HealthLogProtocol.KEY_SENSITIVITY to PebbleDictionaryItem.UInt8(st.sensitivity.toUByte()),
            HealthLogProtocol.KEY_RESTING_HR_OVERRIDE to PebbleDictionaryItem.UInt8(st.restingHrOverride.toUByte()),
            HealthLogProtocol.KEY_BASELINE_RMSSD_OVERRIDE to PebbleDictionaryItem.UInt8(st.baselineRmssdOverride.toUByte()),
            HealthLogProtocol.KEY_BG_WORKER_ENABLED to PebbleDictionaryItem.UInt8((if (st.bgWorkerEnabled) 1 else 0).toUByte()),
            HealthLogProtocol.KEY_HRV_SCAN_COOLDOWN_MIN to PebbleDictionaryItem.UInt8(st.hrvScanCooldownMin.toUByte()),
        )

        val ok = sendMutex.withLock {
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
                Log.w(TAG, "Failed sending HealthLog config", t)
                false
            } finally {
                runCatching { sender.close() }
            }
        }
        _uiState.update {
            it.copy(lastStatusNote = if (ok) "Synced settings to HealthLog on watch" else "Saved locally — open HealthLog on watch to sync")
        }
        return ok
    }

    suspend fun launchWatchapp(targetWatch: WatchIdentifier? = activeWatch): Boolean {
        val ok = sendMutex.withLock {
            val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return@withLock false
            try {
                val res = sender.startAppOnTheWatch(watchappUuid, targetWatch?.let { listOf(it) })
                val primaryOk = res != null && res.values.any { it is TransmissionResult.Success }
                if (primaryOk) return@withLock true
                if (targetWatch != null) {
                    val bcast = sender.startAppOnTheWatch(watchappUuid, null)
                    return@withLock bcast != null && bcast.values.any { it is TransmissionResult.Success }
                }
                false
            } catch (t: Throwable) {
                Log.w(TAG, "startAppOnTheWatch failed for HealthLog", t)
                false
            } finally {
                runCatching { sender.close() }
            }
        }
        _uiState.update {
            it.copy(lastStatusNote = if (ok) "Opened HealthLog on watch" else "Could not open HealthLog on watch")
        }
        return ok
    }

    private fun buildSummary(st: HealthLogUiState): PebbleModuleSummary {
        val s = st.settings
        val accent = LaunchpadProtocol.findAccentPreset(s.accentColor8).name
        val sens = HealthLogProtocol.sensitivityLabel(s.sensitivity)
        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "HealthLog",
            subtitle = "Stress (HRV), heart rate & activity graphs",
            watchappUuid = watchappUuid,
            status = if (s.enabled) ModuleStatus.ACTIVE else ModuleStatus.PAUSED,
            statusLabel = if (s.enabled) "Active" else "Paused",
            detailMetric = "${s.defaultWindowHours}h · $sens · $accent",
            isEnabled = s.enabled,
        )
    }

    companion object {
        const val MODULE_ID = "healthlog"
        private const val TAG = "HealthLogModule"
    }
}
