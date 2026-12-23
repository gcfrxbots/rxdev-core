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

        val hasBacklight = intent.hasExtra("keep_backlight")
        val keepBacklight = intent.getBooleanExtra("keep_backlight", true)
        val hasHeadingMode = intent.hasExtra("heading_mode")
        val headingMode = intent.getIntExtra("heading_mode", 0)
        val hasMaxPois = intent.hasExtra("max_pois")
        val maxPois = intent.getIntExtra("max_pois", 24).coerceIn(8, 64)
        val hasBtAddr = intent.hasExtra("parking_bt_address")
        val btAddr = intent.getStringExtra("parking_bt_address")?.trim()?.takeIf { it.isNotEmpty() }
        val btName = intent.getStringExtra("parking_bt_name")?.trim()?.takeIf { it.isNotEmpty() }
        val hasSavedParking = intent.hasExtra("saved_parking_lat") && intent.hasExtra("saved_parking_lon")
        val savedParkingLat = intent.getDoubleExtra("saved_parking_lat", 0.0)
        val savedParkingLon = intent.getDoubleExtra("saved_parking_lon", 0.0)
        val savedParkingAtMs = intent.getLongExtra("saved_parking_at_ms", 0L)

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
            if (hasBacklight) {
                next = next.copy(keepBacklightOnWatch = keepBacklight)
            }
            if (hasHeadingMode) {
                next = next.copy(headingMode = if (headingMode == 2) 2 else 0)
            }
            if (hasMaxPois) {
                next = next.copy(maxPois = maxPois)
            }
            if (hasBtAddr) {
                next = next.copy(parkingBtAddress = btAddr, parkingBtName = btName)
            }
            if (hasSavedParking) {
                next = next.copy(
                    savedParkingLat = savedParkingLat,
                    savedParkingLon = savedParkingLon,
                    savedParkingAtMs = savedParkingAtMs,
                )
            }
            next
        }

        if (app != null) {
            app.repository.onExternalSettingsApplied()
            app.scope.launch(Dispatchers.IO) {
                app.repository.refreshAll(pushToWatch = app.repository.uiState.value.watchActive)
            }
        }
    }

    companion object {
        const val ACTION_APPLY_SETTINGS = "com.rxdev.clairvoyance.ACTION_APPLY_SETTINGS"
        private val TOKEN_KEYS = listOf(
            ClairvoyanceStore.TOKEN_GEMINI,
            ClairvoyanceStore.TOKEN_TODOIST,
            ClairvoyanceStore.TOKEN_TICKTICK,
            ClairvoyanceStore.TOKEN_KEEP_EMAIL,
            ClairvoyanceStore.TOKEN_KEEP_MASTER,
            ClairvoyanceStore.TOKEN_KEEP_ANDROID_ID,
        )
    }
}
