package com.openmipo.hub

import com.openmipo.hub.core.AlertCopyTemplates
import com.openmipo.hub.core.AlertMessageFormatter
import com.openmipo.hub.core.DeclarativeRulesParser
import com.openmipo.hub.core.FallCueReason
import com.openmipo.hub.core.MipoRulesConfig
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.ProlongedDownTracker
import com.openmipo.hub.core.StandUpRecoveryTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProlongedDownAndAlertFormatTest {

    @Test
    fun prolongedDownTrackerSurvivesOcclusionAndTriggersAt150s() {
        val tracker = ProlongedDownTracker(
            overrideSeconds = 150.0,
            recoveryTracker = StandUpRecoveryTracker(
                confThreshold = 0.35f,
                minUprightRatio = 1.25f,
                requiredConsecutiveFrames = 3,
                minRecoverySpanSeconds = 1.5,
            ),
        )
        tracker.armAfterAiDismissal(
            downStartSeconds = 100.0,
            aiConfidence = 0.82,
            aiReason = "Resting on rug",
            cues = listOf("POSE_TORSO_HORIZONTAL"),
        )
        assertTrue(tracker.isArmed())

        // Still down at 180s (80s elapsed) -> not yet
        assertNull(tracker.observeFrame(emptyList(), 180.0))
        // Occluded at 240s (140s elapsed) -> timer MUST continue, never reset!
        assertNull(tracker.observeFrame(emptyList(), 240.0))
        assertTrue(tracker.isArmed())

        // At 250s (150s elapsed) -> fires override with original AI context!
        val trigger = tracker.observeFrame(emptyList(), 250.0)
        assertNotNull(trigger)
        assertEquals(150, trigger!!.downDurationSeconds)
        assertEquals(0.82, trigger.priorAiConfidence!!, 1e-4)
        assertEquals("Resting on rug", trigger.priorAiReason)
        assertEquals(listOf("POSE_TORSO_HORIZONTAL"), trigger.cues)
        assertFalse(tracker.isArmed())
    }

    @Test
    fun prolongedDownTrackerDisarmsOnConfirmedUprightRecovery() {
        val tracker = ProlongedDownTracker(
            overrideSeconds = 150.0,
            recoveryTracker = StandUpRecoveryTracker(
                confThreshold = 0.35f,
                minUprightRatio = 1.25f,
                requiredConsecutiveFrames = 3,
                minRecoverySpanSeconds = 2.0,
            ),
        )
        tracker.armAfterAiDismissal(
            downStartSeconds = 10.0,
            aiConfidence = 0.90,
            aiReason = "Stretching",
            cues = listOf("POSE_WALL_SLUMP"),
        )
        val upright = listOf(PersonDetection(100f, 50f, 180f, 250f, 0.92f)) // H/W = 2.5
        assertNull(tracker.observeFrame(upright, 30.0))
        assertNull(tracker.observeFrame(upright, 31.0))
        assertNull(tracker.observeFrame(upright, 32.5)) // 3 frames over 2.5s -> disarmed!
        assertFalse(tracker.isArmed())
        assertNull(tracker.observeFrame(emptyList(), 300.0))
    }

    @Test
    fun alertMessageFormatterRendersAllFourTemplatesTransparently() {
        val templates = AlertCopyTemplates()

        val confirmed = AlertMessageFormatter.formatAiConfirmed(
            templates = templates,
            home = "Mom's Home",
            room = "Living Room",
            cues = listOf("POSE_TORSO_HORIZONTAL"),
            aiConfidence = 0.91,
            aiReason = "Person lying on wood floor",
        )
        assertTrue(confirmed.title.contains("Living Room"))
        assertTrue(confirmed.body.contains("91%"))
        assertTrue(confirmed.body.contains("Person lying on wood floor"))
        assertTrue(confirmed.body.contains("POSE_TORSO_HORIZONTAL"))

        val override = AlertMessageFormatter.formatProlongedDownOverride(
            templates = templates,
            home = "Mom's Home",
            room = "Hallway",
            cues = listOf("POSE_WALL_SLUMP"),
            downDurationSeconds = 150,
            priorAiConfidence = 0.82,
            priorAiReason = "Seated near wall",
        )
        assertTrue(override.body.contains("82%"))
        assertTrue(override.body.contains("Seated near wall"))
        assertTrue(override.body.contains("2.5 min"))
        assertTrue(override.body.contains("Safety Override"))
        assertTrue(override.body.contains("Rest Exclusion Zone"))

        val failOpen = AlertMessageFormatter.formatAiFailOpen(
            templates = templates,
            home = "Mom's Home",
            room = "Kitchen",
            cues = listOf("HORIZONTAL_POSTURE"),
            aiReason = "timeout after 30s",
        )
        assertTrue(failOpen.body.contains("AI Unavailable"))
        assertTrue(failOpen.body.contains("timeout after 30s"))

        val direct = AlertMessageFormatter.formatDirectNoAi(
            templates = templates,
            home = "Mom's Home",
            room = "Bedroom",
            cues = listOf("POSE_AXIAL_FALL"),
        )
        assertTrue(direct.body.contains("Direct alert"))
        assertTrue(direct.body.contains("POSE_AXIAL_FALL"))
    }

    @Test
    fun prolongedDownOverrideGateSkipsOnlyHighConfidenceWeakBoxOnlyDismissals() {
        // Weak box-only HORIZONTAL_POSTURE dismissed with high confidence (>= 0.85) -> skip 150s override
        assertFalse(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.HORIZONTAL_POSTURE, 0.95))
        assertFalse(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.HORIZONTAL_POSTURE, 0.85))
        // Weak cue with uncertain/missing AI confidence -> keep safety override armed
        assertTrue(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.HORIZONTAL_POSTURE, 0.72))
        assertTrue(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.HORIZONTAL_POSTURE, null))
        // Pose-confirmed and height-drop cues -> ALWAYS keep 150s safety override armed
        assertTrue(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.POSE_TORSO_HORIZONTAL, 0.95))
        assertTrue(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.POSE_WALL_SLUMP, 0.95))
        assertTrue(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.POSE_AXIAL_FALL, 0.95))
        assertTrue(ProlongedDownTracker.shouldArmAfterAiDismissal(FallCueReason.HEIGHT_DROP_SLUMP, 0.95))

        // YAML round-trip preserves new pose & safety fields
        val yaml = DeclarativeRulesParser.toYaml(MipoRulesConfig())
        val parsed = DeclarativeRulesParser.parse(yaml).getOrThrow()
        assertTrue(parsed.pose.edgePartialBodySuppress)
        assertEquals(0.05f, parsed.pose.edgeMarginRatio, 1e-4f)
        assertEquals(5, parsed.pose.edgePartialMinKeypoints)
        assertEquals(0.22f, parsed.pose.bottomShallowMaxHeightRatio, 1e-4f)
        assertEquals(0.85, parsed.safety.overrideSkipWeakCueAiConf, 1e-4)
    }
}
