package com.openmipo.hub.core

import java.util.Locale

data class FormattedAlertMessage(
    val title: String,
    val body: String,
)

/**
 * Pure-Kotlin renderer substituting declarative [AlertCopyTemplates] placeholders
 * so every caregiver Pushover notification carries transparent AI verdict, confidence,
 * reason, and empathetic cause-and-effect explanations.
 */
object AlertMessageFormatter {

    fun formatConfidence(confidence: Double?): String =
        confidence?.let { "${(it.coerceIn(0.0, 1.0) * 100.0).toInt()}%" } ?: "n/a"

    fun formatAiConfirmed(
        templates: AlertCopyTemplates,
        home: String,
        room: String,
        cues: List<String>,
        aiConfidence: Double?,
        aiReason: String?,
    ): FormattedAlertMessage {
        val vars = baseVars(
            home = home,
            room = room,
            cues = cues,
            aiVerdict = AiVerdict.CONFIRMED_SUSPECTED_FALL.name,
            aiConfidence = aiConfidence,
            aiReason = aiReason?.takeIf { it.isNotBlank() } ?: "please check the 3 snapshots",
        )
        return FormattedAlertMessage(
            title = render(templates.fallConfirmedTitle, vars),
            body = render(templates.fallConfirmedBody, vars),
        )
    }

    fun formatProlongedDownOverride(
        templates: AlertCopyTemplates,
        home: String,
        room: String,
        cues: List<String>,
        downDurationSeconds: Int,
        priorAiConfidence: Double?,
        priorAiReason: String?,
    ): FormattedAlertMessage {
        val minutes = String.format(Locale.US, "%.1f", downDurationSeconds.coerceAtLeast(1) / 60.0)
        val vars = baseVars(
            home = home,
            room = room,
            cues = cues,
            aiVerdict = AiVerdict.FILTERED_FALSE_POSITIVE.name,
            aiConfidence = priorAiConfidence,
            aiReason = priorAiReason?.takeIf { it.isNotBlank() } ?: "did not appear to be a fall",
            extra = mapOf(
                "down_duration_seconds" to downDurationSeconds.toString(),
                "down_duration_minutes" to minutes,
            ),
        )
        return FormattedAlertMessage(
            title = render(templates.fallProlongedOverrideTitle, vars),
            body = render(templates.fallProlongedOverrideBody, vars),
        )
    }

    fun formatAiFailOpen(
        templates: AlertCopyTemplates,
        home: String,
        room: String,
        cues: List<String>,
        aiReason: String?,
    ): FormattedAlertMessage {
        val vars = baseVars(
            home = home,
            room = room,
            cues = cues,
            aiVerdict = AiVerdict.UNAVAILABLE_FAIL_OPEN.name,
            aiConfidence = null,
            aiReason = aiReason?.takeIf { it.isNotBlank() } ?: "timeout or network error",
        )
        return FormattedAlertMessage(
            title = render(templates.fallFailOpenTitle, vars),
            body = render(templates.fallFailOpenBody, vars),
        )
    }

    fun formatDirectNoAi(
        templates: AlertCopyTemplates,
        home: String,
        room: String,
        cues: List<String>,
    ): FormattedAlertMessage {
        val vars = baseVars(
            home = home,
            room = room,
            cues = cues,
            aiVerdict = AiVerdict.SKIPPED.name,
            aiConfidence = null,
            aiReason = "AI review not configured",
        )
        return FormattedAlertMessage(
            title = render(templates.fallDirectTitle, vars),
            body = render(templates.fallDirectBody, vars),
        )
    }

    fun formatManualSos(
        templates: AlertCopyTemplates,
        home: String,
        room: String,
    ): FormattedAlertMessage {
        val vars = baseVars(
            home = home,
            room = room,
            cues = listOf("MANUAL_SOS"),
            aiVerdict = AiVerdict.SKIPPED.name,
            aiConfidence = null,
            aiReason = "Manual SOS triggered",
        )
        return FormattedAlertMessage(
            title = render(templates.manualSosTitle, vars),
            body = render(templates.manualSosBody, vars),
        )
    }

    private fun baseVars(
        home: String,
        room: String,
        cues: List<String>,
        aiVerdict: String,
        aiConfidence: Double?,
        aiReason: String,
        extra: Map<String, String> = emptyMap(),
    ): Map<String, String> = buildMap {
        put("home", home.ifBlank { WatcherConfig.DEFAULT_HUB_NAME })
        put("room", room.ifBlank { "Home" })
        put("cues", if (cues.isEmpty()) "sustained fall posture" else cues.joinToString(", "))
        put("ai_verdict", aiVerdict)
        put("ai_confidence", formatConfidence(aiConfidence))
        put("ai_reason", aiReason)
        putAll(extra)
    }

    private fun render(template: String, vars: Map<String, String>): String {
        var out = template
        for ((k, v) in vars) {
            out = out.replace("{$k}", v)
        }
        return out
    }
}
