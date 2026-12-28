package com.openmipo.hub.core

/**
 * Strict anti-occlusion stand-up recovery verifier used during GraceCountdown and ProlongedDownTracker.
 *
 * SAFETY INVARIANT:
 * Never auto-cancel an active fall countdown merely because horizontal detections disappear
 * (detections.isEmpty()), as a fallen person may roll behind a coffee table, sofa, or bed edge.
 * Auto-cancel requires [requiredConsecutiveFrames] across at least [minRecoverySpanSeconds]
 * containing a confident upright person detection.
 *
 * When COCO-17 pose keypoints are present and [poseRules] is enabled, confirms upright torso
 * (`torsoTiltDeg <= uprightMaxTorsoTiltDeg`), head above shoulders (if visible), and legs below
 * hips (if visible) so a wall-slump seated on the floor with stretched-out legs never falsely recovers.
 */
class StandUpRecoveryTracker(
    private val confThreshold: Float = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
    private val minUprightRatio: Float = DEFAULT_MIN_UPRIGHT_HEIGHT_TO_WIDTH,
    private val requiredConsecutiveFrames: Int = DEFAULT_REQUIRED_CONSECUTIVE_FRAMES,
    private val minRecoverySpanSeconds: Double = DEFAULT_MIN_RECOVERY_SPAN_SECONDS,
    private val poseRules: PoseFallRules = PoseFallRules(),
    private val keypointConfThreshold: Float = VisionModelSpec.DEFAULT_KEYPOINT_CONF_THRESHOLD,
) {
    private var consecutiveUprightCount: Int = 0
    private var firstUprightAtSec: Double? = null

    fun observeFrame(detections: List<PersonDetection>, nowSeconds: Double): Boolean {
        val hasConfidentUpright = detections.any { det ->
            if (det.confidence < confThreshold || det.width <= 0f || det.height <= 0f) {
                return@any false
            }
            if (poseRules.enabled && det.hasPose()) {
                val pose = PoseGeometry.from(det.keypoints, keypointConfThreshold)
                if (pose != null && pose.hasTorso && pose.shoulderMid != null && pose.hipMid != null && pose.torsoTiltDeg != null) {
                    val torsoUpright = pose.torsoTiltDeg <= poseRules.uprightMaxTorsoTiltDeg
                    val headOk = pose.head == null || pose.head.y < pose.shoulderMid.y
                    val legsOk = if (pose.hasLegs) {
                        val lowerLegY = maxOf(
                            pose.kneeMid?.y ?: Float.NEGATIVE_INFINITY,
                            pose.ankleMid?.y ?: Float.NEGATIVE_INFINITY,
                        )
                        (lowerLegY - pose.hipMid.y) > det.height * 0.22f
                    } else {
                        true
                    }
                    return@any torsoUpright && headOk && legsOk
                }
            }
            (det.height / det.width) >= minUprightRatio
        }

        if (!hasConfidentUpright) {
            // Includes detections.isEmpty() (occlusion) -> reset streak, NEVER auto-cancel!
            reset()
            return false
        }

        if (firstUprightAtSec == null) {
            firstUprightAtSec = nowSeconds
        }
        consecutiveUprightCount += 1

        val elapsed = nowSeconds - (firstUprightAtSec ?: nowSeconds)
        return consecutiveUprightCount >= requiredConsecutiveFrames &&
            elapsed >= minRecoverySpanSeconds
    }

    fun reset() {
        consecutiveUprightCount = 0
        firstUprightAtSec = null
    }

    companion object {
        const val DEFAULT_MIN_UPRIGHT_HEIGHT_TO_WIDTH = 1.25f
        const val DEFAULT_REQUIRED_CONSECUTIVE_FRAMES = 3
        const val DEFAULT_MIN_RECOVERY_SPAN_SECONDS = 1.5
    }
}
