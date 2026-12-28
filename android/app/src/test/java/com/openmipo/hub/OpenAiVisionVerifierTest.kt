package com.openmipo.hub

import com.openmipo.hub.alert.OpenAiVisionVerifier
import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.OpenAiResponseParser
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiVisionVerifierTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun parserHandlesStrictJsonAndMarkdownFences() {
        val plain = OpenAiResponseParser.parse(
            """{"is_fall": true, "confidence": 0.92, "reason": "Person collapsed on floor"}""",
        )
        assertNotNull(plain)
        assertEquals(AiVerdict.CONFIRMED_SUSPECTED_FALL, plain!!.verdict)
        assertEquals(0.92, plain.confidence!!, 0.001)
        assertEquals("Person collapsed on floor", plain.reason)

        val fenced = OpenAiResponseParser.parse(
            """
            ```json
            {"is_fall": false, "confidence": 1.4, "reason": "Sitting calmly on sofa"}
            ```
            """.trimIndent(),
        )
        assertNotNull(fenced)
        assertEquals(AiVerdict.FILTERED_FALSE_POSITIVE, fenced!!.verdict)
        assertEquals(1.0, fenced.confidence!!, 0.001)
    }

    @Test
    fun handlesHttp500FailOpenAndFailClosed() {
        val verifier = OpenAiVisionVerifier()
        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Error"))
        val failOpenRes = verifier.verify(
            baseUrl = server.url("/v1").toString(),
            model = "gpt-4o-mini",
            apiKey = "sk-test",
            collageJpeg = byteArrayOf(1, 2, 3),
            roomLabel = "Living Room",
            cues = listOf("HEIGHT_DROP_SLUMP"),
            failOpen = true,
        )
        assertEquals(AiVerdict.UNAVAILABLE_FAIL_OPEN, failOpenRes.verdict)

        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Error"))
        val failClosedRes = verifier.verify(
            baseUrl = server.url("/v1").toString(),
            model = "gpt-4o-mini",
            apiKey = "sk-test",
            collageJpeg = byteArrayOf(1, 2, 3),
            roomLabel = "Living Room",
            cues = listOf("HEIGHT_DROP_SLUMP"),
            failOpen = false,
        )
        assertEquals(AiVerdict.FILTERED_FALSE_POSITIVE, failClosedRes.verdict)
    }

    @Test
    fun rejectsMalformedBaseUrlWithoutCrashing() {
        val verifier = OpenAiVisionVerifier()
        val testRes = verifier.testConnection(
            baseUrl = "not-a-valid-url",
            model = "gpt-4o-mini",
            apiKey = "sk-test",
        )
        assertFalse(testRes.ok)
        assertTrue(testRes.message.contains("Invalid", ignoreCase = true))

        val verifyRes = verifier.verify(
            baseUrl = "not-a-valid-url",
            model = "gpt-4o-mini",
            apiKey = "sk-test",
            collageJpeg = byteArrayOf(1, 2, 3),
            roomLabel = "Living Room",
            cues = emptyList(),
            failOpen = true,
        )
        assertEquals(AiVerdict.UNAVAILABLE_FAIL_OPEN, verifyRes.verdict)
    }

    @Test
    fun extractsArrayContentAndReasoningFallbackAndUsesHigherTokenBudget() {
        assertTrue(OpenAiVisionVerifier.VERIFY_MAX_TOKENS >= 1024)

        val arrayResp = """
            {"choices":[{"finish_reason":"stop","message":{"content":[{"type":"text","text":"{\"is_fall\":true,\"confidence\":0.91,\"reason\":\"Person on floor\"}"}]}}]}
        """.trimIndent()
        val extracted = OpenAiVisionVerifier.extractAssistantText(arrayResp)
        val parsed = OpenAiResponseParser.parse(extracted.content)
        assertNotNull(parsed)
        assertEquals(AiVerdict.CONFIRMED_SUSPECTED_FALL, parsed!!.verdict)
        assertEquals("stop", OpenAiVisionVerifier.extractFinishReason(arrayResp))

        val reasoningResp = """
            {"choices":[{"finish_reason":"stop","message":{"content":"","reasoning_content":"Checking collage... {\"is_fall\":false,\"confidence\":0.82,\"reason\":\"Standing normally\"}"}}]}
        """.trimIndent()
        val extractedReasoning = OpenAiVisionVerifier.extractAssistantText(reasoningResp)
        val parsedReasoning = OpenAiResponseParser.parse(extractedReasoning.reasoning)
        assertNotNull(parsedReasoning)
        assertEquals(AiVerdict.FILTERED_FALSE_POSITIVE, parsedReasoning!!.verdict)
    }

    @Test
    fun autoRetriesOnFinishLengthTruncationAndSucceeds() {
        assertTrue(OpenAiVisionVerifier.VERIFY_MAX_TOKENS >= 3072)
        val verifier = OpenAiVisionVerifier()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"finish_reason":"length","message":{"content":"","reasoning_content":"Analyzing room panels in detail..."}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":"{\"is_fall\":true,\"confidence\":0.94,\"reason\":\"Person fallen on floor\"}"}}]}""",
            ),
        )

        val res = verifier.verify(
            baseUrl = server.url("/v1").toString(),
            model = "deepseek-flash",
            apiKey = "sk-test",
            collageJpeg = byteArrayOf(1, 2, 3),
            roomLabel = "c100",
            cues = listOf("POSE_TORSO_HORIZONTAL"),
            falsePositiveRefs = listOf(byteArrayOf(9, 8, 7)),
            failOpen = true,
            maxTokens = 1024,
        )
        assertEquals(AiVerdict.CONFIRMED_SUSPECTED_FALL, res.verdict)
        assertEquals(0.94, res.confidence!!, 0.001)
        assertEquals(2, server.requestCount)
        val firstReqBody = server.takeRequest().body.readUtf8()
        assertTrue("Expected separate system role message", firstReqBody.contains("\"role\":\"system\""))
        assertTrue("Expected observation-first JSON schema", firstReqBody.contains("\\\"reason\\\""))
        assertTrue("Expected labeled reference image block", firstReqBody.contains("Reference Image 1 (USER-CONFIRMED FALSE POSITIVE"))
        val retryReqBody = server.takeRequest().body.readUtf8()
        assertTrue("Retry must keep reference images (safety-first)", retryReqBody.contains("Reference Image 1"))
        assertTrue("Retry must include json_object response_format", retryReqBody.contains("\"response_format\":{\"type\":\"json_object\"}"))
    }

    @Test
    fun injectsPlanAResponseLanguageAndVerticalCollageOrderWhileKeepingEnglishSystemRubric() {
        val verifier = OpenAiVisionVerifier()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":"{\"reason\":\"老人在客厅滑倒在地超过10秒未起身\",\"is_fall\":true,\"confidence\":0.93}"}}]}""",
            ),
        )

        val res = verifier.verify(
            baseUrl = server.url("/v1").toString(),
            model = "gpt-4o-mini",
            apiKey = "sk-test",
            collageJpeg = byteArrayOf(1, 2, 3),
            roomLabel = "Living Room",
            cues = listOf("POSE_TORSO_HORIZONTAL"),
            responseLanguage = "zh-CN",
        )
        assertEquals(AiVerdict.CONFIRMED_SUSPECTED_FALL, res.verdict)
        assertTrue(res.reason.orEmpty().contains("客厅"))

        val reqBody = server.takeRequest().body.readUtf8()
        assertTrue("System rubric stays pure English", reqBody.contains("careful home safety vision verifier"))
        assertTrue("User prompt describes vertical top-to-bottom 3-panel collage", reqBody.contains("vertical collage stacked top-to-bottom"))
        assertTrue("User prompt instructs Simplified Chinese output", reqBody.contains("Simplified Chinese (简体中文)"))
    }
}
