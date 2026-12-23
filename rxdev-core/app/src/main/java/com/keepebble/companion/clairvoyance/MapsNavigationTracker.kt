package com.keepebble.companion.clairvoyance

import com.keepebble.core.clairvoyance.DestinationHintConfidence
import com.keepebble.core.clairvoyance.ParsedMapsNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class MapsNavigationSnapshot(
    val navActive: Boolean = false,
    val notifActive: Boolean = false,
    val uiNavActive: Boolean = false,
    val destinationQuery: String? = null,
    val destinationDisplayName: String? = null,
    val destinationConfidence: DestinationHintConfidence = DestinationHintConfidence.NONE,
    val destinationSource: String = "none",
    val remainingDistanceMeters: Int? = null,
    val destinationUpdatedAtMs: Long = 0L,
    val navSessionId: Long = 0L,
)

/**
 * Combines signals from [ClairvoyanceNavNotificationService] (notification listener) and
 * [com.keepebble.companion.shutterbeam.RxShutterAccessibilityService] (Google Maps UI observer)
 * into a single reliable stream for external Google Maps navigation tracking.
 */
object MapsNavigationTracker {

    private const val DRAFT_MAX_AGE_MS = 300_000L // 5 minutes

    private val lock = Any()

    private var notifActive: Boolean = false
    private var uiNavActive: Boolean = false

    private var draftName: String? = null
    private var draftAddress: String? = null
    private var draftSource: String = "none"
    private var draftObservedAtMs: Long = 0L

    private var uiDestQuery: String? = null
    private var uiDestDisplayName: String? = null
    private var uiDestSource: String = "none"
    private var uiDestUpdatedAtMs: Long = 0L

    private var notifDestHint: String? = null
    private var notifConfidence: DestinationHintConfidence = DestinationHintConfidence.NONE
    private var notifUpdatedAtMs: Long = 0L
    private var remainingDistanceMeters: Int? = null

    private var navSessionId: Long = 0L

    private val _state = MutableStateFlow(MapsNavigationSnapshot())
    val state: StateFlow<MapsNavigationSnapshot> = _state.asStateFlow()

    fun onMapsUiDraft(
        name: String,
        address: String? = null,
        source: String = "ui_draft",
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cleanName = name.trim()
        if (cleanName.length < 2) return
        val cleanAddr = address?.trim()?.takeIf { it.isNotEmpty() }

        synchronized(lock) {
            draftName = cleanName
            draftAddress = cleanAddr
            draftSource = source
            draftObservedAtMs = nowMs

            // If Directions endpoint changes while navigation UI or notif is already running, promote if clearly fresh
            if (uiNavActive && source == "ui_directions") {
                promoteDraftLocked(nowMs, bumpSession = false)
                publishLocked()
            }
        }
    }

