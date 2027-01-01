package com.keepebble.companion.pebble

import android.content.Context
import android.util.Log
import com.keepebble.core.keep.KeepChecklist
import com.keepebble.core.protocol.PebbleProtocol
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Streams Keep list metadata and checklist items to the Pebble Time 2 using PebbleKitAndroid2,
 * or through EmulatorBridgeClient when the dev emulator bridge is enabled.
 */
class WatchSyncDispatcher(
    context: Context,
    private val emulatorBridgeClient: EmulatorBridgeClient? = null,
    private val syncIntervalProvider: () -> Int = { PebbleProtocol.DEFAULT_SYNC_INTERVAL_SEC },
    private val kittyChanceBpsProvider: () -> Int = { PebbleProtocol.DEFAULT_KITTY_CHANCE_BPS },
    private val scrollSpeedPctProvider: () -> Int = { PebbleProtocol.DEFAULT_SCROLL_SPEED_PCT },
) {
    private val appContext = context.applicationContext
    private val sendMutex = Mutex()
    private val seqCounter = AtomicInteger(1)

    suspend fun sendStatus(
        status: UByte,
        message: String? = null,
        targetWatch: WatchIdentifier? = null,
    ) = sendMutex.withLock {
        withSender { sender ->
            sendWithRetry(sender, buildStatusPayload(status, message), targetWatch)
        }
    }

    suspend fun sendListsAndActiveItems(
        visibleLists: List<KeepChecklist>,
        activeList: KeepChecklist?,
        showChecked: Boolean,
        targetWatch: WatchIdentifier? = null,
    ) = sendListsAndPreloadedItems(
        visibleLists = visibleLists,
        activeList = activeList,
        listsToStream = visibleLists,
        includeListMeta = true,
        showChecked = showChecked,
        targetWatch = targetWatch,
    )

    suspend fun sendListsAndPreloadedItems(
        visibleLists: List<KeepChecklist>,
        activeList: KeepChecklist?,
        listsToStream: List<KeepChecklist>,
        includeListMeta: Boolean = true,
        showChecked: Boolean,
        targetWatch: WatchIdentifier? = null,
    ) = sendMutex.withLock {
        withSender { sender ->
            val seq = nextSeq()
            val cappedLists = visibleLists.take(PebbleProtocol.MAX_LISTS)

            // 1. Prioritize active / most recently opened list first (isPreload = false)
            if (activeList != null && listsToStream.any { it.id == activeList.id }) {
                if (!streamListItemsLocked(
                        sender = sender,
                        list = activeList,
                        showChecked = showChecked,
                        targetWatch = targetWatch,
                        isPreload = false,
                        maxItems = PebbleProtocol.MAX_ITEMS,
                        sendStatusOk = false,
                    )
                ) {
                    return@withSender
                }
            }

            // 2. Stream list directory metadata in compact binary batches
            if (includeListMeta) {
                if (cappedLists.isEmpty()) {
                    val emptyMeta: PebbleDictionary = mapOf(
                        PebbleProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(PebbleProtocol.MSG_P2W_LIST_META_BATCH),
                        PebbleProtocol.KEY_SEQ to PebbleDictionaryItem.UInt16(seq),
                        PebbleProtocol.KEY_LIST_COUNT to PebbleDictionaryItem.UInt8(0u),
                        PebbleProtocol.KEY_BATCH_DATA to PebbleDictionaryItem.Bytes(ByteArray(0)),
                    )
                    if (!sendWithRetry(sender, emptyMeta, targetWatch)) return@withSender
                } else {
                    val metaBatches = PebbleProtocol.encodeListMetaBatches(cappedLists)
                    for (batch in metaBatches) {
                        val metaDict: PebbleDictionary = mapOf(
                            PebbleProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(PebbleProtocol.MSG_P2W_LIST_META_BATCH),
                            PebbleProtocol.KEY_SEQ to PebbleDictionaryItem.UInt16(seq),
                            PebbleProtocol.KEY_LIST_COUNT to PebbleDictionaryItem.UInt8(cappedLists.size.toUByte()),
                            PebbleProtocol.KEY_BATCH_DATA to PebbleDictionaryItem.Bytes(batch),
                        )
                        if (!sendWithRetry(sender, metaDict, targetWatch)) return@withSender
                    }
                }
            }

            // 3. Preload secondary lists in MRU order into the watch's in-RAM multi-list cache
            //    BEFORE sending STATUS_OK so the launch animation stays active until every list syncs.
            var remainingBudget = MAX_TOTAL_PRELOAD_ITEMS
            for (list in listsToStream) {
                if (list.id == activeList?.id) continue
                val orderedCount = list.orderedForWatch(includeChecked = showChecked).size
                if (orderedCount == 0) {
                    if (!streamListItemsLocked(
                            sender = sender,
                            list = list,
                            showChecked = showChecked,
                            targetWatch = targetWatch,
                            isPreload = true,
                            maxItems = 0,
                            sendStatusOk = false,
                        )
                    ) {
                        Log.w(TAG, "Secondary empty preload failed for ${list.id}; finishing init")
                        break
                    }
                } else if (remainingBudget > 0) {
                    val cap = minOf(MAX_PRELOAD_ITEMS_PER_LIST, remainingBudget)
                    if (!streamListItemsLocked(
                            sender = sender,
                            list = list,
                            showChecked = showChecked,
                            targetWatch = targetWatch,
                            isPreload = true,
                            maxItems = cap,
                            sendStatusOk = false,
                        )
                    ) {
                        Log.w(TAG, "Secondary preload failed for ${list.id}; finishing init")
                        break
                    }
                    remainingBudget -= minOf(orderedCount, cap)
                }
            }

            // 4. Finalize sync status only after active list, list directory, and secondary preloads complete.
            sendStatusLocked(
                sender,
                PebbleProtocol.STATUS_OK,
                if (activeList == null && cappedLists.isEmpty()) "No lists found" else null,
                targetWatch,
            )
        }
    }

    suspend fun sendActiveListOnly(
        activeList: KeepChecklist,
        showChecked: Boolean,
        targetWatch: WatchIdentifier? = null,
    ) = sendMutex.withLock {
        withSender { sender ->
            streamListItemsLocked(
                sender = sender,
                list = activeList,
                showChecked = showChecked,
                targetWatch = targetWatch,
                isPreload = false,
                maxItems = PebbleProtocol.MAX_ITEMS,
                sendStatusOk = true,
            )
        }
    }

    suspend fun launchWatchapp(targetWatch: WatchIdentifier? = null): Boolean {
        if (emulatorBridgeClient?.isEnabled == true) {
            return emulatorBridgeClient.connectedWatchName.value != null
        }
        val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return false
        return try {
            val watches = targetWatch?.let { listOf(it) }
            val result = sender.startAppOnTheWatch(PebbleProtocol.WATCHAPP_UUID, watches)
            result != null && result.values.any { it is TransmissionResult.Success }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start watchapp", e)
            false
        } finally {
            runCatching { sender.close() }
        }
    }

    private suspend inline fun withSender(block: (DefaultPebbleSender?) -> Unit) {
        if (emulatorBridgeClient?.isEnabled == true) {
            block(null)
        } else {
            val sender = runCatching { DefaultPebbleSender(appContext) }.getOrElse { err ->
                Log.w(TAG, "Unable to create DefaultPebbleSender", err)
                return
            }
            try {
                block(sender)
            } finally {
                runCatching { sender.close() }
            }
        }
    }

    private suspend fun streamListItemsLocked(
        sender: DefaultPebbleSender?,
        list: KeepChecklist,
        showChecked: Boolean,
        targetWatch: WatchIdentifier?,
        isPreload: Boolean,
        maxItems: Int,
        sendStatusOk: Boolean,
    ): Boolean {
        val seq = nextSeq()
        val items = list.orderedForWatch(includeChecked = showChecked)
            .take(maxItems.coerceAtLeast(0))

        if (items.isEmpty()) {
            val beginDict: PebbleDictionary = mapOf(
                PebbleProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(PebbleProtocol.MSG_P2W_LIST_BEGIN),
                PebbleProtocol.KEY_SEQ to PebbleDictionaryItem.UInt16(seq),
                PebbleProtocol.KEY_LIST_HASH to PebbleDictionaryItem.UInt32(list.idHash),
                PebbleProtocol.KEY_COLOR_ID to PebbleDictionaryItem.UInt8(list.color.protocolId.toUByte()),
                PebbleProtocol.KEY_ITEM_COUNT to PebbleDictionaryItem.UInt8(0u),
                PebbleProtocol.KEY_STATUS to PebbleDictionaryItem.UInt8(if (isPreload) 1u else 0u),
                PebbleProtocol.KEY_TEXT to PebbleDictionaryItem.Text(
                    PebbleProtocol.truncateUtf8(list.displayTitle, PebbleProtocol.MAX_TITLE_BYTES),
                ),
            )
            if (!sendWithRetry(sender, beginDict, targetWatch)) return false
        } else {
            val itemBatches = PebbleProtocol.encodeItemBatches(items)
            val truncatedTitle = PebbleProtocol.truncateUtf8(list.displayTitle, PebbleProtocol.MAX_TITLE_BYTES)
            itemBatches.forEachIndexed { batchIdx, batch ->
                val batchDict: PebbleDictionary = buildMap {
                    put(PebbleProtocol.KEY_MSG_TYPE, PebbleDictionaryItem.UInt8(PebbleProtocol.MSG_P2W_ITEM_BATCH))
                    put(PebbleProtocol.KEY_SEQ, PebbleDictionaryItem.UInt16(seq))
                    put(PebbleProtocol.KEY_LIST_HASH, PebbleDictionaryItem.UInt32(list.idHash))
                    put(PebbleProtocol.KEY_ITEM_COUNT, PebbleDictionaryItem.UInt8(items.size.toUByte()))
                    put(PebbleProtocol.KEY_BATCH_DATA, PebbleDictionaryItem.Bytes(batch))
                    if (batchIdx == 0) {
                        put(PebbleProtocol.KEY_COLOR_ID, PebbleDictionaryItem.UInt8(list.color.protocolId.toUByte()))
                        put(PebbleProtocol.KEY_STATUS, PebbleDictionaryItem.UInt8(if (isPreload) 1u else 0u))
                        put(PebbleProtocol.KEY_TEXT, PebbleDictionaryItem.Text(truncatedTitle))
                    }
                }
                if (!sendWithRetry(sender, batchDict, targetWatch)) return false
            }
        }

        if (sendStatusOk) {
            sendStatusLocked(sender, PebbleProtocol.STATUS_OK, null, targetWatch)
        }
        return true
    }

    private fun buildStatusPayload(status: UByte, message: String?): PebbleDictionary =
        buildMap {
            put(PebbleProtocol.KEY_MSG_TYPE, PebbleDictionaryItem.UInt8(PebbleProtocol.MSG_P2W_SYNC_STATUS))
            put(PebbleProtocol.KEY_STATUS, PebbleDictionaryItem.UInt8(status))
            put(
                PebbleProtocol.KEY_SYNC_INTERVAL,
                PebbleDictionaryItem.UInt16(syncIntervalProvider().coerceIn(0, 3600).toUShort()),
            )
            put(
                PebbleProtocol.KEY_KITTY_ODDS,
                PebbleDictionaryItem.UInt16(kittyChanceBpsProvider().coerceIn(0, 10000).toUShort()),
            )
            put(
                PebbleProtocol.KEY_SCROLL_SPEED,
                PebbleDictionaryItem.UInt16(
                    scrollSpeedPctProvider()
                        .coerceIn(PebbleProtocol.MIN_SCROLL_SPEED_PCT, PebbleProtocol.MAX_SCROLL_SPEED_PCT)
                        .toUShort(),
                ),
            )
            if (!message.isNullOrBlank()) {
                put(
                    PebbleProtocol.KEY_TEXT,
                    PebbleDictionaryItem.Text(PebbleProtocol.truncateUtf8(message, 46)),
                )
            }
        }

    private suspend fun sendStatusLocked(
        sender: DefaultPebbleSender?,
        status: UByte,
        message: String?,
        targetWatch: WatchIdentifier?,
    ) {
        sendWithRetry(sender, buildStatusPayload(status, message), targetWatch)
    }

    private suspend fun sendWithRetry(
        sender: DefaultPebbleSender?,
        data: PebbleDictionary,
        targetWatch: WatchIdentifier?,
    ): Boolean {
        if (emulatorBridgeClient?.isEnabled == true) {
            return emulatorBridgeClient.sendDictionary(PebbleProtocol.WATCHAPP_UUID, data)
        }
        val realSender = sender ?: return false
        val watches = targetWatch?.let { listOf(it) }
        repeat(3) { attempt ->
            try {
                val results = realSender.sendDataToPebble(PebbleProtocol.WATCHAPP_UUID, data, watches)
                if (results != null && results.values.any { it is TransmissionResult.Success }) {
                    return true
                }
                Log.w(TAG, "AppMessage attempt ${attempt + 1} result=$results")
            } catch (e: Exception) {
                Log.w(TAG, "AppMessage attempt ${attempt + 1} failed", e)
            }
            delay(100L * (attempt + 1))
        }
        return false
    }

    private fun nextSeq(): UShort {
        val next = seqCounter.incrementAndGet() and 0xFFFF
        return if (next == 0) 1u else next.toUShort()
    }

    companion object {
        private const val TAG = "WatchSyncDispatcher"
        const val MAX_PRELOAD_ITEMS_PER_LIST = 32
        private const val MAX_TOTAL_PRELOAD_ITEMS = 180
    }
}
