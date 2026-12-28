package com.openmipo.hub.vision

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Hardware-decoder-safe offscreen RTSP frame grabber backed by EGL14 + GLES20 + [SurfaceTexture].
 *
 * Why this replaces `ImageReader(YUV_420_888)` for Media3/ExoPlayer RTSP decoding:
 * - Qualcomm (`OMX.qcom.video.decoder.avc`, `c2.qti.*`), MediaTek, and Exynos hardware decoders
 *   output opaque vendor-compressed (e.g. UBWC) surfaces whose CPU planes can be `nullptr` on
 *   `ImageReader(YUV_420_888)`, causing an uncatchable native `SIGABRT` in `CheckJNI::NewDirectByteBuffer`.
 * - Decoding into `Surface(SurfaceTexture)` (`GL_TEXTURE_EXTERNAL_OES`) is the universal Android
 *   CTS hardware video path: hardware H.264/H.265 decoding stays 100% active, GPU handles YUV->RGB
 *   and downscaling to <=1280x720, skipped frames incur zero CPU readback, and `SurfaceImage.getPlanes()`
 *   is never called. The grabber keeps up to 1280x720 so the Web Admin live view and
 *   high-resolution verification crops retain more detail from 1080p RTSP streams.
 */
class GlSurfaceTextureFrameGrabber(
    width: Int,
    height: Int,
    private val minFrameIntervalMs: AtomicLong,
    private val isActiveCheck: () -> Boolean,
    private val onFrame: (CapturedFrame) -> Unit,
) : Closeable {

    val outputWidth: Int
    val outputHeight: Int

    private val glThread = HandlerThread("openmipo-rtsp-gl").apply { start() }
    private val glHandler = Handler(glThread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var oesTextureId: Int = 0
    private var programId: Int = 0
    private var aPositionLoc: Int = -1
    private var aTexCoordLoc: Int = -1
    private var uTexMatrixLoc: Int = -1

    private var surfaceTexture: SurfaceTexture? = null
    private var outputSurface: Surface? = null
    private var rgbaReadBuffer: ByteBuffer? = null
    private val texMatrix = FloatArray(16)
    private val lastFrameDeliveredAtMs = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    init {
        val (scaledW, scaledH) = computeScaledSize(width, height)
        outputWidth = scaledW
        outputHeight = scaledH

        val initLatch = CountDownLatch(1)
        var initError: Throwable? = null
        glHandler.post {
            try {
                initGlOnThread(scaledW, scaledH)
            } catch (t: Throwable) {
                initError = t
                releaseGlOnThread()
            } finally {
                initLatch.countDown()
            }
        }
        val finished = initLatch.await(3_000L, TimeUnit.MILLISECONDS)
        if (!finished || initError != null) {
            close()
            throw IllegalStateException(
                "Failed to initialize GLES SurfaceTexture grabber (${scaledW}x${scaledH})",
                initError,
            )
        }
    }

    val surface: Surface
        get() = checkNotNull(outputSurface) { "GlSurfaceTextureFrameGrabber already closed" }

    private fun initGlOnThread(width: Int, height: Int) {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        require(display != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
        val version = IntArray(2)
        require(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
        eglDisplay = display

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        require(
            EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null,
        ) { "eglChooseConfig failed" }
        val config = configs[0]!!

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE,
        )
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        require(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        eglContext = context

        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, width,
            EGL14.EGL_HEIGHT, height,
            EGL14.EGL_NONE,
        )
        val pbuffer = EGL14.eglCreatePbufferSurface(display, config, pbufferAttribs, 0)
        require(pbuffer != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
        eglSurface = pbuffer

        require(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) { "eglMakeCurrent failed" }

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        oesTextureId = texIds[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE,
        )

        programId = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")

        rgbaReadBuffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())

        val st = SurfaceTexture(oesTextureId)
        st.setDefaultBufferSize(width, height)
        st.setOnFrameAvailableListener({ onFrameAvailableOnGlThread() }, glHandler)
        surfaceTexture = st
        outputSurface = Surface(st)
    }

    private fun onFrameAvailableOnGlThread() {
        if (closed.get()) return
        val st = surfaceTexture ?: return
        try {
            // Always latch the latest hardware-decoded frame so MediaCodec's queue never stalls.
            st.updateTexImage()
        } catch (e: Exception) {
            Log.w(TAG, "updateTexImage skipped: ${e.javaClass.simpleName}")
            return
        }

        if (!isActiveCheck()) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val last = lastFrameDeliveredAtMs.get()
        if (nowElapsed - last < minFrameIntervalMs.get()) {
            return
        }
        lastFrameDeliveredAtMs.set(nowElapsed)

        val readBuf = rgbaReadBuffer ?: return
        try {
            st.getTransformMatrix(texMatrix)
            GLES20.glViewport(0, 0, outputWidth, outputHeight)
            GLES20.glUseProgram(programId)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
            GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)

            QUAD_POSITIONS.position(0)
            GLES20.glEnableVertexAttribArray(aPositionLoc)
            GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, QUAD_POSITIONS)

            QUAD_TEX_COORDS.position(0)
            GLES20.glEnableVertexAttribArray(aTexCoordLoc)
            GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, QUAD_TEX_COORDS)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glDisableVertexAttribArray(aPositionLoc)
            GLES20.glDisableVertexAttribArray(aTexCoordLoc)

            readBuf.clear()
            GLES20.glReadPixels(
                0,
                0,
                outputWidth,
                outputHeight,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                readBuf,
            )

            val lumaSample = sampleLumaGrid(readBuf, outputWidth, outputHeight)
            readBuf.rewind()
            val bitmap = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(readBuf)
            onFrame(
                CapturedFrame(
                    bitmap = bitmap,
                    width = outputWidth,
                    height = outputHeight,
                    timestampMs = System.currentTimeMillis(),
                    lumaSample = lumaSample,
                ),
            )
        } catch (e: Exception) {
            Log.w(TAG, "GLES RTSP frame readback error: ${e.javaClass.simpleName}")
        }
    }

    private fun sampleLumaGrid(rgba: ByteBuffer, width: Int, height: Int): ByteArray {
        val gridW = YuvFrameProcessor.LUMA_GRID_W
        val gridH = YuvFrameProcessor.LUMA_GRID_H
        val out = ByteArray(gridW * gridH)
        var idx = 0
        for (gy in 0 until gridH) {
            val y = ((gy + 0.5f) * height / gridH).toInt().coerceIn(0, height - 1)
            val rowOffset = y * width * 4
            for (gx in 0 until gridW) {
                val x = ((gx + 0.5f) * width / gridW).toInt().coerceIn(0, width - 1)
                val p = rowOffset + x * 4
                val r = rgba.get(p).toInt() and 0xFF
                val g = rgba.get(p + 1).toInt() and 0xFF
                val b = rgba.get(p + 2).toInt() and 0xFF
                val luma = (77 * r + 150 * g + 29 * b) shr 8
                out[idx++] = luma.toByte()
            }
        }
        return out
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val latch = CountDownLatch(1)
        val posted = glHandler.post {
            try {
                releaseGlOnThread()
            } finally {
                latch.countDown()
            }
        }
        if (posted) {
            latch.await(1_500L, TimeUnit.MILLISECONDS)
        }
        glThread.quitSafely()
    }

    private fun releaseGlOnThread() {
        try {
            surfaceTexture?.setOnFrameAvailableListener(null)
        } catch (_: Exception) {
        }
        try {
            outputSurface?.release()
        } catch (_: Exception) {
        }
        outputSurface = null
        try {
            surfaceTexture?.release()
        } catch (_: Exception) {
        }
        surfaceTexture = null

        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
        if (oesTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT,
            )
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            EGL14.eglTerminate(eglDisplay)
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
        rgbaReadBuffer = null
    }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (linkStatus[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("GLES program link failed: $log")
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("GLES shader compile failed: $log")
        }
        return shader
    }

    companion object {
        private const val TAG = "GlSurfaceTextureGrabber"
        private const val MAX_OUTPUT_WIDTH = 1280
        private const val MAX_OUTPUT_HEIGHT = 720

        fun computeScaledSize(srcW: Int, srcH: Int): Pair<Int, Int> {
            val safeW = srcW.coerceAtLeast(64)
            val safeH = srcH.coerceAtLeast(64)
            val scale = minOf(
                1.0f,
                MAX_OUTPUT_WIDTH.toFloat() / safeW.toFloat(),
                MAX_OUTPUT_HEIGHT.toFloat() / safeH.toFloat(),
            )
            val outW = ((safeW * scale).toInt() and 0x7FFFFFFE).coerceAtLeast(64)
            val outH = ((safeH * scale).toInt() and 0x7FFFFFFE).coerceAtLeast(64)
            return outW to outH
        }

        private val QUAD_POSITIONS: FloatBuffer = ByteBuffer
            .allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(
                floatArrayOf(
                    -1f, -1f, // bottom-left
                    1f, -1f,  // bottom-right
                    -1f, 1f,  // top-left
                    1f, 1f,   // top-right
                ),
            ).apply { position(0) }

        // Flip V so bottom-up glReadPixels directly yields upright top-down Bitmap rows.
        private val QUAD_TEX_COORDS: FloatBuffer = ByteBuffer
            .allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(
                floatArrayOf(
                    0f, 1f, // bottom-left -> video top-left
                    1f, 1f, // bottom-right -> video top-right
                    0f, 0f, // top-left -> video bottom-left
                    1f, 0f, // top-right -> video bottom-right
                ),
            ).apply { position(0) }

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """
    }
}
