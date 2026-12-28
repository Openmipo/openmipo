package com.openmipo.hub.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Pure-Kotlin high-recall multi-cue fall candidate detector (zero android.* imports).
 *
 * When COCO-17 pose keypoints are enabled ([PoseFallRules.enabled] == true):
 * 1. Suppresses edge-cropped incomplete persons (missing full torso landmarks) so desk/edge
 *    sitters never fall back to raw bounding-box aspect ratio.
 * 2. Requires pose evidence — disables the legacy box-only [FallCueReason.HORIZONTAL_POSTURE]
 *    and [FallCueReason.HEIGHT_DROP_SLUMP] fallbacks when pose mode is active.
 * 3. Tracks each person independently (lightweight IoU + center matching) so a passerby
 *    never inflates another person's standing baseline, and requires a recent upright->drop
 *    transition for non-horizontal cues ([FallCueReason.POSE_WALL_SLUMP], [FallCueReason.POSE_AXIAL_FALL])
 *    when timestamps are supplied.
 * 4. Keeps [FallCueReason.POSE_TORSO_HORIZONTAL] active even without a prior upright sighting
 *    (safety-first for falls entering from off-camera or missed frames).
 *
 * When [PoseFallRules.enabled] == false (legacy bbox-only mode), falls back to
 * [FallCueReason.HORIZONTAL_POSTURE] and [FallCueReason.HEIGHT_DROP_SLUMP] bounding-box cues.
 */
enum class FallCueReason {
    NONE,
    HORIZONTAL_POSTURE,
    HEIGHT_DROP_SLUMP,
    POSE_TORSO_HORIZONTAL,
    POSE_WALL_SLUMP,
    POSE_AXIAL_FALL,
}

data class MultiCueOutcome(
    val isFallCandidate: Boolean,
    val reason: FallCueReason,
    val candidateDetections: List<PersonDetection>,
    val baselineStandingHeightPx: Float,
)

internal data class PoseGeometry(
    val head: PoseKeypoint?,
    val leftShoulder: PoseKeypoint?,
    val rightShoulder: PoseKeypoint?,
    val shoulderMid: PoseKeypoint?,
    val hipMid: PoseKeypoint?,
    val kneeMid: PoseKeypoint?,
    val ankleMid: PoseKeypoint?,
    val visibleCount: Int,
    val shoulderWidth: Float,
    val shoulderTiltDeg: Float?,
    val torsoTiltDeg: Float?,
) {
    val hasTorso: Boolean get() = shoulderMid != null && hipMid != null
    val hasAnyTorsoLandmark: Boolean get() = shoulderMid != null || hipMid != null
    val hasLegs: Boolean get() = kneeMid != null || ankleMid != null

    companion object {
        fun from(keypoints: List<PoseKeypoint>, minConf: Float): PoseGeometry? {
            if (keypoints.size != CocoPose.KEYPOINT_COUNT) return null
            val visibleCount = keypoints.count { it.confidence >= minConf }
            fun kp(idx: Int): PoseKeypoint? = keypoints[idx].takeIf { it.confidence >= minConf }
            fun mid(indices: List<Int>): PoseKeypoint? {
                val visible = indices.mapNotNull { kp(it) }
                if (visible.isEmpty()) return null
                val x = visible.map { it.x }.average().toFloat()
                val y = visible.map { it.y }.average().toFloat()
                val c = visible.map { it.confidence }.average().toFloat()
                return PoseKeypoint(x, y, c)
            }

            val head = mid(listOf(CocoPose.NOSE, CocoPose.LEFT_EYE, CocoPose.RIGHT_EYE, CocoPose.LEFT_EAR, CocoPose.RIGHT_EAR))
            val ls = kp(CocoPose.LEFT_SHOULDER)
            val rs = kp(CocoPose.RIGHT_SHOULDER)
            val shoulderMid = mid(listOf(CocoPose.LEFT_SHOULDER, CocoPose.RIGHT_SHOULDER))
            val hipMid = mid(listOf(CocoPose.LEFT_HIP, CocoPose.RIGHT_HIP))
            val kneeMid = mid(listOf(CocoPose.LEFT_KNEE, CocoPose.RIGHT_KNEE))
            val ankleMid = mid(listOf(CocoPose.LEFT_ANKLE, CocoPose.RIGHT_ANKLE))

            val shoulderWidth = if (ls != null && rs != null) {
                hypot(rs.x - ls.x, rs.y - ls.y)
            } else {
                0f
            }
            val shoulderTiltDeg = if (ls != null && rs != null && shoulderWidth > 4f) {
                Math.toDegrees(atan2(abs(rs.y - ls.y).toDouble(), abs(rs.x - ls.x).toDouble())).toFloat()
            } else {
                null
            }
            val torsoTiltDeg = if (shoulderMid != null && hipMid != null) {
                val dx = abs(hipMid.x - shoulderMid.x).toDouble()
                val dy = (hipMid.y - shoulderMid.y).toDouble() // +y is downward
                Math.toDegrees(atan2(dx, dy)).toFloat()
            } else {
                null
            }
            return PoseGeometry(
                head = head,
                leftShoulder = ls,
                rightShoulder = rs,
                shoulderMid = shoulderMid,
                hipMid = hipMid,
                kneeMid = kneeMid,
                ankleMid = ankleMid,
                visibleCount = visibleCount,
                shoulderWidth = shoulderWidth,
                shoulderTiltDeg = shoulderTiltDeg,
                torsoTiltDeg = torsoTiltDeg,
            )
        }
    }
}

