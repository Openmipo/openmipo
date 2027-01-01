package com.openmipo.hub.core

/**
 * Pure-Kotlin cloud gateway URL policy (zero android.* imports).
 *
 * - Release builds are permanently pinned to [PROD_CLOUD_BASE_URL] and cannot be redirected.
 * - Debug and staging builds default to [STAGING_CLOUD_BASE_URL] and may override to a local mock
 *   gateway via `-PmipoCloudBaseUrl=http://<lan-host>:8000`.
 */
object CloudEndpointPolicy {
    const val PROD_CLOUD_BASE_URL = "https://api.mipohome.com"
    const val STAGING_CLOUD_BASE_URL = "https://staging-api.mipohome.com"
    const val LEGACY_CLOUD_BASE_URL = "https://api.openmipo.com"

    fun normalizeUrl(raw: String): String = raw.trim().trimEnd('/')

    fun resolveDefaultBaseUrl(
        allowOverride: Boolean,
        buildConfigUrl: String,
    ): String {
        if (!allowOverride) {
            return PROD_CLOUD_BASE_URL
        }
        val cleaned = normalizeUrl(buildConfigUrl)
        return cleaned.ifBlank { STAGING_CLOUD_BASE_URL }
    }

    fun resolveEffectiveBaseUrl(
        allowOverride: Boolean,
        buildConfigUrl: String,
        urlExplicitlyOverridden: Boolean,
        savedUrl: String,
    ): String {
        if (!allowOverride) {
            return PROD_CLOUD_BASE_URL
        }
        val buildDefault = resolveDefaultBaseUrl(allowOverride = true, buildConfigUrl = buildConfigUrl)
        if (urlExplicitlyOverridden) {
            return buildDefault
        }
        val cleanedSaved = normalizeUrl(savedUrl)
        return if (
            cleanedSaved.isBlank() ||
            cleanedSaved.equals(LEGACY_CLOUD_BASE_URL, ignoreCase = true)
        ) {
            buildDefault
        } else {
            cleanedSaved
        }
    }

    /**
     * Returns true when the effective gateway URL points to a different backend than the one
     * stored in preferences (ignoring trailing slashes, case, and the legacy prod alias rename),
     * so stale `cloud_device_token` credentials are cleared instead of causing 401 deadlocks.
     */
    fun shouldInvalidateTokenOnGatewaySwitch(
        savedUrl: String,
        effectiveUrl: String,
    ): Boolean {
        val cleanSaved = normalizeUrl(savedUrl)
        val cleanEffective = normalizeUrl(effectiveUrl)
        if (cleanSaved.isBlank() || cleanEffective.isBlank()) {
            return false
        }
        if (cleanSaved.equals(cleanEffective, ignoreCase = true)) {
            return false
        }
        if (
            cleanSaved.equals(LEGACY_CLOUD_BASE_URL, ignoreCase = true) &&
            cleanEffective.equals(PROD_CLOUD_BASE_URL, ignoreCase = true)
        ) {
            return false
        }
        return true
    }
}
