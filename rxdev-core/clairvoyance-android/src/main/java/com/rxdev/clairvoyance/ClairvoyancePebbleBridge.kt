package com.rxdev.clairvoyance

import android.content.Context
import android.util.Log
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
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
        val msgType = (data[ClairvoyanceProtocol.KEY_MSG_TYPE] as? PebbleDictionaryItem.UInt8)?.value
            ?: (data[ClairvoyanceProtocol.KEY_MSG_TYPE] as? PebbleDictionaryItem.Int32)?.value?.toUByte()
            ?: return

        when (msgType) {
            ClairvoyanceProtocol.MSG_W2P_START,
            ClairvoyanceProtocol.MSG_W2P_REFRESH -> repo.setWatchActive(true)
            ClairvoyanceProtocol.MSG_W2P_STOP -> repo.setWatchActive(false)
            ClairvoyanceProtocol.MSG_W2P_SET_RANGE -> {
                val r = (data[ClairvoyanceProtocol.KEY_RANGE_M] as? PebbleDictionaryItem.UInt16)?.value?.toInt()
                    ?: (data[ClairvoyanceProtocol.KEY_RANGE_M] as? PebbleDictionaryItem.Int32)?.value
                    ?: return
                repo.adjustRange(r)
            }
            ClairvoyanceProtocol.MSG_W2P_SET_MAX_POIS -> {
                val m = (data[ClairvoyanceProtocol.KEY_MAX_POIS] as? PebbleDictionaryItem.UInt8)?.value?.toInt()
                    ?: (data[ClairvoyanceProtocol.KEY_MAX_POIS] as? PebbleDictionaryItem.Int32)?.value
                    ?: return
                repo.setMaxPois(m)
            }
            ClairvoyanceProtocol.MSG_W2P_SET_HEADING_MODE -> {
                val mode = (data[ClairvoyanceProtocol.KEY_HEADING_MODE] as? PebbleDictionaryItem.UInt8)?.value?.toInt()
                    ?: (data[ClairvoyanceProtocol.KEY_HEADING_MODE] as? PebbleDictionaryItem.Int32)?.value
                    ?: return
                repo.setHeadingMode(mode)
            }
            ClairvoyanceProtocol.MSG_W2P_SAVE_PARKING -> repo.saveParkingFromCurrentLocation()
            ClairvoyanceProtocol.MSG_W2P_SET_DEST -> {
                val idx = (data[ClairvoyanceProtocol.KEY_POI_INDEX] as? PebbleDictionaryItem.UInt8)?.value?.toInt()
                    ?: (data[ClairvoyanceProtocol.KEY_POI_INDEX] as? PebbleDictionaryItem.Int32)?.value
                    ?: return
                repo.setDestinationByIndex(idx)
            }
            ClairvoyanceProtocol.MSG_W2P_CLEAR_DEST -> repo.clearTempDestination()
            ClairvoyanceProtocol.MSG_W2P_SET_ACTIVE_QUEST -> {
                val idx = readIdx(data) ?: return
                repo.uiState.value.quests.getOrNull(idx)?.let { repo.setActiveQuest(it.id) }
            }
            ClairvoyanceProtocol.MSG_W2P_COMPLETE_QUEST -> {
                val idx = readIdx(data) ?: return
                repo.uiState.value.quests.getOrNull(idx)?.let { repo.completeQuest(it) }
            }
            ClairvoyanceProtocol.MSG_W2P_CONSULT_ORACLE -> repo.consultOracle(pushToWatch = true)
            ClairvoyanceProtocol.MSG_W2P_ACCEPT_ORACLE -> {
                val idx = readIdx(data) ?: return
                repo.uiState.value.oracleSuggestions.getOrNull(idx)?.let { repo.acceptOracleSuggestion(it) }
            }
            ClairvoyanceProtocol.MSG_W2P_VOICE_QUEST -> {
                val txt = (data[ClairvoyanceProtocol.KEY_TEXT] as? PebbleDictionaryItem.Text)?.value.orEmpty()
                if (txt.isNotBlank()) repo.parseVoiceQuestForWatch(txt)
            }
            ClairvoyanceProtocol.MSG_W2P_CONFIRM_VOICE_QUEST -> repo.confirmVoiceQuest()
        }
    }

    private fun readIdx(data: PebbleDictionary): Int? =
        (data[ClairvoyanceProtocol.KEY_QUEST_INDEX] as? PebbleDictionaryItem.UInt8)?.value?.toInt()
            ?: (data[ClairvoyanceProtocol.KEY_QUEST_INDEX] as? PebbleDictionaryItem.Int32)?.value

    fun sendHeading(headingDeg: Int) {
        scope.launch(Dispatchers.IO) {
            send(
                mapOf(
                    ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_HEADING),
                    ClairvoyanceProtocol.KEY_PHONE_HEADING to PebbleDictionaryItem.UInt16(((headingDeg % 360 + 360) % 360).toUShort()),
                ),
            )
        }
    }

    suspend fun sendWatchSettings(settings: CvSettings) {
        send(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_STATE),
                ClairvoyanceProtocol.KEY_RANGE_M to PebbleDictionaryItem.UInt16(settings.rangeMeters.coerceIn(150, 16094).toUShort()),
                ClairvoyanceProtocol.KEY_HEADING_MODE to PebbleDictionaryItem.UInt8((if (settings.headingMode == 2) 2 else 0).toUByte()),
                ClairvoyanceProtocol.KEY_MAX_POIS to PebbleDictionaryItem.UInt8(settings.maxPois.coerceIn(8, 64).toUByte()),
                ClairvoyanceProtocol.KEY_KEEP_BACKLIGHT to PebbleDictionaryItem.UInt8(if (settings.keepBacklightOnWatch) 1u else 0u),
            ),
        )
    }

    suspend fun sendXpState(xp: ClairvoyanceProtocol.XpLevelProgress) {
        send(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_XP_STATE),
                ClairvoyanceProtocol.KEY_XP_TOTAL to PebbleDictionaryItem.UInt16(xp.xpInLevel.coerceIn(0, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_GAIN to PebbleDictionaryItem.UInt16(xp.xpForNextLevel.coerceIn(1, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_LEVEL to PebbleDictionaryItem.UInt8(xp.level.coerceIn(1, 255).toUByte()),
            ),
        )
    }

    suspend fun sendXpAwarded(gain: Int, xp: ClairvoyanceProtocol.XpLevelProgress) {
        send(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_XP_AWARDED),
                ClairvoyanceProtocol.KEY_XP_GAIN to PebbleDictionaryItem.UInt16(gain.coerceIn(0, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_TOTAL to PebbleDictionaryItem.UInt16(xp.xpInLevel.coerceIn(0, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_XP_LEVEL to PebbleDictionaryItem.UInt8(xp.level.coerceIn(1, 255).toUByte()),
            ),
        )
    }

    suspend fun sendQuestBatches(quests: List<ClairvoyanceProtocol.QuestSummary>) {
        val batches = ClairvoyanceProtocol.packQuestBatches(quests)
        batches.forEachIndexed { idx, bytes ->
            send(
                mapOf(
                    ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_QUEST_BATCH),
                    ClairvoyanceProtocol.KEY_BATCH_APPEND to PebbleDictionaryItem.UInt8(if (idx == 0) 0u else 1u),
                    ClairvoyanceProtocol.KEY_QUEST_BATCH to PebbleDictionaryItem.Bytes(bytes),
                ),
            )
            if (idx + 1 < batches.size) delay(35L)
        }
    }

    suspend fun sendPoiBatches(pois: List<ClairvoyanceProtocol.NearbyPoi>, settings: CvSettings) {
        val chunks = ClairvoyanceProtocol.packPoiBatches(pois, maxBytesPerChunk = 800)
        chunks.forEachIndexed { idx, bytes ->
            send(
                mapOf(
                    ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_POI_BATCH),
                    ClairvoyanceProtocol.KEY_RANGE_M to PebbleDictionaryItem.UInt16(settings.rangeMeters.coerceIn(150, 16094).toUShort()),
                    ClairvoyanceProtocol.KEY_HEADING_MODE to PebbleDictionaryItem.UInt8((if (settings.headingMode == 2) 2 else 0).toUByte()),
                    ClairvoyanceProtocol.KEY_MAX_POIS to PebbleDictionaryItem.UInt8(settings.maxPois.coerceIn(8, 64).toUByte()),
                    ClairvoyanceProtocol.KEY_KEEP_BACKLIGHT to PebbleDictionaryItem.UInt8(if (settings.keepBacklightOnWatch) 1u else 0u),
                    ClairvoyanceProtocol.KEY_BATCH_APPEND to PebbleDictionaryItem.UInt8(if (idx == 0) 0u else 1u),
                    ClairvoyanceProtocol.KEY_POI_BATCH to PebbleDictionaryItem.Bytes(bytes),
                ),
            )
            if (idx + 1 < chunks.size) delay(45L)
        }
    }

    suspend fun sendOracleItem(idx: Int, sug: CvOracleSuggestion) {
        send(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_ORACLE_ITEM),
                ClairvoyanceProtocol.KEY_QUEST_INDEX to PebbleDictionaryItem.UInt8(idx.coerceIn(0, 255).toUByte()),
                ClairvoyanceProtocol.KEY_TEXT to PebbleDictionaryItem.Text(sug.title.take(40)),
                ClairvoyanceProtocol.KEY_QUEST_DUE to PebbleDictionaryItem.Text(sug.dueLabel.take(18)),
                ClairvoyanceProtocol.KEY_QUEST_LOC to PebbleDictionaryItem.Text((sug.location?.label ?: "Home").take(24)),
                ClairvoyanceProtocol.KEY_QUEST_IMPORTANCE to PebbleDictionaryItem.UInt8(sug.importance.coerceIn(1, 5).toUByte()),
            ),
        )
    }

    suspend fun sendVoicePreview(sug: CvOracleSuggestion) {
        send(
            mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_VOICE_PREVIEW),
                ClairvoyanceProtocol.KEY_TEXT to PebbleDictionaryItem.Text(sug.title.take(40)),
                ClairvoyanceProtocol.KEY_QUEST_DUE to PebbleDictionaryItem.Text(sug.dueLabel.take(18)),
                ClairvoyanceProtocol.KEY_QUEST_LOC to PebbleDictionaryItem.Text((sug.location?.label ?: "Home").take(24)),
                ClairvoyanceProtocol.KEY_QUEST_IMPORTANCE to PebbleDictionaryItem.UInt8(sug.importance.coerceIn(1, 5).toUByte()),
            ),
        )
    }

    private suspend fun send(dict: PebbleDictionary) {
        sendMutex.withLock {
            val s = sender ?: runCatching { DefaultPebbleSender(appContext) }.getOrNull()?.also { sender = it } ?: return
            runCatching {
                s.sendDataToPebble(ClairvoyanceProtocol.WATCHAPP_UUID, dict, activeWatch?.let { listOf(it) })
            }.onFailure {
                Log.w("ClairvoyanceBridge", "Send failed", it)
                runCatching { sender?.close() }
                sender = null
            }
        }
    }
}
