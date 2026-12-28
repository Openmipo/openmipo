package com.openmipo.hub.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import android.view.Surface
import com.openmipo.hub.core.SensitivityPreset
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.sin

/**
 * Generates and caches 3 distinct, copyright-free multi-scene H.264 MP4 demo clips from bundled
 * original `assets/demo_scenes/` JPEGs using Android's hardware-first `MediaCodec` surface encoder.
 *
 * Each sensitivity mode plays its own tailored scenario so users immediately understand the tradeoff:
 * - CONSERVATIVE (8.5s): Standing -> brief 3.5s fall -> stood back up -> NO ALERT (below 5.0s).
 * - BALANCED     (10.0s): Standing -> sitting/bending (ignored) -> 5.5s fall -> ALERT at 3.0s dwell.
 * - AGGRESSIVE   (8.5s): Standing -> sudden low slump/collapse -> FAST ALERT at 1.5s dwell.
 */
object DemoVideoGenerator {
    private const val TAG = "OpenMipo"
    private const val MIN_VALID_BYTES = 10_000L

    const val VIDEO_WIDTH = 640
    const val VIDEO_HEIGHT = 368
    const val FPS = 15
    private const val BITRATE_BPS = 900_000
    private const val I_FRAME_INTERVAL_SEC = 1
    private const val FRAME_DURATION_US = 1_000_000L / FPS
    private const val DRAIN_TIMEOUT_US = 10_000L

    private data class SceneSegment(
        val assetPath: String,
        val banner: String,
        val frameCount: Int,
    )

    private data class DemoSpec(
        val cacheFileName: String,
        val title: String,
        val segments: List<SceneSegment>,
    ) {
        val totalFrames: Int get() = segments.sumOf { it.frameCount }
        val durationMs: Long get() = (totalFrames * 1000L) / FPS
    }

    private fun specForPreset(preset: SensitivityPreset): DemoSpec = when (preset) {
        SensitivityPreset.CONSERVATIVE -> DemoSpec(
            cacheFileName = "openmipo_demo_conservative_v2.mp4",
            title = "Conservative Demo · Brief Fall (No Alert)",
            segments = listOf(
                SceneSegment(
                    assetPath = "demo_scenes/scene_1_standing.jpg",
                    banner = "Conservative · Standing Upright (Safe)",
                    frameCount = 30, // 2.0s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_3_fallen.jpg",
                    banner = "Brief Fall (3.5s) · Waiting for 5.0s Threshold...",
                    frameCount = 53, // 3.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_4_recovered.jpg",
                    banner = "Stood Up in 3.5s · No Alert (Below 5.0s)",
                    frameCount = 45, // 3.0s
                ),
            ),
        )

        SensitivityPreset.BALANCED -> DemoSpec(
            cacheFileName = "openmipo_demo_balanced_v2.mp4",
            title = "Balanced Demo · Sustained Fall Alert",
            segments = listOf(
                SceneSegment(
                    assetPath = "demo_scenes/scene_1_standing.jpg",
                    banner = "Balanced · Standing Upright (Safe)",
                    frameCount = 30, // 2.0s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_2_bending.jpg",
                    banner = "Sitting / Bending · Ignored Safely",
                    frameCount = 38, // 2.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_3_fallen.jpg",
                    banner = "Sustained Fall on Floor · Alert at 3.0s",
                    frameCount = 67, // 4.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_3_fallen.jpg",
                    banner = "Fall Confirmed (3.0s Threshold Reached)",
                    frameCount = 15, // 1.0s
                ),
            ),
        )

        SensitivityPreset.AGGRESSIVE -> DemoSpec(
            cacheFileName = "openmipo_demo_sensitive_v2.mp4",
            title = "Sensitive Demo · Fast Slump Alert",
            segments = listOf(
                SceneSegment(
                    assetPath = "demo_scenes/scene_1_standing.jpg",
                    banner = "Sensitive · Standing Upright (Safe)",
                    frameCount = 30, // 2.0s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_5_slump.jpg",
                    banner = "Sudden Slump / Low Collapse · Fast 1.5s Alert",
                    frameCount = 53, // 3.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_4_recovered.jpg",
                    banner = "Fast Alert Already Triggered at 1.5s",
                    frameCount = 45, // 3.0s
                ),
            ),
        )
    }

