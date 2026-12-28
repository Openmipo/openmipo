package com.openmipo.hub.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Single COCO-17 pose keypoint in upright source-frame pixel coordinates.
 */
data class PoseKeypoint(
    val x: Float,
    val y: Float,
    val confidence: Float,
)

/**
 * Standard COCO-17 keypoint indices and skeleton connections for YOLO26n-pose / YOLO11n-pose.
 */
object CocoPose {
    const val KEYPOINT_COUNT = 17
    const val NOSE = 0
    const val LEFT_EYE = 1
    const val RIGHT_EYE = 2
    const val LEFT_EAR = 3
    const val RIGHT_EAR = 4
    const val LEFT_SHOULDER = 5
    const val RIGHT_SHOULDER = 6
    const val LEFT_ELBOW = 7
    const val RIGHT_ELBOW = 8
    const val LEFT_WRIST = 9
    const val RIGHT_WRIST = 10
    const val LEFT_HIP = 11
    const val RIGHT_HIP = 12
    const val LEFT_KNEE = 13
    const val RIGHT_KNEE = 14
    const val LEFT_ANKLE = 15
    const val RIGHT_ANKLE = 16

    val SKELETON_EDGES: List<Pair<Int, Int>> = listOf(
        NOSE to LEFT_EYE,
        NOSE to RIGHT_EYE,
        LEFT_EYE to LEFT_EAR,
        RIGHT_EYE to RIGHT_EAR,
        LEFT_SHOULDER to RIGHT_SHOULDER,
        LEFT_SHOULDER to LEFT_ELBOW,
        LEFT_ELBOW to LEFT_WRIST,
        RIGHT_SHOULDER to RIGHT_ELBOW,
        RIGHT_ELBOW to RIGHT_WRIST,
        LEFT_SHOULDER to LEFT_HIP,
        RIGHT_SHOULDER to RIGHT_HIP,
        LEFT_HIP to RIGHT_HIP,
        LEFT_HIP to LEFT_KNEE,
        LEFT_KNEE to LEFT_ANKLE,
        RIGHT_HIP to RIGHT_KNEE,
        RIGHT_KNEE to RIGHT_ANKLE,
    )
}

data class PersonDetection(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val confidence: Float,
    val keypoints: List<PoseKeypoint> = emptyList(),
) {
    val width: Float get() = max(0f, x2 - x1)
    val height: Float get() = max(0f, y2 - y1)
    val aspectRatio: Float get() = if (height > 0f) width / height else 0f
    fun hasPose(): Boolean = keypoints.size == CocoPose.KEYPOINT_COUNT
}

data class LetterboxTransform(
    val srcWidth: Int,
    val srcHeight: Int,
    val inputSize: Int,
    val scale: Float,
    val resizedWidth: Int,
    val resizedHeight: Int,
    val padX: Int,
    val padY: Int,
)

/**
 * Pure-Kotlin ONNX output parser supporting:
 * 1. YOLO26n-pose end-to-end NMS-free output: `[1, N, 57]` or `[N, 57]`
 *    (`[x1, y1, x2, y2, score, class_id, 17*(kx, ky, kconf)]`)
 * 2. End-to-end 56-column pose output: `[1, N, 56]` (when `rows <= 1000`)
 *    (`[x1, y1, x2, y2, score, 17*(kx, ky, kconf)]`)
 * 3. Legacy YOLOv10n end-to-end detection output: `[1, N, 6]` or `[N, 6]`
 *    (`[x1, y1, x2, y2, score, class_id]`)
 * 4. Raw anchor YOLO11n-pose / YOLOv8n-pose output: `[1, 56, 8400]` or `[1, 8400, 56]`
 *    (`[cx, cy, w, h, person_conf, 17*(kx, ky, kconf)]`) + NMS
 * 5. Raw anchor YOLOv8/v11 detection output: `[1, 4+C, N]` or `[1, N, 4+C]` + NMS
 */
