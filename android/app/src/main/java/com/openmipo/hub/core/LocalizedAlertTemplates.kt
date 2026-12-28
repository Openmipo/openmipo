package com.openmipo.hub.core

/**
 * Warm, everyday-family alert message templates across all 9 supported languages
 * (`en`, `zh`, `zh-TW`, `ja`, `ko`, `es`, `pt`, `fr`, `ar`), generated from
 * the cross-platform single source of truth under `openmipo/locales/` JSON files.
 * Strictly zero engineering jargon (no Fail-Open, Failover, BYOK, ONNX, XNNPACK, HTTP codes).
 */
object LocalizedAlertTemplates {

    val supportedLanguages: List<String>
        get() = GeneratedAlertTemplates.supportedLanguages

    fun forLanguage(langCode: String, customOverrides: AlertCopyTemplates? = null): AlertCopyTemplates {
        val norm = normalizeLang(langCode)
        // If user edited custom templates in YAML/JSON and language is English (default), honor overrides
        if (norm == "en" && customOverrides != null && customOverrides != AlertCopyTemplates()) {
            return customOverrides
        }
        return GeneratedAlertTemplates.forNormalizedLanguage(norm)
    }

    fun normalizeLang(code: String): String {
        val c = code.trim().lowercase().replace('_', '-')
        return when {
            c == "zh-tw" || c == "zh-hk" || c == "zh-mo" || c.startsWith("zh-hant") -> "zh-TW"
            c.startsWith("zh") -> "zh"
            c.startsWith("ja") -> "ja"
            c.startsWith("ko") -> "ko"
            c.startsWith("ar") -> "ar"
            c.startsWith("es") -> "es"
            c.startsWith("pt") -> "pt"
            c.startsWith("fr") -> "fr"
            c.startsWith("en") -> "en"
            else -> "en"
        }
    }

    /**
     * Human-readable language descriptor used in Plan A Cloud AI verification so the vision
     * LLM writes `"reason"` in the household's preferred language while keeping English JSON keys.
     */
    fun aiResponseLanguageName(langCode: String): String = when (normalizeLang(langCode)) {
        "zh" -> "Simplified Chinese (简体中文)"
        "zh-TW" -> "Traditional Chinese (繁體中文)"
        "ja" -> "Japanese (日本語)"
        "ko" -> "Korean (한국어)"
        "es" -> "Spanish (Español)"
        "pt" -> "Portuguese (Português)"
        "fr" -> "French (Français)"
        "ar" -> "Arabic (العربية)"
        else -> "English"
    }

    /**
     * Localizes chronological 3-panel collage badges (e.g. `"-12s Before"` -> `"-12s 跌倒前"`).
     */
    fun localizeFrameLabel(rawLabel: String, langCode: String): String {
        val norm = normalizeLang(langCode)
        if (norm == "en") return rawLabel
        val (before, onset, stillDown) = when (norm) {
            "zh" -> Triple("跌倒前", "发生瞬间", "仍未起身")
            "zh-TW" -> Triple("跌倒前", "發生瞬間", "仍未起身")
            "ja" -> Triple("転倒前", "発生時", "起き上がれず")
            "ko" -> Triple("낙상 전", "발생 순간", "일어나지 못함")
            "es" -> Triple("Antes", "Inicio", "Sigue en el suelo")
            "pt" -> Triple("Antes", "Início", "Ainda no chão")
            "fr" -> Triple("Avant", "Chute", "Toujours au sol")
            "ar" -> Triple("قبل السقوط", "لحظة السقوط", "لا يزال على الأرض")
            else -> Triple("Before", "Onset", "Still Down")
        }
        return rawLabel
            .replace("Still Down", stillDown)
            .replace("Before", before)
            .replace("Onset", onset)
    }
}
