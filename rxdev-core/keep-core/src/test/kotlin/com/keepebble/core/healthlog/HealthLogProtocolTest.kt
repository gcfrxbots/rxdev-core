package com.keepebble.core.healthlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class HealthLogProtocolTest {

    @Test
    fun uuidMatchesWatchappManifest() {
        assertEquals(
            UUID.fromString("c38e6254-bf71-4d0e-9a92-5b2e7d1f6005"),
            HealthLogProtocol.WATCHAPP_UUID,
        )
    }

    @Test
    fun clampHelpersSnapToSupportedBounds() {
        assertEquals(3, HealthLogProtocol.clampWindowHours(1))
        assertEquals(6, HealthLogProtocol.clampWindowHours(5))
        assertEquals(12, HealthLogProtocol.clampWindowHours(9))
        assertEquals(24, HealthLogProtocol.clampWindowHours(48))
        assertEquals(HealthLogProtocol.WINDOW_7D_HRS, HealthLogProtocol.clampWindowHours(168))
        assertEquals("7d", HealthLogProtocol.windowLabel(168))
        assertEquals("6h", HealthLogProtocol.windowLabel(6))

        assertEquals(0, HealthLogProtocol.clampRestingHrOverride(0))
        assertEquals(45, HealthLogProtocol.clampRestingHrOverride(30))
        assertEquals(95, HealthLogProtocol.clampRestingHrOverride(120))
        assertEquals(62, HealthLogProtocol.clampRestingHrOverride(62))

        assertEquals(0, HealthLogProtocol.clampBaselineRmssdOverride(0))
        assertEquals(20, HealthLogProtocol.clampBaselineRmssdOverride(8))
        assertEquals(100, HealthLogProtocol.clampBaselineRmssdOverride(150))
        assertEquals(54, HealthLogProtocol.clampBaselineRmssdOverride(54))

        assertEquals(15, HealthLogProtocol.clampCooldownMin(5))
        assertEquals(30, HealthLogProtocol.clampCooldownMin(25))
        assertEquals(60, HealthLogProtocol.clampCooldownMin(90))

        assertEquals(HealthLogProtocol.SENSITIVITY_BALANCED, HealthLogProtocol.clampSensitivity(9))
    }

    @Test
    fun stressScoreIncreasesWhenHrvDropsOrStationaryHrRises() {
        val relaxed = HealthLogProtocol.computeStressScore(
            rmssdMs = 60,
            hrBpm = 58,
            restingHr = 60,
            baselineRmssd = 45,
        )
        val baseline = HealthLogProtocol.computeStressScore(
            rmssdMs = 45,
            hrBpm = 62,
            restingHr = 60,
            baselineRmssd = 45,
        )
        val elevatedHr = HealthLogProtocol.computeStressScore(
            rmssdMs = 45,
            hrBpm = 84,
            restingHr = 60,
            baselineRmssd = 45,
        )
        val lowHrvAndHighHr = HealthLogProtocol.computeStressScore(
            rmssdMs = 18,
            hrBpm = 88,
            restingHr = 60,
            baselineRmssd = 45,
        )

        assertTrue("Relaxed ($relaxed) < baseline ($baseline)", relaxed < baseline)
        assertTrue("Baseline ($baseline) < elevatedHr ($elevatedHr)", baseline < elevatedHr)
        assertTrue("ElevatedHr ($elevatedHr) < lowHrvAndHighHr ($lowHrvAndHighHr)", elevatedHr < lowHrvAndHighHr)
        assertTrue(lowHrvAndHighHr in 1..100)
    }

    @Test
    fun sensitivityScalesStressScoreMonotonically() {
        val calm = HealthLogProtocol.computeStressScore(30, 76, 60, 45, HealthLogProtocol.SENSITIVITY_CALM)
        val balanced = HealthLogProtocol.computeStressScore(30, 76, 60, 45, HealthLogProtocol.SENSITIVITY_BALANCED)
        val sensitive = HealthLogProtocol.computeStressScore(30, 76, 60, 45, HealthLogProtocol.SENSITIVITY_SENSITIVE)

        assertTrue("Calm ($calm) <= Balanced ($balanced)", calm <= balanced)
        assertTrue("Balanced ($balanced) <= Sensitive ($sensitive)", balanced <= sensitive)
    }
}
