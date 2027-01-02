package com.openmipo.hub.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.openmipo.hub.BuildConfig
import com.openmipo.hub.core.AdminPinHelper
import com.openmipo.hub.core.BackendMode
import com.openmipo.hub.core.CameraLensFacing
import com.openmipo.hub.core.CloudEndpointPolicy
import com.openmipo.hub.core.DigestSchedule
import com.openmipo.hub.core.ExclusionZone
import com.openmipo.hub.core.OperatingMode
import com.openmipo.hub.core.RtspCameraConfig
import com.openmipo.hub.core.ScreeningConfig
import com.openmipo.hub.core.SensitivityPreset
import com.openmipo.hub.core.VerificationOrder
import com.openmipo.hub.core.VideoSourceType
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.util.MipoLog
import org.json.JSONArray
import org.json.JSONObject

data class PersistedHeartbeat(
    val at: String,
    val ok: Boolean?,
    val detail: String,
)

interface ConfigStore {
    fun loadConfig(): WatcherConfig
    fun saveConfig(config: WatcherConfig)
    fun loadLastDigestPeriodKey(): String = ""
    fun saveLastDigestPeriodKey(periodKey: String) {}
    fun loadLastHeartbeat(): PersistedHeartbeat = PersistedHeartbeat("", null, "")
    fun saveLastHeartbeat(at: String, ok: Boolean, detail: String) {}
    fun loadLastTelemetryDate(): String = ""
    fun saveLastTelemetryDate(dateKey: String) {}
    fun loadByokFallbackNotice(): String = ""
    fun loadByokFallbackLastNotifiedMs(): Long = 0L
    fun recordByokFallbackNotice(nowMs: Long, notice: String) {}
    fun clearByokFallbackNotice() {}
}

/**
 * Persists sensitive credentials (RTSP URL with credentials, Healthchecks UUID URL, future BYOK keys)
 * in Android Keystore-backed storage and non-sensitive settings in standard preferences.
 * Abstracted behind [ConfigStore] for seamless transition to Jetpack DataStore + Google Tink.
 */
class SecureConfigStore(context: Context) : ConfigStore {
    private val appContext = context.applicationContext

    private val plainPrefs: SharedPreferences = getOrCreatePlainPrefs(appContext)

    private val secretPrefs: SharedPreferences = getOrCreateEncryptedPrefs(appContext)

