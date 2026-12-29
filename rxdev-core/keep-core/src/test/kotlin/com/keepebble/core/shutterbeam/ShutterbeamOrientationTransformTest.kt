package com.keepebble.core.shutterbeam

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShutterbeamOrientationTransformTest {

    @Test
    fun `OrientationHysteresis ignores unknown, enforces hysteresis and 250ms debounce`() {
        val filter = OrientationHysteresis(debounceMs = 250L)
        assertEquals(PhoneOrientation.PORTRAIT, filter.current)

        // Flat/unknown angle ignored
        assertNull(filter.onSensorAngle(-1, 0L))
        assertEquals(PhoneOrientation.PORTRAIT, filter.current)

        // 45° stays inside portrait deadband (no flap)
        assertNull(filter.onSensorAngle(45, 100L))
        assertNull(filter.onSensorAngle(45, 500L))
        assertEquals(PhoneOrientation.PORTRAIT, filter.current)

        // Enter LANDSCAPE_LEFT (270°): needs 250ms continuous hold
        assertNull(filter.onSensorAngle(270, 1000L))
        assertNull(filter.onSensorAngle(272, 1200L))
        assertEquals(PhoneOrientation.LANDSCAPE_LEFT, filter.onSensorAngle(268, 1250L))
        assertEquals(PhoneOrientation.LANDSCAPE_LEFT, filter.current)

        // Hysteresis keeps LANDSCAPE_LEFT at 315° (not yet <= 325->35? Wait 315 is between 300 and 325)
        assertNull(filter.onSensorAngle(315, 1500L))
        assertNull(filter.onSensorAngle(315, 2000L))
        assertEquals(PhoneOrientation.LANDSCAPE_LEFT, filter.current)

        // Return to PORTRAIT (350°) after debounce
        assertNull(filter.onSensorAngle(350, 2100L))
        assertEquals(PhoneOrientation.PORTRAIT, filter.onSensorAngle(5, 2360L))

        // Enter LANDSCAPE_RIGHT (90°)
        assertNull(filter.onSensorAngle(90, 3000L))
        assertEquals(PhoneOrientation.LANDSCAPE_RIGHT, filter.onSensorAngle(92, 3260L))

        // Direct flip LANDSCAPE_RIGHT -> LANDSCAPE_LEFT (270°)
        assertNull(filter.onSensorAngle(270, 4000L))
        assertEquals(PhoneOrientation.LANDSCAPE_LEFT, filter.onSensorAngle(265, 4260L))
    }

    private fun makeQuadBitmap(w: Int, h: Int): IntArray {
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = when {
                    y < h / 2 && x < w / 2 -> 0xFFFF0000.toInt() // Top-left: Red
                    y < h / 2 && x >= w / 2 -> 0xFF00FF00.toInt() // Top-right: Green
                    y >= h / 2 && x < w / 2 -> 0xFF0000FF.toInt() // Bottom-left: Blue
                    else -> 0xFFFFFF00.toInt() // Bottom-right: Yellow
                }
                px[y * w + x] = c
            }
        }
        return px
    }

    @Test
    fun `portrait upright keeps full height and exact quadrant orientation`() {
        val srcW = 100
        val srcH = 200
        val dstW = ShutterbeamProtocol.HALF_WIDTH
        val dstH = ShutterbeamProtocol.HALF_HEIGHT
        val src = makeQuadBitmap(srcW, srcH)
        val dst = IntArray(dstW * dstH)

        val plan = ShutterbeamOrientationTransform.computeSamplingPlan(
            srcW = srcW,
            srcH = srcH,
            targetW = dstW,
            targetH = dstH,
            cropTopFrac = 0f,
            cropBottomFrac = 1f,
            phoneOrientation = PhoneOrientation.PORTRAIT,
            displayRotationCw = 0,
        )
        assertEquals(0, plan.extraRotateCw)
        assertEquals(0, plan.dstBoxTop)
        assertEquals(dstH, plan.dstBoxH)

        ShutterbeamOrientationTransform.sampleArgbPixels(src, srcW, srcH, dst, dstW, dstH, plan)
        assertEquals(0xFFFF0000.toInt(), dst[0])
        assertEquals(0xFF00FF00.toInt(), dst[dstW - 1])
        assertEquals(0xFF0000FF.toInt(), dst[(dstH - 1) * dstW])
        assertEquals(0xFFFFFF00.toInt(), dst[dstH * dstW - 1])
    }

    @Test
    fun `portrait-locked camera with LANDSCAPE_LEFT rotates 270 CW and letterboxes to tile rows`() {
        val srcW = 100
        val srcH = 160
        val dstW = ShutterbeamProtocol.HALF_WIDTH
        val dstH = ShutterbeamProtocol.HALF_HEIGHT
        val src = makeQuadBitmap(srcW, srcH)
        val dst = IntArray(dstW * dstH)

        val plan = ShutterbeamOrientationTransform.computeSamplingPlan(
            srcW = srcW,
            srcH = srcH,
            targetW = dstW,
            targetH = dstH,
            cropTopFrac = 0f,
            cropBottomFrac = 1f,
            phoneOrientation = PhoneOrientation.LANDSCAPE_LEFT,
            displayRotationCw = 0,
        )
        assertEquals(270, plan.extraRotateCw)
        assertEquals(19, plan.dstBoxTop)
        assertEquals(76, plan.dstBoxH)
        assertTrue(plan.isLandscape)

        ShutterbeamOrientationTransform.sampleArgbPixels(src, srcW, srcH, dst, dstW, dstH, plan)
        // Top and bottom letterbox rows are pure black
        assertEquals(0xFF000000.toInt(), dst[0])
        assertEquals(0xFF000000.toInt(), dst[18 * dstW + 50])
        assertEquals(0xFF000000.toInt(), dst[95 * dstW + 50])
        assertEquals(0xFF000000.toInt(), dst[(dstH - 1) * dstW + dstW - 1])

        // 90° CCW (270° CW): TR->TL (Green), BR->TR (Yellow), TL->BL (Red), BL->BR (Blue)
        assertEquals(0xFF00FF00.toInt(), dst[19 * dstW])
        assertEquals(0xFFFFFF00.toInt(), dst[19 * dstW + dstW - 1])
        assertEquals(0xFFFF0000.toInt(), dst[94 * dstW])
        assertEquals(0xFF0000FF.toInt(), dst[94 * dstW + dstW - 1])
    }

    @Test
    fun `portrait-locked camera with LANDSCAPE_RIGHT rotates 90 CW and letterboxes to tile rows`() {
        val srcW = 100
        val srcH = 160
        val dstW = ShutterbeamProtocol.HALF_WIDTH
        val dstH = ShutterbeamProtocol.HALF_HEIGHT
        val src = makeQuadBitmap(srcW, srcH)
        val dst = IntArray(dstW * dstH)

        val plan = ShutterbeamOrientationTransform.computeSamplingPlan(
            srcW = srcW,
            srcH = srcH,
            targetW = dstW,
            targetH = dstH,
            cropTopFrac = 0f,
            cropBottomFrac = 1f,
            phoneOrientation = PhoneOrientation.LANDSCAPE_RIGHT,
            displayRotationCw = 0,
        )
        assertEquals(90, plan.extraRotateCw)
        assertEquals(19, plan.dstBoxTop)
        assertEquals(76, plan.dstBoxH)

        ShutterbeamOrientationTransform.sampleArgbPixels(src, srcW, srcH, dst, dstW, dstH, plan)
        // 90° CW: BL->TL (Blue), TL->TR (Red), BR->BL (Yellow), TR->BR (Green)
        assertEquals(0xFF0000FF.toInt(), dst[19 * dstW])
        assertEquals(0xFFFF0000.toInt(), dst[19 * dstW + dstW - 1])
        assertEquals(0xFFFFFF00.toInt(), dst[94 * dstW])
        assertEquals(0xFF00FF00.toInt(), dst[94 * dstW + dstW - 1])
    }

    @Test
    fun `display-rotated landscape capture avoids double rotation and flips crop margins by side`() {
        val srcW = 200
        val srcH = 100
        val dstW = ShutterbeamProtocol.EMERY_WIDTH
        val dstH = ShutterbeamProtocol.EMERY_HEIGHT

        // Case B1: ROTATION_90 (displayRotationCw = 270), earpiece on left -> cropTop trims left edge
        val planLeft = ShutterbeamOrientationTransform.computeSamplingPlan(
            srcW = srcW,
            srcH = srcH,
            targetW = dstW,
            targetH = dstH,
            cropTopFrac = 0.10f,
            cropBottomFrac = 0.80f,
            phoneOrientation = PhoneOrientation.LANDSCAPE_LEFT,
            displayRotationCw = ShutterbeamOrientationTransform.displayRotationToCwDegrees(1),
        )
        assertEquals(0, planLeft.extraRotateCw)
        assertEquals(38, planLeft.dstBoxTop)
        assertEquals(152, planLeft.dstBoxH)
        assertTrue(planLeft.srcLeft >= 20)
        assertTrue(planLeft.srcLeft + planLeft.srcSpanW <= 160)

        // Case B2: ROTATION_270 (displayRotationCw = 90), earpiece on right -> cropTop trims right edge
        val planRight = ShutterbeamOrientationTransform.computeSamplingPlan(
            srcW = srcW,
            srcH = srcH,
            targetW = dstW,
            targetH = dstH,
            cropTopFrac = 0.10f,
            cropBottomFrac = 0.80f,
            phoneOrientation = PhoneOrientation.LANDSCAPE_RIGHT,
            displayRotationCw = ShutterbeamOrientationTransform.displayRotationToCwDegrees(3),
        )
        assertEquals(0, planRight.extraRotateCw)
        assertEquals(38, planRight.dstBoxTop)
        assertEquals(152, planRight.dstBoxH)
        assertTrue(planRight.srcLeft >= 40)
        assertTrue(planRight.srcLeft + planRight.srcSpanW <= 180)
    }
}
