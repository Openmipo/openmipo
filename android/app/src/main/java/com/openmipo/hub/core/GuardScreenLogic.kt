package com.openmipo.hub.core

import kotlin.random.Random

/**
 * Pure-Kotlin helpers for Milestone 1.4 Guard Screen:
 * ambient-light / schedule night dimming, OLED 5-minute pixel shift,
 * dementia-friendly period labels, and 6-digit Admin PIN validation.
 */
object NightDimPolicy {
    const val DEFAULT_LUX_THRESHOLD = 8.0f

    fun shouldDim(
        ambientLux: Float?,
        hourOfDay: Int,
        nightStartHour: Int,
        nightEndHour: Int,
        luxThreshold: Float = DEFAULT_LUX_THRESHOLD,
    ): Boolean {
        if (ambientLux != null && ambientLux >= 0f) {
            return ambientLux <= luxThreshold
        }
        val h = ((hourOfDay % 24) + 24) % 24
        val start = ((nightStartHour % 24) + 24) % 24
        val end = ((nightEndHour % 24) + 24) % 24
        if (start == end) return false
        return if (start < end) {
            h in start until end
        } else {
            // Midnight-wrapping window, e.g., 22 -> 6
            h >= start || h < end
        }
    }
}

object PixelShiftCalculator {
    private val OFFSETS = listOf(
        0 to 0,
        6 to 4,
        -5 to 6,
        -6 to -4,
        5 to -6,
        3 to 5,
        -4 to -5,
    )

    fun offsetDp(fiveMinBucket: Int): Pair<Int, Int> {
        val idx = ((fiveMinBucket % OFFSETS.size) + OFFSETS.size) % OFFSETS.size
        return OFFSETS[idx]
    }
}

object GuardClockFormatter {
    fun formatPeriod(hourOfDay: Int, isChinese: Boolean = false): String {
        val h = ((hourOfDay % 24) + 24) % 24
        return if (isChinese) {
            when (h) {
                in 5..11 -> "上午"
                in 12..17 -> "下午"
                in 18..21 -> "晚上"
                else -> "夜间"
            }
        } else {
            when (h) {
                in 5..11 -> "Morning"
                in 12..17 -> "Afternoon"
                in 18..21 -> "Evening"
                else -> "Night"
            }
        }
    }
}

object AdminPinHelper {
    fun isValidPin(pin: String): Boolean =
        pin.length == 6 && pin.all { it.isDigit() }

    fun generateRandomPin(random: Random = Random.Default): String =
        random.nextInt(100_000, 1_000_000).toString()
}
