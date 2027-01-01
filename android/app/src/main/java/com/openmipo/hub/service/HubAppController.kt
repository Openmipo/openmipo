package com.openmipo.hub.service

import android.content.Context
import com.openmipo.hub.BuildConfig
import com.openmipo.hub.R
import com.openmipo.hub.alert.AlertBackendFactory
import com.openmipo.hub.alert.OpenAiVisionVerifier
import com.openmipo.hub.alert.PushoverClient
import com.openmipo.hub.alert.PushoverEscalator
import com.openmipo.hub.cloud.MipoCloudClient
import com.openmipo.hub.core.AlertEventInput
import com.openmipo.hub.core.BackendMode
import com.openmipo.hub.core.EmailValidator
import com.openmipo.hub.core.TriggerSource
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.server.WebAdminServerHost
import com.openmipo.hub.storage.FalsePositiveStore
import com.openmipo.hub.storage.MipoLocalDatabase
import com.openmipo.hub.storage.PromptConfigRepository
import com.openmipo.hub.storage.RulesConfigRepository
import com.openmipo.hub.storage.SecureConfigStore
import com.openmipo.hub.vision.CanvasCollageRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

data class CloudActionOutcome(
    val ok: Boolean,
    val message: String,
    val updatedConfig: WatcherConfig,
    val liveCheckoutUrl: String? = null,
)

/**
 * Thin application controller isolating Compose UI screens (`com.openmipo.hub.ui.*`) from
 * `alert`, `cloud`, `storage`, and `server` packages.
 */
object HubAppController {

    private val cloudClient = MipoCloudClient()

    fun initOnAppCreate(context: Context) {
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        val savedConfig = store.loadConfig()
        val lastHb = store.loadLastHeartbeat()
        WatcherState.hydrateHeartbeat(lastHb.at, lastHb.ok, lastHb.detail)
        WatcherState.update {
            it.copy(
                cloudTier = savedConfig.cloudTier,
                cloudActiveDays = savedConfig.cloudActiveDays,
                cloudQuotaRemaining = savedConfig.cloudMonthlyAiRemaining,
            )
        }
        WebAdminServerHost.ensureStarted(appCtx)
    }

    fun loadConfig(context: Context): WatcherConfig =
        SecureConfigStore(context.applicationContext).loadConfig()

    fun saveConfig(context: Context, config: WatcherConfig): WatcherConfig {
        val normalized = config.enforceCameraSourcePolicy()
        SecureConfigStore(context.applicationContext).saveConfig(normalized)
        return normalized
    }

    fun ensureWebAdminPin(context: Context): String =
        SecureConfigStore(context.applicationContext).ensureWebAdminPin()

    fun localLanUrl(): String = WebAdminServerHost.localLanUrl()

    fun localQrLoginUrl(forceRotate: Boolean = false): String =
        WebAdminServerHost.localQrLoginUrl(forceRotate = forceRotate)

