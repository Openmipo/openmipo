package com.openmipo.hub

import com.openmipo.hub.cloud.HeartbeatClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HeartbeatClientTest {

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
    fun sendsGetPingToHealthchecksWhenPipelineHealthy() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("OK"))
        val client = HeartbeatClient()
        val pingUrl = server.url("/hc-uuid-1234/").toString()

        val result = client.pingHealthchecks(
            pingUrl = pingUrl,
            isHealthy = true,
        )

        assertTrue(result.ok)
        assertEquals(200, result.statusCode)

        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/hc-uuid-1234", req.path)
    }

    @Test
    fun sendsFailSignalToHealthchecksWhenPipelineUnhealthy() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("OK"))
        val client = HeartbeatClient()
        val pingUrl = server.url("/hc-uuid-1234").toString()

        val result = client.pingHealthchecks(
            pingUrl = pingUrl,
            isHealthy = false,
        )

        assertTrue(result.ok)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/hc-uuid-1234/fail", req.path)
    }

    @Test
    fun rejectsBlankPingUrlAndReportsHttpFailures() {
        val client = HeartbeatClient()
        assertFalse(client.pingHealthchecks("").ok)

        server.enqueue(MockResponse().setResponseCode(500))
        val failed = client.pingHealthchecks(server.url("/hc-uuid").toString())
        assertFalse(failed.ok)
        assertEquals(500, failed.statusCode)
    }

    @Test
    fun rejectsMalformedUrlWithoutCrashing() {
        val client = HeartbeatClient()

        val missingScheme = client.pingHealthchecks("hc-ping.com/missing-scheme")
        assertFalse(missingScheme.ok)
        assertEquals(0, missingScheme.statusCode)
        assertTrue(missingScheme.message.contains("Invalid URL", ignoreCase = true))

        val badHost = client.pingHealthchecks("http://bad host/abc")
        assertFalse(badHost.ok)
        assertEquals(0, badHost.statusCode)
        assertTrue(badHost.message.contains("Invalid URL", ignoreCase = true))
    }
}
