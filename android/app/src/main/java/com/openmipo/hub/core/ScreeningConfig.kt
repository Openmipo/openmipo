package com.openmipo.hub.core

enum class OperatingMode {
    GUARD_SCREEN,
    HEADLESS,
}

enum class BackendMode {
    LOCAL_TEST_ONLY,
    SELF_MANAGED,
    FREE_BETA_CLOUD,
}

enum class VerificationOrder {
    AI_FIRST,
    COUNTDOWN_FIRST,
}

enum class VideoSourceType {
    BUILT_IN_CAMERA,
    RTSP,
}

enum class CameraLensFacing {
    BACK,
    FRONT,
}

enum class DigestSchedule(val displayName: String) {
    WEEKLY("Weekly (Sun)"),
    DAILY("Daily"),
    OFF("Off"),
}

enum class SensitivityPreset(
    val displayName: String,
    val confThreshold: Float,
    val aspectRatioThreshold: Float,
    val dwellSeconds: Double,
) {
    CONSERVATIVE("Conservative", 0.45f, 1.50f, 20.0),
    BALANCED("Balanced (Recommended)", 0.35f, 1.30f, 10.0),
    AGGRESSIVE("Sensitive", 0.25f, 1.10f, 5.0),
}

data class ZonePoint(
    val x: Float,
    val y: Float,
) {
    fun clamped(): ZonePoint = ZonePoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
}

/**
 * Normalized rest/furniture exclusion zone ([0.0..1.0] image coordinates)
 * marking a sofa, recliner, or bed where horizontal rest should not trigger fall countdowns.
 * Supports both legacy axis-aligned rectangles (`x1,y1,x2,y2`) and perspective 4-vertex quads
 * (`points`), optionally scoped to a specific camera `sourceId` (`""` = applies to all cameras).
 */