    override fun loadConfig(): WatcherConfig {
        val savedSchemaVersion = plainPrefs.getInt(KEY_SCHEMA_VERSION, 1)
        val needsV2Migration = savedSchemaVersion < 2
        val needsV4AlgoReset = savedSchemaVersion < 4
        val needsV8BuiltInOffDefault = savedSchemaVersion < 8
        val needsV9TwoModeMigration = savedSchemaVersion < 9
        val needsSchemaBump = savedSchemaVersion < CONFIG_SCHEMA_VERSION

        val rawScreening = ScreeningConfig(
            confThreshold = plainPrefs.getFloat(KEY_CONF_THRESHOLD, ScreeningConfig.DEFAULT_CONF_THRESHOLD),
            aspectRatioThreshold = plainPrefs.getFloat(
                KEY_ASPECT_RATIO,
                ScreeningConfig.DEFAULT_ASPECT_RATIO_THRESHOLD,
            ),
            dwellSeconds = plainPrefs.getFloat(
                KEY_DWELL_SECONDS,
                ScreeningConfig.DEFAULT_DWELL_SECONDS.toFloat(),
            ).toDouble(),
            dwellGraceSeconds = plainPrefs.getFloat(
                KEY_DWELL_GRACE,
                ScreeningConfig.DEFAULT_DWELL_GRACE_SECONDS.toFloat(),
            ).toDouble(),
            cooldownSeconds = plainPrefs.getFloat(
                KEY_COOLDOWN_SECONDS,
                ScreeningConfig.DEFAULT_COOLDOWN_SECONDS.toFloat(),
            ).toDouble(),
            graceCountdownSeconds = plainPrefs.getInt(
                KEY_GRACE_COUNTDOWN_SECONDS,
                ScreeningConfig.DEFAULT_GRACE_COUNTDOWN_SECONDS,
            ),
            sampleFps = plainPrefs.getFloat(
                KEY_SAMPLE_FPS,
                ScreeningConfig.DEFAULT_SAMPLE_FPS.toFloat(),
            ).toDouble(),
            burstFrames = plainPrefs.getInt(KEY_BURST_FRAMES, ScreeningConfig.DEFAULT_BURST_FRAMES),
            burstIntervalSeconds = plainPrefs.getFloat(
                KEY_BURST_INTERVAL,
                ScreeningConfig.DEFAULT_BURST_INTERVAL_SECONDS.toFloat(),
            ).toDouble(),
            frameDiffEnabled = plainPrefs.getBoolean(KEY_FRAME_DIFF_ENABLED, true),
            frameDiffThreshold = plainPrefs.getFloat(
                KEY_FRAME_DIFF_THRESHOLD,
                ScreeningConfig.DEFAULT_FRAME_DIFF_THRESHOLD,
            ),
            frameDiffMaxSkipSeconds = plainPrefs.getFloat(
                KEY_FRAME_DIFF_MAX_SKIP,
                ScreeningConfig.DEFAULT_FRAME_DIFF_MAX_SKIP_SECONDS.toFloat(),
            ).toDouble(),
            useNnapi = false,
        ).clamped()

        // Schema v4 migration: reset stale algorithm/tuning parameters (e.g. old burst_frames=1)
        // while preserving 100% of user credentials, AI/Pushover keys, RTSP URLs, and home name.
        val screening = if (needsV2Migration || needsV4AlgoReset) {
            rawScreening.copy(
                confThreshold = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
                aspectRatioThreshold = ScreeningConfig.DEFAULT_ASPECT_RATIO_THRESHOLD,
                dwellSeconds = ScreeningConfig.DEFAULT_DWELL_SECONDS,
                dwellGraceSeconds = ScreeningConfig.DEFAULT_DWELL_GRACE_SECONDS,
                burstFrames = ScreeningConfig.DEFAULT_BURST_FRAMES,
                burstIntervalSeconds = ScreeningConfig.DEFAULT_BURST_INTERVAL_SECONDS,
                frameDiffEnabled = true,
                frameDiffThreshold = ScreeningConfig.DEFAULT_FRAME_DIFF_THRESHOLD,
                frameDiffMaxSkipSeconds = ScreeningConfig.DEFAULT_FRAME_DIFF_MAX_SKIP_SECONDS,
            ).clamped()
        } else {
            rawScreening
        }

        // Mipo Home always operates as a bedside/living-room clock (GUARD_SCREEN).
        val operatingMode = OperatingMode.GUARD_SCREEN
        val rawBackendMode = parseEnumOrDefault(
            plainPrefs.getString(KEY_BACKEND_MODE, null),
            BackendMode.FREE_BETA_CLOUD,
        )
        val verificationOrder = parseEnumOrDefault(
            plainPrefs.getString(KEY_VERIFICATION_ORDER, null),
            VerificationOrder.AI_FIRST,
        )
        val videoSource = parseEnumOrDefault(
            plainPrefs.getString(KEY_VIDEO_SOURCE, null),
            VideoSourceType.BUILT_IN_CAMERA,
        )
        val cameraLensFacing = parseEnumOrDefault(
            plainPrefs.getString(KEY_CAMERA_LENS_FACING, null),
            CameraLensFacing.BACK,
        )
        val sensitivityPreset = parseEnumOrDefault(
            plainPrefs.getString(KEY_SENSITIVITY_PRESET, null),
            SensitivityPreset.BALANCED,
        )

        val legacyRtspUrl = secretPrefs.getString(KEY_RTSP_URL, "").orEmpty().trim()
        val rawRtspList = decodeRtspCameras(secretPrefs.getString(KEY_RTSP_CAMERAS_JSON, null))
        val rtspCameras = if (rawRtspList.isEmpty() && legacyRtspUrl.isNotBlank()) {
            listOf(
                RtspCameraConfig(
                    id = "rtsp-migrated-1",
                    name = "Living Room",
                    rtspUrl = legacyRtspUrl,
                    enabled = true,
                ),
            )
        } else {
            rawRtspList
        }

        // Built-in phone camera defaults to OFF so Mipo never silently opens the phone lens
        // until the user explicitly enables it in Add Device.
        val useBuiltInCamera = if (needsV8BuiltInOffDefault) {
            false
        } else {
            plainPrefs.getBoolean(KEY_USE_BUILT_IN_CAMERA, false)
        }

        val rawDeviceId = plainPrefs.getString(KEY_DEVICE_ID, WatcherConfig.DEFAULT_HUB_NAME).orEmpty()
        val deviceId = if (needsV2Migration && (rawDeviceId.isBlank() || rawDeviceId == "living-room-hub-01")) {
            WatcherConfig.DEFAULT_HUB_NAME
        } else {
            rawDeviceId.ifBlank { WatcherConfig.DEFAULT_HUB_NAME }
        }

        val digestSchedule = parseEnumOrDefault(
            plainPrefs.getString(KEY_DIGEST_SCHEDULE, null),
            DigestSchedule.WEEKLY,
        )
        val exclusionZones = decodeExclusionZones(plainPrefs.getString(KEY_EXCLUSION_ZONES_JSON, null))

        val savedAdminPin = secretPrefs.getString(KEY_ADMIN_PIN, "").orEmpty().trim()
        val anonId = plainPrefs.getString(KEY_TELEMETRY_ANON_ID, "").orEmpty().ifBlank {
            val generated = "anon_" + java.util.UUID.randomUUID().toString().replace("-", "").take(16)
            plainPrefs.edit().putString(KEY_TELEMETRY_ANON_ID, generated).apply()
            generated
        }

        val rawCloudBaseUrl = plainPrefs.getString(KEY_CLOUD_BASE_URL, BuildConfig.CLOUD_BASE_URL)
            .orEmpty()
            .trim()
        val migratedCloudBaseUrl = CloudEndpointPolicy.resolveEffectiveBaseUrl(
            allowOverride = BuildConfig.ALLOW_CLOUD_URL_OVERRIDE,
            buildConfigUrl = BuildConfig.CLOUD_BASE_URL,
            urlExplicitlyOverridden = BuildConfig.CLOUD_URL_OVERRIDDEN,
            savedUrl = rawCloudBaseUrl,
        )
        val cloudGatewayChanged = CloudEndpointPolicy.shouldInvalidateTokenOnGatewaySwitch(
            savedUrl = rawCloudBaseUrl,
            effectiveUrl = migratedCloudBaseUrl,
        )

        val rawCloudTier = plainPrefs.getString(KEY_CLOUD_TIER, WatcherConfig.DEFAULT_CLOUD_TIER)
            .orEmpty()
            .trim()
        val migratedCloudTier = if (rawCloudTier.isBlank() || rawCloudTier == "day1_free") {
            WatcherConfig.DEFAULT_CLOUD_TIER
        } else {
            rawCloudTier
        }

        val savedAiKey = secretPrefs.getString(KEY_AI_API_KEY, "").orEmpty()
        val savedPoApp = secretPrefs.getString(KEY_PUSHOVER_APP_TOKEN, "").orEmpty()
        val savedPoPri = secretPrefs.getString(KEY_PUSHOVER_PRIMARY_USER, "").orEmpty()
        val savedHcUrl = secretPrefs.getString(KEY_HEALTHCHECKS_URL, "").orEmpty()
        val savedCloudToken = secretPrefs.getString(KEY_CLOUD_DEVICE_TOKEN, "").orEmpty()
        val savedCloudEmail = plainPrefs.getString(KEY_CLOUD_EMAIL, "").orEmpty()
        val savedTwilioSid = secretPrefs.getString(KEY_CUSTOM_TWILIO_SID, "").orEmpty()
        val hasExistingPureLocal =
            (savedPoApp.isNotBlank() && savedPoPri.isNotBlank()) ||
                savedAiKey.isNotBlank() ||
                savedHcUrl.isNotBlank() ||
                savedTwilioSid.isNotBlank()
        val hasExistingCloud = savedCloudToken.isNotBlank() && savedCloudEmail.isNotBlank()

        val backendMode = if (rawBackendMode == BackendMode.LOCAL_TEST_ONLY || needsV9TwoModeMigration && rawBackendMode != BackendMode.SELF_MANAGED && !hasExistingCloud && hasExistingPureLocal) {
            if (!hasExistingCloud && hasExistingPureLocal) {
                BackendMode.SELF_MANAGED
            } else {
                BackendMode.FREE_BETA_CLOUD
            }
        } else {
            rawBackendMode
        }

        val loaded = WatcherConfig(
            operatingMode = operatingMode,
            backendMode = backendMode,
            verificationOrder = verificationOrder,
            useBuiltInCamera = useBuiltInCamera,
            videoSource = if (useBuiltInCamera) VideoSourceType.BUILT_IN_CAMERA else VideoSourceType.RTSP,
            cameraLensFacing = cameraLensFacing,
            rtspUrl = rtspCameras.firstOrNull { it.enabled }?.rtspUrl ?: legacyRtspUrl,
            rtspCameras = rtspCameras,
            deviceId = deviceId,
            healthchecksUrl = savedHcUrl,
            heartbeatIntervalSeconds = plainPrefs.getLong(
                KEY_HEARTBEAT_INTERVAL,
                ScreeningConfig.DEFAULT_HEARTBEAT_INTERVAL_SECONDS,
            ).coerceAtLeast(60L),
            autoStartOnBoot = true,
            exclusionZones = exclusionZones,
            sensitivityPreset = sensitivityPreset,
            calibrationCompleted = plainPrefs.getBoolean(KEY_CALIBRATION_COMPLETED, false),
            calibratedModelId = plainPrefs.getString(KEY_CALIBRATED_MODEL_ID, "").orEmpty(),
            calibratedBackend = plainPrefs.getString(KEY_CALIBRATED_BACKEND, "").orEmpty(),
            calibratedAvgMs = plainPrefs.getLong(KEY_CALIBRATED_AVG_MS, 0L),
            calibratedWidth = plainPrefs.getInt(KEY_CALIBRATED_WIDTH, 640).coerceIn(320, 1280),
            calibratedHeight = plainPrefs.getInt(KEY_CALIBRATED_HEIGHT, 480).coerceIn(240, 960),
            screening = screening,
            aiBaseUrl = plainPrefs.getString(KEY_AI_BASE_URL, WatcherConfig.DEFAULT_AI_BASE_URL)
                .orEmpty()
                .ifBlank { WatcherConfig.DEFAULT_AI_BASE_URL },
            aiModel = plainPrefs.getString(KEY_AI_MODEL, WatcherConfig.DEFAULT_AI_MODEL)
                .orEmpty()
                .ifBlank { WatcherConfig.DEFAULT_AI_MODEL },
            aiApiKey = savedAiKey,
            aiFailOpen = plainPrefs.getBoolean(KEY_AI_FAIL_OPEN, true),
            pushoverAppToken = savedPoApp,
            pushoverPrimaryUserKey = savedPoPri,
            pushoverBackupUserKey = secretPrefs.getString(KEY_PUSHOVER_BACKUP_USER, "").orEmpty(),
            escalationWaitSeconds = plainPrefs.getInt(
                KEY_ESCALATION_WAIT_SECONDS,
                WatcherConfig.DEFAULT_ESCALATION_WAIT_SECONDS,
            ).coerceIn(30, 600),
            digestSchedule = digestSchedule,
            digestHour = plainPrefs.getInt(KEY_DIGEST_HOUR, WatcherConfig.DEFAULT_DIGEST_HOUR).coerceIn(0, 23),
            nightDimStartHour = plainPrefs.getInt(KEY_NIGHT_DIM_START, WatcherConfig.DEFAULT_NIGHT_DIM_START_HOUR).coerceIn(0, 23),
            nightDimEndHour = plainPrefs.getInt(KEY_NIGHT_DIM_END, WatcherConfig.DEFAULT_NIGHT_DIM_END_HOUR).coerceIn(0, 23),
            adminPin = savedAdminPin,
            cloudBaseUrl = migratedCloudBaseUrl,
            cloudEmail = if (cloudGatewayChanged) "" else savedCloudEmail,
            cloudBackupEmail = if (cloudGatewayChanged) "" else plainPrefs.getString(KEY_CLOUD_BACKUP_EMAIL, "").orEmpty(),
            cloudDeviceId = if (cloudGatewayChanged) "" else plainPrefs.getString(KEY_CLOUD_DEVICE_ID, "").orEmpty(),
            cloudDeviceToken = if (cloudGatewayChanged) "" else savedCloudToken,
            cloudEmailVerified = if (cloudGatewayChanged) false else plainPrefs.getBoolean(KEY_CLOUD_EMAIL_VERIFIED, false),
            cloudPhone = if (cloudGatewayChanged) "" else plainPrefs.getString(KEY_CLOUD_PHONE, "").orEmpty(),
            cloudPhoneVerified = if (cloudGatewayChanged) false else plainPrefs.getBoolean(KEY_CLOUD_PHONE_VERIFIED, false),
            cloudTier = if (cloudGatewayChanged) WatcherConfig.DEFAULT_CLOUD_TIER else migratedCloudTier,
            cloudActiveDays = if (cloudGatewayChanged) 0 else plainPrefs.getInt(KEY_CLOUD_ACTIVE_DAYS, 0).coerceAtLeast(0),
            cloudMonthlyAiRemaining = if (cloudGatewayChanged) 20 else plainPrefs.getInt(KEY_CLOUD_AI_REMAINING, 20).coerceAtLeast(0),
            cloudMonthlyVoiceRemaining = if (cloudGatewayChanged) 0 else plainPrefs.getInt(KEY_CLOUD_VOICE_REMAINING, 0).coerceAtLeast(0),
            cloudQuotaResetAt = if (cloudGatewayChanged) "" else plainPrefs.getString(KEY_CLOUD_QUOTA_RESET_AT, "").orEmpty(),
            customTwilioAccountSid = savedTwilioSid,
            customTwilioAuthToken = secretPrefs.getString(KEY_CUSTOM_TWILIO_TOKEN, "").orEmpty(),
            customTwilioFromNumber = plainPrefs.getString(KEY_CUSTOM_TWILIO_FROM, "").orEmpty(),
            customTwilioToNumber = plainPrefs.getString(KEY_CUSTOM_TWILIO_TO, "").orEmpty(),
            telemetryOptIn = plainPrefs.getBoolean(KEY_TELEMETRY_OPT_IN, false),
            telemetryAnonId = anonId,
            appLanguage = plainPrefs.getString(KEY_APP_LANGUAGE, "").orEmpty(),
            alertLanguage = plainPrefs.getString(KEY_ALERT_LANGUAGE, "").orEmpty(),
        )

        // External LAN RTSP cameras own the guard pipeline; the built-in lens is a
        // no-external-camera trial / short-term fallback and is corrected in preferences.
        val normalized = loaded.enforceCameraSourcePolicy()
        if (cloudGatewayChanged) {
            MipoLog.w("Cloud gateway changed; cleared stale cloud sign-in (local data preserved).")
        }
        if (needsSchemaBump || cloudGatewayChanged || normalized != loaded) {
            saveConfig(normalized)
        }
        return normalized
    }

