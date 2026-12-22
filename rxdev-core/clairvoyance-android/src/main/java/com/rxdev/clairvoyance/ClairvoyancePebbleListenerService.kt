package com.rxdev.clairvoyance

import android.util.Log
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.common.model.PebbleDictionary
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
        Log.d(TAG, "Clairvoyance opened on watch $watch")
        app.pebbleBridge.onWatchOpened(watch)
    }

    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID != ClairvoyanceProtocol.WATCHAPP_UUID) return
        Log.d(TAG, "Clairvoyance closed on watch $watch")
        app.pebbleBridge.onWatchClosed(watch)
    }

    override suspend fun onMessageReceived(
        watchappUUID: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier,
    ): ReceiveResult {
        if (watchappUUID != ClairvoyanceProtocol.WATCHAPP_UUID) return ReceiveResult.Ack
        app.pebbleBridge.onWatchMessage(data, watch)
        return ReceiveResult.Ack
    }

    companion object {
        private const val TAG = "ClairvoyanceListener"
    }
}
