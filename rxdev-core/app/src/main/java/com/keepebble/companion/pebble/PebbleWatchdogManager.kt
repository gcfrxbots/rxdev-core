package com.keepebble.companion.pebble

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.keepebble.companion.clairvoyance.ClairvoyanceNavNotificationService
import com.keepebble.companion.core.PairedBluetoothDevice
import com.keepebble.companion.shutterbeam.RxShutterAccessibilityService
import com.keepebble.companion.ui.MainActivity
import com.keepebble.core.watchdog.PebbleNotificationStatus
import com.keepebble.core.watchdog.PebbleWatchdogEngine
import com.keepebble.core.watchdog.WatchdogAction
import com.keepebble.core.watchdog.WatchdogConfig
import com.keepebble.core.watchdog.WatchdogState
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PebbleWatchdogEnvironment(
    val isXiaomiHyperOs: Boolean = false,
    val installedPebbleApps: List<InstalledPebbleApp> = emptyList(),
    val resolvedPebblePackage: String? = null,
    val resolvedPebbleLabel: String? = null,
    val pairedDevices: List<PairedBluetoothDevice> = emptyList(),
    val hasBluetoothConnectPermission: Boolean = false,
    val coreBatteryUnrestricted: Boolean = false,
    val pebbleBatteryUnrestricted: Boolean = false,
    val canDrawOverlays: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val accessibilityConnected: Boolean = false,
)

data class PebbleWatchdogUiState(
    val config: WatchdogConfig = WatchdogConfig(),
    val stats: WatchdogPersistedStats = WatchdogPersistedStats(),
    val env: PebbleWatchdogEnvironment = PebbleWatchdogEnvironment(),
    val state: WatchdogState = WatchdogState(),
    val connectedWatchName: String? = null,
    val statusHeadline: String = "Disabled",
    val lastActionNote: String? = null,
    val manualBusy: Boolean = false,
    val monitoringActive: Boolean = false,
    val recoveryInProgress: Boolean = false,
    val pendingDeferredNotice: Boolean = false,
)

/**
 * Coordinates multi-signal Pebble disconnect detection, proactive HyperOS anti-freeze
 * keep-warm IPC pings, and escalating silent-first recovery with optional deferred
 * stealth launch + Accessibility auto-return.
 */
