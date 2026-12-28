package com.openmipo.hub.core

enum class PipelineHealthStatus {
    OK,
    STOPPED,
    CAMERA_STALLED,
    THERMAL_PAUSED,
}

data class PipelineHealthReport(
    val isHealthy: Boolean,
    val status: PipelineHealthStatus,
    val lastFrameAgeSeconds: Double?,
)

/**
 * Pure-Kotlin end-to-end health gate preventing "false-online" heartbeat pings when the
 * video stream freezes, disconnects, or halts under >= 46C thermal protection.
 */
class PipelineHealthGate(
    private val maxFrameStaleSeconds: Double = DEFAULT_MAX_FRAME_STALE_SECONDS,
    private val maxThermalPauseSeconds: Double = DEFAULT_MAX_THERMAL_PAUSE_SECONDS,
) {
    fun evaluate(
        isRunning: Boolean,
        lastEvaluatedFrameAtSec: Double?,
        thermalPausedSinceSec: Double?,
        nowSeconds: Double,
    ): PipelineHealthReport {
        val frameAge = lastEvaluatedFrameAtSec?.let { maxOf(0.0, nowSeconds - it) }
        if (!isRunning) {
            return PipelineHealthReport(
                isHealthy = false,
                status = PipelineHealthStatus.STOPPED,
                lastFrameAgeSeconds = frameAge,
            )
        }

        if (thermalPausedSinceSec != null &&
            (nowSeconds - thermalPausedSinceSec) > maxThermalPauseSeconds
        ) {
            return PipelineHealthReport(
                isHealthy = false,
                status = PipelineHealthStatus.THERMAL_PAUSED,
                lastFrameAgeSeconds = frameAge,
            )
        }

        if (frameAge == null || frameAge > maxFrameStaleSeconds) {
            return PipelineHealthReport(
                isHealthy = false,
                status = PipelineHealthStatus.CAMERA_STALLED,
                lastFrameAgeSeconds = frameAge,
            )
        }

        return PipelineHealthReport(
            isHealthy = true,
            status = PipelineHealthStatus.OK,
            lastFrameAgeSeconds = frameAge,
        )
    }

    companion object {
        const val DEFAULT_MAX_FRAME_STALE_SECONDS = 180.0
        const val DEFAULT_MAX_THERMAL_PAUSE_SECONDS = 300.0
    }
}
