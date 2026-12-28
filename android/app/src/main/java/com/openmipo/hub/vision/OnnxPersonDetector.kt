package com.openmipo.hub.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.ScreeningConfig
import com.openmipo.hub.core.VisionModelSpec
import com.openmipo.hub.core.YoloOnnxParser
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

enum class InferenceBackend(val label: String) {
    XNNPACK("ONNX (XNNPACK)"),
    CPU_FALLBACK("ONNX (CPU Fallback)"),
}

data class DetectionOutcome(
    val detections: List<PersonDetection>,
    val inferenceMs: Long,
)

data class SelfTestResult(
    val averageMs: Long,
    val backend: InferenceBackend,
    val runs: Int,
)

/**
 * ONNX Runtime Android wrapper for YOLO26n-pose (17-keypoint NMS-free pose estimation),
 * with full backwards compatibility for legacy YOLOv10n detection and YOLO11n-pose models.
 *
 * Performance & truthfulness guarantees:
 * - Explicitly registers `addXnnpack(...)` (with `setIntraOpNumThreads(1)` to prevent thread
 *   oversubscription) and falls back to multi-thread default CPU only on runtime error.
 * - Reports exact verified [backend] / [backendLabel] and logs model input/output tensor shapes once.
 * - Reuses pre-allocated letterbox Bitmap, pixel IntArray, NCHW FloatArray, and output buffer
 *   across frames to prevent Large Object Space GC storms.
 */