    override fun saveConfig(rawConfig: WatcherConfig) {
        val config = rawConfig.enforceCameraSourcePolicy()
        val clamped = config.screening.clamped()
        val cleanedCameras = config.rtspCameras.map {
            it.copy(name = it.name.trim().ifBlank { "RTSP Camera" }, rtspUrl = it.rtspUrl.trim())
        }.filter { it.rtspUrl.isNotBlank() }

        secretPrefs.edit()
            .putString(KEY_RTSP_URL, cleanedCameras.firstOrNull { it.enabled }?.rtspUrl ?: config.rtspUrl.trim())
            .putString(KEY_RTSP_CAMERAS_JSON, encodeRtspCameras(cleanedCameras))
            .putString(KEY_HEALTHCHECKS_URL, config.healthchecksUrl.trim())
            .putString(KEY_AI_API_KEY, config.aiApiKey.trim())
            .putString(KEY_PUSHOVER_APP_TOKEN, config.pushoverAppToken.trim())
            .putString(KEY_PUSHOVER_PRIMARY_USER, config.pushoverPrimaryUserKey.trim())
            .putString(KEY_PUSHOVER_BACKUP_USER, config.pushoverBackupUserKey.trim())
            .putString(KEY_ADMIN_PIN, config.adminPin.trim())
            .putString(KEY_CLOUD_DEVICE_TOKEN, config.cloudDeviceToken.trim())
            .putString(KEY_CUSTOM_TWILIO_SID, config.customTwilioAccountSid.trim())
            .putString(KEY_CUSTOM_TWILIO_TOKEN, config.customTwilioAuthToken.trim())
            .apply()

        val effectivePrimarySource = if (config.useBuiltInCamera) {
            VideoSourceType.BUILT_IN_CAMERA
        } else {
            VideoSourceType.RTSP
        }

        val persistedCloudBaseUrl = CloudEndpointPolicy.resolveEffectiveBaseUrl(
            allowOverride = BuildConfig.ALLOW_CLOUD_URL_OVERRIDE,
            buildConfigUrl = BuildConfig.CLOUD_BASE_URL,
            urlExplicitlyOverridden = BuildConfig.CLOUD_URL_OVERRIDDEN,
            savedUrl = config.cloudBaseUrl,
        )
        plainPrefs.edit()
            .putInt(KEY_SCHEMA_VERSION, CONFIG_SCHEMA_VERSION)
            .putString(KEY_OPERATING_MODE, OperatingMode.GUARD_SCREEN.name)
            .putString(KEY_BACKEND_MODE, config.backendMode.name)
            .putString(KEY_VERIFICATION_ORDER, config.verificationOrder.name)
            .putBoolean(KEY_USE_BUILT_IN_CAMERA, config.useBuiltInCamera)
            .putString(KEY_VIDEO_SOURCE, effectivePrimarySource.name)
            .putString(KEY_CAMERA_LENS_FACING, config.cameraLensFacing.name)
            .putString(KEY_SENSITIVITY_PRESET, config.sensitivityPreset.name)
            .putBoolean(KEY_CALIBRATION_COMPLETED, config.calibrationCompleted)
            .putString(KEY_CALIBRATED_MODEL_ID, config.calibratedModelId)
            .putString(KEY_CALIBRATED_BACKEND, config.calibratedBackend)
            .putLong(KEY_CALIBRATED_AVG_MS, config.calibratedAvgMs)
            .putInt(KEY_CALIBRATED_WIDTH, config.calibratedWidth)
            .putInt(KEY_CALIBRATED_HEIGHT, config.calibratedHeight)
            .putString(KEY_DEVICE_ID, config.deviceId.trim().ifBlank { WatcherConfig.DEFAULT_HUB_NAME })
            .putLong(KEY_HEARTBEAT_INTERVAL, config.heartbeatIntervalSeconds.coerceAtLeast(60L))
            .putBoolean(KEY_AUTO_START_BOOT, true)
            .putString(KEY_EXCLUSION_ZONES_JSON, encodeExclusionZones(config.exclusionZones))
            .putString(KEY_AI_BASE_URL, config.aiBaseUrl.trim().ifBlank { WatcherConfig.DEFAULT_AI_BASE_URL })
            .putString(KEY_AI_MODEL, config.aiModel.trim().ifBlank { WatcherConfig.DEFAULT_AI_MODEL })
            .putBoolean(KEY_AI_FAIL_OPEN, config.aiFailOpen)
            .putInt(KEY_ESCALATION_WAIT_SECONDS, config.escalationWaitSeconds.coerceIn(30, 600))
            .putString(KEY_DIGEST_SCHEDULE, config.digestSchedule.name)
            .putInt(KEY_DIGEST_HOUR, config.digestHour.coerceIn(0, 23))
            .putInt(KEY_NIGHT_DIM_START, config.nightDimStartHour.coerceIn(0, 23))
            .putInt(KEY_NIGHT_DIM_END, config.nightDimEndHour.coerceIn(0, 23))
            .putFloat(KEY_CONF_THRESHOLD, clamped.confThreshold)
            .putFloat(KEY_ASPECT_RATIO, clamped.aspectRatioThreshold)
            .putFloat(KEY_DWELL_SECONDS, clamped.dwellSeconds.toFloat())
            .putFloat(KEY_DWELL_GRACE, clamped.dwellGraceSeconds.toFloat())
            .putFloat(KEY_COOLDOWN_SECONDS, clamped.cooldownSeconds.toFloat())
            .putInt(KEY_GRACE_COUNTDOWN_SECONDS, clamped.graceCountdownSeconds)
            .putFloat(KEY_SAMPLE_FPS, clamped.sampleFps.toFloat())
            .putInt(KEY_BURST_FRAMES, clamped.burstFrames)
            .putFloat(KEY_BURST_INTERVAL, clamped.burstIntervalSeconds.toFloat())
            .putBoolean(KEY_FRAME_DIFF_ENABLED, clamped.frameDiffEnabled)
            .putFloat(KEY_FRAME_DIFF_THRESHOLD, clamped.frameDiffThreshold)
            .putFloat(KEY_FRAME_DIFF_MAX_SKIP, clamped.frameDiffMaxSkipSeconds.toFloat())
            .putString(KEY_CLOUD_BASE_URL, persistedCloudBaseUrl)
            .putString(KEY_CLOUD_EMAIL, config.cloudEmail.trim())
            .putString(KEY_CLOUD_BACKUP_EMAIL, config.cloudBackupEmail.trim())
            .putString(KEY_CLOUD_DEVICE_ID, config.cloudDeviceId.trim())
            .putBoolean(KEY_CLOUD_EMAIL_VERIFIED, config.cloudEmailVerified)
            .putString(KEY_CLOUD_PHONE, config.cloudPhone.trim())
            .putBoolean(KEY_CLOUD_PHONE_VERIFIED, config.cloudPhoneVerified)
            .putString(KEY_CLOUD_TIER, config.cloudTier.ifBlank { WatcherConfig.DEFAULT_CLOUD_TIER })
            .putInt(KEY_CLOUD_ACTIVE_DAYS, config.cloudActiveDays.coerceAtLeast(0))
            .putInt(KEY_CLOUD_AI_REMAINING, config.cloudMonthlyAiRemaining.coerceAtLeast(0))
            .putInt(KEY_CLOUD_VOICE_REMAINING, config.cloudMonthlyVoiceRemaining.coerceAtLeast(0))
            .putString(KEY_CLOUD_QUOTA_RESET_AT, config.cloudQuotaResetAt.trim())
            .putString(KEY_CUSTOM_TWILIO_FROM, config.customTwilioFromNumber.trim())
            .putString(KEY_CUSTOM_TWILIO_TO, config.customTwilioToNumber.trim())
            .putBoolean(KEY_TELEMETRY_OPT_IN, config.telemetryOptIn)
            .putString(KEY_APP_LANGUAGE, config.appLanguage.trim())
            .putString(KEY_ALERT_LANGUAGE, config.alertLanguage.trim())
            .apply()

        try {
            DirectBootHeartbeatStore(appContext).syncFrom(config.copy(cloudBaseUrl = persistedCloudBaseUrl))
        } catch (_: Exception) {
            // Keep CE config save resilient in headless JVM unit tests / restricted contexts.
        }
    }

