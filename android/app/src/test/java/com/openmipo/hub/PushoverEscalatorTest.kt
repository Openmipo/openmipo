package com.openmipo.hub

import com.openmipo.hub.alert.PushoverClient
import com.openmipo.hub.alert.PushoverEscalator
import com.openmipo.hub.core.EscalationRecord
import com.openmipo.hub.core.EscalationStage
import com.openmipo.hub.core.EventResolution
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.storage.EscalationStore
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder

class PushoverEscalatorTest {

    private lateinit var server: MockWebServer

    private class FakeEscalationStore : EscalationStore {
        val records = linkedMapOf<String, EscalationRecord>()
        val suppressedIds = mutableSetOf<String>()
        var lastClosedResolution: EventResolution? = null
        var lastLatencySec: Int? = null

        override fun upsertEscalation(record: EscalationRecord) {
            records[record.eventId] = record
        }

        override fun getOpenEscalations(): List<EscalationRecord> =
            records.values.filter { it.stage != EscalationStage.CLOSED }

        override fun markStage2Suppressed(eventId: String, recoveryAtIso: String) {
            suppressedIds += eventId
        }

        override fun isStage2Suppressed(eventId: String): Boolean =
            eventId in suppressedIds

        override fun closeEscalation(
            eventId: String,
            resolution: EventResolution,
            acknowledgedLatencySeconds: Int?,
        ) {
            records[eventId]?.let { records[eventId] = it.copy(stage = EscalationStage.CLOSED) }
            lastClosedResolution = resolution
            lastLatencySec = acknowledgedLatencySeconds
        }
    }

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
    fun stage1SendIncludesEmergencyFieldsAndAttachment() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"receipt":"rcpt_1"}"""))
        val client = PushoverClient(apiBaseUrl = server.url("").toString().trimEnd('/'))
        val res = client.sendMessage(
            appToken = "appTok",
            userKey = "userPrimary",
            title = "Mipo Home Alert",
            message = "Test emergency",
            priority = 2,
            sound = "pushover",
            retry = 120,
            expire = 600,
            attachmentJpeg = byteArrayOf(10, 20, 30),
        )
        assertTrue(res.ok)
        val body = URLDecoder.decode(server.takeRequest().body.readUtf8(), "UTF-8")
        assertTrue(body.contains("priority=2"))
        assertTrue(body.contains("retry=120"))
        assertTrue(body.contains("expire=600"))
        assertTrue(body.contains("sound=pushover"))
        assertTrue(body.contains("attachment_base64="))
        assertTrue(body.contains("attachment_type=image/jpeg"))
    }

    @Test
    fun unackedStage1EscalatesToStage2AndBackupAckCancelsSiblingReceipts() = runTest {
        var nowMs = 1_000_000L
        val store = FakeEscalationStore()
        val client = PushoverClient(apiBaseUrl = server.url("").toString().trimEnd('/'))
        val escalator = PushoverEscalator(
            client = client,
            escalationStore = store,
            pollIntervalMs = 0L,
            clockMs = { nowMs },
        )
        val config = WatcherConfig(
            pushoverAppToken = "appTok",
            pushoverPrimaryUserKey = "userPrimary",
            pushoverBackupUserKey = "userBackup",
            escalationWaitSeconds = 120,
        )

        // Start Stage 1 using pre-persisted record (simulating restart recovery as well)
        val rec = EscalationRecord(
            eventId = "evt_test_1",
            room = "Living Room",
            timestampIso = "2026-12-22T21:00:00-04:00",
            stage = EscalationStage.STAGE1,
            startedAtMs = nowMs,
            stage1Receipt = "r_stage1",
            escalationWaitSeconds = 120,
            messageBody = "Suspected fall",
        )
        store.upsertEscalation(rec)

        // Cycle 1: elapsed 125s -> Stage 1 unacked -> send Stage 2 primary + backup
        nowMs += 125_000L
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"acknowledged":0,"expired":0}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"receipt":"r_s2_primary"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"receipt":"r_s2_backup"}"""))

        // Cycle 2: r_stage1 unacked, r_s2_primary unacked, r_s2_backup ACKNOWLEDGED ->
        // cancel r_stage1 & r_s2_primary + send Caregiver Claim Sync (priority=-1) to Primary
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"acknowledged":0,"expired":0}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"acknowledged":0,"expired":0}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"acknowledged":1,"acknowledged_at":1125}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1}"""))

        val resolution = escalator.monitorEscalation(
            initialRecord = rec,
            config = config,
            maxPollCycles = 5,
        )

        assertEquals(EventResolution.STAGE2_ACKNOWLEDGED, resolution)
        assertEquals(EventResolution.STAGE2_ACKNOWLEDGED, store.lastClosedResolution)
        assertNotNull(store.lastLatencySec)
        assertTrue(store.getOpenEscalations().isEmpty())

        val requests = mutableListOf<Pair<String, String>>()
        repeat(server.requestCount) {
            val req = server.takeRequest()
            requests += (req.path.orEmpty() to URLDecoder.decode(req.body.readUtf8(), "UTF-8"))
        }
        assertTrue(requests.any { it.first.contains("/1/receipts/r_stage1/cancel.json") })
        assertTrue(requests.any { it.first.contains("/1/receipts/r_s2_primary/cancel.json") })
        assertTrue(
            "Expected quiet Caregiver Claim Sync to Primary user",
            requests.any { (path, body) ->
                path.contains("/1/messages.json") &&
                    body.contains("user=userPrimary") &&
                    body.contains("priority=-1") &&
                    body.contains("Backup caregiver confirmed")
            },
        )
    }

    @Test
    fun recoveryObservedPausesStage2SirenWhilePollingStage1() = runTest {
        var nowMs = 2_000_000L
        val store = FakeEscalationStore()
        val client = PushoverClient(apiBaseUrl = server.url("").toString().trimEnd('/'))
        val escalator = PushoverEscalator(
            client = client,
            escalationStore = store,
            pollIntervalMs = 0L,
            clockMs = { nowMs },
        )
        val config = WatcherConfig(
            pushoverAppToken = "appTok",
            pushoverPrimaryUserKey = "userPrimary",
            pushoverBackupUserKey = "userBackup",
            escalationWaitSeconds = 120,
        )

        val rec = EscalationRecord(
            eventId = "evt_option_a",
            room = "Living Room",
            timestampIso = "2026-12-22T22:12:00-04:00",
            stage = EscalationStage.STAGE1,
            startedAtMs = nowMs,
            stage1Receipt = "r_stage1_a",
            escalationWaitSeconds = 120,
            messageBody = "Suspected fall",
        )
        store.upsertEscalation(rec)
        store.markStage2Suppressed(rec.eventId, "2026-12-22T22:13:00-04:00")

        // Past escalationWaitSeconds (150s), Stage 1 still unacked on cycle 1, then acked on cycle 2
        nowMs += 150_000L
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"acknowledged":0,"expired":0}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"acknowledged":1,"acknowledged_at":2150}"""))

        val resolution = escalator.monitorEscalation(
            initialRecord = rec,
            config = config,
            maxPollCycles = 5,
        )

        assertEquals(EventResolution.STAGE1_ACKNOWLEDGED, resolution)
        // Must NEVER send Stage 2 siren messages to /1/messages.json
        assertEquals(2, server.requestCount)
        repeat(server.requestCount) {
            val reqPath = server.takeRequest().path.orEmpty()
            assertTrue("Unexpected request path: $reqPath", reqPath.contains("/1/receipts/r_stage1_a.json"))
        }
    }
}
