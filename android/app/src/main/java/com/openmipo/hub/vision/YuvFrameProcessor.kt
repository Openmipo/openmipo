package com.openmipo.hub.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.Image
import androidx.camera.core.ImageProxy
import com.openmipo.hub.core.CocoPose
import com.openmipo.hub.core.FallCueReason
import com.openmipo.hub.core.LetterboxTransform
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.ScreeningConfig
import com.openmipo.hub.core.VisionModelSpec
import com.openmipo.hub.core.YoloOnnxParser
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Stride-safe YUV_420_888 conversion, 640x640 RGB letterbox tensor builder,
 * JPEG encoder, and preview annotation helpers.
 */
object YuvFrameProcessor {
    private const val MAX_DECODED_WIDTH = 960
    const val LUMA_GRID_W = 64
    const val LUMA_GRID_H = 36

    /**
     * Converts a MediaCodec YUV_420_888 [Image] to an upright ARGB_8888 Bitmap (downsampled cleanly
     * if wider than [MAX_DECODED_WIDTH]) plus a tiny 64x36 grayscale sample for [com.openmipo.hub.core.FrameDiffGate].
     * Strictly honors rowStride and pixelStride across all OEM MediaCodec outputs.
     */
    fun yuv420ImageToCapturedFrame(
        image: Image,
        rotationDegrees: Int = 0,
        timestampMs: Long = System.currentTimeMillis(),
    ): CapturedFrame = decodeYuv420PlanesToCapturedFrame(
        srcW = image.width,
        srcH = image.height,
        yPlaneBuf = image.planes[0].buffer,
        yRowStride = image.planes[0].rowStride,
        yPixelStride = image.planes[0].pixelStride,
        uPlaneBuf = image.planes[1].buffer,
        uRowStride = image.planes[1].rowStride,
        uPixelStride = image.planes[1].pixelStride,
        vPlaneBuf = image.planes[2].buffer,
        vRowStride = image.planes[2].rowStride,
        vPixelStride = image.planes[2].pixelStride,
        rotationDegrees = rotationDegrees,
        timestampMs = timestampMs,
    )

    /**
     * Converts a CameraX YUV_420_888 [ImageProxy] to an upright ARGB_8888 Bitmap rotated by
     * `imageProxy.imageInfo.rotationDegrees` so YOLOv10n aspect ratios stay accurate regardless
     * of device mounting orientation.
     */
    fun imageProxyToCapturedFrame(
        imageProxy: ImageProxy,
        timestampMs: Long = System.currentTimeMillis(),
    ): CapturedFrame {
        val planes = imageProxy.planes
        return decodeYuv420PlanesToCapturedFrame(
            srcW = imageProxy.width,
            srcH = imageProxy.height,
            yPlaneBuf = planes[0].buffer,
            yRowStride = planes[0].rowStride,
            yPixelStride = planes[0].pixelStride,
            uPlaneBuf = planes[1].buffer,
            uRowStride = planes[1].rowStride,
            uPixelStride = planes[1].pixelStride,
            vPlaneBuf = planes[2].buffer,
            vRowStride = planes[2].rowStride,
            vPixelStride = planes[2].pixelStride,
            rotationDegrees = imageProxy.imageInfo.rotationDegrees,
            timestampMs = timestampMs,
        )
    }

