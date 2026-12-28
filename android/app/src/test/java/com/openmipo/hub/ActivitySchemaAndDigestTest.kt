package com.openmipo.hub

import com.openmipo.hub.core.ActivitySchemaExporter
import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.DailySummaryRecord
import com.openmipo.hub.core.DigestHtmlFormatter
import com.openmipo.hub.core.DigestSchedule
import com.openmipo.hub.core.DigestScheduleEvaluator
import com.openmipo.hub.core.EventResolution
import com.openmipo.hub.core.HourlyActivityRecord
import com.openmipo.hub.core.JournalEventRecord
import com.openmipo.hub.core.OperatingMode
import com.openmipo.hub.core.TriggerSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivitySchemaAndDigestTest {

    @Test
    fun exporterOutputsAllContractRequiredFields() {
        val json = ActivitySchemaExporter.exportJson(
            exportedAtIso = "2026-12-22T21:30:00-04:00",
            appVersion = "0.1.0",
            timezone = "America/Toronto",
            operatingMode = OperatingMode.GUARD_SCREEN,
            householdLabel = "My Home",
            modalities = listOf("BUILT_IN_CAMERA", "RTSP_CAMERA"),
            hourlyActivity = listOf(
                HourlyActivityRecord(
                    hourStart = "2026-12-22T20:00:00-04:00",
                    room = "living_room",
                    activeMinutes = 25,
                    restZoneMinutes = 10,
                    visitorMultiPersonMinutes = 5,
                    framesEvaluated = 180,
                ),
            ),
            dailySummaries = listOf(
                DailySummaryRecord(
                    date = "2026-12-22",
                    firstActiveTime = "07:15",
                    lastActiveTime = "21:10",
                    totalActiveMinutes = 120,
                    totalVisitorMinutes = 15,
                    nightActivityMinutes = 8,
                    pipelineHealthyRatio = 0.985,
                    screenedCandidates = 3,
                    aiFilteredFalsePositives = 2,
                ),
            ),
            events = listOf(
                JournalEventRecord(
                    eventId = "evt_1",
                    timestamp = "2026-12-22T20:15:00-04:00",
                    triggerSource = TriggerSource.VISION_DWELL,
                    room = "living_room",
                    verificationOrder = "AI_FIRST",
                    aiVerdict = AiVerdict.CONFIRMED_SUSPECTED_FALL,
                    aiConfidence = 0.88,
                    aiReason = "Wall-slump posture",
                    resolution = EventResolution.STAGE1_ACKNOWLEDGED,
                    acknowledgedLatencySeconds = 18,
                    isStarredForDoctor = false,
                ),
            ),
        )

        val requiredTokens = listOf(
            """"schema_version": "1.0.0"""",
            """"exported_at":""",
            """"disclaimer":""",
            """"device_profile":""",
            """"hub_platform": "ANDROID"""",
            """"hourly_activity":""",
            """"daily_summary":""",
            """"events":""",
            """"trigger_source": "VISION_DWELL"""",
            """"ai_verdict": "CONFIRMED_SUSPECTED_FALL"""",
            """"resolution": "STAGE1_ACKNOWLEDGED"""",
            """"is_starred_for_doctor": false""",
        )
        for (token in requiredTokens) {
            assertTrue("Missing required token: $token", json.contains(token))
        }
    }

    @Test
    fun digestScheduleGuardsDayHourAndDuplicatePeriod() {
        assertTrue(
            DigestScheduleEvaluator.shouldSendDigest(
                schedule = DigestSchedule.WEEKLY,
                digestHour = 10,
                dayOfWeekSunday1To7 = 1,
                hourOfDay = 10,
                periodKey = "2026-W52",
                lastSentPeriodKey = "2026-W51",
            ),
        )
        assertFalse(
            DigestScheduleEvaluator.shouldSendDigest(
                schedule = DigestSchedule.WEEKLY,
                digestHour = 10,
                dayOfWeekSunday1To7 = 2,
                hourOfDay = 12,
                periodKey = "2026-W52",
                lastSentPeriodKey = "",
            ),
        )
        assertFalse(
            DigestScheduleEvaluator.shouldSendDigest(
                schedule = DigestSchedule.DAILY,
                digestHour = 10,
                dayOfWeekSunday1To7 = 3,
                hourOfDay = 14,
                periodKey = "2026-12-22",
                lastSentPeriodKey = "2026-12-22",
            ),
        )
        assertFalse(
            DigestScheduleEvaluator.shouldSendDigest(
                schedule = DigestSchedule.OFF,
                digestHour = 10,
                dayOfWeekSunday1To7 = 1,
                hourOfDay = 12,
                periodKey = "2026-W52",
                lastSentPeriodKey = "",
            ),
        )

        val html = DigestHtmlFormatter.buildHtml(
            homeName = "Mom & Dad",
            periodLabel = "2026-W52",
            totalActiveMinutes = 420,
            healthyRatio = 0.99,
            screenedCandidates = 4,
            aiFilteredFalsePositives = 3,
            batteryPercent = 82,
            batteryTempC = 32.5f,
        )
        assertTrue(html.contains("Mom &amp; Dad"))
        assertTrue(html.contains("99%"))
        assertTrue(html.contains("not a medical device"))
    }
}
