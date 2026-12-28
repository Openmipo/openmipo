package com.openmipo.hub.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.openmipo.hub.core.DwellTracker
import com.openmipo.hub.core.MipoRulesConfig
import com.openmipo.hub.core.MultiCueFallDetector
import com.openmipo.hub.core.ScreeningConfig
import java.io.IOException
import java.util.Locale

data class OfflineTestResult(
    val summary: String,
    val annotatedPreview: Bitmap?,
    val framesProcessed: Int,
    val horizontalFrames: Int,
    val maxDwellSeconds: Double,
    val averageInferenceMs: Long,
    val wouldTriggerUpload: Boolean,
)

/**
 * Runs local photo or video files through the exact same ONNX + DwellTracker screening pipeline
 * for camera-free verification (mirroring `edge/python/app.py --test-image` and `--test-video`).
 */
object OfflineMediaTester {

    fun testImageUri(
        context: Context,
        uri: Uri,
        detector: OnnxPersonDetector,
        config: ScreeningConfig,
        rules: MipoRulesConfig = MipoRulesConfig(),
    ): OfflineTestResult {
        val bitmap = decodeSampledBitmap(context, uri, MAX_GALLERY_DIMENSION)
            ?: throw IOException("Unable to decode selected image")

        return try {
            val outcome = detector.detect(bitmap, config.confThreshold)
            val multiCue = MultiCueFallDetector(rules)
            val cueOutcome = multiCue.evaluate(
                detections = outcome.detections,
                aspectRatioThreshold = config.aspectRatioThreshold,
                confThreshold = config.confThreshold,
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
            )
            val preview = YuvFrameProcessor.drawDetectionsOverlay(
                source = bitmap,
                detections = outcome.detections,
                fallCandidates = cueOutcome.candidateDetections.toSet(),
                cueReason = cueOutcome.reason,
                keypointConfThreshold = rules.model.keypointConfThreshold,
            )
            val summary = "Image test: ${outcome.detections.size} person(s), " +
                "candidate=${if (cueOutcome.isFallCandidate) cueOutcome.reason.name else "NO"}, " +
                "inference=${outcome.inferenceMs}ms"
            OfflineTestResult(
                summary = summary,
                annotatedPreview = preview,
                framesProcessed = 1,
                horizontalFrames = if (cueOutcome.isFallCandidate) 1 else 0,
                maxDwellSeconds = 0.0,
                averageInferenceMs = outcome.inferenceMs,
                wouldTriggerUpload = cueOutcome.isFallCandidate,
            )
        } finally {
            bitmap.recycle()
        }
    }

    fun testVideoUri(
        context: Context,
        uri: Uri,
        detector: OnnxPersonDetector,
        config: ScreeningConfig,
        maxSampledFrames: Int = 30,
        rules: MipoRulesConfig = MipoRulesConfig(),
    ): OfflineTestResult {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (durationMs <= 0L) {
                throw IOException("Unable to read video duration")
            }

            val stepMs = maxOf(500L, durationMs / maxSampledFrames.coerceAtLeast(1))
            val multiCue = MultiCueFallDetector(rules)
            val tracker = DwellTracker(graceSeconds = config.dwellGraceSeconds)
            var framesProcessed = 0
            var horizontalFrames = 0
            var maxDwell = 0.0
            var totalInferMs = 0L
            var previewBitmap: Bitmap? = null

            var tMs = 0L
            while (tMs <= durationMs && framesProcessed < maxSampledFrames) {
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        tMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        MAX_VIDEO_DIMENSION,
                        MAX_VIDEO_DIMENSION,
                    )
                } else {
                    retriever.getFrameAtTime(
                        tMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                    )
                }
                if (frame != null) {
                    try {
                        val outcome = detector.detect(frame, config.confThreshold)
                        totalInferMs += outcome.inferenceMs
                        framesProcessed++

                        val nowSec = tMs / 1000.0
                        val cueOutcome = multiCue.evaluate(
                            detections = outcome.detections,
                            aspectRatioThreshold = config.aspectRatioThreshold,
                            confThreshold = config.confThreshold,
                            frameWidth = frame.width,
                            frameHeight = frame.height,
                            nowSeconds = nowSec,
                        )
                        if (cueOutcome.isFallCandidate) {
                            horizontalFrames++
                        }
                        val dwell = tracker.update(cueOutcome.isFallCandidate, nowSec)
                        if (dwell > maxDwell) {
                            maxDwell = dwell
                        }

                        if (previewBitmap == null || cueOutcome.isFallCandidate) {
                            previewBitmap?.recycle()
                            previewBitmap = YuvFrameProcessor.drawDetectionsOverlay(
                                source = frame,
                                detections = outcome.detections,
                                fallCandidates = cueOutcome.candidateDetections.toSet(),
                                cueReason = cueOutcome.reason,
                                keypointConfThreshold = rules.model.keypointConfThreshold,
                            )
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                tMs += stepMs
            }

            val avgMs = if (framesProcessed > 0) totalInferMs / framesProcessed else 0L
            val wouldTrigger = maxDwell >= config.dwellSeconds
            val summary = String.format(
                Locale.US,
                "Video test: %d frames, %d horizontal, maxDwell=%.1fs (threshold=%.1fs), avg=%dms -> %s",
                framesProcessed,
                horizontalFrames,
                maxDwell,
                config.dwellSeconds,
                avgMs,
                if (wouldTrigger) "WOULD TRIGGER" else "NO TRIGGER",
            )

            return OfflineTestResult(
                summary = summary,
                annotatedPreview = previewBitmap,
                framesProcessed = framesProcessed,
                horizontalFrames = horizontalFrames,
                maxDwellSeconds = maxDwell,
                averageInferenceMs = avgMs,
                wouldTriggerUpload = wouldTrigger,
            )
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // ignore
            }
        }
    }

    private const val MAX_GALLERY_DIMENSION = 1920
    private const val MAX_VIDEO_DIMENSION = 960

    private fun decodeSampledBitmap(
        context: Context,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        val outW = boundsOpts.outWidth
        val outH = boundsOpts.outHeight
        if (outW <= 0 || outH <= 0) return null

        var sampleSize = 1
        while ((outW / sampleSize) > maxDimension || (outH / sampleSize) > maxDimension) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        }
    }
}