data class ExclusionZone(
    val id: String,
    val label: String,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val sourceId: String = "",
    val points: List<ZonePoint> = emptyList(),
) {
    fun effectivePoints(): List<ZonePoint> {
        if (points.size >= 3) {
            return points.map { it.clamped() }
        }
        val left = minOf(x1, x2).coerceIn(0f, 1f)
        val right = maxOf(x1, x2).coerceIn(0f, 1f)
        val top = minOf(y1, y2).coerceIn(0f, 1f)
        val bottom = maxOf(y1, y2).coerceIn(0f, 1f)
        return listOf(
            ZonePoint(left, top),
            ZonePoint(right, top),
            ZonePoint(right, bottom),
            ZonePoint(left, bottom),
        )
    }

    fun normalized(): ExclusionZone {
        val pts = effectivePoints()
        val left = pts.minOf { it.x }.coerceIn(0f, 1f)
        val right = pts.maxOf { it.x }.coerceIn(0f, 1f)
        val top = pts.minOf { it.y }.coerceIn(0f, 1f)
        val bottom = pts.maxOf { it.y }.coerceIn(0f, 1f)
        return copy(
            x1 = left,
            y1 = top,
            x2 = right,
            y2 = bottom,
            sourceId = sourceId.trim(),
            points = pts,
        )
    }

    fun matchesSource(targetSourceId: String): Boolean {
        val scoped = sourceId.trim()
        if (scoped.isEmpty() || targetSourceId.isBlank()) return true
        return scoped == targetSourceId.trim()
    }

    fun containsNormalized(nx: Float, ny: Float): Boolean {
        val z = normalized()
        // Fast AABB reject first
        if (nx !in z.x1..z.x2 || ny !in z.y1..z.y2) return false
        val pts = z.points
        if (pts.size < 3) return true
        // Standard ray-casting point-in-polygon (works for convex and concave perspective quads)
        var inside = false
        var j = pts.lastIndex
        for (i in pts.indices) {
            val xi = pts[i].x
            val yi = pts[i].y
            val xj = pts[j].x
            val yj = pts[j].y
            // Treat points very close to an edge as inside
            if (isPointOnSegment(nx, ny, xi, yi, xj, yj)) return true
            val intersects = ((yi > ny) != (yj > ny)) &&
                (nx < (xj - xi) * (ny - yi) / ((yj - yi) + 1e-12f) + xi)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    private fun isPointOnSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val eps = 1e-5f
        if (px < minOf(x1, x2) - eps || px > maxOf(x1, x2) + eps) return false
        if (py < minOf(y1, y2) - eps || py > maxOf(y1, y2) + eps) return false
        val cross = (px - x1) * (y2 - y1) - (py - y1) * (x2 - x1)
        return kotlin.math.abs(cross) <= eps
    }
}

/**
 * Configuration for one LAN RTSP camera stream managed by the single Mipo Home hub.
 */
data class RtspCameraConfig(
    val id: String,
    val name: String,
    val rtspUrl: String,
    val enabled: Boolean = true,
    val hardwareUuid: String = "",
)

/**
 * Local vision screening thresholds (pure Kotlin, zero android.* imports).
 */
data class ScreeningConfig(
    val confThreshold: Float = DEFAULT_CONF_THRESHOLD,
    val aspectRatioThreshold: Float = DEFAULT_ASPECT_RATIO_THRESHOLD,
    val dwellSeconds: Double = DEFAULT_DWELL_SECONDS,
    val dwellGraceSeconds: Double = DEFAULT_DWELL_GRACE_SECONDS,
    val cooldownSeconds: Double = DEFAULT_COOLDOWN_SECONDS,
    val graceCountdownSeconds: Int = DEFAULT_GRACE_COUNTDOWN_SECONDS,
    val sampleFps: Double = DEFAULT_SAMPLE_FPS,
    val burstFrames: Int = DEFAULT_BURST_FRAMES,
    val burstIntervalSeconds: Double = DEFAULT_BURST_INTERVAL_SECONDS,
    val frameDiffEnabled: Boolean = true,
    val frameDiffThreshold: Float = DEFAULT_FRAME_DIFF_THRESHOLD,
    val frameDiffMaxSkipSeconds: Double = DEFAULT_FRAME_DIFF_MAX_SKIP_SECONDS,
    val useNnapi: Boolean = false,
) {
    fun applyPreset(preset: SensitivityPreset): ScreeningConfig = copy(
        confThreshold = preset.confThreshold,
        aspectRatioThreshold = preset.aspectRatioThreshold,
        dwellSeconds = preset.dwellSeconds,
    ).clamped()

    fun clamped(): ScreeningConfig = copy(
        confThreshold = confThreshold.coerceIn(0.10f, 0.95f),
        aspectRatioThreshold = aspectRatioThreshold.coerceIn(0.80f, 2.50f),
        dwellSeconds = dwellSeconds.coerceIn(0.5, 30.0),
        dwellGraceSeconds = dwellGraceSeconds.coerceIn(0.0, 10.0),
        cooldownSeconds = cooldownSeconds.coerceIn(5.0, 300.0),
        graceCountdownSeconds = graceCountdownSeconds.coerceIn(10, 60),
        sampleFps = sampleFps.coerceIn(0.5, 10.0),
        burstFrames = burstFrames.coerceIn(1, MAX_BURST_FRAMES),
        burstIntervalSeconds = burstIntervalSeconds.coerceIn(0.5, 5.0),
        frameDiffThreshold = frameDiffThreshold.coerceIn(0.5f, 40.0f),
        frameDiffMaxSkipSeconds = frameDiffMaxSkipSeconds.coerceIn(1.0, 30.0),
    )

    companion object {
        const val DEFAULT_CONF_THRESHOLD = 0.25f
        const val DEFAULT_ASPECT_RATIO_THRESHOLD = 1.10f
        const val DEFAULT_DWELL_SECONDS = 10.0
        const val DEFAULT_DWELL_GRACE_SECONDS = 1.0
        const val DEFAULT_COOLDOWN_SECONDS = 30.0
        const val DEFAULT_GRACE_COUNTDOWN_SECONDS = 25
        const val DEFAULT_SAMPLE_FPS = 2.0
        const val DEFAULT_BURST_FRAMES = 3
        const val DEFAULT_BURST_INTERVAL_SECONDS = 1.5
        const val DEFAULT_FRAME_DIFF_THRESHOLD = 6.0f
        const val DEFAULT_FRAME_DIFF_MAX_SKIP_SECONDS = 5.0
        const val BUFFER_CAPTURE_INTERVAL_SECONDS = 0.5
        const val MAX_BURST_FRAMES = 5
        const val PERSON_CLASS_ID = 0
        const val MODEL_INPUT_SIZE = 640
        const val JPEG_MAX_WIDTH = 640
        const val JPEG_QUALITY = 75
        /** Web Admin annotated snapshot keeps more detail than the 640px event-collage budget. */
        const val SNAPSHOT_JPEG_MAX_WIDTH = 1280
        const val DEFAULT_HEARTBEAT_INTERVAL_SECONDS = 900L
        const val DEFAULT_MODEL_URL = VisionModelSpec.DEFAULT_MODEL_URL
    }
}

/**
 * Runtime configuration for the Mipo Home hub (single hub supporting built-in + multiple RTSP cameras).
 */
data class WatcherConfig(
    val operatingMode: OperatingMode = OperatingMode.GUARD_SCREEN,
    val backendMode: BackendMode = BackendMode.FREE_BETA_CLOUD,
    val verificationOrder: VerificationOrder = VerificationOrder.AI_FIRST,
    val useBuiltInCamera: Boolean = false,
    val videoSource: VideoSourceType = VideoSourceType.RTSP,
    val cameraLensFacing: CameraLensFacing = CameraLensFacing.BACK,
    val rtspUrl: String = "",
    val rtspCameras: List<RtspCameraConfig> = emptyList(),
    val deviceId: String = DEFAULT_HUB_NAME,
    val healthchecksUrl: String = "",
    val heartbeatIntervalSeconds: Long = ScreeningConfig.DEFAULT_HEARTBEAT_INTERVAL_SECONDS,
    val autoStartOnBoot: Boolean = true,
    val exclusionZones: List<ExclusionZone> = emptyList(),
    val sensitivityPreset: SensitivityPreset = SensitivityPreset.BALANCED,
    val calibrationCompleted: Boolean = false,
    val calibratedModelId: String = "",
    val calibratedBackend: String = "",
    val calibratedAvgMs: Long = 0L,
    val calibratedWidth: Int = 640,
    val calibratedHeight: Int = 480,
    val screening: ScreeningConfig = ScreeningConfig(),
    // Milestone 1.3: Self-Managed Alerts (optional BYOK Vision AI + Pushover + Digest)
    val aiBaseUrl: String = DEFAULT_AI_BASE_URL,
    val aiModel: String = DEFAULT_AI_MODEL,
    val aiApiKey: String = "",
    val aiFailOpen: Boolean = true,
    val pushoverAppToken: String = "",
    val pushoverPrimaryUserKey: String = "",
    val pushoverBackupUserKey: String = "",
    val escalationWaitSeconds: Int = DEFAULT_ESCALATION_WAIT_SECONDS,
    val digestSchedule: DigestSchedule = DigestSchedule.WEEKLY,
    val digestHour: Int = DEFAULT_DIGEST_HOUR,
    // Milestone 1.4: Guard Screen & Stealth Mode
    val showSosButtonOnGuardScreen: Boolean = true,
    val sosHoldToTrigger: Boolean = true,
    val nightDimStartHour: Int = DEFAULT_NIGHT_DIM_START_HOUR,
    val nightDimEndHour: Int = DEFAULT_NIGHT_DIM_END_HOUR,
    val adminPin: String = "",
    // Milestone 1.5A: Easy Cloud Mode, 3-Slot Hybrid Routing & Opt-In Anonymous Telemetry
    val cloudBaseUrl: String = DEFAULT_CLOUD_BASE_URL,
    val cloudEmail: String = "",
    val cloudBackupEmail: String = "",
    val cloudDeviceId: String = "",
    val cloudDeviceToken: String = "",
    val cloudEmailVerified: Boolean = false,
    val cloudPhone: String = "",
    val cloudPhoneVerified: Boolean = false,
    val cloudTier: String = DEFAULT_CLOUD_TIER,
    val cloudActiveDays: Int = 0,
    val cloudMonthlyAiRemaining: Int = 20,
    val cloudMonthlyVoiceRemaining: Int = 0,
    val customTwilioAccountSid: String = "",
    val customTwilioAuthToken: String = "",
    val customTwilioFromNumber: String = "",
    val customTwilioToNumber: String = "",
    val telemetryOptIn: Boolean = false,
    val telemetryAnonId: String = "",
    // Milestone 1.5D: 5-language i18n (empty = follow system language automatically)
    val appLanguage: String = "",
    val alertLanguage: String = "",
) {
    fun resolvedAlertLanguage(systemLang: String = java.util.Locale.getDefault().toLanguageTag()): String =
        alertLanguage.ifBlank { appLanguage.ifBlank { systemLang } }
    fun activeRtspCameras(): List<RtspCameraConfig> =
        rtspCameras.filter { it.enabled && it.rtspUrl.isNotBlank() }

    /**
     * Product source policy: an enabled external (LAN RTSP) camera is the long-term guard
     * source and owns the pipeline. The built-in phone camera is only allowed for a day-1
     * trial / short-term (1–2 month) use when no external camera is active.
     */
    fun hasActiveExternalCamera(): Boolean = activeRtspCameras().isNotEmpty()

    fun enforceCameraSourcePolicy(): WatcherConfig {
        if (!useBuiltInCamera || !hasActiveExternalCamera()) return this
        return copy(
            useBuiltInCamera = false,
            videoSource = VideoSourceType.RTSP,
        )
    }

    fun requiresCameraFgs(): Boolean = useBuiltInCamera && !hasActiveExternalCamera()

    fun isAiConfigured(): Boolean =
        aiBaseUrl.isNotBlank() && aiModel.isNotBlank() && aiApiKey.isNotBlank()

    fun isPushoverConfigured(): Boolean =
        pushoverAppToken.isNotBlank() && pushoverPrimaryUserKey.isNotBlank()

    fun isCloudRegistered(): Boolean =
        cloudBaseUrl.isNotBlank() && cloudDeviceToken.isNotBlank() && cloudEmail.isNotBlank()

    fun isCloudActive(): Boolean = isCloudRegistered() && cloudEmailVerified

    fun isCustomTwilioConfigured(): Boolean =
        customTwilioAccountSid.isNotBlank() &&
            customTwilioAuthToken.isNotBlank() &&
            customTwilioFromNumber.isNotBlank() &&
            customTwilioToNumber.isNotBlank()

    /**
     * Milestone 1.6 Clean Two-Mode Architecture:
     * - Cloud Mode (`FREE_BETA_CLOUD`, default): Cloud Free (email activation) or Cloud Plus via `api.mipohome.com`.
     * - Pure Local Mode (`SELF_MANAGED`): Pushover / BYOK Vision AI / Healthchecks / Direct Twilio (0 bytes to Cloud Gateway).
     */
    fun isCloudModeSelected(): Boolean = backendMode != BackendMode.SELF_MANAGED

    fun isPureLocalModeSelected(): Boolean = backendMode == BackendMode.SELF_MANAGED

    fun isCloudPlus(): Boolean = cloudTier in setOf("cloud_plus", "paid_cloud")

    fun hasAnyPureLocalChannel(): Boolean =
        isPushoverConfigured() || isAiConfigured() || isCustomTwilioConfigured()

    fun isSelfManagedReady(): Boolean =
        if (isCloudModeSelected()) {
            isCloudActive()
        } else {
            hasAnyPureLocalChannel()
        }

    fun alertChannelSummary(): String {
        if (isCloudModeSelected()) {
            val tierLabel = if (isCloudPlus()) "Cloud Plus" else "Cloud Free"
            return when {
                isCloudActive() -> "$tierLabel ($cloudEmail)"
                isCloudRegistered() -> "$tierLabel (Confirm Email)"
                else -> "$tierLabel (Not Activated)"
            }
        }
        val channels = mutableListOf<String>()
        if (isPushoverConfigured()) channels += "Pushover"
        if (isAiConfigured()) channels += "Custom Photo Review"
        if (isCustomTwilioConfigured()) channels += "Custom Voice Call"
        return if (channels.isEmpty()) "Pure Local (Journal Only)" else channels.joinToString(" + ")
    }

    fun activeSourceSummary(): String {
        val parts = mutableListOf<String>()
        if (useBuiltInCamera && !hasActiveExternalCamera()) {
            val lens = if (cameraLensFacing == CameraLensFacing.FRONT) "Front" else "Back"
            parts += "Built-in ($lens)"
        }
        val rtspCount = activeRtspCameras().size
        if (rtspCount > 0) {
            parts += if (rtspCount == 1) "1 RTSP Camera" else "$rtspCount RTSP Cameras"
        }
        return if (parts.isEmpty()) "No camera selected" else parts.joinToString(" + ")
    }

    fun missingRequiredFields(): List<String> {
        val missing = mutableListOf<String>()
        if (!useBuiltInCamera && activeRtspCameras().isEmpty()) {
            missing += "VIDEO_SOURCE"
        }
        if (deviceId.isBlank()) {
            missing += "HOME_NAME"
        }
        return missing
    }

    fun isReadyToMonitor(): Boolean = missingRequiredFields().isEmpty()

    fun isHealthchecksConfigured(): Boolean = healthchecksUrl.isNotBlank()

    companion object {
        const val DEFAULT_HUB_NAME = "My Home"
        const val DEFAULT_AI_BASE_URL = "https://api.openai.com/v1"
        const val DEFAULT_AI_MODEL = "gpt-4o-mini"
        const val DEFAULT_ESCALATION_WAIT_SECONDS = 120
        const val DEFAULT_DIGEST_HOUR = 10
        const val DEFAULT_NIGHT_DIM_START_HOUR = 22
        const val DEFAULT_NIGHT_DIM_END_HOUR = 6
        const val DEFAULT_CLOUD_BASE_URL = "https://api.mipohome.com"
        const val LEGACY_CLOUD_BASE_URL = "https://api.openmipo.com"
        const val DEFAULT_CLOUD_TIER = "cloud_free"
    }
}