    fun onMapsStartClicked(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val wasActive = notifActive || uiNavActive
            uiNavActive = true
            if (hasFreshDraftLocked(nowMs)) {
                promoteDraftLocked(nowMs, bumpSession = !wasActive)
            } else if (!wasActive) {
                navSessionId++
            }
            publishLocked()
        }
    }

    fun onMapsUiActiveNav(
        explicitDestName: String? = null,
        explicitDestAddress: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val wasActive = notifActive || uiNavActive
            uiNavActive = true
            val cleanExplicit = explicitDestName?.trim()?.takeIf { it.length >= 2 }
            val cleanAddr = explicitDestAddress?.trim()?.takeIf { it.isNotEmpty() }

            if (cleanExplicit != null) {
                val query = buildQuery(cleanExplicit, cleanAddr)
                val changed = !cleanExplicit.equals(uiDestDisplayName, ignoreCase = true) ||
                    !query.equals(uiDestQuery, ignoreCase = true)
                if (changed || !wasActive) {
                    if (!wasActive || changed) navSessionId++
                    uiDestDisplayName = cleanExplicit
                    uiDestQuery = query
                    uiDestSource = "ui_nav"
                    uiDestUpdatedAtMs = nowMs
                }
            } else if (hasFreshDraftLocked(nowMs) && (uiDestDisplayName == null || draftObservedAtMs > uiDestUpdatedAtMs)) {
                promoteDraftLocked(nowMs, bumpSession = !wasActive)
            } else if (!wasActive) {
                navSessionId++
            }
            publishLocked()
        }
    }

    fun onMapsUiExitedNav(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            uiNavActive = false
            if (!notifActive) {
                clearActiveDestinationsLocked()
            } else {
                uiDestQuery = null
                uiDestDisplayName = null
                uiDestSource = "none"
                uiDestUpdatedAtMs = 0L
            }
            draftName = null
            draftAddress = null
            draftObservedAtMs = 0L
            publishLocked()
        }
    }

    fun onNotificationUpdate(
        active: Boolean,
        parsed: ParsedMapsNotification,
        listenerConnected: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val wasActive = notifActive || uiNavActive
            if (active) {
                notifActive = true
                if (!wasActive) {
                    navSessionId++
                }
                remainingDistanceMeters = parsed.remainingDistanceMeters ?: remainingDistanceMeters

                val freshDraft = hasFreshDraftLocked(nowMs)
                if (freshDraft && (!wasActive || draftObservedAtMs > uiDestUpdatedAtMs)) {
                    promoteDraftLocked(nowMs, bumpSession = false)
                }

                val hint = parsed.destinationHint?.trim()?.takeIf { it.length >= 2 }
                if (hint != null && parsed.confidence != DestinationHintConfidence.NONE) {
                    val hintChanged = !hint.equals(notifDestHint, ignoreCase = true) ||
                        parsed.confidence.ordinal > notifConfidence.ordinal
                    if (hintChanged) {
                        notifDestHint = hint
                        notifConfidence = parsed.confidence
                        notifUpdatedAtMs = nowMs
                    }
                }
            } else {
                notifActive = false
                remainingDistanceMeters = null
                notifDestHint = null
                notifConfidence = DestinationHintConfidence.NONE
                notifUpdatedAtMs = 0L
                if (listenerConnected) {
                    uiNavActive = false
                    clearActiveDestinationsLocked()
                }
            }
            publishLocked()
        }
    }

    fun onWatchLaunchedDestination(name: String, startedAtMs: Long) {
        synchronized(lock) {
            if (draftObservedAtMs <= startedAtMs) {
                draftName = null
                draftAddress = null
                draftObservedAtMs = 0L
            }
            uiDestDisplayName = name.trim().takeIf { it.isNotEmpty() }
            uiDestQuery = uiDestDisplayName
            uiDestSource = "watch_launched"
            uiDestUpdatedAtMs = startedAtMs
            publishLocked()
        }
    }

    fun onManualClear() {
        synchronized(lock) {
            uiNavActive = false
            draftName = null
            draftAddress = null
            draftObservedAtMs = 0L
            clearActiveDestinationsLocked()
            publishLocked()
        }
    }

    private fun hasFreshDraftLocked(nowMs: Long): Boolean {
        val d = draftName ?: return false
        return d.length >= 2 && (nowMs - draftObservedAtMs) in 0L..DRAFT_MAX_AGE_MS
    }

    private fun promoteDraftLocked(nowMs: Long, bumpSession: Boolean) {
        val name = draftName?.trim()?.takeIf { it.length >= 2 } ?: return
        val query = buildQuery(name, draftAddress)
        val changed = !name.equals(uiDestDisplayName, ignoreCase = true) ||
            !query.equals(uiDestQuery, ignoreCase = true)
        if (bumpSession || changed) {
            navSessionId++
        }
        uiDestDisplayName = name
        uiDestQuery = query
        uiDestSource = draftSource
        uiDestUpdatedAtMs = nowMs
    }

    private fun clearActiveDestinationsLocked() {
        uiDestQuery = null
        uiDestDisplayName = null
        uiDestSource = "none"
        uiDestUpdatedAtMs = 0L
        notifDestHint = null
        notifConfidence = DestinationHintConfidence.NONE
        notifUpdatedAtMs = 0L
        remainingDistanceMeters = null
    }

    private fun buildQuery(name: String, address: String?): String {
        if (address.isNullOrBlank()) return name
        val lowerName = name.lowercase(Locale.US)
        val lowerAddr = address.lowercase(Locale.US)
        return if (lowerAddr.contains(lowerName) || lowerName.contains(lowerAddr)) {
            if (lowerAddr.length > lowerName.length) address else name
        } else {
            "$name $address"
        }
    }

    private fun publishLocked() {
        val navActive = notifActive || uiNavActive
        if (!navActive) {
            _state.value = MapsNavigationSnapshot(
                navActive = false,
                notifActive = false,
                uiNavActive = false,
                navSessionId = navSessionId,
            )
            return
        }

        val uiName = uiDestDisplayName
        val uiQuery = uiDestQuery
        val nHint = notifDestHint

        // Never let a notification hint overwrite an active UI or watch-launched destination.
        // Only fall back to notification hint when we have no UI destination and the notification
        // explicitly carried a HIGH-confidence final destination.
        val chosenQuery: String?
        val chosenDisplay: String?
        val chosenConf: DestinationHintConfidence
        val chosenSrc: String
        val chosenUpdatedAt: Long

        when {
            uiQuery != null && uiName != null -> {
                chosenQuery = uiQuery
                chosenDisplay = uiName
                chosenConf = DestinationHintConfidence.HIGH
                chosenSrc = uiDestSource
                chosenUpdatedAt = uiDestUpdatedAtMs
            }
            nHint != null && notifConfidence == DestinationHintConfidence.HIGH -> {
                chosenQuery = nHint
                chosenDisplay = nHint
                chosenConf = DestinationHintConfidence.HIGH
                chosenSrc = "notif"
                chosenUpdatedAt = notifUpdatedAtMs
            }
            else -> {
                chosenQuery = null
                chosenDisplay = null
                chosenConf = DestinationHintConfidence.NONE
                chosenSrc = "none"
                chosenUpdatedAt = 0L
            }
        }

        _state.value = MapsNavigationSnapshot(
            navActive = true,
            notifActive = notifActive,
            uiNavActive = uiNavActive,
            destinationQuery = chosenQuery,
            destinationDisplayName = chosenDisplay,
            destinationConfidence = chosenConf,
            destinationSource = chosenSrc,
            remainingDistanceMeters = remainingDistanceMeters,
            destinationUpdatedAtMs = chosenUpdatedAt,
            navSessionId = navSessionId,
        )
    }
}
