package com.keepebble.core.shutterbeam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShutterbeamLifecyclePolicyTest {

    @Test
    fun keepsRunningWhenHealthy() {
        val decision = ShutterbeamLifecyclePolicy.evaluate(
            cameraClosedDurationMs = 0L,
            consecutiveSendFailures = 0,
            sendFailureDurationMs = 0L,
            watchConnected = true,
            activeWatchappMatches = true,
        )
        assertEquals(ShutterbeamStopDecision.KeepRunning, decision)
    }

    @Test
    fun stopsSessionImmediatelyWhenWatchDisconnectedOrAppClosed() {
        val disc = ShutterbeamLifecyclePolicy.evaluate(
            cameraClosedDurationMs = 0L,
            consecutiveSendFailures = 0,
            sendFailureDurationMs = 0L,
            watchConnected = false,
            activeWatchappMatches = true,
        )
        assertTrue(disc is ShutterbeamStopDecision.StopSession)
        assertEquals("watch disconnected", (disc as ShutterbeamStopDecision.StopSession).reason)

        val closed = ShutterbeamLifecyclePolicy.evaluate(
            cameraClosedDurationMs = 0L,
            consecutiveSendFailures = 0,
            sendFailureDurationMs = 0L,
            watchConnected = true,
            activeWatchappMatches = false,
        )
        assertTrue(closed is ShutterbeamStopDecision.StopSession)
        assertEquals("watchapp closed", (closed as ShutterbeamStopDecision.StopSession).reason)
    }

    @Test
    fun stopsSessionAfterConsecutiveSendFailureThresholdAndWindow() {
        // Below count threshold -> KeepRunning
        assertEquals(
            ShutterbeamStopDecision.KeepRunning,
            ShutterbeamLifecyclePolicy.evaluate(
                cameraClosedDurationMs = 0L,
                consecutiveSendFailures = ShutterbeamLifecyclePolicy.MAX_CONSECUTIVE_SEND_FAILURES - 1,
                sendFailureDurationMs = ShutterbeamLifecyclePolicy.MAX_SEND_FAILURE_WINDOW_MS + 1_000L,
            ),
        )
        // Below window threshold -> KeepRunning
        assertEquals(
            ShutterbeamStopDecision.KeepRunning,
            ShutterbeamLifecyclePolicy.evaluate(
                cameraClosedDurationMs = 0L,
                consecutiveSendFailures = ShutterbeamLifecyclePolicy.MAX_CONSECUTIVE_SEND_FAILURES,
                sendFailureDurationMs = ShutterbeamLifecyclePolicy.MAX_SEND_FAILURE_WINDOW_MS - 1L,
            ),
        )
        // Meets both -> StopSession
        val stopped = ShutterbeamLifecyclePolicy.evaluate(
            cameraClosedDurationMs = 0L,
            consecutiveSendFailures = ShutterbeamLifecyclePolicy.MAX_CONSECUTIVE_SEND_FAILURES,
            sendFailureDurationMs = ShutterbeamLifecyclePolicy.MAX_SEND_FAILURE_WINDOW_MS,
        )
        assertTrue(stopped is ShutterbeamStopDecision.StopSession)
        assertEquals("watch unreachable", (stopped as ShutterbeamStopDecision.StopSession).reason)
    }

    @Test
    fun stopsProjectionAt20sAndStopsSessionAt60sWhenCameraClosed() {
        assertEquals(
            ShutterbeamStopDecision.KeepRunning,
            ShutterbeamLifecyclePolicy.evaluate(
                cameraClosedDurationMs = ShutterbeamLifecyclePolicy.CAMERA_CLOSED_PROJECTION_STOP_MS - 1L,
                consecutiveSendFailures = 0,
                sendFailureDurationMs = 0L,
            ),
        )
        assertEquals(
            ShutterbeamStopDecision.StopProjectionOnly,
            ShutterbeamLifecyclePolicy.evaluate(
                cameraClosedDurationMs = ShutterbeamLifecyclePolicy.CAMERA_CLOSED_PROJECTION_STOP_MS,
                consecutiveSendFailures = 0,
                sendFailureDurationMs = 0L,
            ),
        )
        val idle = ShutterbeamLifecyclePolicy.evaluate(
            cameraClosedDurationMs = ShutterbeamLifecyclePolicy.CAMERA_CLOSED_STREAM_STOP_MS,
            consecutiveSendFailures = 0,
            sendFailureDurationMs = 0L,
        )
        assertTrue(idle is ShutterbeamStopDecision.StopSession)
        assertEquals("camera closed idle timeout", (idle as ShutterbeamStopDecision.StopSession).reason)
    }
}