object YoloOnnxParser {
    const val PAD_GRAY_VALUE: Int = 114
    private const val POSE_END_TO_END_57 = 57
    private const val POSE_56 = 56
    private const val MAX_END_TO_END_ROWS = 1000

    fun computeLetterboxTransform(
        srcWidth: Int,
        srcHeight: Int,
        inputSize: Int = ScreeningConfig.MODEL_INPUT_SIZE,
    ): LetterboxTransform {
        require(srcWidth > 0 && srcHeight > 0) { "Invalid source image dimensions: ${srcWidth}x$srcHeight" }
        val scale = min(inputSize.toFloat() / srcHeight.toFloat(), inputSize.toFloat() / srcWidth.toFloat())
        val resizedWidth = max(1, (srcWidth * scale).roundToInt())
        val resizedHeight = max(1, (srcHeight * scale).roundToInt())
        val padX = (inputSize - resizedWidth) / 2
        val padY = (inputSize - resizedHeight) / 2
        return LetterboxTransform(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            inputSize = inputSize,
            scale = scale,
            resizedWidth = resizedWidth,
            resizedHeight = resizedHeight,
            padX = padX,
            padY = padY,
        )
    }

    fun parseDetections(
        flatOutput: FloatArray,
        shape: LongArray,
        transform: LetterboxTransform,
        confThreshold: Float = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
        iouThreshold: Float = 0.45f,
        personClassId: Int = ScreeningConfig.PERSON_CLASS_ID,
        keypointConfThreshold: Float = VisionModelSpec.DEFAULT_KEYPOINT_CONF_THRESHOLD,
    ): List<PersonDetection> {
        val (rows, cols) = normalize2dShape(shape) ?: return emptyList()
        if (rows <= 0 || cols <= 0 || flatOutput.size < rows * cols) {
            return emptyList()
        }

        // Case 1: End-to-end NMS-free YOLO26n-pose format: [N, 57]
        if (cols == POSE_END_TO_END_57) {
            return parseEndToEndPose(
                flatOutput = flatOutput,
                rows = rows,
                cols = cols,
                hasClassId = true,
                transform = transform,
                confThreshold = confThreshold,
                personClassId = personClassId,
                keypointConfThreshold = keypointConfThreshold,
            )
        }

        // Case 2: End-to-end 56-column pose format: [N, 56] (rows <= 1000 distinguishes from 8400 anchors)
        if (cols == POSE_56 && rows <= MAX_END_TO_END_ROWS) {
            return parseEndToEndPose(
                flatOutput = flatOutput,
                rows = rows,
                cols = cols,
                hasClassId = false,
                transform = transform,
                confThreshold = confThreshold,
                personClassId = personClassId,
                keypointConfThreshold = keypointConfThreshold,
            )
        }

        // Case 3: End-to-end NMS-free YOLOv10 format: [N, 6]
        if (cols == 6) {
            var maxCoord = 0f
            for (r in 0 until rows) {
                val base = r * 6
                maxCoord = max(maxCoord, flatOutput[base])
                maxCoord = max(maxCoord, flatOutput[base + 1])
                maxCoord = max(maxCoord, flatOutput[base + 2])
                maxCoord = max(maxCoord, flatOutput[base + 3])
            }
            val coordScale = if (maxCoord <= 1.5f) transform.inputSize.toFloat() else 1.0f

            val results = mutableListOf<PersonDetection>()
            for (r in 0 until rows) {
                val base = r * 6
                val score = flatOutput[base + 4]
                val clsId = flatOutput[base + 5].roundToInt()
                if (clsId != personClassId || score < confThreshold) continue
                val box = unletterbox(
                    x1 = flatOutput[base] * coordScale,
                    y1 = flatOutput[base + 1] * coordScale,
                    x2 = flatOutput[base + 2] * coordScale,
                    y2 = flatOutput[base + 3] * coordScale,
                    score = score,
                    transform = transform,
                )
                if (box != null) {
                    results += box
                }
            }
            return results
        }

        // Case 4 & 5: Raw anchor predictions [attrs, anchors] (channels-first) or [anchors, attrs] (rows-first)
        val transposed = rows < cols && rows >= 5
        val numAnchors = if (transposed) cols else rows
        val numAttrs = if (transposed) rows else cols

        fun valueAt(anchor: Int, attr: Int): Float =
            if (transposed) flatOutput[attr * cols + anchor] else flatOutput[anchor * cols + attr]

        // Case 4: Raw anchor pose output (YOLO11n-pose / YOLOv8n-pose): numAttrs == 56
        if (numAttrs == POSE_56) {
            var maxBoxCoord = 0f
            var maxKpCoord = 0f
            for (a in 0 until numAnchors) {
                for (attr in 0 until 4) {
                    maxBoxCoord = max(maxBoxCoord, valueAt(a, attr))
                }
                if (valueAt(a, 4) >= confThreshold) {
                    for (k in 0 until CocoPose.KEYPOINT_COUNT) {
                        val kpBase = 5 + k * 3
                        maxKpCoord = max(maxKpCoord, valueAt(a, kpBase))
                        maxKpCoord = max(maxKpCoord, valueAt(a, kpBase + 1))
                    }
                }
            }
            val boxScale = if (maxBoxCoord <= 1.5f) transform.inputSize.toFloat() else 1.0f
            val kpScale = if (maxKpCoord > 0f && maxKpCoord <= 1.5f) transform.inputSize.toFloat() else 1.0f

            val candidates = mutableListOf<PersonDetection>()
            for (a in 0 until numAnchors) {
                val score = valueAt(a, 4)
                if (score < confThreshold) continue
                val cx = valueAt(a, 0) * boxScale
                val cy = valueAt(a, 1) * boxScale
                val w = valueAt(a, 2) * boxScale
                val h = valueAt(a, 3) * boxScale
                val keypoints = ArrayList<PoseKeypoint>(CocoPose.KEYPOINT_COUNT)
                for (k in 0 until CocoPose.KEYPOINT_COUNT) {
                    val kpBase = 5 + k * 3
                    val kx = valueAt(a, kpBase) * kpScale
                    val ky = valueAt(a, kpBase + 1) * kpScale
                    val kc = valueAt(a, kpBase + 2).coerceIn(0f, 1f)
                    keypoints += unletterboxKeypoint(kx, ky, kc, transform)
                }
                val box = unletterbox(
                    x1 = cx - w / 2f,
                    y1 = cy - h / 2f,
                    x2 = cx + w / 2f,
                    y2 = cy + h / 2f,
                    score = score,
                    transform = transform,
                    keypoints = keypoints,
                )
                if (box != null) {
                    candidates += box
                }
            }
            return nonMaxSuppression(candidates, iouThreshold)
        }

        // Case 5: Raw anchor detection output [4+C, N] or [N, 4+C]
        val personScoreAttr = 4 + personClassId
        if (numAttrs <= personScoreAttr) return emptyList()

        var maxCoord = 0f
        for (a in 0 until numAnchors) {
            for (attr in 0 until 4) {
                maxCoord = max(maxCoord, valueAt(a, attr))
            }
        }
        val coordScale = if (maxCoord <= 1.5f) transform.inputSize.toFloat() else 1.0f

        val candidates = mutableListOf<PersonDetection>()
        for (a in 0 until numAnchors) {
            var bestClass = -1
            var bestScore = Float.NEGATIVE_INFINITY
            for (attr in 4 until numAttrs) {
                val s = valueAt(a, attr)
                if (s > bestScore) {
                    bestScore = s
                    bestClass = attr - 4
                }
            }
            if (bestClass != personClassId || bestScore < confThreshold) continue
            val cx = valueAt(a, 0) * coordScale
            val cy = valueAt(a, 1) * coordScale
            val w = valueAt(a, 2) * coordScale
            val h = valueAt(a, 3) * coordScale
            val box = unletterbox(
                x1 = cx - w / 2f,
                y1 = cy - h / 2f,
                x2 = cx + w / 2f,
                y2 = cy + h / 2f,
                score = bestScore,
                transform = transform,
            )
            if (box != null) {
                candidates += box
            }
        }

        return nonMaxSuppression(candidates, iouThreshold)
    }

