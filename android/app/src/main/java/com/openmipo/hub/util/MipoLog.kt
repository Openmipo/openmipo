package com.openmipo.hub.util

import android.util.Log
import com.openmipo.hub.BuildConfig
import com.openmipo.hub.core.UrlMasker

/**
 * Sanitized project-wide logger.
 * - `d()` emits verbose diagnostic output ONLY in `BuildConfig.DEBUG` builds so release
 *   builds stay quiet while debugging builds capture rich troubleshooting context.
 * - Always scrubs embedded URL credentials via [UrlMasker] and never throws in JVM tests.
 */
object MipoLog {
    private const val TAG = "OpenMipo"
    private val BEARER_REGEX = Regex("(?i)(bearer\\s+)[A-Za-z0-9._\\-]{6,}")
    private val QUERY_SECRET_REGEX = Regex("(?i)([?&](?:token|user|key|api_key|pin)=)[^&\\s]+")
    private val URL_REGEX = Regex("(?i)(?:rtsp|http|https)://[^\\s\"']+")

    fun d(message: String) {
        if (!BuildConfig.DEBUG) return
        val safe = sanitize(message)
        try {
            Log.d(TAG, safe)
        } catch (_: RuntimeException) {
            // Unmocked android.util.Log during JVM unit tests
        }
    }

    fun i(message: String) {
        val safe = sanitize(message)
        try {
            Log.i(TAG, safe)
        } catch (_: RuntimeException) {
        }
    }

    fun w(message: String, throwable: Throwable? = null) {
        val safe = sanitize(message)
        try {
            if (throwable != null) Log.w(TAG, safe, throwable) else Log.w(TAG, safe)
        } catch (_: RuntimeException) {
        }
    }

    fun e(message: String, throwable: Throwable? = null) {
        val safe = sanitize(message)
        try {
            if (throwable != null) Log.e(TAG, safe, throwable) else Log.e(TAG, safe)
        } catch (_: RuntimeException) {
        }
    }

    fun sanitize(raw: String): String {
        var out = URL_REGEX.replace(raw) { m -> UrlMasker.mask(m.value) }
        out = BEARER_REGEX.replace(out) { m -> "${m.groupValues[1]}***" }
        out = QUERY_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}***" }
        return out
    }
}