    private fun decodeYuv420PlanesToCapturedFrame(
        srcW: Int,
        srcH: Int,
        yPlaneBuf: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uPlaneBuf: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vPlaneBuf: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int,
        rotationDegrees: Int,
        timestampMs: Long,
    ): CapturedFrame {
        val yBuf = yPlaneBuf.duplicate().apply { rewind() }
        val uBuf = uPlaneBuf.duplicate().apply { rewind() }
        val vBuf = vPlaneBuf.duplicate().apply { rewind() }

        val yBytes = ByteArray(yBuf.remaining()).also { yBuf.get(it) }
        val uBytes = ByteArray(uBuf.remaining()).also { uBuf.get(it) }
        val vBytes = ByteArray(vBuf.remaining()).also { vBuf.get(it) }

        val scale = if (srcW > MAX_DECODED_WIDTH) MAX_DECODED_WIDTH.toFloat() / srcW.toFloat() else 1f
        val dstW = max(2, (srcW * scale).roundToInt())
        val dstH = max(2, (srcH * scale).roundToInt())

        val pixels = IntArray(dstW * dstH)
        for (dy in 0 until dstH) {
            val sy = min(srcH - 1, (dy * srcH) / dstH)
            val yRowOffset = sy * yRowStride
            val uvRow = sy ushr 1
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride
            val dstRowOffset = dy * dstW

            for (dx in 0 until dstW) {
                val sx = min(srcW - 1, (dx * srcW) / dstW)
                val yIdx = yRowOffset + sx * yPixelStride
                val uvCol = sx ushr 1
                val uIdx = uRowOffset + uvCol * uPixelStride
                val vIdx = vRowOffset + uvCol * vPixelStride

                val yVal = if (yIdx in yBytes.indices) (yBytes[yIdx].toInt() and 0xFF) else 0
                val uVal = (if (uIdx in uBytes.indices) (uBytes[uIdx].toInt() and 0xFF) else 128) - 128
                val vVal = (if (vIdx in vBytes.indices) (vBytes[vIdx].toInt() and 0xFF) else 128) - 128

                // BT.601 integer YUV -> RGB
                val r = clampByte(yVal + ((1436 * vVal) shr 10))
                val g = clampByte(yVal - ((352 * uVal + 731 * vVal) shr 10))
                val b = clampByte(yVal + ((1815 * uVal) shr 10))
                pixels[dstRowOffset + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val unrotated = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        unrotated.setPixels(pixels, 0, dstW, 0, 0, dstW, dstH)

        val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
        val finalBitmap = if (normalizedRotation != 0) {
            val matrix = Matrix().apply { postRotate(normalizedRotation.toFloat()) }
            val rotated = Bitmap.createBitmap(unrotated, 0, 0, unrotated.width, unrotated.height, matrix, true)
            if (rotated !== unrotated) {
                unrotated.recycle()
            }
            rotated
        } else {
            unrotated
        }

        // Extract compact luma grid matching the upright frame orientation
        val lumaSample = if (normalizedRotation == 0) {
            ByteArray(LUMA_GRID_W * LUMA_GRID_H).also { grid ->
                for (gy in 0 until LUMA_GRID_H) {
                    val sy = min(srcH - 1, (gy * srcH) / LUMA_GRID_H)
                    val yRowOffset = sy * yRowStride
                    val gridRow = gy * LUMA_GRID_W
                    for (gx in 0 until LUMA_GRID_W) {
                        val sx = min(srcW - 1, (gx * srcW) / LUMA_GRID_W)
                        val idx = yRowOffset + sx * yPixelStride
                        grid[gridRow + gx] = if (idx in yBytes.indices) yBytes[idx] else 0
                    }
                }
            }
        } else {
            bitmapToLumaSample(finalBitmap)
        }

        return CapturedFrame(
            bitmap = finalBitmap,
            width = finalBitmap.width,
            height = finalBitmap.height,
            lumaSample = lumaSample,
            timestampMs = timestampMs,
        )
    }

    fun bitmapToLumaSample(
        bitmap: Bitmap,
        gridW: Int = LUMA_GRID_W,
        gridH: Int = LUMA_GRID_H,
    ): ByteArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, gridW, gridH, true)
        val pixels = IntArray(gridW * gridH)
        scaled.getPixels(pixels, 0, gridW, 0, 0, gridW, gridH)
        if (scaled !== bitmap) {
            scaled.recycle()
        }
        val out = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            out[i] = (((77 * r + 150 * g + 29 * b) shr 8) and 0xFF).toByte()
        }
        return out
    }

    /**
     * Zero-allocation luma-grid sampler reading directly from a CameraX/MediaCodec Y plane
     * so static rooms can skip full YUV->RGB decoding, bitmap rotation, and ONNX inference.
     */
    fun extractLumaSampleFromYPlane(
        yPlaneBuf: ByteBuffer,
        srcW: Int,
        srcH: Int,
        yRowStride: Int,
        yPixelStride: Int,
        outGrid: ByteArray,
    ): ByteArray {
        val dup = yPlaneBuf.duplicate()
        val basePos = dup.position()
        val limit = dup.limit()
        var outIdx = 0
        for (gy in 0 until LUMA_GRID_H) {
            val sy = min(srcH - 1, (gy * srcH) / LUMA_GRID_H)
            val rowOffset = basePos + sy * yRowStride
            for (gx in 0 until LUMA_GRID_W) {
                val sx = min(srcW - 1, (gx * srcW) / LUMA_GRID_W)
                val idx = rowOffset + sx * yPixelStride
                outGrid[outIdx++] = if (idx in basePos until limit) dup.get(idx) else 0
            }
        }
        return outGrid
    }

