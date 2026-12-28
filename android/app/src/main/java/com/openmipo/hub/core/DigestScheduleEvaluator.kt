package com.openmipo.hub.core

import java.util.Locale

/**
 * Pure-Kotlin scheduler and HTML formatter for the silent Pushover `priority = -1`
 * "Everything OK" digest summary.
 */
object DigestScheduleEvaluator {
    /**
     * @param dayOfWeekSunday1To7 matches `java.util.Calendar.DAY_OF_WEEK` (1 = Sunday .. 7 = Saturday)
     * @param periodKey unique identifier for this digest period (e.g. `"2026-W52"` or `"2026-12-22"`)
     */
    fun shouldSendDigest(
        schedule: DigestSchedule,
        digestHour: Int,
        dayOfWeekSunday1To7: Int,
        hourOfDay: Int,
        periodKey: String,
        lastSentPeriodKey: String,
    ): Boolean {
        if (schedule == DigestSchedule.OFF) return false
        if (periodKey.isBlank() || periodKey == lastSentPeriodKey) return false
        val safeHour = digestHour.coerceIn(0, 23)
        if (hourOfDay < safeHour) return false
        return when (schedule) {
            DigestSchedule.WEEKLY -> dayOfWeekSunday1To7 == 1
            DigestSchedule.DAILY -> true
            DigestSchedule.OFF -> false
        }
    }
}

object DigestHtmlFormatter {
    fun buildHtml(
        homeName: String,
        periodLabel: String,
        totalActiveMinutes: Int,
        healthyRatio: Double,
        screenedCandidates: Int,
        aiFilteredFalsePositives: Int,
        batteryPercent: Int,
        batteryTempC: Float,
    ): String {
        val safeHome = escapeHtml(homeName.ifBlank { WatcherConfig.DEFAULT_HUB_NAME })
        val safePeriod = escapeHtml(periodLabel)
        val healthyPct = (healthyRatio.coerceIn(0.0, 1.0) * 100.0).toInt()
        val battLine = if (batteryPercent >= 0) {
            String.format(Locale.US, "%d%% · %.1f°C", batteryPercent, batteryTempC)
        } else {
            "Sampling"
        }

        return buildString {
            append("<b>Mipo Home — Everything OK Digest</b><br>")
            append("Home: <b>").append(safeHome).append("</b> (").append(safePeriod).append(")<br>")
            append("• Pipeline healthy: <b>").append(healthyPct).append("%</b><br>")
            append("• Active minutes: <b>").append(totalActiveMinutes.coerceAtLeast(0)).append(" min</b><br>")
            append("• Screened candidates: <b>").append(screenedCandidates.coerceAtLeast(0)).append("</b> ")
            append("(AI filtered: ").append(aiFilteredFalsePositives.coerceAtLeast(0)).append(")<br>")
            append("• Battery / thermal: ").append(escapeHtml(battLine)).append("<br>")
            append("<i>Auxiliary home safety digest only — not a medical device.</i>")
        }
    }

    private fun escapeHtml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
}
