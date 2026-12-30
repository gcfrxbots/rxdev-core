package com.keepebble.core.watchdog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PebbleWatchdogEngineTest {

    private val defaultConfig = WatchdogConfig(
        enabled = true,
        keepWarmEnabled = true,
        keepWarmIntervalSec = 180,
        gracePeriodSec = 15,
        silentVerifySec = 12,
        recoveryMode = WatchdogRecoveryMode.SMART_AUTO_LAUNCH,
        autoReturnToBackground = true,
    )

    @Test
    fun disabledWatchdogReturnsNone() {
        val state = WatchdogState(
            hasEverSeenWatch = true,
            isConnected = false,
            disconnectedSinceMs = 1_000L,
        )
        val action = PebbleWatchdogEngine.evaluate(
            state = state,
            config = defaultConfig.copy(enabled = false),
            screenInteractive = false,
            nowMs = 60_000L,
        )
        assertEquals(WatchdogAction.None, action)
    }

    @Test
    fun pausesWhenBluetoothOffOrAirplaneModeOn() {
        val base = WatchdogState(
            hasEverSeenWatch = true,
            isConnected = false,
            disconnectedSinceMs = 1_000L,
        )
        assertEquals(
            WatchdogAction.None,
            PebbleWatchdogEngine.evaluate(base.copy(bluetoothEnabled = false), defaultConfig, false, 60_000L),
        )
        assertEquals(
            WatchdogAction.None,
            PebbleWatchdogEngine.evaluate(base.copy(airplaneModeEnabled = true), defaultConfig, false, 60_000L),
        )
    }

    @Test
    fun suppressesWhenWatchNeverSeenUnlessBtAddressConfigured() {
        val state = WatchdogState(
            hasEverSeenWatch = false,
            isConnected = false,
            disconnectedSinceMs = 1_000L,
        )
        assertEquals(
            WatchdogAction.None,
            PebbleWatchdogEngine.evaluate(state, defaultConfig, false, 60_000L),
        )
        val withAddr = defaultConfig.copy(targetWatchBtAddress = "AA:BB:CC:DD:EE:FF")
        val action = PebbleWatchdogEngine.evaluate(state, withAddr, false, 60_000L)
        assertTrue(action is WatchdogAction.RunSilentWake)
    }

    @Test
    fun respectsGracePeriodThenTriggersStage1SilentWake() {
        val state = WatchdogState(
            hasEverSeenWatch = true,
            isConnected = false,
            disconnectedSinceMs = 10_000L,
        )
        assertEquals(
            WatchdogAction.None,
            PebbleWatchdogEngine.evaluate(state, defaultConfig, true, 24_999L),
        )
        val action = PebbleWatchdogEngine.evaluate(state, defaultConfig, true, 25_000L)
        assertTrue(action is WatchdogAction.RunSilentWake)
    }

    @Test
    fun stage1WaitsForVerifyThenEscalatesAccordingToModeAndScreen() {
        val stage1State = WatchdogState(
            hasEverSeenWatch = true,
            isConnected = false,
            disconnectedSinceMs = 1_000L,
            stage1StartedAtMs = 20_000L,
        )

        // Still inside silentVerifySec (12s)
        assertEquals(
            WatchdogAction.None,
            PebbleWatchdogEngine.evaluate(stage1State, defaultConfig, false, 31_999L),
        )

        // SILENT_ONLY -> NotifyOnly
        val silentAction = PebbleWatchdogEngine.evaluate(
            stage1State,
            defaultConfig.copy(recoveryMode = WatchdogRecoveryMode.SILENT_ONLY),
            false,
            32_000L,
        )
        assertTrue(silentAction is WatchdogAction.NotifyOnly)

        // SMART_AUTO_LAUNCH with screen ON -> NotifyAndDeferForScreenOff
        val smartOnAction = PebbleWatchdogEngine.evaluate(
            stage1State,
            defaultConfig,
            screenInteractive = true,
            nowMs = 32_000L,
        )
        assertTrue(smartOnAction is WatchdogAction.NotifyAndDeferForScreenOff)

        // SMART_AUTO_LAUNCH already deferred while screen stays ON -> None
        assertEquals(
            WatchdogAction.None,
            PebbleWatchdogEngine.evaluate(
                stage1State.copy(deferredForScreenOff = true),
                defaultConfig,
                screenInteractive = true,
                nowMs = 35_000L,
            ),
        )

        // SMART_AUTO_LAUNCH deferred fires immediately once screen turns OFF
        val deferredOffAction = PebbleWatchdogEngine.evaluate(
            stage1State.copy(deferredForScreenOff = true),
            defaultConfig,
            screenInteractive = false,
            nowMs = 35_000L,
        )
        assertTrue(deferredOffAction is WatchdogAction.LaunchPebbleApp)
        assertTrue((deferredOffAction as WatchdogAction.LaunchPebbleApp).returnToBackground)

        // IMMEDIATE_AUTO_LAUNCH with screen ON -> LaunchPebbleApp
        val immediateAction = PebbleWatchdogEngine.evaluate(
            stage1State,
            defaultConfig.copy(recoveryMode = WatchdogRecoveryMode.IMMEDIATE_AUTO_LAUNCH, autoReturnToBackground = false),
            screenInteractive = true,
            nowMs = 32_000L,
        )
        assertTrue(immediateAction is WatchdogAction.LaunchPebbleApp)
        assertFalse((immediateAction as WatchdogAction.LaunchPebbleApp).returnToBackground)
    }

    @Test
    fun backoffScheduleCapsAtThirtyMinutesAndResetsOnReconnect() {
        assertEquals(0L, PebbleWatchdogEngine.backoffDelayMs(0))
        assertEquals(120_000L, PebbleWatchdogEngine.backoffDelayMs(1))
        assertEquals(300_000L, PebbleWatchdogEngine.backoffDelayMs(2))
        assertEquals(900_000L, PebbleWatchdogEngine.backoffDelayMs(3))
        assertEquals(1_800_000L, PebbleWatchdogEngine.backoffDelayMs(4))
        assertEquals(1_800_000L, PebbleWatchdogEngine.backoffDelayMs(99))

        val backedOff = WatchdogState(
            hasEverSeenWatch = true,
            isConnected = false,
            disconnectedSinceMs = 1_000L,
            consecutiveFailures = 3,
            nextAllowedAttemptMs = 500_000L,
        )
        assertEquals(
            WatchdogAction.None,
            PebbleWatchdogEngine.evaluate(backedOff, defaultConfig, false, 499_999L),
        )
        assertTrue(
            PebbleWatchdogEngine.evaluate(backedOff, defaultConfig, false, 500_000L) is WatchdogAction.RunSilentWake,
        )

        val recovered = PebbleWatchdogEngine.onConnected(backedOff)
        assertTrue(recovered.isConnected)
        assertEquals(0, recovered.consecutiveFailures)
        assertEquals(0L, recovered.nextAllowedAttemptMs)
        assertEquals(0L, recovered.disconnectedSinceMs)
        assertEquals(0L, recovered.stage1StartedAtMs)
        assertFalse(recovered.deferredForScreenOff)
    }

    @Test
    fun notificationClassifierDetectsConnectedDisconnectedAndRemoved() {
        assertEquals(
            PebbleNotificationStatus.REMOVED,
            PebbleWatchdogEngine.classifyNotificationTexts(listOf("Connected"), hasOngoing = false),
        )
        assertEquals(
            PebbleNotificationStatus.DISCONNECTED,
            PebbleWatchdogEngine.classifyNotificationTexts(listOf("Pebble Time 2", "Disconnected"), hasOngoing = true),
        )
        assertEquals(
            PebbleNotificationStatus.DISCONNECTED,
            PebbleWatchdogEngine.classifyNotificationTexts(listOf("Reconnecting to watch..."), hasOngoing = true),
        )
        assertEquals(
            PebbleNotificationStatus.CONNECTED,
            PebbleWatchdogEngine.classifyNotificationTexts(listOf("Pebble Time 2 connected"), hasOngoing = true),
        )
        assertEquals(
            PebbleNotificationStatus.CONNECTED,
            PebbleWatchdogEngine.classifyNotificationTexts(listOf("Keeping Pebble connection alive"), hasOngoing = true),
        )
        assertEquals(
            PebbleNotificationStatus.UNKNOWN,
            PebbleWatchdogEngine.classifyNotificationTexts(listOf("Syncing app store"), hasOngoing = true),
        )
    }

    @Test
    fun bluetoothDeviceMatcherRespectsConfiguredAddressAndWatchNames() {
        assertTrue(
            PebbleWatchdogEngine.isLikelyPebbleDevice(
                name = "Random BT Device",
                address = "aa:bb:cc:dd:ee:ff",
                configuredAddress = "AA:BB:CC:DD:EE:FF",
                lastConnectedWatchName = null,
            ),
        )
        assertFalse(
            PebbleWatchdogEngine.isLikelyPebbleDevice(
                name = "Pebble Time 2",
                address = "11:22:33:44:55:66",
                configuredAddress = "AA:BB:CC:DD:EE:FF",
                lastConnectedWatchName = "Pebble Time 2",
            ),
        )
        assertTrue(
            PebbleWatchdogEngine.isLikelyPebbleDevice(
                name = "Core 2 Duo 1A2B",
                address = "11:22:33:44:55:66",
                configuredAddress = null,
                lastConnectedWatchName = null,
            ),
        )
        assertTrue(
            PebbleWatchdogEngine.isLikelyPebbleDevice(
                name = "PT2-DEAD",
                address = "11:22:33:44:55:66",
                configuredAddress = "",
                lastConnectedWatchName = "PT2-DEAD",
            ),
        )
        assertFalse(
            PebbleWatchdogEngine.isLikelyPebbleDevice(
                name = "AirPods Pro",
                address = "11:22:33:44:55:66",
                configuredAddress = null,
                lastConnectedWatchName = "Pebble Time 2",
            ),
        )
    }
}