    /**
     * Zero-allocation letterbox + planar float32 NCHW tensor writer reusing caller-owned scratch
     * buffers to prevent ~5MB/frame Large Object Space GC churn.
     */
    fun bitmapToLetterboxNchwInto(
        bitmap: Bitmap,
        inputSize: Int,
        letterboxBitmap: Bitmap,
        letterboxCanvas: Canvas,
        filterPaint: Paint,
        pixelBuffer: IntArray,
        nchwOut: FloatArray,
    ): LetterboxTransform {
        val transform = YoloOnnxParser.computeLetterboxTransform(
            srcWidth = bitmap.width,
            srcHeight = bitmap.height,
            inputSize = inputSize,
        )

        val pad = YoloOnnxParser.PAD_GRAY_VALUE
        letterboxCanvas.drawColor(Color.rgb(pad, pad, pad))

        val srcRect = Rect(0, 0, bitmap.width, bitmap.height)
        val dstRect = Rect(
            transform.padX,
            transform.padY,
            transform.padX + transform.resizedWidth,
            transform.padY + transform.resizedHeight,
        )
        letterboxCanvas.drawBitmap(bitmap, srcRect, dstRect, filterPaint)

        val pixelCount = inputSize * inputSize
        letterboxBitmap.getPixels(pixelBuffer, 0, inputSize, 0, 0, inputSize, inputSize)

        val gOffset = pixelCount
        val bOffset = pixelCount * 2
        val inv255 = 1.0f / 255.0f

        for (i in 0 until pixelCount) {
            val px = pixelBuffer[i]
            nchwOut[i] = ((px ushr 16) and 0xFF) * inv255
            nchwOut[gOffset + i] = ((px ushr 8) and 0xFF) * inv255
            nchwOut[bOffset + i] = (px and 0xFF) * inv255
        }

        return transform
    }

    /**
     * Letterboxes [bitmap] onto a square [inputSize]x[inputSize] RGB canvas padded with (114, 114, 114)
     * and exports a planar float32 NCHW tensor normalized to [0, 1].
     */
    fun bitmapToLetterboxNchw(
        bitmap: Bitmap,
        inputSize: Int = ScreeningConfig.MODEL_INPUT_SIZE,
    ): Pair<FloatArray, LetterboxTransform> {
        val transform = YoloOnnxParser.computeLetterboxTransform(
            srcWidth = bitmap.width,
            srcHeight = bitmap.height,
            inputSize = inputSize,
        )

        val canvasBitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val pad = YoloOnnxParser.PAD_GRAY_VALUE
        canvas.drawColor(Color.rgb(pad, pad, pad))

        val srcRect = Rect(0, 0, bitmap.width, bitmap.height)
        val dstRect = Rect(
            transform.padX,
            transform.padY,
            transform.padX + transform.resizedWidth,
            transform.padY + transform.resizedHeight,
        )
        canvas.drawBitmap(bitmap, srcRect, dstRect, Paint(Paint.FILTER_BITMAP_FLAG))

        val pixelCount = inputSize * inputSize
        val pixels = IntArray(pixelCount)
        canvasBitmap.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        canvasBitmap.recycle()

        val nchw = FloatArray(3 * pixelCount)
        val gOffset = pixelCount
        val bOffset = pixelCount * 2
        val inv255 = 1.0f / 255.0f

        for (i in 0 until pixelCount) {
            val px = pixels[i]
            nchw[i] = ((px ushr 16) and 0xFF) * inv255
            nchw[gOffset + i] = ((px ushr 8) and 0xFF) * inv255
            nchw[bOffset + i] = (px and 0xFF) * inv255
        }

        return nchw to transform
    }

