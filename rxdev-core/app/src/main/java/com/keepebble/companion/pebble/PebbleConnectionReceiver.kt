package com.keepebble.companion.pebble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import com.keepebble.companion.KeepebbleApplication

/**
 * Static receiver keeping RxDev Core's Pebble Watchdog reactive even if Android/HyperOS
 * previously stopped the process.
 */
class PebbleConnectionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
            action != BluetoothDevice.ACTION_ACL_DISCONNECTED &&
            action != BluetoothAdapter.ACTION_STATE_CHANGED
        ) {
            return
        }

        val appCtx = context.applicationContext
        val app = appCtx as? KeepebbleApplication
        val cfg = PebbleWatchdogPreferences(appCtx).loadConfig()
        if (!cfg.enabled) return

        // Safe FGS restart attempt if watchdog is active
        KeepSyncForegroundService.startAlwaysOn(appCtx)

        val device = if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
            null
        } else {
            IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        }
        val btState = if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
            intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
        } else {
            null
        }

        app?.pebbleWatchdogManager?.onBluetoothEvent(
            action = action,
            deviceName = runCatching { device?.name }.getOrNull(),
            deviceAddress = runCatching { device?.address }.getOrNull(),
            btState = btState,
        )
    }
}
