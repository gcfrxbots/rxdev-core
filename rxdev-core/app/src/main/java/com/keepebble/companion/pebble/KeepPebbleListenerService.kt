package com.keepebble.companion.pebble

import android.os.PowerManager
import android.util.Log
import com.keepebble.companion.KeepebbleApplication
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import java.util.UUID

/**
 * Multi-app PebbleKitAndroid2 listener service for RxDev Pebble Core.
 * Routes watchapp lifecycle and AppMessage traffic concurrently through PebbleCoreRouter
 * for any registered RxDev Pebble app module.
 */
class KeepPebbleListenerService : BasePebbleListenerService() {
    private val app: KeepebbleApplication
        get() = application as KeepebbleApplication

    override fun onAppOpened(watchappUUID: UUID, watch: WatchIdentifier) {
        if (!app.pebbleCoreRouter.isRegisteredWatchapp(watchappUUID)) return
        Log.d(TAG, "Watchapp opened: $watchappUUID on $watch")
        app.pebbleCoreRouter.onAppOpened(
            watchappUuid = watchappUUID,
            watch = watch,
            acquireWakeLock = { acquireBoundedWakeLock("RxCore:AppOpen", APP_OPEN_WAKELOCK_MS) },
        )
    }

    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        if (!app.pebbleCoreRouter.isRegisteredWatchapp(watchappUUID)) return
        Log.d(TAG, "Watchapp closed: $watchappUUID on $watch")
        app.pebbleCoreRouter.onAppClosed(watchappUUID, watch)
    }

    override suspend fun onMessageReceived(
        watchappUUID: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier,
    ): ReceiveResult {
        if (!app.pebbleCoreRouter.isRegisteredWatchapp(watchappUUID)) {
            return ReceiveResult.Ack
        }

        app.pebbleCoreRouter.onMessageReceived(
            watchappUuid = watchappUUID,
            data = data,
            watch = watch,
            acquireWakeLock = { acquireBoundedWakeLock("RxCore:WatchMsg", WAKELOCK_TIMEOUT_MS) },
        )
        return ReceiveResult.Ack
    }

    private fun acquireBoundedWakeLock(tag: String, timeoutMs: Long): () -> Unit {
        val pm = getSystemService(PowerManager::class.java)
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)?.apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        }.getOrNull() ?: return {}

        return {
            runCatching {
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    companion object {
        private const val TAG = "RxCoreListener"
        private const val APP_OPEN_WAKELOCK_MS = 15_000L
        private const val WAKELOCK_TIMEOUT_MS = 25_000L
    }
}