    /**
     * Resizes to at most [maxWidth] preserving aspect ratio and compresses to JPEG [quality].
     * Matches edge/python/app.py::encode_jpeg (max_width=640, quality=75).
     */
    fun encodeJpeg(
        bitmap: Bitmap,
        maxWidth: Int = ScreeningConfig.JPEG_MAX_WIDTH,
        quality: Int = ScreeningConfig.JPEG_QUALITY,
    ): ByteArray {
        val target = if (bitmap.width > maxWidth && bitmap.width > 0) {
            val scale = maxWidth.toFloat() / bitmap.width.toFloat()
            val newH = max(1, (bitmap.height * scale).roundToInt())
            Bitmap.createScaledBitmap(bitmap, maxWidth, newH, true)
        } else {
            bitmap
        }

        val baos = ByteArrayOutputStream(24 * 1024)
        target.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), baos)
        if (target !== bitmap) {
            target.recycle()
        }
        return baos.toByteArray()
    }

    /**
     * Draws person bounding boxes and 17-point skeletons onto a mutable copy using the
     * Single Source of Truth results from [com.openmipo.hub.core.MultiCueFallDetector]
     * and [com.openmipo.hub.core.ExclusionZoneFilter] — never re-implements fall heuristics here.
     */
    fun drawDetectionsOverlay(
        source: Bitmap,
        detections: List<PersonDetection>,
        fallCandidates: Set<PersonDetection>,
        cueReason: FallCueReason = FallCueReason.NONE,
        excludedDetections: Set<PersonDetection> = emptySet(),
        keypointConfThreshold: Float = VisionModelSpec.DEFAULT_KEYPOINT_CONF_THRESHOLD,
    ): Bitmap {
        val annotated = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(annotated)
        val strokeWidth = max(2.5f, source.width / 220f)
        val textSize = max(20f, source.width / 26f)

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        val skeletonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = max(2f, strokeWidth * 0.8f)
            color = Color.argb(220, 56, 189, 248)
        }
        val kpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(250, 204, 21)
        }
        val textBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(180, 0, 0, 0)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
        }

        val kpRadius = max(3f, source.width / 180f)
        for (det in detections) {
            val isExcluded = det in excludedDetections
            val isCandidate = !isExcluded && det in fallCandidates
            boxPaint.color = when {
                isExcluded -> Color.rgb(148, 163, 184)
                isCandidate -> Color.rgb(229, 57, 53)
                else -> Color.rgb(67, 160, 71)
            }
            canvas.drawRect(det.x1, det.y1, det.x2, det.y2, boxPaint)

            if (det.hasPose()) {
                for ((aIdx, bIdx) in CocoPose.SKELETON_EDGES) {
                    val a = det.keypoints[aIdx]
                    val b = det.keypoints[bIdx]
                    if (a.confidence >= keypointConfThreshold && b.confidence >= keypointConfThreshold) {
                        canvas.drawLine(a.x, a.y, b.x, b.y, skeletonPaint)
                    }
                }
                for (kp in det.keypoints) {
                    if (kp.confidence >= keypointConfThreshold) {
                        canvas.drawCircle(kp.x, kp.y, kpRadius, kpPaint)
                    }
                }
            }

            val tag = when {
                isExcluded -> "Rest Zone"
                isCandidate -> when (cueReason) {
                    FallCueReason.POSE_TORSO_HORIZONTAL -> "FALL?"
                    FallCueReason.POSE_WALL_SLUMP -> "SLUMP?"
                    FallCueReason.POSE_AXIAL_FALL -> "AXIAL?"
                    FallCueReason.HEIGHT_DROP_SLUMP -> "SLUMP?"
                    FallCueReason.HORIZONTAL_POSTURE -> "HORIZ"
                    FallCueReason.NONE -> "FALL?"
                }
                else -> "Safe"
            }
            val label = if (isExcluded) {
                tag
            } else {
                String.format(Locale.US, "%s %.2f", tag, det.confidence)
            }
            val textW = textPaint.measureText(label)
            val top = max(textSize + 6f, det.y1)
            canvas.drawRect(det.x1, top - textSize - 4f, det.x1 + textW + 12f, top + 4f, textBgPaint)
            canvas.drawText(label, det.x1 + 6f, top - 2f, textPaint)
        }
        return annotated
    }

    private fun clampByte(v: Int): Int = when {
        v < 0 -> 0
        v > 255 -> 255
        else -> v
    }
}
