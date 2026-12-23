package com.keepebble.companion.pebble

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keepebble.companion.KeepebbleApplication
import com.keepebble.companion.data.CredentialStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val app = context.applicationContext as? KeepebbleApplication
        val store = app?.credentialStore ?: CredentialStore(context.applicationContext)
        val prefs = store.getWatchPreferences()
        val hasCreds = app?.keepRepository?.isSignedIn() ?: (store.getCredentials() != null)
        if (hasCreds) {
            KeepPeriodicSyncWorker.schedule(context.applicationContext)
            if (prefs.keepAliveServiceEnabled) {
                KeepSyncForegroundService.startAlwaysOn(context.applicationContext)
            }
        }
    }
}
