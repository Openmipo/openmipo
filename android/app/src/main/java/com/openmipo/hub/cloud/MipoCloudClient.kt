package com.openmipo.hub.cloud

import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.ProlongedDownOverrideContext
import com.openmipo.hub.core.PublicPlansParser
import com.openmipo.hub.core.PublicPlansSnapshot
import com.openmipo.hub.core.UrlMasker
import com.openmipo.hub.util.MipoLog
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class CloudRegisterResult(
    val ok: Boolean,
    val deviceId: String = "",
    val deviceToken: String = "",
    val tier: String = "cloud_free",
    val monthlyAiQuota: Int = 20,
    val message: String = "",
    val httpStatus: Int = 0,
)

data class CloudSimpleResult(
    val ok: Boolean,
    val message: String = "",
    val errorCode: String = "",
    val httpStatus: Int = 0,
)

data class CloudVerifyOtpResult(
    val ok: Boolean,
    val phoneVerified: Boolean = false,
    val backupPhoneVerified: Boolean = false,
    val message: String = "",
    val httpStatus: Int = 0,
)

data class CloudCheckoutResult(
    val ok: Boolean,
    val checkoutUrl: String = "",
    val tier: String = "cloud_free",
    val mode: String = "mock",
    val errorCode: String = "",
    val message: String = "",
    val httpStatus: Int = 0,
)

data class CloudAlertResult(
    val ok: Boolean,
    val eventId: String = "",
    val aiVerdict: AiVerdict = AiVerdict.UNAVAILABLE_FAIL_OPEN,
    val aiConfidence: Double? = null,
    val aiReason: String? = null,
    val emailDispatched: Boolean = false,
    val voiceEscalationScheduled: Boolean = false,
    val ackUrl: String? = null,
    val byokFallbackReminderIncluded: Boolean = false,
    val quotaRemaining: Int = 0,
    val voiceQuotaRemaining: Int = 0,
    val quotaResetAt: String = "",
    val tier: String = "cloud_free",
    val errorCode: String = "",
    val message: String = "",
    val httpStatus: Int = 0,
)

data class CloudHeartbeatResult(
    val ok: Boolean,
    val tier: String = "cloud_free",
    val subscriptionStatus: String = "",
    val activeDays: Int = 0,
    val loyaltyTargetDays: Int = 30,
    val loyaltyVoiceUnlocked: Boolean = false,
    val emailVerified: Boolean = false,
    val phoneVerified: Boolean = false,
    val quotaRemaining: Int = 0,
    val voiceQuotaRemaining: Int = 0,
    val quotaResetAt: String = "",
    val hasBackup: Boolean = false,
    val backupUpdatedAt: String? = null,
    val message: String = "",
    val httpStatus: Int = 0,
)

/**
 * OpenMipo Cloud API v1.6 client (`https://api.mipohome.com` · `openmipo/contracts/cloud_api_v1.yaml`).
 * Zero developer API keys are bundled in the APK — each household device receives its own
 * high-entropy `mipo_dev_...` token upon email registration.
 */
class MipoCloudClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    fun register(
        baseUrl: String,
        email: String,
        backupEmail: String = "",
        householdLabel: String,
        timezone: String,
        language: String = "en",
        appVersion: String = "0.1.0",
        acceptedTerms: Boolean,
        acceptedPrivacy: Boolean,
    ): CloudRegisterResult {
        val url = endpoint(baseUrl, "/v1/register")
            ?: return CloudRegisterResult(ok = false, message = "Invalid cloud server URL.")
        val normalizedLang = normalizeCloudLanguage(language)
        val json = buildString {
            append('{')
            append("\"email\":\"${esc(email.trim())}\",")
            append("\"backup_email\":\"${esc(backupEmail.trim())}\",")
            append("\"household_label\":\"${esc(householdLabel.trim().ifBlank { "My Home" })}\",")
            append("\"timezone\":\"${esc(timezone.ifBlank { "UTC" })}\",")
            append("\"language\":\"${esc(normalizedLang)}\",")
            append("\"app_version\":\"${esc(appVersion)}\",")
            append("\"accepted_non_medical_beta_terms\":$acceptedTerms,")
            append("\"accepted_transient_image_policy\":$acceptedPrivacy")
            append('}')
        }
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .header("User-Agent", "MipoHome-Android/$appVersion")
                .post(json.toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    CloudRegisterResult(
                        ok = true,
                        deviceId = readString(body, "device_id"),
                        deviceToken = readString(body, "device_token"),
                        tier = readString(body, "tier", "cloud_free"),
                        monthlyAiQuota = readInt(body, "monthly_ai_quota", 20),
                        message = readString(body, "message", "Confirmation email sent. Tap the link in your inbox."),
                        httpStatus = resp.code,
                    )
                } else {
                    CloudRegisterResult(
                        ok = false,
                        message = readString(body, "message", "Mipo could not activate Cloud Free right now."),
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (e: IOException) {
            MipoLog.w("Cloud register network error (${UrlMasker.mask(url)}): ${e.javaClass.simpleName}")
            CloudRegisterResult(ok = false, message = "Mipo could not reach Cloud service. Please check Wi-Fi.")
        } catch (e: Exception) {
            MipoLog.w("Cloud register error: ${e.javaClass.simpleName}")
            CloudRegisterResult(ok = false, message = "Activation failed: ${e.javaClass.simpleName}")
        }
    }

    fun createBillingCheckout(
        baseUrl: String,
        deviceToken: String,
        successUrl: String = "",
        cancelUrl: String = "",
    ): CloudCheckoutResult {
        val url = endpoint(baseUrl, "/v1/billing/checkout")
            ?: return CloudCheckoutResult(ok = false, message = "Invalid cloud server URL.")
        val json = buildString {
            append('{')
            if (successUrl.isNotBlank()) {
                append("\"success_url\":\"${esc(successUrl.trim())}\"")
                if (cancelUrl.isNotBlank()) append(',')
            }
            if (cancelUrl.isNotBlank()) {
                append("\"cancel_url\":\"${esc(cancelUrl.trim())}\"")
            }
            append('}')
        }
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${deviceToken.trim()}")
                .header("Content-Type", "application/json")
                .post(json.toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    CloudCheckoutResult(
                        ok = true,
                        checkoutUrl = readString(body, "checkout_url"),
                        tier = readString(body, "tier", "cloud_free"),
                        mode = readString(body, "mode", "live"),
                        httpStatus = resp.code,
                    )
                } else {
                    CloudCheckoutResult(
                        ok = false,
                        errorCode = readString(body, "error"),
                        message = readString(body, "message", "Could not start Cloud Plus upgrade."),
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (_: IOException) {
            CloudCheckoutResult(ok = false, message = "Mipo could not reach Cloud service. Please check Wi-Fi.")
        } catch (e: Exception) {
            CloudCheckoutResult(ok = false, message = e.javaClass.simpleName)
        }
    }

    /**
     * Permanently deletes the authenticated household's cloud account and data.
     * `DELETE /v1/account` requires the device bearer token and an explicit `{"confirm":"DELETE"}` body.
     */
    fun deleteAccount(
        baseUrl: String,
        deviceToken: String,
    ): CloudSimpleResult {
        val url = endpoint(baseUrl, "/v1/account")
            ?: return CloudSimpleResult(ok = false, message = "Invalid cloud server URL.")
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${deviceToken.trim()}")
                .header("Content-Type", "application/json")
                .delete("{\"confirm\":\"DELETE\"}".toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    CloudSimpleResult(
                        ok = true,
                        message = readString(
                            body,
                            "message",
                            "Your Mipo Home cloud account and data have been permanently deleted.",
                        ),
                        httpStatus = resp.code,
                    )
                } else {
                    CloudSimpleResult(
                        ok = false,
                        errorCode = readString(body, "error"),
                        message = readString(body, "message", "Cloud account could not be deleted."),
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (_: IOException) {
            CloudSimpleResult(ok = false, message = "Mipo could not reach Cloud service. Please check Wi-Fi.")
        } catch (e: Exception) {
            CloudSimpleResult(ok = false, message = e.javaClass.simpleName)
        }
    }

    fun requestPhoneOtp(
        baseUrl: String,
        deviceToken: String,
        phone: String,
        role: String = "primary",
    ): CloudSimpleResult {
        val url = endpoint(baseUrl, "/v1/phone/request-otp")
            ?: return CloudSimpleResult(ok = false, message = "Invalid cloud server URL.")
        val json = "{\"phone\":\"${esc(phone.trim())}\",\"role\":\"${esc(role)}\"}"
        return executeSimplePost(url, deviceToken, json, "Verification call started.")
    }

    fun verifyPhoneOtp(
        baseUrl: String,
        deviceToken: String,
        phone: String,
        code: String,
    ): CloudVerifyOtpResult {
        val url = endpoint(baseUrl, "/v1/phone/verify-otp")
            ?: return CloudVerifyOtpResult(ok = false, message = "Invalid cloud server URL.")
        val json = "{\"phone\":\"${esc(phone.trim())}\",\"code\":\"${esc(code.trim())}\"}"
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${deviceToken.trim()}")
                .header("Content-Type", "application/json")
                .post(json.toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    CloudVerifyOtpResult(
                        ok = true,
                        phoneVerified = readBoolean(body, "phone_verified", true),
                        backupPhoneVerified = readBoolean(body, "backup_phone_verified", false),
                        message = readString(body, "message", "Phone number confirmed."),
                        httpStatus = resp.code,
                    )
                } else {
                    CloudVerifyOtpResult(
                        ok = false,
                        message = readString(body, "message", "That code did not match. Please try again."),
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (_: IOException) {
            CloudVerifyOtpResult(ok = false, message = "Mipo could not reach Cloud service. Please check Wi-Fi.")
        } catch (e: Exception) {
            CloudVerifyOtpResult(ok = false, message = "Verification error: ${e.javaClass.simpleName}")
        }
    }

    fun sendAlert(
        baseUrl: String,
        deviceToken: String,
        eventId: String,
        room: String,
        cues: List<String>,
        collageJpeg: ByteArray?,
        timestampIso: String = nowIso8601(),
        triggerSource: String = "VISION_DWELL",
        skipAiVerification: Boolean = false,
        sendEmail: Boolean = true,
        isByokFallback: Boolean = false,
        byokFallbackSlot: String = "ai",
        prolongedDownOverride: ProlongedDownOverrideContext? = null,
        language: String = "",
    ): CloudAlertResult {
        val url = endpoint(baseUrl, "/v1/alert")
            ?: return CloudAlertResult(ok = false, message = "Invalid cloud server URL.")
        val cuesJson = cues.joinToString(",") { "\"${esc(it)}\"" }
        val b64 = collageJpeg?.takeIf { it.isNotEmpty() }?.let { Base64.getEncoder().encodeToString(it) }
        val json = buildString {
            append('{')
            append("\"event_id\":\"${esc(eventId)}\",")
            append("\"timestamp\":\"${esc(timestampIso)}\",")
            append("\"trigger_source\":\"${esc(triggerSource)}\",")
            append("\"room\":\"${esc(room)}\",")
            append("\"cues\":[$cuesJson],")
            if (language.isNotBlank()) {
                append("\"language\":\"${esc(normalizeCloudLanguage(language))}\",")
            }
            if (b64 != null) {
                append("\"collage_jpeg_base64\":\"$b64\",")
            }
            append("\"skip_ai_verification\":$skipAiVerification,")
            append("\"send_email\":$sendEmail,")
            append("\"is_byok_fallback\":$isByokFallback,")
            append("\"byok_fallback_slot\":\"${esc(byokFallbackSlot)}\"")
            if (prolongedDownOverride != null) {
                append(",\"prolonged_down_override\":{")
                append("\"down_duration_seconds\":${prolongedDownOverride.downDurationSeconds}")
                prolongedDownOverride.priorAiConfidence?.let { append(",\"prior_ai_confidence\":$it") }
                prolongedDownOverride.priorAiReason?.let { append(",\"prior_ai_reason\":\"${esc(it)}\"") }
                append('}')
            }
            append('}')
        }

        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${deviceToken.trim()}")
                .header("Content-Type", "application/json")
                .post(json.toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val rawVerdict = readString(body, "ai_verdict", "UNAVAILABLE_FAIL_OPEN")
                    val verdict = runCatching { AiVerdict.valueOf(rawVerdict) }
                        .getOrDefault(AiVerdict.UNAVAILABLE_FAIL_OPEN)
                    CloudAlertResult(
                        ok = true,
                        eventId = readString(body, "event_id", eventId),
                        aiVerdict = verdict,
                        aiConfidence = readDoubleOrNull(body, "ai_confidence"),
                        aiReason = readString(body, "ai_reason").ifBlank { null },
                        emailDispatched = readBoolean(body, "email_dispatched", false),
                        voiceEscalationScheduled = readBoolean(body, "voice_escalation_scheduled", false),
                        ackUrl = readString(body, "ack_url").ifBlank { null },
                        byokFallbackReminderIncluded = readBoolean(body, "byok_fallback_reminder_included", false),
                        quotaRemaining = readInt(body, "quota_remaining", 0),
                        voiceQuotaRemaining = readInt(body, "voice_quota_remaining", 0),
                        quotaResetAt = readString(body, "quota_reset_at"),
                        tier = readString(body, "tier", "cloud_free"),
                        httpStatus = resp.code,
                    )
                } else {
                    val errCode = readString(body, "error")
                    val msg = readString(body, "message", "Cloud alert could not be sent.")
                    MipoLog.w("Cloud alert failed (${resp.code}, $errCode)")
                    CloudAlertResult(
                        ok = false,
                        errorCode = errCode,
                        message = msg,
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (e: IOException) {
            MipoLog.w("Cloud alert IO error: ${e.javaClass.simpleName}")
            CloudAlertResult(ok = false, message = "Mipo could not connect to Cloud AI.")
        } catch (e: Exception) {
            MipoLog.w("Cloud alert error: ${e.javaClass.simpleName}")
            CloudAlertResult(ok = false, message = "Cloud alert error: ${e.javaClass.simpleName}")
        }
    }

    fun sendHeartbeat(
        baseUrl: String,
        deviceToken: String,
        pipelineHealthState: String,
        localDate: String,
        healthyMinutesToday: Int,
        uptimeSeconds: Int = healthyMinutesToday.coerceAtLeast(0) * 60,
        appVersion: String = "0.1.0",
        language: String = "",
        timezone: String = TimeZone.getDefault().id,
    ): CloudHeartbeatResult {
        val url = endpoint(baseUrl, "/v1/heartbeat")
            ?: return CloudHeartbeatResult(ok = false, message = "Invalid cloud server URL.")
        val json = buildString {
            append('{')
            append("\"timestamp\":\"${esc(nowIso8601())}\",")
            append("\"uptime_seconds\":${uptimeSeconds.coerceAtLeast(0)},")
            append("\"pipeline_health_state\":\"${esc(pipelineHealthState)}\",")
            append("\"local_date\":\"${esc(localDate)}\",")
            append("\"healthy_minutes_today\":${healthyMinutesToday.coerceAtLeast(0)},")
            if (language.isNotBlank()) {
                append("\"language\":\"${esc(normalizeCloudLanguage(language))}\",")
            }
            if (timezone.isNotBlank()) {
                append("\"timezone\":\"${esc(timezone.trim().take(64))}\",")
            }
            append("\"app_version\":\"${esc(appVersion)}\"")
            append('}')
        }
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${deviceToken.trim()}")
                .header("Content-Type", "application/json")
                .post(json.toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    CloudHeartbeatResult(
                        ok = true,
                        tier = readString(body, "tier", "cloud_free"),
                        subscriptionStatus = readString(body, "subscription_status", ""),
                        activeDays = readInt(body, "active_days", 0),
                        loyaltyTargetDays = readInt(body, "loyalty_target_days", 30),
                        loyaltyVoiceUnlocked = readBoolean(body, "loyalty_voice_unlocked", false),
                        emailVerified = readBoolean(body, "email_verified", false),
                        phoneVerified = readBoolean(body, "phone_verified", false),
                        quotaRemaining = readInt(body, "quota_remaining", 0),
                        voiceQuotaRemaining = readInt(body, "voice_quota_remaining", 0),
                        quotaResetAt = readString(body, "quota_reset_at"),
                        hasBackup = readBoolean(body, "has_backup", false),
                        backupUpdatedAt = readString(body, "backup_updated_at").ifBlank { null },
                        message = "OK",
                        httpStatus = resp.code,
                    )
                } else {
                    CloudHeartbeatResult(
                        ok = false,
                        message = readString(body, "message", "Check-in failed"),
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (_: IOException) {
            CloudHeartbeatResult(ok = false, message = "Network unreachable")
        } catch (e: Exception) {
            CloudHeartbeatResult(ok = false, message = e.javaClass.simpleName)
        }
    }

    fun fetchPublicPlans(baseUrl: String): PublicPlansSnapshot? {
        val url = endpoint(baseUrl, "/v1/public/plans") ?: return null
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                PublicPlansParser.parse(body)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun sendDailyTelemetry(
        baseUrl: String,
        payloadJson: String,
    ): CloudSimpleResult {
        val url = endpoint(baseUrl, "/v1/telemetry")
            ?: return CloudSimpleResult(ok = false, message = "Invalid cloud server URL.")
        return executeSimplePost(url, deviceToken = "", json = payloadJson, okFallback = "Telemetry sent.")
    }

    private fun executeSimplePost(
        url: String,
        deviceToken: String,
        json: String,
        okFallback: String,
    ): CloudSimpleResult {
        return try {
            val builder = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(json.toRequestBody(JSON_MEDIA))
            if (deviceToken.isNotBlank()) {
                builder.header("Authorization", "Bearer ${deviceToken.trim()}")
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    CloudSimpleResult(
                        ok = true,
                        message = readString(body, "message", okFallback),
                        httpStatus = resp.code,
                    )
                } else {
                    CloudSimpleResult(
                        ok = false,
                        errorCode = readString(body, "error"),
                        message = readString(body, "message", "Request failed."),
                        httpStatus = resp.code,
                    )
                }
            }
        } catch (_: IOException) {
            CloudSimpleResult(ok = false, message = "Mipo could not connect to Cloud service.")
        } catch (e: Exception) {
            CloudSimpleResult(ok = false, message = e.javaClass.simpleName)
        }
    }

    internal fun normalizeCloudLanguage(raw: String): String {
        val low = raw.trim().replace('_', '-').lowercase(Locale.US)
        return when {
            low.startsWith("zh-tw") || low.startsWith("zh-hk") || low.startsWith("zh-mo") || low.startsWith("zh-hant") -> "zh-tw"
            low.startsWith("zh") -> "zh"
            low.startsWith("ja") -> "ja"
            low.startsWith("ko") -> "ko"
            low.startsWith("es") -> "es"
            low.startsWith("pt") -> "pt"
            low.startsWith("fr") -> "fr"
            low.startsWith("ar") -> "ar"
            else -> "en"
        }
    }

    private fun nowIso8601(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date())

    private fun endpoint(baseUrl: String, path: String): String? {
        val cleaned = baseUrl.trim().trimEnd('/')
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) return null
        return "$cleaned$path"
    }

    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")

    private fun readString(json: String, key: String, fallback: String = ""): String {
        try {
            val obj = JSONObject(json)
            if (obj.has(key) && !obj.isNull(key)) {
                val v = obj.optString(key, "")
                if (v.isNotEmpty()) return v
            }
        } catch (_: Exception) {
            // Pure-Kotlin regex fallback for JVM unit tests where org.json is stubbed
        }
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(json)
        return m?.groupValues?.get(1)
            ?.replace("\\\"", "\"")
            ?.replace("\\\\", "\\")
            ?: fallback
    }

    private fun readBoolean(json: String, key: String, fallback: Boolean): Boolean {
        try {
            val obj = JSONObject(json)
            if (obj.has(key) && !obj.isNull(key)) return obj.optBoolean(key, fallback)
        } catch (_: Exception) {
            // Fallback below
        }
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(true|false)").find(json)
        return m?.groupValues?.get(1)?.toBooleanStrictOrNull() ?: fallback
    }

    private fun readInt(json: String, key: String, fallback: Int): Int {
        try {
            val obj = JSONObject(json)
            if (obj.has(key) && !obj.isNull(key)) return obj.optInt(key, fallback)
        } catch (_: Exception) {
            // Fallback below
        }
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)").find(json)
        return m?.groupValues?.get(1)?.toIntOrNull() ?: fallback
    }

    private fun readDoubleOrNull(json: String, key: String): Double? {
        try {
            val obj = JSONObject(json)
            if (obj.has(key) && !obj.isNull(key)) return obj.optDouble(key)
        } catch (_: Exception) {
            // Fallback below
        }
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(json)
        return m?.groupValues?.get(1)?.toDoubleOrNull()
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
