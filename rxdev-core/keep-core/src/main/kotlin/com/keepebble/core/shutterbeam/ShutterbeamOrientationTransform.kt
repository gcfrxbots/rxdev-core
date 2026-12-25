package com.keepebble.core.shutterbeam

/**
 * Physical phone orientation reported by Android's OrientationEventListener.
 */
enum class PhoneOrientation(val wireCode: UByte) {
    PORTRAIT(ShutterbeamProtocol.ORIENT_PORTRAIT),
    LANDSCAPE_LEFT(ShutterbeamProtocol.ORIENT_LANDSCAPE_LEFT),
    LANDSCAPE_RIGHT(ShutterbeamProtocol.ORIENT_LANDSCAPE_RIGHT),
    ;

    val isLandscape: Boolean
        get() = this != PORTRAIT
}

/**
 * Debounced hysteresis filter for raw OrientationEventListener angles (0..359 or -1 unknown).
 */
class OrientationHysteresis(
    private val debounceMs: Long = 250L,
) {
    var current: PhoneOrientation = PhoneOrientation.PORTRAIT
        private set

    private var pendingCandidate: PhoneOrientation? = null
    private var pendingSinceMs: Long = 0L

    fun onSensorAngle(angleDeg: Int, nowMs: Long): PhoneOrientation? {
        if (angleDeg < 0) {
            return null
        }
        val norm = ((angleDeg % 360) + 360) % 360
        val candidate = when (current) {
            PhoneOrientation.PORTRAIT -> when (norm) {
                in 60..120 -> PhoneOrientation.LANDSCAPE_RIGHT
                in 240..300 -> PhoneOrientation.LANDSCAPE_LEFT
                else -> PhoneOrientation.PORTRAIT
            }
            PhoneOrientation.LANDSCAPE_RIGHT -> when {
                norm <= 35 || norm >= 325 -> PhoneOrientation.PORTRAIT
                norm in 240..300 -> PhoneOrientation.LANDSCAPE_LEFT
                else -> PhoneOrientation.LANDSCAPE_RIGHT
            }
            PhoneOrientation.LANDSCAPE_LEFT -> when {
                norm <= 35 || norm >= 325 -> PhoneOrientation.PORTRAIT
                norm in 60..120 -> PhoneOrientation.LANDSCAPE_RIGHT
                else -> PhoneOrientation.LANDSCAPE_LEFT
            }
        }

        if (candidate == current) {
            pendingCandidate = null
            return null
        }

        if (candidate != pendingCandidate) {
            pendingCandidate = candidate
            pendingSinceMs = nowMs
            return null
        }

        if (nowMs - pendingSinceMs >= debounceMs) {
            current = candidate
            pendingCandidate = null
            return candidate
        }
        return null
    }

    fun reset(orientation: PhoneOrientation = PhoneOrientation.PORTRAIT) {
        current = orientation
        pendingCandidate = null
        pendingSinceMs = 0L
    }
}

/**
 * Computed crop, rotation, and destination letterbox geometry for Shutterbeam capture.
 *
 * [extraRotateCw] is the clockwise rotation to apply to the source crop so the watch
 * always displays an upright image (0, 90, or 270).
 */
data class SamplingPlan(
    val srcLeft: Int,
    val srcTop: Int,
    val srcSpanW: Int,
    val srcSpanH: Int,
    val extraRotateCw: Int,
    val dstBoxTop: Int,
    val dstBoxH: Int,
    val isLandscape: Boolean,
)

/**
 * Pure Kotlin orientation, rotation, and tile-aligned letterboxing math shared between
 * MediaProjection, Accessibility capture, and JVM unit tests.
 */
object ShutterbeamOrientationTransform {
    fun displayRotationToCwDegrees(surfaceRotation: Int): Int = when (surfaceRotation) {
        0 -> 0   // Surface.ROTATION_0
        1 -> 270 // Surface.ROTATION_90 (display rotated 90° CCW)
        2 -> 180 // Surface.ROTATION_180
        3 -> 90  // Surface.ROTATION_270 (display rotated 90° CW)
        else -> 0
    }

