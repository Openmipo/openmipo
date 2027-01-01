package com.openmipo.hub.storage

import android.content.Context
import android.content.SharedPreferences
import com.openmipo.hub.core.CloudEndpointPolicy
import com.openmipo.hub.core.WatcherConfig
import java.util.TimeZone

/**
 * Minimal Cloud heartbeat metadata mirrored into Android Device Encrypted (DE) storage so
 * [com.openmipo.hub.service.LockedBootReceiver] can send a single `BOOT_RECOVERY_PENDING`
 * heartbeat after an unattended reboot before the user enters the lockscreen PIN.
 *
 * Security guardrail: NEVER store RTSP credentials, AI API keys, Pushover tokens, photos,
 * SQLite data, or ONNX models in DE storage.
 */
data class DirectBootHeartbeatConfig(
    val cloudBaseUrl: String,
    val cloudDeviceToken: String,
    val language: String,
    val timezone: String,
) {
    fun isComplete(): Boolean =
        cloudBaseUrl.isNotBlank() && cloudDeviceToken.isNotBlank()
}

class DirectBootHeartbeatStore(context: Context) {
    private val dePrefs: SharedPreferences = createDeviceProtectedPrefs(context)

    fun syncFrom(config: WatcherConfig) {
        if (!config.isCloudModeSelected() || !config.isCloudRegistered()) {
            clear()
            return
        }
        val baseUrl = CloudEndpointPolicy.normalizeUrl(config.cloudBaseUrl)
        val token = config.cloudDeviceToken.trim()
        if (baseUrl.isBlank() || token.isBlank()) {
            clear()
            return
        }
        dePrefs.edit()
            .putString(KEY_CLOUD_BASE_URL, baseUrl)
            .putString(KEY_CLOUD_DEVICE_TOKEN, token)
            .putString(KEY_LANGUAGE, config.resolvedAlertLanguage().trim().take(16))
            .putString(KEY_TIMEZONE, TimeZone.getDefault().id.trim().take(64))
            .apply()
    }

    fun load(): DirectBootHeartbeatConfig? {
        val baseUrl = dePrefs.getString(KEY_CLOUD_BASE_URL, "").orEmpty().trim()
        val token = dePrefs.getString(KEY_CLOUD_DEVICE_TOKEN, "").orEmpty().trim()
        val language = dePrefs.getString(KEY_LANGUAGE, "en").orEmpty().trim().ifBlank { "en" }
        val tz = dePrefs.getString(KEY_TIMEZONE, "").orEmpty().trim().ifBlank { TimeZone.getDefault().id }
        val cfg = DirectBootHeartbeatConfig(
            cloudBaseUrl = baseUrl,
            cloudDeviceToken = token,
            language = language,
            timezone = tz,
        )
        return cfg.takeIf { it.isComplete() }
    }

    fun clear() {
        dePrefs.edit().clear().apply()
    }

    companion object {
        const val PREFS_NAME = "openmipo_direct_boot_hb"
        const val KEY_CLOUD_BASE_URL = "cloud_base_url"
        const val KEY_CLOUD_DEVICE_TOKEN = "cloud_device_token"
        const val KEY_LANGUAGE = "language"
        const val KEY_TIMEZONE = "timezone"

        fun createDeviceProtectedPrefs(context: Context): SharedPreferences {
            val appCtx = context.applicationContext ?: context
            val deCtx = appCtx.createDeviceProtectedStorageContext() ?: appCtx
            return deCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }
}