class MultiCueFallDetector(
    private val heightDropRatio: Float = DEFAULT_HEIGHT_DROP_RATIO,
    private val minCenterDropFraction: Float = DEFAULT_MIN_CENTER_DROP_FRACTION,
    private val minSlumpAspectRatio: Float = DEFAULT_MIN_SLUMP_ASPECT_RATIO,
    private val uprightMinHeightOverWidth: Float = DEFAULT_UPRIGHT_MIN_H_OVER_W,
    private val baselineEmaAlpha: Float = DEFAULT_BASELINE_EMA_ALPHA,
    private val poseRules: PoseFallRules = PoseFallRules(),
    private val keypointConfThreshold: Float = VisionModelSpec.DEFAULT_KEYPOINT_CONF_THRESHOLD,
) {
    constructor(rules: MipoRulesConfig) : this(
        heightDropRatio = rules.detection.heightDropRatio,
        minCenterDropFraction = rules.detection.minCenterDropFraction,
        minSlumpAspectRatio = rules.detection.minSlumpAspectRatio,
        uprightMinHeightOverWidth = rules.detection.uprightMinHeightOverWidth,
        baselineEmaAlpha = rules.detection.baselineEmaAlpha,
        poseRules = rules.pose,
        keypointConfThreshold = rules.model.keypointConfThreshold,
    )

    private class PersonTrack(
        val id: Int,
        var lastBox: PersonDetection,
        var lastSeenSec: Double,
        var baselineHeightPx: Float = 0f,
        var baselineCenterY: Float = 0f,
        var lastUprightSec: Double = Double.NaN,
        var fallTransitionActive: Boolean = false,
    )

    private val tracks = mutableListOf<PersonTrack>()
    private var nextTrackId: Int = 1
    private var baselineHeightPx: Float = 0f
    private var baselineCenterY: Float = 0f

    fun evaluate(
        detections: List<PersonDetection>,
        aspectRatioThreshold: Float = ScreeningConfig.DEFAULT_ASPECT_RATIO_THRESHOLD,
        confThreshold: Float = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
        frameWidth: Int = 0,
        frameHeight: Int = 0,
        nowSeconds: Double = Double.NaN,
    ): MultiCueOutcome {
        val hasTimestamp = nowSeconds.isFinite()
        if (hasTimestamp) {
            tracks.removeAll { (nowSeconds - it.lastSeenSec) > TRACK_STALE_SECONDS }
        }

        val candidates = mutableListOf<PersonDetection>()
        var bestReason = FallCueReason.NONE
        var sawFallCue = false
        var tallestUpright: PersonDetection? = null
        val matchedTrackIds = mutableSetOf<Int>()

        fun promote(reason: FallCueReason) {
            sawFallCue = true
            val currentPriority = cuePriority(bestReason)
            if (cuePriority(reason) > currentPriority) {
                bestReason = reason
            }
        }

        for (det in detections) {
            if (det.confidence < confThreshold || det.height <= 0f || det.width <= 0f) {
                continue
            }

            val edgeMargin = poseRules.edgeMarginRatio
            val sideMargin = edgeMargin * 0.6f
            val touchesBottomEdge = frameHeight > 0 && det.y2 >= frameHeight * (1f - edgeMargin)
            val touchesSideEdge = frameWidth > 0 && (
                det.x1 <= frameWidth * sideMargin ||
                    det.x2 >= frameWidth * (1f - sideMargin)
                )
            val touchesFrameEdge = touchesBottomEdge || touchesSideEdge
            val wideCloseUp = frameWidth > 0 && (det.width / frameWidth.toFloat()) >= 0.48f
            val isBottomCroppedCloseUp = touchesBottomEdge && wideCloseUp

            val pose = if (poseRules.enabled && det.hasPose()) {
                PoseGeometry.from(det.keypoints, keypointConfThreshold)
            } else {
                null
            }

            // Suppression 0A & 0B: Edge-cropped partial body (head-only cropped at bottom edge, or
            // zero-torso corner limb fragment, or edge-cropped person missing full torso landmarks).
            if (poseRules.enabled && poseRules.edgePartialBodySuppress) {
                val headOnlyBottomCropped = pose != null &&
                    touchesBottomEdge &&
                    pose.head != null &&
                    !pose.hasAnyTorsoLandmark &&
                    !pose.hasLegs
                val edgePartialLimbFragment = pose != null &&
                    touchesFrameEdge &&
                    !pose.hasAnyTorsoLandmark &&
                    pose.visibleCount < poseRules.edgePartialMinKeypoints
                val edgeIncompleteTorso = touchesFrameEdge && (pose == null || !pose.hasTorso)
                if (headOnlyBottomCropped || edgePartialLimbFragment || edgeIncompleteTorso) {
                    continue
                }
            }

            // Match this detection to a per-person track only when timestamps are supplied
            // (avoids unbounded track growth in timestamp-less single-frame calls).
            val track = if (hasTimestamp) {
                matchOrCreateTrack(det, nowSeconds, matchedTrackIds)
            } else {
                null
            }
            val trackBaselineH = track?.baselineHeightPx ?: baselineHeightPx
            val trackBaselineCy = track?.baselineCenterY ?: baselineCenterY
            val hadRecentUpright = !hasTimestamp || (
                track != null &&
                    track.lastUprightSec.isFinite() &&
                    (nowSeconds - track.lastUprightSec) <= TRANSITION_WINDOW_SECONDS
                )
            val transitionAllowed = hadRecentUpright || (track?.fallTransitionActive == true)

            // Evaluate pose-first classification when pose has meaningful landmarks
            if (pose != null && pose.shoulderMid != null) {
                val headAboveShoulders = pose.head != null && pose.head.y < pose.shoulderMid.y
                val shouldersLevel = pose.shoulderTiltDeg == null || pose.shoulderTiltDeg < 35f

                // Suppression 1: Close-up upper-body desk/chair bust (head+shoulders upright, no legs, not axially collapsed)
                val isAxialCollapsed = pose.hasTorso &&
                    pose.hipMid != null &&
                    pose.shoulderWidth > 12f &&
                    abs(pose.hipMid.y - pose.shoulderMid.y) <= pose.shoulderWidth * poseRules.axialFallTorsoSpanRatio
                val upperBodyOnly = !pose.hasLegs &&
                    headAboveShoulders &&
                    shouldersLevel &&
                    !isAxialCollapsed &&
                    (pose.hipMid == null || (pose.torsoTiltDeg != null && pose.torsoTiltDeg <= poseRules.uprightMaxTorsoTiltDeg))
                if (poseRules.closeUpUpperBodySuppress && upperBodyOnly) {
                    continue
                }

                if (pose.hasTorso && pose.hipMid != null && pose.torsoTiltDeg != null) {
                    val torsoVerticalSpan = pose.hipMid.y - pose.shoulderMid.y

                    // Pose Cue A: Classic horizontal torso (always triggers for safety even without prior upright sighting),
                    // except when clearly standing-bent-over (valid legs supporting hips below) or edge-cropped seated
                    // upper body (no valid ankles or hallucinated knee above hip while head is not inverted below hip).
                    if (pose.torsoTiltDeg >= poseRules.torsoFallAngleDeg) {
                        val lowerLegY = maxOf(
                            pose.kneeMid?.y ?: Float.NEGATIVE_INFINITY,
                            pose.ankleMid?.y ?: Float.NEGATIVE_INFINITY,
                        )
                        val legBelowHipRatio = if (pose.hasLegs) (lowerLegY - pose.hipMid.y) / det.height else -1f
                        val ankleHipSpanRatio = if (pose.ankleMid != null) {
                            abs(pose.ankleMid.y - pose.hipMid.y) / det.height
                        } else {
                            -1f
                        }
                        val hasValidAnkles = pose.ankleMid != null
                        val standingBentOver = pose.hasLegs &&
                            legBelowHipRatio >= STANDING_BENT_MIN_LEG_RATIO &&
                            (
                                (hasValidAnkles && ankleHipSpanRatio >= STANDING_BENT_MIN_ANKLE_SPAN_RATIO) ||
                                    (pose.kneeMid != null && legBelowHipRatio >= STANDING_BENT_MIN_KNEE_RATIO)
                                )
                        val headAboveHip = pose.head != null &&
                            pose.head.y <= pose.hipMid.y - det.height * EDGE_SEATED_HEAD_ABOVE_HIP_RATIO
                        val edgeHallucinatedLegAboveHip = touchesFrameEdge &&
                            pose.hasLegs &&
                            legBelowHipRatio < 0f
                        val edgeNoAnklesHeadHigh = touchesFrameEdge &&
                            !hasValidAnkles &&
                            headAboveHip
                        if (!standingBentOver && !edgeHallucinatedLegAboveHip && !edgeNoAnklesHeadHigh) {
                            track?.fallTransitionActive = true
                            promote(FallCueReason.POSE_TORSO_HORIZONTAL)
                            candidates += det
                            continue
                        }
                    }

                    // Pose Cue B: Wall-slump / seated collapse on floor.
                    // When timestamps are supplied, requires a recent upright->drop transition (latched until upright recovery)
                    // so a person sitting calmly for minutes never fires a false fall alert, while a real fall stays active
                    // through the full 10s dwell window and beyond.
                    val anklesOnFloorLevel = pose.ankleMid != null &&
                        abs(pose.ankleMid.y - pose.hipMid.y) <= det.height * poseRules.wallSlumpHipAnkleSpanRatio
                    val detCenterY = (det.y1 + det.y2) * 0.5f
                    val deepHeightCollapsed = trackBaselineH > 0f &&
                        det.height <= trackBaselineH * poseRules.wallSlumpHeightDropRatio
                    val centerDropped = trackBaselineH > 0f &&
                        detCenterY >= trackBaselineCy + (trackBaselineH * minCenterDropFraction)
                    val floorSlumpHit = anklesOnFloorLevel && pose.torsoTiltDeg >= 18f
                    val deepBaselineSlumpHit = deepHeightCollapsed &&
                        centerDropped &&
                        pose.torsoTiltDeg >= poseRules.wallSlumpMinTorsoTiltDeg
                    if (!isBottomCroppedCloseUp && transitionAllowed && (floorSlumpHit || deepBaselineSlumpHit)) {
                        track?.fallTransitionActive = true
                        promote(FallCueReason.POSE_WALL_SLUMP)
                        candidates += det
                        continue
                    }

                    // Pose Cue C: Axial fall toward camera (collapsed shoulder-to-hip vertical span).
                    // Latched once transitioned from upright so dwell can complete cleanly.
                    if (!isBottomCroppedCloseUp &&
                        transitionAllowed &&
                        pose.head != null &&
                        pose.shoulderWidth > 12f &&
                        abs(torsoVerticalSpan) <= pose.shoulderWidth * poseRules.axialFallTorsoSpanRatio &&
                        det.aspectRatio >= 0.85f
                    ) {
                        track?.fallTransitionActive = true
                        promote(FallCueReason.POSE_AXIAL_FALL)
                        candidates += det
                        continue
                    }

                    // Only update per-person upright baseline / clear latched transition AFTER cues did not fire
                    val poseUpright = pose.torsoTiltDeg <= poseRules.uprightMaxTorsoTiltDeg &&
                        (!pose.hasLegs || isLegsBelowHips(pose, det.height, minRatio = 0.22f))
                    if (!isBottomCroppedCloseUp && poseUpright) {
                        if (tallestUpright == null || det.height > tallestUpright.height) {
                            tallestUpright = det
                        }
                        if (track != null) {
                            updateTrackUpright(track, det, nowSeconds)
                        }
                    }

                    // Suppression 2: Upright / casually-reclined seated-in-chair protection
                    val uprightSeatedInChair = !anklesOnFloorLevel &&
                        pose.torsoTiltDeg <= poseRules.uprightMaxTorsoTiltDeg &&
                        (pose.head == null || headAboveShoulders) &&
                        (pose.shoulderWidth <= 0f || torsoVerticalSpan >= pose.shoulderWidth * poseRules.seatedChairMinTorsoVerticalRatio)
                    if (uprightSeatedInChair) {
                        track?.fallTransitionActive = false
                        continue
                    }
                }
            } else if (!poseRules.enabled) {
                // Fallback baseline update only when pose mode is disabled
                val hOverW = det.height / det.width
                if (!isBottomCroppedCloseUp && hOverW >= uprightMinHeightOverWidth) {
                    if (tallestUpright == null || det.height > tallestUpright.height) {
                        tallestUpright = det
                    }
                    if (track != null) {
                        updateTrackUpright(track, det, nowSeconds)
                    }
                }
            }

            // When pose mode is enabled, require pose evidence: do NOT fall back to box-only
            // HORIZONTAL_POSTURE / HEIGHT_DROP_SLUMP rules (primary source of overhead/edge false alarms).
            if (poseRules.enabled) {
                continue
            }

            // Legacy bbox-only Fallback Cue 1: Classic horizontal posture (bounding box)
            val isHoriz = YoloOnnxParser.hasHorizontalPerson(
                detections = listOf(det),
                aspectRatioThreshold = aspectRatioThreshold,
                confThreshold = confThreshold,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
            )
            if (isHoriz) {
                track?.fallTransitionActive = true
                promote(FallCueReason.HORIZONTAL_POSTURE)
                candidates += det
                continue
            }

            // Legacy bbox-only Fallback Cue 2: Height-drop / low slump relative to rolling upright baseline
            if (trackBaselineH > 0f && !isBottomCroppedCloseUp) {
                val detCenterY = (det.y1 + det.y2) * 0.5f
                val heightCollapsed = det.height <= trackBaselineH * heightDropRatio
                val centerDropped = detCenterY >= trackBaselineCy + (trackBaselineH * minCenterDropFraction)
                val compactEnough = det.aspectRatio >= minSlumpAspectRatio
                if (heightCollapsed && centerDropped && compactEnough) {
                    track?.fallTransitionActive = true
                    promote(FallCueReason.HEIGHT_DROP_SLUMP)
                    candidates += det
                }
            }
        }

        // Update rolling standing baseline only after scoring this frame so sudden falls compare against prior upright pose
        if (tallestUpright != null && !sawFallCue) {
            val h = tallestUpright.height
            val cy = (tallestUpright.y1 + tallestUpright.y2) * 0.5f
            if (baselineHeightPx <= 0f) {
                baselineHeightPx = h
                baselineCenterY = cy
            } else {
                baselineHeightPx = (baselineHeightPx * (1f - baselineEmaAlpha)) + (h * baselineEmaAlpha)
                baselineCenterY = (baselineCenterY * (1f - baselineEmaAlpha)) + (cy * baselineEmaAlpha)
            }
        }

        val reportedBaseline = if (hasTimestamp) {
            tracks.maxOfOrNull { it.baselineHeightPx } ?: 0f
        } else {
            baselineHeightPx
        }

        return MultiCueOutcome(
            isFallCandidate = sawFallCue,
            reason = bestReason,
            candidateDetections = candidates,
            baselineStandingHeightPx = reportedBaseline,
        )
    }

    fun reset() {
        tracks.clear()
        nextTrackId = 1
        baselineHeightPx = 0f
        baselineCenterY = 0f
    }

    private fun updateTrackUpright(track: PersonTrack, det: PersonDetection, nowSeconds: Double) {
        val h = det.height
        val cy = (det.y1 + det.y2) * 0.5f
        if (track.baselineHeightPx <= 0f) {
            track.baselineHeightPx = h
            track.baselineCenterY = cy
        } else {
            track.baselineHeightPx = (track.baselineHeightPx * (1f - baselineEmaAlpha)) + (h * baselineEmaAlpha)
            track.baselineCenterY = (track.baselineCenterY * (1f - baselineEmaAlpha)) + (cy * baselineEmaAlpha)
        }
        track.lastUprightSec = nowSeconds
        track.fallTransitionActive = false
    }

    private fun matchOrCreateTrack(
        det: PersonDetection,
        nowSeconds: Double,
        matchedTrackIds: MutableSet<Int>,
    ): PersonTrack {
        val detCx = (det.x1 + det.x2) * 0.5f
        val detCy = (det.y1 + det.y2) * 0.5f
        var bestTrack: PersonTrack? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (t in tracks) {
            if (t.id in matchedTrackIds) continue
            val iou = computeIoU(t.lastBox, det)
            val prevCx = (t.lastBox.x1 + t.lastBox.x2) * 0.5f
            val prevCy = (t.lastBox.y1 + t.lastBox.y2) * 0.5f
            val refSize = maxOf(t.lastBox.width, t.lastBox.height, det.width, det.height, 1f)
            val normDist = hypot(detCx - prevCx, detCy - prevCy) / refSize
            if (iou >= TRACK_MIN_IOU || normDist <= TRACK_MAX_NORM_DIST) {
                val score = iou * 2f - normDist
                if (score > bestScore) {
                    bestScore = score
                    bestTrack = t
                }
            }
        }

        val chosen = bestTrack ?: PersonTrack(
            id = nextTrackId++,
            lastBox = det,
            lastSeenSec = nowSeconds,
        ).also { tracks += it }
        chosen.lastBox = det
        chosen.lastSeenSec = nowSeconds
        matchedTrackIds += chosen.id
        return chosen
    }

    private fun computeIoU(a: PersonDetection, b: PersonDetection): Float {
        val ix1 = maxOf(a.x1, b.x1)
        val iy1 = maxOf(a.y1, b.y1)
        val ix2 = minOf(a.x2, b.x2)
        val iy2 = minOf(a.y2, b.y2)
        val iw = maxOf(0f, ix2 - ix1)
        val ih = maxOf(0f, iy2 - iy1)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val union = (a.width * a.height) + (b.width * b.height) - inter
        return if (union > 0f) inter / union else 0f
    }

    private fun isLegsBelowHips(pose: PoseGeometry, boxHeight: Float, minRatio: Float): Boolean {
        val hip = pose.hipMid ?: return false
        val lowerLegY = maxOf(pose.kneeMid?.y ?: Float.NEGATIVE_INFINITY, pose.ankleMid?.y ?: Float.NEGATIVE_INFINITY)
        return lowerLegY > hip.y && (lowerLegY - hip.y) >= boxHeight * minRatio
    }

    private fun cuePriority(reason: FallCueReason): Int = when (reason) {
        FallCueReason.NONE -> 0
        FallCueReason.HEIGHT_DROP_SLUMP -> 1
        FallCueReason.HORIZONTAL_POSTURE -> 2
        FallCueReason.POSE_AXIAL_FALL -> 3
        FallCueReason.POSE_WALL_SLUMP -> 4
        FallCueReason.POSE_TORSO_HORIZONTAL -> 5
    }

    companion object {
        const val DEFAULT_HEIGHT_DROP_RATIO = 0.68f
        const val DEFAULT_MIN_CENTER_DROP_FRACTION = 0.06f
        const val DEFAULT_MIN_SLUMP_ASPECT_RATIO = 0.72f
        const val DEFAULT_UPRIGHT_MIN_H_OVER_W = 1.35f
        const val DEFAULT_BASELINE_EMA_ALPHA = 0.20f
        const val TRACK_STALE_SECONDS = 15.0
        const val TRANSITION_WINDOW_SECONDS = 10.0
        private const val TRACK_MIN_IOU = 0.15f
        private const val TRACK_MAX_NORM_DIST = 0.85f
        private const val STANDING_BENT_MIN_LEG_RATIO = 0.22f
        private const val STANDING_BENT_MIN_ANKLE_SPAN_RATIO = 0.25f
        private const val STANDING_BENT_MIN_KNEE_RATIO = 0.28f
        private const val EDGE_SEATED_HEAD_ABOVE_HIP_RATIO = 0.12f
    }
}
