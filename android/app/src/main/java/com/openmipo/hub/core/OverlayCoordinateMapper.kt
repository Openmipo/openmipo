package com.openmipo.hub.core

import kotlin.math.min

data class ViewportMapping(
    val offsetX: Float,
    val offsetY: Float,
    val scale: Float,
)

data class MappedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

data class MappedPoint(
    val x: Float,
    val y: Float,
)

/**
 * Pure-Kotlin coordinate mapper projecting upright image-space bounding boxes and normalized
 * exclusion zones onto a FIT_CENTER viewport (zero android.* imports for offline JVM tests).
 */
object OverlayCoordinateMapper {

    fun computeFitCenter(
        frameWidth: Int,
        frameHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
    ): ViewportMapping? {
        if (frameWidth <= 0 || frameHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            return null
        }
        val scale = min(viewWidth / frameWidth.toFloat(), viewHeight / frameHeight.toFloat())
        val contentWidth = frameWidth * scale
        val contentHeight = frameHeight * scale
        return ViewportMapping(
            offsetX = (viewWidth - contentWidth) * 0.5f,
            offsetY = (viewHeight - contentHeight) * 0.5f,
            scale = scale,
        )
    }

    fun mapDetectionBox(
        detection: PersonDetection,
        frameWidth: Int,
        frameHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
        mirrorHorizontally: Boolean = false,
    ): MappedBox? {
        val mapping = computeFitCenter(frameWidth, frameHeight, viewWidth, viewHeight) ?: return null
        val rawX1 = if (mirrorHorizontally) frameWidth - detection.x2 else detection.x1
        val rawX2 = if (mirrorHorizontally) frameWidth - detection.x1 else detection.x2
        val x1 = minOf(rawX1, rawX2).coerceIn(0f, frameWidth.toFloat())
        val x2 = maxOf(rawX1, rawX2).coerceIn(0f, frameWidth.toFloat())
        val y1 = minOf(detection.y1, detection.y2).coerceIn(0f, frameHeight.toFloat())
        val y2 = maxOf(detection.y1, detection.y2).coerceIn(0f, frameHeight.toFloat())
        return MappedBox(
            left = mapping.offsetX + x1 * mapping.scale,
            top = mapping.offsetY + y1 * mapping.scale,
            right = mapping.offsetX + x2 * mapping.scale,
            bottom = mapping.offsetY + y2 * mapping.scale,
        )
    }

    fun mapNormalizedZone(
        zone: ExclusionZone,
        frameWidth: Int,
        frameHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
        mirrorHorizontally: Boolean = false,
    ): MappedBox? {
        val mapping = computeFitCenter(frameWidth, frameHeight, viewWidth, viewHeight) ?: return null
        val n = zone.normalized()
        val nx1 = if (mirrorHorizontally) 1f - n.x2 else n.x1
        val nx2 = if (mirrorHorizontally) 1f - n.x1 else n.x2
        val left = minOf(nx1, nx2) * frameWidth
        val right = maxOf(nx1, nx2) * frameWidth
        val top = n.y1 * frameHeight
        val bottom = n.y2 * frameHeight
        return MappedBox(
            left = mapping.offsetX + left * mapping.scale,
            top = mapping.offsetY + top * mapping.scale,
            right = mapping.offsetX + right * mapping.scale,
            bottom = mapping.offsetY + bottom * mapping.scale,
        )
    }

    fun mapNormalizedZonePoints(
        zone: ExclusionZone,
        frameWidth: Int,
        frameHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
        mirrorHorizontally: Boolean = false,
    ): List<MappedPoint>? {
        val mapping = computeFitCenter(frameWidth, frameHeight, viewWidth, viewHeight) ?: return null
        val n = zone.normalized()
        return n.points.map { pt ->
            val nx = if (mirrorHorizontally) 1f - pt.x else pt.x
            MappedPoint(
                x = mapping.offsetX + nx * frameWidth * mapping.scale,
                y = mapping.offsetY + pt.y * frameHeight * mapping.scale,
            )
        }
    }

    fun mapPoint(
        x: Float,
        y: Float,
        frameWidth: Int,
        frameHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
        mirrorHorizontally: Boolean = false,
    ): MappedPoint? {
        val mapping = computeFitCenter(frameWidth, frameHeight, viewWidth, viewHeight) ?: return null
        val rawX = if (mirrorHorizontally) frameWidth - x else x
        val clampedX = rawX.coerceIn(0f, frameWidth.toFloat())
        val clampedY = y.coerceIn(0f, frameHeight.toFloat())
        return MappedPoint(
            x = mapping.offsetX + clampedX * mapping.scale,
            y = mapping.offsetY + clampedY * mapping.scale,
        )
    }
}
