package com.openmipo.hub.service

import android.content.Context
import android.graphics.Bitmap
import androidx.camera.core.Preview
import androidx.lifecycle.LifecycleOwner
import com.openmipo.hub.core.CameraLensFacing
import com.openmipo.hub.core.DiscoveredLanDevice
import com.openmipo.hub.core.MipoRulesConfig
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.VisionModelSpec
import com.openmipo.hub.storage.RulesConfigRepository
import com.openmipo.hub.vision.CameraXFrameSource
import com.openmipo.hub.vision.LanCameraDiscovery
import com.openmipo.hub.vision.Media3RtspSource
import com.openmipo.hub.vision.OnnxModelManager
import com.openmipo.hub.vision.OnnxPersonDetector
import java.io.Closeable

data class PreviewFrame(
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
)

data class PreviewDetectionResult(
    val detections: List<PersonDetection>,
    val inferenceMs: Long,
)

class PreviewDetectorHandle internal constructor(
    private val delegate: OnnxPersonDetector,
) : Closeable {
    fun detect(bitmap: Bitmap, confThreshold: Float): PreviewDetectionResult {
        val out = delegate.detect(bitmap, confThreshold)
        return PreviewDetectionResult(
            detections = out.detections,
            inferenceMs = out.inferenceMs,
        )
    }

    override fun close() {
        delegate.close()
    }
}

class PreviewStreamHandle internal constructor(
    private val onStop: () -> Unit,
) : Closeable {
    override fun close() {
        onStop()
    }
}

/**
 * Thin vision & discovery facade for Compose preview/test screens so UI components never import
 * `com.openmipo.hub.{vision,storage}.*` directly (enforced by `android_quality_gate.py`).
 */
object PreviewVisionController {

    fun loadRules(context: Context): MipoRulesConfig =
        RulesConfigRepository(context.applicationContext).load()

    suspend fun discoverLanDevices(
        context: Context,
        timeoutMs: Long = 3_800L,
    ): List<DiscoveredLanDevice> =
        LanCameraDiscovery(context.applicationContext).discoverAll(timeoutMs = timeoutMs)

    suspend fun resolveRtspUrl(
        context: Context,
        device: DiscoveredLanDevice,
        username: String,
        password: String,
    ): String =
        LanCameraDiscovery(context.applicationContext).resolveRtspUrl(
            device = device,
            username = username,
            password = password,
        )

    fun loadDetector(
        context: Context,
        modelSpec: VisionModelSpec,
        onProgress: (String) -> Unit = {},
    ): PreviewDetectorHandle {
        val appCtx = context.applicationContext
        val modelFile = OnnxModelManager(appCtx, modelSpec).ensureModelReady(onProgress)
        val detector = OnnxPersonDetector(
            modelFile = modelFile,
            modelSpec = modelSpec,
            requestNnapi = false,
        )
        return PreviewDetectorHandle(detector)
    }

    fun startRtspStream(
        context: Context,
        rtspUrl: String,
        minFrameIntervalMs: Long,
        sourceId: String = "",
        onFrame: (PreviewFrame) -> Unit,
        onStatus: (String, String) -> Unit,
        onError: (String) -> Unit,
    ): PreviewStreamHandle {
        if (sourceId.isNotBlank() && EdgeWatcherService.hasActiveRtspSource(sourceId)) {
            val detach = EdgeWatcherService.registerPreviewTap(
                sourceId = sourceId,
                minIntervalMs = minFrameIntervalMs,
            ) { bitmap, width, height ->
                onFrame(PreviewFrame(bitmap = bitmap, width = width, height = height))
            }
            onStatus("Streaming (Shared Hub Stream)", "SHARED")
            return PreviewStreamHandle { detach() }
        }
        val source = Media3RtspSource(
            context = context.applicationContext,
            rtspUrl = rtspUrl,
        )
        source.start(
            minFrameIntervalMs = minFrameIntervalMs,
            onFrame = { frame ->
                onFrame(PreviewFrame(bitmap = frame.bitmap, width = frame.width, height = frame.height))
            },
            onStatus = onStatus,
            onError = onError,
        )
        return PreviewStreamHandle { source.stop() }
    }

    fun startCameraXStream(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        lensFacing: CameraLensFacing,
        surfaceProvider: Preview.SurfaceProvider,
        minFrameIntervalMs: Long,
        onOrientationChanged: (Int) -> Unit,
        onFrame: (PreviewFrame) -> Unit,
        onStatus: (String, String) -> Unit,
        onError: (String) -> Unit,
    ): PreviewStreamHandle {
        val source = CameraXFrameSource(
            context = context,
            lifecycleOwner = lifecycleOwner,
            lensFacing = lensFacing,
            surfaceProvider = surfaceProvider,
            onOrientationChanged = onOrientationChanged,
        )
        source.start(
            minFrameIntervalMs = minFrameIntervalMs,
            onFrame = { frame ->
                onFrame(PreviewFrame(bitmap = frame.bitmap, width = frame.width, height = frame.height))
            },
            onStatus = onStatus,
            onError = onError,
        )
        return PreviewStreamHandle { source.stop() }
    }
}
