package com.openmipo.hub.alert

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

data class PushoverSendResult(
    val ok: Boolean,
    val statusCode: Int,
    val receipt: String = "",
    val message: String,
)

data class ReceiptStatus(
    val ok: Boolean,
    val acknowledged: Boolean = false,
    val acknowledgedAtSec: Long = 0L,
    val expired: Boolean = false,
)

/**
 * Pushover REST API client supporting emergency alerts (`priority=2`, `retry >= 30`, `expire`,
 * `attachment_base64`), receipt polling, sibling receipt cancellation, and silent digests
 * (`priority=-1`, `html=1`). Uses `java.util.Base64` so JVM unit tests run natively without mocks.
 */
class PushoverClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
) {
    fun sendMessage(
        appToken: String,
        userKey: String,
        title: String,
        message: String,
        priority: Int = 0,
        sound: String? = null,
        retry: Int? = null,
        expire: Int? = null,
        html: Boolean = false,
        attachmentJpeg: ByteArray? = null,
    ): PushoverSendResult {
        if (appToken.isBlank() || userKey.isBlank()) {
            return PushoverSendResult(ok = false, statusCode = 0, message = "Pushover token or user key missing")
        }

        val formBuilder = FormBody.Builder()
            .add("token", appToken.trim())
            .add("user", userKey.trim())
            .add("title", title.take(250))
            .add("message", message.take(1024))
            .add("priority", priority.coerceIn(-2, 2).toString())

        if (!sound.isNullOrBlank()) {
            formBuilder.add("sound", sound)
        }
        if (html) {
            formBuilder.add("html", "1")
        }
        if (priority == 2) {
            val safeRetry = (retry ?: 120).coerceAtLeast(30)
            val safeExpire = (expire ?: 600).coerceIn(safeRetry, 10800)
            formBuilder.add("retry", safeRetry.toString())
            formBuilder.add("expire", safeExpire.toString())
        }
        if (attachmentJpeg != null && attachmentJpeg.isNotEmpty() && attachmentJpeg.size <= MAX_ATTACHMENT_BYTES) {
            val b64 = Base64.getEncoder().encodeToString(attachmentJpeg)
            formBuilder.add("attachment_base64", b64)
            formBuilder.add("attachment_type", "image/jpeg")
        }

        return try {
            val request = Request.Builder()
                .url("${apiBaseUrl.trimEnd('/')}/1/messages.json")
                .header("User-Agent", "MipoHome-Android/0.1")
                .post(formBuilder.build())
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val receipt = extractJsonString(body, "receipt").orEmpty()
                    PushoverSendResult(
                        ok = true,
                        statusCode = response.code,
                        receipt = receipt,
                        message = "Sent (${response.code})",
                    )
                } else {
                    val errText = extractFirstError(body).orEmpty()
                    PushoverSendResult(
                        ok = false,
                        statusCode = response.code,
                        message = if (errText.isNotBlank()) "HTTP ${response.code}: $errText" else "HTTP ${response.code}",
                    )
                }
            }
        } catch (_: IllegalArgumentException) {
            PushoverSendResult(ok = false, statusCode = 0, message = "Invalid Pushover API URL")
        } catch (e: IOException) {
            PushoverSendResult(ok = false, statusCode = 0, message = "Network error: ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            PushoverSendResult(ok = false, statusCode = 0, message = "Error: ${e.javaClass.simpleName}")
        }
    }

    fun checkReceipt(appToken: String, receipt: String): ReceiptStatus {
        if (appToken.isBlank() || receipt.isBlank()) return ReceiptStatus(ok = false)
        return try {
            val url = "${apiBaseUrl.trimEnd('/')}/1/receipts/${receipt.trim()}.json?token=${appToken.trim()}"
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "MipoHome-Android/0.1")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return ReceiptStatus(ok = false)
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return ReceiptStatus(ok = false)
                ReceiptStatus(
                    ok = true,
                    acknowledged = extractJsonLong(body, "acknowledged") == 1L,
                    acknowledgedAtSec = extractJsonLong(body, "acknowledged_at") ?: 0L,
                    expired = extractJsonLong(body, "expired") == 1L,
                )
            }
        } catch (_: Exception) {
            ReceiptStatus(ok = false)
        }
    }

    fun cancelReceipt(appToken: String, receipt: String): Boolean {
        if (appToken.isBlank() || receipt.isBlank()) return false
        return try {
            val body = FormBody.Builder()
                .add("token", appToken.trim())
                .build()
            val request = Request.Builder()
                .url("${apiBaseUrl.trimEnd('/')}/1/receipts/${receipt.trim()}/cancel.json")
                .post(body)
                .header("User-Agent", "MipoHome-Android/0.1")
                .build()

            httpClient.newCall(request).execute().use { response -> response.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun extractJsonString(json: String, key: String): String? =
        Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            .find(json)?.groupValues?.get(1)

    private fun extractJsonLong(json: String, key: String): Long? =
        Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)")
            .find(json)?.groupValues?.get(1)?.toLongOrNull()

    private fun extractFirstError(json: String): String? =
        Regex("\"errors\"\\s*:\\s*\\[\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            .find(json)?.groupValues?.get(1)

    companion object {
        const val DEFAULT_API_BASE_URL = "https://api.pushover.net"
        const val MAX_ATTACHMENT_BYTES = 5_242_880
        const val MIN_POLL_INTERVAL_MS = 5_000L

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
