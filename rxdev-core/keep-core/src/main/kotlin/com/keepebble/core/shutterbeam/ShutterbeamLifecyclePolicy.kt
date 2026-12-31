package com.keepebble.core.shutterbeam

sealed interface ShutterbeamStopDecision {
    data object KeepRunning : ShutterbeamStopDecision
    data object StopProjectionOnly : ShutterbeamStopDecision
    data class StopSession(val reason: String) : ShutterbeamStopDecision
}

/**
 * Pure lifecycle cutoff policy preventing Shutterbeam from leaving MediaProjection,
 * OrientationEventListener, or camera-capture polling stuck running in the background.
 */
object ShutterbeamLifecyclePolicy {
    const val MAX_CONSECUTIVE_SEND_FAILURES = 8
    const val MAX_SEND_FAILURE_WINDOW_MS = 6_000L
    const val CAMERA_CLOSED_PROJECTION_STOP_MS = 20_000L
    const val CAMERA_CLOSED_STREAM_STOP_MS = 60_000L

    fun evaluate(
        cameraClosedDurationMs: Long,
        consecutiveSendFailures: Int,
        sendFailureDurationMs: Long,
        watchConnected: Boolean = true,
        activeWatchappMatches: Boolean = true,
    ): ShutterbeamStopDecision {
        if (!watchConnected) {
            return ShutterbeamStopDecision.StopSession("watch disconnected")
        }
        if (!activeWatchappMatches) {
            return ShutterbeamStopDecision.StopSession("watchapp closed")
        }
        if (consecutiveSendFailures >= MAX_CONSECUTIVE_SEND_FAILURES &&
            sendFailureDurationMs >= MAX_SEND_FAILURE_WINDOW_MS
        ) {
            return ShutterbeamStopDecision.StopSession("watch unreachable")
        }
        if (cameraClosedDurationMs >= CAMERA_CLOSED_STREAM_STOP_MS) {
            return ShutterbeamStopDecision.StopSession("camera closed idle timeout")
        }
        if (cameraClosedDurationMs >= CAMERA_CLOSED_PROJECTION_STOP_MS) {
            return ShutterbeamStopDecision.StopProjectionOnly
        }
        return ShutterbeamStopDecision.KeepRunning
    }
}
