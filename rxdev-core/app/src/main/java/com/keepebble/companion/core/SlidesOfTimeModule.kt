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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID

private data class SotSnapshot(
    val hasFoodvisor: Boolean,
    val foodvisorKcal: Int,
    val hlStress: Int,
    val hlRestingHr: Int,
    val hlSensitivity: Int,
)

/**
 * Background companion bridge for the Slides of Time RX watchface.
 * Pushes Foodvisor remaining daily calories and HealthLog baseline/stress values via:
 *  1) Direct PebbleKit Android AppMessage pushes (on watchface open/message, upstream update, and periodic 15-min timer)
 *  2) A loopback-only HTTP endpoint (http://127.0.0.1:41937/sot-data) queried by the watchface's PKJS
 *     so it always gets live data reliably even when the Foodvisor app is never opened.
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

    @Volatile
    private var bridgeStarted = false

    private var serverSocket: ServerSocket? = null
    private var httpJob: Job? = null
    private var periodicJob: Job? = null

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

    fun startBridge() {
        synchronized(this) {
            if (bridgeStarted) return
            bridgeStarted = true
        }
        startLoopbackServer()
        startPeriodicSync()
    }

    private fun startLoopbackServer() {
        httpJob?.cancel()
        httpJob = scope.launch(Dispatchers.IO) {
            val socket = runCatching {
                ServerSocket(LOOPBACK_PORT, 8, InetAddress.getByName("127.0.0.1"))
            }.onFailure { err ->
                Log.w(TAG, "Slides of Time RX loopback server could not bind port $LOOPBACK_PORT: ${err.message}")
            }.getOrNull() ?: return@launch

            serverSocket = socket
            Log.i(TAG, "Slides of Time RX loopback server listening on 127.0.0.1:$LOOPBACK_PORT")
            try {
                while (isActive && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: continue
                    scope.launch(Dispatchers.IO) {
                        handleClient(client)
                    }
                }
            } finally {
                runCatching { socket.close() }
                if (serverSocket === socket) serverSocket = null
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 3_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII))
                val requestLine = reader.readLine().orEmpty()
                // Drain remaining request headers quickly.
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }

                val isOptions = requestLine.startsWith("OPTIONS ")
                val isSotData = requestLine.contains(" /sot-data")
                val out = sock.getOutputStream()

                if (isOptions) {
                    val resp = buildString {
                        append("HTTP/1.1 204 No Content\r\n")
                        append("Access-Control-Allow-Origin: *\r\n")
                        append("Access-Control-Allow-Methods: GET, OPTIONS\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(resp.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                    return@runCatching
                }

                if (!isSotData) {
                    val body = "{\"error\":\"not_found\"}"
                    val bytes = body.toByteArray(StandardCharsets.UTF_8)
                    val resp = "HTTP/1.1 404 Not Found\r\nContent-Type: application/json\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    out.write(resp.toByteArray(StandardCharsets.UTF_8))
                    out.write(bytes)
                    out.flush()
                    return@runCatching
                }

                // Trigger an asynchronous widget refresh so subsequent fetches stay fresh too.
                runCatching { foodvisorWidgetBridge.requestWidgetRefresh() }

                val snap = buildSnapshot()
                val json = JSONObject().apply {
                    put("has_foodvisor", snap.hasFoodvisor)
                    put("foodvisor_kcal", snap.foodvisorKcal)
                    put("hl_stress", snap.hlStress)
                    put("hl_resting_hr", snap.hlRestingHr)
                    put("hl_sensitivity", snap.hlSensitivity)
                }.toString()
                val bytes = json.toByteArray(StandardCharsets.UTF_8)
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(header.toByteArray(StandardCharsets.UTF_8))
                out.write(bytes)
                out.flush()
            }
        }
    }

    private fun startPeriodicSync() {
        periodicJob?.cancel()
        periodicJob = scope.launch(Dispatchers.IO) {
            delay(3_000L)
            while (isActive) {
                runCatching { foodvisorWidgetBridge.requestWidgetRefresh() }
                delay(2_000L)
                runCatching { pushDataToWatch(activeWatch) }
                delay(PERIODIC_SYNC_INTERVAL_MS)
            }
        }
    }

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        activeWatch = watch
        foodvisorWidgetBridge.requestWidgetRefresh()
        pushDataToWatch(watch)
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        if (activeWatch == watch) activeWatch = null
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (watch != null) activeWatch = watch
        foodvisorWidgetBridge.requestWidgetRefresh()
        pushDataToWatch(watch ?: activeWatch)
    }

    fun pushDataToWatchAsync() {
        scope.launch(Dispatchers.IO) {
            pushDataToWatch(activeWatch)
        }
    }

    private fun buildSnapshot(): SotSnapshot {
        val fv = foodvisorPrefs.load()
        var hasFoodvisor = false
        var foodvisorKcal = 0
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
                hasFoodvisor = true
                foodvisorKcal = kcalValue.coerceIn(0, 9999)
            }
        }

        val hlCfg = healthLogPrefs.load()
        val hlState = healthLogUiStateProvider()
        val hlStress = if (hlState.watchLastStress in 1..100) hlState.watchLastStress else 0
        val effectiveRestingHr = when {
            hlCfg.restingHrOverride in 45..95 -> hlCfg.restingHrOverride
            hlState.watchRestingHr in 40..120 -> hlState.watchRestingHr
            else -> 0
        }
        val sensitivity = hlCfg.sensitivity.coerceIn(0, 2)

        return SotSnapshot(
            hasFoodvisor = hasFoodvisor,
            foodvisorKcal = foodvisorKcal,
            hlStress = hlStress,
            hlRestingHr = effectiveRestingHr,
            hlSensitivity = sensitivity,
        )
    }

    suspend fun pushDataToWatch(targetWatch: WatchIdentifier? = activeWatch): Boolean {
        val snap = buildSnapshot()
        val dict = mutableMapOf<UInt, PebbleDictionaryItem>()

        if (snap.hasFoodvisor) {
            dict[KEY_FOODVISOR_KCAL] = PebbleDictionaryItem.Int32(snap.foodvisorKcal)
        }
        if (snap.hlStress in 1..100) {
            dict[KEY_HL_STRESS] = PebbleDictionaryItem.UInt8(snap.hlStress.toUByte())
        }
        if (snap.hlRestingHr > 0) {
            dict[KEY_HL_RESTING_HR] = PebbleDictionaryItem.UInt8(snap.hlRestingHr.toUByte())
        }
        dict[KEY_HL_SENSITIVITY] = PebbleDictionaryItem.UInt8(snap.hlSensitivity.toUByte())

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

        const val LOOPBACK_PORT = 41937
        private const val PERIODIC_SYNC_INTERVAL_MS = 15L * 60L * 1000L

        private const val TAG = "SlidesOfTimeModule"
    }
}