    fun computeSamplingPlan(
        srcW: Int,
        srcH: Int,
        targetW: Int,
        targetH: Int,
        cropTopFrac: Float,
        cropBottomFrac: Float,
        phoneOrientation: PhoneOrientation,
        displayRotationCw: Int,
    ): SamplingPlan {
        val safeSrcW = srcW.coerceAtLeast(16)
        val safeSrcH = srcH.coerceAtLeast(16)
        val safeTargetW = targetW.coerceAtLeast(1)
        val safeTargetH = targetH.coerceAtLeast(1)

        val isLandscape = phoneOrientation.isLandscape
        // Align landscape letterbox strictly to 19px tile rows:
        // half-res (114h): top=19, h=76 | hi-res (228h): top=38, h=152
        val dstBoxTop = if (isLandscape) safeTargetH / 6 else 0
        val dstBoxH = if (isLandscape) (safeTargetH * 4) / 6 else safeTargetH
        val boxAspect = safeTargetW.toFloat() / dstBoxH.toFloat().coerceAtLeast(1f)

        val desiredCw = when (phoneOrientation) {
            PhoneOrientation.PORTRAIT -> 0
            PhoneOrientation.LANDSCAPE_LEFT -> 270
            PhoneOrientation.LANDSCAPE_RIGHT -> 90
        }
        val normDisplayCw = ((displayRotationCw % 360) + 360) % 360
        var extraRotateCw = (desiredCw - normDisplayCw + 360) % 360
        if (extraRotateCw == 180) {
            extraRotateCw = 0
        }

        // Case B: OS display already rotated to landscape (srcW > srcH)
        if (isLandscape && safeSrcW > safeSrcH) {
            extraRotateCw = 0
            val rawX0: Int
            val rawX1: Int
            if (normDisplayCw == 270) {
                // ROTATION_90 (earpiece on left -> portrait top UI is now on the left)
                rawX0 = (safeSrcW * cropTopFrac).toInt().coerceIn(0, (safeSrcW - 16).coerceAtLeast(0))
                rawX1 = (safeSrcW * cropBottomFrac).toInt().coerceIn(rawX0 + 16, safeSrcW)
            } else {
                // ROTATION_270 (earpiece on right -> portrait top UI is now on the right)
                rawX0 = (safeSrcW * (1f - cropBottomFrac)).toInt().coerceIn(0, (safeSrcW - 16).coerceAtLeast(0))
                rawX1 = (safeSrcW * (1f - cropTopFrac)).toInt().coerceIn(rawX0 + 16, safeSrcW)
            }
            val availW = (rawX1 - rawX0).coerceAtLeast(16)
            val availH = safeSrcH
            val srcLeft: Int
            val srcTop: Int
            val spanW: Int
            val spanH: Int
            if (availW.toFloat() / availH.toFloat() > boxAspect) {
                val desiredW = (availH * boxAspect).toInt().coerceIn(16, availW)
                srcLeft = rawX0 + (availW - desiredW) / 2
                srcTop = 0
                spanW = desiredW
                spanH = availH
            } else {
                val desiredH = (availW / boxAspect).toInt().coerceIn(16, availH)
                srcLeft = rawX0
                srcTop = (availH - desiredH) / 2
                spanW = availW
                spanH = desiredH
            }
            return SamplingPlan(
                srcLeft = srcLeft,
                srcTop = srcTop,
                srcSpanW = spanW,
                srcSpanH = spanH,
                extraRotateCw = 0,
                dstBoxTop = dstBoxTop,
                dstBoxH = dstBoxH,
                isLandscape = true,
            )
        }

        // Case A: Portrait-locked camera window (srcW < srcH) rotated +-90 degrees
        if (extraRotateCw == 90 || extraRotateCw == 270) {
            val topPx = (safeSrcH * cropTopFrac).toInt().coerceIn(0, (safeSrcH - 16).coerceAtLeast(0))
            val botPx = (safeSrcH * cropBottomFrac).toInt().coerceIn(topPx + 16, safeSrcH)
            val cropH = (botPx - topPx).coerceAtLeast(16)
            val cropW = safeSrcW
            // After +-90° rotation: rotatedW = cropH, rotatedH = cropW
            val srcLeft: Int
            val srcTop: Int
            val spanW: Int
            val spanH: Int
            if (cropH.toFloat() > cropW.toFloat() * boxAspect) {
                val desiredH = (cropW * boxAspect).toInt().coerceIn(16, cropH)
                srcLeft = 0
                srcTop = topPx + (cropH - desiredH) / 2
                spanW = cropW
                spanH = desiredH
            } else {
                val desiredW = (cropH / boxAspect).toInt().coerceIn(16, cropW)
                srcLeft = (cropW - desiredW) / 2
                srcTop = topPx
                spanW = desiredW
                spanH = cropH
            }
            return SamplingPlan(
                srcLeft = srcLeft,
                srcTop = srcTop,
                srcSpanW = spanW,
                srcSpanH = spanH,
                extraRotateCw = extraRotateCw,
                dstBoxTop = dstBoxTop,
                dstBoxH = dstBoxH,
                isLandscape = isLandscape,
            )
        }

        // Standard upright portrait crop
        val topPx = (safeSrcH * cropTopFrac).toInt().coerceIn(0, (safeSrcH - 16).coerceAtLeast(0))
        val botPx = (safeSrcH * cropBottomFrac).toInt().coerceIn(topPx + 16, safeSrcH)
        val cropH = (botPx - topPx).coerceAtLeast(16)
        val desiredSrcW = (cropH * boxAspect).toInt().coerceIn(16, safeSrcW)
        val leftPx = ((safeSrcW - desiredSrcW) / 2).coerceAtLeast(0)
        return SamplingPlan(
            srcLeft = leftPx,
            srcTop = topPx,
            srcSpanW = desiredSrcW.coerceAtMost(safeSrcW - leftPx),
            srcSpanH = cropH,
            extraRotateCw = 0,
            dstBoxTop = dstBoxTop,
            dstBoxH = dstBoxH,
            isLandscape = isLandscape,
        )
    }

