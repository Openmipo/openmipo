package com.openmipo.hub

import com.openmipo.hub.server.LocalWebServer
import com.openmipo.hub.server.WebAdminApiHandler
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebAdminSecurityAndServerTest {

    private lateinit var server: LocalWebServer
    private val client = OkHttpClient()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private var secretStored = "sk-super-secret-do-not-leak"

    private var storedRulesYaml = "schema_version: 1\nmodel:\n  id: yolo26n-pose\n"
    private val yamlType = "text/yaml; charset=utf-8".toMediaType()

    private val handler = object : WebAdminApiHandler {
        override fun getStaticAsset(path: String): Pair<String, ByteArray> =
            "text/html" to "<h1>Mipo Home</h1>".toByteArray()

        override fun verifyPin(pin: String): Boolean = pin == "246810"
        override fun verifyQrToken(token: String): Boolean = token == "qr_valid_token_1234567890"
        override fun getStatusJson(): String = """{"watcher_running":true,"model_id":"yolo26n-pose"}"""
        override fun getSnapshotJpeg(overlay: Boolean, sourceId: String?): ByteArray = byteArrayOf(1, 2, 3)
        override fun getConfigJson(): String = """{"home_name":"My Home","self_managed":{"has_ai_api_key":${secretStored.isNotEmpty()}}}"""
        override fun updateConfig(bodyJson: String): Pair<Boolean, String> = true to "Saved"
        override fun getRulesYaml(): String = storedRulesYaml
        override fun updateRules(rawText: String): Pair<Boolean, String> {
            return if (rawText.contains("invalid")) {
                false to "Invalid rules YAML"
            } else {
                storedRulesYaml = rawText
                true to "Rules saved"
            }
        }
        override fun resetRules(): Pair<Boolean, String> {
            storedRulesYaml = "schema_version: 1\nmodel:\n  id: yolo26n-pose\n"
            return true to "Rules reset"
        }
        override fun getEventsJson(): String = """{"events":[]}"""
        override fun getEventCollageJpeg(eventId: String): ByteArray? = null
        override fun saveFalsePositive(eventId: String): Pair<Boolean, String> = true to "Saved FP"
        override fun setEventStarred(eventId: String, starred: Boolean): Pair<Boolean, String> = true to "Updated"
        override fun exportActivityJson(): String = """{"schema_version":"1.0.0"}"""
        override fun controlPause(): Pair<Boolean, String> = true to "Paused"
        override fun controlResume(): Pair<Boolean, String> = true to "Resumed"
        override fun controlRestart(): Pair<Boolean, String> = true to "Restarted"
        override fun testAi(): Pair<Boolean, String> = true to "AI OK"
        override fun testPushover(): Pair<Boolean, String> = true to "Pushover OK"
        override fun testHeartbeat(): Pair<Boolean, String> = true to "HB OK"
        override fun testDigest(): Pair<Boolean, String> = true to "Digest OK"
        override fun cloudRegister(bodyJson: String): Pair<Boolean, String> =
            if (bodyJson.contains("@")) true to "Verification email sent" else false to "Bad email"
        override fun cloudRefresh(): Pair<Boolean, String> = true to "Cloud Free active"
        override fun cloudCheckout(): Triple<Boolean, String, String?> =
            Triple(true, "Cloud Plus coming soon", null)
    }

    @Before
    fun setUp() {
        server = LocalWebServer(
            port = 0,
            handler = handler,
            allowedHostsProvider = { setOf("127.0.0.1", "localhost", "openmipo.local") },
        )
        server.start()
        val deadline = System.currentTimeMillis() + 3000L
        while (!server.isRunning && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun baseUrl() = "http://127.0.0.1:${server.boundPort}"

    @Test
    fun blocksDnsRebindingAndMissingCsrfHeader() {
        val rebindReq = Request.Builder()
            .url("${baseUrl()}/")
            .header("Host", "evil.example")
            .get()
            .build()
        client.newCall(rebindReq).execute().use { assertEquals(403, it.code) }

        val csrfReq = Request.Builder()
            .url("${baseUrl()}/api/login")
            .post("""{"pin":"246810"}""".toRequestBody(jsonType))
            .build()
        client.newCall(csrfReq).execute().use { assertEquals(403, it.code) }
    }

    @Test
    fun validLoginIssuesHttpOnlyCookieAndMasksSecrets() {
        val unauthReq = Request.Builder().url("${baseUrl()}/api/status").get().build()
        client.newCall(unauthReq).execute().use { assertEquals(401, it.code) }

        val loginReq = Request.Builder()
            .url("${baseUrl()}/api/login")
            .header("X-OpenMipo-Request", "1")
            .post("""{"pin":"246810"}""".toRequestBody(jsonType))
            .build()
        val setCookie = client.newCall(loginReq).execute().use { res ->
            assertEquals(200, res.code)
            res.header("Set-Cookie")
        }
        assertNotNull(setCookie)
        assertTrue(setCookie!!.contains("HttpOnly"))
        assertTrue(setCookie.contains("SameSite=Strict"))
        val cookiePair = setCookie.substringBefore(';')

        val cfgReq = Request.Builder()
            .url("${baseUrl()}/api/config")
            .header("Cookie", cookiePair)
            .get()
            .build()
        client.newCall(cfgReq).execute().use { res ->
            assertEquals(200, res.code)
            val body = res.body?.string().orEmpty()
            assertTrue(body.contains("has_ai_api_key"))
            assertFalse(body.contains(secretStored))
        }

        val exportReq = Request.Builder()
            .url("${baseUrl()}/api/export/activity.json")
            .header("Cookie", cookiePair)
            .get()
            .build()
        client.newCall(exportReq).execute().use { res ->
            assertEquals(200, res.code)
            assertTrue(res.body?.string().orEmpty().contains("1.0.0"))
        }
    }

    @Test
    fun fiveFailedLoginsTrigger429Lockout() {
        repeat(4) {
            val req = Request.Builder()
                .url("${baseUrl()}/api/login")
                .header("X-OpenMipo-Request", "1")
                .post("""{"pin":"000000"}""".toRequestBody(jsonType))
                .build()
            client.newCall(req).execute().use { assertEquals(401, it.code) }
        }
        val fifth = Request.Builder()
            .url("${baseUrl()}/api/login")
            .header("X-OpenMipo-Request", "1")
            .post("""{"pin":"000000"}""".toRequestBody(jsonType))
            .build()
        client.newCall(fifth).execute().use { res ->
            assertEquals(429, res.code)
            assertNotNull(res.header("Retry-After"))
        }
    }

    @Test
    fun rulesEndpointsRequireAuthCsrfAndValidatePayload() {
        // Unauthenticated GET /api/rules -> 401
        val unauthGet = Request.Builder().url("${baseUrl()}/api/rules").get().build()
        client.newCall(unauthGet).execute().use { assertEquals(401, it.code) }

        // Login
        val loginReq = Request.Builder()
            .url("${baseUrl()}/api/login")
            .header("X-OpenMipo-Request", "1")
            .post("""{"pin":"246810"}""".toRequestBody(jsonType))
            .build()
        val cookiePair = client.newCall(loginReq).execute().use { res ->
            assertEquals(200, res.code)
            res.header("Set-Cookie")!!.substringBefore(';')
        }

        // PUT /api/rules without CSRF header -> 403
        val noCsrf = Request.Builder()
            .url("${baseUrl()}/api/rules")
            .header("Cookie", cookiePair)
            .put("schema_version: 1\n".toRequestBody(yamlType))
            .build()
        client.newCall(noCsrf).execute().use { assertEquals(403, it.code) }

        // Valid PUT /api/rules -> 200 and persisted
        val validPut = Request.Builder()
            .url("${baseUrl()}/api/rules")
            .header("Cookie", cookiePair)
            .header("X-OpenMipo-Request", "1")
            .put("schema_version: 1\nsafety:\n  ai_max_tokens: 1024\n".toRequestBody(yamlType))
            .build()
        client.newCall(validPut).execute().use { assertEquals(200, it.code) }

        val getAfter = Request.Builder()
            .url("${baseUrl()}/api/rules")
            .header("Cookie", cookiePair)
            .get()
            .build()
        client.newCall(getAfter).execute().use { res ->
            assertEquals(200, res.code)
            assertTrue(res.body?.string().orEmpty().contains("ai_max_tokens: 1024"))
        }

        // Invalid PUT /api/rules -> 400
        val badPut = Request.Builder()
            .url("${baseUrl()}/api/rules")
            .header("Cookie", cookiePair)
            .header("X-OpenMipo-Request", "1")
            .put("invalid yaml".toRequestBody(yamlType))
            .build()
        client.newCall(badPut).execute().use { assertEquals(400, it.code) }

        // POST /api/rules/reset -> 200
        val resetReq = Request.Builder()
            .url("${baseUrl()}/api/rules/reset")
            .header("Cookie", cookiePair)
            .header("X-OpenMipo-Request", "1")
            .post("".toRequestBody(null))
            .build()
        client.newCall(resetReq).execute().use { assertEquals(200, it.code) }
    }

    @Test
    fun qrAutoLoginRequiresCsrfAndIssuesSessionCookie() {
        // Missing CSRF header -> 403
        val noCsrf = Request.Builder()
            .url("${baseUrl()}/api/login/qr")
            .post("""{"qr_token":"qr_valid_token_1234567890"}""".toRequestBody(jsonType))
            .build()
        client.newCall(noCsrf).execute().use { assertEquals(403, it.code) }

        // Invalid token -> 401
        val badToken = Request.Builder()
            .url("${baseUrl()}/api/login/qr")
            .header("X-OpenMipo-Request", "1")
            .post("""{"qr_token":"expired_or_wrong"}""".toRequestBody(jsonType))
            .build()
        client.newCall(badToken).execute().use { assertEquals(401, it.code) }

        // Valid QR token -> 200 + HttpOnly SameSite=Strict cookie
        val validQr = Request.Builder()
            .url("${baseUrl()}/api/login/qr")
            .header("X-OpenMipo-Request", "1")
            .post("""{"qr_token":"qr_valid_token_1234567890"}""".toRequestBody(jsonType))
            .build()
        val cookiePair = client.newCall(validQr).execute().use { res ->
            assertEquals(200, res.code)
            val setCookie = res.header("Set-Cookie")
            assertNotNull(setCookie)
            assertTrue(setCookie!!.contains("HttpOnly"))
            assertTrue(setCookie.contains("SameSite=Strict"))
            setCookie.substringBefore(';')
        }

        // Issued cookie accesses protected /api/status cleanly
        val statusReq = Request.Builder()
            .url("${baseUrl()}/api/status")
            .header("Cookie", cookiePair)
            .get()
            .build()
        client.newCall(statusReq).execute().use { assertEquals(200, it.code) }

        // Cloud endpoints enforce both session cookie and CSRF header
        val cloudNoCsrf = Request.Builder()
            .url("${baseUrl()}/api/cloud/register")
            .header("Cookie", cookiePair)
            .post("""{"email":"family@example.com"}""".toRequestBody(jsonType))
            .build()
        client.newCall(cloudNoCsrf).execute().use { assertEquals(403, it.code) }

        val cloudRegOk = Request.Builder()
            .url("${baseUrl()}/api/cloud/register")
            .header("Cookie", cookiePair)
            .header("X-OpenMipo-Request", "1")
            .post("""{"email":"family@example.com"}""".toRequestBody(jsonType))
            .build()
        client.newCall(cloudRegOk).execute().use { res ->
            assertEquals(200, res.code)
            assertTrue(res.body?.string().orEmpty().contains("Verification email sent"))
        }

        val cloudCo = Request.Builder()
            .url("${baseUrl()}/api/cloud/checkout")
            .header("Cookie", cookiePair)
            .header("X-OpenMipo-Request", "1")
            .post("{}".toRequestBody(jsonType))
            .build()
        client.newCall(cloudCo).execute().use { res ->
            assertEquals(200, res.code)
            assertTrue(res.body?.string().orEmpty().contains("\"checkout_url\":null"))
        }
    }
}
