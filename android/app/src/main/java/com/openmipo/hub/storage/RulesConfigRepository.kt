package com.openmipo.hub.storage

import android.content.Context
import com.openmipo.hub.core.DeclarativeRulesParser
import com.openmipo.hub.core.MipoRulesConfig
import com.openmipo.hub.util.MipoLog
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Repository for declarative YAML/JSON rules, model specification, pose thresholds,
 * prolonged-down safety override, and caregiver alert templates.
 *
 * Resolution order:
 * 1. User override: `filesDir/config/mipo_rules.yaml` (or `.json`)
 * 2. Bundled default asset: `assets/config/mipo_rules.yaml`
 * 3. Built-in Kotlin defaults (`MipoRulesConfig()`)
 */
class RulesConfigRepository(context: Context) {
    private val appContext = context.applicationContext
    private val configDir = File(appContext.filesDir, "config")
    private val yamlOverrideFile = File(configDir, RULES_FILENAME)
    private val jsonOverrideFile = File(configDir, RULES_JSON_FILENAME)

    fun load(): MipoRulesConfig {
        val raw = loadRawText()
        val outcome = DeclarativeRulesParser.parseWithFallback(
            rawText = raw,
            defaultRawText = loadBundledAsset(),
        )
        if (outcome.fellBackToDefault) {
            MipoLog.w("Rules YAML/JSON parse failed (${outcome.errorMessage}); safely fell back to bundled default.")
        }
        return outcome.config
    }

    fun loadRawText(): String {
        val overrideFile = when {
            yamlOverrideFile.isFile && yamlOverrideFile.length() > 0L -> yamlOverrideFile
            jsonOverrideFile.isFile && jsonOverrideFile.length() > 0L -> jsonOverrideFile
            else -> null
        }
        if (overrideFile != null) {
            try {
                return overrideFile.readText(StandardCharsets.UTF_8)
            } catch (e: Exception) {
                MipoLog.w("Failed reading rules override ${overrideFile.name}: ${e.javaClass.simpleName}")
            }
        }
        return loadBundledAsset() ?: DeclarativeRulesParser.toYaml(MipoRulesConfig())
    }

    fun saveRawText(rawText: String): Result<MipoRulesConfig> {
        val parsed = DeclarativeRulesParser.parse(rawText)
        if (parsed.isFailure) return parsed

        return try {
            configDir.mkdirs()
            val trimmed = rawText.trim()
            val isJson = trimmed.startsWith("{")
            val target = if (isJson) jsonOverrideFile else yamlOverrideFile
            val other = if (isJson) yamlOverrideFile else jsonOverrideFile
            val tmp = File(configDir, "${target.name}.part")
            tmp.writeText(rawText, StandardCharsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            if (other.exists()) other.delete()
            MipoLog.i("Saved rules override (${target.name}, model=${parsed.getOrThrow().model.id})")
            parsed
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun resetToDefault(): MipoRulesConfig {
        if (yamlOverrideFile.exists()) yamlOverrideFile.delete()
        if (jsonOverrideFile.exists()) jsonOverrideFile.delete()
        MipoLog.i("Reset rules config override to bundled default.")
        return load()
    }

    fun isUsingOverride(): Boolean = yamlOverrideFile.isFile || jsonOverrideFile.isFile

    private fun loadBundledAsset(): String? = try {
        appContext.assets.open(ASSET_PATH).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    } catch (_: Exception) {
        null
    }

    companion object {
        const val RULES_FILENAME = "mipo_rules.yaml"
        const val RULES_JSON_FILENAME = "mipo_rules.json"
        const val ASSET_PATH = "config/rules/mipo_rules.yaml"
    }
}
