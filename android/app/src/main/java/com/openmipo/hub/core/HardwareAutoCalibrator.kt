package com.openmipo.hub.core

data class CalibratedProfile(
    val recommendedFps: Double,
    val targetWidth: Int,
    val targetHeight: Int,
    val tierLabel: String,
)

/**
 * Pure-Kotlin hardware auto-calibration policy choosing FPS and capture resolution
 * from a silent micro-benchmark so ordinary families never pick CPU/GPU/FPS manually.
 */
object HardwareAutoCalibrator {

    fun chooseProfile(averageInferenceMs: Long): CalibratedProfile {
        val safeMs = averageInferenceMs.coerceAtLeast(1L)
        return when {
            safeMs < 120L -> CalibratedProfile(
                recommendedFps = 2.0,
                targetWidth = 640,
                targetHeight = 480,
                tierLabel = "Fast",
            )
            safeMs <= 260L -> CalibratedProfile(
                recommendedFps = 1.5,
                targetWidth = 640,
                targetHeight = 480,
                tierLabel = "Balanced",
            )
            else -> CalibratedProfile(
                recommendedFps = 1.0,
                targetWidth = 480,
                targetHeight = 360,
                tierLabel = "Battery-Saver",
            )
        }
    }
}
