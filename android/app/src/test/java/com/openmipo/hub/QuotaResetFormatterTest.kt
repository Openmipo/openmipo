package com.openmipo.hub

import com.openmipo.hub.cloud.MipoCloudClient
import com.openmipo.hub.core.QuotaResetFormatter
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class QuotaResetFormatterTest {
    @Test
    fun formatsUtcResetTimestampInCallerLocalTimezone() {
        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        val zh = QuotaResetFormatter.formatLocal("2027-02-01T00:00:00Z", isChinese = true, targetTimeZone = shanghai)
        assertEquals("2027年2月1日 08:00", zh)

        val utc = TimeZone.getTimeZone("UTC")
        val en = QuotaResetFormatter.formatLocal("2027-02-01T00:00:00Z", isChinese = false, targetTimeZone = utc)
        assertEquals("Feb 1, 2027, 00:00", en)
    }

    @Test
    fun fallsBackSafelyOnMalformedOrBlankTimestamps() {
        assertEquals("", QuotaResetFormatter.formatLocal("", isChinese = false))
        assertEquals("", QuotaResetFormatter.formatLocal("   ", isChinese = true))
        assertEquals("not-a-date (UTC)", QuotaResetFormatter.formatLocal("not-a-date", isChinese = false))
    }

    @Test
    fun cloudClientParsesQuotaResetAtFromHeartbeat() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "ok": true,
                      "tier": "cloud_free",
                      "email_verified": true,
                      "quota_remaining": 17,
                      "voice_quota_remaining": 0,
                      "quota_reset_at": "2027-02-01T00:00:00Z"
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val client = MipoCloudClient()
            val res = client.sendHeartbeat(
                baseUrl = server.url("/").toString().trimEnd('/'),
                deviceToken = "mipo_dev_test_token",
                pipelineHealthState = "HEALTHY",
                localDate = "2027-01-02",
                healthyMinutesToday = 15,
            )
            assertTrue(res.ok)
            assertEquals(17, res.quotaRemaining)
            assertEquals("2027-02-01T00:00:00Z", res.quotaResetAt)
        } finally {
            server.shutdown()
        }
    }
}
