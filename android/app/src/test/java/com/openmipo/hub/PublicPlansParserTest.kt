package com.openmipo.hub

import com.openmipo.hub.cloud.MipoCloudClient
import com.openmipo.hub.core.PublicPlansParser
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicPlansParserTest {
    @Test
    fun parsesActivePromoAndFormatsSummary() {
        val raw = """
            {
              "ok": true,
              "reset_rule": "utc_calendar_month",
              "next_reset_at": "2027-02-01T00:00:00Z",
              "plans": {
                "cloud_free": { "tier_id": "cloud_free", "monthly_ai_checks": 25, "monthly_voice_calls": 0 },
                "cloud_plus": {
                  "tier_id": "cloud_plus",
                  "monthly_ai_checks": 250,
                  "monthly_voice_calls": 40,
                  "price_usd": "9.99",
                  "billing_period": "month",
                  "checkout_ready": true
                }
              },
              "promo": {
                "badge_en": "Launch Offer · 50% Off",
                "badge_zh": "首发体验 · 5 折",
                "code": "MIPO50",
                "ends_at": "2027-03-01T00:00:00Z"
              }
            }
        """.trimIndent()

        val parsed = PublicPlansParser.parse(raw)
        assertNotNull(parsed)
        assertEquals(25, parsed!!.freeMonthlyAi)
        assertEquals(250, parsed.plusMonthlyAi)
        assertEquals(40, parsed.plusMonthlyVoice)
        assertEquals("9.99", parsed.plusPriceUsd)
        assertTrue(parsed.checkoutReady)
        assertEquals("首发体验 · 5 折（优惠码：MIPO50）", parsed.formatPromoLine(isChinese = true))
        assertEquals("Launch Offer · 50% Off (code: MIPO50)", parsed.formatPromoLine(isChinese = false))
        assertTrue(parsed.formatPlusSummary(isChinese = false).contains("$9.99/mo"))
        assertTrue(parsed.formatPlusSummary(isChinese = true).contains("250"))
    }

    @Test
    fun handlesNullPromoAndMalformedJsonSafely() {
        val raw = """
            {
              "ok": true,
              "reset_rule": "utc_calendar_month",
              "next_reset_at": "2027-02-01T00:00:00Z",
              "plans": {
                "cloud_free": { "tier_id": "cloud_free", "monthly_ai_checks": 20, "monthly_voice_calls": 0 },
                "cloud_plus": {
                  "tier_id": "cloud_plus",
                  "monthly_ai_checks": 200,
                  "monthly_voice_calls": 30,
                  "price_usd": null,
                  "billing_period": "month",
                  "checkout_ready": false
                }
              },
              "promo": null
            }
        """.trimIndent()
        val parsed = PublicPlansParser.parse(raw)
        assertNotNull(parsed)
        assertNull(parsed!!.promo)
        assertNull(parsed.plusPriceUsd)
        assertEquals("", parsed.formatPromoLine(isChinese = false))

        assertNull(PublicPlansParser.parse("not json"))
        assertNull(PublicPlansParser.parse("""{"ok":false}"""))
    }

    @Test
    fun clientFetchesPublicPlansViaHttp() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "ok": true,
                      "reset_rule": "utc_calendar_month",
                      "next_reset_at": "2027-02-01T00:00:00Z",
                      "plans": {
                        "cloud_free": { "tier_id": "cloud_free", "monthly_ai_checks": 20, "monthly_voice_calls": 0 },
                        "cloud_plus": {
                          "tier_id": "cloud_plus",
                          "monthly_ai_checks": 200,
                          "monthly_voice_calls": 30,
                          "price_usd": "9.99",
                          "billing_period": "month",
                          "checkout_ready": true
                        }
                      },
                      "promo": null
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val res = MipoCloudClient().fetchPublicPlans(server.url("/").toString().trimEnd('/'))
            assertNotNull(res)
            assertEquals(200, res!!.plusMonthlyAi)
            assertEquals("9.99", res.plusPriceUsd)
        } finally {
            server.shutdown()
        }
    }
}
