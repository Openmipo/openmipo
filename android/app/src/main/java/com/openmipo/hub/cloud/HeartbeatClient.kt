package com.openmipo.hub.cloud

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class HeartbeatResult(
    val ok: Boolean,
    val statusCode: Int,
    val message: String,
)

/**
 * Health-gated dead-man's-switch heartbeat client for Self-Managed Mode (Healthchecks.io).
 * When [isHealthy] is false (e.g. stalled video pipeline or prolonged >= 46C thermal pause),
 * sends a `/fail` ping so caregivers are notified instead of masking a blind hub as "online".
 */
class HeartbeatClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    fun pingHealthchecks(
        pingUrl: String,
        isHealthy: Boolean = true,
    ): HeartbeatResult {
        val targetUrl = buildHealthchecksUrl(pingUrl, isHealthy)
        if (targetUrl.isEmpty()) {
            return HeartbeatResult(ok = false, statusCode = 0, message = "Healthchecks ping URL not configured")
        }

        return try {
            val request = Request.Builder()
                .url(targetUrl)
                .get()
                .header("User-Agent", "MipoHome-Android/0.1")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val tag = if (isHealthy) "OK" else "FAIL_SIGNAL_SENT"
                    HeartbeatResult(ok = true, statusCode = response.code, message = "$tag (${response.code})")
                } else {
                    HeartbeatResult(
                        ok = false,
                        statusCode = response.code,
                        message = "HTTP ${response.code}",
                    )
                }
            }
        } catch (_: IllegalArgumentException) {
            HeartbeatResult(
                ok = false,
                statusCode = 0,
                message = "Invalid URL format (use https://...)",
            )
        } catch (e: IOException) {
            HeartbeatResult(
                ok = false,
                statusCode = 0,
                message = "Network error: ${e.javaClass.simpleName}",
            )
        } catch (e: Exception) {
            HeartbeatResult(
                ok = false,
                statusCode = 0,
                message = "Error: ${e.javaClass.simpleName}",
            )
        }
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()

        fun buildHealthchecksUrl(pingUrl: String, isHealthy: Boolean): String {
            val base = pingUrl.trim().trimEnd('/')
            if (base.isEmpty()) return ""
            val normalizedBase = if (base.endsWith("/fail")) base.removeSuffix("/fail") else base
            return if (isHealthy) normalizedBase else "$normalizedBase/fail"
        }
    }
}
