package com.keepebble.companion

import android.app.Application
import android.util.Log
import com.keepebble.companion.clairvoyance.ClairvoyancePreferences
import com.keepebble.companion.core.ClairvoyanceModule
import com.keepebble.companion.core.FoodvisorModule
import com.keepebble.companion.core.HealthLogModule
import com.keepebble.companion.core.KeepebbleModule
import com.keepebble.companion.core.LaunchpadModule
import com.keepebble.companion.core.ObeliskModule
import com.keepebble.companion.core.PebbleCoreRouter
import com.keepebble.companion.core.QuestLogModule
import com.keepebble.companion.core.ShutterbeamModule
import com.keepebble.companion.core.SlidesOfTimeModule
import com.keepebble.companion.data.CredentialStore
import com.keepebble.companion.data.KeepRepository
import com.keepebble.companion.foodvisor.FoodvisorPreferences
import com.keepebble.companion.foodvisor.FoodvisorWidgetBridge
import com.keepebble.companion.healthlog.HealthLogPreferences
import com.keepebble.companion.launchpad.LaunchpadPreferences
import com.keepebble.companion.obelisk.ObeliskPreferences
import com.keepebble.companion.pebble.EmulatorBridgeClient
import com.keepebble.companion.pebble.KeepPeriodicSyncWorker
import com.keepebble.companion.pebble.KeepSyncForegroundService
import com.keepebble.companion.pebble.PebbleWatchdogManager
import com.keepebble.companion.pebble.PebbleWatchdogPreferences
import com.keepebble.companion.pebble.PebbleWatchdogWorker
import com.keepebble.companion.pebble.WatchMessageProcessor
import com.keepebble.companion.pebble.WatchSyncDispatcher
import com.keepebble.companion.questlog.QuestLogPreferences
import com.keepebble.companion.shutterbeam.RxShutterAccessibilityService
import com.keepebble.companion.shutterbeam.ShutterbeamPreferences
import com.keepebble.companion.update.UpdateCheckWorker
import com.keepebble.companion.update.UpdateManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class KeepebbleApplication : Application() {
    val applicationScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, err ->
            Log.e(TAG, "Uncaught application coroutine error", err)
        },
    )

    lateinit var credentialStore: CredentialStore
        private set

    lateinit var keepRepository: KeepRepository
        private set

    lateinit var shutterbeamPreferences: ShutterbeamPreferences
        private set

    lateinit var launchpadPreferences: LaunchpadPreferences
        private set

    lateinit var healthLogPreferences: HealthLogPreferences
        private set

    lateinit var foodvisorPreferences: FoodvisorPreferences
        private set

    lateinit var foodvisorWidgetBridge: FoodvisorWidgetBridge
        private set

    lateinit var obeliskPreferences: ObeliskPreferences
        private set

    lateinit var clairvoyancePreferences: ClairvoyancePreferences
        private set

    lateinit var questLogPreferences: QuestLogPreferences
        private set

    lateinit var emulatorBridgeClient: EmulatorBridgeClient
        private set

    lateinit var watchSyncDispatcher: WatchSyncDispatcher
        private set

    lateinit var watchMessageProcessor: WatchMessageProcessor
        private set

    lateinit var keepebbleModule: KeepebbleModule
        private set

    lateinit var shutterbeamModule: ShutterbeamModule
        private set

    lateinit var launchpadModule: LaunchpadModule
        private set

    lateinit var healthLogModule: HealthLogModule
        private set

    lateinit var foodvisorModule: FoodvisorModule
        private set

    lateinit var slidesOfTimeModule: SlidesOfTimeModule
        private set

    lateinit var obeliskModule: ObeliskModule
        private set

    lateinit var clairvoyanceModule: ClairvoyanceModule
        private set

    lateinit var questLogModule: QuestLogModule
        private set

    lateinit var pebbleCoreRouter: PebbleCoreRouter
        private set

    lateinit var updateManager: UpdateManager
        private set

    lateinit var pebbleWatchdogPreferences: PebbleWatchdogPreferences
        private set

    lateinit var pebbleWatchdogManager: PebbleWatchdogManager
        private set

    override fun onCreate() {
        super.onCreate()
        credentialStore = CredentialStore(this)
        shutterbeamPreferences = ShutterbeamPreferences(this)
        launchpadPreferences = LaunchpadPreferences(this)
        healthLogPreferences = HealthLogPreferences(this)
        foodvisorPreferences = FoodvisorPreferences(this)
        obeliskPreferences = ObeliskPreferences(this)
        clairvoyancePreferences = ClairvoyancePreferences(this)
        questLogPreferences = QuestLogPreferences(this)
        keepRepository = KeepRepository(
            store = credentialStore,
            externalScope = applicationScope,
            onAuthStateChanged = { signedIn ->
                if (signedIn) {
                    KeepPeriodicSyncWorker.schedule(this)
                } else {
                    KeepPeriodicSyncWorker.cancel(this)
                }
            },
        )
        emulatorBridgeClient = EmulatorBridgeClient(scope = applicationScope).apply {
            setBleThrottleBytesPerSec(shutterbeamPreferences.load().bleThrottleBytesPerSec)
        }
        watchSyncDispatcher = WatchSyncDispatcher(
            context = this,
            emulatorBridgeClient = emulatorBridgeClient,
            syncIntervalProvider = { credentialStore.getWatchPreferences().syncIntervalSeconds },
            kittyChanceBpsProvider = { credentialStore.getWatchPreferences().kittyChanceBps },
            scrollSpeedPctProvider = { credentialStore.getWatchPreferences().scrollSpeedPct },
        )
        watchMessageProcessor = WatchMessageProcessor(
            repository = keepRepository,
            dispatcher = watchSyncDispatcher,
            backgroundScope = applicationScope,
        )

        pebbleCoreRouter = PebbleCoreRouter(
            scope = applicationScope,
            onWatchSessionStarted = {
                KeepSyncForegroundService.startWatchSession(this)
            },
            onAllWatchSessionsEnded = {
                KeepSyncForegroundService.scheduleSessionStop(this)
            },
        )
        keepebbleModule = KeepebbleModule(
            repository = keepRepository,
            processor = watchMessageProcessor,
            scope = applicationScope,
        )
        shutterbeamModule = ShutterbeamModule(
            context = this,
            prefs = shutterbeamPreferences,
            emulatorBridgeClient = emulatorBridgeClient,
            scope = applicationScope,
        )
        updateManager = UpdateManager(this)
        launchpadModule = LaunchpadModule(
            context = this,
            prefs = launchpadPreferences,
            updateManager = updateManager,
            scope = applicationScope,
        )
        healthLogModule = HealthLogModule(
            context = this,
            prefs = healthLogPreferences,
            scope = applicationScope,
        )
        foodvisorWidgetBridge = FoodvisorWidgetBridge(
            context = this,
            prefs = foodvisorPreferences,
            scope = applicationScope,
            geminiApiKeyProvider = { credentialStore.getQuestSourceToken(QuestLogModule.TOKEN_GEMINI) },
            onReadingCaptured = { reading, rawTokens, bitmapHash ->
                foodvisorModule.onWidgetReadingCaptured(reading, rawTokens, bitmapHash)
            },
        )
        foodvisorModule = FoodvisorModule(
            context = this,
            prefs = foodvisorPreferences,
            widgetBridge = foodvisorWidgetBridge,
            scope = applicationScope,
        )
        slidesOfTimeModule = SlidesOfTimeModule(
            context = this,
            foodvisorPrefs = foodvisorPreferences,
            foodvisorWidgetBridge = foodvisorWidgetBridge,
            healthLogPrefs = healthLogPreferences,
            healthLogUiStateProvider = { healthLogModule.uiState.value },
            scope = applicationScope,
        )
        foodvisorModule.onCaloriesUpdated = { slidesOfTimeModule.pushDataToWatchAsync() }
        healthLogModule.onHealthLogUpdated = { slidesOfTimeModule.pushDataToWatchAsync() }
        RxShutterAccessibilityService.onFoodvisorNodesCaptured = { nodes ->
            foodvisorModule.onJournalNodesCaptured(nodes)
        }
        foodvisorWidgetBridge.startIfBound()
        obeliskModule = ObeliskModule(
            context = this,
            prefs = obeliskPreferences,
            credentialStore = credentialStore,
            keepRepository = keepRepository,
            launchpadModule = launchpadModule,
            healthLogModule = healthLogModule,
            questLogPrefs = questLogPreferences,
            scope = applicationScope,
        )
        clairvoyanceModule = ClairvoyanceModule(
            context = this,
            prefs = clairvoyancePreferences,
            emulatorBridgeClient = emulatorBridgeClient,
            scope = applicationScope,
        )
        questLogModule = QuestLogModule(
            context = this,
            prefs = questLogPreferences,
            credentialStore = credentialStore,
            clairvoyanceModule = clairvoyanceModule,
            emulatorBridgeClient = emulatorBridgeClient,
            scope = applicationScope,
        )

        pebbleCoreRouter.registerModule(keepebbleModule)
        pebbleCoreRouter.registerModule(shutterbeamModule)
        pebbleCoreRouter.registerModule(launchpadModule)
        pebbleCoreRouter.registerModule(healthLogModule)
        pebbleCoreRouter.registerModule(foodvisorModule)
        pebbleCoreRouter.registerModule(obeliskModule)
        pebbleCoreRouter.registerModule(slidesOfTimeModule, showInDashboard = false)
        slidesOfTimeModule.startBridge()

        emulatorBridgeClient.attachProcessor(watchMessageProcessor)
        emulatorBridgeClient.attachRouter(pebbleCoreRouter)

        pebbleWatchdogPreferences = PebbleWatchdogPreferences(this)
        pebbleWatchdogManager = PebbleWatchdogManager(
            context = this,
            prefs = pebbleWatchdogPreferences,
            scope = applicationScope,
            onStatusChanged = { text ->
                if (pebbleWatchdogPreferences.loadConfig().enabled) {
                    KeepSyncForegroundService.refreshNotification(this, text)
                }
            },
        )

        if (keepRepository.isSignedIn()) {
            KeepPeriodicSyncWorker.schedule(this)
        }

        val watchdogEnabled = pebbleWatchdogManager.isEnabled()
        if (watchdogEnabled) {
            PebbleWatchdogWorker.schedule(this)
            KeepSyncForegroundService.startAlwaysOn(this)
            pebbleWatchdogManager.startMonitoring()
        } else if (keepRepository.isSignedIn() && credentialStore.getWatchPreferences().keepAliveServiceEnabled) {
            KeepSyncForegroundService.startAlwaysOn(this)
        }

        if (updateManager.uiState.value.autoCheckEnabled) {
            UpdateCheckWorker.schedule(this)
        }
    }

    companion object {
        private const val TAG = "RxDevPebbleCoreApp"
    }
}
