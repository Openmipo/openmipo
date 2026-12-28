package com.openmipo.hub.core

/**
 * Pure-Kotlin LAN camera deduplicator (zero android.* imports).
 *
 * Matches auto-discovered cameras against already-configured [RtspCameraConfig] entries
 * by hardware UUID first, then by normalized host IP extracted from the saved RTSP URL
 * (supporting manually added cameras and mDNS/TCP-554 fallbacks).
 */
object LanDeviceDeduplicator {

    fun findExistingMatch(
        discovered: DiscoveredLanDevice,
        existingCameras: List<RtspCameraConfig>,
    ): RtspCameraConfig? {
        val devUuid = discovered.hardwareUuid.trim()
        val devIp = discovered.ip.trim()

        // 1. Exact hardware UUID match (strongest signal for ONVIF / mDNS devices)
        if (devUuid.isNotBlank()) {
            existingCameras.firstOrNull { cam ->
                cam.hardwareUuid.isNotBlank() && cam.hardwareUuid.trim().equals(devUuid, ignoreCase = true)
            }?.let { return it }
        }

        // 2. Host IP match extracted from saved RTSP URL (handles manually added cameras & IP probes)
        if (devIp.isNotBlank()) {
            existingCameras.firstOrNull { cam ->
                val savedHost = extractHostFromRtspUrl(cam.rtspUrl)
                savedHost != null && savedHost.equals(devIp, ignoreCase = true)
            }?.let { return it }
        }

        return null
    }

    fun extractHostFromRtspUrl(rtspUrl: String): String? {
        val trimmed = rtspUrl.trim()
        if (trimmed.isEmpty()) return null
        val afterScheme = trimmed.substringAfter("://", "")
        if (afterScheme.isEmpty()) return null
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return null
        // Strip optional `user:pass@` (using last '@' in case password contained an unencoded '@')
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return null
        // Handle IPv6 `[::1]:554` or IPv4 `192.168.1.158:554`
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringAfter('[').substringBefore(']')
        } else {
            hostPort.substringBefore(':')
        }.trim()
        return host.takeIf { it.isNotEmpty() }
    }
}
