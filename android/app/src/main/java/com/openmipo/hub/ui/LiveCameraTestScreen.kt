package com.openmipo.hub.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openmipo.hub.R
import com.openmipo.hub.core.CameraLensFacing
import com.openmipo.hub.core.CocoPose
import com.openmipo.hub.core.DwellTracker
import com.openmipo.hub.core.ExclusionZoneFilter
import com.openmipo.hub.core.FallCueReason
import com.openmipo.hub.core.MultiCueFallDetector
import com.openmipo.hub.core.OverlayCoordinateMapper
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.service.PreviewDetectorHandle
import com.openmipo.hub.service.PreviewFrame
import com.openmipo.hub.service.PreviewVisionController
import com.openmipo.hub.ui.theme.MipoPalette
import com.openmipo.hub.ui.theme.MipoBackdropBrush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private data class LiveOverlaySnapshot(
    val activeDetections: List<PersonDetection> = emptyList(),
    val candidateDetections: Set<PersonDetection> = emptySet(),
    val excludedDetections: List<PersonDetection> = emptyList(),
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val cueReason: FallCueReason = FallCueReason.NONE,
    val visibleKeypoints: Int = 0,
)

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalLayoutApi::class)
@Composable
fun LiveCameraTestScreen(
    config: WatcherConfig,
    watcherRunning: Boolean,
    hasCameraPermission: Boolean,
    initialRtspCameraId: String? = null,
    onRequestCameraPermission: () -> Unit,
    onStopWatcher: () -> Unit,
    onToggleLens: (CameraLensFacing) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val inferenceDispatcher = remember { Dispatchers.Default.limitedParallelism(1) }
    val processingFrame = remember { AtomicBoolean(false) }
    val detectorLock = remember { Any() }

    // Default to requested RTSP camera; otherwise prefer a connected RTSP camera when phone camera is off
    val defaultRtspId = remember(initialRtspCameraId, config.rtspCameras, config.useBuiltInCamera) {
        when {
            initialRtspCameraId != null && config.activeRtspCameras().any { it.id == initialRtspCameraId } ->
                initialRtspCameraId
            config.activeRtspCameras().isNotEmpty() ->
                config.activeRtspCameras().first().id
            else -> null
        }
    }
    var selectedRtspCameraId by remember(defaultRtspId) { mutableStateOf(defaultRtspId) }
    val activeRtspCamera = config.rtspCameras.firstOrNull { it.id == selectedRtspCameraId }
    val isRtspMode = activeRtspCamera != null
    val hasEnabledExternalCamera = config.activeRtspCameras().isNotEmpty()

    var modelStatus by remember { mutableStateOf("Preparing...") }
    var cameraStatus by remember { mutableStateOf("Connecting...") }
    var overlay by remember { mutableStateOf(LiveOverlaySnapshot()) }
    var liveRtspBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var liveFrameSeq by remember { mutableLongStateOf(0L) }
    var activeLensFacing by remember(config.cameraLensFacing) { mutableStateOf(config.cameraLensFacing) }
    var personCount by remember { mutableIntStateOf(0) }
    var maxAspectRatio by remember { mutableFloatStateOf(0f) }
    var dwellSeconds by remember { mutableDoubleStateOf(0.0) }
    var inferenceMs by remember { mutableLongStateOf(0L) }
    var triggeredBanner by remember { mutableStateOf<String?>(null) }

    val rulesConfig = remember(context) { PreviewVisionController.loadRules(context) }
    val dwellTracker = remember(config.screening.dwellGraceSeconds) {
        DwellTracker(graceSeconds = config.screening.dwellGraceSeconds)
    }
    val multiCueDetector = remember(rulesConfig) { MultiCueFallDetector(rulesConfig) }

    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    val watcherBlockingPhoneCamera = !isRtspMode && watcherRunning && config.useBuiltInCamera

    val labelTextPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val labelBgPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(190, 0, 0, 0)
            style = Paint.Style.FILL
        }
    }

    fun resetTrackingState() {
        dwellTracker.reset()
        multiCueDetector.reset()
        dwellSeconds = 0.0
        personCount = 0
        maxAspectRatio = 0f
        overlay = LiveOverlaySnapshot()
        triggeredBanner = null
    }

    // Pure local angle-check helper: shows real-time 17-point skeleton without ever sending alerts or writing events.
    fun runLiveInferenceOnFrame(
        frame: PreviewFrame,
        detectorProvider: () -> PreviewDetectorHandle?,
        isDisposed: () -> Boolean,
        publishBitmapToUi: Boolean,
    ) {
        scope.launch(inferenceDispatcher) {
            var bitmapHandedToUi = false
            try {
                val detResult = synchronized(detectorLock) {
                    val det = detectorProvider()
                    if (isDisposed() || det == null) {
                        null
                    } else {
                        det.detect(frame.bitmap, config.screening.confThreshold)
                    }
                }
                if (detResult == null) {
                    if (publishBitmapToUi && !isDisposed()) {
                        bitmapHandedToUi = true
                        scope.launch(Dispatchers.Main) {
                            if (!isDisposed()) {
                                liveRtspBitmap = frame.bitmap
                                liveFrameSeq += 1L
                            }
                        }
                    }
                    return@launch
                }

                val activeZoneSourceId = if (isRtspMode && activeRtspCamera != null) {
                    "rtsp_${activeRtspCamera.id}"
                } else {
                    "built_in"
                }
                val nowSec = SystemClock.elapsedRealtime() / 1000.0
                val partitioned = ExclusionZoneFilter.partition(
                    detections = detResult.detections,
                    frameWidth = frame.width,
                    frameHeight = frame.height,
                    zones = config.exclusionZones,
                    sourceId = activeZoneSourceId,
                )
                val cueOutcome = multiCueDetector.evaluate(
                    detections = partitioned.activeCandidates,
                    aspectRatioThreshold = config.screening.aspectRatioThreshold,
                    confThreshold = config.screening.confThreshold,
                    frameWidth = frame.width,
                    frameHeight = frame.height,
                    nowSeconds = nowSec,
                )
                val dwell = dwellTracker.update(cueOutcome.isFallCandidate, nowSec)
                val topRatio = partitioned.activeCandidates.maxOfOrNull { it.aspectRatio } ?: 0f
                val maxVisibleKps = partitioned.activeCandidates.maxOfOrNull { det ->
                    det.keypoints.count { kp -> kp.confidence >= rulesConfig.model.keypointConfThreshold }
                } ?: 0

                val nextBanner = if (dwell >= config.screening.dwellSeconds) {
                    String.format(
                        Locale.US,
                        "FALL POSTURE SPOTTED (%.1fs) — %s (Preview Only · No Alert Sent)",
                        dwell,
                        when (cueOutcome.reason) {
                            FallCueReason.POSE_TORSO_HORIZONTAL -> "Torso Horizontal"
                            FallCueReason.POSE_WALL_SLUMP -> "Wall-Slump"
                            FallCueReason.POSE_AXIAL_FALL -> "Axial Fall"
                            FallCueReason.HEIGHT_DROP_SLUMP -> "Height Drop"
                            else -> "Horizontal"
                        },
                    )
                } else {
                    null
                }

                val snapshot = LiveOverlaySnapshot(
                    activeDetections = partitioned.activeCandidates,
                    candidateDetections = cueOutcome.candidateDetections.toSet(),
                    excludedDetections = partitioned.excludedRestDetections,
                    frameWidth = frame.width,
                    frameHeight = frame.height,
                    cueReason = cueOutcome.reason,
                    visibleKeypoints = maxVisibleKps,
                )
                val inferMs = detResult.inferenceMs
                val totalPersons = detResult.detections.size
                if (publishBitmapToUi && !isDisposed()) {
                    bitmapHandedToUi = true
                }
                scope.launch(Dispatchers.Main) {
                    if (!isDisposed()) {
                        if (publishBitmapToUi) {
                            liveRtspBitmap = frame.bitmap
                            liveFrameSeq += 1L
                        }
                        overlay = snapshot
                        personCount = totalPersons
                        maxAspectRatio = topRatio
                        dwellSeconds = dwell
                        inferenceMs = inferMs
                        if (nextBanner != null) {
                            triggeredBanner = nextBanner
                        }
                    }
                }
            } catch (_: Exception) {
                // Ignore transient inference errors during teardown
            } finally {
                if (!bitmapHandedToUi) {
                    frame.bitmap.recycle()
                }
                processingFrame.set(false)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MipoBackdropBrush)
            .verticalScroll(scrollState)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Camera Source Switcher: all connected Home RTSP cameras + optional Phone Front/Back
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (cam in config.rtspCameras) {
                FilterChip(
                    selected = selectedRtspCameraId == cam.id,
                    onClick = {
                        if (selectedRtspCameraId != cam.id) {
                            selectedRtspCameraId = cam.id
                            liveRtspBitmap = null
                            cameraStatus = "Connecting to ${cam.name}..."
                            resetTrackingState()
                        }
                    },
                    label = { Text("📷 ${cam.name}") },
                )
            }
            if (!hasEnabledExternalCamera) {
                FilterChip(
                    selected = !isRtspMode && activeLensFacing == CameraLensFacing.FRONT,
                    onClick = {
                        selectedRtspCameraId = null
                        liveRtspBitmap = null
                        activeLensFacing = CameraLensFacing.FRONT
                        cameraStatus = "Starting phone camera..."
                        resetTrackingState()
                        onToggleLens(CameraLensFacing.FRONT)
                    },
                    label = { Text("📱 Phone Front") },
                )
                FilterChip(
                    selected = !isRtspMode && activeLensFacing == CameraLensFacing.BACK,
                    onClick = {
                        selectedRtspCameraId = null
                        liveRtspBitmap = null
                        activeLensFacing = CameraLensFacing.BACK
                        cameraStatus = "Starting phone camera..."
                        resetTrackingState()
                        onToggleLens(CameraLensFacing.BACK)
                    },
                    label = { Text("📱 Phone Back") },
                )
            }
        }

        // Permission / conflict checks apply ONLY when built-in phone camera is selected
        if (!isRtspMode && !hasCameraPermission) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MipoPalette.AlertRedSoft),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Camera Permission Needed for Phone Lens",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MipoPalette.AlertRedText,
                    )
                    Text(
                        text = "Grant camera access to preview your phone's lens, or tap one of your home Wi-Fi cameras above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.AlertRedText,
                    )
                    Button(onClick = onRequestCameraPermission) {
                        Text("Grant Camera Permission")
                    }
                }
            }
            return@Column
        }

        if (watcherBlockingPhoneCamera) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MipoPalette.HoneySoft),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Phone Camera Is Currently Active",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MipoPalette.HoneyText,
                    )
                    Text(
                        text = "Android allows one app consumer on the phone lens at a time. Pause background care to preview the phone lens live.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.HoneyText,
                    )
                    Button(onClick = onStopWatcher) {
                        Text("Pause & Open Live Preview")
                    }
                }
            }
            return@Column
        }

        // Live streaming pipeline: RTSP (real-time moving video!) OR Phone CameraX
        if (isRtspMode) {
            DisposableEffect(activeRtspCamera.id, activeRtspCamera.rtspUrl) {
                var disposed = false
                var detector: PreviewDetectorHandle? = null

                val loadJob = scope.launch(Dispatchers.IO) {
                    try {
                        modelStatus = "Loading 17-point pose..."
                        val loaded = PreviewVisionController.loadDetector(context, rulesConfig.model) { msg ->
                            if (!disposed) {
                                scope.launch(Dispatchers.Main) { modelStatus = msg }
                            }
                        }
                        synchronized(detectorLock) {
                            if (disposed) {
                                loaded.close()
                            } else {
                                detector = loaded
                                scope.launch(Dispatchers.Main) {
                                    modelStatus = "Live 17-Point Active"
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (!disposed) {
                            scope.launch(Dispatchers.Main) {
                                modelStatus = "Model error: ${e.javaClass.simpleName}"
                            }
                        }
                    }
                }

                // Stream live at ~4 FPS (220ms) — reuses active hub RTSP stream when running to avoid duplicate connections
                val rtspStream = PreviewVisionController.startRtspStream(
                    context = context,
                    rtspUrl = activeRtspCamera.rtspUrl,
                    minFrameIntervalMs = 220L,
                    sourceId = "rtsp_${activeRtspCamera.id}",
                    onFrame = { frame ->
                        if (disposed || !processingFrame.compareAndSet(false, true)) {
                            frame.bitmap.recycle()
                            return@startRtspStream
                        }
                        runLiveInferenceOnFrame(
                            frame = frame,
                            detectorProvider = { detector },
                            isDisposed = { disposed },
                            publishBitmapToUi = true,
                        )
                    },
                    onStatus = { status, _ ->
                        if (!disposed) {
                            scope.launch(Dispatchers.Main) { cameraStatus = status }
                        }
                    },
                    onError = { err ->
                        if (!disposed) {
                            scope.launch(Dispatchers.Main) { cameraStatus = err }
                        }
                    },
                )

                onDispose {
                    disposed = true
                    loadJob.cancel()
                    rtspStream.close()
                    synchronized(detectorLock) {
                        detector?.close()
                        detector = null
                    }
                    processingFrame.set(false)
                }
            }
        } else {
            val currentPreview = previewViewRef
            if (currentPreview != null) {
                DisposableEffect(currentPreview, activeLensFacing, lifecycleOwner) {
                    var disposed = false
                    var detector: PreviewDetectorHandle? = null

                    val loadJob = scope.launch(Dispatchers.IO) {
                        try {
                            modelStatus = "Loading 17-point pose..."
                            val loaded = PreviewVisionController.loadDetector(context, rulesConfig.model) { msg ->
                                if (!disposed) {
                                    scope.launch(Dispatchers.Main) { modelStatus = msg }
                                }
                            }
                            synchronized(detectorLock) {
                                if (disposed) {
                                    loaded.close()
                                } else {
                                    detector = loaded
                                    scope.launch(Dispatchers.Main) {
                                        modelStatus = "Live 17-Point Active"
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (!disposed) {
                                scope.launch(Dispatchers.Main) {
                                    modelStatus = "Model error: ${e.javaClass.simpleName}"
                                }
                            }
                        }
                    }

                    val intervalMs = (1000.0 / config.screening.sampleFps.coerceIn(1.0, 3.0)).toLong()
                    val cameraStream = PreviewVisionController.startCameraXStream(
                        context = context,
                        lifecycleOwner = lifecycleOwner,
                        lensFacing = activeLensFacing,
                        surfaceProvider = currentPreview.surfaceProvider,
                        minFrameIntervalMs = intervalMs,
                        onOrientationChanged = {
                            dwellTracker.reset()
                            multiCueDetector.reset()
                        },
                        onFrame = { frame ->
                            if (disposed || !processingFrame.compareAndSet(false, true)) {
                                frame.bitmap.recycle()
                                return@startCameraXStream
                            }
                            runLiveInferenceOnFrame(
                                frame = frame,
                                detectorProvider = { detector },
                                isDisposed = { disposed },
                                publishBitmapToUi = false,
                            )
                        },
                        onStatus = { status, transportLabel ->
                            if (!disposed) {
                                activeLensFacing = if (transportLabel == "CAM_FRONT") {
                                    CameraLensFacing.FRONT
                                } else {
                                    CameraLensFacing.BACK
                                }
                                scope.launch(Dispatchers.Main) { cameraStatus = status }
                            }
                        },
                        onError = { err ->
                            if (!disposed) {
                                scope.launch(Dispatchers.Main) { cameraStatus = err }
                            }
                        },
                    )

                    onDispose {
                        disposed = true
                        loadJob.cancel()
                        cameraStream.close()
                        synchronized(detectorLock) {
                            detector?.close()
                            detector = null
                        }
                        processingFrame.set(false)
                    }
                }
            }
        }

        // Live Video Stage (Immediately visible at the top of the screen!)
        val rtspBmp = liveRtspBitmap
        val stageAspect = if (isRtspMode) {
            if (rtspBmp != null && rtspBmp.height > 0) {
                (rtspBmp.width.toFloat() / rtspBmp.height.toFloat()).coerceIn(1.0f, 2.1f)
            } else {
                16f / 9f
            }
        } else {
            3f / 4f
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .border(1.dp, MipoPalette.CardBorder, RoundedCornerShape(24.dp))
                .then(
                    if (isRtspMode) {
                        Modifier.aspectRatio(stageAspect)
                    } else {
                        Modifier
                            .heightIn(min = 320.dp)
                            .aspectRatio(stageAspect)
                    },
                )
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (isRtspMode) {
                if (rtspBmp != null && !rtspBmp.isRecycled) {
                    Image(
                        bitmap = rtspBmp.asImageBitmap(),
                        contentDescription = "Live home camera 17-point view",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = "Connecting to ${activeRtspCamera?.name ?: "camera"}...",
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                AndroidView(
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                            previewViewRef = this
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Live 17-point skeleton & posture box overlay moving in lock-step with the video!
            Canvas(modifier = Modifier.fillMaxSize()) {
                val snap = overlay
                if (snap.frameWidth <= 0 || snap.frameHeight <= 0) return@Canvas
                val mirror = !isRtspMode && activeLensFacing == CameraLensFacing.FRONT

                val activeZoneSourceId = if (isRtspMode && activeRtspCamera != null) {
                    "rtsp_${activeRtspCamera.id}"
                } else {
                    "built_in"
                }
                for (zone in ExclusionZoneFilter.forSource(config.exclusionZones, activeZoneSourceId)) {
                    val mappedPts = OverlayCoordinateMapper.mapNormalizedZonePoints(
                        zone = zone,
                        frameWidth = snap.frameWidth,
                        frameHeight = snap.frameHeight,
                        viewWidth = size.width,
                        viewHeight = size.height,
                        mirrorHorizontally = mirror,
                    ) ?: continue
                    if (mappedPts.size >= 3) {
                        val path = Path().apply {
                            moveTo(mappedPts[0].x, mappedPts[0].y)
                            for (i in 1 until mappedPts.size) {
                                lineTo(mappedPts[i].x, mappedPts[i].y)
                            }
                            close()
                        }
                        drawPath(
                            path = path,
                            color = Color(0x33E07A3F),
                        )
                        drawPath(
                            path = path,
                            color = Color(0xAAE07A3F),
                            style = Stroke(width = 3f),
                        )
                    }
                }

                for (det in snap.excludedDetections) {
                    val box = OverlayCoordinateMapper.mapDetectionBox(
                        detection = det,
                        frameWidth = snap.frameWidth,
                        frameHeight = snap.frameHeight,
                        viewWidth = size.width,
                        viewHeight = size.height,
                        mirrorHorizontally = mirror,
                    ) ?: continue
                    drawRect(
                        color = Color(0xFF9E9E9E),
                        topLeft = Offset(box.left, box.top),
                        size = Size(box.right - box.left, box.bottom - box.top),
                        style = Stroke(width = 4f),
                    )
                }

                for (det in snap.activeDetections) {
                    val box = OverlayCoordinateMapper.mapDetectionBox(
                        detection = det,
                        frameWidth = snap.frameWidth,
                        frameHeight = snap.frameHeight,
                        viewWidth = size.width,
                        viewHeight = size.height,
                        mirrorHorizontally = mirror,
                    ) ?: continue
                    val isCandidate = snap.candidateDetections.contains(det)
                    val boxColor = if (isCandidate) Color(0xFFF59E0B) else Color(0xFF43A047)
                    drawRect(
                        color = boxColor,
                        topLeft = Offset(box.left, box.top),
                        size = Size(box.right - box.left, box.bottom - box.top),
                        style = Stroke(width = 6f),
                    )
                    if (det.hasPose()) {
                        val kpThresh = rulesConfig.model.keypointConfThreshold
                        for ((aIdx, bIdx) in CocoPose.SKELETON_EDGES) {
                            val a = det.keypoints[aIdx]
                            val b = det.keypoints[bIdx]
                            if (a.confidence >= kpThresh && b.confidence >= kpThresh) {
                                val pa = OverlayCoordinateMapper.mapPoint(a.x, a.y, snap.frameWidth, snap.frameHeight, size.width, size.height, mirror)
                                val pb = OverlayCoordinateMapper.mapPoint(b.x, b.y, snap.frameWidth, snap.frameHeight, size.width, size.height, mirror)
                                if (pa != null && pb != null) {
                                    drawLine(Color(0xFF38BDF8), Offset(pa.x, pa.y), Offset(pb.x, pb.y), strokeWidth = 4f)
                                }
                            }
                        }
                        for (kp in det.keypoints) {
                            if (kp.confidence >= kpThresh) {
                                val p = OverlayCoordinateMapper.mapPoint(kp.x, kp.y, snap.frameWidth, snap.frameHeight, size.width, size.height, mirror)
                                if (p != null) {
                                    drawCircle(Color(0xFFFACC15), radius = 6f, center = Offset(p.x, p.y))
                                }
                            }
                        }
                    }
                    val label = String.format(
                        Locale.US,
                        "%s %.2f",
                        if (isCandidate) {
                            when (snap.cueReason) {
                                FallCueReason.POSE_TORSO_HORIZONTAL -> "FALL?"
                                FallCueReason.POSE_WALL_SLUMP -> "SLUMP?"
                                FallCueReason.POSE_AXIAL_FALL -> "FALL?"
                                FallCueReason.HEIGHT_DROP_SLUMP -> "SLUMP?"
                                else -> "FALL?"
                            }
                        } else {
                            "Safe"
                        },
                        det.confidence,
                    )
                    val textWidth = labelTextPaint.measureText(label)
                    val topY = maxOf(36f, box.top)
                    drawContext.canvas.nativeCanvas.drawRect(
                        box.left,
                        topY - 34f,
                        box.left + textWidth + 14f,
                        topY + 4f,
                        labelBgPaint,
                    )
                    drawContext.canvas.nativeCanvas.drawText(
                        label,
                        box.left + 7f,
                        topY - 6f,
                        labelTextPaint,
                    )
                }
            }

            // Live pill badge in top-left corner of the video
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (isRtspMode) {
                        "● LIVE · ${activeRtspCamera?.name} · ${overlay.visibleKeypoints}/17 pts"
                    } else {
                        "● LIVE · Phone · ${overlay.visibleKeypoints}/17 pts"
                    },
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Local-only posture indicator banner (never fires family alerts!)
        val banner = triggeredBanner
        if (banner != null) {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MipoPalette.AlertRedSoft),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MipoPalette.AlertRedText,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                    OutlinedButton(
                        onClick = {
                            dwellTracker.reset()
                            dwellSeconds = 0.0
                            triggeredBanner = null
                        },
                    ) {
                        Text("Reset")
                    }
                }
            }
        }

        // Live posture wait bar + Safe Angle-Check Guidance (no accidental alarm triggers!)
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MipoPalette.CardWhite),
            border = BorderStroke(1.dp, MipoPalette.CardBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val thresholdSec = config.screening.dwellSeconds.coerceAtLeast(0.5)
                val progress = (dwellSeconds / thresholdSec).toFloat().coerceIn(0f, 1f)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = String.format(Locale.US, "Down Wait: %.1fs / %.1fs", dwellSeconds, thresholdSec),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (isRtspMode && liveFrameSeq > 0L) "Streaming Live" else cameraStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.SageDark,
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = if (progress >= 1f) MipoPalette.AlertRed else MipoPalette.SagePrimary,
                    trackColor = MipoPalette.OatBackground,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "People: $personCount",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = "17-Pt: ${overlay.visibleKeypoints}/17",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = modelStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.InkMuted,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MipoPalette.SageSoft)
                        .padding(12.dp),
                ) {
                    Text(
                        text = "✓ " + stringResource(R.string.angle_check_safe_tip),
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.SageDark,
                    )
                }
            }
        }
    }
}
