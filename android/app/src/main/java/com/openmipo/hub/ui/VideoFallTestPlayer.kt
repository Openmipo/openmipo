package com.openmipo.hub.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.openmipo.hub.core.CocoPose
import com.openmipo.hub.core.DwellTracker
import com.openmipo.hub.core.ExclusionZone
import com.openmipo.hub.core.ExclusionZoneFilter
import com.openmipo.hub.core.FallCueReason
import com.openmipo.hub.core.MultiCueFallDetector
import com.openmipo.hub.core.OverlayCoordinateMapper
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.ScreeningConfig
import com.openmipo.hub.service.PreviewDetectorHandle
import com.openmipo.hub.service.PreviewVisionController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class VideoTestRunSummary(
    val videoLabel: String,
    val triggered: Boolean,
    val triggerAtSeconds: Double?,
    val maxDwellSeconds: Double,
    val dwellThresholdSeconds: Double,
    val maxAspectRatio: Float,
    val cuesSeen: Set<FallCueReason>,
    val framesEvaluated: Int,
    val averageInferenceMs: Long,
    val reason: String,
)

private data class VideoOverlaySnapshot(
    val activeDetections: List<PersonDetection> = emptyList(),
    val candidateDetections: Set<PersonDetection> = emptySet(),
    val excludedDetections: List<PersonDetection> = emptyList(),
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val cueReason: FallCueReason = FallCueReason.NONE,
    val fallTriggered: Boolean = false,
)

private const val PLAYER_TAG = "OpenMipo"
private const val SAMPLE_MAX_EDGE = 640

