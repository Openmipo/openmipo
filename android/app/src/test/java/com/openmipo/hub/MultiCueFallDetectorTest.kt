package com.openmipo.hub

import com.openmipo.hub.core.CocoPose
import com.openmipo.hub.core.DwellTracker
import com.openmipo.hub.core.FallCueReason
import com.openmipo.hub.core.MultiCueFallDetector
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.PoseFallRules
import com.openmipo.hub.core.PoseKeypoint
import com.openmipo.hub.core.StandUpRecoveryTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiCueFallDetectorTest {

    @Test
    fun catchesWallSlumpWithSquareAspectRatioAfterStandingBaseline() {
        val detector = MultiCueFallDetector(poseRules = PoseFallRules(enabled = false))
        // Standing upright: h = 200 (y: 80..280), w = 80 (h/w = 2.5, cy = 180)
        val standing = listOf(PersonDetection(200f, 80f, 280f, 280f, confidence = 0.90f))
        val uprightOut = detector.evaluate(standing, frameWidth = 640, frameHeight = 368)
        assertFalse(uprightOut.isFallCandidate)
        assertEquals(FallCueReason.NONE, uprightOut.reason)
        assertEquals(200f, uprightOut.baselineStandingHeightPx, 1e-2f)

        // Wall-slump: half-sitting against wall, nearly square (w=105, h=110, AR=0.95 <= 1.10!)
        // Height dropped 45% (110 <= 200*0.62=124), center dropped from 180 -> 255 (+75 >= 24)
        val wallSlump = listOf(PersonDetection(120f, 200f, 225f, 310f, confidence = 0.85f))
        val slumpOut = detector.evaluate(wallSlump, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 368)
        assertTrue(slumpOut.isFallCandidate)
        assertEquals(FallCueReason.HEIGHT_DROP_SLUMP, slumpOut.reason)
        assertEquals(1, slumpOut.candidateDetections.size)
    }

    @Test
    fun ignoresNormalUprightAndHighChairSitting() {
        val detector = MultiCueFallDetector(poseRules = PoseFallRules(enabled = false))
        val standing = listOf(PersonDetection(200f, 80f, 280f, 280f, confidence = 0.90f))
        detector.evaluate(standing, frameWidth = 640, frameHeight = 368)

        // Normal sitting: height still 145 (> 124), center barely shifted (192.5 vs 180)
        val normalSit = listOf(PersonDetection(200f, 120f, 290f, 265f, confidence = 0.88f))
        val sitOut = detector.evaluate(normalSit, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 368)
        assertFalse(sitOut.isFallCandidate)
        assertEquals(FallCueReason.NONE, sitOut.reason)
    }

    @Test
    fun detectsClassicHorizontalFallWithoutBaseline() {
        val detector = MultiCueFallDetector(poseRules = PoseFallRules(enabled = false))
        val flatFall = listOf(PersonDetection(140f, 200f, 440f, 310f, confidence = 0.88f)) // W/H = 2.73
        val out = detector.evaluate(flatFall, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 368)
        assertTrue(out.isFallCandidate)
        assertEquals(FallCueReason.HORIZONTAL_POSTURE, out.reason)
    }

    @Test
    fun suppressesBottomEdgeCloseUpHeadAndShoulders() {
        val detector = MultiCueFallDetector(poseRules = PoseFallRules(enabled = false))
        val standing = listOf(PersonDetection(200f, 80f, 280f, 280f, confidence = 0.90f))
        detector.evaluate(standing, frameWidth = 640, frameHeight = 368)

        // Realistic close-up wide bust touching bottom edge of frame (W=340/640=0.53, H=220, AR=1.55)
        val closeUp = listOf(PersonDetection(150f, 146f, 490f, 366f, confidence = 0.95f))
        val out = detector.evaluate(closeUp, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 368)
        assertFalse(out.isFallCandidate)
    }

    @Test
    fun resetClearsLearnedBaseline() {
        val detector = MultiCueFallDetector(poseRules = PoseFallRules(enabled = false))
        val standing = listOf(PersonDetection(200f, 80f, 280f, 280f, confidence = 0.90f))
        detector.evaluate(standing, frameWidth = 640, frameHeight = 368)
        detector.reset()

        val wallSlump = listOf(PersonDetection(120f, 200f, 225f, 310f, confidence = 0.85f))
        val out = detector.evaluate(wallSlump, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 368)
        assertFalse(out.isFallCandidate)
        assertEquals(0f, out.baselineStandingHeightPx, 1e-4f)
    }

    private fun poseList(overrides: Map<Int, PoseKeypoint>): List<PoseKeypoint> =
        List(CocoPose.KEYPOINT_COUNT) { idx -> overrides[idx] ?: PoseKeypoint(0f, 0f, 0f) }

    @Test
    fun poseSuppressesCloseUpDeskBustAndUprightSeatedInChair() {
        val detector = MultiCueFallDetector()

        // Close-up desk bust: wide box (AR=1.45), upright head & shoulders, NO legs visible
        val deskBust = listOf(
            PersonDetection(
                x1 = 100f, y1 = 120f, x2 = 420f, y2 = 340f, confidence = 0.90f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(260f, 160f, 0.95f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(200f, 230f, 0.95f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(320f, 230f, 0.95f),
                    ),
                ),
            ),
        )
        val bustOut = detector.evaluate(deskBust, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 480)
        assertFalse(bustOut.isFallCandidate)

        // Upright seated in wide chair: box AR=1.20 (>1.10!), but torso vertical & head above shoulders
        val seatedChair = listOf(
            PersonDetection(
                x1 = 160f, y1 = 80f, x2 = 400f, y2 = 280f, confidence = 0.92f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(280f, 100f, 0.95f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(240f, 145f, 0.95f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(320f, 145f, 0.95f),
                        CocoPose.LEFT_HIP to PoseKeypoint(245f, 235f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(315f, 235f, 0.90f),
                        CocoPose.LEFT_KNEE to PoseKeypoint(240f, 300f, 0.85f),
                        CocoPose.RIGHT_KNEE to PoseKeypoint(320f, 300f, 0.85f),
                    ),
                ),
            ),
        )
        val chairOut = detector.evaluate(seatedChair, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 480)
        assertFalse(chairOut.isFallCandidate)

        // Reclined office-chair sitter (~25 deg lean back) with knees at hip height and ankles under desk -> MUST NOT trigger wall-slump!
        val officeChairReclined = listOf(
            PersonDetection(
                x1 = 150f, y1 = 100f, x2 = 390f, y2 = 310f, confidence = 0.91f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(240f, 120f, 0.92f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(210f, 160f, 0.94f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(270f, 160f, 0.94f), // mid=(240,160)
                        CocoPose.LEFT_HIP to PoseKeypoint(255f, 240f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(305f, 240f, 0.90f), // mid=(280,240), tilt=atan2(40,80)=26.6 deg
                        CocoPose.LEFT_KNEE to PoseKeypoint(330f, 245f, 0.85f), // thighs horizontal, ankles hidden under desk!
                        CocoPose.RIGHT_KNEE to PoseKeypoint(355f, 248f, 0.85f),
                    ),
                ),
            ),
        )
        assertFalse(
            "Reclined chair sitter with knees at hip height must not trigger POSE_WALL_SLUMP",
            detector.evaluate(officeChairReclined, aspectRatioThreshold = 1.10f, frameWidth = 640, frameHeight = 480).isFallCandidate,
        )

        // Stand -> sit down in chair (32% height drop, 26 deg lean, ankles hanging below hips) -> MUST NOT trigger!
        val standing = listOf(
            PersonDetection(
                x1 = 200f, y1 = 60f, x2 = 300f, y2 = 360f, confidence = 0.93f, // height = 300
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(250f, 80f, 0.95f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(225f, 120f, 0.95f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(275f, 120f, 0.95f),
                        CocoPose.LEFT_HIP to PoseKeypoint(230f, 210f, 0.92f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(270f, 210f, 0.92f),
                        CocoPose.LEFT_ANKLE to PoseKeypoint(235f, 345f, 0.90f),
                    ),
                ),
            ),
        )
        assertFalse(detector.evaluate(standing, frameWidth = 640, frameHeight = 480).isFallCandidate)
        val seatedAfterStand = listOf(
            PersonDetection(
                x1 = 180f, y1 = 150f, x2 = 340f, y2 = 354f, confidence = 0.90f, // height = 204 (68% of 300 -> 32% drop)
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(235f, 168f, 0.92f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(215f, 195f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(265f, 195f, 0.92f), // mid=(240,195)
                        CocoPose.LEFT_HIP to PoseKeypoint(255f, 265f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(295f, 265f, 0.90f), // mid=(275,265), tilt=atan2(35,70)=26.6 deg
                        CocoPose.LEFT_KNEE to PoseKeypoint(320f, 270f, 0.88f),
                        CocoPose.LEFT_ANKLE to PoseKeypoint(318f, 348f, 0.88f), // ankles clearly below hips (diff=83 > 204*0.25=51)
                    ),
                ),
            ),
        )
        assertFalse(
            "Normal stand-to-sit transition in a chair must not trigger POSE_WALL_SLUMP",
            detector.evaluate(seatedAfterStand, frameWidth = 640, frameHeight = 480).isFallCandidate,
        )
    }

    @Test
    fun poseDetectsTorsoHorizontalWallSlumpAndAxialFall() {
        val detector = MultiCueFallDetector()

        // 1. Torso horizontal (tilt ~85 deg)
        val horizFall = listOf(
            PersonDetection(
                x1 = 120f, y1 = 260f, x2 = 420f, y2 = 380f, confidence = 0.90f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(150f, 310f, 0.90f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(190f, 300f, 0.90f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(190f, 330f, 0.90f),
                        CocoPose.LEFT_HIP to PoseKeypoint(310f, 310f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(310f, 340f, 0.90f),
                    ),
                ),
            ),
        )
        assertEquals(
            FallCueReason.POSE_TORSO_HORIZONTAL,
            detector.evaluate(horizFall, frameWidth = 640, frameHeight = 480).reason,
        )

        // 2. Wall-slump seated on floor with legs stretched out (torso tilt ~28 deg, hips & ankles nearly same Y)
        val wallSlump = listOf(
            PersonDetection(
                x1 = 150f, y1 = 200f, x2 = 390f, y2 = 390f, confidence = 0.91f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(195f, 220f, 0.90f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(190f, 250f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(220f, 250f, 0.92f),
                        CocoPose.LEFT_HIP to PoseKeypoint(235f, 330f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(265f, 330f, 0.90f),
                        CocoPose.LEFT_KNEE to PoseKeypoint(310f, 340f, 0.85f),
                        CocoPose.RIGHT_ANKLE to PoseKeypoint(375f, 355f, 0.85f),
                    ),
                ),
            ),
        )
        assertEquals(
            FallCueReason.POSE_WALL_SLUMP,
            detector.evaluate(wallSlump, frameWidth = 640, frameHeight = 480).reason,
        )

        // 3. Axial fall toward camera (collapsed shoulder-to-hip vertical span)
        val axialFall = listOf(
            PersonDetection(
                x1 = 200f, y1 = 220f, x2 = 360f, y2 = 360f, confidence = 0.88f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(280f, 240f, 0.90f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(240f, 280f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(320f, 280f, 0.92f), // width = 80
                        CocoPose.LEFT_HIP to PoseKeypoint(245f, 290f, 0.88f), // vertical span = 10 <= 80*0.28=22.4
                        CocoPose.RIGHT_HIP to PoseKeypoint(315f, 290f, 0.88f),
                    ),
                ),
            ),
        )
        assertEquals(
            FallCueReason.POSE_AXIAL_FALL,
            detector.evaluate(axialFall, frameWidth = 640, frameHeight = 480).reason,
        )
    }

    @Test
    fun poseAwareRecoveryRejectsWallSlumpAndOcclusionButAcceptsUpright() {
        val tracker = StandUpRecoveryTracker(
            confThreshold = 0.35f,
            requiredConsecutiveFrames = 3,
            minRecoverySpanSeconds = 1.5,
        )
        val wallSlump = listOf(
            PersonDetection(
                x1 = 150f, y1 = 200f, x2 = 300f, y2 = 420f, confidence = 0.91f, // H/W=1.47 would fool bbox-only!
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(200f, 220f, 0.9f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(190f, 250f, 0.9f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(220f, 250f, 0.9f),
                        CocoPose.LEFT_HIP to PoseKeypoint(210f, 330f, 0.9f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(240f, 330f, 0.9f),
                        CocoPose.LEFT_ANKLE to PoseKeypoint(280f, 345f, 0.9f), // flat legs on floor
                    ),
                ),
            ),
        )
        assertFalse(tracker.observeFrame(wallSlump, 1.0))
        assertFalse(tracker.observeFrame(wallSlump, 2.0))
        assertFalse(tracker.observeFrame(wallSlump, 3.0))
        assertFalse(tracker.observeFrame(emptyList(), 4.0))

        val standing = listOf(
            PersonDetection(
                x1 = 200f, y1 = 80f, x2 = 320f, y2 = 400f, confidence = 0.92f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(260f, 100f, 0.9f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(230f, 145f, 0.9f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(290f, 145f, 0.9f),
                        CocoPose.LEFT_HIP to PoseKeypoint(235f, 235f, 0.9f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(285f, 235f, 0.9f),
                        CocoPose.LEFT_ANKLE to PoseKeypoint(240f, 385f, 0.9f),
                    ),
                ),
            ),
        )
        assertFalse(tracker.observeFrame(standing, 5.0))
        assertFalse(tracker.observeFrame(standing, 6.0))
        assertTrue(tracker.observeFrame(standing, 7.0))
    }

    @Test
    fun suppressesBottomEdgeCroppedHeadAndCornerFootFragmentsWithoutHurtingRealFalls() {
        val detector = MultiCueFallDetector()

        // 1. Real C100 false positive: bottom-left cropped half-head only (4/17 face keypoints, 0 torso, AR=1.50)
        val c100HeadOnly = listOf(
            PersonDetection(
                x1 = 10f, y1 = 600f, x2 = 190f, y2 = 720f, confidence = 0.63f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(92f, 717f, 0.90f),
                        CocoPose.LEFT_EYE to PoseKeypoint(115f, 688f, 0.96f),
                        CocoPose.RIGHT_EYE to PoseKeypoint(72f, 690f, 0.95f),
                        CocoPose.LEFT_EAR to PoseKeypoint(148f, 692f, 0.88f),
                    ),
                ),
            ),
        )
        val headOut = detector.evaluate(c100HeadOnly, aspectRatioThreshold = 1.10f, frameWidth = 1280, frameHeight = 720)
        assertFalse("Cropped half-head at bottom edge must NOT trigger fall", headOut.isFallCandidate)

        // 2. Real C100 false positive: bottom-right propped foot/leg peeking into corner (0 torso, 2 limb kps, AR=1.6)
        val c100CornerFoot = listOf(
            PersonDetection(
                x1 = 1100f, y1 = 610f, x2 = 1278f, y2 = 720f, confidence = 0.55f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.LEFT_KNEE to PoseKeypoint(1230f, 650f, 0.72f),
                        CocoPose.LEFT_ANKLE to PoseKeypoint(1140f, 665f, 0.78f),
                    ),
                ),
            ),
        )
        val footOut = detector.evaluate(c100CornerFoot, aspectRatioThreshold = 1.10f, frameWidth = 1280, frameHeight = 720)
        assertFalse("Corner foot/leg fragment must NOT trigger fall", footOut.isFallCandidate)

        // 3. Shallow bottom-edge strip with 0 keypoints (height 110 < 0.22 * 720 = 158.4)
        val shallowBottomStrip = listOf(
            PersonDetection(
                x1 = 300f, y1 = 608f, x2 = 520f, y2 = 718f, confidence = 0.52f,
                keypoints = poseList(emptyMap()),
            ),
        )
        val shallowOut = detector.evaluate(shallowBottomStrip, aspectRatioThreshold = 1.10f, frameWidth = 1280, frameHeight = 720)
        assertFalse("Shallow bottom-edge zero-torso strip must NOT trigger fall", shallowOut.isFallCandidate)

        // 4. High-recall safety check A: Real fall NEAR bottom edge with horizontal torso MUST still trigger!
        val edgeRealFall = listOf(
            PersonDetection(
                x1 = 220f, y1 = 560f, x2 = 680f, y2 = 715f, confidence = 0.88f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(260f, 640f, 0.90f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(330f, 625f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(335f, 655f, 0.91f),
                        CocoPose.LEFT_HIP to PoseKeypoint(500f, 645f, 0.89f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(505f, 665f, 0.88f),
                    ),
                ),
            ),
        )
        val edgeFallOut = detector.evaluate(edgeRealFall, aspectRatioThreshold = 1.10f, frameWidth = 1280, frameHeight = 720)
        assertTrue("Real horizontal fall near bottom edge MUST still trigger", edgeFallOut.isFallCandidate)
        assertEquals(FallCueReason.POSE_TORSO_HORIZONTAL, edgeFallOut.reason)

        // 5. Pose mode strictly rejects box-only interior detections without pose evidence
        val farInteriorNoPose = listOf(
            PersonDetection(
                x1 = 480f, y1 = 340f, x2 = 680f, y2 = 430f, confidence = 0.75f,
                keypoints = poseList(emptyMap()),
            ),
        )
        val poseModeOut = detector.evaluate(farInteriorNoPose, aspectRatioThreshold = 1.10f, frameWidth = 1280, frameHeight = 720)
        assertFalse("Pose mode must NOT fall back to box-only HORIZONTAL_POSTURE", poseModeOut.isFallCandidate)

        // 6. Legacy bbox-only mode (pose disabled) still catches far-field horizontal boxes
        val legacyDetector = MultiCueFallDetector(poseRules = PoseFallRules(enabled = false))
        val farOut = legacyDetector.evaluate(farInteriorNoPose, aspectRatioThreshold = 1.10f, frameWidth = 1280, frameHeight = 720)
        assertTrue("Legacy bbox-only mode MUST still catch horizontal fall", farOut.isFallCandidate)
        assertEquals(FallCueReason.HORIZONTAL_POSTURE, farOut.reason)
    }

    @Test
    fun poseModeRejectsElevatedDeskEdgeSitterWithMissingHips() {
        val detector = MultiCueFallDetector()

        // Mirrors elevated C100 false positives (21:46 / 21:53 / 21:58):
        // Person seated at bottom-left desk, width > height (AR=1.18), shoulders visible, hips cropped off bottom edge.
        val deskSitter = listOf(
            PersonDetection(
                x1 = 140f, y1 = 490f, x2 = 380f, y2 = 716f, confidence = 0.87f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(255f, 540f, 0.90f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(215f, 610f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(305f, 610f, 0.91f),
                    ),
                ),
            ),
        )
        val out = detector.evaluate(deskSitter, aspectRatioThreshold = 1.10f, frameWidth = 1280, frameHeight = 720, nowSeconds = 10.0)
        assertFalse("Bottom-edge seated person missing hips must NOT trigger fall", out.isFallCandidate)
        assertEquals(FallCueReason.NONE, out.reason)
    }

    @Test
    fun perPersonTrackerGatesStaticSeatedSlumpAndAllowsTransitionFallAndHorizontalFall() {
        val detector = MultiCueFallDetector()

        // 1. Person A sits in a low wall-slump posture WITHOUT ever being seen upright -> suppressed
        val wallSlumpAtDesk = PersonDetection(
            x1 = 150f, y1 = 200f, x2 = 390f, y2 = 390f, confidence = 0.91f,
            keypoints = poseList(
                mapOf(
                    CocoPose.NOSE to PoseKeypoint(195f, 220f, 0.90f),
                    CocoPose.LEFT_SHOULDER to PoseKeypoint(190f, 250f, 0.92f),
                    CocoPose.RIGHT_SHOULDER to PoseKeypoint(220f, 250f, 0.92f),
                    CocoPose.LEFT_HIP to PoseKeypoint(235f, 330f, 0.90f),
                    CocoPose.RIGHT_HIP to PoseKeypoint(265f, 330f, 0.90f),
                    CocoPose.LEFT_KNEE to PoseKeypoint(310f, 340f, 0.85f),
                    CocoPose.RIGHT_ANKLE to PoseKeypoint(375f, 355f, 0.85f),
                ),
            ),
        )
        // Meanwhile, Person B walks upright across the RIGHT side of the room (far from Person A)
        val passerbyStanding = PersonDetection(
            x1 = 800f, y1 = 60f, x2 = 910f, y2 = 420f, confidence = 0.94f,
            keypoints = poseList(
                mapOf(
                    CocoPose.NOSE to PoseKeypoint(855f, 80f, 0.95f),
                    CocoPose.LEFT_SHOULDER to PoseKeypoint(830f, 130f, 0.95f),
                    CocoPose.RIGHT_SHOULDER to PoseKeypoint(880f, 130f, 0.95f),
                    CocoPose.LEFT_HIP to PoseKeypoint(835f, 235f, 0.93f),
                    CocoPose.RIGHT_HIP to PoseKeypoint(875f, 235f, 0.93f),
                    CocoPose.LEFT_ANKLE to PoseKeypoint(840f, 405f, 0.92f),
                ),
            ),
        )
        val frame1 = detector.evaluate(listOf(wallSlumpAtDesk, passerbyStanding), frameWidth = 1280, frameHeight = 720, nowSeconds = 100.0)
        assertFalse("Static slump without prior upright sighting on THIS track must NOT trigger, even with passerby", frame1.isFallCandidate)

        // 2. Person C stands upright at t=101s, then collapses to wall-slump at t=104s (within 10s window) -> MUST trigger!
        val personCStanding = PersonDetection(
            x1 = 500f, y1 = 80f, x2 = 600f, y2 = 420f, confidence = 0.94f,
            keypoints = poseList(
                mapOf(
                    CocoPose.NOSE to PoseKeypoint(550f, 100f, 0.95f),
                    CocoPose.LEFT_SHOULDER to PoseKeypoint(525f, 150f, 0.95f),
                    CocoPose.RIGHT_SHOULDER to PoseKeypoint(575f, 150f, 0.95f),
                    CocoPose.LEFT_HIP to PoseKeypoint(530f, 250f, 0.93f),
                    CocoPose.RIGHT_HIP to PoseKeypoint(570f, 250f, 0.93f),
                    CocoPose.LEFT_ANKLE to PoseKeypoint(535f, 405f, 0.91f),
                ),
            ),
        )
        assertFalse(detector.evaluate(listOf(personCStanding), frameWidth = 1280, frameHeight = 720, nowSeconds = 101.0).isFallCandidate)

        val personCCollapsed = PersonDetection(
            x1 = 480f, y1 = 220f, x2 = 680f, y2 = 410f, confidence = 0.92f,
            keypoints = poseList(
                mapOf(
                    CocoPose.NOSE to PoseKeypoint(520f, 240f, 0.92f),
                    CocoPose.LEFT_SHOULDER to PoseKeypoint(515f, 270f, 0.92f),
                    CocoPose.RIGHT_SHOULDER to PoseKeypoint(545f, 270f, 0.92f),
                    CocoPose.LEFT_HIP to PoseKeypoint(555f, 355f, 0.90f),
                    CocoPose.RIGHT_HIP to PoseKeypoint(585f, 355f, 0.90f),
                    CocoPose.RIGHT_ANKLE to PoseKeypoint(665f, 370f, 0.88f),
                ),
            ),
        )
        val collapseOut = detector.evaluate(listOf(personCCollapsed), frameWidth = 1280, frameHeight = 720, nowSeconds = 104.0)
        assertTrue("Upright->wall-slump transition within 10s MUST trigger", collapseOut.isFallCandidate)
        assertEquals(FallCueReason.POSE_WALL_SLUMP, collapseOut.reason)

        // 3. Safety-first: Person D entering already lying flat (POSE_TORSO_HORIZONTAL) MUST still trigger without prior upright!
        val flatFallNoPrior = PersonDetection(
            x1 = 920f, y1 = 480f, x2 = 1200f, y2 = 590f, confidence = 0.90f,
            keypoints = poseList(
                mapOf(
                    CocoPose.NOSE to PoseKeypoint(945f, 525f, 0.90f),
                    CocoPose.LEFT_SHOULDER to PoseKeypoint(985f, 520f, 0.90f),
                    CocoPose.RIGHT_SHOULDER to PoseKeypoint(985f, 550f, 0.90f),
                    CocoPose.LEFT_HIP to PoseKeypoint(1110f, 530f, 0.90f),
                    CocoPose.RIGHT_HIP to PoseKeypoint(1110f, 560f, 0.90f),
                ),
            ),
        )
        val flatOut = detector.evaluate(listOf(flatFallNoPrior), frameWidth = 1280, frameHeight = 720, nowSeconds = 120.0)
        assertTrue("Horizontal torso MUST still trigger even with no prior upright sighting", flatOut.isFallCandidate)
        assertEquals(FallCueReason.POSE_TORSO_HORIZONTAL, flatOut.reason)
    }

    @Test
    fun transitionFallLatchesThroughFull10sDwellAndClearsOnRecovery() {
        val detector = MultiCueFallDetector()
        val dwell = DwellTracker(graceSeconds = 1.0)

        val standing = listOf(
            PersonDetection(
                x1 = 500f, y1 = 80f, x2 = 600f, y2 = 420f, confidence = 0.94f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(550f, 100f, 0.95f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(525f, 150f, 0.95f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(575f, 150f, 0.95f),
                        CocoPose.LEFT_HIP to PoseKeypoint(530f, 250f, 0.93f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(570f, 250f, 0.93f),
                        CocoPose.LEFT_ANKLE to PoseKeypoint(535f, 405f, 0.91f),
                    ),
                ),
            ),
        )
        val wallSlump = listOf(
            PersonDetection(
                x1 = 480f, y1 = 220f, x2 = 680f, y2 = 410f, confidence = 0.92f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(520f, 240f, 0.92f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(515f, 270f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(545f, 270f, 0.92f),
                        CocoPose.LEFT_HIP to PoseKeypoint(555f, 355f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(585f, 355f, 0.90f),
                        CocoPose.RIGHT_ANKLE to PoseKeypoint(665f, 370f, 0.88f),
                    ),
                ),
            ),
        )

        // t=0s: standing upright
        assertEquals(0.0, dwell.update(detector.evaluate(standing, frameWidth = 1280, frameHeight = 720, nowSeconds = 0.0).isFallCandidate, 0.0), 1e-4)

        // t=1s..12s (past 10s TRANSITION_WINDOW_SECONDS): must stay latched so dwell cleanly exceeds 10.0s!
        var maxDwell = 0.0
        for (sec in 1..12) {
            val out = detector.evaluate(wallSlump, frameWidth = 1280, frameHeight = 720, nowSeconds = sec.toDouble())
            assertTrue("Wall-slump must stay latched at t=${sec}s", out.isFallCandidate)
            assertEquals(FallCueReason.POSE_WALL_SLUMP, out.reason)
            maxDwell = maxOf(maxDwell, dwell.update(out.isFallCandidate, sec.toDouble()))
        }
        assertTrue("Latched wall-slump MUST reach >= 10.0s dwell (got $maxDwell)", maxDwell >= 10.0)

        // t=13s: person stands back up -> clears latch cleanly
        val standOut = detector.evaluate(standing, frameWidth = 1280, frameHeight = 720, nowSeconds = 13.0)
        assertFalse(standOut.isFallCandidate)
    }

    @Test
    fun staticBorderlineSlumpCannotSelfSatisfyUprightTransitionOnSameFrame() {
        val detector = MultiCueFallDetector()

        // Borderline ankles at 0.23*height below hips (between 0.22 upright check and 0.25 floor-slump check)
        // with 20 deg torso tilt and NO prior upright sighting -> MUST NOT self-trigger on frame 1!
        val borderlineStatic = listOf(
            PersonDetection(
                x1 = 300f, y1 = 200f, x2 = 460f, y2 = 400f, confidence = 0.90f, // h = 200
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(365f, 220f, 0.90f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(345f, 250f, 0.90f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(385f, 250f, 0.90f), // mid=(365,250)
                        CocoPose.LEFT_HIP to PoseKeypoint(375f, 330f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(415f, 330f, 0.90f), // mid=(395,330), tilt=atan2(30,80)=20.6 deg
                        CocoPose.LEFT_ANKLE to PoseKeypoint(410f, 376f, 0.88f), // diff=46 = 0.23*200
                    ),
                ),
            ),
        )
        val out = detector.evaluate(borderlineStatic, frameWidth = 1280, frameHeight = 720, nowSeconds = 50.0)
        assertFalse("First-frame borderline static slump must NOT self-satisfy upright transition", out.isFallCandidate)
    }

    @Test
    fun edgeSeatedSitterWithHallucinatedKneeAboveHipIsSuppressed() {
        val detector = MultiCueFallDetector()

        // Mirrors real C100 bottom-right desk-sitter false positive (20:20 / 20:28):
        // Box touches bottom & right edge, torso tilt ~85 deg, knee hallucinated ABOVE hip (legRatio < 0).
        val deskSitter = listOf(
            PersonDetection(
                x1 = 960f, y1 = 550f, x2 = 1265f, y2 = 716f, confidence = 0.85f,
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(1190f, 595f, 0.88f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(1160f, 625f, 0.90f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(1170f, 645f, 0.89f),
                        CocoPose.LEFT_HIP to PoseKeypoint(1040f, 640f, 0.82f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(1050f, 650f, 0.80f),
                        CocoPose.LEFT_KNEE to PoseKeypoint(1000f, 598f, 0.55f), // above hip -> legRatio < 0
                    ),
                ),
            ),
        )
        val out = detector.evaluate(deskSitter, frameWidth = 1280, frameHeight = 720, nowSeconds = 20.0)
        assertFalse("Edge-cropped desk sitter with hallucinated knee above hip must NOT trigger fall", out.isFallCandidate)
        assertEquals(FallCueReason.NONE, out.reason)
    }

    @Test
    fun standingBentOverPersonWithSupportingLegsIsSuppressed() {
        val detector = MultiCueFallDetector()

        // Torso tilted ~75 deg forward, BUT valid ankles clearly support hips below (legRatio > 0.35, ankSpan > 0.35).
        val bentOver = listOf(
            PersonDetection(
                x1 = 220f, y1 = 280f, x2 = 460f, y2 = 620f, confidence = 0.90f, // h = 340
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(260f, 345f, 0.90f),
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(280f, 360f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(300f, 365f, 0.91f),
                        CocoPose.LEFT_HIP to PoseKeypoint(385f, 390f, 0.90f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(405f, 395f, 0.89f),
                        CocoPose.LEFT_KNEE to PoseKeypoint(400f, 505f, 0.88f),
                        CocoPose.LEFT_ANKLE to PoseKeypoint(410f, 605f, 0.87f),
                    ),
                ),
            ),
        )
        val out = detector.evaluate(bentOver, frameWidth = 1280, frameHeight = 720, nowSeconds = 25.0)
        assertFalse("Standing bent-over person with supporting legs must NOT trigger POSE_TORSO_HORIZONTAL", out.isFallCandidate)
        assertEquals(FallCueReason.NONE, out.reason)
    }

    @Test
    fun edgeCroppedUpperBodyWithoutAnklesAndHeadAboveHipIsSuppressed() {
        val detector = MultiCueFallDetector()

        // Bottom-edge seated person leaning sideways/back (torsoTilt ~68 deg), no ankles visible, head clearly above hip.
        val edgeSeated = listOf(
            PersonDetection(
                x1 = 970f, y1 = 520f, x2 = 1255f, y2 = 716f, confidence = 0.86f, // h = 196
                keypoints = poseList(
                    mapOf(
                        CocoPose.NOSE to PoseKeypoint(1170f, 560f, 0.90f), // head.y=560 vs hip.y=660 -> diff=100 (0.51*h)
                        CocoPose.LEFT_SHOULDER to PoseKeypoint(1130f, 605f, 0.92f),
                        CocoPose.RIGHT_SHOULDER to PoseKeypoint(1160f, 615f, 0.91f),
                        CocoPose.LEFT_HIP to PoseKeypoint(1015f, 655f, 0.84f),
                        CocoPose.RIGHT_HIP to PoseKeypoint(1035f, 665f, 0.83f),
                    ),
                ),
            ),
        )
        val out = detector.evaluate(edgeSeated, frameWidth = 1280, frameHeight = 720, nowSeconds = 30.0)
        assertFalse("Edge-cropped seated upper body without ankles and head high must NOT trigger fall", out.isFallCandidate)
        assertEquals(FallCueReason.NONE, out.reason)
    }
}
