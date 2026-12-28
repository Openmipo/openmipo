package com.openmipo.hub.server

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.openmipo.hub.BuildConfig
import com.openmipo.hub.alert.OpenAiVisionVerifier
import com.openmipo.hub.alert.PushoverClient
import com.openmipo.hub.alert.PushoverEscalator
import com.openmipo.hub.cloud.HeartbeatClient
import com.openmipo.hub.core.ActivitySchemaExporter
import com.openmipo.hub.core.BackendMode
import com.openmipo.hub.core.DigestHtmlFormatter
import com.openmipo.hub.core.DigestSchedule
import com.openmipo.hub.core.ExclusionZone
import com.openmipo.hub.core.HeartbeatStatusFormatter
import com.openmipo.hub.core.OperatingMode
import com.openmipo.hub.core.QrLoginTokenManager
import com.openmipo.hub.core.UrlMasker
import com.openmipo.hub.core.VerificationOrder
import com.openmipo.hub.core.VideoSourceType
import com.openmipo.hub.service.EdgeWatcherService
import com.openmipo.hub.service.HubAppController
import com.openmipo.hub.service.WatcherState
import com.openmipo.hub.storage.FalsePositiveStore
import com.openmipo.hub.storage.MipoLocalDatabase
import com.openmipo.hub.storage.PromptConfigRepository
import com.openmipo.hub.storage.RulesConfigRepository
import com.openmipo.hub.storage.SecureConfigStore
import com.openmipo.hub.util.MipoLog
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class CameraSnapshotEntry(
    val sourceId: String,
    val label: String,
    val isBuiltIn: Boolean,
    val rawJpeg: ByteArray,
    val overlayJpeg: ByteArray?,
    val updatedAtMs: Long,
)

/**
 * Process-scoped host for the Milestone 1.5 embedded LAN Web Admin server (`:8080`).
 * Keeps device pause/resume/restart, thermal status, exclusion-zone editing, and tests
 * reachable over home Wi-Fi whether the watcher is currently active or paused.
 */
object WebAdminServerHost {
    @Volatile
    private var server: LocalWebServer? = null

    @Volatile
    private var mdns: MdnsAdvertiser? = null

    private val snapshotsBySource = ConcurrentHashMap<String, CameraSnapshotEntry>()
    private val qrTokenManager = QrLoginTokenManager()

    @Volatile
    var serviceStartedAtMs: Long = 0L

    /** Last time the Web Admin live-view page actually requested a camera snapshot. */
    @Volatile
    private var lastSnapshotRequestElapsedMs: Long = 0L

    private const val LIVE_VIEWER_ACTIVE_WINDOW_MS = 9_000L

    /**
     * True while someone is watching the LAN Web Admin live view. The watcher uses this to
     * temporarily bypass the static-room frame gate so the 17-point preview keeps moving.
     */
    fun hasRecentLiveViewerRequest(
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        val last = lastSnapshotRequestElapsedMs
        return last > 0L && (nowElapsedMs - last) in 0L..LIVE_VIEWER_ACTIVE_WINDOW_MS
    }

