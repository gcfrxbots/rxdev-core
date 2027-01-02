package com.keepebble.companion.core

import android.content.Context
import android.util.Log
import com.keepebble.companion.foodvisor.FoodvisorConfig
import com.keepebble.companion.foodvisor.FoodvisorPreferences
import com.keepebble.companion.foodvisor.FoodvisorWidgetBridge
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.companion.shutterbeam.RxShutterAccessibilityService
import com.keepebble.core.foodvisor.FoodvisorCalorieParser
import com.keepebble.core.foodvisor.FoodvisorCalorieReading
import com.keepebble.core.foodvisor.FoodvisorObservedNode
import com.keepebble.core.foodvisor.FoodvisorProtocol
import com.keepebble.core.protocol.PebbleProtocol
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

data class FoodvisorUiState(
    val config: FoodvisorConfig = FoodvisorConfig(),
    val providerCount: Int = 0,
    val accessibilityConnected: Boolean = false,
    val statusNote: String? = null,
)

/**
 * RxDev Core module bridging Foodvisor's remaining daily calories to the Foodvisor Pebble watchapp.
 * Supports screen-off silent sync via an off-screen AppWidgetHost plus passive Journal capture
 * whenever Foodvisor is opened on the phone.
 */
class FoodvisorModule(
    context: Context,
    private val prefs: FoodvisorPreferences,
    val widgetBridge: FoodvisorWidgetBridge,
    private val scope: CoroutineScope,
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val sendMutex = Mutex()

    @Volatile
    private var activeWatch: WatchIdentifier? = null

    var onCaloriesUpdated: (() -> Unit)? = null

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = FoodvisorProtocol.WATCHAPP_UUID

    private val _uiState = MutableStateFlow(
        FoodvisorUiState(
            config = prefs.load(),
            providerCount = widgetBridge.listFoodvisorWidgetProviders().size,
            accessibilityConnected = RxShutterAccessibilityService.isConnected.value,
        ),
    )
    val uiState: StateFlow<FoodvisorUiState> = _uiState.asStateFlow()

    private val _summaryFlow = MutableStateFlow(buildSummary(_uiState.value))
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    init {
        scope.launch {
            uiState.collect { st -> _summaryFlow.value = buildSummary(st) }
        }
        scope.launch {
            RxShutterAccessibilityService.isConnected.collect { connected ->
                _uiState.update { it.copy(accessibilityConnected = connected) }
            }
        }
    }

    override fun isReadyForWatch(): Boolean = prefs.load().enabled

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        activeWatch = watch
        if (!isReadyForWatch()) return
        // 1) Push cached value immediately so watch feels instant even with screen OFF.
        pushCaloriesToWatch(watch)
        // 2) Nudge off-screen widget refresh in case Foodvisor updated silently.
        widgetBridge.requestWidgetRefresh()
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        if (activeWatch == watch) activeWatch = null
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (watch != null) activeWatch = watch
        if (!prefs.load().enabled) return
        val msgType = data.getUInt(FoodvisorProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        when (msgType) {
            FoodvisorProtocol.MSG_W2P_INIT,
            FoodvisorProtocol.MSG_W2P_REFRESH,
            -> {
                pushCaloriesToWatch(watch ?: activeWatch)
                widgetBridge.requestWidgetRefresh()
            }
        }
    }

    fun refreshUiMetadata() {
        _uiState.update {
            it.copy(
                config = prefs.load(),
                providerCount = widgetBridge.listFoodvisorWidgetProviders().size,
                accessibilityConnected = RxShutterAccessibilityService.isConnected.value,
            )
        }
    }

    fun onWidgetReadingCaptured(
        reading: FoodvisorCalorieReading,
        rawTokens: String,
        bitmapHash: String?,
    ) {
        saveReadingAndPush(reading, source = "widget", rawTokens = rawTokens, bitmapHash = bitmapHash)
    }

    fun onJournalNodesCaptured(nodes: List<FoodvisorObservedNode>) {
        if (!prefs.load().enabled || nodes.isEmpty()) return
        val rawSummary = nodes
            .flatMap { listOfNotNull(it.text.takeIf(String::isNotBlank), it.contentDescription.takeIf(String::isNotBlank)) }
            .distinct()
            .joinToString(" | ")
            .take(500)

        val reading = FoodvisorCalorieParser.parseJournalNodes(nodes)
        if (reading != null) {
            saveReadingAndPush(reading, source = "journal", rawTokens = "[journal] $rawSummary", bitmapHash = null)
        } else if (rawSummary.isNotBlank()) {
            val next = prefs.update { it.copy(lastRawTokens = "[journal] $rawSummary") }
            _uiState.update { it.copy(config = next) }
        }
    }

    fun onWidgetBound(appWidgetId: Int, providerFlatten: String) {
        val next = prefs.update {
            it.copy(
                boundWidgetId = appWidgetId,
                boundWidgetProvider = providerFlatten,
                lastWidgetBitmapHash = "",
            )
        }
        _uiState.update {
            it.copy(
                config = next,
                providerCount = widgetBridge.listFoodvisorWidgetProviders().size,
                statusNote = "Foodvisor widget linked — syncs silently with screen off!",
            )
        }
        widgetBridge.attachBoundWidget(appWidgetId)
    }

    fun unlinkWidget() {
        widgetBridge.unbindWidget()
        val next = prefs.update {
            it.copy(boundWidgetId = -1, boundWidgetProvider = null, lastWidgetBitmapHash = "")
        }
        _uiState.update { it.copy(config = next, statusNote = "Widget unlinked") }
    }

    fun setEnabled(enabled: Boolean) {
        val next = prefs.update { it.copy(enabled = enabled) }
        _uiState.update {
            it.copy(
                config = next,
                statusNote = if (enabled) "Foodvisor bridge enabled" else "Foodvisor bridge paused",
            )
        }
    }

    fun setGoalOverride(goalKcal: Int) {
        val clamped = goalKcal.coerceIn(0, 9999)
        val next = prefs.update { it.copy(goalOverrideKcal = clamped) }
        _uiState.update {
            it.copy(
                config = next,
                statusNote = if (clamped == 0) "Using Foodvisor goal automatically" else "Daily goal override: $clamped kcal",
            )
        }
        scope.launch(Dispatchers.IO) { pushCaloriesToWatch(activeWatch) }
        onCaloriesUpdated?.invoke()
    }

    fun setAutoResetAtMidnight(enabled: Boolean) {
        val next = prefs.update { it.copy(autoResetAtMidnight = enabled) }
        _uiState.update {
            it.copy(
                config = next,
                statusNote = if (enabled) "Resets to daily goal at midnight" else "Keeps last reading past midnight",
            )
        }
        scope.launch(Dispatchers.IO) { pushCaloriesToWatch(activeWatch) }
        onCaloriesUpdated?.invoke()
    }

    fun setManualRemaining(remainingKcal: Int) {
        val clamped = remainingKcal.coerceIn(-9999, 9999)
        val cur = prefs.load()
        val reading = FoodvisorCalorieReading(
            remainingKcal = clamped,
            goalKcal = cur.goalOverrideKcal.takeIf { it > 0 } ?: cur.goalKcal,
            eatenKcal = cur.eatenKcal,
            burnedKcal = cur.burnedKcal,
        )
        saveReadingAndPush(reading, source = "manual", rawTokens = "[manual] $clamped kcal", bitmapHash = null)
    }

    private fun saveReadingAndPush(
        reading: FoodvisorCalorieReading,
        source: String,
        rawTokens: String,
        bitmapHash: String?,
    ) {
        val nowMs = System.currentTimeMillis()
        val today = FoodvisorPreferences.todayYmd(nowMs)
        val prev = prefs.load()
        val changed = prev.remainingKcal != reading.remainingKcal ||
            prev.goalKcal != reading.goalKcal ||
            prev.eatenKcal != reading.eatenKcal ||
            prev.burnedKcal != reading.burnedKcal ||
            prev.capturedDateYmd != today ||
            prev.source != source

        val next = prefs.update { cur ->
            cur.copy(
                remainingKcal = reading.remainingKcal,
                goalKcal = if (reading.goalKcal > 0) reading.goalKcal else cur.goalKcal,
                eatenKcal = if (reading.eatenKcal > 0 || source == "journal") reading.eatenKcal else cur.eatenKcal,
                burnedKcal = if (reading.burnedKcal > 0 || source == "journal") reading.burnedKcal else cur.burnedKcal,
                capturedAtEpochMs = nowMs,
                capturedDateYmd = today,
                source = source,
                lastRawTokens = rawTokens,
                lastWidgetBitmapHash = bitmapHash ?: cur.lastWidgetBitmapHash,
            )
        }
        _uiState.update {
            it.copy(
                config = next,
                statusNote = "Synced ${reading.remainingKcal} kcal left ($source)",
            )
        }
        if (changed) {
            scope.launch(Dispatchers.IO) { pushCaloriesToWatch(activeWatch) }
            onCaloriesUpdated?.invoke()
        }
    }

    suspend fun pushCaloriesToWatch(targetWatch: WatchIdentifier? = activeWatch): Boolean {
        val cfg = prefs.load()
        if (!cfg.enabled) return false

        val nowMs = System.currentTimeMillis()
        val today = FoodvisorPreferences.todayYmd(nowMs)
        val isToday = cfg.capturedDateYmd == today && cfg.capturedAtEpochMs > 0L
        val effectiveGoal = if (cfg.goalOverrideKcal > 0) cfg.goalOverrideKcal else cfg.goalKcal

        var hasData = cfg.remainingKcal != null
        var remaining = cfg.remainingKcal ?: 0
        var eaten = cfg.eatenKcal
        var burned = cfg.burnedKcal
        var statusText = when {
            !hasData -> "Link widget in RxDev Core"
            cfg.source == "widget" -> "Widget"
            cfg.source == "journal" -> "Journal"
            cfg.source == "manual" -> "Manual"
            else -> "Synced"
        }

        if (cfg.autoResetAtMidnight && !isToday && effectiveGoal > 0) {
            hasData = true
            remaining = effectiveGoal
            eaten = 0
            burned = 0
            statusText = "New day · Goal"
        } else if (hasData && !isToday) {
            statusText = "Yesterday"
        }

        var flags = 0
        if (hasData) flags = flags or FoodvisorProtocol.FLAG_HAS_DATA
        if (isToday || (cfg.autoResetAtMidnight && effectiveGoal > 0)) flags = flags or FoodvisorProtocol.FLAG_IS_TODAY
        if (cfg.source == "widget") flags = flags or FoodvisorProtocol.FLAG_SOURCE_WIDGET
        if (cfg.source == "journal") flags = flags or FoodvisorProtocol.FLAG_SOURCE_JOURNAL

        val minAgo = if (cfg.capturedAtEpochMs > 0L) {
            ((nowMs - cfg.capturedAtEpochMs).coerceAtLeast(0L) / 60_000L).toInt().coerceAtMost(0xFFFE)
        } else {
            FoodvisorProtocol.UPDATED_NEVER
        }

        val dict: PebbleDictionary = mapOf(
            FoodvisorProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(FoodvisorProtocol.MSG_P2W_CALORIES),
            FoodvisorProtocol.KEY_REMAINING_KCAL to PebbleDictionaryItem.Int32(remaining),
            FoodvisorProtocol.KEY_GOAL_KCAL to PebbleDictionaryItem.UInt16(effectiveGoal.coerceIn(0, 9999).toUShort()),
            FoodvisorProtocol.KEY_EATEN_KCAL to PebbleDictionaryItem.UInt16(eaten.coerceIn(0, 9999).toUShort()),
            FoodvisorProtocol.KEY_BURNED_KCAL to PebbleDictionaryItem.UInt16(burned.coerceIn(0, 5000).toUShort()),
            FoodvisorProtocol.KEY_UPDATED_MIN_AGO to PebbleDictionaryItem.UInt16(minAgo.toUShort()),
            FoodvisorProtocol.KEY_STATUS_FLAGS to PebbleDictionaryItem.UInt8(flags.toUByte()),
            FoodvisorProtocol.KEY_STATUS_TEXT to PebbleDictionaryItem.Text(
                PebbleProtocol.truncateUtf8(statusText, FoodvisorProtocol.MAX_STATUS_TEXT_BYTES),
            ),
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
                Log.w(TAG, "Failed sending Foodvisor calories", t)
                false
            } finally {
                runCatching { sender.close() }
            }
        }
        _uiState.update {
            it.copy(
                statusNote = if (ok) "Pushed $remaining kcal left to watch" else "Saved — open Foodvisor on watch to sync",
            )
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
                Log.w(TAG, "startAppOnTheWatch failed for Foodvisor", t)
                false
            } finally {
                runCatching { sender.close() }
            }
        }
        _uiState.update {
            it.copy(statusNote = if (ok) "Opened Foodvisor on watch" else "Could not open Foodvisor on watch")
        }
        return ok
    }

    private fun buildSummary(st: FoodvisorUiState): PebbleModuleSummary {
        val c = st.config
        val remText = c.remainingKcal?.let { "${it} kcal left" } ?: "Not synced"
        val metric = when {
            c.boundWidgetId >= 0 -> "$remText · Widget"
            c.source == "journal" -> "$remText · Journal"
            else -> remText
        }
        val status = when {
            !c.enabled -> ModuleStatus.PAUSED
            c.boundWidgetId < 0 && !st.accessibilityConnected && c.remainingKcal == null -> ModuleStatus.SETUP_REQUIRED
            else -> ModuleStatus.ACTIVE
        }
        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "Foodvisor",
            subtitle = "Remaining daily calories on Pebble",
            watchappUuid = watchappUuid,
            status = status,
            statusLabel = when (status) {
                ModuleStatus.ACTIVE -> "Active"
                ModuleStatus.PAUSED -> "Paused"
                ModuleStatus.SETUP_REQUIRED -> "Setup"
                else -> "Ready"
            },
            detailMetric = metric,
            isEnabled = c.enabled,
        )
    }

    companion object {
        const val MODULE_ID = "foodvisor"
        private const val TAG = "FoodvisorModule"
    }
}