    private fun parseEndToEndPose(
        flatOutput: FloatArray,
        rows: Int,
        cols: Int,
        hasClassId: Boolean,
        transform: LetterboxTransform,
        confThreshold: Float,
        personClassId: Int,
        @Suppress("UNUSED_PARAMETER") keypointConfThreshold: Float,
    ): List<PersonDetection> {
        val kpOffset = if (hasClassId) 6 else 5
        var maxBoxCoord = 0f
        var maxKpCoord = 0f
        var maxKpConf = 0f
        for (r in 0 until rows) {
            val base = r * cols
            maxBoxCoord = max(maxBoxCoord, flatOutput[base])
            maxBoxCoord = max(maxBoxCoord, flatOutput[base + 1])
            maxBoxCoord = max(maxBoxCoord, flatOutput[base + 2])
            maxBoxCoord = max(maxBoxCoord, flatOutput[base + 3])
            val score = flatOutput[base + 4]
            if (score >= confThreshold) {
                for (k in 0 until CocoPose.KEYPOINT_COUNT) {
                    val kpBase = base + kpOffset + k * 3
                    maxKpCoord = max(maxKpCoord, flatOutput[kpBase])
                    maxKpCoord = max(maxKpCoord, flatOutput[kpBase + 1])
                    maxKpConf = max(maxKpConf, flatOutput[kpBase + 2])
                }
            }
        }
        val boxScale = if (maxBoxCoord <= 1.5f) transform.inputSize.toFloat() else 1.0f
        val kpScale = if (maxKpCoord > 0f && maxKpCoord <= 1.5f) transform.inputSize.toFloat() else 1.0f
        // onnx-community/yolo26n-pose-ONNX divides the entire 51-element keypoint slice (x, y, AND conf)
        // by inputSize (640.0), shrinking kconf from [0..1] to [0..1/640]. Restore it cleanly when detected.
        val kpConfScale = if (kpScale > 1.5f && maxKpConf > 0f && maxKpConf <= (1.5f / transform.inputSize.toFloat())) {
            transform.inputSize.toFloat()
        } else {
            1.0f
        }

        val results = mutableListOf<PersonDetection>()
        for (r in 0 until rows) {
            val base = r * cols
            val score = flatOutput[base + 4]
            if (score < confThreshold) continue
            if (hasClassId && flatOutput[base + 5].roundToInt() != personClassId) continue

            val keypoints = ArrayList<PoseKeypoint>(CocoPose.KEYPOINT_COUNT)
            for (k in 0 until CocoPose.KEYPOINT_COUNT) {
                val kpBase = base + kpOffset + k * 3
                val kx = flatOutput[kpBase] * kpScale
                val ky = flatOutput[kpBase + 1] * kpScale
                val kc = (flatOutput[kpBase + 2] * kpConfScale).coerceIn(0f, 1f)
                keypoints += unletterboxKeypoint(kx, ky, kc, transform)
            }

            val box = unletterbox(
                x1 = flatOutput[base] * boxScale,
                y1 = flatOutput[base + 1] * boxScale,
                x2 = flatOutput[base + 2] * boxScale,
                y2 = flatOutput[base + 3] * boxScale,
                score = score,
                transform = transform,
                keypoints = keypoints,
            )
            if (box != null) {
                results += box
            }
        }
        return results
    }

