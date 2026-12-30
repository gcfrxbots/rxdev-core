package com.keepebble.core.watchdog

/**
 * Escalation policy used when silent background wake fails to reconnect the Pebble watch.
 */
enum class WatchdogRecoveryMode {
    /** Never launch the Pebble Activity; only run silent IPC wake and post a notification. */
    SILENT_ONLY,

    /**
     * Launch the Pebble Activity immediately when the screen is off.
     * When the screen is on, post a notification and defer auto-launch until the screen turns off.
     */
    SMART_AUTO_LAUNCH,

    /** Always launch the Pebble Activity immediately after silent wake fails. */
    IMMEDIATE_AUTO_LAUNCH,
}

enum class PebbleNotificationStatus {
    CONNECTED,
    DISCONNECTED,
    REMOVED,
    UNKNOWN,
}

data class WatchdogConfig(
    val enabled: Boolean = false,
    val keepWarmEnabled: Boolean = true,
    val keepWarmIntervalSec: Int = 180,
    val gracePeriodSec: Int = 15,
    val silentVerifySec: Int = 12,
    val recoveryMode: WatchdogRecoveryMode = WatchdogRecoveryMode.SMART_AUTO_LAUNCH,
    val autoReturnToBackground: Boolean = true,
    val targetPebblePackage: String = "",
    val targetWatchBtAddress: String = "",
    val notifyOnRecovery: Boolean = false,
)

data class WatchdogState(
    val bluetoothEnabled: Boolean = true,
    val airplaneModeEnabled: Boolean = false,
    val hasEverSeenWatch: Boolean = false,
    val isConnected: Boolean = false,
    val disconnectedSinceMs: Long = 0L,
    val consecutiveFailures: Int = 0,
    val nextAllowedAttemptMs: Long = 0L,
    val stage1StartedAtMs: Long = 0L,
    val deferredForScreenOff: Boolean = false,
)

sealed interface WatchdogAction {
    data object None : WatchdogAction
    data class RunSilentWake(val reason: String) : WatchdogAction
    data class LaunchPebbleApp(
        val reason: String,
        val returnToBackground: Boolean,
    ) : WatchdogAction
    data class NotifyAndDeferForScreenOff(val reason: String) : WatchdogAction
    data class NotifyOnly(val reason: String) : WatchdogAction
}

/**
 * Pure state machine and helpers for detecting Pebble watch disconnects and
 * deciding when to run silent IPC wake, deferred stealth Activity launch, or backoff.
 */
object PebbleWatchdogEngine {
    val BACKOFF_DELAYS_MS: LongArray = longArrayOf(
        0L,
        120_000L,   // 2 min
        300_000L,   // 5 min
        900_000L,   // 15 min
        1_800_000L, // 30 min cap
    )

    private val PEBBLE_NAME_TOKENS = listOf(
        "pebble",
        "core 2",
        "core time",
        "core2",
        "time 2",
        "time2",
        "time round",
        "time steel",
        "pt2",
        "ptl",
        "ptr",
        "pts",
        "bangle",
    )

    private val DISCONNECT_KEYWORDS = listOf(
        "disconnected",
        "not connected",
        "no watch connected",
        "reconnecting",
        "connecting",
        "searching",
        "unable to connect",
        "connection lost",
        "offline",
    )

    private val CONNECTED_KEYWORDS = listOf(
        "connected",
        "ready",
        "keeping pebble connection alive",
    )

    fun backoffDelayMs(consecutiveFailures: Int): Long {
        if (consecutiveFailures <= 0) return BACKOFF_DELAYS_MS.first()
        val idx = consecutiveFailures.coerceAtMost(BACKOFF_DELAYS_MS.lastIndex)
        return BACKOFF_DELAYS_MS[idx]
    }

    fun classifyNotificationTexts(
        texts: List<String>,
        hasOngoing: Boolean,
    ): PebbleNotificationStatus {
        if (!hasOngoing) return PebbleNotificationStatus.REMOVED
        val combined = texts
            .asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .joinToString(" | ")
        if (combined.isEmpty()) return PebbleNotificationStatus.UNKNOWN

        // Check disconnect tokens before "connected" because "disconnected" contains "connected".
        if (DISCONNECT_KEYWORDS.any { combined.contains(it) }) {
            return PebbleNotificationStatus.DISCONNECTED
        }
        if (CONNECTED_KEYWORDS.any { combined.contains(it) }) {
            return PebbleNotificationStatus.CONNECTED
        }
        return PebbleNotificationStatus.UNKNOWN
    }

