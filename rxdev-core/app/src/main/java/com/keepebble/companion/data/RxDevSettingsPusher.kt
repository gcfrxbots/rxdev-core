package com.keepebble.companion.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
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
    private const val CLAIRVOYANCE_RECEIVER = "com.rxdev.clairvoyance.ClairvoyanceSettingsReceiver"
    private const val ACTION_CLAIRVOYANCE_APPLY_SETTINGS = "com.rxdev.clairvoyance.ACTION_APPLY_SETTINGS"
    private const val ACTION_CLAIRVOYANCE_SUGGEST_QUEST = "com.rxdev.clairvoyance.ACTION_SUGGEST_QUEST"
    private val TOKEN_ENTRIES = listOf(
        "gemini" to "Gemini",
        "gmail" to "Gmail",
        "gtasks" to "Tasks",
        "todoist" to "Todoist",
        "ticktick" to "TickTick",
    )

    data class SyncResult(
        val installed: Boolean,
        val signatureOk: Boolean,
        val keyLabels: List<String>,
    ) {
        val tokenCount: Int get() = keyLabels.size
    }

    fun syncToClairvoyanceDetailed(
        context: Context,
        credentialStore: CredentialStore,
        questLogPrefs: QuestLogPreferences,
        clairvoyancePrefs: ClairvoyancePreferences? = null,
    ): SyncResult {
        val pm = context.packageManager
        val installed = runCatching { pm.getPackageInfo(CLAIRVOYANCE_PKG, 0) }.isSuccess
        if (!installed) return SyncResult(installed = false, signatureOk = false, keyLabels = emptyList())

        val sigMatch = pm.checkSignatures(context.packageName, CLAIRVOYANCE_PKG) == PackageManager.SIGNATURE_MATCH
        if (!sigMatch) {
            Log.w("RxDevSettingsPusher", "Signature mismatch with $CLAIRVOYANCE_PKG; broadcast would be blocked")
            return SyncResult(installed = true, signatureOk = false, keyLabels = emptyList())
        }

        val intent = Intent(ACTION_CLAIRVOYANCE_APPLY_SETTINGS).apply {
            setClassName(CLAIRVOYANCE_PKG, CLAIRVOYANCE_RECEIVER)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        }

        val sentLabels = mutableListOf<String>()
        for ((key, label) in TOKEN_ENTRIES) {
            // Only push dedicated Quest/Oracle tokens; never fall back to the Keep-only OAuth token,
            // which lacks the Google Tasks/Gmail scopes and causes HTTP 403 insufficient scopes.
            val stored = credentialStore.getQuestSourceToken(key)
            if (!stored.isNullOrBlank()) {
                intent.putExtra(key, stored)
                sentLabels.add(label)
            }
        }

        val ql = questLogPrefs.load()
        ql.homeLocation?.let { home ->
            intent.putExtra("home_label", home.label)
            intent.putExtra("home_lat", home.lat)
            intent.putExtra("home_lon", home.lon)
        }

        // Push Google Keep credentials if signed in inside RxDev Core so Clairvoyance can watch the grocery list.
        credentialStore.getCredentials()?.let { creds ->
            intent.putExtra("keep_email", creds.email)
            intent.putExtra("keep_master_token", creds.masterToken)
            intent.putExtra("keep_android_id", creds.androidId)
            sentLabels.add("Google Keep")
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

        // Receiver declares android:permission="...SYNC_SETTINGS" (signature), so sender does NOT pass receiverPermission.
        context.sendBroadcast(intent)
        return SyncResult(installed = true, signatureOk = true, keyLabels = sentLabels)
    }

    fun syncToClairvoyance(
        context: Context,
        credentialStore: CredentialStore,
        questLogPrefs: QuestLogPreferences,
        clairvoyancePrefs: ClairvoyancePreferences? = null,
    ): Int {
        val res = syncToClairvoyanceDetailed(context, credentialStore, questLogPrefs, clairvoyancePrefs)
        return if (!res.installed || !res.signatureOk) -1 else res.tokenCount
    }

    fun suggestQuestToClairvoyance(
        context: Context,
        title: String,
        reason: String = "",
        dueLabel: String = "",
        dueEpochMs: Long? = null,
        importance: Int = 2,
        kind: String = "HOME",
        locationLabel: String = "",
        locationCategory: String = "",
        needsLocationPrompt: Boolean = false,
        locationPromptQuestion: String = "",
        queries: List<String> = emptyList(),
    ): Boolean {
        val pm = context.packageManager
        val installed = runCatching { pm.getPackageInfo(CLAIRVOYANCE_PKG, 0) }.isSuccess
        if (!installed) return false
        val sigMatch = pm.checkSignatures(context.packageName, CLAIRVOYANCE_PKG) == PackageManager.SIGNATURE_MATCH
        if (!sigMatch) {
            Log.w("RxDevSettingsPusher", "Signature mismatch with $CLAIRVOYANCE_PKG; quest broadcast blocked")
            return false
        }
        val intent = Intent(ACTION_CLAIRVOYANCE_SUGGEST_QUEST).apply {
            setClassName(CLAIRVOYANCE_PKG, CLAIRVOYANCE_RECEIVER)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            putExtra("title", title)
            putExtra("reason", reason)
            putExtra("due_label", dueLabel)
            if (dueEpochMs != null && dueEpochMs > 0L) {
                putExtra("due_epoch_ms", dueEpochMs)
            }
            putExtra("importance", importance.coerceIn(1, 5))
            putExtra("kind", kind)
            putExtra("location_label", locationLabel)
            putExtra("location_category", locationCategory)
            putExtra("needs_location_prompt", needsLocationPrompt)
            putExtra("location_prompt_question", locationPromptQuestion)
            putStringArrayListExtra("queries", ArrayList(queries))
        }
        context.sendBroadcast(intent)
        return true
    }
}