    fun putSnapshot(
        sourceId: String,
        label: String,
        isBuiltIn: Boolean,
        rawJpeg: ByteArray,
        overlayJpeg: ByteArray?,
    ) {
        snapshotsBySource[sourceId] = CameraSnapshotEntry(
            sourceId = sourceId,
            label = label,
            isBuiltIn = isBuiltIn,
            rawJpeg = rawJpeg,
            overlayJpeg = overlayJpeg,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    fun clearSnapshots() {
        snapshotsBySource.clear()
        lastSnapshotRequestElapsedMs = 0L
    }

    fun listSnapshotSources(): List<CameraSnapshotEntry> =
        snapshotsBySource.values.sortedWith(compareBy<CameraSnapshotEntry> { it.isBuiltIn }.thenBy { it.label })

    fun getSnapshotFor(sourceId: String?, overlay: Boolean): ByteArray? {
        lastSnapshotRequestElapsedMs = SystemClock.elapsedRealtime()
        val entry = if (!sourceId.isNullOrBlank()) {
            snapshotsBySource[sourceId]
        } else {
            listSnapshotSources().firstOrNull()
        } ?: return null
        return if (overlay) entry.overlayJpeg ?: entry.rawJpeg else entry.rawJpeg
    }

    fun isRunning(): Boolean = server?.isRunning == true

    fun localLanUrl(): String {
        val ip = findLocalIpv4Address() ?: "192.168.x.x"
        val port = server?.boundPort ?: LocalWebServer.DEFAULT_PORT
        return "http://$ip:$port"
    }

    /**
     * Returns a LAN URL containing a short-lived fragment token (`#qr=...`) so family members
     * can scan the Hub screen with their primary phone camera and sign in without typing a PIN.
     */
    fun localQrLoginUrl(forceRotate: Boolean = false): String {
        val token = if (forceRotate) qrTokenManager.rotateToken() else qrTokenManager.getOrRotateToken()
        return "${localLanUrl()}/#qr=$token"
    }

    fun verifyQrToken(token: String): Boolean = qrTokenManager.verifyToken(token)

    fun rotateQrToken() {
        qrTokenManager.rotateToken()
    }

    @Synchronized
    fun ensureStarted(context: Context) {
        if (server?.isRunning == true) return
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        store.ensureWebAdminPin()
        val db = MipoLocalDatabase.getInstance(appCtx)
        val fpStore = FalsePositiveStore(appCtx)

        val apiHandler = AndroidWebAdminHandler(appCtx, store, db, fpStore)
        val srv = LocalWebServer(
            port = LocalWebServer.DEFAULT_PORT,
            handler = apiHandler,
            allowedHostsProvider = { buildAllowedHosts() },
        )
        srv.start()
        if (srv.isRunning) {
            server = srv
            mdns = MdnsAdvertiser(appCtx).also { it.register(srv.boundPort) }
        }
    }

    fun buildAllowedHosts(): Set<String> {
        val hosts = mutableSetOf("localhost", "127.0.0.1", "openmipo.local", "mipo.local", "mipohome.local")
        findLocalIpv4Address()?.let { hosts += it }
        return hosts
    }

    fun findLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}

private class AndroidWebAdminHandler(
    private val context: Context,
    private val store: SecureConfigStore,
    private val db: MipoLocalDatabase,
    private val fpStore: FalsePositiveStore,
) : WebAdminApiHandler {

    override fun getStaticAsset(path: String): Pair<String, ByteArray>? {
        val clean = path.trimStart('/')
        val mime = when {
            clean.endsWith(".html") -> "text/html; charset=utf-8"
            clean.endsWith(".js") -> "application/javascript; charset=utf-8"
            clean.endsWith(".css") -> "text/css; charset=utf-8"
            clean.endsWith(".json") -> "application/json; charset=utf-8"
            clean.endsWith(".svg") -> "image/svg+xml"
            clean.endsWith(".png") -> "image/png"
            clean.endsWith(".jpg") || clean.endsWith(".jpeg") -> "image/jpeg"
            clean.endsWith(".webp") -> "image/webp"
            else -> "application/octet-stream"
        }
        return try {
            context.assets.open("web-admin/$clean").use { it.readBytes() }.let { mime to it }
        } catch (_: Exception) {
            null
        }
    }

    override fun verifyPin(pin: String): Boolean {
        val expected = store.ensureWebAdminPin()
        return pin.isNotBlank() && pin == expected
    }

    override fun verifyQrToken(token: String): Boolean = WebAdminServerHost.verifyQrToken(token)

    override fun getStatusJson(): String {
        val cfg = store.loadConfig()
        val st = WatcherState.state.value
        val uptimeSec = if (st.isRunning && WebAdminServerHost.serviceStartedAtMs > 0L) {
            ((System.currentTimeMillis() - WebAdminServerHost.serviceStartedAtMs) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
        val cameraGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val fsiGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() ?: true
        } else {
            true
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val battIgnored = pm.isIgnoringBatteryOptimizations(context.packageName)

        val rules = RulesConfigRepository(context).load()
        return JSONObject().apply {
            put("app_version", BuildConfig.VERSION_NAME)
            put("home_name", cfg.deviceId)
            put("operating_mode", cfg.operatingMode.name)
            put("backend_mode", cfg.backendMode.name)
            put("video_source", cfg.videoSource.name)
            put("active_sources", cfg.activeSourceSummary())
            put("video_status", st.sourceStatus)
            put("model_status", st.modelStatus)
            put("model_id", rules.model.id)
            put("prolonged_down_override_seconds", rules.safety.prolongedDownOverrideSeconds)
            put("watcher_running", st.isRunning)
            put("uptime_seconds", uptimeSec)
            put("effective_fps", st.effectiveFps)
            put("last_inference_ms", st.lastInferenceMs)
            put("frames_processed", st.framesProcessed)
            put("frames_skipped_by_diff", st.framesSkippedByDiff)
            put("current_dwell_seconds", st.dwellSeconds)
            put("active_escalations", st.activeEscalationCount)
            put("last_alert_summary", st.lastAlertSummary)
            put(
                "pipeline_health",
                JSONObject().apply {
                    put("is_healthy", st.pipelineHealthStatus.name == "OK")
                    put("state", st.pipelineHealthStatus.name)
                    put("last_frame_age_seconds", JSONObject.NULL)
                },
            )
            put(
                "battery",
                JSONObject().apply {
                    put("percent", st.batteryPercent)
                    put("is_charging", st.isCharging)
                    put("temp_celsius", st.batteryTempC.toDouble())
                    put("thermal_state", st.thermalState.name)
                },
            )
            put(
                "permissions",
                JSONObject().apply {
                    put("camera_granted", cameraGranted)
                    put("notifications_granted", notifGranted)
                    put("full_screen_intent_granted", fsiGranted)
                    put("battery_optimization_ignored", battIgnored)
                },
            )
            val hbDisplay = HeartbeatStatusFormatter.resolve(
                isConfigured = if (cfg.isCloudModeSelected()) cfg.isCloudRegistered() else cfg.isHealthchecksConfigured(),
                isWatcherRunning = st.isRunning,
                lastHeartbeatAt = st.lastHeartbeatAt,
                lastHeartbeatOk = st.lastHeartbeatOk,
                lastHeartbeatDetail = st.lastHeartbeatDetail,
            )
            put("heartbeat_state", hbDisplay.state.name)
            put("heartbeat_label", hbDisplay.label)
            put("heartbeat_detail", hbDisplay.detail)
            put("last_heartbeat_at", st.lastHeartbeatAt.ifBlank { JSONObject.NULL })
            put("last_heartbeat_ok", st.lastHeartbeatOk ?: JSONObject.NULL)
            put("fp_refs_count", fpStore.count())
            put("pushover_configured", cfg.isPushoverConfigured())
            put("ai_configured", cfg.isAiConfigured())
            put("escalation_wait_seconds", cfg.escalationWaitSeconds)
            put("alert_channel_summary", cfg.alertChannelSummary())
            put("cloud_mode_selected", cfg.isCloudModeSelected())
            put("cloud_registered", cfg.isCloudRegistered())
            put("cloud_email", cfg.cloudEmail)
            put("cloud_email_verified", cfg.cloudEmailVerified)
            put("cloud_active", cfg.isCloudActive())
            put("cloud_tier", cfg.cloudTier)
            put("cloud_active_days", cfg.cloudActiveDays)
            put("cloud_quota_remaining", cfg.cloudMonthlyAiRemaining)
            put("cloud_voice_quota_remaining", cfg.cloudMonthlyVoiceRemaining)
            put("telemetry_opt_in", cfg.telemetryOptIn)
            put("custom_key_notice", st.byokFallbackNotice.ifBlank { JSONObject.NULL })
            val sourcesArr = JSONArray()
            for (snap in WebAdminServerHost.listSnapshotSources()) {
                sourcesArr.put(
                    JSONObject().apply {
                        put("id", snap.sourceId)
                        put("label", snap.label)
                        put("is_built_in", snap.isBuiltIn)
                    },
                )
            }
            put("snapshot_sources", sourcesArr)
            put("lan_sensors", JSONArray())
        }.toString()
    }

    override fun getSnapshotJpeg(overlay: Boolean, sourceId: String?): ByteArray? =
        WebAdminServerHost.getSnapshotFor(sourceId, overlay)

    override fun getConfigJson(): String {
        val cfg = store.loadConfig()
        val zonesArr = JSONArray()
        for (z in cfg.exclusionZones) {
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
            zonesArr.put(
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
        return JSONObject().apply {
            put("home_name", cfg.deviceId)
            put("operating_mode", cfg.operatingMode.name)
            put("backend_mode", cfg.backendMode.name)
            put("verification_order", cfg.verificationOrder.name)
            put("video_source", cfg.videoSource.name)
            put("use_built_in_camera", cfg.useBuiltInCamera)
            put("rtsp_url_masked", UrlMasker.mask(cfg.rtspUrl))
            put("has_rtsp_url", cfg.rtspUrl.isNotBlank())
            put("show_sos_button_on_guard_screen", cfg.showSosButtonOnGuardScreen)
            put("sos_hold_to_trigger", cfg.sosHoldToTrigger)
            put("app_language", cfg.appLanguage)
            put("alert_language", cfg.alertLanguage)
            put("night_dim_start", String.format("%02d:00", cfg.nightDimStartHour))
            put("night_dim_end", String.format("%02d:00", cfg.nightDimEndHour))
            put("auto_start_on_boot", true)
            put("exclusion_zones", zonesArr)
            put(
                "screening",
                JSONObject().apply {
                    put("conf_threshold", cfg.screening.confThreshold.toDouble())
                    put("aspect_ratio_threshold", cfg.screening.aspectRatioThreshold.toDouble())
                    put("dwell_seconds", cfg.screening.dwellSeconds)
                    put("cooldown_seconds", cfg.screening.cooldownSeconds)
                    put("grace_countdown_seconds", cfg.screening.graceCountdownSeconds)
                    put("sample_fps", cfg.screening.sampleFps)
                },
            )
            put(
                "self_managed",
                JSONObject().apply {
                    put("ai_base_url", cfg.aiBaseUrl)
                    put("ai_model", cfg.aiModel)
                    put("has_ai_api_key", cfg.aiApiKey.isNotBlank())
                    put("ai_fail_open", cfg.aiFailOpen)
                    put("has_pushover_app_token", cfg.pushoverAppToken.isNotBlank())
                    put("has_pushover_primary_key", cfg.pushoverPrimaryUserKey.isNotBlank())
                    put("has_pushover_backup_key", cfg.pushoverBackupUserKey.isNotBlank())
                    put("escalation_wait_seconds", cfg.escalationWaitSeconds)
                    put("digest_schedule", cfg.digestSchedule.name)
                    put("digest_hour", cfg.digestHour)
                    put("has_healthchecks_url", cfg.healthchecksUrl.isNotBlank())
                    put("healthchecks_url", cfg.healthchecksUrl)
                },
            )
            put(
                "cloud",
                JSONObject().apply {
                    put("base_url", cfg.cloudBaseUrl)
                    put("email", cfg.cloudEmail)
                    put("backup_email", cfg.cloudBackupEmail)
                    put("registered", cfg.isCloudRegistered())
                    put("email_verified", cfg.cloudEmailVerified)
                    put("tier", cfg.cloudTier)
                    put("quota_remaining", cfg.cloudMonthlyAiRemaining)
                    put("voice_quota_remaining", cfg.cloudMonthlyVoiceRemaining)
                    put("phone", cfg.cloudPhone)
                    put("phone_verified", cfg.cloudPhoneVerified)
                },
            )
        }.toString()
    }

    override fun updateConfig(bodyJson: String): Pair<Boolean, String> {
        return try {
            val obj = JSONObject(bodyJson)
            var cfg = store.loadConfig()

            obj.optString("home_name", "").takeIf { it.isNotBlank() }?.let {
                cfg = cfg.copy(deviceId = it.trim().take(48))
            }
            obj.optString("operating_mode", "").takeIf { it.isNotBlank() }?.let {
                runCatching { OperatingMode.valueOf(it) }.getOrNull()?.let { m -> cfg = cfg.copy(operatingMode = m) }
            }
            obj.optString("backend_mode", "").takeIf { it.isNotBlank() }?.let { rawMode ->
                val resolvedMode = when (rawMode.trim().uppercase(Locale.US)) {
                    "CLOUD", "FREE_BETA_CLOUD" -> BackendMode.FREE_BETA_CLOUD
                    "PURE_LOCAL", "SELF_MANAGED" -> BackendMode.SELF_MANAGED
                    else -> runCatching { BackendMode.valueOf(rawMode.trim()) }.getOrNull()
                }
                if (resolvedMode != null) {
                    cfg = cfg.copy(backendMode = resolvedMode)
                }
            }
            obj.optString("verification_order", "").takeIf { it.isNotBlank() }?.let {
                runCatching { VerificationOrder.valueOf(it) }.getOrNull()?.let { m -> cfg = cfg.copy(verificationOrder = m) }
            }
            if (obj.has("use_built_in_camera")) {
                val useCam = obj.optBoolean("use_built_in_camera", cfg.useBuiltInCamera)
                cfg = cfg.copy(
                    useBuiltInCamera = useCam,
                    videoSource = if (useCam) VideoSourceType.BUILT_IN_CAMERA else VideoSourceType.RTSP,
                )
            }
            if (obj.has("show_sos_button_on_guard_screen")) {
                cfg = cfg.copy(showSosButtonOnGuardScreen = obj.optBoolean("show_sos_button_on_guard_screen", true))
            }
            if (obj.has("sos_hold_to_trigger")) {
                cfg = cfg.copy(sosHoldToTrigger = obj.optBoolean("sos_hold_to_trigger", true))
            }
            if (obj.has("app_language") && !obj.isNull("app_language")) {
                cfg = cfg.copy(appLanguage = obj.optString("app_language", "").trim().take(8))
            }
            if (obj.has("alert_language") && !obj.isNull("alert_language")) {
                cfg = cfg.copy(alertLanguage = obj.optString("alert_language", "").trim().take(8))
            }
            obj.optString("night_dim_start", "").takeIf { it.isNotBlank() }?.let { s ->
                s.substringBefore(':').toIntOrNull()?.let { h -> cfg = cfg.copy(nightDimStartHour = h.coerceIn(0, 23)) }
            }
            obj.optString("night_dim_end", "").takeIf { it.isNotBlank() }?.let { s ->
                s.substringBefore(':').toIntOrNull()?.let { h -> cfg = cfg.copy(nightDimEndHour = h.coerceIn(0, 23)) }
            }
            if (obj.has("new_admin_pin") && !obj.isNull("new_admin_pin")) {
                val pin = obj.optString("new_admin_pin").trim()
                if (pin.isNotEmpty()) {
                    if (!store.updateWebAdminPin(pin)) {
                        return false to "Admin PIN must be exactly 6 digits."
                    }
                    WebAdminServerHost.rotateQrToken()
                }
            }
            obj.optJSONArray("exclusion_zones")?.let { arr ->
                val zones = buildList {
                    for (i in 0 until minOf(arr.length(), 18)) {
                        val z = arr.optJSONObject(i) ?: continue
                        val pts = buildList {
                            val ptsArr = z.optJSONArray("points")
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
                                id = z.optString("id").ifBlank { "zone_${i + 1}" },
                                label = z.optString("label").ifBlank { "Rest Zone ${i + 1}" }.take(32),
                                x1 = z.optDouble("x1", 0.0).toFloat(),
                                y1 = z.optDouble("y1", 0.0).toFloat(),
                                x2 = z.optDouble("x2", 0.0).toFloat(),
                                y2 = z.optDouble("y2", 0.0).toFloat(),
                                sourceId = z.optString("source_id", "").trim().take(64),
                                points = pts,
                            ).normalized(),
                        )
                    }
                }
                cfg = cfg.copy(exclusionZones = zones)
            }
            obj.optJSONObject("screening")?.let { s ->
                cfg = cfg.copy(
                    screening = cfg.screening.copy(
                        confThreshold = s.optDouble("conf_threshold", cfg.screening.confThreshold.toDouble()).toFloat(),
                        aspectRatioThreshold = s.optDouble("aspect_ratio_threshold", cfg.screening.aspectRatioThreshold.toDouble()).toFloat(),
                        dwellSeconds = s.optDouble("dwell_seconds", cfg.screening.dwellSeconds),
                        cooldownSeconds = s.optDouble("cooldown_seconds", cfg.screening.cooldownSeconds),
                        graceCountdownSeconds = s.optInt("grace_countdown_seconds", cfg.screening.graceCountdownSeconds),
                    ).clamped(),
                )
            }
            obj.optJSONObject("self_managed")?.let { sm ->
                if (sm.has("ai_base_url") && !sm.isNull("ai_base_url")) {
                    cfg = cfg.copy(aiBaseUrl = sm.optString("ai_base_url").trim())
                }
                if (sm.has("ai_model") && !sm.isNull("ai_model")) {
                    cfg = cfg.copy(aiModel = sm.optString("ai_model").trim())
                }
                if (sm.has("ai_api_key") && !sm.isNull("ai_api_key")) {
                    cfg = cfg.copy(aiApiKey = sm.optString("ai_api_key").trim())
                }
                if (sm.has("ai_fail_open")) {
                    cfg = cfg.copy(aiFailOpen = sm.optBoolean("ai_fail_open", cfg.aiFailOpen))
                }
                if (sm.has("pushover_app_token") && !sm.isNull("pushover_app_token")) {
                    cfg = cfg.copy(pushoverAppToken = sm.optString("pushover_app_token").trim())
                }
                if (sm.has("pushover_primary_key") && !sm.isNull("pushover_primary_key")) {
                    cfg = cfg.copy(pushoverPrimaryUserKey = sm.optString("pushover_primary_key").trim())
                }
                if (sm.has("pushover_backup_key") && !sm.isNull("pushover_backup_key")) {
                    cfg = cfg.copy(pushoverBackupUserKey = sm.optString("pushover_backup_key").trim())
                }
                if (sm.has("escalation_wait_seconds")) {
                    cfg = cfg.copy(escalationWaitSeconds = sm.optInt("escalation_wait_seconds", 120).coerceIn(30, 600))
                }
                if (sm.has("digest_schedule") && !sm.isNull("digest_schedule")) {
                    runCatching { DigestSchedule.valueOf(sm.optString("digest_schedule")) }
                        .getOrNull()?.let { cfg = cfg.copy(digestSchedule = it) }
                }
                if (sm.has("digest_hour")) {
                    cfg = cfg.copy(digestHour = sm.optInt("digest_hour", 10).coerceIn(0, 23))
                }
                if (sm.has("healthchecks_url") && !sm.isNull("healthchecks_url")) {
                    cfg = cfg.copy(healthchecksUrl = sm.optString("healthchecks_url").trim())
                }
            }

            cfg = cfg.enforceCameraSourcePolicy()
            store.saveConfig(cfg)
            MipoLog.i("WebAdmin updated config (zones=${cfg.exclusionZones.size}, sos=${cfg.showSosButtonOnGuardScreen})")
            if (WatcherState.state.value.isRunning) {
                EdgeWatcherService.restart(context)
            }
            true to "Configuration saved and applied."
        } catch (e: Exception) {
            MipoLog.w("WebAdmin updateConfig error: ${e.javaClass.simpleName}")
            false to "Invalid configuration payload: ${e.javaClass.simpleName}"
        }
    }

    override fun getEventsJson(): String {
        val openIds = db.getOpenEscalationIds()
        val arr = JSONArray()
        for (e in db.recentEvents(limit = 20)) {
            arr.put(
                JSONObject().apply {
                    put("event_id", e.eventId)
                    put("timestamp", e.timestamp)
                    put("room", e.room)
                    put("trigger_source", e.triggerSource.name)
                    put("ai_verdict", e.aiVerdict.name)
                    put("ai_confidence", e.aiConfidence ?: JSONObject.NULL)
                    put("ai_reason", e.aiReason ?: JSONObject.NULL)
                    put("resolution", if (e.eventId in openIds) "WAITING_ACK" else e.resolution.name)
                    put("is_starred_for_doctor", e.isStarredForDoctor)
                    val seqCount = db.countSequenceFrames(e.eventId)
                    put("has_collage_preview", !e.localClipRef.isNullOrBlank())
                    put("collage_url", if (!e.localClipRef.isNullOrBlank()) "/api/events/${e.eventId}/collage.jpg" else JSONObject.NULL)
                    put("has_sequence", seqCount > 0)
                    put("sequence_count", seqCount)
                },
            )
        }
        return JSONObject().put("events", arr).toString()
    }

    override fun deleteEvent(eventId: String): Pair<Boolean, String> {
        val ok = db.deleteEvent(eventId)
        return if (ok) true to "Event deleted." else false to "Event not found."
    }

    override fun clearAllEvents(): Pair<Boolean, String> {
        val count = db.clearAllEvents()
        return true to "Cleared $count event(s)."
    }

    override fun getEventCollageJpeg(eventId: String): ByteArray? {
        val evt = db.getEventById(eventId) ?: return null
        return db.readEventCollage(evt.localClipRef)
    }

    override fun getEventSequenceJson(eventId: String): String? =
        db.readSequenceManifestJson(eventId)

    override fun getEventSequenceFrameJpeg(eventId: String, filename: String): ByteArray? =
        db.readSequenceFrame(eventId, filename)

    override fun saveFalsePositive(eventId: String): Pair<Boolean, String> {
        val evt = db.getEventById(eventId) ?: return false to "Event not found."
        val bytes = db.readEventCollage(evt.localClipRef) ?: return false to "No collage image saved for this event."
        val res = fpStore.saveReference(eventId, bytes)
        return if (res.alreadyExisted) {
            true to "Already saved as false-positive sample (${res.totalCount}/4)."
        } else {
            true to "Saved as false-positive sample (${res.totalCount}/4)."
        }
    }

    override fun getFalsePositivesJson(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val arr = JSONArray()
        for (item in fpStore.listReferences()) {
            arr.put(
                JSONObject().apply {
                    put("filename", item.filename)
                    put("saved_at", sdf.format(Date(item.savedAtMs)))
                    put("image_url", "/api/false-positives/${item.filename}")
                },
            )
        }
        return JSONObject().put("items", arr).toString()
    }

    override fun getFalsePositiveJpeg(filename: String): ByteArray? = fpStore.readReference(filename)

    override fun deleteFalsePositive(filename: String): Pair<Boolean, String> {
        val ok = fpStore.deleteReference(filename)
        return if (ok) true to "Sample deleted (${fpStore.count()}/4 remaining)." else false to "Sample not found."
    }

    override fun clearFalsePositives(): Pair<Boolean, String> {
        val removed = fpStore.clearAll()
        return true to "Cleared $removed false-positive sample(s)."
    }

    override fun setEventStarred(eventId: String, starred: Boolean): Pair<Boolean, String> {
        val ok = db.setEventStarred(eventId, starred)
        return if (ok) true to (if (starred) "Starred for doctor visit." else "Unstarred.") else false to "Event not found."
    }

    override fun exportActivityJson(): String = db.buildExportJson(store.loadConfig(), BuildConfig.VERSION_NAME)

    override fun controlPause(): Pair<Boolean, String> {
        EdgeWatcherService.stop(context)
        return true to "Hub protection paused."
    }

    override fun controlResume(): Pair<Boolean, String> {
        return try {
            EdgeWatcherService.start(context)
            true to "Hub protection starting..."
        } catch (e: Exception) {
            false to "Could not start from background (${e.javaClass.simpleName}). Open Mipo Home on the phone."
        }
    }

    override fun controlRestart(): Pair<Boolean, String> {
        return try {
            EdgeWatcherService.restart(context)
            true to "Hub restarting with latest configuration..."
        } catch (e: Exception) {
            false to "Restart failed (${e.javaClass.simpleName})."
        }
    }

    override fun getRulesYaml(): String = RulesConfigRepository(context).loadRawText()

    override fun updateRules(rawText: String): Pair<Boolean, String> {
        val repo = RulesConfigRepository(context)
        val result = repo.saveRawText(rawText)
        return result.fold(
            onSuccess = { parsed ->
                if (WatcherState.state.value.isRunning) {
                    EdgeWatcherService.restart(context)
                }
                true to "Rules saved and applied (model=${parsed.model.id}, override=${parsed.safety.prolongedDownOverrideSeconds.toInt()}s)."
            },
            onFailure = { err ->
                false to "Invalid rules YAML/JSON: ${err.message ?: err.javaClass.simpleName}"
            },
        )
    }

    override fun resetRules(): Pair<Boolean, String> {
        val defaults = RulesConfigRepository(context).resetToDefault()
        if (WatcherState.state.value.isRunning) {
            EdgeWatcherService.restart(context)
        }
        return true to "Rules reset to default (model=${defaults.model.id})."
    }

    override fun getVerifyPrompt(): String = PromptConfigRepository(context).load()

    override fun updateVerifyPrompt(rawText: String): Pair<Boolean, String> {
        return PromptConfigRepository(context).save(rawText).fold(
            onSuccess = { saved ->
                true to "Cloud AI verification prompt saved (${saved.length} chars) — active immediately."
            },
            onFailure = { err ->
                false to (err.message ?: "Invalid prompt.")
            },
        )
    }

    override fun resetVerifyPrompt(): Pair<Boolean, String> {
        val def = PromptConfigRepository(context).resetToDefault()
        return true to "Cloud AI prompt reset to cross-platform default (${def.length} chars)."
    }

    override fun testAi(): Pair<Boolean, String> {
        val cfg = store.loadConfig()
        if (cfg.isCloudModeSelected()) {
            return HubAppController.runCloudEndToEndCollageTestBlocking(context)
        }
        val res = OpenAiVisionVerifier().testConnection(cfg.aiBaseUrl, cfg.aiModel, cfg.aiApiKey)
        return res.ok to res.message
    }

    override fun testPushover(): Pair<Boolean, String> {
        val cfg = store.loadConfig()
        val res = PushoverEscalator(PushoverClient(), db).sendTestAlert(cfg)
        return res.ok to res.message
    }

    override fun testHeartbeat(): Pair<Boolean, String> {
        val cfg = store.loadConfig()
        if (cfg.isCloudModeSelected()) {
            val out = HubAppController.refreshCloudStatusBlocking(context)
            return out.ok to out.message
        }
        val res = HeartbeatClient().pingHealthchecks(cfg.healthchecksUrl)
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val detail = if (res.ok) "Test ping OK (${res.message})" else "Test ping failed: ${res.message}"
        store.saveLastHeartbeat(stamp, res.ok, detail)
        WatcherState.recordHeartbeat(stamp, res.ok, detail)
        if (res.ok) MipoLog.i("WebAdmin heartbeat test OK (${res.message})") else MipoLog.w("WebAdmin heartbeat test failed (${res.message})")
        return res.ok to res.message
    }

    override fun cloudRegister(bodyJson: String): Pair<Boolean, String> {
        return try {
            val obj = JSONObject(bodyJson)
            val email = obj.optString("email", "").trim()
            val backupEmail = obj.optString("backup_email", "").trim()
            val out = HubAppController.registerCloudEmailBlocking(context, email, backupEmail)
            out.ok to out.message
        } catch (e: Exception) {
            false to "Invalid request: ${e.javaClass.simpleName}"
        }
    }

    override fun cloudRefresh(): Pair<Boolean, String> {
        val out = HubAppController.refreshCloudStatusBlocking(context)
        return out.ok to out.message
    }

    override fun cloudCheckout(): Triple<Boolean, String, String?> {
        val out = HubAppController.requestCloudPlusUpgradeBlocking(context)
        return Triple(out.ok, out.message, out.liveCheckoutUrl)
    }

    override fun testDigest(): Pair<Boolean, String> {
        val cfg = store.loadConfig()
        val days = db.getDailySummaries(maxDays = 7)
        val st = WatcherState.state.value
        val html = DigestHtmlFormatter.buildHtml(
            homeName = cfg.deviceId,
            periodLabel = "Sample",
            totalActiveMinutes = days.sumOf { it.totalActiveMinutes },
            healthyRatio = if (days.isNotEmpty()) days.map { it.pipelineHealthyRatio }.average() else 1.0,
            screenedCandidates = days.sumOf { it.screenedCandidates },
            aiFilteredFalsePositives = days.sumOf { it.aiFilteredFalsePositives },
            batteryPercent = st.batteryPercent,
            batteryTempC = st.batteryTempC,
        )
        val res = PushoverEscalator(PushoverClient(), db).sendWeeklyDigest(cfg, html)
        return res.ok to res.message
    }
}
