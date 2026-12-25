package com.keepebble.companion.shutterbeam

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import com.keepebble.companion.clairvoyance.ClairvoyanceNavNotificationService
import com.keepebble.companion.clairvoyance.MapsNavigationTracker
import com.keepebble.core.clairvoyance.MapsNavigationParser
import com.keepebble.core.shutterbeam.FlashMode
import com.keepebble.core.shutterbeam.FlashNodeCandidate
import com.keepebble.core.shutterbeam.PhoneOrientation
import com.keepebble.core.shutterbeam.ShutterbeamFlashParser
import com.keepebble.core.shutterbeam.ShutterbeamOrientationTransform
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Accessibility service enabling zero-prompt screen capture (Android 11+ takeScreenshot),
 * screen wake + stock camera launching (including lockscreen secure camera), smart
 * shutter & front/back flip button detection, saved gesture tap fallback, and calibration.
 */
class RxShutterAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val screenshotExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var reusableBitmap: Bitmap? = null
    private var reusableCanvas: Canvas? = null
    private var reusablePixels: IntArray? = null
    private var reusableWidth: Int = 0
    private var reusableHeight: Int = 0
    private var calibrationView: View? = null
    @Volatile
    private var lastMapsScanAtMs: Long = 0L

    @Volatile
    var activeForegroundPackage: String? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        Log.i(TAG, "RxShutterAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val evtType = event.eventType
        val pkg = event.packageName?.toString()
        if (evtType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !pkg.isNullOrBlank()) {
            activeForegroundPackage = pkg
        }

        val activePkg = pkg ?: runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        if (activePkg != ClairvoyanceNavNotificationService.MAPS_PACKAGE) {
            return
        }

        when (evtType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> handleMapsClickEvent(event)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lastMapsScanAtMs = System.currentTimeMillis()
                inspectMapsWindowNow()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val now = System.currentTimeMillis()
                if (now - lastMapsScanAtMs >= MAPS_SCAN_INTERVAL_MS) {
                    lastMapsScanAtMs = now
                    inspectMapsWindowNow()
                }
            }
        }
    }

    fun inspectMapsWindowNow() {
        runCatching {
            val root = rootInActiveWindow ?: return
            if (root.packageName?.toString() != ClairvoyanceNavNotificationService.MAPS_PACKAGE) return
            inspectMapsRoot(root)
        }.onFailure { err ->
            Log.d(TAG, "Maps UI inspection skipped", err)
        }
    }

    private fun handleMapsClickEvent(event: AccessibilityEvent) {
        runCatching {
            val labels = ArrayList<String>(6)
            event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
            event.text.forEach { cs ->
                cs?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
            }
            var cur: AccessibilityNodeInfo? = event.source
            var depth = 0
            while (cur != null && depth < 3) {
                cur.viewIdResourceName?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
                cur.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
                cur.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
                cur = cur.parent
                depth++
            }
            val combined = labels.joinToString(" | ").lowercase()
            when {
                combined.contains("close navigation") ||
                    combined.contains("exit navigation") ||
                    combined.contains("close_navigation") ||
                    combined.contains("exit_navigation") -> {
                    MapsNavigationTracker.onMapsUiExitedNav()
                }
                labels.any { raw ->
                    val l = raw.lowercase()
                    l == "start" ||
                        l == "start navigation" ||
                        l.contains("start_navigation") ||
                        l.contains("directions_start")
                } -> {
                    MapsNavigationTracker.onMapsStartClicked()
                }
            }
        }
    }

    private fun extractNodeOrChildText(node: AccessibilityNodeInfo): String? {
        val directDesc = node.contentDescription?.toString()?.trim().orEmpty()
        if (directDesc.isNotEmpty()) return directDesc
        val directText = node.text?.toString()?.trim().orEmpty()
        if (directText.isNotEmpty()) return directText

        val subQueue = ArrayDeque<AccessibilityNodeInfo>()
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { subQueue.addLast(it) }
        }
        var inspected = 0
        while (subQueue.isNotEmpty() && inspected < 4) {
            val child = subQueue.removeFirst()
            inspected++
            val cText = child.text?.toString()?.trim().orEmpty()
            if (cText.isNotEmpty()) return cText
            val cDesc = child.contentDescription?.toString()?.trim().orEmpty()
            if (cDesc.isNotEmpty()) return cDesc
            for (i in 0 until child.childCount) {
                child.getChild(i)?.let { subQueue.addLast(it) }
            }
        }
        return null
    }

    private fun inspectMapsRoot(root: AccessibilityNodeInfo) {
        var hasActiveNavUi = false
        var hasRecenter = false
        var hasEtaText = false
        var hasStartOrDirectionsBtn = false
        var isExploreHomeIndicator = false

        var directionsDest: String? = null
        var explicitNavDest: String? = null
        var placeTitle: String? = null
        var placeAddress: String? = null

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAPS_MAX_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++

            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val textLower = text.lowercase()
            val descLower = desc.lowercase()

            if (viewId.contains("close_navigation") ||
                viewId.contains("exit_navigation") ||
                viewId.contains("navigation_exit") ||
                viewId.contains("nav_exit") ||
                viewId.contains("navigation_eta") ||
                viewId.contains("eta_container") ||
                viewId.contains("turn_card") ||
                viewId.contains("navigation_maneuver") ||
                textLower == "close navigation" ||
                textLower == "exit navigation" ||
                descLower == "close navigation" ||
                descLower == "exit navigation"
            ) {
                hasActiveNavUi = true
            }

            if (textLower == "re-center" || textLower == "recenter" ||
                descLower == "re-center" || descLower == "recenter"
            ) {
                hasRecenter = true
            }
            if (ETA_TEXT_REGEX.containsMatchIn(text) || ETA_TEXT_REGEX.containsMatchIn(desc)) {
                hasEtaText = true
            }

            if (textLower == "start" ||
                textLower == "start navigation" ||
                textLower == "directions" ||
                descLower == "start" ||
                descLower == "start navigation" ||
                descLower.startsWith("start navigation") ||
                descLower == "directions"
            ) {
                hasStartOrDirectionsBtn = true
            }

            if (textLower == "search here" ||
                descLower == "search here" ||
                (viewId.contains("explore") && (textLower == "explore" || descLower == "explore"))
            ) {
                isExploreHomeIndicator = true
            }

            val isOriginField = viewId.contains("startpoint") || viewId.contains("origin")
            val isManeuverOrCue = viewId.contains("maneuver") ||
                viewId.contains("turn") ||
                viewId.contains("cue") ||
                viewId.contains("step") ||
                viewId.contains("lane") ||
                viewId.contains("signpost") ||
                viewId.contains("road") ||
                viewId.contains("street") ||
                viewId.contains("banner")

            if (!isOriginField && !isManeuverOrCue) {
                if (viewId.contains("directions_endpoint") || viewId.contains("destination")) {
                    val cleaned = MapsNavigationParser.cleanUiDestinationText(extractNodeOrChildText(node))
                    if (cleaned != null) {
                        if (directionsDest == null) directionsDest = cleaned
                        if (explicitNavDest == null) explicitNavDest = cleaned
                    }
                }
                if (viewId.contains("trip_title") || viewId.contains("arrival_title")) {
                    val cleaned = MapsNavigationParser.cleanUiDestinationText(extractNodeOrChildText(node))
                    if (cleaned != null && explicitNavDest == null) {
                        explicitNavDest = cleaned
                    }
                }
                if (descLower.startsWith("destination ") ||
                    descLower.startsWith("destination:") ||
                    descLower.startsWith("navigating to ") ||
                    descLower.startsWith("arriving at ")
                ) {
                    val cleaned = MapsNavigationParser.cleanUiDestinationText(desc)
                    if (cleaned != null) {
                        if (directionsDest == null) directionsDest = cleaned
                        if (explicitNavDest == null) explicitNavDest = cleaned
                    }
                }
            }

            if (!hasActiveNavUi && !isManeuverOrCue && (
                    viewId.contains("place_title") ||
                        viewId.contains("search_omnibox_text_box") ||
                        (viewId.contains("title") && !viewId.contains("tab") && !viewId.contains("toolbar"))
                    )
            ) {
                val cleaned = MapsNavigationParser.cleanUiDestinationText(extractNodeOrChildText(node))
                if (cleaned != null && placeTitle == null) {
                    placeTitle = cleaned
                }
            }

            val rawAddr = text.ifEmpty { desc }
            if (placeAddress == null && rawAddr.length in 5..90) {
                if (viewId.contains("address") || STREET_ADDRESS_REGEX.matches(rawAddr)) {
                    val cleanedAddr = MapsNavigationParser.cleanUiDestinationText(rawAddr)
                    if (cleanedAddr != null) {
                        placeAddress = cleanedAddr
                    }
                }
            }

            if (depth < MAPS_MAX_DEPTH) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }

        if (hasRecenter && hasEtaText) {
            hasActiveNavUi = true
        }

        when {
            hasActiveNavUi -> {
                MapsNavigationTracker.onMapsUiActiveNav(
                    explicitDestName = explicitNavDest,
                    explicitDestAddress = placeAddress,
                )
            }
            !directionsDest.isNullOrBlank() -> {
                MapsNavigationTracker.onMapsUiDraft(
                    name = directionsDest,
                    address = placeAddress,
                    source = "ui_directions",
                )
            }
            hasStartOrDirectionsBtn && !placeTitle.isNullOrBlank() -> {
                MapsNavigationTracker.onMapsUiDraft(
                    name = placeTitle,
                    address = placeAddress,
                    source = "ui_place",
                )
            }
            !hasStartOrDirectionsBtn && isExploreHomeIndicator -> {
                MapsNavigationTracker.onMapsUiExitedNav()
            }
        }
    }

    override fun onInterrupt() {
        removeCalibrationOverlay()
    }

    override fun onDestroy() {
        removeCalibrationOverlay()
        screenshotExecutor.shutdownNow()
        reusableBitmap?.recycle()
        reusableBitmap = null
        reusableCanvas = null
        reusablePixels = null
        activeForegroundPackage = null
        instance = null
        _isConnected.value = false
        super.onDestroy()
    }

    fun isCameraInForeground(configuredPackage: String): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isInteractive) {
            return false
        }
        val windowPkg = runCatching { rootInActiveWindow?.packageName?.toString() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
        val pkg = (windowPkg ?: activeForegroundPackage).orEmpty().trim()
        if (pkg.isEmpty()) return false
        return matchesCameraPackage(pkg, configuredPackage)
    }

    fun launchCameraApp(cameraPackage: String) {
        wakeScreenAndLaunchCamera(this, cameraPackage)
    }

    /**
     * Closes an open system consent dialog (e.g., MediaProjection prompt) via GLOBAL_ACTION_BACK
     * without accepting it. Never clicks consent buttons or bypasses user confirmation.
     */
    fun dismissSystemDialogIfOpen(): Boolean {
        val windowPkg = runCatching { rootInActiveWindow?.packageName?.toString() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
        val pkg = (windowPkg ?: activeForegroundPackage).orEmpty().lowercase()
        if (pkg == "com.android.systemui" || pkg == packageName.lowercase()) {
            return performGlobalAction(GLOBAL_ACTION_BACK)
        }
        return false
    }

    suspend fun triggerShutter(settings: ShutterbeamSettings): Boolean {
        if (settings.autoDetectShutter) {
            val root = runCatching { rootInActiveWindow }.getOrNull()
            if (root != null) {
                val targetNode = findMatchingClickableNode(root, SHUTTER_KEYWORDS)
                if (targetNode != null && clickOrTapNode(targetNode)) {
                    return true
                }
            }
        }

        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(1f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(1f)
        val isLandscape = w > h
        val tapX = (if (isLandscape) settings.landscapeTapXFrac else settings.portraitTapXFrac) * w
        val tapY = (if (isLandscape) settings.landscapeTapYFrac else settings.portraitTapYFrac) * h
        return performTap(tapX, tapY)
    }

    suspend fun triggerSwitchCamera(settings: ShutterbeamSettings): Boolean {
        if (settings.autoDetectShutter) {
            val root = runCatching { rootInActiveWindow }.getOrNull()
            if (root != null) {
                val targetNode = findMatchingClickableNode(root, SWITCH_CAMERA_KEYWORDS)
                if (targetNode != null && clickOrTapNode(targetNode)) {
                    return true
                }
            }
        }

        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(1f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(1f)
        val isLandscape = w > h
        val tapX = (if (isLandscape) settings.switchLandscapeTapXFrac else settings.switchPortraitTapXFrac) * w
        val tapY = (if (isLandscape) settings.switchLandscapeTapYFrac else settings.switchPortraitTapYFrac) * h
        return performTap(tapX, tapY)
    }

    enum class FlashToggleOutcome {
        TURNED_ON,
        TURNED_OFF,
        UNAVAILABLE,
    }

    data class FlashToggleResult(
        val outcome: FlashToggleOutcome,
        val debugDetail: String,
    )

    suspend fun triggerToggleFlash(
        settings: ShutterbeamSettings,
        lastKnownFlashOn: Boolean,
    ): FlashToggleResult {
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
            ?: activeForegroundPackage
        val isHyperOs = ShutterbeamFlashParser.isXiaomiCamera(
            pkg = activePkg,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
        )
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val rowTolerancePx = (135f * density).toInt().coerceIn(180, 520)
        val sameRowTolerancePx = (28f * density).toInt().coerceIn(48, 120)

        val initialRoot = runCatching { rootInActiveWindow }.getOrNull()
        val preTapBounds = if (initialRoot != null) collectClickableBoundsKeys(initialRoot) else emptySet()

        if (settings.autoDetectShutter && initialRoot != null) {
            val directBtn = findFlashButtonNode(initialRoot)
            if (directBtn != null) {
                val rect = Rect()
                directBtn.getBoundsInScreen(rect)
                val labels = collectNodeLabels(directBtn)
                val beforeMode = ShutterbeamFlashParser.parseFlashMode(
                    labels = labels,
                    viewId = directBtn.viewIdResourceName.orEmpty(),
                )
                val desiredOn = ShutterbeamFlashParser.desiredFlashOn(beforeMode, lastKnownFlashOn)
                Log.d(TAG, "Flash btn found pkg=$activePkg hyperOs=$isHyperOs before=$beforeMode desiredOn=$desiredOn labels=$labels")
                if (clickOrTapNode(directBtn)) {
                    return finishFlashToggleAfterTap(
                        beforeMode = beforeMode,
                        desiredOn = desiredOn,
                        originX = rect.centerX(),
                        originY = rect.centerY(),
                        preTapBounds = preTapBounds,
                        rowTolerancePx = rowTolerancePx,
                        sameRowTolerancePx = sameRowTolerancePx,
                        isHyperOs = isHyperOs,
                        avoidCenterX = null,
                        allowCorrection = true,
                    )
                }
            }

            // Fallback for cameras hiding Flash inside a safe top-bar quick-settings drawer
            val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
            val drawerBtn = findSafeQuickDrawerNode(initialRoot, maxCenterY = (screenH * 0.22f).toInt())
            if (drawerBtn != null) {
                val drawerBounds = collectClickableBoundsKeys(initialRoot)
                if (clickOrTapNode(drawerBtn)) {
                    delay(260L)
                    val drawerRoot = runCatching { rootInActiveWindow }.getOrNull()
                    if (drawerRoot != null) {
                        val (cands, nodeMap) = collectClickableFlashCandidates(drawerRoot, drawerBounds)
                        val desiredOn = !lastKnownFlashOn
                        val traySel = ShutterbeamFlashParser.selectExpandedTray(
                            candidates = cands,
                            desiredOn = desiredOn,
                            originX = resources.displayMetrics.widthPixels / 2,
                            originY = (screenH * 0.14f).toInt(),
                            rowTolerancePx = rowTolerancePx,
                            sameRowTolerancePx = sameRowTolerancePx,
                            isXiaomiHyperOs = isHyperOs,
                        )
                        if (traySel != null) {
                            val node = nodeMap[traySel.target.id]
                            if (node != null && clickOrTapNode(node)) {
                                delay(220L)
                                performGlobalAction(GLOBAL_ACTION_BACK)
                                val detail = "drawer tray[${traySel.trayItems.size}] -> #${traySel.pickedIndex} (${traySel.source})"
                                return FlashToggleResult(
                                    outcome = if (desiredOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF,
                                    debugDetail = detail,
                                )
                            }
                        }
                        val drawerFlash = findFlashButtonNode(drawerRoot)
                        if (drawerFlash != null) {
                            val rect = Rect()
                            drawerFlash.getBoundsInScreen(rect)
                            val beforeMode = ShutterbeamFlashParser.parseFlashMode(
                                labels = collectNodeLabels(drawerFlash),
                                viewId = drawerFlash.viewIdResourceName.orEmpty(),
                            )
                            val targetOn = ShutterbeamFlashParser.desiredFlashOn(beforeMode, lastKnownFlashOn)
                            val preSubBounds = collectClickableBoundsKeys(drawerRoot)
                            if (clickOrTapNode(drawerFlash)) {
                                val res = finishFlashToggleAfterTap(
                                    beforeMode = beforeMode,
                                    desiredOn = targetOn,
                                    originX = rect.centerX(),
                                    originY = rect.centerY(),
                                    preTapBounds = preSubBounds,
                                    rowTolerancePx = rowTolerancePx,
                                    sameRowTolerancePx = sameRowTolerancePx,
                                    isHyperOs = isHyperOs,
                                    avoidCenterX = null,
                                    allowCorrection = true,
                                )
                                performGlobalAction(GLOBAL_ACTION_BACK)
                                return res
                            }
                        }
                    }
                    // No flash control inside drawer: immediately back out safely
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            }
        }

        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(1f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(1f)
        val isLandscape = w > h
        val fx = if (isLandscape) settings.flashLandscapeTapXFrac else settings.flashPortraitTapXFrac
        val fy = if (isLandscape) settings.flashLandscapeTapYFrac else settings.flashPortraitTapYFrac
        if (fx >= 0f && fy >= 0f) {
            val tapX = fx * w
            val tapY = fy * h
            val freshRoot = runCatching { rootInActiveWindow }.getOrNull()
            val preCalBounds = if (freshRoot != null) collectClickableBoundsKeys(freshRoot) else preTapBounds
            if (performTap(tapX, tapY)) {
                return finishFlashToggleAfterTap(
                    beforeMode = if (lastKnownFlashOn) FlashMode.ON else FlashMode.OFF,
                    desiredOn = !lastKnownFlashOn,
                    originX = tapX.toInt(),
                    originY = tapY.toInt(),
                    preTapBounds = preCalBounds,
                    rowTolerancePx = rowTolerancePx,
                    sameRowTolerancePx = sameRowTolerancePx,
                    isHyperOs = isHyperOs,
                    avoidCenterX = null,
                    allowCorrection = true,
                )
            }
        }
        return FlashToggleResult(FlashToggleOutcome.UNAVAILABLE, "no flash button matched")
    }

    private suspend fun finishFlashToggleAfterTap(
        beforeMode: FlashMode,
        desiredOn: Boolean,
        originX: Int,
        originY: Int,
        preTapBounds: Set<String>,
        rowTolerancePx: Int,
        sameRowTolerancePx: Int,
        isHyperOs: Boolean,
        avoidCenterX: Int?,
        allowCorrection: Boolean,
    ): FlashToggleResult {
        val wantMode = if (desiredOn) FlashMode.ON else FlashMode.OFF
        var sawExpandedTray = false

        // Phase 1: Poll for HyperOS / OEM expanded horizontal flash tray
        for (attempt in 0 until 3) {
            delay(180L)
            val root = runCatching { rootInActiveWindow }.getOrNull() ?: continue
            val (candidates, nodeMap) = collectClickableFlashCandidates(root, preTapBounds)
            val labeledCluster = ShutterbeamFlashParser.findExpandedTrayCluster(
                candidates = candidates,
                originY = originY,
                rowTolerancePx = rowTolerancePx,
                sameRowTolerancePx = sameRowTolerancePx,
            )
            if (labeledCluster.isNotEmpty()) {
                sawExpandedTray = true
            }

            val selection = ShutterbeamFlashParser.selectExpandedTray(
                candidates = candidates,
                desiredOn = desiredOn,
                originX = originX,
                originY = originY,
                rowTolerancePx = rowTolerancePx,
                sameRowTolerancePx = sameRowTolerancePx,
                isXiaomiHyperOs = isHyperOs,
                avoidCenterX = avoidCenterX,
            )
            if (selection != null) {
                val targetNode = nodeMap[selection.target.id]
                if (targetNode != null && clickOrTapNode(targetNode)) {
                    delay(260L)
                    val verifyRoot = runCatching { rootInActiveWindow }.getOrNull()
                    val verifiedBtn = verifyRoot?.let { findFlashButtonNode(it, originX, originY) }
                    val verifiedMode = verifiedBtn?.let {
                        ShutterbeamFlashParser.parseFlashMode(
                            labels = collectNodeLabels(it),
                            viewId = it.viewIdResourceName.orEmpty(),
                        )
                    } ?: FlashMode.UNKNOWN
                    val detail = "tray[${selection.trayItems.size}] -> #${selection.pickedIndex} (${selection.source}), verified=$verifiedMode"
                    Log.d(TAG, "Flash tray picked $detail labels=${selection.target.labels} desiredOn=$desiredOn")

                    // POST-TAP TORCH/AUTO SAFETY GUARD: never leave Flashlight/Torch or Auto active!
                    if (verifiedMode == FlashMode.TORCH || verifiedMode == FlashMode.AUTO) {
                        if (allowCorrection && verifiedBtn != null) {
                            Log.w(TAG, "Flash landed on $verifiedMode; running corrective recovery")
                            val reopenBounds = verifyRoot?.let { collectClickableBoundsKeys(it) } ?: preTapBounds
                            if (clickOrTapNode(verifiedBtn)) {
                                delay(220L)
                                val retryRes = finishFlashToggleAfterTap(
                                    beforeMode = verifiedMode,
                                    desiredOn = desiredOn,
                                    originX = originX,
                                    originY = originY,
                                    preTapBounds = reopenBounds,
                                    rowTolerancePx = rowTolerancePx,
                                    sameRowTolerancePx = sameRowTolerancePx,
                                    isHyperOs = isHyperOs,
                                    avoidCenterX = selection.target.centerX,
                                    allowCorrection = false,
                                )
                                return retryRes.copy(debugDetail = "retry($verifiedMode) -> ${retryRes.debugDetail}")
                            }
                        } else if (verifiedMode == FlashMode.TORCH && verifiedBtn != null) {
                            // Final safeguard: reopen and explicitly tap leftmost Off (index 0)
                            val reopenBounds = verifyRoot?.let { collectClickableBoundsKeys(it) } ?: preTapBounds
                            if (clickOrTapNode(verifiedBtn)) {
                                delay(220L)
                                val offRoot = runCatching { rootInActiveWindow }.getOrNull()
                                if (offRoot != null) {
                                    val (offCands, offMap) = collectClickableFlashCandidates(offRoot, reopenBounds)
                                    val offSel = ShutterbeamFlashParser.selectExpandedTray(
                                        candidates = offCands,
                                        desiredOn = false,
                                        originX = originX,
                                        originY = originY,
                                        rowTolerancePx = rowTolerancePx,
                                        sameRowTolerancePx = sameRowTolerancePx,
                                        isXiaomiHyperOs = isHyperOs,
                                    )
                                    val offNode = offSel?.let { offMap[it.target.id] }
                                    if (offNode != null && clickOrTapNode(offNode)) {
                                        return FlashToggleResult(FlashToggleOutcome.TURNED_OFF, "torch-kill -> #0 off")
                                    }
                                }
                            }
                            return FlashToggleResult(FlashToggleOutcome.UNAVAILABLE, "stuck on torch")
                        }
                    }

                    val outcome = when (verifiedMode) {
                        FlashMode.ON -> FlashToggleOutcome.TURNED_ON
                        FlashMode.OFF -> FlashToggleOutcome.TURNED_OFF
                        else -> if (desiredOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
                    }
                    return FlashToggleResult(outcome, detail)
                }
            }

            if (sawExpandedTray) {
                if (attempt == 2) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    return FlashToggleResult(FlashToggleOutcome.UNAVAILABLE, "tray open but no On/Off match")
                }
                continue
            }

            // Fast path on direct single-button cameras that immediately flip OFF <-> ON
            if (attempt == 0) {
                val directBtn = findFlashButtonNode(root, originX, originY)
                if (directBtn != null) {
                    val curMode = ShutterbeamFlashParser.parseFlashMode(
                        labels = collectNodeLabels(directBtn),
                        viewId = directBtn.viewIdResourceName.orEmpty(),
                    )
                    if (curMode == wantMode && curMode != beforeMode) {
                        val out = if (curMode == FlashMode.ON) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
                        return FlashToggleResult(out, "direct flip -> $curMode")
                    }
                }
            }
        }

        if (sawExpandedTray) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return FlashToggleResult(FlashToggleOutcome.UNAVAILABLE, "tray open timeout")
        }

        // Phase 2: Single-button cycling fallback (ONLY when no expanded tray appeared).
        // Loops past BOTH AUTO and TORCH to land strictly on ON or OFF.
        val initialCycleRoot = runCatching { rootInActiveWindow }.getOrNull()
        val initialCycleBtn = initialCycleRoot?.let { findFlashButtonNode(it, originX, originY) }
        if (initialCycleBtn != null) {
            var activeBtn: AccessibilityNodeInfo = initialCycleBtn
            var mode = ShutterbeamFlashParser.parseFlashMode(
                labels = collectNodeLabels(activeBtn),
                viewId = activeBtn.viewIdResourceName.orEmpty(),
            )
            var extraTaps = 0
            while (mode != wantMode && mode != FlashMode.UNKNOWN && extraTaps < 4) {
                extraTaps++
                if (!clickOrTapNode(activeBtn)) break
                delay(200L)
                val nextRoot = runCatching { rootInActiveWindow }.getOrNull() ?: break
                activeBtn = findFlashButtonNode(nextRoot, originX, originY) ?: break
                mode = ShutterbeamFlashParser.parseFlashMode(
                    labels = collectNodeLabels(activeBtn),
                    viewId = activeBtn.viewIdResourceName.orEmpty(),
                )
            }
            val outcome = when (mode) {
                FlashMode.ON -> FlashToggleOutcome.TURNED_ON
                FlashMode.OFF -> FlashToggleOutcome.TURNED_OFF
                FlashMode.AUTO, FlashMode.TORCH -> FlashToggleOutcome.UNAVAILABLE
                FlashMode.UNKNOWN -> if (desiredOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
            }
            return FlashToggleResult(outcome, "cycle($extraTaps) -> $mode")
        }

        return FlashToggleResult(
            outcome = if (desiredOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF,
            debugDetail = "blind tap",
        )
    }

    private fun collectNodeLabels(node: AccessibilityNodeInfo, maxDepth: Int = 3): List<String> {
        val out = ArrayList<String>(6)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(node to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 18) {
            val (cur, depth) = queue.removeFirst()
            visited++
            cur.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
            cur.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                cur.stateDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
            }
            if (depth < maxDepth) {
                for (i in 0 until cur.childCount) {
                    cur.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }
        return out
    }

    private fun collectClickableBoundsKeys(root: AccessibilityNodeInfo): Set<String> {
        val keys = HashSet<String>(48)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        val rect = Rect()
        var visited = 0
        while (queue.isNotEmpty() && visited < 260) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isClickable) {
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    keys.add("${rect.left},${rect.top},${rect.right},${rect.bottom}")
                }
            }
            if (depth < 16) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }
        return keys
    }

    private fun collectClickableFlashCandidates(
        root: AccessibilityNodeInfo,
        preTapBounds: Set<String>,
    ): Pair<List<FlashNodeCandidate>, Map<Int, AccessibilityNodeInfo>> {
        val candidates = ArrayList<FlashNodeCandidate>(40)
        val nodeMap = HashMap<Int, AccessibilityNodeInfo>(40)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        val rect = Rect()
        val pRect = Rect()
        var visited = 0
        var nextId = 1

        while (queue.isNotEmpty() && visited < 260) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isClickable) {
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty && rect.width() > 8 && rect.height() > 8) {
                    val viewId = node.viewIdResourceName.orEmpty()
                    val labels = collectNodeLabels(node, maxDepth = 3)
                    val parent = node.parent
                    val parentKey = if (parent != null) {
                        parent.getBoundsInScreen(pRect)
                        "${parent.viewIdResourceName.orEmpty()}@${pRect.left},${pRect.top},${pRect.right},${pRect.bottom}"
                    } else {
                        ""
                    }
                    val boundsKey = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
                    val id = nextId++
                    candidates.add(
                        FlashNodeCandidate(
                            id = id,
                            viewId = viewId,
                            labels = labels,
                            centerX = rect.centerX(),
                            centerY = rect.centerY(),
                            parentKey = parentKey,
                            isClickable = true,
                            isNewAfterTap = boundsKey !in preTapBounds,
                        ),
                    )
                    nodeMap[id] = node
                }
            }
            if (depth < 16) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }
        return candidates to nodeMap
    }

    private fun nodeMatchesAny(node: AccessibilityNodeInfo, keywords: List<String>): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val text = node.text?.toString()?.lowercase().orEmpty()
        return keywords.any { kw -> viewId.contains(kw) || desc.contains(kw) || text.contains(kw) }
    }

    private fun labelsMatchAny(labels: List<String>, viewId: String, keywords: List<String>): Boolean {
        val idLower = viewId.lowercase()
        if (keywords.any { kw -> idLower.contains(kw) }) return true
        for (lbl in labels) {
            val l = lbl.lowercase()
            if (keywords.any { kw -> l.contains(kw) }) return true
        }
        return false
    }

    private fun findFlashButtonNode(
        root: AccessibilityNodeInfo,
        preferNearX: Int = -1,
        preferNearY: Int = -1,
    ): AccessibilityNodeInfo? {
        val matches = ArrayList<Pair<AccessibilityNodeInfo, Rect>>(4)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < 260) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isClickable) {
                val viewId = node.viewIdResourceName.orEmpty()
                val labels = collectNodeLabels(node, maxDepth = 2)
                val excluded = labelsMatchAny(labels, viewId, SHUTTER_KEYWORDS) ||
                    labelsMatchAny(labels, viewId, SWITCH_CAMERA_KEYWORDS) ||
                    labelsMatchAny(labels, viewId, FLASH_EXCLUDE_KEYWORDS) ||
                    ShutterbeamFlashParser.isNonFlashCameraControl(labels, viewId)
                if (!excluded && labelsMatchAny(labels, viewId, FLASH_KEYWORDS)) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty && rect.width() > 8 && rect.height() > 8) {
                        matches.add(node to rect)
                    }
                }
            }
            if (depth < 16) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }

        if (matches.isEmpty()) return null
        if (preferNearX >= 0 && preferNearY >= 0) {
            return matches.minByOrNull { (_, r) ->
                abs(r.centerX() - preferNearX) + abs(r.centerY() - preferNearY)
            }?.first
        }
        return matches.minByOrNull { (_, r) -> r.centerY() }?.first
    }

    private fun findSafeQuickDrawerNode(
        root: AccessibilityNodeInfo,
        maxCenterY: Int,
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        val rect = Rect()
        var visited = 0
        while (queue.isNotEmpty() && visited < 240) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isClickable) {
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty && rect.centerY() <= maxCenterY) {
                    val viewId = node.viewIdResourceName.orEmpty()
                    val labels = collectNodeLabels(node, maxDepth = 2)
                    val excluded = labelsMatchAny(labels, viewId, SHUTTER_KEYWORDS) ||
                        labelsMatchAny(labels, viewId, SWITCH_CAMERA_KEYWORDS) ||
                        labelsMatchAny(labels, viewId, FLASH_EXCLUDE_KEYWORDS)
                    if (!excluded && labelsMatchAny(labels, viewId, QUICK_DRAWER_KEYWORDS)) {
                        return node
                    }
                }
            }
            if (depth < 16) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }
        return null
    }

    private suspend fun clickOrTapNode(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty && rect.width() > 8 && rect.height() > 8) {
            if (performTap(rect.exactCenterX(), rect.exactCenterY())) {
                return true
            }
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    suspend fun captureScreen(
        targetWidth: Int,
        targetHeight: Int,
        cropTopFrac: Float,
        cropBottomFrac: Float,
        phoneOrientation: PhoneOrientation = PhoneOrientation.PORTRAIT,
    ): IntArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }

        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    screenshotExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val hwBuffer = screenshot.hardwareBuffer
                            var hwBitmap: Bitmap? = null
                            var softCopy: Bitmap? = null
                            try {
                                hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                if (hwBitmap == null) {
                                    if (cont.isActive) cont.resume(null)
                                    return
                                }
                                softCopy = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                val pixels = if (softCopy != null) {
                                    cropAndScale(
                                        source = softCopy,
                                        targetWidth = targetWidth,
                                        targetHeight = targetHeight,
                                        cropTopFrac = cropTopFrac,
                                        cropBottomFrac = cropBottomFrac,
                                        phoneOrientation = phoneOrientation,
                                    )
                                } else {
                                    null
                                }
                                if (cont.isActive) cont.resume(pixels)
                            } catch (t: Throwable) {
                                Log.w(TAG, "Screenshot conversion failed", t)
                                if (cont.isActive) cont.resume(null)
                            } finally {
                                softCopy?.recycle()
                                hwBitmap?.recycle()
                                hwBuffer.close()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (errorCode != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                                Log.w(TAG, "takeScreenshot failed with errorCode=$errorCode")
                            }
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            } catch (t: Throwable) {
                Log.w(TAG, "takeScreenshot threw", t)
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showCalibrationOverlay(
        bannerText: String = "Tap the stock camera's Shutter button to save coordinates",
        showShutterReticle: Boolean = true,
        onPicked: (isLandscape: Boolean, xFrac: Float, yFrac: Float) -> Unit,
    ) {
        mainHandler.post {
            removeCalibrationOverlay()
            val wm = getSystemService(WindowManager::class.java) ?: return@post
            val density = resources.displayMetrics.density.coerceAtLeast(1f)

            val overlay = FrameLayout(this).apply {
                setBackgroundColor(Color.argb(120, 20, 20, 20))
            }

            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#D64545")
                style = Paint.Style.STROKE
                strokeWidth = 5f
            }
            if (showShutterReticle) {
                val gridView = object : View(this) {
                    override fun onDraw(canvas: Canvas) {
                        super.onDraw(canvas)
                        val cx = width / 2f
                        val cy = height * 0.85f
                        canvas.drawCircle(cx, cy, 42f, guidePaint)
                        canvas.drawLine(cx - 60f, cy, cx + 60f, cy, guidePaint)
                        canvas.drawLine(cx, cy - 60f, cx, cy + 60f, guidePaint)
                    }
                }
                overlay.addView(
                    gridView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }

            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(Color.parseColor("#D9A52929"))
                setStroke((2f * density).toInt().coerceAtLeast(2), Color.WHITE)
            }
            val banner = TextView(this).apply {
                text = bannerText
                setTextColor(Color.WHITE)
                background = pillBg
                textSize = 15f
                gravity = Gravity.CENTER
                val padH = (18f * density).toInt()
                val padV = (14f * density).toInt()
                setPadding(padH, padV, padH, padV)
            }
            val bannerLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ).apply {
                val marginH = (24f * density).toInt()
                setMargins(marginH, 0, marginH, 0)
            }
            overlay.addView(banner, bannerLp)

            overlay.setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    val w = v.width.toFloat().coerceAtLeast(1f)
                    val h = v.height.toFloat().coerceAtLeast(1f)
                    val xFrac = (event.rawX / w).coerceIn(0.02f, 0.98f)
                    val yFrac = (event.rawY / h).coerceIn(0.02f, 0.98f)
                    val isLandscape = w > h
                    removeCalibrationOverlay()
                    onPicked(isLandscape, xFrac, yFrac)
                }
                true
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            )
            runCatching {
                wm.addView(overlay, params)
                calibrationView = overlay
            }.onFailure { err ->
                Log.w(TAG, "Failed to add calibration overlay", err)
            }
        }
    }

    private fun removeCalibrationOverlay() {
        val view = calibrationView ?: return
        calibrationView = null
        val wm = getSystemService(WindowManager::class.java) ?: return
        runCatching { wm.removeView(view) }
    }

    private suspend fun performTap(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 40L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            mainHandler,
        )
        if (!dispatched && cont.isActive) {
            cont.resume(false)
        }
    }

    private fun findMatchingClickableNode(
        node: AccessibilityNodeInfo,
        keywords: List<String>,
    ): AccessibilityNodeInfo? {
        if (node.isClickable) {
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val matches = keywords.any { kw ->
                viewId.contains(kw) || desc.contains(kw) || text.contains(kw)
            }
            if (matches) return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findMatchingClickableNode(child, keywords)
            if (hit != null) return hit
        }
        return null
    }

    @Synchronized
    private fun cropAndScale(
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        cropTopFrac: Float,
        cropBottomFrac: Float,
        phoneOrientation: PhoneOrientation,
    ): IntArray {
        var bmp = reusableBitmap
        if (bmp == null || reusableWidth != targetWidth || reusableHeight != targetHeight) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            reusableBitmap = bmp
            reusableCanvas = Canvas(bmp)
            reusableWidth = targetWidth
            reusableHeight = targetHeight
        }

        val dm = getSystemService(DisplayManager::class.java)
        val surfaceRotation = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val displayRotCw = ShutterbeamOrientationTransform.displayRotationToCwDegrees(surfaceRotation)
        val plan = ShutterbeamOrientationTransform.computeSamplingPlan(
            srcW = source.width,
            srcH = source.height,
            targetW = targetWidth,
            targetH = targetHeight,
            cropTopFrac = cropTopFrac,
            cropBottomFrac = cropBottomFrac,
            phoneOrientation = phoneOrientation,
            displayRotationCw = displayRotCw,
        )

        val canvas = reusableCanvas
        if (canvas != null) {
            canvas.drawColor(Color.BLACK)
            canvas.save()
            canvas.clipRect(0, plan.dstBoxTop, targetWidth, plan.dstBoxTop + plan.dstBoxH)
            val matrix = Matrix()
            val cropCx = plan.srcLeft + plan.srcSpanW / 2f
            val cropCy = plan.srcTop + plan.srcSpanH / 2f
            val rotSrcW = if (plan.extraRotateCw == 90 || plan.extraRotateCw == 270) {
                plan.srcSpanH.toFloat()
            } else {
                plan.srcSpanW.toFloat()
            }
            val rotSrcH = if (plan.extraRotateCw == 90 || plan.extraRotateCw == 270) {
                plan.srcSpanW.toFloat()
            } else {
                plan.srcSpanH.toFloat()
            }
            matrix.setTranslate(-cropCx, -cropCy)
            if (plan.extraRotateCw != 0) {
                matrix.postRotate(plan.extraRotateCw.toFloat())
            }
            matrix.postScale(targetWidth / rotSrcW.coerceAtLeast(1f), plan.dstBoxH / rotSrcH.coerceAtLeast(1f))
            matrix.postTranslate(targetWidth / 2f, plan.dstBoxTop + plan.dstBoxH / 2f)
            canvas.drawBitmap(source, matrix, SMOOTH_PAINT)
            canvas.restore()
        }

        val needed = targetWidth * targetHeight
        var out = reusablePixels
        if (out == null || out.size != needed) {
            out = IntArray(needed)
            reusablePixels = out
        }
        bmp.getPixels(out, 0, targetWidth, 0, 0, targetWidth, targetHeight)
        return out
    }

    companion object {
        private const val TAG = "RxShutterA11y"
        private const val MAPS_SCAN_INTERVAL_MS = 350L
        private const val MAPS_MAX_NODES = 180
        private const val MAPS_MAX_DEPTH = 14
        private val ETA_TEXT_REGEX = Regex("""\b\d+\s*(min|mins|hr|hrs|h)\b""", RegexOption.IGNORE_CASE)
        private val STREET_ADDRESS_REGEX = Regex("""^\d{1,6}\s+[A-Za-z].+""")
        private val SMOOTH_PAINT = Paint(Paint.FILTER_BITMAP_FLAG)

        private val COMMON_CAMERA_PACKAGES = listOf(
            "com.google.android.GoogleCamera",
            "com.sec.android.app.camera",
            "com.oplus.camera",
            "com.oneplus.camera",
            "com.motorola.camera3",
            "com.motorola.cameraone",
            "com.nothing.camera",
            "com.sonyericsson.android.camera",
            "com.asus.camera",
            "com.huawei.camera",
            "app.grapheneos.camera",
            "com.android.camera",
            "com.android.camera2",
            "com.miui.camera",
            "net.sourceforge.opencamera",
        )

        private val SHUTTER_KEYWORDS = listOf(
            "shutter_button",
            "camera_shutter_button",
            "normal_center_button",
            "shutter",
            "capture_button",
            "btn_shutter",
            "photo_button",
            "take_photo",
            "take picture",
            "camera_shutter",
        )

        private val SWITCH_CAMERA_KEYWORDS = listOf(
            "camera_switch_button",
            "switch_camera_button",
            "switch_camera_btn",
            "v9_camera_picker",
            "camera_picker",
            "switch_camera",
            "flip_camera",
            "front_back",
            "camera_switch",
            "toggle_camera",
            "switch to front",
            "switch to back",
            "switch to rear",
            "front camera",
            "rear camera",
            "rotate camera",
            "selfie",
        )

        private val FLASH_KEYWORDS = listOf(
            "flash_button",
            "btn_flash",
            "camera_flash",
            "flash_mode",
            "flash_toggle",
            "top_flash",
            "quick_setting_flash",
            "ic_flash",
            "flash off",
            "flash on",
            "flash auto",
            "auto flash",
            "turn flash on",
            "turn flash off",
            "flash",
        )

        private val FLASH_EXCLUDE_KEYWORDS = listOf(
            "gallery",
            "thumbnail",
            "video",
            "record",
        )

        private val QUICK_DRAWER_KEYWORDS = listOf(
            "options_menu_button",
            "quick_settings_toggle",
            "open camera settings",
            "more settings",
            "photo settings",
            "more features",
            "more options",
            "top_config_extra",
        )

        @Volatile
        var instance: RxShutterAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun matchesCameraPackage(pkg: String, configuredPackage: String): Boolean {
            if (pkg.isBlank()) return false
            val configured = configuredPackage.trim()
            if (configured.isNotEmpty() && pkg.equals(configured, ignoreCase = true)) return true
            if (COMMON_CAMERA_PACKAGES.any { it.equals(pkg, ignoreCase = true) }) return true
            val lower = pkg.lowercase()
            return lower.contains(".camera") || lower.endsWith("camera")
        }

        fun resolveDefaultCameraPackage(context: Context): String? {
            val pm = context.packageManager
            val resolved = runCatching {
                pm.resolveActivity(
                    Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
                )?.activityInfo?.packageName
            }.getOrNull()
            if (!resolved.isNullOrBlank() &&
                resolved != "android" &&
                !resolved.contains("resolver", ignoreCase = true)
            ) {
                return resolved
            }
            for (pkg in COMMON_CAMERA_PACKAGES) {
                if (runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)) {
                    return pkg
                }
            }
            return null
        }

        @Suppress("DEPRECATION")
        fun wakeScreenAndLaunchCamera(context: Context, cameraPackage: String): Boolean {
            val appCtx = context.applicationContext
            val launchCtx: Context = instance ?: appCtx
            runCatching {
                val pm = appCtx.getSystemService(PowerManager::class.java)
                if (pm != null) {
                    val wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                            PowerManager.ACQUIRE_CAUSES_WAKEUP or
                            PowerManager.ON_AFTER_RELEASE,
                        "RxDevPebbleCore:ShutterbeamWake",
                    )
                    wl.acquire(3500L)
                }
            }.onFailure { err ->
                Log.w(TAG, "WakeLock acquisition failed", err)
            }

            val km = appCtx.getSystemService(KeyguardManager::class.java)
            if (km != null && km.isKeyguardLocked) {
                val secureIntent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                }
                val startedSecure = runCatching {
                    launchCtx.startActivity(secureIntent)
                    true
                }.getOrDefault(false)
                if (startedSecure) return true
            }

            return launchCameraPackage(launchCtx, cameraPackage)
        }

        fun launchCameraPackage(context: Context, cameraPackage: String): Boolean {
            val pm = context.packageManager
            val configured = cameraPackage.trim()
            val targetPkg = configured.takeIf { it.isNotEmpty() } ?: resolveDefaultCameraPackage(context)
            if (!targetPkg.isNullOrBlank()) {
                val explicit = pm.getLaunchIntentForPackage(targetPkg)
                    ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP) }
                if (explicit != null) {
                    val launched = runCatching {
                        context.startActivity(explicit)
                        true
                    }.getOrDefault(false)
                    if (launched) return true
                }
            }
            // If user-configured package wasn't installed, fall back to device's auto-detected camera
            if (configured.isNotEmpty()) {
                val autoPkg = resolveDefaultCameraPackage(context)
                if (!autoPkg.isNullOrBlank() && !autoPkg.equals(configured, ignoreCase = true)) {
                    val autoIntent = pm.getLaunchIntentForPackage(autoPkg)
                        ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP) }
                    if (autoIntent != null) {
                        val launched = runCatching {
                            context.startActivity(autoIntent)
                            true
                        }.getOrDefault(false)
                        if (launched) return true
                    }
                }
            }
            val fallback = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching {
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }
}