    /**
     * Pure Kotlin nearest-center sampler used by JVM unit tests to verify corner orientation
     * mapping matches the Android Matrix and ByteBuffer samplers.
     */
    fun sampleArgbPixels(
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        dstPixels: IntArray,
        targetW: Int,
        targetH: Int,
        plan: SamplingPlan,
    ) {
        val black = 0xFF000000.toInt()
        val boxEnd = (plan.dstBoxTop + plan.dstBoxH).coerceAtMost(targetH)
        for (y in 0 until plan.dstBoxTop.coerceAtMost(targetH)) {
            val rowOff = y * targetW
            for (x in 0 until targetW) dstPixels[rowOff + x] = black
        }
        for (y in boxEnd until targetH) {
            val rowOff = y * targetW
            for (x in 0 until targetW) dstPixels[rowOff + x] = black
        }

        val maxSrcX = (plan.srcLeft + plan.srcSpanW - 1).coerceIn(0, srcW - 1)
        val maxSrcY = (plan.srcTop + plan.srcSpanH - 1).coerceIn(0, srcH - 1)
        val minSrcX = plan.srcLeft.coerceIn(0, maxSrcX)
        val minSrcY = plan.srcTop.coerceIn(0, maxSrcY)
        val spanW = (maxSrcX - minSrcX).coerceAtLeast(0)
        val spanH = (maxSrcY - minSrcY).coerceAtLeast(0)

        for (dy in plan.dstBoxTop until boxEnd) {
            val v = if (plan.dstBoxH > 1) (dy - plan.dstBoxTop).toFloat() / (plan.dstBoxH - 1) else 0f
            val rowOff = dy * targetW
            for (dx in 0 until targetW) {
                val u = if (targetW > 1) dx.toFloat() / (targetW - 1) else 0f
                val sx: Int
                val sy: Int
                when (plan.extraRotateCw) {
                    270 -> {
                        // 90° CCW (Landscape-Left): watch top-left samples portrait top-right
                        sx = (maxSrcX - v * spanW).toInt().coerceIn(minSrcX, maxSrcX)
                        sy = (minSrcY + u * spanH).toInt().coerceIn(minSrcY, maxSrcY)
                    }
                    90 -> {
                        // 90° CW (Landscape-Right): watch top-left samples portrait bottom-left
                        sx = (minSrcX + v * spanW).toInt().coerceIn(minSrcX, maxSrcX)
                        sy = (maxSrcY - u * spanH).toInt().coerceIn(minSrcY, maxSrcY)
                    }
                    else -> {
                        sx = (minSrcX + u * spanW).toInt().coerceIn(minSrcX, maxSrcX)
                        sy = (minSrcY + v * spanH).toInt().coerceIn(minSrcY, maxSrcY)
                    }
                }
                dstPixels[rowOff + dx] = srcPixels[sy * srcW + sx]
            }
        }
    }
}
