package com.openmipo.hub.core

import java.util.Locale

/**
 * Pure-Kotlin JSON serializer conforming strictly to `contracts/open_activity_schema_v1.json`
 * (`additionalProperties: false` discipline across all exported objects).
 */
object ActivitySchemaExporter {
    const val SCHEMA_VERSION = "1.0.0"
    const val DEFAULT_DISCLAIMER =
        "Mipo Home is an auxiliary home safety and personal activity journal prototype, NOT a medical device. " +
            "Never rely on this export as a substitute for professional medical evaluation, diagnosis, or 911."

    fun exportJson(
        exportedAtIso: String,
        appVersion: String,
        timezone: String,
        operatingMode: OperatingMode,
        householdLabel: String?,
        modalities: List<String>,
        hourlyActivity: List<HourlyActivityRecord>,
        dailySummaries: List<DailySummaryRecord>,
        events: List<JournalEventRecord>,
    ): String {
        val safeModalities = modalities.distinct().ifEmpty { listOf("BUILT_IN_CAMERA") }
        val sb = StringBuilder(2048)
        sb.append("{\n")
        sb.append("  \"schema_version\": ").append(q(SCHEMA_VERSION)).append(",\n")
        sb.append("  \"exported_at\": ").append(q(exportedAtIso)).append(",\n")
        sb.append("  \"disclaimer\": ").append(q(DEFAULT_DISCLAIMER)).append(",\n")

        // device_profile
        sb.append("  \"device_profile\": {\n")
        sb.append("    \"hub_platform\": \"ANDROID\",\n")
        sb.append("    \"app_version\": ").append(q(appVersion.ifBlank { "0.1.0" })).append(",\n")
        sb.append("    \"timezone\": ").append(q(timezone.ifBlank { "UTC" })).append(",\n")
        sb.append("    \"operating_mode\": ").append(q(operatingMode.name)).append(",\n")
        sb.append("    \"household_label\": ").append(qOrNull(householdLabel?.trim()?.take(64))).append(",\n")
        sb.append("    \"modalities\": [")
        safeModalities.forEachIndexed { idx, mod ->
            if (idx > 0) sb.append(", ")
            sb.append(q(mod))
        }
        sb.append("]\n")
        sb.append("  },\n")

        // hourly_activity
        sb.append("  \"hourly_activity\": [")
        if (hourlyActivity.isNotEmpty()) sb.append('\n')
        hourlyActivity.forEachIndexed { idx, row ->
            if (idx > 0) sb.append(",\n")
            sb.append("    {\n")
            sb.append("      \"hour_start\": ").append(q(row.hourStart)).append(",\n")
            sb.append("      \"room\": ").append(q(row.room.take(32).ifBlank { "living_room" })).append(",\n")
            sb.append("      \"active_minutes\": ").append(row.activeMinutes.coerceIn(0, 60)).append(",\n")
            sb.append("      \"rest_zone_minutes\": ").append(row.restZoneMinutes.coerceIn(0, 60)).append(",\n")
            sb.append("      \"visitor_multi_person_minutes\": ").append(row.visitorMultiPersonMinutes.coerceIn(0, 60))
            row.relativeSpeedIndex?.let {
                sb.append(",\n      \"relative_speed_index\": ").append(formatDouble(it.coerceAtLeast(0.0)))
            }
            row.doorOpenCount?.let {
                sb.append(",\n      \"door_open_count\": ").append(it.coerceAtLeast(0))
            }
            row.framesEvaluated?.let {
                sb.append(",\n      \"frames_evaluated\": ").append(it.coerceAtLeast(0))
            }
            sb.append("\n    }")
        }
        if (hourlyActivity.isNotEmpty()) sb.append('\n')
        sb.append("  ],\n")

        // daily_summary
        sb.append("  \"daily_summary\": [")
        if (dailySummaries.isNotEmpty()) sb.append('\n')
        dailySummaries.forEachIndexed { idx, row ->
            if (idx > 0) sb.append(",\n")
            sb.append("    {\n")
            sb.append("      \"date\": ").append(q(row.date)).append(",\n")
            row.firstActiveTime?.let {
                sb.append("      \"first_active_time\": ").append(q(it)).append(",\n")
            }
            row.lastActiveTime?.let {
                sb.append("      \"last_active_time\": ").append(q(it)).append(",\n")
            }
            sb.append("      \"total_active_minutes\": ").append(row.totalActiveMinutes.coerceIn(0, 1440)).append(",\n")
            sb.append("      \"total_visitor_minutes\": ").append(row.totalVisitorMinutes.coerceIn(0, 1440)).append(",\n")
            sb.append("      \"night_activity_minutes\": ").append(row.nightActivityMinutes.coerceIn(0, 720)).append(",\n")
            row.nightBedExits?.let {
                sb.append("      \"night_bed_exits\": ").append(it.coerceAtLeast(0)).append(",\n")
            }
            row.maxNightUnreturnedMinutes?.let {
                sb.append("      \"max_night_unreturned_minutes\": ").append(formatDouble(it.coerceAtLeast(0.0))).append(",\n")
            }
            sb.append("      \"pipeline_healthy_ratio\": ").append(formatDouble(row.pipelineHealthyRatio.coerceIn(0.0, 1.0))).append(",\n")
            sb.append("      \"screened_candidates\": ").append(row.screenedCandidates.coerceAtLeast(0)).append(",\n")
            sb.append("      \"ai_filtered_false_positives\": ").append(row.aiFilteredFalsePositives.coerceAtLeast(0)).append("\n")
            sb.append("    }")
        }
        if (dailySummaries.isNotEmpty()) sb.append('\n')
        sb.append("  ],\n")

        // events
        sb.append("  \"events\": [")
        if (events.isNotEmpty()) sb.append('\n')
        events.forEachIndexed { idx, row ->
            if (idx > 0) sb.append(",\n")
            sb.append("    {\n")
            sb.append("      \"event_id\": ").append(q(row.eventId.take(64))).append(",\n")
            sb.append("      \"timestamp\": ").append(q(row.timestamp)).append(",\n")
            sb.append("      \"trigger_source\": ").append(q(row.triggerSource.name)).append(",\n")
            sb.append("      \"room\": ").append(q(row.room.take(32).ifBlank { "living_room" })).append(",\n")
            sb.append("      \"verification_order\": ").append(q(row.verificationOrder)).append(",\n")
            sb.append("      \"ai_verdict\": ").append(q(row.aiVerdict.name)).append(",\n")
            row.aiConfidence?.let {
                sb.append("      \"ai_confidence\": ").append(formatDouble(it.coerceIn(0.0, 1.0))).append(",\n")
            }
            row.aiReason?.let {
                sb.append("      \"ai_reason\": ").append(q(it.take(280))).append(",\n")
            }
            sb.append("      \"resolution\": ").append(q(row.resolution.name)).append(",\n")
            row.acknowledgedLatencySeconds?.let {
                sb.append("      \"acknowledged_latency_seconds\": ").append(it.coerceAtLeast(0)).append(",\n")
            }
            sb.append("      \"is_starred_for_doctor\": ").append(row.isStarredForDoctor)
            row.note?.let {
                sb.append(",\n      \"note\": ").append(q(it.take(500)))
            }
            row.localClipRef?.let {
                sb.append(",\n      \"local_clip_ref\": ").append(q(it))
            }
            sb.append("\n    }")
        }
        if (events.isNotEmpty()) sb.append('\n')
        sb.append("  ]\n")
        sb.append("}\n")
        return sb.toString()
    }

    private fun formatDouble(v: Double): String = String.format(Locale.US, "%.4f", v)

    private fun qOrNull(value: String?): String = if (value.isNullOrEmpty()) "null" else q(value)

    fun q(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
