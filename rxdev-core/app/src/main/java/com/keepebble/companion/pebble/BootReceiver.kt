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

        val appCtx = context.applicationContext
        val app = appCtx as? KeepebbleApplication
        val store = app?.credentialStore ?: CredentialStore(appCtx)
        val prefs = store.getWatchPreferences()
        val hasCreds = app?.keepRepository?.isSignedIn() ?: (store.getCredentials() != null)
        val watchdogEnabled = PebbleWatchdogPreferences(appCtx).loadConfig().enabled

        if (hasCreds) {
            KeepPeriodicSyncWorker.schedule(appCtx)
        }
        if (watchdogEnabled) {
            PebbleWatchdogWorker.schedule(appCtx)
        }
        if (watchdogEnabled || (hasCreds && prefs.keepAliveServiceEnabled)) {
            KeepSyncForegroundService.startAlwaysOn(appCtx)
        }
    }
}
