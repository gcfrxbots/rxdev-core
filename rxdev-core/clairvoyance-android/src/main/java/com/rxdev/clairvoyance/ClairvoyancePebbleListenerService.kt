package com.rxdev.clairvoyance

import android.os.PowerManager
import android.util.Log
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import java.util.UUID

/**
 * Direct PebbleKit2 listener service owned by the standalone Clairvoyance app.
 * Handles watchapp lifecycle and AppMessage traffic for Clairvoyance on Pebble.
 */
class ClairvoyancePebbleListenerService : BasePebbleListenerService() {
    private val app: ClairvoyanceApp
        get() = application as ClairvoyanceApp

    override fun onAppOpened(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID != ClairvoyanceProtocol.WATCHAPP_UUID) return
        Log.i(TAG, "Clairvoyance opened on watch $watch")
        acquireBoundedWakeLock("Clairvoyance:AppOpen", WAKELOCK_MS)
        ClairvoyanceWatchSessionService.startWatchActivity(this)
        app.pebbleBridge.onWatchOpened(watch)
    }

    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID != ClairvoyanceProtocol.WATCHAPP_UUID) return
        Log.i(TAG, "Clairvoyance closed on watch $watch")
        ClairvoyanceWatchSessionService.scheduleStop(this)
        app.pebbleBridge.onWatchClosed(watch)
    }

    override suspend fun onMessageReceived(
        watchappUUID: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier,
    ): ReceiveResult {
        if (watchappUUID != ClairvoyanceProtocol.WATCHAPP_UUID) return ReceiveResult.Ack
        val msgType = when (val item = data[ClairvoyanceProtocol.KEY_MSG_TYPE]) {
            is PebbleDictionaryItem.UInt8 -> item.value.toUInt()
            is PebbleDictionaryItem.UInt16 -> item.value.toUInt()
            is PebbleDictionaryItem.UInt32 -> item.value
            is PebbleDictionaryItem.Int8 -> item.value.toUInt()
            is PebbleDictionaryItem.Int16 -> item.value.toUInt()
            is PebbleDictionaryItem.Int32 -> item.value.toUInt()
            else -> null
        }
        if (msgType == ClairvoyanceProtocol.MSG_W2P_STOP.toUInt()) {
            ClairvoyanceWatchSessionService.scheduleStop(this)
        } else {
            acquireBoundedWakeLock("Clairvoyance:WatchMsg", WAKELOCK_MS)
            ClairvoyanceWatchSessionService.startWatchActivity(this)
        }
        app.pebbleBridge.onWatchMessage(data, watch)
        return ReceiveResult.Ack
    }

    private fun acquireBoundedWakeLock(tag: String, timeoutMs: Long) {
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        }
    }

    companion object {
        private const val TAG = "ClairvoyanceListener"
        private const val WAKELOCK_MS = 35_000L
    }
}