    fun demoTitleForPreset(preset: SensitivityPreset): String = specForPreset(preset).title

    fun unifiedDemoTitle(): String = "Unified Fall Detection Demo"

    @Synchronized
    fun ensureUnifiedDemoVideo(context: Context): File {
        val spec = DemoSpec(
            cacheFileName = "openmipo_demo_unified_v3.mp4",
            title = unifiedDemoTitle(),
            segments = listOf(
                SceneSegment(
                    assetPath = "demo_scenes/scene_1_standing.jpg",
                    banner = "Standing Upright · Safe",
                    frameCount = 38, // 2.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_2_bending.jpg",
                    banner = "Sitting / Bending · Normal Activity (Safe)",
                    frameCount = 37, // 2.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_6_wall_slump.jpg",
                    banner = "Wall-Slump Detected · Waiting 10s (No Alert Yet)",
                    frameCount = 53, // 3.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_3_fallen.jpg",
                    banner = "Still Down on Floor · Confirming 10s...",
                    frameCount = 112, // 7.5s
                ),
                SceneSegment(
                    assetPath = "demo_scenes/scene_3_fallen.jpg",
                    banner = "10s Met -> AI 3-Frame Check & Alert Family",
                    frameCount = 30, // 2.0s
                ),
            ),
        )
        val outFile = File(context.cacheDir, spec.cacheFileName)
        if (outFile.isFile && outFile.length() >= MIN_VALID_BYTES) {
            return outFile
        }
        return encodeSpec(context, spec, outFile)
    }

    @Synchronized
    fun ensureDemoVideoForPreset(context: Context, preset: SensitivityPreset): File {
        val spec = specForPreset(preset)
        val outFile = File(context.cacheDir, spec.cacheFileName)
        if (outFile.isFile && outFile.length() >= MIN_VALID_BYTES) {
            return outFile
        }
        return encodeSpec(context, spec, outFile)
    }

