package com.openmipo.hub.storage

import android.content.Context
import com.openmipo.hub.alert.OpenAiVisionVerifier
import com.openmipo.hub.util.MipoLog
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Repository for the cross-platform Cloud AI vision verification System Prompt.
 *
 * Resolution order:
 * 1. User override: `filesDir/config/verify_system.txt` (edited live via LAN Web Admin)
 * 2. Bundled cross-platform default: `assets/config/prompts/verify_system.txt` (synced from `openmipo/config/prompts/`)
 * 3. Built-in fallback constant (`OpenAiVisionVerifier.DEFAULT_SYSTEM_PROMPT`)
 */
class PromptConfigRepository(context: Context) {
    private val appContext = context.applicationContext
    private val configDir = File(appContext.filesDir, "config")
    private val overrideFile = File(configDir, PROMPT_FILENAME)

    fun load(): String {
        if (overrideFile.isFile && overrideFile.length() > 0L) {
            try {
                val text = overrideFile.readText(StandardCharsets.UTF_8).trim()
                if (isValidPrompt(text)) {
                    return text
                }
                MipoLog.w("Custom prompt override is invalid or missing 'is_fall'; safely falling back to default prompt.")
            } catch (e: Exception) {
                MipoLog.w("Failed reading prompt override: ${e.javaClass.simpleName}; falling back to default prompt.")
            }
        }
        return loadBundledAsset()?.takeIf(::isValidPrompt) ?: OpenAiVisionVerifier.DEFAULT_SYSTEM_PROMPT
    }

    fun isValidPrompt(cleaned: String): Boolean =
        cleaned.length in MIN_PROMPT_CHARS..MAX_PROMPT_CHARS && cleaned.contains("is_fall")

    fun save(rawText: String): Result<String> {
        val cleaned = rawText.trim()
        if (cleaned.length < MIN_PROMPT_CHARS) {
            return Result.failure(IllegalArgumentException("Prompt is too short (minimum $MIN_PROMPT_CHARS characters)."))
        }
        if (cleaned.length > MAX_PROMPT_CHARS) {
            return Result.failure(IllegalArgumentException("Prompt exceeds $MAX_PROMPT_CHARS characters."))
        }
        if (!cleaned.contains("is_fall")) {
            return Result.failure(IllegalArgumentException("Prompt must keep the required JSON field 'is_fall'."))
        }
        return try {
            configDir.mkdirs()
            val tmp = File(configDir, "$PROMPT_FILENAME.part")
            tmp.writeText(cleaned + "\n", StandardCharsets.UTF_8)
            if (overrideFile.exists()) overrideFile.delete()
            if (!tmp.renameTo(overrideFile)) {
                tmp.copyTo(overrideFile, overwrite = true)
                tmp.delete()
            }
            MipoLog.i("Saved custom Cloud AI verification prompt (${cleaned.length} chars).")
            Result.success(cleaned)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun resetToDefault(): String {
        if (overrideFile.exists()) overrideFile.delete()
        MipoLog.i("Reset Cloud AI verification prompt to cross-platform default.")
        return load()
    }

    fun isUsingOverride(): Boolean = overrideFile.isFile && overrideFile.length() > 0L

    private fun loadBundledAsset(): String? = try {
        appContext.assets.open(ASSET_PATH).bufferedReader(StandardCharsets.UTF_8).use {
            it.readText().trim().takeIf { s -> s.isNotEmpty() }
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val ASSET_PATH = "config/prompts/verify_system.txt"
        private const val PROMPT_FILENAME = "verify_system.txt"
        private const val MIN_PROMPT_CHARS = 32
        private const val MAX_PROMPT_CHARS = 8_000
    }
}
