package com.openmipo.hub

import com.openmipo.hub.core.ExclusionZone
import com.openmipo.hub.core.ExclusionZoneFilter
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.PipelineHealthGate
import com.openmipo.hub.core.PipelineHealthStatus
import com.openmipo.hub.core.RtspCameraConfig
import com.openmipo.hub.core.StandUpRecoveryTracker
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.core.ZonePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGuardsAndZonesTest {

    @Test
    fun perspectiveQuadExclusionZoneMatchesAngledSofaAndScopesPerCamera() {
        // Angled trapezoid sofa in living room camera (top narrower than bottom)
        val livingSofa = ExclusionZone(
            id = "sofa-quad",
            label = "客厅沙发",
            x1 = 0f,
            y1 = 0f,
            x2 = 0f,
            y2 = 0f,
            sourceId = "rtsp_living",
            points = listOf(
                ZonePoint(0.55f, 0.30f),
                ZonePoint(0.85f, 0.35f),
                ZonePoint(0.95f, 0.80f),
                ZonePoint(0.40f, 0.75f),
            ),
        ).normalized()

        // Center of trapezoid is inside
        assertTrue(livingSofa.containsNormalized(0.70f, 0.55f))
        // Upper-left corner of its AABB (0.42, 0.32) is OUTSIDE the angled trapezoid!
        assertFalse(livingSofa.containsNormalized(0.42f, 0.32f))

        val personInSofa = PersonDetection(x1 = 600f, y1 = 480f, x2 = 800f, y2 = 620f, confidence = 0.88f)
        val personInWalkwayCorner = PersonDetection(x1 = 400f, y1 = 300f, x2 = 440f, y2 = 340f, confidence = 0.88f)

        // Living room camera: sofa suppressed, walkway corner active
        val livingRes = ExclusionZoneFilter.partition(
            detections = listOf(personInSofa, personInWalkwayCorner),
            frameWidth = 1000,
            frameHeight = 1000,
            zones = listOf(livingSofa),
            sourceId = "rtsp_living",
        )
        assertEquals(1, livingRes.excludedRestDetections.size)
        assertEquals(personInSofa, livingRes.excludedRestDetections[0])
        assertEquals(1, livingRes.activeCandidates.size)
        assertEquals(personInWalkwayCorner, livingRes.activeCandidates[0])

        // Bedroom camera: living room zone must NOT suppress bedroom detections
        val bedroomRes = ExclusionZoneFilter.partition(
            detections = listOf(personInSofa),
            frameWidth = 1000,
            frameHeight = 1000,
            zones = listOf(livingSofa),
            sourceId = "rtsp_bedroom",
        )
        assertEquals(0, bedroomRes.excludedRestDetections.size)
        assertEquals(1, bedroomRes.activeCandidates.size)
    }

    @Test
    fun exclusionZoneSuppressesSofaNapWhileKeepingFloorFallActive() {
        val sofaZone = ExclusionZone(
            id = "sofa-1",
            label = "Living Room Sofa",
            x1 = 0.50f,
            y1 = 0.40f,
            x2 = 0.95f,
            y2 = 0.80f,
        )
        // Person lying on sofa (centroid x=700/1000=0.70, y=600/1000=0.60)
        val sofaNap = PersonDetection(x1 = 550f, y1 = 520f, x2 = 850f, y2 = 680f, confidence = 0.85f)
        // Person fallen on floor outside sofa (centroid x=0.25, y=0.85)
        val floorFall = PersonDetection(x1 = 100f, y1 = 780f, x2 = 400f, y2 = 920f, confidence = 0.88f)

        val partitioned = ExclusionZoneFilter.partition(
            detections = listOf(sofaNap, floorFall),
            frameWidth = 1000,
            frameHeight = 1000,
            zones = listOf(sofaZone),
        )

        assertEquals(1, partitioned.excludedRestDetections.size)
        assertEquals(sofaNap, partitioned.excludedRestDetections[0])
        assertEquals(1, partitioned.activeCandidates.size)
        assertEquals(floorFall, partitioned.activeCandidates[0])
    }

    @Test
    fun standUpRecoveryNeverAutoCancelsOnOccludedEmptyFrames() {
        val tracker = StandUpRecoveryTracker(
            confThreshold = 0.30f,
            minUprightRatio = 1.25f,
            requiredConsecutiveFrames = 3,
            minRecoverySpanSeconds = 1.5,
        )
        val uprightPerson = listOf(PersonDetection(100f, 100f, 200f, 300f, confidence = 0.80f)) // h/w = 2.0

        // Empty detections (e.g. rolled behind coffee table) must NEVER auto-cancel
        assertFalse(tracker.observeFrame(emptyList(), nowSeconds = 10.0))
        assertFalse(tracker.observeFrame(emptyList(), nowSeconds = 11.0))
        assertFalse(tracker.observeFrame(emptyList(), nowSeconds = 12.5))

        // Partial upright streak interrupted by occlusion resets streak
        assertFalse(tracker.observeFrame(uprightPerson, nowSeconds = 13.0))
        assertFalse(tracker.observeFrame(uprightPerson, nowSeconds = 13.8))
        assertFalse(tracker.observeFrame(emptyList(), nowSeconds = 14.6))

        // 3 consecutive confident upright frames spanning >= 1.5s confirms safe recovery
        assertFalse(tracker.observeFrame(uprightPerson, nowSeconds = 15.0))
        assertFalse(tracker.observeFrame(uprightPerson, nowSeconds = 15.8))
        assertTrue(tracker.observeFrame(uprightPerson, nowSeconds = 16.6))
    }

    @Test
    fun pipelineHealthGateCatchesStalledCameraAndProlongedThermalPause() {
        val gate = PipelineHealthGate(
            maxFrameStaleSeconds = 180.0,
            maxThermalPauseSeconds = 300.0,
        )

        // Fresh frame, normal thermal -> OK
        val ok = gate.evaluate(
            isRunning = true,
            lastEvaluatedFrameAtSec = 100.0,
            thermalPausedSinceSec = null,
            nowSeconds = 120.0,
        )
        assertTrue(ok.isHealthy)
        assertEquals(PipelineHealthStatus.OK, ok.status)

        // No frame for > 180s -> CAMERA_STALLED
        val stalled = gate.evaluate(
            isRunning = true,
            lastEvaluatedFrameAtSec = 100.0,
            thermalPausedSinceSec = null,
            nowSeconds = 300.0,
        )
        assertFalse(stalled.isHealthy)
        assertEquals(PipelineHealthStatus.CAMERA_STALLED, stalled.status)

        // Thermal pause > 300s -> THERMAL_PAUSED
        val overheated = gate.evaluate(
            isRunning = true,
            lastEvaluatedFrameAtSec = 100.0,
            thermalPausedSinceSec = 100.0,
            nowSeconds = 405.0,
        )
        assertFalse(overheated.isHealthy)
        assertEquals(PipelineHealthStatus.THERMAL_PAUSED, overheated.status)
    }

    @Test
    fun enabledRtspCamerasDisableBuiltInAndStillRunTogether() {
        val cam1 = RtspCameraConfig("c1", "Living Room", "rtsp://user:pw@192.168.1.10/stream2", enabled = true)
        val cam2 = RtspCameraConfig("c2", "Kitchen", "rtsp://user:pw@192.168.1.11/stream2", enabled = true)
        val camDisabled = RtspCameraConfig("c3", "Garage", "rtsp://user:pw@192.168.1.12/stream2", enabled = false)

        val configuredBoth = WatcherConfig(
            useBuiltInCamera = true,
            rtspCameras = listOf(cam1, cam2, camDisabled),
        )
        val rtspOwned = configuredBoth.enforceCameraSourcePolicy()
        assertTrue(rtspOwned.isReadyToMonitor())
        assertFalse(rtspOwned.useBuiltInCamera)
        assertFalse(rtspOwned.requiresCameraFgs())
        assertEquals(2, rtspOwned.activeRtspCameras().size)
        assertEquals("2 RTSP Cameras", rtspOwned.activeSourceSummary())
        assertEquals("My Home", rtspOwned.deviceId)

        val rtspOnly = WatcherConfig(useBuiltInCamera = false, rtspCameras = listOf(cam1))
        assertTrue(rtspOnly.isReadyToMonitor())
        assertFalse(rtspOnly.requiresCameraFgs())
        assertEquals("1 RTSP Camera", rtspOnly.activeSourceSummary())

        val noneSelected = WatcherConfig(useBuiltInCamera = false, rtspCameras = listOf(camDisabled))
        assertFalse(noneSelected.isReadyToMonitor())
        assertTrue(noneSelected.missingRequiredFields().contains("VIDEO_SOURCE"))
    }
}
