package com.openmipo.hub

import com.openmipo.hub.alert.DirectTwilioClient
import com.openmipo.hub.cloud.MipoCloudClient
import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.AnonymousTelemetryPayload
import com.openmipo.hub.core.BackendMode
import com.openmipo.hub.core.ByokFallbackCooldown
import com.openmipo.hub.core.DailyTelemetryBuilder
import com.openmipo.hub.core.EmailValidator
import com.openmipo.hub.core.HybridAlertRouter
import com.openmipo.hub.core.ProlongedDownOverrideContext
import com.openmipo.hub.core.SlotAChoice
import com.openmipo.hub.core.SlotCChoice
import com.openmipo.hub.core.VisionVerificationResult
import com.openmipo.hub.core.WatcherConfig
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder

class HybridCloudAndTelemetryTest {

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
    fun cleanTwoModeRouterIsolatesCloudModeAndPureLocalMode() {
        val defaultCfg = WatcherConfig()
        assertEquals("https://api.mipohome.com", defaultCfg.cloudBaseUrl)
        assertEquals("cloud_free", defaultCfg.cloudTier)
        assertTrue(defaultCfg.isCloudModeSelected())

        // 1. Cloud Free (default mode): routes exclusively to Cloud AI + Cloud Email, even if local keys exist
        val cloudFree = WatcherConfig(
            backendMode = BackendMode.FREE_BETA_CLOUD,
            cloudEmail = "mom@example.com",
            cloudDeviceToken = "mipo_dev_abc",
            cloudEmailVerified = true,
            cloudTier = "cloud_free",
            cloudPhoneVerified = true,
            aiApiKey = "sk-local-ignored-in-cloud-mode",
            pushoverAppToken = "poIgnored",
            pushoverPrimaryUserKey = "usrIgnored",
        )
        val pCloudFree = HybridAlertRouter.plan(cloudFree)
        assertEquals(SlotAChoice.CLOUD_AI, pCloudFree.slotA)
        assertFalse(pCloudFree.canFallbackCustomAiToCloud)
        assertTrue(pCloudFree.slotB.sendCloudEmail)
        assertFalse(pCloudFree.slotB.sendPushover)
        assertEquals(SlotCChoice.NONE, pCloudFree.slotC)

        // 2. Cloud Plus with verified phone unlocks Cloud Voice
        val cloudPlus = cloudFree.copy(cloudTier = "cloud_plus")
        val pCloudPlus = HybridAlertRouter.plan(cloudPlus)
        assertEquals(SlotAChoice.CLOUD_AI, pCloudPlus.slotA)
        assertEquals(SlotCChoice.CLOUD_VOICE, pCloudPlus.slotC)

        // 3. Pure Local Mode (`SELF_MANAGED`): 0 bytes sent to Mipo Cloud even if cloud token is stored
        val pureLocal = cloudPlus.copy(
            backendMode = BackendMode.SELF_MANAGED,
            customTwilioAccountSid = "AC123",
            customTwilioAuthToken = "tok123",
            customTwilioFromNumber = "+14165550100",
            customTwilioToNumber = "+14165550199",
        )
        val pLocal = HybridAlertRouter.plan(pureLocal)
        assertEquals(SlotAChoice.CUSTOM_AI, pLocal.slotA)
        assertFalse(pLocal.canFallbackCustomAiToCloud)
        assertTrue(pLocal.slotB.sendPushover)
        assertFalse(pLocal.slotB.sendCloudEmail)
        assertEquals(SlotCChoice.CUSTOM_TWILIO, pLocal.slotC)

        assertFalse(
            HybridAlertRouter.shouldFallbackCustomAiToCloud(
                VisionVerificationResult(AiVerdict.UNAVAILABLE_FAIL_OPEN, httpStatus = 401),
                pureLocal,
            ),
        )
    }

    @Test
    fun byokFallbackCooldownEnforces24hWindowAndZeroJargon() {
        assertTrue(ByokFallbackCooldown.shouldShowReminder(0L, 1_000L))
        assertFalse(ByokFallbackCooldown.shouldShowReminder(1_000L, 1_000L + 3_600_000L))
        assertTrue(ByokFallbackCooldown.shouldShowReminder(1_000L, 1_000L + 86_400_000L))

        val text = ByokFallbackCooldown.calmNoticeText("photo review").lowercase()
        assertFalse(text.contains("byok"))
        assertFalse(text.contains("fail-open"))
        assertFalse(text.contains("failover"))
        assertFalse(text.contains("401"))
    }

