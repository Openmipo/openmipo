package com.openmipo.hub.alert

import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.LocalizedAlertTemplates
import com.openmipo.hub.core.OpenAiResponseParser
import com.openmipo.hub.core.VisionVerificationResult
import com.openmipo.hub.util.MipoLog
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

data class ConnectionTestResult(
    val ok: Boolean,
    val message: String,
)

/**
 * Standard OpenAI-compatible multimodal Cloud AI verifier (BYOK — works with OpenAI,
 * OpenRouter, Gemini OpenAI endpoint, DeepSeek, Qwen, or local vLLM/Ollama).
 *
 * Prompt architecture (shared cross-platform in `openmipo/config/prompts/verify_system.txt`):
 * - Separate `role: "system"` message carrying the safety-first verification rubric and
 *   observation-first JSON schema (`{"reason": ..., "is_fall": ..., "confidence": ...}`).
 * - Separate `role: "user"` message with interleaved `[text label] + [image]` multimodal blocks
 *   so every user-confirmed false-positive reference image and the current 3-panel collage are
 *   unambiguously labeled.
 * - Safety-first token budget (`>= 3072`, automatic 1-shot retry at `4096` + `json_object` if a
 *   reasoning model ever hits `finish=length`, without dropping reference images).
 */
class OpenAiVisionVerifier(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val systemPromptProvider: () -> String = { DEFAULT_SYSTEM_PROMPT },
) {
    fun verify(
        baseUrl: String,
        model: String,
        apiKey: String,
        collageJpeg: ByteArray?,
        roomLabel: String,
        cues: List<String>,
        falsePositiveRefs: List<ByteArray> = emptyList(),
        failOpen: Boolean = true,
        maxTokens: Int = VERIFY_MAX_TOKENS,
        systemPromptOverride: String? = null,
        responseLanguage: String = "en",
    ): VisionVerificationResult {
        val fallbackVerdict = if (failOpen) {
            AiVerdict.UNAVAILABLE_FAIL_OPEN
        } else {
            AiVerdict.FILTERED_FALSE_POSITIVE
        }

        if (apiKey.isBlank() || baseUrl.isBlank() || model.isBlank()) {
            return VisionVerificationResult(
                verdict = AiVerdict.SKIPPED,
                reason = "Cloud AI verification not configured",
            )
        }
        if (collageJpeg == null || collageJpeg.isEmpty()) {
            MipoLog.w("Cloud AI verify skipped for '$roomLabel': empty collage frame")
            return VisionVerificationResult(
                verdict = fallbackVerdict,
                reason = "No collage frame available",
            )
        }

        val endpoint = "${baseUrl.trim().trimEnd('/')}/chat/completions"
        val cuesText = if (cues.isEmpty()) "sustained horizontal/slump posture" else cues.joinToString(", ")
        val systemPrompt = (systemPromptOverride?.trim().takeIf { !it.isNullOrEmpty() })
            ?: systemPromptProvider().trim().ifEmpty { DEFAULT_SYSTEM_PROMPT }
        val firstMaxTokens = maxOf(maxTokens, VERIFY_MAX_TOKENS).coerceIn(256, MAX_ALLOWED_TOKENS)

        val firstAttempt = executeVerifyCall(
            endpoint = endpoint,
            model = model.trim(),
            apiKey = apiKey.trim(),
            systemPrompt = systemPrompt,
            roomLabel = roomLabel,
            cuesText = cuesText,
            collageJpeg = collageJpeg,
            falsePositiveRefs = falsePositiveRefs,
            maxTokens = firstMaxTokens,
            includeJsonResponseFormat = false,
            fallbackVerdict = fallbackVerdict,
            failOpen = failOpen,
            responseLanguage = responseLanguage,
        )
        if (firstAttempt.parsed != null || firstAttempt.finishReason != "length") {
            return firstAttempt.result
        }

        // Automatic 1-shot safety recovery if a reasoning model still exhausts max_tokens.
        // Preserves full reference images & safety rubric; raises budget to 4096 + json_object.
        val retryMaxTokens = maxOf(firstMaxTokens * 2, RETRY_MAX_TOKENS).coerceAtMost(MAX_ALLOWED_TOKENS)
        MipoLog.w(
            "Cloud AI verify hit finish=length at maxTokens=$firstMaxTokens for '$roomLabel'; " +
                "retrying once with maxTokens=$retryMaxTokens + json_object.",
        )
        val secondAttempt = executeVerifyCall(
            endpoint = endpoint,
            model = model.trim(),
            apiKey = apiKey.trim(),
            systemPrompt = systemPrompt,
            roomLabel = roomLabel,
            cuesText = cuesText,
            collageJpeg = collageJpeg,
            falsePositiveRefs = falsePositiveRefs,
            maxTokens = retryMaxTokens,
            includeJsonResponseFormat = true,
            fallbackVerdict = fallbackVerdict,
            failOpen = failOpen,
            responseLanguage = responseLanguage,
        )
        if (secondAttempt.parsed != null) {
            return secondAttempt.result
        }
        if (secondAttempt.httpStatus == 400) {
            MipoLog.w("Cloud AI retry rejected json_object (HTTP 400); retrying once without response_format.")
            return executeVerifyCall(
                endpoint = endpoint,
                model = model.trim(),
                apiKey = apiKey.trim(),
                systemPrompt = systemPrompt,
                roomLabel = roomLabel,
                cuesText = cuesText,
                collageJpeg = collageJpeg,
                falsePositiveRefs = falsePositiveRefs,
                maxTokens = retryMaxTokens,
                includeJsonResponseFormat = false,
                fallbackVerdict = fallbackVerdict,
                failOpen = failOpen,
                responseLanguage = responseLanguage,
            ).result
        }
        return secondAttempt.result
    }

    private data class VerifyCallOutcome(
        val parsed: VisionVerificationResult?,
        val result: VisionVerificationResult,
        val finishReason: String = "unknown",
        val httpStatus: Int? = null,
    )

    private fun executeVerifyCall(
        endpoint: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        roomLabel: String,
        cuesText: String,
        collageJpeg: ByteArray,
        falsePositiveRefs: List<ByteArray>,
        maxTokens: Int,
        includeJsonResponseFormat: Boolean,
        fallbackVerdict: AiVerdict,
        failOpen: Boolean,
        responseLanguage: String,
    ): VerifyCallOutcome {
        val payloadJson = buildVerifyPayloadJson(
            model = model,
            maxTokens = maxTokens,
            systemPrompt = systemPrompt,
            roomLabel = roomLabel,
            cuesText = cuesText,
            falsePositiveRefs = falsePositiveRefs.take(4),
            collageJpeg = collageJpeg,
            includeJsonResponseFormat = includeJsonResponseFormat,
            responseLanguage = responseLanguage,
        )

        MipoLog.d(
            "Cloud AI verify request: endpoint=$endpoint model=$model " +
                "collageBytes=${collageJpeg.size} fpRefs=${falsePositiveRefs.take(4).size} " +
                "maxTokens=$maxTokens jsonFmt=$includeJsonResponseFormat",
        )

        return try {
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .header("User-Agent", "MipoHome-Android/0.1")
                .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val snippet = body.replace('\n', ' ').take(220)
                    MipoLog.w("Cloud AI verify HTTP ${response.code}: $snippet")
                    val res = VisionVerificationResult(
                        verdict = fallbackVerdict,
                        reason = "Cloud AI HTTP ${response.code} (${if (failOpen) "fail-open" else "filtered"})",
                        httpStatus = response.code,
                    )
                    return VerifyCallOutcome(parsed = null, result = res, httpStatus = response.code)
                }

                val finishReason = extractFinishReason(body)
                val extracted = extractAssistantText(body)
                MipoLog.d(
                    "Cloud AI verify response: http=${response.code} finish=$finishReason " +
                        "contentLen=${extracted.content.length} reasoningLen=${extracted.reasoning.length} " +
                        "preview='${extracted.content.replace('\n', ' ').take(240)}'",
                )

                val parsed = OpenAiResponseParser.parse(extracted.content, response.code)
                    ?: OpenAiResponseParser.parse(extracted.reasoning, response.code)
                if (parsed == null) {
                    MipoLog.w(
                        "Cloud AI response unparseable (finish=$finishReason, bodyLen=${body.length}, " +
                            "content='${extracted.content.replace('\n', ' ').take(280)}', " +
                            "reasoningTail='${extracted.reasoning.replace('\n', ' ').takeLast(200)}')",
                    )
                }
                val finalRes = parsed ?: VisionVerificationResult(
                    verdict = fallbackVerdict,
                    reason = "Cloud AI response unparseable (finish=$finishReason, ${if (failOpen) "fail-open" else "filtered"})",
                    httpStatus = response.code,
                )
                VerifyCallOutcome(
                    parsed = parsed,
                    result = finalRes,
                    finishReason = finishReason,
                    httpStatus = response.code,
                )
            }
        } catch (_: IllegalArgumentException) {
            MipoLog.w("Cloud AI verify failed: invalid base URL format")
            val res = VisionVerificationResult(
                verdict = fallbackVerdict,
                reason = "Invalid Cloud AI base URL format",
            )
            VerifyCallOutcome(parsed = null, result = res)
        } catch (e: IOException) {
            MipoLog.w("Cloud AI verify IO error: ${e.javaClass.simpleName}: ${e.message}")
            val res = VisionVerificationResult(
                verdict = fallbackVerdict,
                reason = "Mipo could not reach Cloud AI: ${e.javaClass.simpleName}",
            )
            VerifyCallOutcome(parsed = null, result = res)
        } catch (e: Exception) {
            MipoLog.w("Cloud AI verify unexpected error: ${e.javaClass.simpleName}: ${e.message}")
            val res = VisionVerificationResult(
                verdict = fallbackVerdict,
                reason = "Cloud AI error: ${e.javaClass.simpleName}",
            )
            VerifyCallOutcome(parsed = null, result = res)
        }
    }

    fun testConnection(
        baseUrl: String,
        model: String,
        apiKey: String,
    ): ConnectionTestResult {
        if (baseUrl.isBlank() || model.isBlank() || apiKey.isBlank()) {
            return ConnectionTestResult(ok = false, message = "Enter AI Base URL, Model, and API Key first.")
        }
        val endpoint = "${baseUrl.trim().trimEnd('/')}/chat/completions"
        val payloadJson = buildString {
            append("{\"model\":").append(jsonString(model.trim()))
            append(",\"temperature\":0.0,\"max_tokens\":").append(TEST_MAX_TOKENS)
            append(",\"messages\":[{\"role\":\"user\",\"content\":\"Reply with JSON: {\\\"ok\\\":true}\"}]}")
        }
        return try {
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .header("Content-Type", "application/json")
                .header("User-Agent", "MipoHome-Android/0.1")
                .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    MipoLog.i("Cloud AI test OK (${response.code}) model=${model.trim()}")
                    ConnectionTestResult(ok = true, message = "Cloud AI test OK (${response.code}) · model=${model.trim()}")
                } else {
                    MipoLog.w("Cloud AI test failed HTTP ${response.code}: ${body.replace('\n', ' ').take(200)}")
                    ConnectionTestResult(ok = false, message = "Cloud AI test failed: HTTP ${response.code}")
                }
            }
        } catch (_: IllegalArgumentException) {
            ConnectionTestResult(ok = false, message = "Invalid Cloud AI base URL format (use https://...)")
        } catch (e: IOException) {
            ConnectionTestResult(ok = false, message = "Mipo could not reach Cloud AI: ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            ConnectionTestResult(ok = false, message = "Cloud AI error: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Builds the OpenAI-compatible multimodal request JSON using pure Kotlin (no stubbed `org.json`
     * surprises in JVM tests) with separate `system` + interleaved labeled `user` content blocks.
     */
    private fun buildVerifyPayloadJson(
        model: String,
        maxTokens: Int,
        systemPrompt: String,
        roomLabel: String,
        cuesText: String,
        falsePositiveRefs: List<ByteArray>,
        collageJpeg: ByteArray,
        includeJsonResponseFormat: Boolean,
        responseLanguage: String,
    ): String = buildString {
        val targetLangName = LocalizedAlertTemplates.aiResponseLanguageName(responseLanguage)
        append('{')
        append("\"model\":").append(jsonString(model)).append(',')
        append("\"temperature\":0.0,")
        append("\"max_tokens\":").append(maxTokens).append(',')
        if (includeJsonResponseFormat) {
            append("\"response_format\":{\"type\":\"json_object\"},")
        }
        append("\"messages\":[")
        append("{\"role\":\"system\",\"content\":").append(jsonString(systemPrompt)).append("},")
        append("{\"role\":\"user\",\"content\":[")

        var firstPart = true
        fun appendPart(rawJson: String) {
            if (!firstPart) append(',')
            firstPart = false
            append(rawJson)
        }

        // Interleave explicit text labels before every reference image
        for ((idx, refBytes) in falsePositiveRefs.withIndex()) {
            val label = "Reference Image ${idx + 1} (USER-CONFIRMED FALSE POSITIVE from this home — NOT a fall; avoid alerting on similar scenes):"
            appendPart("{\"type\":\"text\",\"text\":${jsonString(label)}}")
            val refB64 = Base64.getEncoder().encodeToString(refBytes)
            appendPart("{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/jpeg;base64,$refB64\"}}")
        }

        val eventPrompt = "Current Event Sequence from room '$roomLabel': chronological 3-panel vertical collage " +
            "stacked top-to-bottom (Top: Before, Middle: Onset, Bottom: Still Down after wait; Mipo cues: $cuesText). " +
            "Determine if a person has accidentally fallen on the floor or slumped/collapsed unable to stand. " +
            "Write the \"reason\" field strictly in $targetLangName in one concise, plain-language sentence for family members " +
            "(keep JSON keys \"reason\", \"is_fall\", \"confidence\" in English). Return JSON only."
        appendPart("{\"type\":\"text\",\"text\":${jsonString(eventPrompt)}}")
        val collageB64 = Base64.getEncoder().encodeToString(collageJpeg)
        appendPart("{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/jpeg;base64,$collageB64\"}}")

        append("]}]}")
    }

    private fun jsonString(raw: String): String = buildString(raw.length + 16) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    data class ExtractedAssistantText(
        val content: String,
        val reasoning: String,
    )

    companion object {
        const val VERIFY_MAX_TOKENS = 3072
        const val RETRY_MAX_TOKENS = 4096
        const val MAX_ALLOWED_TOKENS = 8192
        const val TEST_MAX_TOKENS = 64

        val DEFAULT_SYSTEM_PROMPT: String =
            "You are a careful home safety vision verifier assisting Mipo with senior fall detection. " +
                "Examine the current event image or chronological sequence of event frames " +
                "(and any labeled normal reference images or user-confirmed false-positive examples of the same home, if provided). " +
                "When multiple sequential frames are provided, pay close attention to temporal motion across frames " +
                "(such as slowly slumping or sliding onto the floor and staying down, versus bending briefly or getting back up). " +
                "When user-confirmed false-positive reference images are provided, treat similar postures/locations as NON-FALLS " +
                "unless there is clear new evidence of an accidental fall onto the floor. " +
                "Distinguish an accidental fall onto the floor from normal activities such as lying on a bed or sofa, " +
                "sitting in a chair, bending briefly, or pets on the floor. " +
                "Respond ONLY with a valid JSON object matching this exact schema (write \"reason\" first so your observation guides your decision): " +
                "{\"reason\": \"brief objective observation\", \"is_fall\": true/false, \"confidence\": 0.0-1.0}"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val FINISH_REASON_REGEX = Regex("\"finish_reason\"\\s*:\\s*\"([^\"]+)\"")
        private val STRING_CONTENT_REGEX = Regex("\"content\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        private val ARRAY_TEXT_REGEX = Regex("\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        private val REASONING_CONTENT_REGEX = Regex("\"reasoning_content\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

        fun extractFinishReason(responseJson: String): String {
            return try {
                val root = JSONObject(responseJson)
                val first = root.optJSONArray("choices")?.optJSONObject(0)
                val fromJson = first?.optString("finish_reason", "").orEmpty()
                if (fromJson.isNotBlank()) return fromJson
                FINISH_REASON_REGEX.find(responseJson)?.groupValues?.get(1) ?: "unknown"
            } catch (_: Exception) {
                FINISH_REASON_REGEX.find(responseJson)?.groupValues?.get(1) ?: "unknown"
            }
        }

        fun extractAssistantText(responseJson: String): ExtractedAssistantText {
            try {
                val root = JSONObject(responseJson)
                val msg = root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                if (msg != null) {
                    val rawContent = msg.opt("content")
                    val content = when (rawContent) {
                        is String -> rawContent
                        is JSONArray -> buildString {
                            for (i in 0 until rawContent.length()) {
                                val part = rawContent.optJSONObject(i)
                                val txt = part?.optString("text", "").orEmpty()
                                if (txt.isNotEmpty()) {
                                    if (isNotEmpty()) append('\n')
                                    append(txt)
                                }
                            }
                        }
                        else -> ""
                    }
                    val reasoning = msg.optString("reasoning_content", "")
                    if (content.isNotBlank() || reasoning.isNotBlank()) {
                        return ExtractedAssistantText(content, reasoning)
                    }
                }
            } catch (_: Exception) {
                // Fall back to pure-Kotlin extraction below
            }

            val regexContent = STRING_CONTENT_REGEX.find(responseJson)?.groupValues?.get(1)?.let(::unescape)
                ?: ARRAY_TEXT_REGEX.findAll(responseJson).map { unescape(it.groupValues[1]) }.joinToString("\n")
            val regexReasoning = REASONING_CONTENT_REGEX.find(responseJson)?.groupValues?.get(1)?.let(::unescape).orEmpty()
            return ExtractedAssistantText(regexContent, regexReasoning)
        }

        private fun unescape(raw: String): String =
            raw.replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
                .replace("\\\\", "\\")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
