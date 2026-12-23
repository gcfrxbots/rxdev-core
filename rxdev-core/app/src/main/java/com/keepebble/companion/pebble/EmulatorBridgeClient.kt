package com.keepebble.companion.pebble

import android.util.Log
import com.keepebble.companion.core.PebbleCoreRouter
import com.keepebble.core.protocol.PebbleProtocol
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * HTTP bridge client for testing Keepebble on an Android Emulator against the Docker
 * Pebble Time 2 (emery) emulator running emu_bridge.py on port 6081 (10.0.2.2:6081).
 */
class EmulatorBridgeClient(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _bridgeUrl = MutableStateFlow(DEFAULT_URL)
    val bridgeUrl: StateFlow<String> = _bridgeUrl.asStateFlow()

    private val _connectedWatchName = MutableStateFlow<String?>(null)
    val connectedWatchName: StateFlow<String?> = _connectedWatchName.asStateFlow()

    private val _lastBridgeError = MutableStateFlow<String?>(null)
    val lastBridgeError: StateFlow<String?> = _lastBridgeError.asStateFlow()

    private val _bleThrottleBytesPerSec = MutableStateFlow(8192)
    val bleThrottleBytesPerSec: StateFlow<Int> = _bleThrottleBytesPerSec.asStateFlow()

    val isEnabled: Boolean
        get() = _enabled.value

    private var processor: WatchMessageProcessor? = null
    private var router: PebbleCoreRouter? = null
    private var pollJob: Job? = null

    fun setBleThrottleBytesPerSec(bytesPerSec: Int) {
        _bleThrottleBytesPerSec.value = bytesPerSec.coerceAtLeast(0)
    }

    fun attachProcessor(processor: WatchMessageProcessor) {
        this.processor = processor
    }

    fun attachRouter(router: PebbleCoreRouter) {
        this.router = router
    }

    fun setBridgeUrl(url: String) {
        val cleaned = url.trim().trimEnd('/')
        if (cleaned.isNotEmpty()) {
            _bridgeUrl.value = cleaned
        }
    }

    fun setEnabled(enable: Boolean, url: String = _bridgeUrl.value) {
        setBridgeUrl(url)
        _enabled.value = enable
        pollJob?.cancel()
        pollJob = null

        if (!enable) {
            _connectedWatchName.value = null
            _lastBridgeError.value = null
            return
        }

        pollJob = scope.launch {
            var initialSyncSent = false
            var bridgeHealthy = false
            while (isActive && _enabled.value) {
                try {
                    val base = _bridgeUrl.value
                    if (!bridgeHealthy) {
                        val health = getJson("$base/health")
                        if (health["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                            val watchName = health["watch"]?.jsonPrimitive?.contentOrNull
                                ?: "Pebble Time 2 (emery)"
                            _connectedWatchName.value = "$watchName via Bridge"
                            _lastBridgeError.value = null
                            bridgeHealthy = true
                        } else {
                            _connectedWatchName.value = null
                            _lastBridgeError.value = health["error"]?.jsonPrimitive?.contentOrNull
                                ?: "Bridge unavailable"
                            initialSyncSent = false
                        }
                    }

                    if (bridgeHealthy) {
                        if (!initialSyncSent) {
                            initialSyncSent = true
                            val initDict: PebbleDictionary = mapOf(
                                PebbleProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(PebbleProtocol.MSG_W2P_INIT),
                            )
                            val activeRouter = router
                            if (activeRouter != null) {
                                val keepebble = activeRouter.registeredModules()
                                    .firstOrNull { it.watchappUuid == PebbleProtocol.WATCHAPP_UUID && it.isReadyForWatch() }
                                if (keepebble != null) {
                                    activeRouter.onMessageReceived(keepebble.watchappUuid, initDict, null)
                                }
                            } else {
                                processor?.handleMessage(
                                    msgType = PebbleProtocol.MSG_W2P_INIT,
                                    data = emptyMap(),
                                    watch = null,
                                )
                            }
                        }

                        val polled = getJson("$base/poll")
                        val pollErr = polled["error"]?.jsonPrimitive?.contentOrNull
                        if (pollErr != null) {
                            bridgeHealthy = false
                            _connectedWatchName.value = null
                            _lastBridgeError.value = pollErr
                            initialSyncSent = false
                        } else {
                            val msgs = polled["messages"]?.jsonArray
                            if (msgs != null) {
                                for (elem in msgs) {
                                    val msgObj = elem.jsonObject
                                    val uuid = runCatching {
                                        UUID.fromString(msgObj["uuid"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                    }.getOrDefault(PebbleProtocol.WATCHAPP_UUID)
                                    val dataObj = msgObj["data"]?.jsonObject ?: continue
                                    val dict = jsonToPebbleDictionary(dataObj)
                                    val activeRouter = router
                                    if (activeRouter != null) {
                                        activeRouter.onMessageReceived(uuid, dict, null)
                                    } else {
                                        val msgType = (dict[PebbleProtocol.KEY_MSG_TYPE] as? PebbleDictionaryItem.UInt32)
                                            ?.value?.toUByte() ?: continue
                                        processor?.handleMessage(msgType, dict, null)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    bridgeHealthy = false
                    _connectedWatchName.value = null
                    _lastBridgeError.value = e.message ?: "Bridge connection failed"
                    initialSyncSent = false
                }
                delay(if (bridgeHealthy) 50L else 200L)
            }
        }
    }

    suspend fun sendDictionary(watchappUUID: UUID, data: PebbleDictionary): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val payload = buildJsonObject {
                    put("uuid", watchappUUID.toString())
                    put(
                        "entries",
                        buildJsonArray {
                            for ((key, item) in data) {
                                val entry = buildJsonObject {
                                    put("key", key.toLong())
                                    when (item) {
                                        is PebbleDictionaryItem.UInt8 -> {
                                            put("type", "uint8")
                                            put("value", item.value.toLong())
                                        }
                                        is PebbleDictionaryItem.UInt16 -> {
                                            put("type", "uint16")
                                            put("value", item.value.toLong())
                                        }
                                        is PebbleDictionaryItem.UInt32 -> {
                                            put("type", "uint32")
                                            put("value", item.value.toLong())
                                        }
                                        is PebbleDictionaryItem.Int8 -> {
                                            put("type", "int8")
                                            put("value", item.value.toLong())
                                        }
                                        is PebbleDictionaryItem.Int16 -> {
                                            put("type", "int16")
                                            put("value", item.value.toLong())
                                        }
                                        is PebbleDictionaryItem.Int32 -> {
                                            put("type", "int32")
                                            put("value", item.value.toLong())
                                        }
                                        is PebbleDictionaryItem.Text -> {
                                            put("type", "string")
                                            put("value", item.value)
                                        }
                                        is PebbleDictionaryItem.Bytes -> {
                                            put("type", "bytes")
                                            put("value", bytesToHex(item.value))
                                        }
                                    }
                                }
                                add(entry)
                            }
                        },
                    )
                }

                val body = json.encodeToString(JsonObject.serializer(), payload)
                    .toRequestBody(JSON_MEDIA_TYPE)
                val req = Request.Builder()
                    .url("${_bridgeUrl.value}/send")
                    .post(body)
                    .build()

                val startNs = System.nanoTime()
                val ok = httpClient.newCall(req).execute().use { res ->
                    val success = res.isSuccessful
                    if (!success) {
                        val err = res.body?.string().orEmpty()
                        Log.w(TAG, "Bridge send failed (${res.code}): $err")
                        _lastBridgeError.value = "Send failed (${res.code})"
                    }
                    success
                }
                val throttleBps = _bleThrottleBytesPerSec.value
                if (ok && throttleBps > 0) {
                    val wireBytes = estimateWireBytes(data)
                    val requiredMs = maxOf(MIN_BLE_PACKET_RTT_MS, (wireBytes * 1000L) / throttleBps.toLong())
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    val remaining = requiredMs - elapsedMs
                    if (remaining > 0) {
                        delay(remaining)
                    }
                }
                ok
            } catch (e: Exception) {
                Log.w(TAG, "Bridge send error", e)
                _lastBridgeError.value = e.message ?: "Bridge send failed"
                false
            }
        }

    private fun getJson(url: String): JsonObject {
        val req = Request.Builder().url(url).get().build()
        httpClient.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            return json.parseToJsonElement(raw).jsonObject
        }
    }

    private fun jsonToPebbleDictionary(dataObj: JsonObject): PebbleDictionary {
        val map = LinkedHashMap<UInt, PebbleDictionaryItem>()
        for ((kStr, elem) in dataObj) {
            val key = kStr.toUIntOrNull() ?: continue
            val prim = elem as? JsonPrimitive ?: continue
            if (prim.isString) {
                map[key] = PebbleDictionaryItem.Text(prim.content)
            } else {
                val longVal = prim.longOrNull ?: continue
                map[key] = PebbleDictionaryItem.UInt32(longVal.toUInt())
            }
        }
        return map
    }

    private fun estimateWireBytes(data: PebbleDictionary): Int {
        var total = 16 // AppMessage envelope overhead
        for ((_, item) in data) {
            total += 8 + when (item) {
                is PebbleDictionaryItem.UInt8, is PebbleDictionaryItem.Int8 -> 1
                is PebbleDictionaryItem.UInt16, is PebbleDictionaryItem.Int16 -> 2
                is PebbleDictionaryItem.UInt32, is PebbleDictionaryItem.Int32 -> 4
                is PebbleDictionaryItem.Text -> item.value.toByteArray(Charsets.UTF_8).size + 1
                is PebbleDictionaryItem.Bytes -> item.value.size
            }
        }
        return total
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hex = HEX_CHARS
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    companion object {
        const val DEFAULT_URL = "http://10.0.2.2:6081"
        private const val MIN_BLE_PACKET_RTT_MS = 20L
        private const val TAG = "EmulatorBridgeClient"
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
