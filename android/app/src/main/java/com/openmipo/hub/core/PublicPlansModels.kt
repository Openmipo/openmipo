package com.openmipo.hub.core

/**
 * Pure-Kotlin representation and parser for `GET /v1/public/plans` (`cloud_api_v1.yaml`).
 * Keeps display quotas, pricing, and promotions synced with the gateway's live runtime settings.
 */
data class PublicPlanPromo(
    val badgeEn: String,
    val badgeZh: String,
    val code: String? = null,
    val endsAt: String? = null,
) {
    fun localizedBadge(isChinese: Boolean): String =
        if (isChinese) badgeZh.ifBlank { badgeEn } else badgeEn.ifBlank { badgeZh }
}

data class PublicPlansSnapshot(
    val resetRule: String = "utc_calendar_month",
    val nextResetAt: String = "",
    val freeMonthlyAi: Int = 20,
    val plusMonthlyAi: Int = 200,
    val plusMonthlyVoice: Int = 30,
    val plusPriceUsd: String? = null,
    val plusBillingPeriod: String = "month",
    val checkoutReady: Boolean = false,
    val promo: PublicPlanPromo? = null,
    val rawJson: String = "",
) {
    fun formatPlusSummary(isChinese: Boolean): String {
        val pricePart = plusPriceUsd?.takeIf { it.isNotBlank() }?.let { price ->
            if (isChinese) {
                val period = if (plusBillingPeriod == "year") "年" else "月"
                " · \$$price/$period"
            } else {
                val period = if (plusBillingPeriod == "year") "yr" else "mo"
                " · \$$price/$period"
            }
        }.orEmpty()
        return if (isChinese) {
            "Cloud Plus：每月 $plusMonthlyAi 次 AI 复核 · $plusMonthlyVoice 通自动电话唤醒$pricePart"
        } else {
            "Cloud Plus: $plusMonthlyAi AI reviews/mo · $plusMonthlyVoice wake-up calls/mo$pricePart"
        }
    }

    fun formatPromoLine(isChinese: Boolean): String {
        val p = promo ?: return ""
        val badge = p.localizedBadge(isChinese)
        if (badge.isBlank()) return ""
        val codePart = p.code?.takeIf { it.isNotBlank() }?.let { c ->
            if (isChinese) "（优惠码：$c）" else " (code: $c)"
        }.orEmpty()
        return "$badge$codePart"
    }
}

object PublicPlansParser {
    private fun extractObjectBlock(src: String, key: String): String? {
        val keyRegex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*")
        val match = keyRegex.find(src) ?: return null
        var idx = match.range.last + 1
        while (idx < src.length && src[idx].isWhitespace()) idx++
        if (idx >= src.length || src[idx] != '{') return null
        var depth = 0
        var inStr = false
        var escaped = false
        for (i in idx until src.length) {
            val ch = src[i]
            if (inStr) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inStr = false
                }
            } else {
                when (ch) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return src.substring(idx, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun readString(json: String, key: String): String? {
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(null|\"((?:\\\\.|[^\"\\\\])*)\")").find(json)
            ?: return null
        val raw = m.groupValues[1]
        if (raw == "null") return null
        return m.groupValues[2]
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\/", "/")
    }

    private fun readInt(json: String, key: String, fallback: Int): Int {
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)").find(json) ?: return fallback
        return m.groupValues[1].toIntOrNull()?.coerceAtLeast(0) ?: fallback
    }

    private fun readBool(json: String, key: String, fallback: Boolean): Boolean {
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(true|false)").find(json) ?: return fallback
        return m.groupValues[1] == "true"
    }

    fun parse(body: String): PublicPlansSnapshot? {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{") || !readBool(trimmed, "ok", false)) return null
        val plansBlock = extractObjectBlock(trimmed, "plans") ?: return null
        val freeBlock = extractObjectBlock(plansBlock, "cloud_free") ?: return null
        val plusBlock = extractObjectBlock(plansBlock, "cloud_plus") ?: return null
        val promoBlock = extractObjectBlock(trimmed, "promo")

        val promo = promoBlock?.let { pb ->
            val en = readString(pb, "badge_en").orEmpty().trim()
            val zh = readString(pb, "badge_zh").orEmpty().trim()
            if (en.isBlank() && zh.isBlank()) {
                null
            } else {
                PublicPlanPromo(
                    badgeEn = en.ifBlank { zh },
                    badgeZh = zh.ifBlank { en },
                    code = readString(pb, "code")?.trim()?.ifBlank { null },
                    endsAt = readString(pb, "ends_at")?.trim()?.ifBlank { null },
                )
            }
        }

        return PublicPlansSnapshot(
            resetRule = readString(trimmed, "reset_rule") ?: "utc_calendar_month",
            nextResetAt = readString(trimmed, "next_reset_at").orEmpty(),
            freeMonthlyAi = readInt(freeBlock, "monthly_ai_checks", 20),
            plusMonthlyAi = readInt(plusBlock, "monthly_ai_checks", 200),
            plusMonthlyVoice = readInt(plusBlock, "monthly_voice_calls", 30),
            plusPriceUsd = readString(plusBlock, "price_usd")?.trim()?.ifBlank { null },
            plusBillingPeriod = readString(plusBlock, "billing_period") ?: "month",
            checkoutReady = readBool(plusBlock, "checkout_ready", false),
            promo = promo,
            rawJson = trimmed,
        )
    }
}