    override fun loadLastDigestPeriodKey(): String =
        plainPrefs.getString(KEY_LAST_DIGEST_PERIOD, "").orEmpty()

    override fun saveLastDigestPeriodKey(periodKey: String) {
        plainPrefs.edit().putString(KEY_LAST_DIGEST_PERIOD, periodKey).apply()
    }

    override fun loadLastHeartbeat(): PersistedHeartbeat {
        val at = plainPrefs.getString(KEY_LAST_HEARTBEAT_AT, "").orEmpty()
        val ok = if (plainPrefs.contains(KEY_LAST_HEARTBEAT_OK)) {
            plainPrefs.getBoolean(KEY_LAST_HEARTBEAT_OK, false)
        } else {
            null
        }
        val detail = plainPrefs.getString(KEY_LAST_HEARTBEAT_DETAIL, "").orEmpty()
        return PersistedHeartbeat(at = at, ok = ok, detail = detail)
    }

    override fun saveLastHeartbeat(at: String, ok: Boolean, detail: String) {
        plainPrefs.edit()
            .putString(KEY_LAST_HEARTBEAT_AT, at)
            .putBoolean(KEY_LAST_HEARTBEAT_OK, ok)
            .putString(KEY_LAST_HEARTBEAT_DETAIL, detail.take(160))
            .apply()
    }