    private fun encodeSpec(context: Context, spec: DemoSpec, outFile: File): File {
        val tmpFile = File(context.cacheDir, "${spec.cacheFileName}.tmp")
        if (tmpFile.exists()) {
            tmpFile.delete()
        }

        val uniqueAssets = spec.segments.map { it.assetPath }.distinct()
        val bitmapCache = mutableMapOf<String, Bitmap>()
        var encoder: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            for (assetPath in uniqueAssets) {
                val bmp = context.assets.open(assetPath).use { input ->
                    BitmapFactory.decodeStream(input)
                } ?: throw IOException("Failed to decode bundled demo scene: $assetPath")
                bitmapCache[assetPath] = bmp
            }

            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                VIDEO_WIDTH,
                VIDEO_HEIGHT,
            ).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, BITRATE_BPS)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = encoder.createInputSurface()
            encoder.start()

            muxer = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = MediaCodec.BufferInfo()
            var trackIndex = -1
            var encodedFrameIndex = 0L

            val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 15, 23, 42)
                style = Paint.Style.FILL
            }
            val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 18f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
            val srcRect = Rect()
            val dstRect = Rect()

            fun drainEncoder(endOfStream: Boolean) {
                val codec = encoder ?: return
                val outMuxer = muxer ?: return
                if (endOfStream) {
                    codec.signalEndOfInputStream()
                }
                var idlePolls = 0
                while (true) {
                    val outputIndex = codec.dequeueOutputBuffer(bufferInfo, DRAIN_TIMEOUT_US)
                    when {
                        outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                            idlePolls++
                            if (idlePolls > 200) break
                        }
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) {
                                throw IOException("Encoder output format changed twice")
                            }
                            trackIndex = outMuxer.addTrack(codec.outputFormat)
                            outMuxer.start()
                            muxerStarted = true
                        }
                        outputIndex >= 0 -> {
                            idlePolls = 0
                            val encodedData = codec.getOutputBuffer(outputIndex)
                            if (encodedData != null && bufferInfo.size > 0) {
                                val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                if (!isConfig) {
                                    if (!muxerStarted) {
                                        throw IOException("Muxer has not started before frame write")
                                    }
                                    encodedData.position(bufferInfo.offset)
                                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                    bufferInfo.presentationTimeUs = encodedFrameIndex * FRAME_DURATION_US
                                    encodedFrameIndex++
                                    outMuxer.writeSampleData(trackIndex, encodedData, bufferInfo)
                                }
                            }
                            val sawEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(outputIndex, false)
                            if (sawEos) break
                        }
                    }
                }
            }

            var globalFrame = 0
            for (seg in spec.segments) {
                val bmp = bitmapCache[seg.assetPath]
                    ?: throw IOException("Missing decoded bitmap for ${seg.assetPath}")
                val cropMargin = 10
                val availSrcW = (bmp.width - cropMargin * 2).coerceAtLeast(1)
                val availSrcH = (bmp.height - cropMargin * 2).coerceAtLeast(1)
                for (localIdx in 0 until seg.frameCount) {
                    val elapsedSec = globalFrame.toFloat() / FPS.toFloat()
                    val panProgress = sin(globalFrame * 0.14)
                    val offsetX = (cropMargin + (panProgress * 6.0).toInt())
                        .coerceIn(0, (bmp.width - availSrcW).coerceAtLeast(0))
                    val offsetY = cropMargin.coerceIn(0, (bmp.height - availSrcH).coerceAtLeast(0))
                    srcRect.set(offsetX, offsetY, offsetX + availSrcW, offsetY + availSrcH)
                    dstRect.set(0, 0, VIDEO_WIDTH, VIDEO_HEIGHT)

                    val canvas: Canvas = inputSurface.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLACK)
                        canvas.drawBitmap(bmp, srcRect, dstRect, imgPaint)
                        canvas.drawRect(0f, 0f, VIDEO_WIDTH.toFloat(), 36f, hudBgPaint)
                        val label = String.format(Locale.US, "%04.1fs  |  %s", elapsedSec, seg.banner)
                        canvas.drawText(label, 12f, 24f, hudTextPaint)
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }
                    drainEncoder(endOfStream = false)
                    globalFrame++
                }
            }

            drainEncoder(endOfStream = true)

            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            muxer.release()
            muxer = null

            if (!tmpFile.isFile || tmpFile.length() < MIN_VALID_BYTES) {
                throw IOException("Generated demo video is unexpectedly small (${tmpFile.length()} bytes)")
            }
            if (outFile.exists()) {
                outFile.delete()
            }
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }

            Log.i(
                TAG,
                "Demo video ready: path=${outFile.name}, bytes=${outFile.length()}, durationMs=${spec.durationMs}, frames=$encodedFrameIndex",
            )
            return outFile
        } catch (t: Throwable) {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
            throw t
        } finally {
            bitmapCache.values.forEach { bmp ->
                if (!bmp.isRecycled) {
                    bmp.recycle()
                }
            }
            try {
                inputSurface?.release()
            } catch (_: Exception) {
                // Best-effort cleanup
            }
            try {
                encoder?.stop()
            } catch (_: Exception) {
                // Best-effort cleanup
            }
            try {
                encoder?.release()
            } catch (_: Exception) {
                // Best-effort cleanup
            }
            if (muxer != null) {
                try {
                    if (muxerStarted) {
                        muxer.stop()
                    }
                } catch (_: Exception) {
                    // Best-effort cleanup
                }
                try {
                    muxer.release()
                } catch (_: Exception) {
                    // Best-effort cleanup
                }
            }
        }
    }
}
