package com.openmipo.hub.core

import java.util.Locale

enum class SlotAChoice {
    CUSTOM_AI,
    CLOUD_AI,
    SKIP,
}

enum class SlotCChoice {
    CUSTOM_TWILIO,
    CLOUD_VOICE,
    NONE,
}

data class SlotBChannels(
    val sendPushover: Boolean,
    val sendCloudEmail: Boolean,
) {
    fun hasAnyChannel(): Boolean = sendPushover || sendCloudEmail
}

/**
 * Milestone 1.6 Clean Two-Mode Alert Router (pure Kotlin, zero android.* imports).
 * Eliminates half-cloud / half-local mixing and broken-key half-quota fallback:
 * 1. Cloud Mode (`config.isCloudModeSelected()`): 100% via `openmipo-saas` gateway (`Cloud Free` / `Cloud Plus`).
 * 2. Pure Local Mode (`config.isPureLocalModeSelected()`): 100% direct-from-phone (Pushover / BYOK AI / Direct Twilio, 0 bytes to Cloud Gateway).
 */
data class AlertSlotPlan(
    val slotA: SlotAChoice,
    val canFallbackCustomAiToCloud: Boolean,
    val slotB: SlotBChannels,
    val slotC: SlotCChoice,
)

object HybridAlertRouter {
    fun plan(config: WatcherConfig): AlertSlotPlan {
        if (config.isCloudModeSelected()) {
            val cloudActive = config.isCloudActive()
            return AlertSlotPlan(
                slotA = if (cloudActive) SlotAChoice.CLOUD_AI else SlotAChoice.SKIP,
                canFallbackCustomAiToCloud = false,
                slotB = SlotBChannels(
                    sendPushover = false,
                    sendCloudEmail = cloudActive,
                ),
                slotC = if (cloudActive && config.isCloudPlus() && config.cloudPhoneVerified) {
                    SlotCChoice.CLOUD_VOICE
                } else {
                    SlotCChoice.NONE
                },
            )
        }

        // Pure Local Mode — 0 bytes sent to Mipo Cloud Gateway
        val hasCustomAi = config.isAiConfigured()
        val hasPushover = config.isPushoverConfigured()
        val hasCustomTwilio = config.isCustomTwilioConfigured()
        return AlertSlotPlan(
            slotA = if (hasCustomAi) SlotAChoice.CUSTOM_AI else SlotAChoice.SKIP,
            canFallbackCustomAiToCloud = false,
            slotB = SlotBChannels(
                sendPushover = hasPushover,
                sendCloudEmail = false,
            ),
            slotC = if (hasCustomTwilio) SlotCChoice.CUSTOM_TWILIO else SlotCChoice.NONE,
        )
    }

    @Suppress("UNUSED_PARAMETER")
    fun shouldFallbackCustomAiToCloud(
        result: VisionVerificationResult,
        config: WatcherConfig,
    ): Boolean = false
}

/**
 * Throttles calm broken-custom-key reminders to at most once every 24 hours so families
 * are never spammed during an active incident.
 */
object ByokFallbackCooldown {
    const val COOLDOWN_MS: Long = 86_400_000L

    fun shouldShowReminder(lastNotifiedAtMs: Long, nowMs: Long): Boolean {
        if (lastNotifiedAtMs <= 0L) return true
        return (nowMs - lastNotifiedAtMs) >= COOLDOWN_MS
    }

    fun calmNoticeText(slotLabel: String = "photo review"): String =
        "Your custom $slotLabel key didn't respond just now, so Mipo automatically covered your home " +
            "with backup protection. Please check your custom key in Setup when you have a moment."
}

/**
 * Strictly non-PII, pure-numeric daily operational snapshot (< 4 KB) used for BOTH
 * the "Preview JSON Before Uploading" dialog in Setup and optional nightly upload.
 */
data class AnonymousTelemetryPayload(
    val anonId: String,
    val date: String,
    val appVersion: String,
    val modelId: String,
    val socModel: String,
    val androidSdk: Int,
    val videoSourceType: String,
    val avgInferenceMs: Long,
    val thermalPauseCount: Int,
    val screenedCandidates: Int,
    val aiFilteredFalsePositives: Int,
    val pipelineHealthyRatio: Double,
)

object DailyTelemetryBuilder {
    const val MAX_PAYLOAD_BYTES = 4096

    fun buildJson(payload: AnonymousTelemetryPayload): String {
        val ratio = payload.pipelineHealthyRatio.coerceIn(0.0, 1.0)
        val ratioStr = String.format(Locale.US, "%.4f", ratio)
        return buildString {
            append("{\n")
            append("  \"anon_id\": \"${escape(payload.anonId.take(64))}\",\n")
            append("  \"date\": \"${escape(payload.date.take(10))}\",\n")
            append("  \"app_version\": \"${escape(payload.appVersion.take(32))}\",\n")
            append("  \"model_id\": \"${escape(payload.modelId.take(32))}\",\n")
            append("  \"soc_model\": \"${escape(payload.socModel.take(64))}\",\n")
            append("  \"android_sdk\": ${payload.androidSdk.coerceAtLeast(0)},\n")
            append("  \"video_source_type\": \"${escape(payload.videoSourceType.take(24))}\",\n")
            append("  \"avg_inference_ms\": ${payload.avgInferenceMs.coerceAtLeast(0L)},\n")
            append("  \"thermal_pause_count\": ${payload.thermalPauseCount.coerceAtLeast(0)},\n")
            append("  \"screened_candidates\": ${payload.screenedCandidates.coerceAtLeast(0)},\n")
            append("  \"ai_filtered_false_positives\": ${payload.aiFilteredFalsePositives.coerceAtLeast(0)},\n")
            append("  \"pipeline_healthy_ratio\": $ratioStr\n")
            append("}")
        }
    }

    private fun escape(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", " ")
            .replace("\r", " ")
}