    override fun loadLastTelemetryDate(): String =
        plainPrefs.getString(KEY_LAST_TELEMETRY_DATE, "").orEmpty()

    override fun saveLastTelemetryDate(dateKey: String) {
        plainPrefs.edit().putString(KEY_LAST_TELEMETRY_DATE, dateKey).apply()
    }

    override fun loadByokFallbackNotice(): String =
        plainPrefs.getString(KEY_BYOK_FALLBACK_NOTICE, "").orEmpty()

    override fun loadByokFallbackLastNotifiedMs(): Long =
        plainPrefs.getLong(KEY_BYOK_FALLBACK_LAST_MS, 0L)

    override fun recordByokFallbackNotice(nowMs: Long, notice: String) {
        plainPrefs.edit()
            .putLong(KEY_BYOK_FALLBACK_LAST_MS, nowMs)
            .putString(KEY_BYOK_FALLBACK_NOTICE, notice.take(280))
            .apply()
    }

    override fun clearByokFallbackNotice() {
        plainPrefs.edit()
            .remove(KEY_BYOK_FALLBACK_NOTICE)
            .apply()
    }

    /**
     * Ensures a 6-digit PIN exists for the LAN Web Admin (`:8080`) browser login ONLY
     * (never prompted on the Guard Screen phone display).
     */
    fun ensureWebAdminPin(): String {
        val current = secretPrefs.getString(KEY_ADMIN_PIN, "").orEmpty().trim()
        if (AdminPinHelper.isValidPin(current)) return current
        val generated = AdminPinHelper.generateRandomPin()
        secretPrefs.edit().putString(KEY_ADMIN_PIN, generated).apply()
        return generated
    }

