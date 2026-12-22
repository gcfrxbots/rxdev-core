package com.keepebble.companion.data

import android.content.Context
import android.content.Intent
import com.keepebble.companion.clairvoyance.ClairvoyancePreferences
import com.keepebble.companion.clairvoyance.MapsNavigationTracker
import com.keepebble.companion.questlog.QuestLogPreferences

/**
 * Pushes saved API keys, home location, watch/parking preferences, and active
 * Google Maps navigation state from RxDev Core to installed standalone
 * companion apps via signature-protected explicit broadcasts. Standalone apps
 * stay completely independent with zero references back to RxDev Core.
 */
object RxDevSettingsPusher {

    const val CLAIRVOYANCE_PKG = "com.rxdev.clairvoyance"
    private const val ACTION_CLAIRVOYANCE_APPLY_SETTINGS = "com.rxdev.clairvoyance.ACTION_APPLY_SETTINGS"
    private val TOKEN_KEYS = listOf("gemini", "gmail", "gtasks", "todoist", "ticktick")

    /**
     * Pushes saved settings & tokens to Clairvoyance.
     * @return count of non-blank tokens pushed, or -1 if Clairvoyance is not installed.
     */
    fun syncToClairvoyance(
        context: Context,
        credentialStore: CredentialStore,
        questLogPrefs: QuestLogPreferences,
        clairvoyancePrefs: ClairvoyancePreferences? = null,
    ): Int {
        val pm = context.packageManager
        val installed = runCatching { pm.getPackageInfo(CLAIRVOYANCE_PKG, 0) }.isSuccess
        if (!installed) return -1

        val intent = Intent(ACTION_CLAIRVOYANCE_APPLY_SETTINGS).setPackage(CLAIRVOYANCE_PKG)
        var tokenCount = 0
        for (key in TOKEN_KEYS) {
            val value = credentialStore.getQuestSourceToken(key)
            if (!value.isNullOrBlank()) {
                intent.putExtra(key, value)
                tokenCount++
            }
        }

        val ql = questLogPrefs.load()
        ql.homeLocation?.let { home ->
            intent.putExtra("home_label", home.label)
            intent.putExtra("home_lat", home.lat)
            intent.putExtra("home_lon", home.lon)
        }

        val nav = MapsNavigationTracker.state.value
        intent.putExtra("maps_nav_active", nav.navActive)
        intent.putExtra("maps_nav_name", nav.destinationDisplayName.orEmpty())
        intent.putExtra("maps_nav_query", nav.destinationQuery.orEmpty())

        clairvoyancePrefs?.load()?.let { cv ->
            intent.putExtra("keep_backlight", cv.keepBacklightOn)
            intent.putExtra("heading_mode", cv.headingMode)
            intent.putExtra("max_pois", cv.maxPois)
            if (!cv.parkingBtAddress.isNullOrBlank()) {
                intent.putExtra("parking_bt_address", cv.parkingBtAddress)
                intent.putExtra("parking_bt_name", cv.parkingBtName.orEmpty())
            }
            if (cv.hasSavedParking) {
                intent.putExtra("saved_parking_lat", cv.savedParkingLat!!)
                intent.putExtra("saved_parking_lon", cv.savedParkingLon!!)
                intent.putExtra("saved_parking_at_ms", cv.savedParkingAtMs)
            }
        }

        context.sendBroadcast(intent, "com.rxdev.clairvoyance.permission.SYNC_SETTINGS")
        return tokenCount
    }
}
