package com.keepebble.companion.core

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.OrientationEventListener
import com.keepebble.companion.pebble.EmulatorBridgeClient
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.companion.shutterbeam.MediaProjectionPromptActivity
import com.keepebble.companion.shutterbeam.RxShutterAccessibilityService
import com.keepebble.companion.shutterbeam.ShutterbeamMediaProjectionService
import com.keepebble.companion.shutterbeam.ShutterbeamPreferences
import com.keepebble.companion.shutterbeam.ShutterbeamSettings
import com.keepebble.core.shutterbeam.OrientationHysteresis
import com.keepebble.core.shutterbeam.PhoneOrientation
import com.keepebble.core.shutterbeam.ShutterbeamFrameEncoder
import com.keepebble.core.shutterbeam.ShutterbeamProtocol
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class ShutterbeamUiState(
    val settings: ShutterbeamSettings = ShutterbeamSettings(),
    val streaming: Boolean = false,
    val fps: Float = 0f,
    val lastFrameBytes: Int = 0,
    val lastDirtyTiles: Int = 0,
    val shutterCount: Int = 0,
    val captureSourceLabel: String = "Standby",
    val lastStatusNote: String? = null,
)

/**
 * Shutterbeam module hosted inside RxDev Pebble Core.
 * Wakes the phone, launches the stock camera app, streams live viewfinder frames
 * (using PAL8/PAL4/256-color compression), pauses with a "Camera Closed" watch screen
 * when the camera closes, and triggers shutter + front/back camera flips.
 */
