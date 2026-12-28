package com.openmipo.hub.core

enum class HeartbeatDisplayState {
    NOT_CONFIGURED,
    PAUSED,
    CHECKING_IN,
    ONLINE,
    DEGRADED,
    UNREACHABLE,
}

data class HeartbeatDisplay(
    val state: HeartbeatDisplayState,
    val label: String,
    val detail: String,
)

/**
 * Pure-Kotlin human-readable status resolver for Healthchecks.io outage monitoring.
 * Never outputs cryptic placeholders like `"Never"`.
 */
object HeartbeatStatusFormatter {
    fun resolve(
        isConfigured: Boolean,
        isWatcherRunning: Boolean,
        lastHeartbeatAt: String,
        lastHeartbeatOk: Boolean?,
        lastHeartbeatDetail: String = "",
    ): HeartbeatDisplay {
        if (!isConfigured) {
            return HeartbeatDisplay(
                state = HeartbeatDisplayState.NOT_CONFIGURED,
                label = "Not configured",
                detail = "Outage email alerts off",
            )
        }

        val cleanTime = lastHeartbeatAt.trim().takeUnless { it.equals("Never", ignoreCase = true) }.orEmpty()
        val cleanDetail = lastHeartbeatDetail.trim()

        if (lastHeartbeatOk == true && cleanTime.isNotEmpty()) {
            return if (isWatcherRunning) {
                HeartbeatDisplay(
                    state = HeartbeatDisplayState.ONLINE,
                    label = "Online · $cleanTime",
                    detail = cleanDetail.ifEmpty { "Check-in healthy" },
                )
            } else {
                HeartbeatDisplay(
                    state = HeartbeatDisplayState.PAUSED,
                    label = "Paused · Last OK $cleanTime",
                    detail = "Not pinging while paused",
                )
            }
        }

        if (lastHeartbeatOk == false) {
            val stampPart = cleanTime.ifEmpty { "Now" }
            val isPipelineDegraded = cleanDetail.contains("pipeline=", ignoreCase = true) ||
                cleanDetail.contains("CAMERA_STALLED", ignoreCase = true) ||
                cleanDetail.contains("THERMAL_PAUSED", ignoreCase = true)
            return if (isPipelineDegraded) {
                HeartbeatDisplay(
                    state = HeartbeatDisplayState.DEGRADED,
                    label = "Degraded · $stampPart",
                    detail = cleanDetail.ifEmpty { "Video or thermal gate unhealthy" },
                )
            } else {
                HeartbeatDisplay(
                    state = HeartbeatDisplayState.UNREACHABLE,
                    label = "Unreachable · $stampPart",
                    detail = cleanDetail.ifEmpty { "Network or URL error" },
                )
            }
        }

        return if (isWatcherRunning) {
            HeartbeatDisplay(
                state = HeartbeatDisplayState.CHECKING_IN,
                label = "Checking in...",
                detail = "Sending initial check-in",
            )
        } else {
            HeartbeatDisplay(
                state = HeartbeatDisplayState.PAUSED,
                label = "Paused (not pinging)",
                detail = "Starts checking in when active",
            )
        }
    }
}
