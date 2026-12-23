package com.rxdev.clairvoyance

import android.content.Context
import android.util.Log
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ClairvoyancePebbleBridge(
    context: Context,
    private val repo: ClairvoyanceRepository,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val sendMutex = Mutex()
    private var sender: DefaultPebbleSender? = null
    @Volatile
    private var activeWatch: WatchIdentifier? = null

    fun onWatchOpened(watch: WatchIdentifier) {
        activeWatch = watch
        repo.setWatchActive(true)
        scope.launch(Dispatchers.IO) {
            repo.refreshAll(pushToWatch = true)
        }
    }

    fun onWatchClosed(watch: WatchIdentifier) {
        if (activeWatch == watch) {
            activeWatch = null
        }
        repo.setWatchActive(false)
    }

    fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (watch != null) activeWatch = watch
        val msgTypeInt = data.getUInt(ClairvoyanceProtocol.KEY_MSG_TYPE) ?: run {
            Log.w(TAG, "RX missing KEY_MSG_TYPE keys=${data.keys}")
            return
        }
        val msgType = msgTypeInt.toUByte()
        Log.i(TAG, "RX msgType=$msgType watch=$watch")

        if (msgType != ClairvoyanceProtocol.MSG_W2P_STOP) {
            repo.markWatchActiveNoRefresh()
        }

        when (msgType) {
            ClairvoyanceProtocol.MSG_W2P_START,
            ClairvoyanceProtocol.MSG_W2P_REFRESH -> repo.setWatchActive(true)
            ClairvoyanceProtocol.MSG_W2P_STOP -> repo.setWatchActive(false)
            ClairvoyanceProtocol.MSG_W2P_SET_RANGE -> {
                val r = data.getUInt(ClairvoyanceProtocol.KEY_RANGE_M) ?: return
                repo.adjustRange(r)
            }
            ClairvoyanceProtocol.MSG_W2P_SET_MAX_POIS -> {
                val m = data.getUInt(ClairvoyanceProtocol.KEY_MAX_POIS) ?: return
                repo.setMaxPois(m)
            }
            ClairvoyanceProtocol.MSG_W2P_SET_HEADING_MODE -> {
                val mode = data.getUInt(ClairvoyanceProtocol.KEY_HEADING_MODE) ?: return
                repo.setHeadingMode(mode)
            }
            ClairvoyanceProtocol.MSG_W2P_SAVE_PARKING -> repo.saveParkingFromCurrentLocation()
            ClairvoyanceProtocol.MSG_W2P_SET_DEST -> {
                val idx = data.getUInt(ClairvoyanceProtocol.KEY_POI_INDEX) ?: return
                repo.setDestinationByIndex(idx)
            }
            ClairvoyanceProtocol.MSG_W2P_CLEAR_DEST -> repo.clearTempDestination()
            ClairvoyanceProtocol.MSG_W2P_SET_ACTIVE_QUEST -> {
                val idx = data.getUInt(ClairvoyanceProtocol.KEY_QUEST_INDEX) ?: return
                if (idx == 0xFF) {
                    repo.clearActiveQuest()
                } else {
                    repo.setActiveQuestFromWatch(idx)
                }
            }
            ClairvoyanceProtocol.MSG_W2P_COMPLETE_QUEST -> {
                val idx = data.getUInt(ClairvoyanceProtocol.KEY_QUEST_INDEX) ?: return
                repo.completeQuestFromWatch(idx)
            }
            ClairvoyanceProtocol.MSG_W2P_CONSULT_ORACLE -> repo.consultOracle(pushToWatch = true)
            ClairvoyanceProtocol.MSG_W2P_ACCEPT_ORACLE -> {
                val idx = data.getUInt(ClairvoyanceProtocol.KEY_QUEST_INDEX) ?: return
                repo.acceptOracleFromWatch(idx)
            }
            ClairvoyanceProtocol.MSG_W2P_DISMISS_ORACLE -> {
                val idx = data.getUInt(ClairvoyanceProtocol.KEY_QUEST_INDEX) ?: return
                repo.dismissOracleFromWatch(idx)
            }
            ClairvoyanceProtocol.MSG_W2P_ABANDON_QUEST -> {
                val idx = data.getUInt(ClairvoyanceProtocol.KEY_QUEST_INDEX) ?: return
                repo.abandonQuestFromWatch(idx)
            }
            ClairvoyanceProtocol.MSG_W2P_VOICE_QUEST -> {
                val txt = data.getText(ClairvoyanceProtocol.KEY_TEXT).orEmpty()
                Log.i(TAG, "RX voice quest len=${txt.length}")
                if (txt.isNotBlank()) repo.parseVoiceQuestForWatch(txt)
            }
            ClairvoyanceProtocol.MSG_W2P_CONFIRM_VOICE_QUEST -> repo.confirmVoiceQuest()
            ClairvoyanceProtocol.MSG_W2P_COMPASS_CALIB -> {
                val needsCalib = (data.getUInt(ClairvoyanceProtocol.KEY_STATUS) ?: 0) != 0
                repo.onWatchCompassCalibChanged(needsCalib)
            }
        }
    }

    private fun PebbleDictionary.getUInt(key: UInt): Int? = when (val item = this[key]) {
        is PebbleDictionaryItem.UInt8 -> item.value.toInt()
        is PebbleDictionaryItem.UInt16 -> item.value.toInt()
        is PebbleDictionaryItem.UInt32 -> item.value.toInt()
        is PebbleDictionaryItem.Int8 -> item.value.toInt() and 0xFF
        is PebbleDictionaryItem.Int16 -> item.value.toInt() and 0xFFFF
        is PebbleDictionaryItem.Int32 -> item.value
        else -> null
    }

    private fun PebbleDictionary.getText(key: UInt): String? = when (val item = this[key]) {
        is PebbleDictionaryItem.Text -> item.value
        is PebbleDictionaryItem.Bytes -> item.value.toString(Charsets.UTF_8).trimEnd('\u0000')
        else -> null
    }

    private suspend fun sendWithRetry(dict: PebbleDictionary, label: String): Boolean {
        repeat(3) { attempt ->
            val ok = send(dict)
            if (ok) {
                Log.i(TAG, "TX $label OK (attempt ${attempt + 1})")
                return true
            }
            if (attempt < 2) delay(200L)
        }
        Log.w(TAG, "TX $label FAILED after 3 attempts")
        return false
    }

    fun sendHeading(headingDeg: Int, needsCalib: Boolean = false) {
        val norm = ((headingDeg % 360) + 360) % 360
        val packed = if (needsCalib) (norm or ClairvoyanceProtocol.PHONE_HEADING_CALIB_FLAG) else norm
        scope.launch(Dispatchers.IO) {
            send(
                mapOf(
                    ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_HEADING),
                    ClairvoyanceProtocol.KEY_PHONE_HEADING to PebbleDictionaryItem.UInt16(packed.toUShort()),
                ),
            )
        }
    }

    suspend fun sendWatchSettings(
        settings: CvSettings,
        phoneHeadingDeg: Int? = null,
        phoneNeedsCalib: Boolean = false,
    ): Boolean {
        val payload = buildMap<UInt, PebbleDictionaryItem> {
            put(ClairvoyanceProtocol.KEY_MSG_TYPE, PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_STATE))
            put(ClairvoyanceProtocol.KEY_RANGE_M, PebbleDictionaryItem.UInt16(settings.rangeMeters.coerceIn(150, 16094).toUShort()))
            put(ClairvoyanceProtocol.KEY_HEADING_MODE, PebbleDictionaryItem.UInt8((if (settings.headingMode == 2) 2 else 0).toUByte()))
            put(ClairvoyanceProtocol.KEY_MAX_POIS, PebbleDictionaryItem.UInt8(settings.maxPois.coerceIn(8, 64).toUByte()))
            put(ClairvoyanceProtocol.KEY_KEEP_BACKLIGHT, PebbleDictionaryItem.UInt8(if (settings.keepBacklightOnWatch) 1u else 0u))
            if (settings.headingMode == 2 && phoneHeadingDeg != null) {
                val norm = ((phoneHeadingDeg % 360) + 360) % 360
                val packed = if (phoneNeedsCalib) (norm or ClairvoyanceProtocol.PHONE_HEADING_CALIB_FLAG) else norm
                put(ClairvoyanceProtocol.KEY_PHONE_HEADING, PebbleDictionaryItem.UInt16(packed.toUShort()))
            }
        }
        return send(payload)
    }

    suspend fun sendXpState(xp: ClairvoyanceProtocol.XpLevelProgress): Boolean {
        return send(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_XP_STATE),
                ClairvoyanceProtocol.KEY_XP_TOTAL to PebbleDictionaryItem.UInt16(xp.xpInLevel.coerceIn(0, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_GAIN to PebbleDictionaryItem.UInt16(xp.xpForNextLevel.coerceIn(1, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_LEVEL to PebbleDictionaryItem.UInt8(xp.level.coerceIn(1, 255).toUByte()),
            ),
        )
    }

    suspend fun sendXpAwarded(
        gain: Int,
        xp: ClairvoyanceProtocol.XpLevelProgress,
        importance: Int = 1,
    ) {
        send(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_XP_AWARDED),
                ClairvoyanceProtocol.KEY_XP_GAIN to PebbleDictionaryItem.UInt16(gain.coerceIn(0, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_TOTAL to PebbleDictionaryItem.UInt16(xp.xpInLevel.coerceIn(0, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_LEVEL to PebbleDictionaryItem.UInt8(xp.level.coerceIn(1, 255).toUByte()),
                ClairvoyanceProtocol.KEY_QUEST_IMPORTANCE to PebbleDictionaryItem.UInt8(importance.coerceIn(1, 5).toUByte()),
            ),
        )
    }

    suspend fun sendQuestBatches(quests: List<ClairvoyanceProtocol.QuestSummary>): Boolean {
        val batches = ClairvoyanceProtocol.packQuestBatches(quests)
        var anyOk = false
        batches.forEachIndexed { idx, bytes ->
            val ok = send(
                mapOf(
                    ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_QUEST_BATCH),
                    ClairvoyanceProtocol.KEY_BATCH_APPEND to PebbleDictionaryItem.UInt8(if (idx == 0) 0u else 1u),
                    ClairvoyanceProtocol.KEY_QUEST_BATCH to PebbleDictionaryItem.Bytes(bytes),
                ),
            )
            if (ok) anyOk = true
            if (idx + 1 < batches.size) delay(35L)
        }
        return anyOk
    }

    suspend fun sendPoiBatches(pois: List<ClairvoyanceProtocol.NearbyPoi>, settings: CvSettings): Boolean {
        val chunks = ClairvoyanceProtocol.packPoiBatches(pois, maxBytesPerChunk = 800)
        var anyOk = false
        chunks.forEachIndexed { idx, bytes ->
            val payload = mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_POI_BATCH),
                ClairvoyanceProtocol.KEY_RANGE_M to PebbleDictionaryItem.UInt16(settings.rangeMeters.coerceIn(150, 16094).toUShort()),
                ClairvoyanceProtocol.KEY_HEADING_MODE to PebbleDictionaryItem.UInt8((if (settings.headingMode == 2) 2 else 0).toUByte()),
                ClairvoyanceProtocol.KEY_MAX_POIS to PebbleDictionaryItem.UInt8(settings.maxPois.coerceIn(8, 64).toUByte()),
                ClairvoyanceProtocol.KEY_KEEP_BACKLIGHT to PebbleDictionaryItem.UInt8(if (settings.keepBacklightOnWatch) 1u else 0u),
                ClairvoyanceProtocol.KEY_BATCH_APPEND to PebbleDictionaryItem.UInt8(if (idx == 0) 0u else 1u),
                ClairvoyanceProtocol.KEY_POI_BATCH to PebbleDictionaryItem.Bytes(bytes),
            )
            var ok = send(payload)
            if (!ok) {
                delay(90L)
                ok = send(payload)
            }
            if (ok) anyOk = true
            if (idx + 1 < chunks.size) delay(75L)
        }
        return anyOk
    }

    suspend fun sendOracleItem(idx: Int, sug: CvOracleSuggestion): Boolean {
        val locLabel = if (sug.location == null || sug.location.isHome) "Home" else sug.location.label.ifBlank { "Home" }
        return sendWithRetry(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_ORACLE_ITEM),
                ClairvoyanceProtocol.KEY_QUEST_INDEX to PebbleDictionaryItem.UInt8(idx.coerceIn(0, 254).toUByte()),
                ClairvoyanceProtocol.KEY_TEXT to PebbleDictionaryItem.Text(sug.title.take(40)),
                ClairvoyanceProtocol.KEY_QUEST_DUE to PebbleDictionaryItem.Text(sug.dueLabel.take(18)),
                ClairvoyanceProtocol.KEY_QUEST_LOC to PebbleDictionaryItem.Text(locLabel.take(24)),
                ClairvoyanceProtocol.KEY_QUEST_IMPORTANCE to PebbleDictionaryItem.UInt8(sug.importance.coerceIn(1, 5).toUByte()),
            ),
            "ORACLE_ITEM[$idx]",
        )
    }

    suspend fun sendOracleEmpty(message: String): Boolean {
        return sendWithRetry(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_ORACLE_ITEM),
                ClairvoyanceProtocol.KEY_QUEST_INDEX to PebbleDictionaryItem.UInt8(0xFFu),
                ClairvoyanceProtocol.KEY_TEXT to PebbleDictionaryItem.Text(message.take(40)),
            ),
            "ORACLE_EMPTY",
        )
    }

    suspend fun sendVoicePreview(sug: CvOracleSuggestion): Boolean {
        val locLabel = if (sug.location == null || sug.location.isHome) "Home" else sug.location.label.ifBlank { "Home" }
        return sendWithRetry(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_VOICE_PREVIEW),
                ClairvoyanceProtocol.KEY_TEXT to PebbleDictionaryItem.Text(sug.title.take(40)),
                ClairvoyanceProtocol.KEY_QUEST_DUE to PebbleDictionaryItem.Text(sug.dueLabel.take(18)),
                ClairvoyanceProtocol.KEY_QUEST_LOC to PebbleDictionaryItem.Text(locLabel.take(24)),
                ClairvoyanceProtocol.KEY_QUEST_IMPORTANCE to PebbleDictionaryItem.UInt8(sug.importance.coerceIn(1, 5).toUByte()),
            ),
            "VOICE_PREVIEW",
        )
    }

    private suspend fun send(dict: PebbleDictionary): Boolean {
        return sendMutex.withLock {
            val s = sender ?: runCatching { DefaultPebbleSender(appContext) }.getOrNull()?.also { sender = it }
                ?: run {
                    Log.w(TAG, "Unable to create DefaultPebbleSender (is Pebble app installed?)")
                    return@withLock false
                }
            val target = activeWatch
            val primaryOk = runCatching {
                val res = s.sendDataToPebble(ClairvoyanceProtocol.WATCHAPP_UUID, dict, target?.let { listOf(it) })
                Log.d(TAG, "sendDataToPebble(target=$target) -> $res")
                res != null && res.values.any { it is TransmissionResult.Success }
            }.getOrElse { err ->
                Log.w(TAG, "Send failed (target=$target)", err)
                runCatching { sender?.close() }
                sender = null
                false
            }
            if (primaryOk) return@withLock true
            if (target != null) {
                // Retry once without a specific watch ID in case the cached WatchIdentifier went stale
                val retrySender = sender ?: runCatching { DefaultPebbleSender(appContext) }.getOrNull()?.also { sender = it }
                    ?: return@withLock false
                return@withLock runCatching {
                    val res = retrySender.sendDataToPebble(ClairvoyanceProtocol.WATCHAPP_UUID, dict, null)
                    Log.d(TAG, "sendDataToPebble(broadcast) -> $res")
                    val ok = res != null && res.values.any { it is TransmissionResult.Success }
                    if (ok) activeWatch = null
                    ok
                }.getOrElse { err ->
                    Log.w(TAG, "Broadcast retry failed", err)
                    runCatching { sender?.close() }
                    sender = null
                    false
                }
            }
            false
        }
    }

    companion object {
        private const val TAG = "ClairvoyanceBridge"
    }
}