    @Test
    fun dailyTelemetryPayloadIsCompactPureNumericAndZeroPii() {
        val json = DailyTelemetryBuilder.buildJson(
            AnonymousTelemetryPayload(
                anonId = "anon_1234567890abcdef",
                date = "2026-12-23",
                appVersion = "0.1.0",
                modelId = "yolo26n-pose",
                socModel = "SM7225",
                androidSdk = 34,
                videoSourceType = "BUILT_IN_CAMERA",
                avgInferenceMs = 198L,
                thermalPauseCount = 0,
                screenedCandidates = 3,
                aiFilteredFalsePositives = 2,
                pipelineHealthyRatio = 0.985,
            ),
        )
        assertTrue(json.toByteArray(Charsets.UTF_8).size < DailyTelemetryBuilder.MAX_PAYLOAD_BYTES)
        assertTrue(json.contains("\"model_id\": \"yolo26n-pose\""))
        assertTrue(json.contains("\"avg_inference_ms\": 198"))
        assertFalse(json.contains("email"))
        assertFalse(json.contains("phone"))
        assertFalse(json.contains("jpeg"))
    }

    @Test
    fun mipoCloudClientUsesMilestone16FormalV1Endpoints() {
        val baseUrl = server.url("").toString().trimEnd('/')
        val client = MipoCloudClient()

        // 1. Register -> /v1/register (defaults to cloud_free)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status":"VERIFICATION_EMAIL_SENT","device_id":"hub_1","device_token":"mipo_dev_xyz","tier":"cloud_free","monthly_ai_quota":20,"message":"Sent"}""",
            ),
        )
        val reg = client.register(
            baseUrl = baseUrl,
            email = "family@example.com",
            householdLabel = "Mom's Home",
            timezone = "America/Toronto",
            language = "zh-TW",
            acceptedTerms = true,
            acceptedPrivacy = true,
        )
        assertTrue(reg.ok)
        assertEquals("hub_1", reg.deviceId)
        assertEquals("mipo_dev_xyz", reg.deviceToken)
        assertEquals("cloud_free", reg.tier)
        val regReq = server.takeRequest()
        assertEquals("/v1/register", regReq.path)
        assertTrue(regReq.body.readUtf8().contains("\"language\":\"zh-tw\""))

        // 2. Heartbeat -> /v1/heartbeat
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ack":true,"tier":"cloud_free","active_days":5,"loyalty_target_days":30,"loyalty_voice_unlocked":false,"email_verified":true,"phone_verified":false,"quota_remaining":19,"voice_quota_remaining":0,"has_backup":false}""",
            ),
        )
        val hb = client.sendHeartbeat(
            baseUrl = baseUrl,
            deviceToken = "mipo_dev_xyz",
            pipelineHealthState = "OK",
            localDate = "2026-12-26",
            healthyMinutesToday = 120,
            uptimeSeconds = 7200,
        )
        assertTrue(hb.ok)
        assertEquals("cloud_free", hb.tier)
        assertTrue(hb.emailVerified)
        assertEquals(19, hb.quotaRemaining)
        val hbReq = server.takeRequest()
        assertEquals("/v1/heartbeat", hbReq.path)
        assertEquals("Bearer mipo_dev_xyz", hbReq.getHeader("Authorization"))

        // 3. Alert -> /v1/alert
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"event_id":"evt_99","ai_verdict":"CONFIRMED_SUSPECTED_FALL","ai_confidence":0.93,"ai_reason":"On floor","email_dispatched":true,"voice_escalation_scheduled":false,"ack_url":"https://api.mipohome.com/ack/evt_99?token=ack_1","quota_remaining":18,"voice_quota_remaining":0,"tier":"cloud_free"}""",
            ),
        )
        val alert = client.sendAlert(
            baseUrl = baseUrl,
            deviceToken = "mipo_dev_xyz",
            eventId = "evt_99",
            room = "Living Room",
            cues = listOf("POSE_TORSO_HORIZONTAL"),
            collageJpeg = byteArrayOf(1, 2, 3),
            prolongedDownOverride = ProlongedDownOverrideContext(160, 0.75, "Looked seated"),
        )
        assertTrue(alert.ok)
        assertEquals(AiVerdict.CONFIRMED_SUSPECTED_FALL, alert.aiVerdict)
        assertTrue(alert.emailDispatched)
        assertEquals("https://api.mipohome.com/ack/evt_99?token=ack_1", alert.ackUrl)
        val alertReq = server.takeRequest()
        assertEquals("/v1/alert", alertReq.path)
        val alertBody = alertReq.body.readUtf8()
        assertTrue(alertBody.contains("\"down_duration_seconds\":160"))

        // 4. Cloud Plus Billing Checkout -> /v1/billing/checkout
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"checkout_url":"https://api.mipohome.com/_mock/checkout?device_id=hub_1","tier":"cloud_free","mode":"mock"}""",
            ),
        )
        val co = client.createBillingCheckout(baseUrl, "mipo_dev_xyz")
        assertTrue(co.ok)
        assertEquals("mock", co.mode)
        assertEquals("/v1/billing/checkout", server.takeRequest().path)

        // 5. Telemetry -> /v1/telemetry
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"accepted":true}"""))
        val tRes = client.sendDailyTelemetry(baseUrl, """{"anon_id":"anon_12345678","date":"2026-12-26"}""")
        assertTrue(tRes.ok)
        val tReq = server.takeRequest()
        assertEquals("/v1/telemetry", tReq.path)
        assertEquals(null, tReq.getHeader("Authorization"))
    }

    @Test
    fun mipoCloudClientDeleteAccountUsesDeleteConfirmationAndHandlesErrors() {
        val baseUrl = server.url("").toString().trimEnd('/')
        val client = MipoCloudClient()

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ok":true,"deleted":true,"message":"Your Mipo Home cloud account and data have been permanently deleted."}""",
            ),
        )
        val okRes = client.deleteAccount(baseUrl, "mipo_dev_xyz")
        assertTrue(okRes.ok)
        assertEquals(200, okRes.httpStatus)
        assertTrue(okRes.message.contains("permanently deleted"))
        val okReq = server.takeRequest()
        assertEquals("DELETE", okReq.method)
        assertEquals("/v1/account", okReq.path)
        assertEquals("Bearer mipo_dev_xyz", okReq.getHeader("Authorization"))
        val okBody = okReq.body.readUtf8()
        assertTrue("Expected explicit DELETE confirmation body: $okBody", okBody.contains("\"confirm\":\"DELETE\""))

        server.enqueue(
            MockResponse().setResponseCode(401).setBody(
                """{"error":"UNAUTHORIZED_DEVICE","message":"Missing or invalid device token."}""",
            ),
        )
        val unauth = client.deleteAccount(baseUrl, "mipo_dev_bad")
        assertFalse(unauth.ok)
        assertEquals(401, unauth.httpStatus)
        assertEquals("UNAUTHORIZED_DEVICE", unauth.errorCode)
        assertEquals("Bearer mipo_dev_bad", server.takeRequest().getHeader("Authorization"))

        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":"EMAIL_VERIFICATION_PENDING","message":"Please confirm your email address before deleting your account."}""",
            ),
        )
        val unverified = client.deleteAccount(baseUrl, "mipo_dev_xyz")
        assertFalse(unverified.ok)
        assertEquals(403, unverified.httpStatus)
        assertEquals("EMAIL_VERIFICATION_PENDING", unverified.errorCode)
        assertTrue(unverified.message.contains("confirm your email"))
        server.takeRequest()
    }

    @Test
    fun directTwilioClientUsesBasicAuthAndInlineTwiml() {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"sid":"CA123"}"""))
        val twilio = DirectTwilioClient(apiBaseUrl = server.url("").toString().trimEnd('/'))
        val res = twilio.placeVoiceCall(
            accountSid = "AC_TEST_SID",
            authToken = "SECRET_TOK",
            fromNumber = "+14165550100",
            toNumber = "+14165550199",
            spokenMessage = "Urgent safety alert from Mipo Home.",
        )
        assertTrue(res.ok)
        val req = server.takeRequest()
        assertEquals("/Accounts/AC_TEST_SID/Calls.json", req.path)
        assertTrue(req.getHeader("Authorization")?.startsWith("Basic ") == true)
        val body = URLDecoder.decode(req.body.readUtf8(), "UTF-8")
        assertTrue(body.contains("To=+14165550199"))
        assertTrue(body.contains("<Say voice=\"Polly.Joanna\">"))
    }

    @Test
    fun emailValidatorAcceptsRealDomainsAndRejectsFakeSuffixes() {
        val validSamples = listOf(
            "user@gmail.com",
            "user@msn.com",
            "Family.Member+alerts@sub.company.co.uk",
            "care@mipohome.com",
            "user@163.com",
            "user@qq.com",
            "user@proton.me",
            "user@clinic.org",
            "user@home.cn",
            "user@yahoo.co.jp",
        )
        for (addr in validSamples) {
            val res = EmailValidator.validate(addr)
            assertTrue("Expected valid email: $addr (${res.reason})", res.valid)
        }

        val invalidSamples = listOf(
            "",
            "not-an-email",
            "a@b",
            "a..b@gmail.com",
            "user@gmail.abcdefg",
            "user@gmail.coma",
            "user@gmail.comaqqq",
            "user@gmail.con",
            "user@gamil.com",
            "user@domain.abcdefg",
            "user@example.com",
            "user@localhost",
            "user@home.invalid",
            "user name@gmail.com",
        )
        for (addr in invalidSamples) {
            val res = EmailValidator.validate(addr)
            assertFalse("Expected invalid email to be rejected: $addr", res.valid)
            assertTrue("Expected helpful reason for $addr", res.reason.isNotBlank())
        }

        assertTrue(EmailValidator.validateOptional("").valid)
        assertFalse(EmailValidator.validateOptional("backup@gmail.abcdefg").valid)
    }

    @Test
    fun cloudClientNormalizesAllNineLanguagesAndSendsLanguageOnAlertAndHeartbeat() {
        val client = MipoCloudClient()
        assertEquals("zh", client.normalizeCloudLanguage("zh-CN"))
        assertEquals("zh", client.normalizeCloudLanguage("zh"))
        assertEquals("zh-tw", client.normalizeCloudLanguage("zh-TW"))
        assertEquals("zh-tw", client.normalizeCloudLanguage("zh_Hant"))
        assertEquals("ja", client.normalizeCloudLanguage("ja-JP"))
        assertEquals("ko", client.normalizeCloudLanguage("ko"))
        assertEquals("es", client.normalizeCloudLanguage("es-MX"))
        assertEquals("pt", client.normalizeCloudLanguage("pt-BR"))
        assertEquals("fr", client.normalizeCloudLanguage("fr"))
        assertEquals("ar", client.normalizeCloudLanguage("ar"))
        assertEquals("en", client.normalizeCloudLanguage("en-US"))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"verdict":"FILTERED_FALSE_POSITIVE","confidence":0.95,"reason":"坐在椅子上"}"""))
        val alertRes = client.sendAlert(
            baseUrl = server.url("").toString().trimEnd('/'),
            deviceToken = "mipo_dev_test",
            eventId = "evt_lang_1",
            room = "Living Room",
            cues = listOf("POSE_TORSO_HORIZONTAL"),
            collageJpeg = byteArrayOf(1, 2, 3),
            language = "zh-CN",
        )
        assertTrue(alertRes.ok)
        val alertBody = server.takeRequest().body.readUtf8()
        assertTrue("Expected language=zh in alert payload: $alertBody", alertBody.contains("\"language\":\"zh\""))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"tier":"cloud_free","email_verified":true,"quota_remaining":20}"""))
        val hbRes = client.sendHeartbeat(
            baseUrl = server.url("").toString().trimEnd('/'),
            deviceToken = "mipo_dev_test",
            pipelineHealthState = "OK",
            localDate = "2026-12-26",
            healthyMinutesToday = 10,
            language = "zh-TW",
        )
        assertTrue(hbRes.ok)
        val hbBody = server.takeRequest().body.readUtf8()
        assertTrue("Expected language=zh-tw in heartbeat payload: $hbBody", hbBody.contains("\"language\":\"zh-tw\""))
    }
}
