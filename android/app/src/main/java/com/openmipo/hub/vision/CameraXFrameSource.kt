package com.openmipo.hub.vision

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Size
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.openmipo.hub.core.CameraLensFacing
import com.openmipo.hub.core.FrameDiffGate
import com.openmipo.hub.core.OrientationMapper
import com.openmipo.hub.util.MipoLog
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Built-in phone/tablet camera frame source powered by CameraX (throttled YUV_420_888).
 *
 * Hot-path discipline:
 * - When [frameDiffGate] is provided, checks a zero-allocation 64x36 Y-plane motion gate BEFORE
 *   decoding YUV->RGB or rotating Bitmaps so static rooms do near-zero CPU/GC work.
 * - Rotates active frames via `imageProxy.imageInfo.rotationDegrees` before ONNX inference.
 */
class CameraXFrameSource(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val lensFacing: CameraLensFacing = CameraLensFacing.BACK,
    private val surfaceProvider: Preview.SurfaceProvider? = null,
    private val targetResolution: Size = DEFAULT_TARGET_RESOLUTION,
    private val frameDiffGate: FrameDiffGate? = null,
    private val shouldForceInference: (() -> Boolean)? = null,
    private val onFrameSkippedByDiff: (() -> Unit)? = null,
    private val onOrientationChanged: ((Int) -> Unit)? = null,
) : VideoFrameSource {

    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)

    private val running = AtomicBoolean(false)
    private val minFrameIntervalMs = AtomicLong(500L)
    private val lastFrameDeliveredAtMs = AtomicLong(0L)
    private val reusableLumaGrid = ByteArray(YuvFrameProcessor.LUMA_GRID_W * YuvFrameProcessor.LUMA_GRID_H)

    @Volatile
    private var analyzerExecutor: ExecutorService? = null

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var activeImageAnalysis: ImageAnalysis? = null

    @Volatile
    private var currentSurfaceRotation: Int = Surface.ROTATION_0

    private var orientationListener: OrientationEventListener? = null

    @Volatile
    private var activeLensFacing: CameraLensFacing = lensFacing

    fun isUsingFrontCamera(): Boolean = activeLensFacing == CameraLensFacing.FRONT

    override fun start(
        minFrameIntervalMs: Long,
        onFrame: (CapturedFrame) -> Unit,
        onStatus: (statusMessage: String, transportLabel: String) -> Unit,
        onError: (errorMessage: String) -> Unit,
    ) {
        this.minFrameIntervalMs.set(minFrameIntervalMs.coerceAtLeast(100L))
        this.lastFrameDeliveredAtMs.set(0L)
        this.running.set(true)

        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "openmipo-camerax-analyzer").apply { isDaemon = true }
        }
        analyzerExecutor?.shutdown()
        analyzerExecutor = executor

        val transportLabel = if (lensFacing == CameraLensFacing.FRONT) "CAM_FRONT" else "CAM_BACK"
        onStatus("Starting built-in camera...", transportLabel)

        val providerFuture = try {
            ProcessCameraProvider.getInstance(appContext)
        } catch (e: Exception) {
            running.set(false)
            executor.shutdown()
            onError("Camera provider unavailable: ${e.message ?: e.javaClass.simpleName}")
            return
        }

        providerFuture.addListener(
            {
                if (!running.get()) {
                    return@addListener
                }
                try {
                    val provider = providerFuture.get()
                    cameraProvider = provider

                    val selector = resolveCameraSelector(provider, lensFacing)
                    val resolvedLabel = if (activeLensFacing == CameraLensFacing.FRONT) "CAM_FRONT" else "CAM_BACK"

                    val resolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                targetResolution,
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build()

                    val initialRotation = resolveInitialDisplayRotation()
                    currentSurfaceRotation = initialRotation

                    val imageAnalysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .setTargetRotation(initialRotation)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build()
                    activeImageAnalysis = imageAnalysis
                    startOrientationListener()

                    imageAnalysis.setAnalyzer(executor) { imageProxy ->
                        try {
                            if (!running.get()) return@setAnalyzer
                            val nowElapsed = SystemClock.elapsedRealtime()
                            val last = lastFrameDeliveredAtMs.get()
                            if (nowElapsed - last < this.minFrameIntervalMs.get()) {
                                return@setAnalyzer
                            }
                            lastFrameDeliveredAtMs.set(nowElapsed)

                            // Luma-first static-room gate BEFORE YUV->RGB decode or Bitmap rotation
                            val gate = frameDiffGate
                            if (gate != null) {
                                val yPlane = imageProxy.planes[0]
                                val luma = YuvFrameProcessor.extractLumaSampleFromYPlane(
                                    yPlaneBuf = yPlane.buffer,
                                    srcW = imageProxy.width,
                                    srcH = imageProxy.height,
                                    yRowStride = yPlane.rowStride,
                                    yPixelStride = yPlane.pixelStride,
                                    outGrid = reusableLumaGrid,
                                )
                                val forceRun = shouldForceInference?.invoke() ?: false
                                if (!gate.shouldRunInference(luma, nowElapsed / 1000.0, forceRun = forceRun)) {
                                    onFrameSkippedByDiff?.invoke()
                                    return@setAnalyzer
                                }
                            }

                            val frame = YuvFrameProcessor.imageProxyToCapturedFrame(
                                imageProxy = imageProxy,
                                timestampMs = System.currentTimeMillis(),
                            )
                            onFrame(frame)
                        } catch (e: Exception) {
                            onError("Camera frame error: ${e.javaClass.simpleName}")
                        } finally {
                            imageProxy.close()
                        }
                    }

                    provider.unbindAll()
                    val previewProvider = surfaceProvider
                    if (previewProvider != null) {
                        val preview = Preview.Builder()
                            .setResolutionSelector(resolutionSelector)
                            .build()
                        preview.surfaceProvider = previewProvider
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, imageAnalysis)
                    } else {
                        provider.bindToLifecycle(lifecycleOwner, selector, imageAnalysis)
                    }

                    val lensWord = if (activeLensFacing == CameraLensFacing.FRONT) "Front" else "Back"
                    val resText = "${targetResolution.width}x${targetResolution.height}"
                    val rotDesc = OrientationMapper.describeRotation(initialRotation)
                    MipoLog.i("CameraX bound: lens=$lensWord, target=$resText, rot=$rotDesc, lumaPreGate=${frameDiffGate != null}")
                    onStatus("Built-in Camera Live ($lensWord, $resText)", resolvedLabel)
                } catch (e: Exception) {
                    onError("Camera bind failed: ${e.message ?: e.javaClass.simpleName}")
                }
            },
            mainExecutor,
        )
    }

    override fun updateFrameInterval(minFrameIntervalMs: Long) {
        this.minFrameIntervalMs.set(minFrameIntervalMs.coerceAtLeast(100L))
    }

    override fun stop() {
        running.set(false)
        stopOrientationListener()
        activeImageAnalysis = null
        val provider = cameraProvider
        cameraProvider = null
        mainExecutor.execute {
            try {
                provider?.unbindAll()
            } catch (_: Exception) {
                // Best-effort cleanup
            }
        }
        val exec = analyzerExecutor
        analyzerExecutor = null
        exec?.shutdown()
    }

    private fun resolveInitialDisplayRotation(): Int = try {
        val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    } catch (_: Exception) {
        Surface.ROTATION_0
    }

    private fun startOrientationListener() {
        stopOrientationListener()
        val listener = object : OrientationEventListener(appContext) {
            override fun onOrientationChanged(orientation: Int) {
                if (!running.get()) return
                val next = OrientationMapper.resolve(orientation, currentSurfaceRotation)
                if (next != currentSurfaceRotation) {
                    currentSurfaceRotation = next
                    activeImageAnalysis?.targetRotation = next
                    MipoLog.i(
                        "CameraX physical orientation -> ${OrientationMapper.describeRotation(next)} (raw=${orientation}°)",
                    )
                    onOrientationChanged?.invoke(next)
                }
            }
        }
        if (listener.canDetectOrientation()) {
            listener.enable()
            orientationListener = listener
            MipoLog.d("CameraX OrientationEventListener enabled (initial=${OrientationMapper.describeRotation(currentSurfaceRotation)})")
        } else {
            MipoLog.w("CameraX OrientationEventListener unavailable on this device.")
        }
    }

    private fun stopOrientationListener() {
        try {
            orientationListener?.disable()
        } catch (_: Exception) {
        }
        orientationListener = null
    }

    private fun resolveCameraSelector(
        provider: ProcessCameraProvider,
        preferred: CameraLensFacing,
    ): CameraSelector {
        val preferredSelector = if (preferred == CameraLensFacing.FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        if (provider.hasCamera(preferredSelector)) {
            activeLensFacing = preferred
            return preferredSelector
        }

        val fallback = if (preferred == CameraLensFacing.FRONT) {
            CameraLensFacing.BACK
        } else {
            CameraLensFacing.FRONT
        }
        val fallbackSelector = if (fallback == CameraLensFacing.FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        if (provider.hasCamera(fallbackSelector)) {
            activeLensFacing = fallback
            return fallbackSelector
        }

        throw IllegalStateException("No camera found on this device")
    }

    companion object {
        private const val TAG = "OpenMipo"
        private val DEFAULT_TARGET_RESOLUTION = Size(640, 480)
    }
}
