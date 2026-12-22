package com.rxdev.clairvoyance

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Signature-protected receiver that applies pushed settings, API keys,
 * home location, and active navigation updates when delivered by an authorized
 * companion controller signed with the same key.
 */
class ClairvoyanceSettingsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_APPLY_SETTINGS) return
        val app = context.applicationContext as? ClairvoyanceApp
        val store = app?.store ?: ClairvoyanceStore(context.applicationContext)

        for (key in TOKEN_KEYS) {
            val value = intent.getStringExtra(key)?.trim()
            if (!value.isNullOrEmpty()) {
                store.saveToken(key, value)
            }
        }

        val homeLabel = intent.getStringExtra("home_label")?.trim()
        val hasHome = intent.hasExtra("home_lat") && intent.hasExtra("home_lon") && !homeLabel.isNullOrEmpty()
        val homeLat = intent.getDoubleExtra("home_lat", 0.0)
        val homeLon = intent.getDoubleExtra("home_lon", 0.0)

        val hasNav = intent.hasExtra("maps_nav_active")
        val navActive = intent.getBooleanExtra("maps_nav_active", false)
        val navName = intent.getStringExtra("maps_nav_name")?.trim().orEmpty()
        val navQuery = intent.getStringExtra("maps_nav_query")?.trim().orEmpty()

        store.update { cur ->
            var next = cur
            if (hasHome) {
                next = next.copy(homeLocation = CvPlace(homeLabel!!, homeLat, homeLon, isHome = true))
            }
            if (hasNav) {
                next = next.copy(
                    mapsNavActive = navActive,
                    mapsNavName = navName,
                    mapsNavQuery = navQuery,
                )
            }
            next
        }

        if (app != null) {
            app.scope.launch(Dispatchers.IO) {
                app.repository.refreshAll(pushToWatch = app.repository.uiState.value.watchActive)
            }
        }
    }

    companion object {
        const val ACTION_APPLY_SETTINGS = "com.rxdev.clairvoyance.ACTION_APPLY_SETTINGS"
        private val TOKEN_KEYS = listOf(
            ClairvoyanceStore.TOKEN_GEMINI,
            ClairvoyanceStore.TOKEN_GMAIL,
            ClairvoyanceStore.TOKEN_GTASKS,
            ClairvoyanceStore.TOKEN_TODOIST,
            ClairvoyanceStore.TOKEN_TICKTICK,
        )
    }
}