class OnnxPersonDetector(
    modelFile: File,
    private val modelSpec: VisionModelSpec = VisionModelSpec(),
    @Suppress("UNUSED_PARAMETER") requestNnapi: Boolean = false,
) : Closeable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    val backend: InferenceBackend
    val backendLabel: String get() = backend.label
    val modelId: String get() = modelSpec.id

    // Reusable per-instance scratch buffers (guarded by @Synchronized on detect/close)
    private val inputSize = modelSpec.inputSize
    private val pixelCount = inputSize * inputSize
    private val inputShape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
    private val pixelBuffer = IntArray(pixelCount)
    private val nchwBuffer = FloatArray(3 * pixelCount)
    private val nchwFloatBuffer: FloatBuffer = FloatBuffer.wrap(nchwBuffer)
    private val letterboxBitmap: Bitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    private val letterboxCanvas = Canvas(letterboxBitmap)
    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var outputFlatBuffer = FloatArray(0)
    private val loggedOutputShape = AtomicBoolean(false)
    private val loggedFirstPose = AtomicBoolean(false)
    private var lastZeroPoseWarnMs = 0L
    private var closed = false

    init {
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        val availableProviders = try {
            OrtEnvironment.getAvailableProviders().joinToString(",")
        } catch (_: Throwable) {
            "unknown"
        }
        Log.i(TAG, "ONNX available providers: [$availableProviders], target threads=$threads, model=${modelFile.name} (${modelSpec.id})")

        val (createdSession, resolvedBackend) = createSession(modelFile, threads)
        session = createdSession
        backend = resolvedBackend
        inputName = session.inputNames.first()
        val inputMeta = runCatching { session.inputInfo[inputName]?.info?.toString() ?: "unknown" }.getOrDefault("unknown")
        Log.i(TAG, "ONNX session ready: model=${modelSpec.id}, backend=${backend.label}, input=$inputName ($inputMeta)")
    }

    @Synchronized
    fun detect(
        bitmap: Bitmap,
        confThreshold: Float = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
    ): DetectionOutcome {
        if (closed) {
            return DetectionOutcome(detections = emptyList(), inferenceMs = 0L)
        }
        val t0 = SystemClock.elapsedRealtime()
        val transform = YuvFrameProcessor.bitmapToLetterboxNchwInto(
            bitmap = bitmap,
            inputSize = inputSize,
            letterboxBitmap = letterboxBitmap,
            letterboxCanvas = letterboxCanvas,
            filterPaint = filterPaint,
            pixelBuffer = pixelBuffer,
            nchwOut = nchwBuffer,
        )

        nchwFloatBuffer.rewind()
        val detections = OnnxTensor.createTensor(env, nchwFloatBuffer, inputShape).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val outShape = outTensor.info.shape
                if (loggedOutputShape.compareAndSet(false, true)) {
                    Log.i(
                        TAG,
                        "ONNX first output: model=${modelSpec.id}, shape=${outShape.contentToString()}, type=${outTensor.info.type}",
                    )
                }
                val fb = outTensor.floatBuffer
                val needed = fb.remaining()
                if (outputFlatBuffer.size < needed) {
                    outputFlatBuffer = FloatArray(needed)
                }
                fb.get(outputFlatBuffer, 0, needed)
                val parsed = YoloOnnxParser.parseDetections(
                    flatOutput = outputFlatBuffer,
                    shape = outShape,
                    transform = transform,
                    confThreshold = confThreshold,
                    iouThreshold = modelSpec.iouThreshold,
                    personClassId = modelSpec.personClassId,
                    keypointConfThreshold = modelSpec.keypointConfThreshold,
                )
                val firstPoseDet = parsed.firstOrNull { it.hasPose() }
                if (firstPoseDet != null) {
                    val visibleCount = firstPoseDet.keypoints.count { it.confidence >= modelSpec.keypointConfThreshold }
                    val maxKpC = firstPoseDet.keypoints.maxOfOrNull { it.confidence } ?: 0f
                    if (loggedFirstPose.compareAndSet(false, true)) {
                        val nose = firstPoseDet.keypoints[0]
                        Log.i(
                            TAG,
                            String.format(
                                java.util.Locale.US,
                                "ONNX first pose: model=%s conf=%.2f visibleKps=%d/17 maxKpConf=%.2f nose=(%.0f,%.0f,%.2f)",
                                modelSpec.id,
                                firstPoseDet.confidence,
                                visibleCount,
                                maxKpC,
                                nose.x,
                                nose.y,
                                nose.confidence,
                            ),
                        )
                    }
                    // Fail-Loud: warn immediately if a pose model detects a confident person with 0 visible keypoints
                    if (visibleCount == 0 && firstPoseDet.confidence >= 0.50f) {
                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs - lastZeroPoseWarnMs >= 30_000L) {
                            lastZeroPoseWarnMs = nowMs
                            Log.w(
                                TAG,
                                String.format(
                                    java.util.Locale.US,
                                    "Pose anomaly: model=%s detected person conf=%.2f but 0/17 visible keypoints (maxKpConf=%.4f, thresh=%.2f)!",
                                    modelSpec.id,
                                    firstPoseDet.confidence,
                                    maxKpC,
                                    modelSpec.keypointConfThreshold,
                                ),
                            )
                        }
                    }
                }
                parsed
            }
        }

        val elapsedMs = SystemClock.elapsedRealtime() - t0
        return DetectionOutcome(detections = detections, inferenceMs = elapsedMs)
    }

    fun runSelfTest(runs: Int = 4): SelfTestResult {
        val blank = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        blank.eraseColor(Color.rgb(114, 114, 114))
        return try {
            // 1 warmup pass
            detect(blank)
            var totalMs = 0L
            val count = runs.coerceAtLeast(1)
            for (i in 0 until count) {
                totalMs += detect(blank).inferenceMs
            }
            val avgMs = totalMs / count
            Log.i(TAG, "Self-test benchmark: model=${modelSpec.id}, backend=${backend.label}, runs=$count, avg=${avgMs}ms")
            SelfTestResult(
                averageMs = avgMs,
                backend = backend,
                runs = count,
            )
        } finally {
            blank.recycle()
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            session.close()
        } catch (_: Exception) {
            // Best-effort cleanup
        }
        try {
            if (!letterboxBitmap.isRecycled) {
                letterboxBitmap.recycle()
            }
        } catch (_: Exception) {
            // Best-effort cleanup
        }
    }

    private fun createSession(
        modelFile: File,
        threads: Int,
    ): Pair<OrtSession, InferenceBackend> {
        try {
            val xnnpackOpts = OrtSession.SessionOptions().apply {
                // Avoid oversubscription: let XNNPACK manage its own intra-op pool
                setIntraOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
            }
            return env.createSession(modelFile.absolutePath, xnnpackOpts) to InferenceBackend.XNNPACK
        } catch (t: Throwable) {
            Log.w(TAG, "XNNPACK unavailable (${t.javaClass.simpleName}: ${t.message}); falling back to CPU.")
        }

        val cpuOpts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        return env.createSession(modelFile.absolutePath, cpuOpts) to InferenceBackend.CPU_FALLBACK
    }

    companion object {
        private const val TAG = "OpenMipo"
    }
}
