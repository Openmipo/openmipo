package com.openmipo.hub

import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.YoloOnnxParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloOnnxParserTest {

    @Test
    fun parsesYolov10EndToEndPixelCoordinatesWithLetterboxInverse() {
        // 1280x720 -> scale 0.5 -> 640x360, padX=0, padY=140
        val transform = YoloOnnxParser.computeLetterboxTransform(1280, 720, 640)
        assertEquals(0.5f, transform.scale, 1e-4f)
        assertEquals(0, transform.padX)
        assertEquals(140, transform.padY)

        // Row 0: person horizontal box in 640x640 letterbox coords -> [100, 300, 340, 400], conf=0.82, cls=0
        // Row 1: non-person class (cls=2) -> ignored
        // Row 2: low confidence person (0.15) -> ignored
        val raw = floatArrayOf(
            100f, 300f, 340f, 400f, 0.82f, 0f,
            50f, 150f, 200f, 350f, 0.95f, 2f,
            10f, 150f, 90f, 250f, 0.15f, 0f,
        )
        val detections = YoloOnnxParser.parseDetections(
            flatOutput = raw,
            shape = longArrayOf(1, 3, 6),
            transform = transform,
            confThreshold = 0.30f,
        )

        assertEquals(1, detections.size)
        val det = detections[0]
        // x: [100..340] / 0.5 = [200..680] (width 480)
        // y: ([300..400] - 140) / 0.5 = [320..520] (height 200)
        assertEquals(200f, det.x1, 0.5f)
        assertEquals(320f, det.y1, 0.5f)
        assertEquals(680f, det.x2, 0.5f)
        assertEquals(520f, det.y2, 0.5f)
        assertEquals(2.4f, det.aspectRatio, 0.05f)
        assertTrue(YoloOnnxParser.hasHorizontalPerson(detections, aspectRatioThreshold = 1.15f))
    }

    @Test
    fun parsesNormalizedEndToEndCoordinates() {
        val transform = YoloOnnxParser.computeLetterboxTransform(640, 640, 640)
        val raw = floatArrayOf(
            0.1f, 0.2f, 0.5f, 0.4f, 0.75f, 0f,
        )
        val detections = YoloOnnxParser.parseDetections(
            flatOutput = raw,
            shape = longArrayOf(1, 1, 6),
            transform = transform,
            confThreshold = 0.30f,
        )
        assertEquals(1, detections.size)
        assertEquals(64f, detections[0].x1, 0.5f)
        assertEquals(128f, detections[0].y1, 0.5f)
        assertEquals(320f, detections[0].x2, 0.5f)
        assertEquals(256f, detections[0].y2, 0.5f)
    }

    @Test
    fun parsesRawAnchorOutputAndAppliesNms() {
        val transform = YoloOnnxParser.computeLetterboxTransform(640, 640, 640)
        // Shape [1, 6, 10] (4 box attrs + 2 class scores, 10 anchors; cols > rows like real 84x8400 YOLOv8/11)
        // Anchor 0 & Anchor 1 overlap heavily (IoU > 0.45); Anchor 2 is separate upright person
        val rows = 6
        val cols = 10
        val data = FloatArray(rows * cols)
        fun set(attr: Int, anchor: Int, v: Float) {
            data[attr * cols + anchor] = v
        }
        // Anchor 0: cx=200, cy=200, w=100, h=200, personScore=0.90
        set(0, 0, 200f); set(1, 0, 200f); set(2, 0, 100f); set(3, 0, 200f); set(4, 0, 0.90f)
        // Anchor 1: cx=205, cy=202, w=100, h=200, personScore=0.70 (should be suppressed by NMS)
        set(0, 1, 205f); set(1, 1, 202f); set(2, 1, 100f); set(3, 1, 200f); set(4, 1, 0.70f)
        // Anchor 2: cx=500, cy=300, w=80, h=180, personScore=0.65 (kept)
        set(0, 2, 500f); set(1, 2, 300f); set(2, 2, 80f); set(3, 2, 180f); set(4, 2, 0.65f)
        // Anchor 3: non-person class dominates (cls1=0.95 > person=0.40) -> ignored
        set(0, 3, 100f); set(1, 3, 100f); set(2, 3, 90f); set(3, 3, 90f); set(4, 3, 0.40f); set(5, 3, 0.95f)

        val detections = YoloOnnxParser.parseDetections(
            flatOutput = data,
            shape = longArrayOf(1, 6, 10),
            transform = transform,
            confThreshold = 0.30f,
            iouThreshold = 0.45f,
        )
        assertEquals(2, detections.size)
        assertEquals(0.90f, detections[0].confidence, 1e-4f)
        assertEquals(0.65f, detections[1].confidence, 1e-4f)
        // Both are upright (width < height)
        assertFalse(YoloOnnxParser.hasHorizontalPerson(detections, aspectRatioThreshold = 1.15f))
    }

    @Test
    fun aspectRatioBoundaryCheck() {
        val upright = listOf(PersonDetection(0f, 0f, 115f, 100f, 0.8f)) // AR == 1.15 (not strictly >)
        val fallen = listOf(PersonDetection(0f, 0f, 116f, 100f, 0.8f)) // AR == 1.16 (> 1.15)
        assertFalse(YoloOnnxParser.hasHorizontalPerson(upright, 1.15f, 0.30f))
        assertTrue(YoloOnnxParser.hasHorizontalPerson(fallen, 1.15f, 0.30f))
    }

    @Test
    fun suppressesCloseUpHeadAndShouldersCroppedAtBottomEdge() {
        // Person sitting close to front camera: width=320/480 (67%), cropped at y2=635/640, AR=1.45
        val closeUpBust = listOf(PersonDetection(80f, 415f, 400f, 635f, confidence = 0.85f))
        assertFalse(
            YoloOnnxParser.hasHorizontalPerson(
                detections = closeUpBust,
                aspectRatioThreshold = 1.30f,
                confThreshold = 0.30f,
                frameWidth = 480,
                frameHeight = 640,
            ),
        )

        // True flat floor fall at bottom edge (AR=2.40 >= 1.30 + 0.55) must STILL trigger!
        val flatFloorFall = listOf(PersonDetection(40f, 490f, 424f, 638f, confidence = 0.85f))
        assertTrue(
            YoloOnnxParser.hasHorizontalPerson(
                detections = flatFloorFall,
                aspectRatioThreshold = 1.30f,
                confThreshold = 0.30f,
                frameWidth = 480,
                frameHeight = 640,
            ),
        )

        // Normal full-frame distant fall not cropped at bottom edge (AR=1.50) must trigger
        val distantFall = listOf(PersonDetection(120f, 350f, 300f, 470f, confidence = 0.85f))
        assertTrue(
            YoloOnnxParser.hasHorizontalPerson(
                detections = distantFall,
                aspectRatioThreshold = 1.30f,
                confThreshold = 0.30f,
                frameWidth = 480,
                frameHeight = 640,
            ),
        )
    }

    @Test
    fun parsesYolo26PoseEndToEnd57PixelAndUnletterboxesAll17Keypoints() {
        // 1280x720 -> scale=0.5, padX=0, padY=140
        val transform = YoloOnnxParser.computeLetterboxTransform(1280, 720, 640)
        val raw = FloatArray(2 * 57)
        // Row 0: person box [100, 200, 300, 440], score=0.88, cls=0
        raw[0] = 100f; raw[1] = 200f; raw[2] = 300f; raw[3] = 440f; raw[4] = 0.88f; raw[5] = 0f
        for (k in 0 until 17) {
            raw[6 + k * 3] = 120f + k * 5f
            raw[6 + k * 3 + 1] = 210f + k * 10f
            raw[6 + k * 3 + 2] = 0.90f
        }
        // Row 1: non-person class (cls=1) -> ignored
        raw[57 + 0] = 50f; raw[57 + 1] = 50f; raw[57 + 2] = 150f; raw[57 + 3] = 150f; raw[57 + 4] = 0.99f; raw[57 + 5] = 1f

        val detections = YoloOnnxParser.parseDetections(
            flatOutput = raw,
            shape = longArrayOf(1, 2, 57),
            transform = transform,
            confThreshold = 0.30f,
        )
        assertEquals(1, detections.size)
        val det = detections[0]
        assertTrue(det.hasPose())
        assertEquals(17, det.keypoints.size)
        assertEquals(200f, det.x1, 0.5f)
        assertEquals(120f, det.y1, 0.5f) // (200 - 140) / 0.5
        assertEquals(600f, det.x2, 0.5f)
        assertEquals(600f, det.y2, 0.5f) // (440 - 140) / 0.5
        // Keypoint 0: (120, 210) -> (240, 140)
        assertEquals(240f, det.keypoints[0].x, 0.5f)
        assertEquals(140f, det.keypoints[0].y, 0.5f)
        assertEquals(0.90f, det.keypoints[0].confidence, 1e-4f)
    }

    @Test
    fun parsesYolo26PoseEndToEnd57NormalizedCoordinates() {
        val transform = YoloOnnxParser.computeLetterboxTransform(640, 640, 640)
        val raw = FloatArray(57)
        raw[0] = 0.25f; raw[1] = 0.25f; raw[2] = 0.75f; raw[3] = 0.75f; raw[4] = 0.91f; raw[5] = 0f
        for (k in 0 until 17) {
            raw[6 + k * 3] = 0.5f
            raw[6 + k * 3 + 1] = 0.4f
            raw[6 + k * 3 + 2] = 0.8f
        }
        val detections = YoloOnnxParser.parseDetections(
            flatOutput = raw,
            shape = longArrayOf(1, 1, 57),
            transform = transform,
            confThreshold = 0.30f,
        )
        assertEquals(1, detections.size)
        assertEquals(160f, detections[0].x1, 0.5f)
        assertEquals(480f, detections[0].x2, 0.5f)
        assertEquals(320f, detections[0].keypoints[0].x, 0.5f)
        assertEquals(256f, detections[0].keypoints[0].y, 0.5f)
        assertEquals(0.8f, detections[0].keypoints[0].confidence, 1e-4f)
    }

    @Test
    fun restoresKeypointConfidenceDividedByInputSizeInOnnxCommunityExport() {
        // onnx-community/yolo26n-pose-ONNX divides all 51 keypoint values (x, y, AND conf) by 640.0
        val transform = YoloOnnxParser.computeLetterboxTransform(640, 480, 640)
        val raw = FloatArray(57)
        raw[0] = 0.20f; raw[1] = 0.20f; raw[2] = 0.70f; raw[3] = 0.80f; raw[4] = 0.90f; raw[5] = 0f
        for (k in 0 until 17) {
            raw[6 + k * 3] = 0.45f
            raw[6 + k * 3 + 1] = 0.40f
            raw[6 + k * 3 + 2] = 0.92f / 640.0f // 0.0014375
        }
        val detections = YoloOnnxParser.parseDetections(
            flatOutput = raw,
            shape = longArrayOf(1, 1, 57),
            transform = transform,
            confThreshold = 0.25f,
        )
        assertEquals(1, detections.size)
        assertTrue(detections[0].hasPose())
        assertEquals(0.92f, detections[0].keypoints[0].confidence, 1e-3f)
        assertEquals(17, detections[0].keypoints.count { it.confidence >= 0.35f })
    }

    @Test
    fun parsesRawAnchorPose56xNWithNms() {
        val transform = YoloOnnxParser.computeLetterboxTransform(640, 640, 640)
        val rows = 56
        val cols = 60 // cols > rows triggers transposed channels-first [56, 60]
        val data = FloatArray(rows * cols)
        fun set(attr: Int, anchor: Int, v: Float) { data[attr * cols + anchor] = v }

        // Anchor 0 (high score) and Anchor 1 (overlapping, lower score)
        set(0, 0, 200f); set(1, 0, 300f); set(2, 0, 100f); set(3, 0, 220f); set(4, 0, 0.88f)
        set(0, 1, 202f); set(1, 1, 301f); set(2, 1, 100f); set(3, 1, 220f); set(4, 1, 0.60f)
        for (k in 0 until 17) {
            set(5 + k * 3, 0, 200f)
            set(5 + k * 3 + 1, 0, 220f + k * 8f)
            set(5 + k * 3 + 2, 0, 0.85f)
        }
        val detections = YoloOnnxParser.parseDetections(
            flatOutput = data,
            shape = longArrayOf(1, rows.toLong(), cols.toLong()),
            transform = transform,
            confThreshold = 0.30f,
            iouThreshold = 0.45f,
        )
        assertEquals(1, detections.size)
        assertTrue(detections[0].hasPose())
        assertEquals(0.88f, detections[0].confidence, 1e-4f)
        assertEquals(200f, detections[0].keypoints[0].x, 0.5f)
        assertEquals(220f, detections[0].keypoints[0].y, 0.5f)
    }
}
