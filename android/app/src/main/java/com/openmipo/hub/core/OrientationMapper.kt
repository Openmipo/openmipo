package com.openmipo.hub.core

import kotlin.math.abs

/**
 * Pure-Kotlin mapper translating raw gravity-sensor orientation degrees (`0..359`, or `-1`
 * for `ORIENTATION_UNKNOWN`) into Android `Surface.ROTATION_*` integer constants:
 * - `0` (`ROTATION_0`): upright portrait (~0°)
 * - `3` (`ROTATION_270`): clockwise landscape (~90°)
 * - `2` (`ROTATION_180`): upside-down portrait (~180°)
 * - `1` (`ROTATION_90`): counter-clockwise landscape (~270°)
 *
 * Uses ±[hysteresisDegrees] deadband around the 45°/135°/225°/315° diagonals so tilted
 * devices never oscillate rapidly between portrait and landscape.
 */
object OrientationMapper {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3
    const val DEFAULT_HYSTERESIS_DEGREES = 15

    fun resolve(
        orientationDegrees: Int,
        currentSurfaceRotation: Int,
        hysteresisDegrees: Int = DEFAULT_HYSTERESIS_DEGREES,
    ): Int {
        if (orientationDegrees < 0) return currentSurfaceRotation
        val deg = ((orientationDegrees % 360) + 360) % 360
        val currentCenter = centerAngleFor(currentSurfaceRotation)
        val halfBand = (45 + hysteresisDegrees.coerceIn(0, 30))

        // Keep current orientation while within the hysteresis-widened band
        if (angularDistance(deg, currentCenter) <= halfBand) {
            return currentSurfaceRotation
        }

        return when {
            angularDistance(deg, 0) <= 45 -> ROTATION_0
            angularDistance(deg, 90) <= 45 -> ROTATION_270
            angularDistance(deg, 180) <= 45 -> ROTATION_180
            else -> ROTATION_90
        }
    }

    fun describeRotation(surfaceRotation: Int): String = when (surfaceRotation) {
        ROTATION_0 -> "Portrait (0°)"
        ROTATION_90 -> "Landscape (90°)"
        ROTATION_180 -> "Reverse Portrait (180°)"
        ROTATION_270 -> "Reverse Landscape (270°)"
        else -> "Rotation ($surfaceRotation)"
    }

    private fun centerAngleFor(surfaceRotation: Int): Int = when (surfaceRotation) {
        ROTATION_0 -> 0
        ROTATION_270 -> 90
        ROTATION_180 -> 180
        ROTATION_90 -> 270
        else -> 0
    }

    private fun angularDistance(a: Int, b: Int): Int {
        val diff = abs(a - b) % 360
        return if (diff > 180) 360 - diff else diff
    }
}