private val FallRed = Color(0xFFEF4444)
private val BuildingAmber = Color(0xFFF59E0B)
private val SafeGreen = Color(0xFF22C55E)
private val SafeGreenBg = Color(0xFFDCFCE7)
private val SafeGreenText = Color(0xFF166534)
private val ExcludedGray = Color(0xFF94A3B8)

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun VideoFallTestPlayer(
    videoUri: Uri,
    videoLabel: String,
    screening: ScreeningConfig,
    exclusionZones: List<ExclusionZone>,
    playbackSpeed: Float = 1.0f,
    isDemo: Boolean = false,
    onRunCompleted: (VideoTestRunSummary) -> Unit,
    onClose: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val inferenceDispatcher = remember { Dispatchers.Default.limitedParallelism(1) }

    val latestScreening by rememberUpdatedState(screening)
    val latestZones by rememberUpdatedState(exclusionZones)
    val latestLabel by rememberUpdatedState(videoLabel)
    val latestVideoUri by rememberUpdatedState(videoUri)
    val latestPlaybackSpeed by rememberUpdatedState(playbackSpeed)
    val latestOnCompleted by rememberUpdatedState(onRunCompleted)

    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var videoAspectRatio by remember(videoUri) { mutableFloatStateOf(640f / 368f) }
    var probedRotatedPortrait by remember(videoUri) { mutableStateOf(false) }
    var detectorRef by remember { mutableStateOf<PreviewDetectorHandle?>(null) }
    var aiReady by remember { mutableStateOf(false) }
    var playbackError by remember { mutableStateOf<String?>(null) }

    var isPlaying by remember { mutableStateOf(false) }
    var runEnded by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(18_000L) }

    var overlay by remember { mutableStateOf(VideoOverlaySnapshot()) }
    var dwellSeconds by remember { mutableDoubleStateOf(0.0) }
    var maxDwellSeconds by remember { mutableDoubleStateOf(0.0) }
    var topAspectRatio by remember { mutableFloatStateOf(0f) }
    var maxAspectRatioSeen by remember { mutableFloatStateOf(0f) }
    var framesEvaluated by remember { mutableIntStateOf(0) }
    var totalInferMs by remember { mutableLongStateOf(0L) }
    var fallTriggered by remember { mutableStateOf(false) }
    var triggeredAtSec by remember { mutableStateOf<Double?>(null) }
    val cuesSeen = remember { mutableSetOf<FallCueReason>() }

    var passGeneration by remember { mutableIntStateOf(0) }

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            volume = 0f
        }
    }

    val sampleBitmapHolder = remember { arrayOfNulls<Bitmap>(1) }
    val detectorLock = remember { Any() }
    val rulesConfig = remember(context) { PreviewVisionController.loadRules(context) }
    val dwellTrackerHolder = remember { arrayOf(DwellTracker(graceSeconds = screening.dwellGraceSeconds)) }
    val multiCueHolder = remember(rulesConfig) { arrayOf(MultiCueFallDetector(rulesConfig)) }
    val lastVideoSecHolder = remember { doubleArrayOf(-1.0) }
    val passReportedHolder = remember { booleanArrayOf(false) }

    fun resetPassState(seekAndPlay: Boolean) {
        dwellTrackerHolder[0] = DwellTracker(graceSeconds = latestScreening.dwellGraceSeconds)
        multiCueHolder[0].reset()
        cuesSeen.clear()
        lastVideoSecHolder[0] = -1.0
        passReportedHolder[0] = false
        dwellSeconds = 0.0
        maxDwellSeconds = 0.0
        topAspectRatio = 0f
        maxAspectRatioSeen = 0f
        framesEvaluated = 0
        totalInferMs = 0L
        fallTriggered = false
        triggeredAtSec = null
        runEnded = false
        playbackError = null
        overlay = VideoOverlaySnapshot()
        passGeneration++
        if (seekAndPlay) {
            exoPlayer.setPlaybackSpeed(latestPlaybackSpeed.coerceIn(0.5f, 3.0f))
            exoPlayer.seekTo(0L)
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        }
    }

    // Probe true rotation-aware display aspect ratio (prevents portrait/landscape stretch)
    LaunchedEffect(videoUri) {
        val probedRatio = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, videoUri)
                val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                if (rawW > 0 && rawH > 0) {
                    val swap = (rotation % 180) != 0
                    val dispW = if (swap) rawH else rawW
                    val dispH = if (swap) rawW else rawH
                    (dispW.toFloat() / dispH.toFloat()).coerceIn(0.45f, 2.4f) to swap
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                    // ignore
                }
            }
        }
        if (probedRatio != null) {
            videoAspectRatio = probedRatio.first
            probedRotatedPortrait = probedRatio.second && probedRatio.first < 1f
        }
    }

    DisposableEffect(hostView, isPlaying) {
        val prev = hostView.keepScreenOn
        if (isPlaying) {
            hostView.keepScreenOn = true
        }
        onDispose {
            hostView.keepScreenOn = prev
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    @Suppress("DEPRECATION")
                    val swap = (videoSize.unappliedRotationDegrees % 180) != 0
                    val effW = (if (swap) videoSize.height else videoSize.width).toFloat() *
                        videoSize.pixelWidthHeightRatio
                    val effH = (if (swap) videoSize.width else videoSize.height).toFloat()
                    val candidate = (effW / effH).coerceIn(0.45f, 2.4f)
                    if (probedRotatedPortrait && candidate > 1f) {
                        return
                    }
                    videoAspectRatio = candidate
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                playbackError = "Playback error: ${error.errorCodeName}"
                Log.w(PLAYER_TAG, "VideoFallTestPlayer error: ${error.errorCodeName}: ${error.message}")
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val d = exoPlayer.duration
                    if (d > 0L) durationMs = d
                } else if (playbackState == Player.STATE_ENDED) {
                    runEnded = true
                    isPlaying = false
                    if (!passReportedHolder[0]) {
                        passReportedHolder[0] = true
                        val avgMs = if (framesEvaluated > 0) totalInferMs / framesEvaluated else 0L
                        val reason = buildOutcomeReason(
                            triggered = fallTriggered,
                            triggeredAtSec = triggeredAtSec,
                            maxDwellSec = maxDwellSeconds,
                            dwellThresholdSec = latestScreening.dwellSeconds,
                            cuesSeen = cuesSeen.toSet(),
                        )
                        val summary = VideoTestRunSummary(
                            videoLabel = latestLabel,
                            triggered = fallTriggered,
                            triggerAtSeconds = triggeredAtSec,
                            maxDwellSeconds = maxDwellSeconds,
                            dwellThresholdSeconds = latestScreening.dwellSeconds,
                            maxAspectRatio = maxAspectRatioSeen,
                            cuesSeen = cuesSeen.toSet(),
                            framesEvaluated = framesEvaluated,
                            averageInferenceMs = avgMs,
                            reason = reason,
                        )
                        val cueLabel = if (summary.cuesSeen.isEmpty()) "none" else summary.cuesSeen.joinToString(",") { it.name }
                        Log.i(
                            PLAYER_TAG,
                            String.format(
                                Locale.US,
                                "VideoTest completed: triggered=%s triggerSec=%s maxDwell=%.2fs thresh=%.1fs maxRatio=%.2f cues=%s frames=%d avgInfer=%dms file=%s",
                                summary.triggered,
                                summary.triggerAtSeconds?.let { String.format(Locale.US, "%.2fs", it) } ?: "none",
                                summary.maxDwellSeconds,
                                summary.dwellThresholdSeconds,
                                summary.maxAspectRatio,
                                cueLabel,
                                summary.framesEvaluated,
                                summary.averageInferenceMs,
                                latestVideoUri.lastPathSegment ?: "unknown",
                            ),
                        )
                        latestOnCompleted(summary)
                    }
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.clearVideoTextureView(textureViewRef)
            exoPlayer.release()
            synchronized(detectorLock) {
                detectorRef?.close()
                detectorRef = null
            }
            sampleBitmapHolder[0]?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            sampleBitmapHolder[0] = null
        }
    }

    LaunchedEffect(Unit) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                PreviewVisionController.loadDetector(context, rulesConfig.model)
            }
            synchronized(detectorLock) {
                detectorRef = loaded
            }
            aiReady = true
        } catch (e: Exception) {
            aiReady = false
            playbackError = "On-device AI init failed: ${e.message ?: e.javaClass.simpleName}"
            Log.e(PLAYER_TAG, "VideoFallTestPlayer model init failed", e)
        }
    }

    LaunchedEffect(videoUri, playbackSpeed) {
        exoPlayer.setMediaItem(MediaItem.fromUri(videoUri))
        exoPlayer.setPlaybackSpeed(playbackSpeed.coerceIn(0.5f, 3.0f))
        exoPlayer.prepare()
        resetPassState(seekAndPlay = true)
    }

    LaunchedEffect(textureViewRef) {
        textureViewRef?.let { tv ->
            exoPlayer.setVideoTextureView(tv)
        }
    }

    LaunchedEffect(passGeneration, detectorRef) {
        val activeDetector = detectorRef ?: return@LaunchedEffect
        val thisGen = passGeneration
        while (isActive && thisGen == passGeneration) {
            val tv = textureViewRef
            val posMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val dur = exoPlayer.duration
            if (dur > 0L) durationMs = dur
            currentPosMs = posMs

            val playingNow = exoPlayer.isPlaying
            if (tv != null && tv.isAvailable && tv.width > 0 && tv.height > 0 && playingNow) {
                val scale = minOf(
                    1f,
                    SAMPLE_MAX_EDGE.toFloat() / max(tv.width, tv.height).toFloat(),
                )
                val targetW = (tv.width * scale).roundToInt().coerceAtLeast(64)
                val targetH = (tv.height * scale).roundToInt().coerceAtLeast(64)
                var scratch = sampleBitmapHolder[0]
                if (scratch == null || scratch.isRecycled || scratch.width != targetW || scratch.height != targetH) {
                    scratch?.let { old -> if (!old.isRecycled) old.recycle() }
                    scratch = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    sampleBitmapHolder[0] = scratch
                }

                val grabbed = try {
                    tv.getBitmap(scratch)
                } catch (_: Exception) {
                    null
                }

                if (grabbed != null) {
                    val cfg = latestScreening
                    val zones = latestZones
                    val videoSec = posMs / 1000.0
                    val tracker = dwellTrackerHolder[0]
                    val multiCue = multiCueHolder[0]
                    if (lastVideoSecHolder[0] >= 0.0 && videoSec + 0.15 < lastVideoSecHolder[0]) {
                        tracker.reset()
                        multiCue.reset()
                    }
                    lastVideoSecHolder[0] = videoSec

                    val result = withContext(inferenceDispatcher) {
                        val detOut = synchronized(detectorLock) {
                            if (detectorRef === activeDetector) {
                                activeDetector.detect(grabbed, cfg.confThreshold)
                            } else {
                                null
                            }
                        } ?: return@withContext null

                        val partitioned = ExclusionZoneFilter.partition(
                            detections = detOut.detections,
                            frameWidth = grabbed.width,
                            frameHeight = grabbed.height,
                            zones = zones,
                        )
                        val cueOut = multiCue.evaluate(
                            detections = partitioned.activeCandidates,
                            aspectRatioThreshold = cfg.aspectRatioThreshold,
                            confThreshold = cfg.confThreshold,
                            frameWidth = grabbed.width,
                            frameHeight = grabbed.height,
                            nowSeconds = videoSec,
                        )
                        val dwell = tracker.update(cueOut.isFallCandidate, videoSec)
                        val topRatio = partitioned.activeCandidates.maxOfOrNull { it.aspectRatio } ?: 0f
                        val triggeredNow = !fallTriggered && dwell >= cfg.dwellSeconds
                        FrameInferenceResult(
                            activeDetections = partitioned.activeCandidates,
                            candidateDetections = cueOut.candidateDetections.toSet(),
                            excludedDetections = partitioned.excludedRestDetections,
                            cueReason = cueOut.reason,
                            dwell = dwell,
                            topRatio = topRatio,
                            inferenceMs = detOut.inferenceMs,
                            frameWidth = grabbed.width,
                            frameHeight = grabbed.height,
                            videoSec = videoSec,
                            triggeredNow = triggeredNow,
                        )
                    }

                    if (result != null && thisGen == passGeneration) {
                        framesEvaluated++
                        totalInferMs += result.inferenceMs
                        dwellSeconds = result.dwell
                        if (result.dwell > maxDwellSeconds) {
                            maxDwellSeconds = result.dwell
                        }
                        topAspectRatio = result.topRatio
                        if (result.topRatio > maxAspectRatioSeen) {
                            maxAspectRatioSeen = result.topRatio
                        }
                        if (result.cueReason != FallCueReason.NONE) {
                            cuesSeen += result.cueReason
                        }
                        if (result.triggeredNow && !fallTriggered) {
                            fallTriggered = true
                            triggeredAtSec = result.videoSec
                        }
                        overlay = VideoOverlaySnapshot(
                            activeDetections = result.activeDetections,
                            candidateDetections = result.candidateDetections,
                            excludedDetections = result.excludedDetections,
                            frameWidth = result.frameWidth,
                            frameHeight = result.frameHeight,
                            cueReason = result.cueReason,
                            fallTriggered = fallTriggered,
                        )
                    }
                    delay(16L)
                    continue
                }
            }
            delay(80L)
        }
    }

    val labelTextPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 25f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val labelBgPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
    }

    val dwellProgress = if (screening.dwellSeconds > 0.0) {
        (dwellSeconds / screening.dwellSeconds).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }
    val badgeText = when {
        !aiReady -> "Loading AI..."
        isDemo && playbackSpeed > 1.05f -> String.format(Locale.US, "%.0f× Preview · On-Device AI", playbackSpeed)
        else -> "On-Device AI"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (fallTriggered) {
                Color(0xFFFEF2F2)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Header: plain-language title + clear "Video X / Ys" & "On-Device AI" (no technical backend jargon)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = videoLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = String.format(Locale.US, "Video %.1f / %.1fs", currentPosMs / 1000.0, durationMs / 1000.0),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // Explicit outcome banner
            if (fallTriggered) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(FallRed, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = buildOutcomeReason(
                            triggered = true,
                            triggeredAtSec = triggeredAtSec,
                            maxDwellSec = maxDwellSeconds,
                            dwellThresholdSec = screening.dwellSeconds,
                            cuesSeen = cuesSeen,
                        ),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else if (runEnded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SafeGreenBg, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = buildOutcomeReason(
                            triggered = false,
                            triggeredAtSec = null,
                            maxDwellSec = maxDwellSeconds,
                            dwellThresholdSec = screening.dwellSeconds,
                            cuesSeen = cuesSeen,
                        ),
                        color = SafeGreenText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else if (playbackError != null) {
                Text(
                    text = playbackError ?: "",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            // Zero-distortion letterboxed container for both 16:9 landscape and 9:16 portrait clips
            val hasCandidate = overlay.cueReason != FallCueReason.NONE
            val borderColor = when {
                fallTriggered -> FallRed
                hasCandidate -> BuildingAmber
                else -> Color.Transparent
            }
            val isPortrait = videoAspectRatio < 1f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp)
                    .background(Color.Black)
                    .border(
                        width = if (fallTriggered) 3.dp else if (hasCandidate) 2.dp else 0.dp,
                        color = borderColor,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.aspectRatio(
                        ratio = videoAspectRatio,
                        matchHeightConstraintsFirst = isPortrait,
                    ),
                ) {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                textureViewRef = this
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val snap = overlay
                        if (snap.frameWidth <= 0 || snap.frameHeight <= 0) return@Canvas

                        for (det in snap.excludedDetections) {
                            val mapped = OverlayCoordinateMapper.mapDetectionBox(
                                detection = det,
                                frameWidth = snap.frameWidth,
                                frameHeight = snap.frameHeight,
                                viewWidth = size.width,
                                viewHeight = size.height,
                            ) ?: continue
                            drawRect(
                                color = ExcludedGray,
                                topLeft = Offset(mapped.left, mapped.top),
                                size = Size(mapped.right - mapped.left, mapped.bottom - mapped.top),
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }

                        for (det in snap.activeDetections) {
                            val mapped = OverlayCoordinateMapper.mapDetectionBox(
                                detection = det,
                                frameWidth = snap.frameWidth,
                                frameHeight = snap.frameHeight,
                                viewWidth = size.width,
                                viewHeight = size.height,
                            ) ?: continue
                            val isCandidate = snap.candidateDetections.contains(det)
                            val isAlertBox = snap.fallTriggered && isCandidate
                            val boxColor = when {
                                isAlertBox -> FallRed
                                isCandidate -> BuildingAmber
                                else -> SafeGreen
                            }
                            val strokePx = when {
                                isAlertBox -> 5.dp.toPx()
                                isCandidate -> 4.dp.toPx()
                                else -> 3.dp.toPx()
                            }

                            if (isAlertBox) {
                                drawRect(
                                    color = FallRed.copy(alpha = 0.22f),
                                    topLeft = Offset(mapped.left, mapped.top),
                                    size = Size(mapped.right - mapped.left, mapped.bottom - mapped.top),
                                )
                            }
                            drawRect(
                                color = boxColor,
                                topLeft = Offset(mapped.left, mapped.top),
                                size = Size(mapped.right - mapped.left, mapped.bottom - mapped.top),
                                style = Stroke(width = strokePx),
                            )

                            if (det.hasPose()) {
                                val kpThresh = rulesConfig.model.keypointConfThreshold
                                for ((aIdx, bIdx) in CocoPose.SKELETON_EDGES) {
                                    val a = det.keypoints[aIdx]
                                    val b = det.keypoints[bIdx]
                                    if (a.confidence >= kpThresh && b.confidence >= kpThresh) {
                                        val pa = OverlayCoordinateMapper.mapPoint(a.x, a.y, snap.frameWidth, snap.frameHeight, size.width, size.height)
                                        val pb = OverlayCoordinateMapper.mapPoint(b.x, b.y, snap.frameWidth, snap.frameHeight, size.width, size.height)
                                        if (pa != null && pb != null) {
                                            drawLine(Color(0xFF38BDF8), Offset(pa.x, pa.y), Offset(pb.x, pb.y), strokeWidth = 2.dp.toPx())
                                        }
                                    }
                                }
                                for (kp in det.keypoints) {
                                    if (kp.confidence >= kpThresh) {
                                        val p = OverlayCoordinateMapper.mapPoint(kp.x, kp.y, snap.frameWidth, snap.frameHeight, size.width, size.height)
                                        if (p != null) {
                                            drawCircle(Color(0xFFFACC15), radius = 3.dp.toPx(), center = Offset(p.x, p.y))
                                        }
                                    }
                                }
                            }

                            val cueWord = when (snap.cueReason) {
                                FallCueReason.POSE_WALL_SLUMP, FallCueReason.HEIGHT_DROP_SLUMP -> "Wall-Slump"
                                FallCueReason.POSE_AXIAL_FALL -> "Collapse"
                                else -> "Horizontal"
                            }
                            val tag = when {
                                isAlertBox -> "ALERT -> AI Check"
                                isCandidate -> String.format(
                                    Locale.US,
                                    "%s · Wait %.1f/%.0fs",
                                    cueWord,
                                    dwellSeconds,
                                    screening.dwellSeconds,
                                )
                                else -> String.format(Locale.US, "Person %.2f (Safe)", det.confidence)
                            }
                            labelBgPaint.color = when {
                                isAlertBox -> android.graphics.Color.argb(230, 220, 38, 38)
                                isCandidate -> android.graphics.Color.argb(225, 217, 119, 6)
                                else -> android.graphics.Color.argb(200, 15, 23, 42)
                            }
                            val textWidth = labelTextPaint.measureText(tag)
                            val labelTop = (mapped.top - 32f).coerceAtLeast(2f)
                            val labelLeft = mapped.left.coerceAtLeast(2f)
                            val nc = drawContext.canvas.nativeCanvas
                            nc.drawRect(
                                labelLeft,
                                labelTop,
                                (labelLeft + textWidth + 14f).coerceAtMost(size.width),
                                labelTop + 30f,
                                labelBgPaint,
                            )
                            nc.drawText(tag, labelLeft + 7f, labelTop + 22f, labelTextPaint)
                        }
                    }
                }
            }

            // Clear consumer status readout (emphasizes "No alert yet" during amber wait!)
            val statusLine = when {
                fallTriggered -> String.format(
                    Locale.US,
                    "Alert sent after %.1fs continuous wait · Ready for 3-frame AI review",
                    screening.dwellSeconds,
                )
                hasCandidate -> String.format(
                    Locale.US,
                    "Waiting %.1fs / %.0fs (No alert yet — cancels automatically if stood up)",
                    dwellSeconds,
                    screening.dwellSeconds,
                )
                else -> String.format(
                    Locale.US,
                    "Safe — Watching posture (%.0fs wait before AI check & family alert)",
                    screening.dwellSeconds,
                )
            }
            Text(
                text = statusLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            LinearProgressIndicator(
                progress = { if (fallTriggered) 1f else dwellProgress },
                color = when {
                    fallTriggered -> FallRed
                    hasCandidate -> BuildingAmber
                    else -> SafeGreen
                },
                trackColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )

            // Playback controls: single Replay when ended, Pause/Resume + Restart while playing
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (runEnded) {
                    Button(
                        onClick = { resetPassState(seekAndPlay = true) },
                        colors = if (fallTriggered) {
                            ButtonDefaults.buttonColors(containerColor = FallRed)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(text = "Replay", maxLines = 1, softWrap = false)
                    }
                } else {
                    Button(
                        onClick = {
                            if (exoPlayer.isPlaying) {
                                exoPlayer.pause()
                            } else {
                                exoPlayer.play()
                            }
                        },
                        colors = if (fallTriggered) {
                            ButtonDefaults.buttonColors(containerColor = FallRed)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = if (isPlaying) "Pause" else "Resume",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    OutlinedButton(
                        onClick = { resetPassState(seekAndPlay = true) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Restart", maxLines = 1, softWrap = false)
                    }
                }
                if (onClose != null) {
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Close", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

private fun buildOutcomeReason(
    triggered: Boolean,
    triggeredAtSec: Double?,
    maxDwellSec: Double,
    dwellThresholdSec: Double,
    cuesSeen: Set<FallCueReason>,
): String {
    if (triggered) {
        val atStr = String.format(Locale.US, "%.1fs", triggeredAtSec ?: 0.0)
        val cueDesc = when {
            cuesSeen.contains(FallCueReason.HEIGHT_DROP_SLUMP) && cuesSeen.contains(FallCueReason.HORIZONTAL_POSTURE) ->
                "wall-slump & floor fall"
            cuesSeen.contains(FallCueReason.HEIGHT_DROP_SLUMP) -> "low wall-slump"
            else -> "horizontal fall"
        }
        return String.format(
            Locale.US,
            "ALERT TRIGGERED at %s — %s stayed down ≥ %.0fs → 3-frame AI check → Notify family.",
            atStr,
            cueDesc.replaceFirstChar { it.uppercase() },
            dwellThresholdSec,
        )
    }

    return if (maxDwellSec > 0.3) {
        String.format(
            Locale.US,
            "No Alert Sent — Stood back up before %.0fs wait (max %.1fs). Family was NOT notified.",
            dwellThresholdSec,
            maxDwellSec,
        )
    } else {
        "No Alert Sent — Person stayed upright / normal activity. Family was NOT notified."
    }
}

private data class FrameInferenceResult(
    val activeDetections: List<PersonDetection>,
    val candidateDetections: Set<PersonDetection>,
    val excludedDetections: List<PersonDetection>,
    val cueReason: FallCueReason,
    val dwell: Double,
    val topRatio: Float,
    val inferenceMs: Long,
    val frameWidth: Int,
    val frameHeight: Int,
    val videoSec: Double,
    val triggeredNow: Boolean,
)
