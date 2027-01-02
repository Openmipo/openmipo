package com.openmipo.hub.core

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin formatter for ISO-8601 UTC `quota_reset_at` timestamps returned by Mipo Cloud.
 * Formats in the caller's local timezone (or explicit UTC fallback) for Android & tests.
 */
object QuotaResetFormatter {
    private val inputPatterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
    )

    fun formatLocal(
        isoUtc: String?,
        isChinese: Boolean,
        targetTimeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val raw = isoUtc?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val parsed = parseUtc(raw) ?: return "$raw (UTC)"
        val locale = if (isChinese) Locale.SIMPLIFIED_CHINESE else Locale.US
        val pattern = if (isChinese) "yyyy年M月d日 HH:mm" else "MMM d, yyyy, HH:mm"
        val fmt = SimpleDateFormat(pattern, locale).apply {
            timeZone = targetTimeZone
        }
        return fmt.format(parsed)
    }

    private fun parseUtc(raw: String) = inputPatterns.firstNotNullOfOrNull { pattern ->
        runCatching {
            SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(raw)
        }.getOrNull()
    }
}