    suspend fun dispatchManualSos(
        context: Context,
        escalationScope: CoroutineScope,
        config: WatcherConfig,
    ) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        val latestCfg = store.loadConfig()
        val nowDate = Date()
        val tsIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(nowDate)
        val eventId = "sos_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val db = MipoLocalDatabase.getInstance(appCtx)
        val fpStore = FalsePositiveStore(appCtx)
        val rules = RulesConfigRepository(appCtx).load()
        val backend = AlertBackendFactory.create(
            config = latestCfg,
            db = db,
            falsePositiveStore = fpStore,
            verifier = OpenAiVisionVerifier(systemPromptProvider = { PromptConfigRepository(appCtx).load() }),
            escalator = PushoverEscalator(PushoverClient(), db),
            escalationScope = escalationScope,
            rules = rules,
            cloudClient = cloudClient,
            onCloudQuotaUpdated = { aiRem, voiceRem, tier ->
                val updated = store.loadConfig().copy(
                    cloudTier = tier,
                    cloudMonthlyAiRemaining = aiRem,
                    cloudMonthlyVoiceRemaining = voiceRem,
                )
                store.saveConfig(updated)
                WatcherState.update {
                    it.copy(cloudTier = tier, cloudQuotaRemaining = aiRem)
                }
            },
        )
        val outcome = backend.dispatchAlert(
            input = AlertEventInput(
                eventId = eventId,
                timestampIso = tsIso,
                triggerSource = TriggerSource.MANUAL_SOS,
                room = config.deviceId,
                cues = listOf("MANUAL_SOS"),
                collageJpeg = null,
                skipAiVerification = true,
            ),
            config = latestCfg,
        )
        WatcherState.appendLog("[SOS] ${outcome.summary}")
        WatcherState.update {
            it.copy(
                lastAlertSummary = outcome.summary,
                journalRevision = it.journalRevision + 1,
            )
        }
    }

    /**
     * Activates Cloud Free (`https://api.mipohome.com/v1/register`) by sending a verification link
     * to [email] and switching the hub into clean Cloud Mode (`BackendMode.FREE_BETA_CLOUD`).
     */
    fun registerCloudEmailBlocking(
        context: Context,
        email: String,
        backupEmail: String = "",
    ): CloudActionOutcome {
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        val current = store.loadConfig()
        val primaryCheck = EmailValidator.validate(email)
        if (!primaryCheck.valid) {
            return CloudActionOutcome(
                ok = false,
                message = primaryCheck.reason,
                updatedConfig = current,
            )
        }
        val backupCheck = EmailValidator.validateOptional(backupEmail)
        if (!backupCheck.valid) {
            return CloudActionOutcome(
                ok = false,
                message = "Backup email: ${backupCheck.reason}",
                updatedConfig = current,
            )
        }
        val cleanEmail = primaryCheck.normalized
        val cleanBackup = backupCheck.normalized
        if (current.isCloudActive() &&
            cleanEmail.equals(current.cloudEmail.trim(), ignoreCase = true) &&
            cleanBackup.equals(current.cloudBackupEmail.trim(), ignoreCase = true)
        ) {
            return CloudActionOutcome(
                ok = true,
                message = "This email is already verified and active (${current.cloudEmail}).",
                updatedConfig = current,
            )
        }
        val baseUrl = current.cloudBaseUrl.trim().ifBlank { WatcherConfig.DEFAULT_CLOUD_BASE_URL }
        val langTag = current.resolvedAlertLanguage()
        val tzId = runCatching { TimeZone.getDefault().id }.getOrDefault("UTC")

        val res = cloudClient.register(
            baseUrl = baseUrl,
            email = cleanEmail,
            backupEmail = cleanBackup,
            householdLabel = current.deviceId,
            timezone = tzId,
            language = langTag,
            appVersion = BuildConfig.VERSION_NAME,
            acceptedTerms = true,
            acceptedPrivacy = true,
        )
        if (!res.ok) {
            return CloudActionOutcome(
                ok = false,
                message = res.message.ifBlank { "Mipo could not reach Cloud service right now." },
                updatedConfig = current,
            )
        }

        val updated = current.copy(
            backendMode = BackendMode.FREE_BETA_CLOUD,
            cloudBaseUrl = baseUrl,
            cloudEmail = cleanEmail,
            cloudBackupEmail = cleanBackup,
            cloudDeviceId = res.deviceId.ifBlank { current.cloudDeviceId },
            cloudDeviceToken = res.deviceToken.ifBlank { current.cloudDeviceToken },
            cloudEmailVerified = false,
            cloudTier = res.tier.ifBlank { WatcherConfig.DEFAULT_CLOUD_TIER },
            cloudMonthlyAiRemaining = res.monthlyAiQuota,
        ).enforceCameraSourcePolicy()
        store.saveConfig(updated)
        WatcherState.update {
            it.copy(
                cloudTier = updated.cloudTier,
                cloudQuotaRemaining = updated.cloudMonthlyAiRemaining,
            )
        }
        if (WatcherState.state.value.isRunning) {
            EdgeWatcherService.restart(appCtx)
        }
        return CloudActionOutcome(
            ok = true,
            message = res.message,
            updatedConfig = updated,
        )
    }

    suspend fun registerCloudEmail(
        context: Context,
        email: String,
        backupEmail: String = "",
    ): CloudActionOutcome = withContext(Dispatchers.IO) {
        registerCloudEmailBlocking(context, email, backupEmail)
    }

    /**
     * Polls `/v1/heartbeat` immediately so once the family member taps the email confirmation link,
     * the phone and Web Admin reflect `cloudEmailVerified = true`, active tier, and remaining quota.
     */
    fun refreshCloudStatusBlocking(context: Context): CloudActionOutcome {
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        val current = store.loadConfig()
        if (!current.isCloudRegistered()) {
            return CloudActionOutcome(
                ok = false,
                message = "Please enter your email and tap Activate first.",
                updatedConfig = current,
            )
        }
        val st = WatcherState.state.value
        val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val uptimeSec = if (st.isRunning && WebAdminServerHost.serviceStartedAtMs > 0L) {
            ((System.currentTimeMillis() - WebAdminServerHost.serviceStartedAtMs) / 1000L).toInt().coerceAtLeast(0)
        } else {
            0
        }
        val healthName = if (st.isRunning) st.pipelineHealthStatus.name else "OK"
        val hb = cloudClient.sendHeartbeat(
            baseUrl = current.cloudBaseUrl,
            deviceToken = current.cloudDeviceToken,
            pipelineHealthState = healthName,
            localDate = todayKey,
            healthyMinutesToday = uptimeSec / 60,
            uptimeSeconds = uptimeSec,
            appVersion = BuildConfig.VERSION_NAME,
            language = current.resolvedAlertLanguage(),
        )
        if (!hb.ok) {
            return CloudActionOutcome(
                ok = false,
                message = hb.message.ifBlank { "Mipo could not reach Cloud service." },
                updatedConfig = current,
            )
        }
        val updated = current.copy(
            backendMode = BackendMode.FREE_BETA_CLOUD,
            cloudEmailVerified = hb.emailVerified,
            cloudPhoneVerified = hb.phoneVerified,
            cloudTier = hb.tier.ifBlank { current.cloudTier },
            cloudActiveDays = hb.activeDays,
            cloudMonthlyAiRemaining = hb.quotaRemaining,
            cloudMonthlyVoiceRemaining = hb.voiceQuotaRemaining,
        )
        store.saveConfig(updated)
        val hbDetail = "Mipo Cloud OK (${updated.cloudTier}, ${updated.cloudMonthlyAiRemaining} left)"
        store.saveLastHeartbeat(stamp, true, hbDetail)
        WatcherState.recordHeartbeat(stamp, true, hbDetail)
        WatcherState.update {
            it.copy(
                cloudTier = updated.cloudTier,
                cloudActiveDays = updated.cloudActiveDays,
                cloudQuotaRemaining = updated.cloudMonthlyAiRemaining,
            )
        }
        if (WatcherState.state.value.isRunning &&
            (updated.cloudEmailVerified != current.cloudEmailVerified ||
                updated.cloudPhoneVerified != current.cloudPhoneVerified ||
                updated.cloudTier != current.cloudTier)
        ) {
            EdgeWatcherService.restart(appCtx)
        }
        val statusMsg = if (updated.cloudEmailVerified) {
            val tierName = if (updated.isCloudPlus()) "Cloud Plus" else "Cloud Free"
            "$tierName active (${updated.cloudEmail}) · ${updated.cloudMonthlyAiRemaining} monthly AI reviews left."
        } else {
            "Waiting for email confirmation — please tap the link sent to ${updated.cloudEmail}."
        }
        return CloudActionOutcome(
            ok = true,
            message = statusMsg,
            updatedConfig = updated,
        )
    }

    suspend fun refreshCloudStatus(context: Context): CloudActionOutcome = withContext(Dispatchers.IO) {
        refreshCloudStatusBlocking(context)
    }

    fun requestCloudPlusUpgradeBlocking(context: Context): CloudActionOutcome {
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        val current = store.loadConfig()
        if (!current.isCloudRegistered()) {
            return CloudActionOutcome(
                ok = false,
                message = "Activate Cloud Free with your email first before upgrading to Cloud Plus.",
                updatedConfig = current,
            )
        }
        if (!current.cloudEmailVerified) {
            // Try refreshing once in case the user just clicked the verification link
            val refreshed = refreshCloudStatusBlocking(appCtx)
            if (!refreshed.updatedConfig.cloudEmailVerified) {
                return CloudActionOutcome(
                    ok = false,
                    message = "Please confirm the verification link in ${current.cloudEmail} before upgrading to Cloud Plus.",
                    updatedConfig = refreshed.updatedConfig,
                )
            }
        }
        val latest = store.loadConfig()
        val checkout = cloudClient.createBillingCheckout(
            baseUrl = latest.cloudBaseUrl,
            deviceToken = latest.cloudDeviceToken,
        )
        if (!checkout.ok) {
            return CloudActionOutcome(
                ok = false,
                message = checkout.message.ifBlank { "Cloud Plus upgrade is temporarily unavailable." },
                updatedConfig = latest,
            )
        }
        val isLiveUrl = checkout.mode == "live" &&
            checkout.checkoutUrl.startsWith("https://") &&
            !checkout.checkoutUrl.contains("/_mock/checkout")
        return if (isLiveUrl) {
            CloudActionOutcome(
                ok = true,
                message = "Opening Cloud Plus subscription checkout...",
                updatedConfig = latest,
                liveCheckoutUrl = checkout.checkoutUrl,
            )
        } else {
            CloudActionOutcome(
                ok = true,
                message = "Cloud Plus subscription (200 AI reviews/mo + 30 automated phone calls + replacement-phone backup) is coming soon! Your Cloud Free protection is active.",
                updatedConfig = latest,
                liveCheckoutUrl = null,
            )
        }
    }

    suspend fun requestCloudPlusUpgrade(context: Context): CloudActionOutcome = withContext(Dispatchers.IO) {
        requestCloudPlusUpgradeBlocking(context)
    }

    /**
     * Permanently deletes the verified cloud account via `DELETE /v1/account`.
     * On success, clears local cloud credentials/state (keeping local hub settings untouched)
     * and restarts the running hub so heartbeats stop uploading under the deleted account.
     */
    fun deleteCloudAccountBlocking(context: Context): CloudActionOutcome {
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        val current = store.loadConfig()
        if (!current.isCloudRegistered()) {
            return CloudActionOutcome(
                ok = false,
                message = appCtx.getString(R.string.cloud_delete_account_failed),
                updatedConfig = current,
            )
        }
        val res = cloudClient.deleteAccount(
            baseUrl = current.cloudBaseUrl,
            deviceToken = current.cloudDeviceToken,
        )
        if (!res.ok) {
            val message = when {
                res.httpStatus == 401 -> appCtx.getString(R.string.cloud_delete_account_unauthorized)
                res.httpStatus == 403 || res.errorCode == "EMAIL_VERIFICATION_PENDING" ->
                    appCtx.getString(R.string.cloud_delete_account_unverified)
                res.httpStatus == 0 -> appCtx.getString(R.string.cloud_delete_account_network)
                else -> appCtx.getString(R.string.cloud_delete_account_failed)
            }
            return CloudActionOutcome(
                ok = false,
                message = message,
                updatedConfig = current,
            )
        }
        val cleared = current.copy(
            cloudEmail = "",
            cloudBackupEmail = "",
            cloudDeviceId = "",
            cloudDeviceToken = "",
            cloudEmailVerified = false,
            cloudPhone = "",
            cloudPhoneVerified = false,
            cloudTier = WatcherConfig.DEFAULT_CLOUD_TIER,
            cloudActiveDays = 0,
            cloudMonthlyAiRemaining = 20,
            cloudMonthlyVoiceRemaining = 0,
        )
        store.saveConfig(cleared)
        WatcherState.update {
            it.copy(
                cloudTier = cleared.cloudTier,
                cloudActiveDays = 0,
                cloudQuotaRemaining = cleared.cloudMonthlyAiRemaining,
            )
        }
        if (WatcherState.state.value.isRunning) {
            EdgeWatcherService.restart(appCtx)
        }
        return CloudActionOutcome(
            ok = true,
            message = appCtx.getString(R.string.cloud_delete_account_success),
            updatedConfig = cleared,
        )
    }

    suspend fun deleteCloudAccount(context: Context): CloudActionOutcome = withContext(Dispatchers.IO) {
        deleteCloudAccountBlocking(context)
    }

    /**
     * Renders a real 3-frame vertical JPEG collage on-device (standing -> bending -> fallen)
     * and dispatches it through `MipoCloudClient.sendAlert` (`https://api.mipohome.com/v1/alert`)
     * for end-to-end Cloud AI + SES inline-photo alert verification without writing fake SQLite rows.
     */
    fun runCloudEndToEndCollageTestBlocking(context: Context): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        val store = SecureConfigStore(appCtx)
        val cfg = store.loadConfig()
        if (!cfg.isCloudRegistered()) {
            return false to "Cloud Free is not registered yet. Enter your email and activate first."
        }
        val frames = listOf(
            "demo_scenes/scene_1_standing.jpg",
            "demo_scenes/scene_2_bending.jpg",
            "demo_scenes/scene_3_fallen.jpg",
        ).mapNotNull { assetPath ->
            runCatching { appCtx.assets.open(assetPath).use { it.readBytes() } }.getOrNull()
        }
        if (frames.size < 3) {
            return false to "Demo scene assets missing (${frames.size}/3)."
        }
        val now = Date()
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(now)
        val tsIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(now)
        val collage = CanvasCollageRenderer.render(
            frames = frames,
            roomLabel = "Living Room",
            timestampLabel = stamp,
            frameLabels = listOf("Before", "Onset", "10s Down"),
        )
        if (collage.isEmpty()) {
            return false to "Failed to stitch 3-frame collage on device."
        }
        val eventId = "evt_e2e_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val res = cloudClient.sendAlert(
            baseUrl = cfg.cloudBaseUrl,
            deviceToken = cfg.cloudDeviceToken,
            eventId = eventId,
            room = "Living Room",
            cues = listOf("POSE_TORSO_HORIZONTAL"),
            collageJpeg = collage,
            timestampIso = tsIso,
            triggerSource = TriggerSource.VISION_DWELL.name,
            language = cfg.resolvedAlertLanguage(),
            skipAiVerification = false,
            sendEmail = true,
        )
        if (!res.ok) {
            return false to "${res.errorCode.ifBlank { "HTTP_${res.httpStatus}" }}: ${res.message}"
        }
        val updated = cfg.copy(
            cloudEmailVerified = true,
            cloudTier = res.tier.ifBlank { cfg.cloudTier },
            cloudMonthlyAiRemaining = res.quotaRemaining,
            cloudMonthlyVoiceRemaining = res.voiceQuotaRemaining,
        )
        store.saveConfig(updated)
        WatcherState.update {
            it.copy(cloudTier = updated.cloudTier, cloudQuotaRemaining = updated.cloudMonthlyAiRemaining)
        }
        val confPct = res.aiConfidence?.let { "${(it * 100).toInt()}%" } ?: "n/a"
        return true to "event=${res.eventId} verdict=${res.aiVerdict} conf=$confPct emailSent=${res.emailDispatched} quotaLeft=${res.quotaRemaining} reason=${res.aiReason.orEmpty()} ack=${res.ackUrl.orEmpty()}"
    }
}
