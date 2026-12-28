package com.openmipo.hub.core

import java.util.Locale

enum class TriggerSource {
    VISION_DWELL,
    MANUAL_SOS,
    FALL_RADAR,
    BED_EXIT_TIMEOUT,
    MORNING_INACTIVITY,
    NIGHT_WANDERING,
    DAYTIME_INACTIVITY,
}

enum class AiVerdict {
    CONFIRMED_SUSPECTED_FALL,
    FILTERED_FALSE_POSITIVE,
    UNAVAILABLE_FAIL_OPEN,
    SKIPPED,
}

enum class EventResolution {
    SILENT_FILTERED,
    CANCELLED_BY_TAP,
    CANCELLED_BY_UPRIGHT_RECOVERY,
    SUPPRESSED_CROSS_ROOM,
    STAGE1_ACKNOWLEDGED,
    STAGE2_ACKNOWLEDGED,
    CLOUD_EMAIL_SENT,
    EXPIRED_UNACKNOWLEDGED,
}

enum class EscalationStage {
    STAGE1,
    STAGE2,
    CLOSED,
}

data class VisionVerificationResult(
    val verdict: AiVerdict,
    val confidence: Double? = null,
    val reason: String? = null,
    val httpStatus: Int = 0,
)

data class ProlongedDownOverrideContext(
    val downDurationSeconds: Int,
    val priorAiConfidence: Double? = null,
    val priorAiReason: String? = null,
)

data class AlertEventInput(
    val eventId: String,
    val timestampIso: String,
    val triggerSource: TriggerSource,
    val room: String,
    val cues: List<String>,
    val collageJpeg: ByteArray?,
    val skipAiVerification: Boolean = false,
    val prolongedDownOverride: ProlongedDownOverrideContext? = null,
)

data class AlertDispatchOutcome(
    val eventId: String,
    val aiVerdict: AiVerdict,
    val aiConfidence: Double? = null,
    val aiReason: String? = null,
    val resolution: EventResolution,
    val pushoverDispatched: Boolean = false,
    val cloudEmailDispatched: Boolean = false,
    val usedCustomKeySafetyNet: Boolean = false,
    val summary: String,
) {
    fun anyAlertDispatched(): Boolean = pushoverDispatched || cloudEmailDispatched
}

data class EscalationRecord(
    val eventId: String,
    val room: String,
    val timestampIso: String,
    val stage: EscalationStage,
    val startedAtMs: Long,
    val stage1Receipt: String,
    val stage2PrimaryReceipt: String = "",
    val stage2BackupReceipt: String = "",
    val escalationWaitSeconds: Int = 120,
    val messageBody: String,
    val collageRef: String? = null,
)

data class HourlyActivityRecord(
    val hourStart: String,
    val room: String,
    val activeMinutes: Int,
    val restZoneMinutes: Int,
    val visitorMultiPersonMinutes: Int,
    val relativeSpeedIndex: Double? = null,
    val doorOpenCount: Int? = null,
    val framesEvaluated: Int? = null,
)

data class DailySummaryRecord(
    val date: String,
    val firstActiveTime: String? = null,
    val lastActiveTime: String? = null,
    val totalActiveMinutes: Int,
    val totalVisitorMinutes: Int,
    val nightActivityMinutes: Int,
    val nightBedExits: Int? = null,
    val maxNightUnreturnedMinutes: Double? = null,
    val pipelineHealthyRatio: Double,
    val screenedCandidates: Int,
    val aiFilteredFalsePositives: Int,
)

data class JournalEventRecord(
    val eventId: String,
    val timestamp: String,
    val triggerSource: TriggerSource,
    val room: String,
    val verificationOrder: String,
    val aiVerdict: AiVerdict,
    val aiConfidence: Double? = null,
    val aiReason: String? = null,
    val resolution: EventResolution,
    val acknowledgedLatencySeconds: Int? = null,
    val isStarredForDoctor: Boolean = false,
    val note: String? = null,
    val localClipRef: String? = null,
)

/**
 * Pure-Kotlin strict parser for OpenAI-compatible Vision JSON responses:
 * `{"is_fall": true/false, "confidence": 0.0..1.0, "reason": "..."}`
 * Tolerates optional Markdown ```json fences and clamps confidence to [0.0, 1.0].
 */
object OpenAiResponseParser {
    private val FENCE_REGEX = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
    private val IS_FALL_REGEX = Regex("\"is_fall\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE)
    private val CONFIDENCE_REGEX = Regex("\"confidence\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)")
    private val REASON_REGEX = Regex("\"reason\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

    fun parse(rawText: String, httpStatus: Int = 200): VisionVerificationResult? {
        val candidate = extractJsonObject(rawText) ?: return null
        val isFallMatch = IS_FALL_REGEX.find(candidate) ?: return null
        val isFall = isFallMatch.groupValues[1].equals("true", ignoreCase = true)

        val confidence = CONFIDENCE_REGEX.find(candidate)
            ?.groupValues?.get(1)
            ?.toDoubleOrNull()
            ?.coerceIn(0.0, 1.0)

        val reason = REASON_REGEX.find(candidate)
            ?.groupValues?.get(1)
            ?.let(::unescapeJsonString)
            ?.take(280)

        return VisionVerificationResult(
            verdict = if (isFall) AiVerdict.CONFIRMED_SUSPECTED_FALL else AiVerdict.FILTERED_FALSE_POSITIVE,
            confidence = confidence,
            reason = reason,
            httpStatus = httpStatus,
        )
    }

    fun extractJsonObject(rawText: String): String? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null

        val unfenced = FENCE_REGEX.find(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed
        val start = unfenced.indexOf('{')
        val end = unfenced.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return unfenced.substring(start, end + 1)
    }

    private fun unescapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'n' -> sb.append(' ')
                    'r' -> sb.append(' ')
                    't' -> sb.append(' ')
                    'u' -> {
                        if (i + 5 < raw.length) {
                            val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            }
                        }
                    }
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(ch)
                i += 1
            }
        }
        return sb.toString().trim()
    }

    fun sanitizeRoomSlug(roomLabel: String): String {
        val slug = roomLabel.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        return slug.ifEmpty { "living_room" }.take(32)
    }
}
