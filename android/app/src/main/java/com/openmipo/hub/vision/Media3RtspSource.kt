package com.openmipo.hub.vision

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.openmipo.hub.core.UrlMasker
import com.openmipo.hub.util.MipoLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Headless RTSP frame reader powered by AndroidX Media3 ExoPlayer + offscreen GLES2 SurfaceTexture.
 *
 * Key properties:
 * - Hardware-first video decoding (Qualcomm/MediaTek/Exynos/Tensor) via standard `SurfaceTexture`
 *   OES texture path, avoiding opaque-buffer `ImageReader(YUV_420_888)` JNI crashes.
 * - Logged per-device fallback to software decoding only after a verified decoder error.
 * - Disables camera audio track at the track-selector level (CPU savings + privacy).
 * - TCP-first with automatic fallback to UDP on transport errors (e.g. RTSP 461).
 * - Exponential-backoff auto-reconnect (2s -> 4s -> ... -> 30s) when Wi-Fi or camera drops.
 */
@OptIn(UnstableApi::class)
class Media3RtspSource(
    private val context: Context,
    private val rtspUrl: String,
) : VideoFrameSource {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var player: ExoPlayer? = null
    private var frameGrabber: GlSurfaceTextureFrameGrabber? = null
    private var currentWidth: Int = 0
    private var currentHeight: Int = 0

    private var currentUrl: String = ""
    private var activeTransport: RtspTransport = RtspTransport.TCP
    private var triedUdpFallback: Boolean = false
    private var useSoftwareDecoderFallback: Boolean = false
    private var backoffMs: Long = INITIAL_BACKOFF_MS
    private var reconnectRunnable: Runnable? = null
    private var stallWatchdogRunnable: Runnable? = null

    private val running = AtomicBoolean(false)
    private val minFrameIntervalMs = AtomicLong(333L)
    private val lastFrameAtElapsedMs = AtomicLong(0L)

    private var frameCallback: ((CapturedFrame) -> Unit)? = null
    private var statusCallback: ((String, String) -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null

    override fun start(
        minFrameIntervalMs: Long,
        onFrame: (CapturedFrame) -> Unit,
        onStatus: (statusMessage: String, transportLabel: String) -> Unit,
        onError: (errorMessage: String) -> Unit,
    ) {
        val cleanUrl = rtspUrl.trim()
        val clampedInterval = minFrameIntervalMs.coerceAtLeast(100L)
        this.minFrameIntervalMs.set(clampedInterval)
        this.running.set(true)

        mainHandler.post {
            teardownOnMainThread()
            if (!running.get()) return@post
            this.currentUrl = cleanUrl
            this.frameCallback = onFrame
            this.statusCallback = onStatus
            this.errorCallback = onError
            this.activeTransport = RtspTransport.TCP
            this.triedUdpFallback = false
            this.useSoftwareDecoderFallback = false
            this.backoffMs = INITIAL_BACKOFF_MS
            connectInternal()
        }
    }

    override fun updateFrameInterval(minFrameIntervalMs: Long) {
        this.minFrameIntervalMs.set(minFrameIntervalMs.coerceAtLeast(100L))
    }

    override fun stop() {
        running.set(false)
        mainHandler.post {
            teardownOnMainThread()
        }
    }

    private fun teardownOnMainThread() {
        cancelPendingReconnect()
        cancelStallWatchdog()
        releasePlayerAndGrabber()
    }

    private fun connectInternal() {
        if (!running.get()) return
        cancelPendingReconnect()
        cancelStallWatchdog()
        releasePlayerAndGrabber()
        lastFrameAtElapsedMs.set(SystemClock.elapsedRealtime())
        scheduleStallWatchdog()

        val maskedUrl = UrlMasker.mask(currentUrl)
        statusCallback?.invoke("Connecting ($activeTransport) to $maskedUrl", activeTransport.name)

        val trackSelector = DefaultTrackSelector(context.applicationContext).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
        }

        // Hardware-first decoding policy: prefer device hardware codecs by default for lower
        // CPU and heat, falling back to software decoding only after a verified decoder error.
        val renderersFactory = DefaultRenderersFactory(context.applicationContext)
            .setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder,
                )
                if (useSoftwareDecoderFallback) {
                    decoders.sortedBy { info -> if (info.softwareOnly) 0 else 1 }
                } else {
                    decoders
                }
            }

        val exoPlayer = ExoPlayer.Builder(context.applicationContext, renderersFactory)
            .setTrackSelector(trackSelector)
            .build()

        exoPlayer.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (!running.get()) return
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                val (targetW, targetH) = GlSurfaceTextureFrameGrabber.computeScaledSize(
                    videoSize.width,
                    videoSize.height,
                )
                MipoLog.i(
                    "[RTSP] Decoded video ${videoSize.width}x${videoSize.height} -> frame grabber ${targetW}x${targetH}",
                )
                if (targetW == currentWidth && targetH == currentHeight && frameGrabber != null) {
                    return
                }
                attachFrameGrabber(exoPlayer, videoSize.width, videoSize.height)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!running.get()) return
                when (playbackState) {
                    Player.STATE_READY -> {
                        backoffMs = INITIAL_BACKOFF_MS
                        statusCallback?.invoke(
                            "Streaming (${activeTransport.name})",
                            activeTransport.name,
                        )
                    }
                    Player.STATE_ENDED -> {
                        errorCallback?.invoke("RTSP stream ended; reconnecting...")
                        scheduleReconnect()
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!running.get()) return
                val causeChain = generateSequence<Throwable>(error) { it.cause }
                    .take(5)
                    .mapNotNull { it.message }
                    .joinToString(" | ")
                if (causeChain.contains("401")) {
                    errorCallback?.invoke("Wrong camera username or password (RTSP 401)")
                    scheduleReconnect()
                    return
                }
                val errorSummary = error.errorCodeName
                val isDecoderError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                if (isDecoderError && !useSoftwareDecoderFallback) {
                    useSoftwareDecoderFallback = true
                    Log.w(TAG, "Hardware RTSP decoder failed ($errorSummary); falling back to software decoder.")
                    statusCallback?.invoke(
                        "Hardware decoder issue ($errorSummary); switching to software fallback...",
                        activeTransport.name,
                    )
                    mainHandler.post {
                        if (running.get()) connectInternal()
                    }
                    return
                }
                if (activeTransport == RtspTransport.TCP && !triedUdpFallback) {
                    triedUdpFallback = true
                    activeTransport = RtspTransport.UDP
                    statusCallback?.invoke(
                        "TCP failed ($errorSummary); retrying over UDP...",
                        RtspTransport.UDP.name,
                    )
                    mainHandler.post {
                        if (running.get()) connectInternal()
                    }
                } else {
                    errorCallback?.invoke("RTSP error ($errorSummary); reconnecting in ${backoffMs / 1000}s")
                    scheduleReconnect()
                }
            }
        })

        val mediaSource = RtspMediaSource.Factory()
            .setForceUseRtpTcp(activeTransport == RtspTransport.TCP)
            .setTimeoutMs(RTSP_TIMEOUT_MS)
            .createMediaSource(MediaItem.fromUri(currentUrl))

        // Attach an initial offscreen GLES SurfaceTexture before prepare() so hardware MediaCodec
        // receives a standard OES texture surface immediately.
        attachFrameGrabber(exoPlayer, INITIAL_READER_WIDTH, INITIAL_READER_HEIGHT)

        exoPlayer.setMediaSource(mediaSource)
        exoPlayer.playWhenReady = true
        exoPlayer.prepare()
        player = exoPlayer
    }

    private fun attachFrameGrabber(exoPlayer: ExoPlayer, width: Int, height: Int) {
        val oldGrabber = frameGrabber
        val newGrabber = try {
            GlSurfaceTextureFrameGrabber(
                width = width,
                height = height,
                minFrameIntervalMs = minFrameIntervalMs,
                isActiveCheck = { running.get() },
                onFrame = { frame ->
                    if (running.get()) {
                        lastFrameAtElapsedMs.set(SystemClock.elapsedRealtime())
                        frameCallback?.invoke(frame)
                    } else {
                        frame.bitmap.recycle()
                    }
                },
            )
        } catch (e: Exception) {
            Log.e(TAG, "Unable to attach GLES RTSP surface: ${e.message}")
            errorCallback?.invoke("RTSP surface init failed (${e.javaClass.simpleName})")
            return
        }

        currentWidth = newGrabber.outputWidth
        currentHeight = newGrabber.outputHeight
        frameGrabber = newGrabber
        try {
            exoPlayer.setVideoSurface(newGrabber.surface)
        } finally {
            oldGrabber?.let { prev ->
                try {
                    prev.close()
                } catch (_: Exception) {
                    // Best-effort cleanup after surface swap
                }
            }
        }
    }

    private fun scheduleReconnect() {
        cancelPendingReconnect()
        cancelStallWatchdog()
        val delay = backoffMs
        backoffMs = minOf(MAX_BACKOFF_MS, backoffMs * 2L)
        val task = Runnable {
            if (running.get()) {
                // Alternate back to TCP on clean reconnect cycle so router hiccups prefer TCP again
                if (delay >= 8_000L) {
                    activeTransport = RtspTransport.TCP
                    triedUdpFallback = false
                }
                connectInternal()
            }
        }
        reconnectRunnable = task
        mainHandler.postDelayed(task, delay)
    }

    private fun cancelPendingReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun scheduleStallWatchdog() {
        cancelStallWatchdog()
        val check = object : Runnable {
            override fun run() {
                if (!running.get()) return
                if (reconnectRunnable != null) return
                val silentMs = SystemClock.elapsedRealtime() - lastFrameAtElapsedMs.get()
                if (silentMs >= SILENT_STALL_TIMEOUT_MS) {
                    val silentSec = (silentMs / 1000L).coerceAtLeast(1L)
                    MipoLog.w("[RTSP] No video frame received for ${silentSec}s (silent stall); forcing reconnect.")
                    errorCallback?.invoke("RTSP stream stalled (${silentSec}s without frames); reconnecting...")
                    scheduleReconnect()
                    return
                }
                mainHandler.postDelayed(this, STALL_WATCHDOG_CHECK_INTERVAL_MS)
            }
        }
        stallWatchdogRunnable = check
        mainHandler.postDelayed(check, STALL_WATCHDOG_CHECK_INTERVAL_MS)
    }

    private fun cancelStallWatchdog() {
        stallWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        stallWatchdogRunnable = null
    }

    private fun releasePlayerAndGrabber() {
        val activePlayer = player
        val activeGrabber = frameGrabber
        player = null
        frameGrabber = null
        currentWidth = 0
        currentHeight = 0

        try {
            activePlayer?.let { p ->
                try {
                    p.stop()
                    p.clearVideoSurface()
                    p.release()
                } catch (_: Exception) {
                    // Best-effort cleanup
                }
            }
        } finally {
            try {
                activeGrabber?.close()
            } catch (_: Exception) {
                // Best-effort cleanup
            }
        }
    }

    companion object {
        private const val TAG = "Media3RtspSource"
        private const val INITIAL_READER_WIDTH = 1280
        private const val INITIAL_READER_HEIGHT = 720
        private const val INITIAL_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val RTSP_TIMEOUT_MS = 10_000L
        private const val STALL_WATCHDOG_CHECK_INTERVAL_MS = 5_000L
        private const val SILENT_STALL_TIMEOUT_MS = 18_000L

        /**
         * One-shot helper used by the Setup UI to verify RTSP connectivity and grab one live frame.
         */
        suspend fun captureSingleTestFrame(
            context: Context,
            rtspUrl: String,
            timeoutMs: Long = 12_000L,
        ): Result<Pair<CapturedFrame, RtspTransport>> {
            val source = Media3RtspSource(context.applicationContext, rtspUrl)
            val resultDeferred = CompletableDeferred<Result<Pair<CapturedFrame, RtspTransport>>>()
            var latestTransport = RtspTransport.TCP
            var lastError = "Timed out waiting for first RTSP video frame"

            try {
                source.start(
                    minFrameIntervalMs = 200L,
                    onFrame = { frame ->
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.complete(Result.success(frame to latestTransport))
                        } else {
                            frame.bitmap.recycle()
                        }
                    },
                    onStatus = { _, transportLabel ->
                        latestTransport = if (transportLabel.equals("UDP", ignoreCase = true)) {
                            RtspTransport.UDP
                        } else {
                            RtspTransport.TCP
                        }
                    },
                    onError = { err ->
                        lastError = err
                    },
                )

                return withTimeoutOrNull(timeoutMs) {
                    resultDeferred.await()
                } ?: Result.failure(IllegalStateException(lastError))
            } finally {
                source.stop()
            }
        }
    }
}