    fun isLikelyPebbleDevice(
        name: String?,
        address: String?,
        configuredAddress: String?,
        lastConnectedWatchName: String?,
    ): Boolean {
        val cfgAddr = configuredAddress?.trim().orEmpty()
        val devAddr = address?.trim().orEmpty()
        if (cfgAddr.isNotEmpty()) {
            return devAddr.equals(cfgAddr, ignoreCase = true)
        }

        val normName = name?.trim()?.lowercase().orEmpty()
        if (normName.isEmpty()) return false

        val lastName = lastConnectedWatchName?.trim()?.lowercase().orEmpty()
        if (lastName.isNotEmpty() && (normName == lastName || normName.contains(lastName) || lastName.contains(normName))) {
            return true
        }

        return PEBBLE_NAME_TOKENS.any { token -> normName.contains(token) }
    }

    fun onConnected(state: WatchdogState): WatchdogState = state.copy(
        hasEverSeenWatch = true,
        isConnected = true,
        disconnectedSinceMs = 0L,
        consecutiveFailures = 0,
        nextAllowedAttemptMs = 0L,
        stage1StartedAtMs = 0L,
        deferredForScreenOff = false,
    )

    fun onDisconnected(state: WatchdogState, nowMs: Long): WatchdogState {
        if (!state.isConnected && state.disconnectedSinceMs > 0L) {
            return state
        }
        return state.copy(
            isConnected = false,
            disconnectedSinceMs = if (state.disconnectedSinceMs > 0L) state.disconnectedSinceMs else nowMs,
        )
    }

    fun evaluate(
        state: WatchdogState,
        config: WatchdogConfig,
        screenInteractive: Boolean,
        nowMs: Long,
        reason: String = "watch disconnected",
    ): WatchdogAction {
        if (!config.enabled) return WatchdogAction.None
        if (!state.bluetoothEnabled || state.airplaneModeEnabled) return WatchdogAction.None
        if (state.isConnected) return WatchdogAction.None
        if (!state.hasEverSeenWatch && config.targetWatchBtAddress.isBlank()) return WatchdogAction.None

        val disconnectedSince = state.disconnectedSinceMs
        if (disconnectedSince <= 0L) return WatchdogAction.None

        val graceMs = config.gracePeriodSec.coerceIn(0, 600) * 1000L
        if (nowMs - disconnectedSince < graceMs) return WatchdogAction.None

        // If a deferred launch was waiting for screen off, fire immediately once screen turns off.
        if (state.deferredForScreenOff &&
            config.recoveryMode == WatchdogRecoveryMode.SMART_AUTO_LAUNCH &&
            !screenInteractive
        ) {
            return WatchdogAction.LaunchPebbleApp(
                reason = "deferred launch on screen off",
                returnToBackground = config.autoReturnToBackground,
            )
        }

        // If Stage 1 silent wake is currently in flight, wait for silentVerifySec before escalating.
        if (state.stage1StartedAtMs > 0L) {
            val verifyMs = config.silentVerifySec.coerceIn(3, 120) * 1000L
            if (nowMs - state.stage1StartedAtMs < verifyMs) {
                return WatchdogAction.None
            }
            return when (config.recoveryMode) {
                WatchdogRecoveryMode.SILENT_ONLY ->
                    WatchdogAction.NotifyOnly(reason = "silent wake did not reconnect")

                WatchdogRecoveryMode.SMART_AUTO_LAUNCH -> {
                    if (!screenInteractive) {
                        WatchdogAction.LaunchPebbleApp(
                            reason = "silent wake timed out (screen off)",
                            returnToBackground = config.autoReturnToBackground,
                        )
                    } else if (!state.deferredForScreenOff) {
                        WatchdogAction.NotifyAndDeferForScreenOff(
                            reason = "silent wake timed out (screen on)",
                        )
                    } else {
                        WatchdogAction.None
                    }
                }

                WatchdogRecoveryMode.IMMEDIATE_AUTO_LAUNCH ->
                    WatchdogAction.LaunchPebbleApp(
                        reason = "silent wake timed out",
                        returnToBackground = config.autoReturnToBackground,
                    )
            }
        }

        // Respect exponential backoff between full recovery cycles.
        if (state.nextAllowedAttemptMs > nowMs) {
            return WatchdogAction.None
        }

        return WatchdogAction.RunSilentWake(reason = reason)
    }
}