class ShutterbeamModule(
    context: Context,
    private val prefs: ShutterbeamPreferences,
    private val emulatorBridgeClient: EmulatorBridgeClient?,
    private val scope: CoroutineScope,
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val encoder = ShutterbeamFrameEncoder()
    private val orientationHysteresis = OrientationHysteresis(debounceMs = 250L)
    private val sendMutex = Mutex()

    private var streamJob: Job? = null
    private var orientationListener: OrientationEventListener? = null
    @Volatile
    private var activeWatch: WatchIdentifier? = null
    @Volatile
    private var currentOrientation: PhoneOrientation = PhoneOrientation.PORTRAIT
    @Volatile
    private var lastKnownFlashOn: Boolean = false
    @Volatile
    private var pendingShutterAbortId: Long = 0L
    @Volatile
    private var shutterPauseUntilMs: Long = 0L
    @Volatile
    private var cameraLaunchGraceUntilMs: Long = 0L
    @Volatile
    private var cameraClosedNotified: Boolean = false
    @Volatile
    private var projectionPromptDismissedForCameraSession: Boolean = false
    @Volatile
    private var projectionPromptRequestedForCameraSession: Boolean = false

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = ShutterbeamProtocol.WATCHAPP_UUID

    private val _uiState = MutableStateFlow(ShutterbeamUiState(settings = prefs.load()))
    val uiState: StateFlow<ShutterbeamUiState> = _uiState.asStateFlow()

    private val _summaryFlow = MutableStateFlow(buildSummary(_uiState.value))
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    init {
        scope.launch {
            combine(
                uiState,
                RxShutterAccessibilityService.isConnected,
                ShutterbeamMediaProjectionService.isRunning,
            ) { st, _, _ ->
                buildSummary(st)
            }.collect { summary ->
                _summaryFlow.value = summary
            }
        }
    }

    override fun isReadyForWatch(): Boolean = prefs.load().enabled

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        if (!isReadyForWatch()) return
        activeWatch = watch
        val st = prefs.load()
        cameraLaunchGraceUntilMs = System.currentTimeMillis() + CAMERA_LAUNCH_GRACE_MS
        cameraClosedNotified = false
        projectionPromptDismissedForCameraSession = false
        projectionPromptRequestedForCameraSession = false
        RxShutterAccessibilityService.wakeScreenAndLaunchCamera(appContext, st.cameraPackage)
        startStreamingLoop(watch)
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        stopStreamingLoop()
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        val current = prefs.load()
        if (!current.enabled) return
        if (watch != null) {
            activeWatch = watch
        }

        val msgType = data.getUInt(ShutterbeamProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        when (msgType) {
            ShutterbeamProtocol.MSG_W2P_START -> {
                data.getUInt(ShutterbeamProtocol.KEY_PRESET)?.toInt()?.let { watchPreset ->
                    updateSettings { it.copy(preset = watchPreset.coerceIn(0, 3)) }
                }
                val latest = prefs.load()
                cameraLaunchGraceUntilMs = System.currentTimeMillis() + CAMERA_LAUNCH_GRACE_MS
                cameraClosedNotified = false
                projectionPromptDismissedForCameraSession = false
                projectionPromptRequestedForCameraSession = false
                RxShutterAccessibilityService.wakeScreenAndLaunchCamera(appContext, latest.cameraPackage)
                encoder.reset()
                startStreamingLoop(watch ?: activeWatch)
            }

            ShutterbeamProtocol.MSG_W2P_SET_PRESET -> {
                val presetVal = data.getUInt(ShutterbeamProtocol.KEY_PRESET)?.toInt() ?: return
                updateSettings { it.copy(preset = presetVal.coerceIn(0, 3)) }
                encoder.reset()
            }

            ShutterbeamProtocol.MSG_W2P_SHUTTER -> {
                val timerSec = data.getUInt(ShutterbeamProtocol.KEY_TIMER_SEC)?.toInt() ?: 0
                handleShutterRequest(timerSec, watch ?: activeWatch)
            }

            ShutterbeamProtocol.MSG_W2P_SWITCH_CAMERA -> {
                handleSwitchCameraRequest(watch ?: activeWatch)
            }

            ShutterbeamProtocol.MSG_W2P_TOGGLE_FLASH -> {
                handleToggleFlashRequest(watch ?: activeWatch)
            }

            ShutterbeamProtocol.MSG_W2P_STOP -> {
                stopStreamingLoop()
            }
        }
    }

    fun updateSettings(transform: (ShutterbeamSettings) -> ShutterbeamSettings) {
        val next = prefs.update(transform)
        encoder.reset()
        _uiState.update { it.copy(settings = next) }
        if (next.bleThrottleBytesPerSec != emulatorBridgeClient?.bleThrottleBytesPerSec?.value) {
            emulatorBridgeClient?.setBleThrottleBytesPerSec(next.bleThrottleBytesPerSec)
        }
    }

    fun testLaunchCamera(): Boolean {
        val pkg = prefs.load().cameraPackage
        cameraLaunchGraceUntilMs = System.currentTimeMillis() + CAMERA_LAUNCH_GRACE_MS
        cameraClosedNotified = false
        return RxShutterAccessibilityService.wakeScreenAndLaunchCamera(appContext, pkg)
    }

    fun triggerShutterFromPhone(): Job = scope.launch {
        handleShutterRequest(timerSec = 0, targetWatch = activeWatch)
    }

    fun triggerToggleFlashFromPhone(): Job = scope.launch {
        handleToggleFlashRequest(targetWatch = activeWatch)
    }

    suspend fun launchWatchapp(): Boolean {
        if (emulatorBridgeClient?.isEnabled == true) {
            return emulatorBridgeClient.connectedWatchName.value != null
        }
        val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return false
        return try {
            val res = sender.startAppOnTheWatch(watchappUuid, null)
            res != null && res.values.any { it is TransmissionResult.Success }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to launch Shutterbeam on watch", t)
            false
        } finally {
            runCatching { sender.close() }
        }
    }

    private fun isCameraOpen(settings: ShutterbeamSettings): Boolean {
        if (MediaProjectionPromptActivity.isShowing.value ||
            System.currentTimeMillis() - MediaProjectionPromptActivity.lastPromptClosedMs < PROMPT_GRACE_MS
        ) {
            return true
        }
        if (System.currentTimeMillis() < cameraLaunchGraceUntilMs) {
            return true
        }
        val a11y = RxShutterAccessibilityService.instance ?: return true
        return a11y.isCameraInForeground(settings.cameraPackage)
    }

    private fun startOrientationListener(targetWatch: WatchIdentifier?) {
        mainHandler.post {
            stopOrientationListenerOnMain()
            orientationHysteresis.reset(PhoneOrientation.PORTRAIT)
            currentOrientation = PhoneOrientation.PORTRAIT
            val listener = object : OrientationEventListener(appContext) {
                override fun onOrientationChanged(orientation: Int) {
                    val committed = orientationHysteresis.onSensorAngle(orientation, System.currentTimeMillis())
                        ?: return
                    currentOrientation = committed
                    pendingShutterAbortId++
                    encoder.reset()
                    scope.launch(Dispatchers.Default) {
                        sendOrientation(committed, targetWatch ?: activeWatch)
                    }
                }
            }
            if (listener.canDetectOrientation()) {
                listener.enable()
                orientationListener = listener
            }
        }
    }

    private fun stopOrientationListener() {
        mainHandler.post { stopOrientationListenerOnMain() }
    }

    private fun stopOrientationListenerOnMain() {
        runCatching { orientationListener?.disable() }
        orientationListener = null
    }

    private fun startStreamingLoop(targetWatch: WatchIdentifier?) {
        if (streamJob?.isActive == true) {
            return
        }
        startOrientationListener(targetWatch)
        streamJob = scope.launch(Dispatchers.Default) {
            _uiState.update { it.copy(streaming = true, lastStatusNote = "Streaming active") }
            encoder.reset()

            var stillHalfFrames = 0
            var wasHiResAdaptive = false
            var lastTickMs = System.currentTimeMillis()
            var smoothedFps = 0f
            val initialThrottle = prefs.load().bleThrottleBytesPerSec
            var measuredBps = when {
                emulatorBridgeClient?.isEnabled == true && initialThrottle > 0 -> initialThrottle.toFloat()
                emulatorBridgeClient?.isEnabled == true -> 24_000f
                else -> 9_500f
            }
            var persistentSender: DefaultPebbleSender? = null

            try {
                while (isActive && prefs.load().enabled) {
                    val now = System.currentTimeMillis()
                    if (now < shutterPauseUntilMs) {
                        delay(35L)
                        continue
                    }

                    val settings = prefs.load()

                    if (!isCameraOpen(settings)) {
                        if (!cameraClosedNotified) {
                            cameraClosedNotified = true
                            projectionPromptDismissedForCameraSession = false
                            projectionPromptRequestedForCameraSession = false
                            encoder.reset()
                            smoothedFps = 0f
                            sendStatus(
                                status = ShutterbeamProtocol.STATUS_CAMERA_CLOSED,
                                message = "Camera Closed",
                                targetWatch = targetWatch,
                            )
                            _uiState.update {
                                it.copy(
                                    fps = 0f,
                                    captureSourceLabel = "Camera Closed",
                                    lastStatusNote = "Camera closed on phone — press SELECT on watch to reopen",
                                )
                            }
                        }
                        delay(250L)
                        continue
                    }

                    if (cameraClosedNotified) {
                        cameraClosedNotified = false
                        projectionPromptDismissedForCameraSession = false
                        projectionPromptRequestedForCameraSession = false
                        encoder.reset()
                    }

                    val a11yService = RxShutterAccessibilityService.instance
                    val readyToPrompt = if (a11yService != null) {
                        a11yService.isCameraInForeground(settings.cameraPackage)
                    } else {
                        System.currentTimeMillis() >= cameraLaunchGraceUntilMs - 2000L
                    }
                    val km = appContext.getSystemService(KeyguardManager::class.java)
                    val deviceLocked = km?.isKeyguardLocked == true
                    if (settings.autoPromptHighFps &&
                        !ShutterbeamMediaProjectionService.isRunning.value &&
                        !projectionPromptRequestedForCameraSession &&
                        !projectionPromptDismissedForCameraSession &&
                        !MediaProjectionPromptActivity.isShowing.value &&
                        readyToPrompt &&
                        !deviceLocked
                    ) {
                        projectionPromptRequestedForCameraSession = true
                        MediaProjectionPromptActivity.onDismissedCallback = {
                            projectionPromptDismissedForCameraSession = true
                        }
                        if (MediaProjectionPromptActivity.launch(appContext)) {
                            _uiState.update {
                                it.copy(
                                    captureSourceLabel = "Waiting for High-FPS prompt",
                                    lastStatusNote = "Approve High-FPS or dismiss/press Shutter for standard capture",
                                )
                            }
                            sendStatus(
                                status = ShutterbeamProtocol.STATUS_STARTING,
                                message = "Approve High-FPS?",
                                targetWatch = targetWatch,
                            )
                        }
                    }

                    if (MediaProjectionPromptActivity.isShowing.value) {
                        delay(120L)
                        continue
                    }

                    val preset = settings.preset.toUByte()
                    val gray2Bit = (preset == ShutterbeamProtocol.PRESET_TURBO_GRAY)
                    val hiRes = when (preset) {
                        ShutterbeamProtocol.PRESET_MAX_DETAIL -> true
                        ShutterbeamProtocol.PRESET_ADAPTIVE_CRISP -> wasHiResAdaptive
                        else -> false
                    }
                    val color256 = !hiRes && !gray2Bit
                    val targetW = if (hiRes) ShutterbeamProtocol.EMERY_WIDTH else ShutterbeamProtocol.HALF_WIDTH
                    val targetH = if (hiRes) ShutterbeamProtocol.EMERY_HEIGHT else ShutterbeamProtocol.HALF_HEIGHT

                    val frameOrientation = currentOrientation
                    val (pixels, sourceName) = captureNextPixels(settings, targetW, targetH, frameOrientation)
                    if (pixels == null) {
                        val a11yReady = RxShutterAccessibilityService.isConnected.value
                        val projReady = ShutterbeamMediaProjectionService.isRunning.value
                        if (!a11yReady && !projReady) {
                            sendStatus(
                                status = ShutterbeamProtocol.STATUS_SETUP_REQUIRED,
                                message = "Enable Accessibility in Core",
                                targetWatch = targetWatch,
                            )
                            _uiState.update {
                                it.copy(
                                    captureSourceLabel = "Accessibility required",
                                    lastStatusNote = "Enable RxDev Shutterbeam Accessibility service",
                                )
                            }
                            delay(800L)
                        } else {
                            delay(35L)
                        }
                        continue
                    }

                    val projectionActive = ShutterbeamMediaProjectionService.isRunning.value
                    val targetFps = if (projectionActive) {
                        when (preset) {
                            ShutterbeamProtocol.PRESET_TURBO_GRAY -> 5.0f
                            ShutterbeamProtocol.PRESET_SMOOTH_COLOR -> 4.2f
                            ShutterbeamProtocol.PRESET_MAX_DETAIL -> 3.2f
                            else -> 3.6f
                        }
                    } else {
                        when (preset) {
                            ShutterbeamProtocol.PRESET_TURBO_GRAY -> 5.0f
                            ShutterbeamProtocol.PRESET_SMOOTH_COLOR -> 4.2f
                            ShutterbeamProtocol.PRESET_MAX_DETAIL -> 3.3f
                            else -> 4.0f
                        }
                    }
                    val budgetCeiling = if (projectionActive) 4600 else 3200
                    val budgetFloor = if (projectionActive) 1300 else 1100
                    val dynamicBudget = (measuredBps / targetFps).toInt().coerceIn(budgetFloor, budgetCeiling)

                    val encoded = encoder.encodeFrame(
                        argbPixels = pixels,
                        width = targetW,
                        height = targetH,
                        hiRes = hiRes,
                        grayscale2Bit = gray2Bit,
                        color256 = color256,
                        sharpen = !gray2Bit,
                        maxFrameBytes = dynamicBudget,
                    )

                    if (preset == ShutterbeamProtocol.PRESET_ADAPTIVE_CRISP) {
                        val promoteThreshold = if (projectionActive) 4 else 2
                        val promoteFrames = if (projectionActive) 2 else 4
                        if (!wasHiResAdaptive) {
                            if (encoded.dirtyTileCount <= promoteThreshold && !encoded.hasPendingDirtyTiles) {
                                stillHalfFrames++
                                if (stillHalfFrames >= promoteFrames) {
                                    wasHiResAdaptive = true
                                    stillHalfFrames = 0
                                }
                            } else {
                                stillHalfFrames = 0
                            }
                        } else if (encoded.dirtyTileCount > 12) {
                            wasHiResAdaptive = false
                            stillHalfFrames = 0
                        }
                    } else {
                        wasHiResAdaptive = false
                        stillHalfFrames = 0
                    }

                    if (encoded.chunks.isEmpty()) {
                        _uiState.update { it.copy(captureSourceLabel = sourceName, fps = smoothedFps * 0.9f) }
                        delay(45L)
                        continue
                    }

                    val abortSnapshot = pendingShutterAbortId
                    var sentOk = true
                    val txStartMs = System.currentTimeMillis()
                    sendMutex.withLock {
                        val useBridge = emulatorBridgeClient?.isEnabled == true
                        val sender = if (useBridge) {
                            null
                        } else {
                            persistentSender ?: runCatching { DefaultPebbleSender(appContext) }.getOrNull()
                                ?.also { persistentSender = it }
                        }
                        for (chunk in encoded.chunks) {
                            if (!isActive || abortSnapshot != pendingShutterAbortId) {
                                sentOk = false
                                break
                            }
                            var wireFlags = if (settings.keepBacklightOn) {
                                chunk.flags or ShutterbeamProtocol.FLAG_KEEP_BACKLIGHT
                            } else {
                                chunk.flags
                            }
                            if (frameOrientation.isLandscape) {
                                wireFlags = wireFlags or ShutterbeamProtocol.FLAG_LANDSCAPE
                            }
                            val dict: PebbleDictionary = mapOf(
                                ShutterbeamProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(
                                    ShutterbeamProtocol.MSG_P2W_TILE_CHUNK,
                                ),
                                ShutterbeamProtocol.KEY_FRAME_ID to PebbleDictionaryItem.UInt16(encoded.frameId),
                                ShutterbeamProtocol.KEY_FLAGS to PebbleDictionaryItem.UInt8(wireFlags),
                                ShutterbeamProtocol.KEY_TILE_DATA to PebbleDictionaryItem.Bytes(chunk.data),
                            )
                            if (!sendDict(sender, dict, targetWatch)) {
                                sentOk = false
                                if (!useBridge) {
                                    runCatching { persistentSender?.close() }
                                    persistentSender = null
                                }
                                break
                            }
                        }
                    }

                    if (sentOk) {
                        val afterMs = System.currentTimeMillis()
                        val txDt = (afterMs - txStartMs).coerceAtLeast(10L)
                        if (encoded.totalBytes >= 400) {
                            val sampleBps = (encoded.totalBytes * 1000f) / txDt.toFloat()
                            measuredBps = (measuredBps * 0.7f + sampleBps * 0.3f).coerceIn(4_000f, 40_000f)
                        }
                        val dt = (afterMs - lastTickMs).coerceAtLeast(1L)
                        lastTickMs = afterMs
                        val instFps = 1000f / dt.toFloat()
                        smoothedFps = if (smoothedFps == 0f) instFps else (smoothedFps * 0.65f + instFps * 0.35f)
                        _uiState.update {
                            it.copy(
                                fps = smoothedFps,
                                lastFrameBytes = encoded.totalBytes,
                                lastDirtyTiles = encoded.dirtyTileCount,
                                captureSourceLabel = sourceName,
                                lastStatusNote = null,
                            )
                        }
                    } else {
                        delay(80L)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Shutterbeam stream error", t)
                _uiState.update { it.copy(lastStatusNote = t.message) }
            } finally {
                stopOrientationListener()
                runCatching { persistentSender?.close() }
                persistentSender = null
                _uiState.update { it.copy(streaming = false, fps = 0f, captureSourceLabel = "Standby") }
            }
        }
    }

    private fun stopStreamingLoop() {
        stopOrientationListener()
        streamJob?.cancel()
        streamJob = null
        cameraClosedNotified = false
        projectionPromptDismissedForCameraSession = false
        projectionPromptRequestedForCameraSession = false
        _uiState.update { it.copy(streaming = false, fps = 0f, captureSourceLabel = "Standby") }
    }

    private suspend fun captureNextPixels(
        settings: ShutterbeamSettings,
        targetW: Int,
        targetH: Int,
        phoneOrientation: PhoneOrientation,
    ): Pair<IntArray?, String> {
        val projection = ShutterbeamMediaProjectionService.instance
        if (projection != null && ShutterbeamMediaProjectionService.isRunning.value) {
            val px = projection.captureLatestPixels(
                targetW,
                targetH,
                settings.cropTopFrac,
                settings.cropBottomFrac,
                phoneOrientation,
            )
            if (px != null) return px to "High-FPS Projection"
        }
        val a11y = RxShutterAccessibilityService.instance
        if (a11y != null) {
            val px = a11y.captureScreen(
                targetW,
                targetH,
                settings.cropTopFrac,
                settings.cropBottomFrac,
                phoneOrientation,
            )
            if (px != null) return px to "Accessibility Capture"
        }
        return null to "Capture unavailable"
    }

    private suspend fun handleShutterRequest(timerSec: Int, targetWatch: WatchIdentifier?) {
        pendingShutterAbortId++
        shutterPauseUntilMs = System.currentTimeMillis() + 450L

        if (timerSec > 0) {
            delay((timerSec * 1000L).coerceAtMost(10_000L))
        }

        val settings = prefs.load()
        val a11y = RxShutterAccessibilityService.instance
        if (MediaProjectionPromptActivity.isShowing.value ||
            System.currentTimeMillis() - MediaProjectionPromptActivity.lastPromptClosedMs < 250L
        ) {
            projectionPromptDismissedForCameraSession = true
            projectionPromptRequestedForCameraSession = true
            MediaProjectionPromptActivity.dismissIfShowing(a11y)
            delay(260L)
            if (a11y != null && !a11y.isCameraInForeground(settings.cameraPackage)) {
                RxShutterAccessibilityService.launchCameraPackage(appContext, settings.cameraPackage)
                delay(280L)
            }
        }

        val triggered = a11y?.triggerShutter(settings) ?: false

        _uiState.update {
            it.copy(
                shutterCount = if (triggered) it.shutterCount + 1 else it.shutterCount,
                lastStatusNote = if (triggered) "Shutter triggered!" else "Enable Accessibility to tap shutter",
            )
        }

        sendStatus(
            status = if (triggered) ShutterbeamProtocol.STATUS_SNAPPED else ShutterbeamProtocol.STATUS_SETUP_REQUIRED,
            message = if (triggered) "Snap!" else "Enable Accessibility",
            opcode = ShutterbeamProtocol.MSG_P2W_SHUTTER_ACK,
            targetWatch = targetWatch,
        )
    }

    private suspend fun handleSwitchCameraRequest(targetWatch: WatchIdentifier?) {
        pendingShutterAbortId++
        shutterPauseUntilMs = System.currentTimeMillis() + 450L

        val settings = prefs.load()
        val switched = RxShutterAccessibilityService.instance?.triggerSwitchCamera(settings) ?: false
        encoder.reset()

        _uiState.update {
            it.copy(
                lastStatusNote = if (switched) "Switched front/back camera" else "Flip button not found — tap Calibrate Flip",
            )
        }

        sendStatus(
            status = if (switched) ShutterbeamProtocol.STATUS_STREAMING else ShutterbeamProtocol.STATUS_SETUP_REQUIRED,
            message = if (switched) "Camera switched" else "Flip btn not found",
            targetWatch = targetWatch,
        )
    }

    private suspend fun handleToggleFlashRequest(targetWatch: WatchIdentifier?) {
        pendingShutterAbortId++
        shutterPauseUntilMs = System.currentTimeMillis() + 3200L

        val settings = prefs.load()
        val a11y = RxShutterAccessibilityService.instance
        if (a11y == null) {
            shutterPauseUntilMs = System.currentTimeMillis() + 200L
            _uiState.update { it.copy(lastStatusNote = "Enable Accessibility to toggle flash") }
            sendFlashState(
                stateCode = ShutterbeamProtocol.FLASH_STATE_UNAVAILABLE,
                message = "Enable Accessibility",
                targetWatch = targetWatch,
            )
            return
        }

        val res = a11y.triggerToggleFlash(settings, lastKnownFlashOn)
        shutterPauseUntilMs = System.currentTimeMillis() + 250L
        encoder.reset()

        val (wireState, note) = when (res.outcome) {
            RxShutterAccessibilityService.FlashToggleOutcome.TURNED_ON -> {
                lastKnownFlashOn = true
                ShutterbeamProtocol.FLASH_STATE_ON to "Flash ON · ${res.debugDetail}"
            }
            RxShutterAccessibilityService.FlashToggleOutcome.TURNED_OFF -> {
                lastKnownFlashOn = false
                ShutterbeamProtocol.FLASH_STATE_OFF to "Flash OFF · ${res.debugDetail}"
            }
            RxShutterAccessibilityService.FlashToggleOutcome.UNAVAILABLE -> {
                ShutterbeamProtocol.FLASH_STATE_UNAVAILABLE to "Flash btn not found · ${res.debugDetail}"
            }
        }
        _uiState.update { it.copy(lastStatusNote = note) }
        sendFlashState(
            stateCode = wireState,
            message = if (wireState == ShutterbeamProtocol.FLASH_STATE_UNAVAILABLE) "Flash btn not found" else null,
            targetWatch = targetWatch,
        )
    }

    private suspend fun sendOrientation(
        orientation: PhoneOrientation,
        targetWatch: WatchIdentifier?,
    ) {
        val dict: PebbleDictionary = mapOf(
            ShutterbeamProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(
                ShutterbeamProtocol.MSG_P2W_ORIENTATION,
            ),
            ShutterbeamProtocol.KEY_STATUS to PebbleDictionaryItem.UInt8(orientation.wireCode),
        )
        sendMutex.withLock {
            withSender { sender ->
                sendDict(sender, dict, targetWatch)
            }
        }
    }

    private suspend fun sendFlashState(
        stateCode: UByte,
        message: String?,
        targetWatch: WatchIdentifier?,
    ) {
        val dict: PebbleDictionary = buildMap {
            put(ShutterbeamProtocol.KEY_MSG_TYPE, PebbleDictionaryItem.UInt8(ShutterbeamProtocol.MSG_P2W_FLASH_STATE))
            put(ShutterbeamProtocol.KEY_STATUS, PebbleDictionaryItem.UInt8(stateCode))
            if (!message.isNullOrBlank()) {
                put(ShutterbeamProtocol.KEY_TEXT, PebbleDictionaryItem.Text(message.take(40)))
            }
        }
        sendMutex.withLock {
            withSender { sender ->
                sendDict(sender, dict, targetWatch)
            }
        }
    }

    private suspend fun sendStatus(
        status: UByte,
        message: String?,
        opcode: UByte = ShutterbeamProtocol.MSG_P2W_STATUS,
        targetWatch: WatchIdentifier? = null,
    ) {
        val dict: PebbleDictionary = buildMap {
            put(ShutterbeamProtocol.KEY_MSG_TYPE, PebbleDictionaryItem.UInt8(opcode))
            put(ShutterbeamProtocol.KEY_STATUS, PebbleDictionaryItem.UInt8(status))
            if (!message.isNullOrBlank()) {
                put(ShutterbeamProtocol.KEY_TEXT, PebbleDictionaryItem.Text(message.take(40)))
            }
        }
        sendMutex.withLock {
            withSender { sender ->
                sendDict(sender, dict, targetWatch)
            }
        }
    }

    private suspend inline fun withSender(block: (DefaultPebbleSender?) -> Unit) {
        if (emulatorBridgeClient?.isEnabled == true) {
            block(null)
        } else {
            val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return
            try {
                block(sender)
            } finally {
                runCatching { sender.close() }
            }
        }
    }

    private suspend fun sendDict(
        sender: DefaultPebbleSender?,
        data: PebbleDictionary,
        targetWatch: WatchIdentifier?,
    ): Boolean {
        if (emulatorBridgeClient?.isEnabled == true) {
            return emulatorBridgeClient.sendDictionary(watchappUuid, data)
        }
        val realSender = sender ?: return false
        val watches = targetWatch?.let { listOf(it) }
        return try {
            val res = realSender.sendDataToPebble(watchappUuid, data, watches)
            res != null && res.values.any { it is TransmissionResult.Success }
        } catch (t: Throwable) {
            Log.w(TAG, "Shutterbeam AppMessage send failed", t)
            false
        }
    }

    private fun buildSummary(state: ShutterbeamUiState): PebbleModuleSummary {
        val settings = state.settings
        val captureReady = RxShutterAccessibilityService.isConnected.value ||
            ShutterbeamMediaProjectionService.isRunning.value

        val (status, label) = when {
            !settings.enabled -> ModuleStatus.PAUSED to "Paused"
            state.captureSourceLabel == "Camera Closed" && state.streaming -> ModuleStatus.PAUSED to "Camera Closed"
            state.streaming -> ModuleStatus.SYNCING to "Streaming"
            !captureReady -> ModuleStatus.SETUP_REQUIRED to "Setup Required"
            else -> ModuleStatus.ACTIVE to "Active"
        }

        val metric = when {
            !settings.enabled -> "Watch routing paused in Core"
            state.captureSourceLabel == "Camera Closed" && state.streaming -> "Camera closed on phone · SELECT on watch to reopen"
            state.streaming && state.fps > 0.05f ->
                "${"%.1f".format(state.fps)} FPS · ${state.lastFrameBytes} B · ${state.captureSourceLabel}"
            !captureReady -> "Enable Accessibility Service for auto camera & shutter"
            else -> "Ready · ${ShutterbeamProtocol.presetLabel(settings.preset.toUByte())}"
        }

        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "Shutterbeam",
            subtitle = "Live Camera Viewfinder & Shutter",
            watchappUuid = watchappUuid,
            status = status,
            statusLabel = label,
            detailMetric = metric,
            isEnabled = settings.enabled,
            isPlaceholder = false,
        )
    }

    companion object {
        const val MODULE_ID = "shutterbeam"
        private const val TAG = "ShutterbeamModule"
        private const val CAMERA_LAUNCH_GRACE_MS = 3000L
        private const val PROMPT_GRACE_MS = 1500L
    }
}
