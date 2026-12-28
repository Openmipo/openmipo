package com.openmipo.hub.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Stitches 1–3 chronological JPEG frames **vertically (top-to-bottom)** onto a single compact
 * mobile-friendly JPEG collage (~652×1184 for three 16:9 frames, ~150–350 KB) with clear
 * timestamps/badges and a non-medical footer, keeping the payload well below Pushover's
 * 5,242,880-byte attachment limit while making every frame ~3× larger on phone screens.
 */
object CanvasCollageRenderer {
    private const val MAX_PANEL_WIDTH = 640
    private const val HEADER_HEIGHT = 48
    private const val FOOTER_HEIGHT = 34
    private const val GAP = 8
    private const val MAX_OUTPUT_BYTES = 4_500_000

    fun render(
        frames: List<ByteArray>,
        roomLabel: String,
        timestampLabel: String,
        frameLabels: List<String> = listOf("Before", "Onset", "Still Down"),
    ): ByteArray {
        val validFrames = frames.filter { it.isNotEmpty() }.take(3)
        if (validFrames.isEmpty()) return ByteArray(0)

        val decoded = mutableListOf<Bitmap>()
        var output: Bitmap? = null
        try {
            for (bytes in validFrames) {
                decodeDownsampled(bytes, MAX_PANEL_WIDTH)?.let { decoded += it }
            }
            if (decoded.isEmpty()) return ByteArray(0)

            val panelWidth = decoded.maxOf { it.width }.coerceIn(240, MAX_PANEL_WIDTH)
            val panelHeight = decoded.maxOf { it.height }.coerceIn(180, MAX_PANEL_WIDTH)
            val totalWidth = panelWidth + GAP * 2
            val totalHeight = HEADER_HEIGHT + decoded.size * panelHeight + (decoded.size + 1) * GAP + FOOTER_HEIGHT

            output = Bitmap.createBitmap(totalWidth, totalHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            canvas.drawColor(Color.rgb(20, 22, 28))

            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 22f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(200, 16, 18, 24)
            }
            val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(190, 195, 205)
                textSize = 17f
            }

            val maxTextWidth = (totalWidth - GAP * 4).toFloat()
            val headerText = fitTextToWidth("Mipo Home · $roomLabel · $timestampLabel", headerPaint, maxTextWidth)
            canvas.drawText(headerText, GAP * 2f, 32f, headerPaint)

            decoded.forEachIndexed { idx, bmp ->
                val left = GAP
                val top = HEADER_HEIGHT + GAP + idx * (panelHeight + GAP)
                val dstRect = Rect(left, top, left + panelWidth, top + panelHeight)
                canvas.drawBitmap(bmp, null, dstRect, null)

                val badge = "${idx + 1}/3 · ${frameLabels.getOrNull(idx) ?: "Frame ${idx + 1}"}"
                val textW = badgeTextPaint.measureText(badge)
                val pillRect = RectF(
                    left + 10f,
                    top + 10f,
                    (left + textW + 32f).coerceAtMost(left + panelWidth - 10f),
                    top + 42f,
                )
                canvas.drawRoundRect(pillRect, 10f, 10f, badgeBgPaint)
                canvas.drawText(badge, left + 20f, top + 33f, badgeTextPaint)
            }

            val footerText = fitTextToWidth(
                "Auxiliary home safety alert — not a medical device.",
                footerPaint,
                maxTextWidth,
            )
            canvas.drawText(
                footerText,
                GAP * 2f,
                totalHeight - 11f,
                footerPaint,
            )

            return compressUnderLimit(output, MAX_OUTPUT_BYTES)
        } finally {
            decoded.forEach { if (!it.isRecycled) it.recycle() }
            if (output != null && !output.isRecycled) output.recycle()
        }
    }

    private fun fitTextToWidth(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val origSize = paint.textSize
        var s = origSize
        while (s > 13f && paint.measureText(text) > maxWidth) {
            s -= 1f
            paint.textSize = s
        }
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 4 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end -= 1
        }
        return text.substring(0, end) + "…"
    }

    /**
     * Renders a single timestamped snapshot JPEG (used for Option A upright-recovery
     * follow-up photos and manual SOS frames) with safe downsampling and recycling.
     */
    fun renderSingleFrame(
        jpegBytes: ByteArray,
        headerText: String,
        badgeText: String,
    ): ByteArray {
        if (jpegBytes.isEmpty()) return ByteArray(0)
        var decoded: Bitmap? = null
        var output: Bitmap? = null
        try {
            decoded = decodeDownsampled(jpegBytes, MAX_PANEL_WIDTH) ?: return ByteArray(0)
            val panelWidth = decoded.width.coerceIn(240, MAX_PANEL_WIDTH)
            val panelHeight = decoded.height.coerceIn(180, MAX_PANEL_WIDTH)
            val totalWidth = panelWidth + GAP * 2
            val totalHeight = HEADER_HEIGHT + panelHeight + FOOTER_HEIGHT + GAP

            output = Bitmap.createBitmap(totalWidth, totalHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            canvas.drawColor(Color.rgb(20, 22, 28))

            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 22f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(200, 20, 83, 45)
            }
            val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(190, 195, 205)
                textSize = 18f
            }

            canvas.drawText(headerText, GAP * 2f, 32f, headerPaint)
            val dstRect = Rect(GAP, HEADER_HEIGHT, GAP + panelWidth, HEADER_HEIGHT + panelHeight)
            canvas.drawBitmap(decoded, null, dstRect, null)

            if (badgeText.isNotBlank()) {
                val textW = badgeTextPaint.measureText(badgeText)
                canvas.drawRect(
                    GAP + 8f,
                    HEADER_HEIGHT + 8f,
                    GAP + textW + 24f,
                    HEADER_HEIGHT + 38f,
                    badgeBgPaint,
                )
                canvas.drawText(badgeText, GAP + 16f, HEADER_HEIGHT + 30f, badgeTextPaint)
            }

            canvas.drawText(
                "Auxiliary home safety update — not a medical device.",
                GAP * 2f,
                totalHeight - 10f,
                footerPaint,
            )

            return compressUnderLimit(output, MAX_OUTPUT_BYTES)
        } finally {
            if (decoded != null && !decoded.isRecycled) decoded.recycle()
            if (output != null && !output.isRecycled) output.recycle()
        }
    }

    private fun decodeDownsampled(bytes: ByteArray, maxWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var inSampleSize = 1
        while (bounds.outWidth / (inSampleSize * 2) >= maxWidth) {
            inSampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            this.inSampleSize = max(1, inSampleSize)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun compressUnderLimit(bitmap: Bitmap, maxBytes: Int): ByteArray {
        val stream = ByteArrayOutputStream(200_000)
        for (quality in intArrayOf(80, 65, 50)) {
            stream.reset()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            if (stream.size() <= maxBytes) {
                return stream.toByteArray()
            }
        }
        return stream.toByteArray()
    }
}