    fun hasHorizontalPerson(
        detections: List<PersonDetection>,
        aspectRatioThreshold: Float = ScreeningConfig.DEFAULT_ASPECT_RATIO_THRESHOLD,
        confThreshold: Float = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
        frameWidth: Int = 0,
        frameHeight: Int = 0,
    ): Boolean {
        return detections.any { det ->
            if (det.confidence < confThreshold || det.height <= 0f) return@any false
            val ratio = det.width / det.height
            if (ratio <= aspectRatioThreshold) return@any false

            // Suppress close-up bottom-edge cropped head-and-shoulders sitting postures
            // (wide bust filling the bottom frame looks flat even though the person is upright).
            if (frameWidth > 0 && frameHeight > 0) {
                val touchesBottomEdge = det.y2 >= frameHeight * 0.96f
                val wideCloseUp = (det.width / frameWidth.toFloat()) >= 0.48f
                val moderatelyFlat = ratio < (aspectRatioThreshold + 0.55f)
                if (touchesBottomEdge && wideCloseUp && moderatelyFlat) {
                    return@any false
                }
            }
            true
        }
    }

    fun nonMaxSuppression(
        boxes: List<PersonDetection>,
        iouThreshold: Float = 0.45f,
    ): List<PersonDetection> {
        if (boxes.size <= 1) return boxes
        val sorted = boxes.sortedByDescending { it.confidence }
        val kept = mutableListOf<PersonDetection>()
        val suppressed = BooleanArray(sorted.size)

        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val current = sorted[i]
            kept += current
            for (j in (i + 1) until sorted.size) {
                if (suppressed[j]) continue
                if (computeIou(current, sorted[j]) > iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    fun computeIou(a: PersonDetection, b: PersonDetection): Float {
        val ix1 = max(a.x1, b.x1)
        val iy1 = max(a.y1, b.y1)
        val ix2 = min(a.x2, b.x2)
        val iy2 = min(a.y2, b.y2)
        val iw = max(0f, ix2 - ix1)
        val ih = max(0f, iy2 - iy1)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val areaA = max(0f, a.x2 - a.x1) * max(0f, a.y2 - a.y1)
        val areaB = max(0f, b.x2 - b.x1) * max(0f, b.y2 - b.y1)
        val union = areaA + areaB - inter
        return if (union > 1e-6f) inter / union else 0f
    }

    private fun normalize2dShape(shape: LongArray): Pair<Int, Int>? {
        val nonBatch = when {
            shape.size == 3 && shape[0] == 1L -> longArrayOf(shape[1], shape[2])
            shape.size == 2 -> shape
            else -> return null
        }
        return nonBatch[0].toInt() to nonBatch[1].toInt()
    }

    private fun unletterboxKeypoint(
        kx: Float,
        ky: Float,
        confidence: Float,
        transform: LetterboxTransform,
    ): PoseKeypoint {
        val ox = ((kx - transform.padX) / transform.scale).coerceIn(0f, transform.srcWidth.toFloat())
        val oy = ((ky - transform.padY) / transform.scale).coerceIn(0f, transform.srcHeight.toFloat())
        return PoseKeypoint(x = ox, y = oy, confidence = confidence)
    }

    private fun unletterbox(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        score: Float,
        transform: LetterboxTransform,
        keypoints: List<PoseKeypoint> = emptyList(),
    ): PersonDetection? {
        val ox1 = ((x1 - transform.padX) / transform.scale).coerceIn(0f, transform.srcWidth.toFloat())
        val oy1 = ((y1 - transform.padY) / transform.scale).coerceIn(0f, transform.srcHeight.toFloat())
        val ox2 = ((x2 - transform.padX) / transform.scale).coerceIn(0f, transform.srcWidth.toFloat())
        val oy2 = ((y2 - transform.padY) / transform.scale).coerceIn(0f, transform.srcHeight.toFloat())
        if (ox2 <= ox1 || oy2 <= oy1) return null
        return PersonDetection(ox1, oy1, ox2, oy2, score, keypoints)
    }
}