    fun updateWebAdminPin(newPin: String): Boolean {
        val trimmed = newPin.trim()
        if (!AdminPinHelper.isValidPin(trimmed)) return false
        secretPrefs.edit().putString(KEY_ADMIN_PIN, trimmed).apply()
        return true
    }

    private fun encodeExclusionZones(zones: List<ExclusionZone>): String {
        val arr = JSONArray()
        for (z in zones) {
            val n = z.normalized()
            val ptsArr = JSONArray()
            for (pt in n.points) {
                ptsArr.put(
                    JSONObject().apply {
                        put("x", pt.x.toDouble())
                        put("y", pt.y.toDouble())
                    },
                )
            }
            arr.put(
                JSONObject().apply {
                    put("id", n.id)
                    put("label", n.label)
                    put("source_id", n.sourceId)
                    put("x1", n.x1.toDouble())
                    put("y1", n.y1.toDouble())
                    put("x2", n.x2.toDouble())
                    put("y2", n.y2.toDouble())
                    put("points", ptsArr)
                },
            )
        }
        return arr.toString()
    }

    private fun decodeExclusionZones(raw: String?): List<ExclusionZone> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pts = buildList {
                        val ptsArr = o.optJSONArray("points")
                        if (ptsArr != null) {
                            for (j in 0 until minOf(ptsArr.length(), 8)) {
                                val p = ptsArr.optJSONObject(j) ?: continue
                                add(
                                    com.openmipo.hub.core.ZonePoint(
                                        x = p.optDouble("x", 0.0).toFloat(),
                                        y = p.optDouble("y", 0.0).toFloat(),
                                    ),
                                )
                            }
                        }
                    }
                    add(
                        ExclusionZone(
                            id = o.optString("id").ifBlank { "zone-$i" },
                            label = o.optString("label").ifBlank { "Rest Zone" },
                            x1 = o.optDouble("x1", 0.0).toFloat(),
                            y1 = o.optDouble("y1", 0.0).toFloat(),
                            x2 = o.optDouble("x2", 0.0).toFloat(),
                            y2 = o.optDouble("y2", 0.0).toFloat(),
                            sourceId = o.optString("source_id", "").trim(),
                            points = pts,
                        ).normalized(),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun encodeRtspCameras(cameras: List<RtspCameraConfig>): String {
        val arr = JSONArray()
        for (cam in cameras) {
            arr.put(
                JSONObject().apply {
                    put("id", cam.id)
                    put("name", cam.name)
                    put("rtspUrl", cam.rtspUrl)
                    put("enabled", cam.enabled)
                    put("hardwareUuid", cam.hardwareUuid)
                },
            )
        }
        return arr.toString()
    }

    private fun decodeRtspCameras(raw: String?): List<RtspCameraConfig> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("rtspUrl").trim()
                    if (url.isBlank()) continue
                    add(
                        RtspCameraConfig(
                            id = obj.optString("id").ifBlank { "rtsp-$i" },
                            name = obj.optString("name").ifBlank { "RTSP Camera ${i + 1}" },
                            rtspUrl = url,
                            enabled = obj.optBoolean("enabled", true),
                            hardwareUuid = obj.optString("hardwareUuid", ""),
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private fun getOrCreatePlainPrefs(context: Context): SharedPreferences {
        cachedPlainPrefs?.let { return it }
        return synchronized(prefsLock) {
            cachedPlainPrefs ?: context.getSharedPreferences(PLAIN_PREFS_NAME, Context.MODE_PRIVATE)
                .also { cachedPlainPrefs = it }
        }
    }

    @Suppress("DEPRECATION")
    private fun getOrCreateEncryptedPrefs(context: Context): SharedPreferences {
        cachedSecretPrefs?.let { return it }
        return synchronized(prefsLock) {
            cachedSecretPrefs ?: createEncryptedPrefs(context).also { cachedSecretPrefs = it }
        }
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefs(context: Context): SharedPreferences {
        return try {
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            EncryptedSharedPreferences.create(
                SECRET_PREFS_NAME,
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Exception) {
            // If Keystore is corrupted after OEM backup/restore, wipe secret prefs and retry once
            context.deleteSharedPreferences(SECRET_PREFS_NAME)
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            EncryptedSharedPreferences.create(
                SECRET_PREFS_NAME,
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
    }

    private inline fun <reified T : Enum<T>> parseEnumOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            fallback
        }
    }

    companion object {
        private const val CONFIG_SCHEMA_VERSION = 9
        private val prefsLock = Any()

        @Volatile
        private var cachedPlainPrefs: SharedPreferences? = null

        @Volatile
        private var cachedSecretPrefs: SharedPreferences? = null

        fun resetAlgorithmDefaults(current: WatcherConfig): WatcherConfig = current.copy(
            sensitivityPreset = SensitivityPreset.BALANCED,
            screening = ScreeningConfig(
                confThreshold = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
                aspectRatioThreshold = ScreeningConfig.DEFAULT_ASPECT_RATIO_THRESHOLD,
                dwellSeconds = ScreeningConfig.DEFAULT_DWELL_SECONDS,
                dwellGraceSeconds = ScreeningConfig.DEFAULT_DWELL_GRACE_SECONDS,
                cooldownSeconds = ScreeningConfig.DEFAULT_COOLDOWN_SECONDS,
                graceCountdownSeconds = ScreeningConfig.DEFAULT_GRACE_COUNTDOWN_SECONDS,
                sampleFps = current.screening.sampleFps,
                burstFrames = ScreeningConfig.DEFAULT_BURST_FRAMES,
                burstIntervalSeconds = ScreeningConfig.DEFAULT_BURST_INTERVAL_SECONDS,
                frameDiffEnabled = true,
                frameDiffThreshold = ScreeningConfig.DEFAULT_FRAME_DIFF_THRESHOLD,
                frameDiffMaxSkipSeconds = ScreeningConfig.DEFAULT_FRAME_DIFF_MAX_SKIP_SECONDS,
                useNnapi = false,
            ).clamped(),
        )
        private const val KEY_SCHEMA_VERSION = "schema_version"
        private const val KEY_USE_BUILT_IN_CAMERA = "use_built_in_camera"
        private const val KEY_RTSP_CAMERAS_JSON = "rtsp_cameras_json"
        private const val PLAIN_PREFS_NAME = "openmipo_hub_config"
        private const val SECRET_PREFS_NAME = "openmipo_hub_secrets"

        private const val KEY_OPERATING_MODE = "operating_mode"
        private const val KEY_BACKEND_MODE = "backend_mode"
        private const val KEY_VERIFICATION_ORDER = "verification_order"
        private const val KEY_VIDEO_SOURCE = "video_source"
        private const val KEY_CAMERA_LENS_FACING = "camera_lens_facing"
        private const val KEY_SENSITIVITY_PRESET = "sensitivity_preset"
        private const val KEY_CALIBRATION_COMPLETED = "calibration_completed"
        private const val KEY_CALIBRATED_MODEL_ID = "calibrated_model_id"
        private const val KEY_CALIBRATED_BACKEND = "calibrated_backend"
        private const val KEY_CALIBRATED_AVG_MS = "calibrated_avg_ms"
        private const val KEY_CALIBRATED_WIDTH = "calibrated_width"
        private const val KEY_CALIBRATED_HEIGHT = "calibrated_height"
        private const val KEY_RTSP_URL = "rtsp_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_HEALTHCHECKS_URL = "healthchecks_url"
        private const val KEY_HEARTBEAT_INTERVAL = "heartbeat_interval_seconds"
        private const val KEY_AUTO_START_BOOT = "auto_start_boot"

        private const val KEY_CONF_THRESHOLD = "conf_threshold"
        private const val KEY_ASPECT_RATIO = "aspect_ratio_threshold"
        private const val KEY_DWELL_SECONDS = "dwell_seconds"
        private const val KEY_DWELL_GRACE = "dwell_grace_seconds"
        private const val KEY_COOLDOWN_SECONDS = "cooldown_seconds"
        private const val KEY_GRACE_COUNTDOWN_SECONDS = "grace_countdown_seconds"
        private const val KEY_SAMPLE_FPS = "sample_fps"
        private const val KEY_BURST_FRAMES = "burst_frames"
        private const val KEY_BURST_INTERVAL = "burst_interval_seconds"
        private const val KEY_FRAME_DIFF_ENABLED = "frame_diff_enabled"
        private const val KEY_FRAME_DIFF_THRESHOLD = "frame_diff_threshold"
        private const val KEY_FRAME_DIFF_MAX_SKIP = "frame_diff_max_skip"
        private const val KEY_EXCLUSION_ZONES_JSON = "exclusion_zones_json"
        private const val KEY_AI_BASE_URL = "ai_base_url"
        private const val KEY_AI_MODEL = "ai_model"
        private const val KEY_AI_API_KEY = "ai_api_key"
        private const val KEY_AI_FAIL_OPEN = "ai_fail_open"
        private const val KEY_PUSHOVER_APP_TOKEN = "pushover_app_token"
        private const val KEY_PUSHOVER_PRIMARY_USER = "pushover_primary_user_key"
        private const val KEY_PUSHOVER_BACKUP_USER = "pushover_backup_user_key"
        private const val KEY_ESCALATION_WAIT_SECONDS = "escalation_wait_seconds"
        private const val KEY_DIGEST_SCHEDULE = "digest_schedule"
        private const val KEY_DIGEST_HOUR = "digest_hour"
        private const val KEY_LAST_DIGEST_PERIOD = "last_digest_period_key"
        private const val KEY_NIGHT_DIM_START = "night_dim_start_hour"
        private const val KEY_NIGHT_DIM_END = "night_dim_end_hour"
        private const val KEY_ADMIN_PIN = "admin_pin"
        private const val KEY_LAST_HEARTBEAT_AT = "last_heartbeat_at"
        private const val KEY_LAST_HEARTBEAT_OK = "last_heartbeat_ok"
        private const val KEY_LAST_HEARTBEAT_DETAIL = "last_heartbeat_detail"
        private const val KEY_CLOUD_BASE_URL = "cloud_base_url"
        private const val KEY_CLOUD_EMAIL = "cloud_email"
        private const val KEY_CLOUD_BACKUP_EMAIL = "cloud_backup_email"
        private const val KEY_CLOUD_DEVICE_ID = "cloud_device_id"
        private const val KEY_CLOUD_DEVICE_TOKEN = "cloud_device_token"
        private const val KEY_CLOUD_EMAIL_VERIFIED = "cloud_email_verified"
        private const val KEY_CLOUD_PHONE = "cloud_phone"
        private const val KEY_CLOUD_PHONE_VERIFIED = "cloud_phone_verified"
        private const val KEY_CLOUD_TIER = "cloud_tier"
        private const val KEY_CLOUD_ACTIVE_DAYS = "cloud_active_days"
        private const val KEY_CLOUD_AI_REMAINING = "cloud_ai_remaining"
        private const val KEY_CLOUD_VOICE_REMAINING = "cloud_voice_remaining"
        private const val KEY_CLOUD_QUOTA_RESET_AT = "cloud_quota_reset_at"
        private const val KEY_CUSTOM_TWILIO_SID = "custom_twilio_sid"
        private const val KEY_CUSTOM_TWILIO_TOKEN = "custom_twilio_token"
        private const val KEY_CUSTOM_TWILIO_FROM = "custom_twilio_from"
        private const val KEY_CUSTOM_TWILIO_TO = "custom_twilio_to"
        private const val KEY_TELEMETRY_OPT_IN = "telemetry_opt_in"
        private const val KEY_TELEMETRY_ANON_ID = "telemetry_anon_id"
        private const val KEY_LAST_TELEMETRY_DATE = "last_telemetry_date"
        private const val KEY_BYOK_FALLBACK_LAST_MS = "byok_fallback_last_ms"
        private const val KEY_BYOK_FALLBACK_NOTICE = "byok_fallback_notice"
        private const val KEY_APP_LANGUAGE = "app_language"
        private const val KEY_ALERT_LANGUAGE = "alert_language"
    }
}