class PebbleWatchdogManager(
    context: Context,
    private val prefs: PebbleWatchdogPreferences,
    private val scope: CoroutineScope,
    private val onStatusChanged: (String) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val stateLock = Any()

    private var watchCollectorJob: Job? = null
    private var tickerJob: Job? = null
    private var notificationJob: Job? = null
    private var recoveryJob: Job? = null

    @Volatile
    private var lastKeepWarmPingAtMs: Long = 0L

    @Volatile
    private var lastDisconnectReason: String = "watch disconnected"

    @Volatile
    private var pendingAutoReturnPackage: String? = null

    @Volatile
    private var pendingAutoReturnUseHome: Boolean = false

    @Volatile
    private var autoReturnCancelJob: Job? = null

    private val _uiState = MutableStateFlow(
        buildInitialState(prefs.loadConfig(), prefs.loadStats()),
    )
    val uiState: StateFlow<PebbleWatchdogUiState> = _uiState.asStateFlow()

    init {
        refreshEnvironment(notifyListener = false)
    }

    fun isEnabled(): Boolean = prefs.loadConfig().enabled

    fun notificationSummary(): String {
        val st = _uiState.value
        if (!st.config.enabled) return "Ready for RxDev Pebble apps"
        return when {
            st.state.isConnected -> {
                val watch = st.connectedWatchName ?: st.stats.lastConnectedWatchName ?: "Pebble"
                "Watchdog • $watch connected"
            }
            !st.state.bluetoothEnabled -> "Watchdog • Bluetooth off"
            st.state.airplaneModeEnabled -> "Watchdog • Airplane mode"
            st.recoveryInProgress -> "Watchdog • Recovering connection..."
            st.state.deferredForScreenOff -> "Watchdog • Will wake when screen locks"
            st.state.disconnectedSinceMs > 0L -> "Watchdog • Watch disconnected"
            else -> "Watchdog • Monitoring Pebble link"
        }
    }

    fun updateConfig(transform: (WatchdogConfig) -> WatchdogConfig): WatchdogConfig {
        val prev = prefs.loadConfig()
        val next = prefs.updateConfig(transform)
        _uiState.update { cur ->
            val updatedState = if (!next.enabled) {
                cur.state.copy(
                    stage1StartedAtMs = 0L,
                    deferredForScreenOff = false,
                    nextAllowedAttemptMs = 0L,
                )
            } else {
                cur.state
            }
            cur.copy(
                config = next,
                state = updatedState,
                pendingDeferredNotice = if (!next.enabled) false else cur.pendingDeferredNotice,
            )
        }
        refreshEnvironment()
        if (next.enabled) {
            PebbleWatchdogWorker.schedule(appContext)
            KeepSyncForegroundService.startAlwaysOn(appContext)
            startMonitoring()
            if (!prev.enabled) {
                recordEvent("Settings", "Enabled", "Watchdog monitoring active")
            }
        } else {
            cancelFallbackNotification()
            stopMonitoring()
            PebbleWatchdogWorker.cancel(appContext)
            if (prev.enabled) {
                recordEvent("Settings", "Disabled", "Watchdog stopped")
            }
        }
        publishHeadline()
        return next
    }

    fun refreshEnvironment(notifyListener: Boolean = true) {
        val cfg = _uiState.value.config
        val installed = PebbleAppWakeHelper.detectInstalledPebbleApps(appContext)
        val resolvedPkg = PebbleAppWakeHelper.resolveTargetPackage(appContext, cfg.targetPebblePackage)
        val resolvedLabel = installed.firstOrNull { it.packageName == resolvedPkg }?.label ?: resolvedPkg
        val hasBtPerm = hasBluetoothConnectPermission()
        val paired = if (hasBtPerm) loadPairedBluetoothDevices() else emptyList()
        val btOn = isBluetoothEnabled()
        val airplane = isAirplaneModeEnabled()
        val env = PebbleWatchdogEnvironment(
            isXiaomiHyperOs = BackgroundReliabilityHelper.isXiaomiHyperOs(appContext),
            installedPebbleApps = installed,
            resolvedPebblePackage = resolvedPkg,
            resolvedPebbleLabel = resolvedLabel,
            pairedDevices = paired,
            hasBluetoothConnectPermission = hasBtPerm,
            coreBatteryUnrestricted = BackgroundReliabilityHelper.isIgnoringBatteryOptimizations(appContext),
            pebbleBatteryUnrestricted = resolvedPkg?.let {
                BackgroundReliabilityHelper.isIgnoringBatteryOptimizations(appContext, it)
            } ?: false,
            canDrawOverlays = BackgroundReliabilityHelper.canDrawOverlays(appContext),
            notificationListenerEnabled = ClairvoyanceNavNotificationService.isServiceEnabled(appContext),
            accessibilityConnected = RxShutterAccessibilityService.isConnected.value,
        )
        _uiState.update { cur ->
            cur.copy(
                env = env,
                state = cur.state.copy(
                    bluetoothEnabled = btOn,
                    airplaneModeEnabled = airplane,
                ),
            )
        }
        publishHeadline(notifyListener = notifyListener)
    }

    fun startMonitoring() {
        if (!prefs.loadConfig().enabled) return
        synchronized(stateLock) {
            if (watchCollectorJob?.isActive == true && tickerJob?.isActive == true) {
                return
            }
            refreshEnvironment()
            _uiState.update { it.copy(monitoringActive = true) }

            watchCollectorJob?.cancel()
            watchCollectorJob = scope.launch(Dispatchers.IO) {
                runWatchCollectorLoop()
            }

            notificationJob?.cancel()
            notificationJob = scope.launch(Dispatchers.IO) {
                ClairvoyanceNavNotificationService.pebbleNotificationState.collect { signal ->
                    if (signal == null) return@collect
                    handlePebbleNotificationSignal(signal)
                }
            }

            tickerJob?.cancel()
            tickerJob = scope.launch(Dispatchers.IO) {
                runTickerLoop()
            }
        }
        publishHeadline()
    }

    fun stopMonitoring() {
        synchronized(stateLock) {
            watchCollectorJob?.cancel()
            watchCollectorJob = null
            notificationJob?.cancel()
            notificationJob = null
            tickerJob?.cancel()
            tickerJob = null
            recoveryJob?.cancel()
            recoveryJob = null
            autoReturnCancelJob?.cancel()
            autoReturnCancelJob = null
            _uiState.update {
                it.copy(
                    monitoringActive = false,
                    recoveryInProgress = false,
                )
            }
        }
        publishHeadline()
    }

    fun onBluetoothEvent(action: String, deviceName: String?, deviceAddress: String?, btState: Int? = null) {
        val now = System.currentTimeMillis()
        when (action) {
            "android.bluetooth.adapter.action.STATE_CHANGED" -> {
                val enabled = btState == android.bluetooth.BluetoothAdapter.STATE_ON
                val airplane = isAirplaneModeEnabled()
                _uiState.update { cur ->
                    cur.copy(
                        state = cur.state.copy(
                            bluetoothEnabled = enabled,
                            airplaneModeEnabled = airplane,
                            stage1StartedAtMs = if (!enabled) 0L else cur.state.stage1StartedAtMs,
                            deferredForScreenOff = if (!enabled) false else cur.state.deferredForScreenOff,
                        ),
                    )
                }
                if (!enabled) {
                    cancelFallbackNotification()
                }
                publishHeadline()
            }

            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val st = _uiState.value
                if (!PebbleWatchdogEngine.isLikelyPebbleDevice(
                        name = deviceName,
                        address = deviceAddress,
                        configuredAddress = st.config.targetWatchBtAddress,
                        lastConnectedWatchName = st.stats.lastConnectedWatchName,
                    )
                ) {
                    return
                }
                Log.d(TAG, "BT ACL_CONNECTED matched Pebble device: $deviceName ($deviceAddress)")
                // Do not declare full PebbleKit2 connection solely from ACL_CONNECTED; keep-warm
                // check confirms Pebble app link. Still clear backoff so recovery responds fast if needed.
                scope.launch(Dispatchers.IO) {
                    delay(1_200L)
                    val pkg = resolveTargetPackage()
                    val watches = PebbleAppWakeHelper.performKeepWarmPing(appContext, pkg)
                    if (!watches.isNullOrEmpty()) {
                        markConnected(watches.first().name, trigger = "BT Connected")
                    }
                }
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val st = _uiState.value
                if (!st.config.enabled) return
                if (!PebbleWatchdogEngine.isLikelyPebbleDevice(
                        name = deviceName,
                        address = deviceAddress,
                        configuredAddress = st.config.targetWatchBtAddress,
                        lastConnectedWatchName = st.stats.lastConnectedWatchName,
                    )
                ) {
                    return
                }
                Log.i(TAG, "BT ACL_DISCONNECTED matched Pebble device: $deviceName ($deviceAddress)")
                markDisconnected(reason = "BT disconnected (${deviceName ?: "watch"})", nowMs = now)
            }
        }
    }

    fun onScreenStateChanged(interactive: Boolean) {
        if (!interactive) {
            evaluateNow(trigger = "screen off")
        }
    }

    fun triggerKeepWarmProbeFromWorker() {
        val cfg = prefs.loadConfig()
        if (!cfg.enabled) return
        scope.launch(Dispatchers.IO) {
            val pkg = resolveTargetPackage()
            val watches = PebbleAppWakeHelper.performKeepWarmPing(appContext, pkg)
            if (watches != null) {
                if (watches.isNotEmpty()) {
                    markConnected(watches.first().name, trigger = "Worker Check")
                } else {
                    markDisconnected("Worker found no watch", System.currentTimeMillis())
                    evaluateNow("worker probe")
                }
            } else {
                // Provider dead / frozen
                markDisconnected("Pebble provider unresponsive", System.currentTimeMillis())
                PebbleAppWakeHelper.performSilentWake(appContext, pkg)
                recordEvent("Worker", "Silent Wake", "Provider unresponsive; sent silent wake")
            }
        }
    }

    fun triggerManualSilentWake() {
        scope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(manualBusy = true, lastActionNote = "Running silent IPC wake...") }
            val pkg = resolveTargetPackage()
            val poked = PebbleAppWakeHelper.performSilentWake(appContext, pkg)
            delay(2_000L)
            val watches = PebbleAppWakeHelper.performKeepWarmPing(appContext, pkg)
            val note = when {
                !watches.isNullOrEmpty() -> {
                    markConnected(watches.first().name, trigger = "Manual Silent Wake")
                    "Watch connected (${watches.first().name})"
                }
                poked -> {
                    recordEvent("Manual", "Silent Wake", "IPC wake sent (watch still disconnected)")
                    "Silent wake sent to ${pkg ?: "Pebble app"}"
                }
                else -> {
                    recordEvent("Manual", "Silent Wake", "No reachable Pebble IPC endpoint")
                    "No silent IPC endpoint answered"
                }
            }
            _uiState.update { it.copy(manualBusy = false, lastActionNote = note) }
        }
    }

    fun triggerManualFullWake() {
        scope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(manualBusy = true, lastActionNote = "Opening Pebble app...") }
            val pkg = resolveTargetPackage()
            if (pkg == null) {
                _uiState.update {
                    it.copy(manualBusy = false, lastActionNote = "No installed Pebble app detected")
                }
                return@launch
            }
            val launched = PebbleAppWakeHelper.launchPebbleApp(appContext, pkg, useNoAnimation = false)
            recordEvent(
                trigger = "Manual",
                stage = "Launch App",
                outcome = if (launched) "Launched $pkg" else "Launch blocked ($pkg)",
            )
            _uiState.update {
                it.copy(
                    manualBusy = false,
                    lastActionNote = if (launched) "Launched $pkg" else "Launch blocked — check HyperOS pop-up permission",
                )
            }
        }
    }

    fun clearHistory() {
        val stats = prefs.clearHistory()
        _uiState.update { it.copy(stats = stats) }
    }

    private suspend fun runWatchCollectorLoop() {
        while (scope.isActive && prefs.loadConfig().enabled) {
            try {
                val retriever = DefaultPebbleInfoRetriever(appContext)
                retriever.getConnectedWatches()
                    .catch { err ->
                        Log.w(TAG, "PebbleKit2 watch flow error: ${err.message}")
                        throw err
                    }
                    .collect { watches ->
                        if (watches.isNotEmpty()) {
                            markConnected(watches.first().name, trigger = "PebbleKit2")
                        } else {
                            markDisconnected("PebbleKit2 reported 0 watches", System.currentTimeMillis())
                        }
                    }
            } catch (t: Throwable) {
                if (!scope.isActive || !prefs.loadConfig().enabled) break
                Log.w(TAG, "Watch flow disconnected/crashed; marking provider dead: ${t.message}")
                markDisconnected("Pebble app provider died", System.currentTimeMillis())
                delay(5_000L)
            }
        }
    }

    private suspend fun runTickerLoop() {
        while (scope.isActive && prefs.loadConfig().enabled) {
            val now = System.currentTimeMillis()
            val cfg = prefs.loadConfig()

            // Refresh radio state
            val btOn = isBluetoothEnabled()
            val airplane = isAirplaneModeEnabled()
            _uiState.update { cur ->
                cur.copy(
                    state = cur.state.copy(
                        bluetoothEnabled = btOn,
                        airplaneModeEnabled = airplane,
                    ),
                )
            }

            // Proactive HyperOS Millet anti-freeze keep-warm IPC ping
            if (cfg.keepWarmEnabled && btOn && !airplane) {
                val intervalMs = cfg.keepWarmIntervalSec.coerceIn(30, 1800) * 1000L
                if (now - lastKeepWarmPingAtMs >= intervalMs) {
                    lastKeepWarmPingAtMs = now
                    val pkg = resolveTargetPackage()
                    val watches = PebbleAppWakeHelper.performKeepWarmPing(appContext, pkg)
                    if (watches != null) {
                        if (watches.isNotEmpty()) {
                            markConnected(watches.first().name, trigger = "Keep-Warm")
                        } else {
                            markDisconnected("Keep-warm saw 0 watches", now)
                        }
                    } else if (_uiState.value.state.hasEverSeenWatch || cfg.targetWatchBtAddress.isNotBlank()) {
                        markDisconnected("Pebble app frozen/unresponsive", now)
                    }
                }
            }

            evaluateNow(trigger = "heartbeat")
            delay(TICK_INTERVAL_MS)
        }
    }

    private fun handlePebbleNotificationSignal(signal: ClairvoyanceNavNotificationService.PebbleNotificationSignal) {
        val cfg = prefs.loadConfig()
        if (!cfg.enabled) return
        val targetPkg = resolveTargetPackage()
        if (targetPkg != null && signal.packageName != targetPkg) return

        when (signal.status) {
            PebbleNotificationStatus.REMOVED -> {
                if (_uiState.value.state.hasEverSeenWatch) {
                    markDisconnected("Pebble ongoing notification killed", signal.updatedAtMs)
                }
            }
            PebbleNotificationStatus.DISCONNECTED -> {
                markDisconnected(
                    "Pebble notification: ${signal.summary ?: "disconnected"}",
                    signal.updatedAtMs,
                )
            }
            PebbleNotificationStatus.CONNECTED,
            PebbleNotificationStatus.UNKNOWN,
            -> Unit
        }
    }

    private fun markConnected(watchName: String?, trigger: String) {
        val now = System.currentTimeMillis()
        val wasDisconnected = !_uiState.value.state.isConnected && _uiState.value.state.disconnectedSinceMs > 0L
        val wasStage1Only = _uiState.value.state.stage1StartedAtMs > 0L && !_uiState.value.state.deferredForScreenOff
        val statsAfterWatch = prefs.recordConnectedWatch(watchName, now)
        val updatedStats = if (wasDisconnected && (_uiState.value.recoveryInProgress || _uiState.value.state.stage1StartedAtMs > 0L || _uiState.value.pendingDeferredNotice)) {
            val s = prefs.recordRecovery(silent = wasStage1Only, nowMs = now)
            prefs.appendEvent(
                trigger = trigger,
                stage = if (wasStage1Only) "Silent Recovery" else "Recovered",
                outcome = "Connected to ${watchName ?: "Pebble"}",
                timestampMs = now,
            )
            if (prefs.loadConfig().notifyOnRecovery) {
                postRecoveryNotice(watchName ?: "Pebble", silent = wasStage1Only)
            }
            s
        } else {
            statsAfterWatch
        }

        _uiState.update { cur ->
            cur.copy(
                stats = updatedStats,
                connectedWatchName = watchName ?: cur.connectedWatchName,
                state = PebbleWatchdogEngine.onConnected(cur.state),
                recoveryInProgress = false,
                pendingDeferredNotice = false,
                lastActionNote = if (wasDisconnected) "Reconnected to ${watchName ?: "Pebble"}" else cur.lastActionNote,
            )
        }
        cancelFallbackNotification()

        // If we stealth-launched the Pebble app and Accessibility is available, return Home/Back now.
        val returnPkg = pendingAutoReturnPackage
        if (returnPkg != null) {
            val useHome = pendingAutoReturnUseHome
            pendingAutoReturnPackage = null
            autoReturnCancelJob?.cancel()
            autoReturnCancelJob = null
            scope.launch(Dispatchers.Main) {
                delay(400L)
                RxShutterAccessibilityService.returnFromPackage(returnPkg, useHome = useHome)
            }
        }

        publishHeadline()
    }

    private fun markDisconnected(reason: String, nowMs: Long) {
        val prev = _uiState.value.state
        val newlyDisconnected = prev.isConnected || prev.disconnectedSinceMs == 0L
        lastDisconnectReason = reason
        val stats = if (newlyDisconnected) {
            prefs.recordDisconnect(nowMs)
            prefs.appendEvent(
                trigger = "Detect",
                stage = "Disconnected",
                outcome = reason,
                timestampMs = nowMs,
            )
        } else {
            _uiState.value.stats
        }
        _uiState.update { cur ->
            cur.copy(
                stats = stats,
                connectedWatchName = null,
                state = PebbleWatchdogEngine.onDisconnected(cur.state, nowMs),
            )
        }
        publishHeadline()
    }

    private fun evaluateNow(trigger: String) {
        val st = _uiState.value
        val now = System.currentTimeMillis()
        val action = PebbleWatchdogEngine.evaluate(
            state = st.state,
            config = st.config,
            screenInteractive = isScreenInteractive(),
            nowMs = now,
            reason = lastDisconnectReason,
        )

        when (action) {
            WatchdogAction.None -> Unit

            is WatchdogAction.RunSilentWake -> {
                if (recoveryJob?.isActive == true) return
                _uiState.update { cur ->
                    cur.copy(
                        recoveryInProgress = true,
                        state = cur.state.copy(stage1StartedAtMs = now),
                        lastActionNote = "Running Stage 1 silent wake...",
                    )
                }
                publishHeadline()
                recoveryJob = scope.launch(Dispatchers.IO) {
                    val pkg = resolveTargetPackage()
                    val poked = PebbleAppWakeHelper.performSilentWake(appContext, pkg)
                    recordEvent(
                        trigger = trigger,
                        stage = "Stage 1 Silent",
                        outcome = if (poked) "Woke ${pkg ?: "Pebble"} IPC; verifying" else "No IPC endpoint responded",
                    )
                }
            }

            is WatchdogAction.NotifyAndDeferForScreenOff -> {
                _uiState.update { cur ->
                    cur.copy(
                        recoveryInProgress = false,
                        pendingDeferredNotice = true,
                        state = cur.state.copy(deferredForScreenOff = true),
                        lastActionNote = "Silent wake missed; queued for screen off",
                    )
                }
                postReconnectNotification(
                    title = "Pebble disconnected",
                    text = "Tap to open Pebble now, or RxDev Core will wake it when your screen turns off.",
                )
                recordEvent(trigger, "Stage 2 Deferred", "Screen on; waiting for screen off or tap")
                publishHeadline()
            }

            is WatchdogAction.NotifyOnly -> {
                applyBackoffAfterCycle("Stage 1 missed (Silent-Only mode)", trigger)
                postReconnectNotification(
                    title = "Pebble disconnected",
                    text = "Silent wake did not reconnect. Tap to open the Pebble app.",
                )
            }

            is WatchdogAction.LaunchPebbleApp -> {
                val pkg = resolveTargetPackage()
                if (pkg == null) {
                    applyBackoffAfterCycle("No installed Pebble app found", trigger)
                    return
                }
                val screenWasOff = !isScreenInteractive()
                val launched = PebbleAppWakeHelper.launchPebbleApp(appContext, pkg, useNoAnimation = true)
                if (launched) {
                    if (action.returnToBackground && RxShutterAccessibilityService.isConnected.value) {
                        pendingAutoReturnPackage = pkg
                        pendingAutoReturnUseHome = screenWasOff
                        autoReturnCancelJob?.cancel()
                        autoReturnCancelJob = scope.launch(Dispatchers.Main) {
                            delay(AUTO_RETURN_TIMEOUT_MS)
                            val target = pendingAutoReturnPackage
                            pendingAutoReturnPackage = null
                            if (target != null) {
                                RxShutterAccessibilityService.returnFromPackage(target, useHome = screenWasOff)
                            }
                        }
                    }
                    applyBackoffAfterCycle("Stage 2 launched $pkg", trigger)
                    _uiState.update { it.copy(pendingDeferredNotice = false) }
                } else {
                    postReconnectNotification(
                        title = "Pebble disconnected — tap to wake",
                        text = "Android/HyperOS blocked background launch. Enable Pop-up Windows or Accessibility.",
                    )
                    applyBackoffAfterCycle("Stage 2 launch blocked ($pkg); posted notification", trigger)
                }
            }
        }
    }

    private fun applyBackoffAfterCycle(outcome: String, trigger: String) {
        val now = System.currentTimeMillis()
        val prevFailures = _uiState.value.state.consecutiveFailures
        val nextFailures = prevFailures + 1
        val delayMs = PebbleWatchdogEngine.backoffDelayMs(nextFailures)
        val nextAllowed = now + delayMs
        _uiState.update { cur ->
            cur.copy(
                recoveryInProgress = false,
                state = cur.state.copy(
                    consecutiveFailures = nextFailures,
                    nextAllowedAttemptMs = nextAllowed,
                    stage1StartedAtMs = 0L,
                    deferredForScreenOff = false,
                ),
                lastActionNote = "$outcome (retry in ${delayMs / 60_000L}m)",
            )
        }
        recordEvent(trigger, "Backoff #${nextFailures}", "$outcome; next in ${delayMs / 60_000L}m")
        publishHeadline()
    }

    private fun recordEvent(trigger: String, stage: String, outcome: String) {
        val updated = prefs.appendEvent(trigger, stage, outcome)
        _uiState.update { it.copy(stats = updated) }
    }

    private fun publishHeadline(notifyListener: Boolean = true) {
        val st = _uiState.value
        val headline = when {
            !st.config.enabled -> "Disabled"
            !st.state.bluetoothEnabled -> "Paused (Bluetooth off)"
            st.state.airplaneModeEnabled -> "Paused (Airplane mode)"
            st.state.isConnected -> "Connected • ${st.connectedWatchName ?: st.stats.lastConnectedWatchName ?: "Pebble"}"
            st.recoveryInProgress -> "Recovering (Stage 1 silent wake)"
            st.state.deferredForScreenOff -> "Waiting for screen off to wake"
            st.state.disconnectedSinceMs > 0L -> "Disconnected • monitoring"
            st.state.hasEverSeenWatch -> "Monitoring"
            else -> "Waiting for first watch connection"
        }
        _uiState.update { it.copy(statusHeadline = headline) }
        if (notifyListener) {
            onStatusChanged(notificationSummary())
        }
    }

    private fun resolveTargetPackage(): String? =
        PebbleAppWakeHelper.resolveTargetPackage(appContext, _uiState.value.config.targetPebblePackage)

    private fun isScreenInteractive(): Boolean {
        val pm = appContext.getSystemService(PowerManager::class.java) ?: return true
        return runCatching { pm.isInteractive }.getOrDefault(true)
    }

    private fun isBluetoothEnabled(): Boolean {
        val bm = appContext.getSystemService(BluetoothManager::class.java) ?: return true
        return runCatching { bm.adapter?.isEnabled ?: true }.getOrDefault(true)
    }

    private fun isAirplaneModeEnabled(): Boolean = runCatching {
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
    }.getOrDefault(false)

    private fun hasBluetoothConnectPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun loadPairedBluetoothDevices(): List<PairedBluetoothDevice> {
        val bm = appContext.getSystemService(BluetoothManager::class.java) ?: return emptyList()
        val adapter = runCatching { bm.adapter }.getOrNull() ?: return emptyList()
        return runCatching {
            adapter.bondedDevices
                .orEmpty()
                .map { dev ->
                    PairedBluetoothDevice(
                        name = dev.name?.ifBlank { dev.address } ?: dev.address,
                        address = dev.address,
                    )
                }
                .sortedBy { it.name.lowercase() }
        }.getOrDefault(emptyList())
    }

    private fun ensureAlertChannel() {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "Pebble Reconnect Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Alerts when your Pebble watch disconnects and needs attention"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun postReconnectNotification(title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureAlertChannel()
        val targetPkg = resolveTargetPackage()
        val openIntent = targetPkg?.let { appContext.packageManager.getLaunchIntentForPackage(it) }
            ?: Intent(appContext, MainActivity::class.java)
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            appContext,
            ALERT_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(appContext, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.notify(ALERT_NOTIFICATION_ID, n)
        }
    }

    private fun postRecoveryNotice(watchName: String, silent: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureAlertChannel()
        val mode = if (silent) "silently" else "automatically"
        val n = NotificationCompat.Builder(appContext, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Pebble reconnected")
            .setContentText("Reconnected to $watchName $mode.")
            .setAutoCancel(true)
            .setTimeoutAfter(8_000L)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.notify(RECOVERY_NOTIFICATION_ID, n)
        }
    }

    private fun cancelFallbackNotification() {
        runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.cancel(ALERT_NOTIFICATION_ID)
        }
    }

    companion object {
        private const val TAG = "PebbleWatchdog"
        private const val ALERT_CHANNEL_ID = "pebble_watchdog_alerts"
        private const val ALERT_NOTIFICATION_ID = 4201
        private const val RECOVERY_NOTIFICATION_ID = 4202
        private const val TICK_INTERVAL_MS = 5_000L
        private const val AUTO_RETURN_TIMEOUT_MS = 3_500L

        private fun buildInitialState(
            cfg: WatchdogConfig,
            stats: WatchdogPersistedStats,
        ): PebbleWatchdogUiState {
            val hasSeenBefore = !stats.lastConnectedWatchName.isNullOrBlank() || stats.lastConnectedWatchAtMs > 0L
            return PebbleWatchdogUiState(
                config = cfg,
                stats = stats,
                state = WatchdogState(hasEverSeenWatch = hasSeenBefore),
                statusHeadline = if (cfg.enabled) "Monitoring" else "Disabled",
            )
        }
    }
}
