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
import com.keepebble.core.shutterbeam.PhoneOrientation
import com.keepebble.core.shutterbeam.ShutterbeamOrientationTransform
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

    suspend fun triggerToggleFlash(
        settings: ShutterbeamSettings,
        lastKnownFlashOn: Boolean,
    ): FlashToggleOutcome {
        if (settings.autoDetectShutter) {
            val root = runCatching { rootInActiveWindow }.getOrNull()
            if (root != null) {
                val directBtn = findFlashButtonNode(root)
                if (directBtn != null) {
                    val beforeState = parseFlashState(directBtn)
                    val desiredOn = when (beforeState) {
                        "on" -> false
                        "off", "auto" -> true
                        else -> !lastKnownFlashOn
                    }
                    if (clickOrTapNode(directBtn)) {
                        delay(220L)
                        return finishFlashToggleAfterTap(desiredOn)
                    }
                }

                // Fallback for cameras hiding Flash inside a safe quick-settings drawer (e.g. Pixel Camera v9+)
                val drawerBtn = findSafeQuickDrawerNode(root)
                if (drawerBtn != null && clickOrTapNode(drawerBtn)) {
                    delay(260L)
                    val drawerRoot = runCatching { rootInActiveWindow }.getOrNull()
                    if (drawerRoot != null) {
                        val subTarget = findFlashSubOption(drawerRoot, !lastKnownFlashOn)
                        if (subTarget != null && clickOrTapNode(subTarget)) {
                            delay(180L)
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            return if (!lastKnownFlashOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
                        }
                        val drawerFlash = findFlashButtonNode(drawerRoot)
                        if (drawerFlash != null) {
                            val beforeState = parseFlashState(drawerFlash)
                            val desiredOn = when (beforeState) {
                                "on" -> false
                                "off", "auto" -> true
                                else -> !lastKnownFlashOn
                            }
                            if (clickOrTapNode(drawerFlash)) {
                                delay(180L)
                                val outcome = finishFlashToggleAfterTap(desiredOn)
                                performGlobalAction(GLOBAL_ACTION_BACK)
                                return outcome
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
            if (performTap(fx * w, fy * h)) {
                delay(180L)
                return if (!lastKnownFlashOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
            }
        }
        return FlashToggleOutcome.UNAVAILABLE
    }

    private suspend fun finishFlashToggleAfterTap(desiredOn: Boolean): FlashToggleOutcome {
        val wantState = if (desiredOn) "on" else "off"
        var root = runCatching { rootInActiveWindow }.getOrNull()
        if (root != null) {
            val subOption = findFlashSubOption(root, desiredOn)
            if (subOption != null && clickOrTapNode(subOption)) {
                delay(160L)
                return if (desiredOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
            }
            val updatedBtn = findFlashButtonNode(root)
            if (updatedBtn != null) {
                var afterState = parseFlashState(updatedBtn)
                var extraTaps = 0
                while (afterState == "auto" && extraTaps < 2) {
                    extraTaps++
                    if (!clickOrTapNode(updatedBtn)) break
                    delay(180L)
                    root = runCatching { rootInActiveWindow }.getOrNull() ?: break
                    val nextBtn = findFlashButtonNode(root) ?: break
                    afterState = parseFlashState(nextBtn)
                    if (afterState == wantState) break
                }
                return when (afterState) {
                    "on" -> FlashToggleOutcome.TURNED_ON
                    "off" -> FlashToggleOutcome.TURNED_OFF
                    else -> if (desiredOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
                }
            }
        }
        return if (desiredOn) FlashToggleOutcome.TURNED_ON else FlashToggleOutcome.TURNED_OFF
    }

    private fun parseFlashState(node: AccessibilityNodeInfo): String? {
        val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.stateDescription?.toString()?.lowercase().orEmpty()
        } else {
            ""
        }
        val combined = listOf(
            node.contentDescription?.toString()?.lowercase().orEmpty(),
            node.text?.toString()?.lowercase().orEmpty(),
            stateDesc,
            node.viewIdResourceName?.lowercase().orEmpty(),
        ).joinToString(" ")
        return when {
            combined.contains("flash auto") || combined.contains("auto flash") ||
                Regex("""\bauto\b""").containsMatchIn(stateDesc) ||
                combined.contains("flash_auto") -> "auto"
            combined.contains("turn flash off") || combined.contains("flash off") ||
                combined.contains("flash_off") ||
                Regex("""\boff\b""").containsMatchIn(stateDesc) -> "off"
            combined.contains("turn flash on") || combined.contains("flash on") ||
                combined.contains("flash_on") ||
                Regex("""\bon\b""").containsMatchIn(stateDesc) -> "on"
            else -> null
        }
    }

    private fun nodeMatchesAny(node: AccessibilityNodeInfo, keywords: List<String>): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val text = node.text?.toString()?.lowercase().orEmpty()
        return keywords.any { kw -> viewId.contains(kw) || desc.contains(kw) || text.contains(kw) }
    }

    private fun findFlashButtonNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isClickable) {
            val excluded = nodeMatchesAny(root, SHUTTER_KEYWORDS) ||
                nodeMatchesAny(root, SWITCH_CAMERA_KEYWORDS) ||
                nodeMatchesAny(root, FLASH_EXCLUDE_KEYWORDS)
            if (!excluded && nodeMatchesAny(root, FLASH_KEYWORDS)) {
                return root
            }
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = findFlashButtonNode(child)
            if (hit != null) return hit
        }
        return null
    }

    private fun findSafeQuickDrawerNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isClickable) {
            val excluded = nodeMatchesAny(root, SHUTTER_KEYWORDS) ||
                nodeMatchesAny(root, SWITCH_CAMERA_KEYWORDS) ||
                nodeMatchesAny(root, FLASH_EXCLUDE_KEYWORDS)
            if (!excluded && nodeMatchesAny(root, QUICK_DRAWER_KEYWORDS)) {
                return root
            }
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = findSafeQuickDrawerNode(child)
            if (hit != null) return hit
        }
        return null
    }

    private fun hasSiblingWord(node: AccessibilityNodeInfo, targetWord: String): Boolean {
        val parent = node.parent ?: return false
        for (i in 0 until parent.childCount) {
            val sib = parent.getChild(i) ?: continue
            if (sib == node) continue
            val label = (sib.text?.toString().orEmpty() + " " + sib.contentDescription?.toString().orEmpty())
                .trim()
                .lowercase()
            if (label == targetWord || label.contains("flash $targetWord") || label.contains("turn flash $targetWord")) {
                return true
            }
        }
        return false
    }

    private fun findFlashSubOption(root: AccessibilityNodeInfo, wantOn: Boolean): AccessibilityNodeInfo? {
        val wantPhrase = if (wantOn) listOf("flash on", "turn flash on", "flash_on") else listOf("flash off", "turn flash off", "flash_off")
        val wantExact = if (wantOn) "on" else "off"
        val oppositeExact = if (wantOn) "off" else "on"

        if (root.isClickable) {
            val viewId = root.viewIdResourceName?.lowercase().orEmpty()
            val desc = root.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val text = root.text?.toString()?.trim()?.lowercase().orEmpty()
            if (wantPhrase.any { kw -> viewId.contains(kw) || desc.contains(kw) || text.contains(kw) }) {
                return root
            }
            if ((text == wantExact || desc == wantExact) && hasSiblingWord(root, oppositeExact)) {
                return root
            }
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = findFlashSubOption(child, wantOn)
            if (hit != null) return hit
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
        onPicked: (isLandscape: Boolean, xFrac: Float, yFrac: Float) -> Unit,
    ) {
        mainHandler.post {
            removeCalibrationOverlay()
            val wm = getSystemService(WindowManager::class.java) ?: return@post

            val overlay = FrameLayout(this).apply {
                setBackgroundColor(Color.argb(150, 26, 26, 26))
            }

            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#D64545")
                style = Paint.Style.STROKE
                strokeWidth = 5f
            }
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

            val banner = TextView(this).apply {
                text = bannerText
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#A52929"))
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(32, 36, 32, 36)
            }
            overlay.addView(
                banner,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP,
                ),
            )

            overlay.setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    val w = v.width.toFloat().coerceAtLeast(1f)
                    val h = v.height.toFloat().coerceAtLeast(1f)
                    val xFrac = (event.rawX / w).coerceIn(0.05f, 0.95f)
                    val yFrac = (event.rawY / h).coerceIn(0.05f, 0.95f)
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
