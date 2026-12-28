package com.openmipo.hub.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

data class BufferedFrame(
    val timestampSeconds: Double,
    val jpegBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BufferedFrame) return false
        return timestampSeconds == other.timestampSeconds && jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int = 31 * timestampSeconds.hashCode() + jpegBytes.contentHashCode()
}

data class LabeledFrame(
    val label: String,
    val jpegBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LabeledFrame) return false
        return label == other.label && jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int = 31 * label.hashCode() + jpegBytes.contentHashCode()
}

/**
 * Rolling ring buffer of compressed JPEG snapshots sampled every ~1.0s (~24s window, ~400 KB RAM),
 * selecting 3 cross-event frames spanning Before Fall -> Onset/Drop -> Still Down after wait.
 */
class BurstFrameBuffer(
    private val burstFrames: Int = ScreeningConfig.DEFAULT_BURST_FRAMES,
    private val burstIntervalSeconds: Double = ScreeningConfig.DEFAULT_BURST_INTERVAL_SECONDS,
    private val captureIntervalSeconds: Double = DEFAULT_EVENT_CAPTURE_INTERVAL_SECONDS,
) {
    private val clampedBurstFrames = burstFrames.coerceIn(1, ScreeningConfig.MAX_BURST_FRAMES)
    private val maxItems: Int = maxOf(
        MIN_RING_CAPACITY,
        ceil((EVENT_HISTORY_SECONDS + 4.0) / captureIntervalSeconds.coerceAtLeast(0.25)).toInt(),
    )
    private val buffer = ArrayDeque<BufferedFrame>(maxItems)
    private var lastCapturedAt: Double = 0.0

    fun maybeAdd(nowSeconds: Double, encodeJpeg: () -> ByteArray) {
        if (buffer.isEmpty() || (nowSeconds - lastCapturedAt) >= captureIntervalSeconds) {
            add(BufferedFrame(nowSeconds, encodeJpeg()))
        }
    }

    fun add(frame: BufferedFrame) {
        if (buffer.size >= maxItems) {
            buffer.removeFirst()
        }
        buffer.addLast(frame)
        lastCapturedAt = frame.timestampSeconds
    }

    fun clear() {
        buffer.clear()
        lastCapturedAt = 0.0
    }

    fun size(): Int = buffer.size

    fun selectBurstFrames(
        currentJpeg: ByteArray,
        nowSeconds: Double,
    ): List<ByteArray> = selectBurstFrames(
        buffer = buffer.toList(),
        currentJpeg = currentJpeg,
        nowSeconds = nowSeconds,
        burstFrames = clampedBurstFrames,
        intervalSeconds = burstIntervalSeconds,
    )

    fun selectEventFrames(
        currentJpeg: ByteArray,
        nowSeconds: Double,
        dwellStartSeconds: Double?,
    ): List<LabeledFrame> = selectEventFrames(
        buffer = buffer.toList(),
        currentJpeg = currentJpeg,
        nowSeconds = nowSeconds,
        dwellStartSeconds = dwellStartSeconds,
    )

    /**
     * Returns up to [maxFrames] chronological pre-event snapshots ending at [nowSeconds]
     * (spanning roughly `-[windowSeconds]..0s`) for the 25-frame Web Admin action replay.
     */
    fun selectPreEventFrames(
        currentJpeg: ByteArray,
        nowSeconds: Double,
        windowSeconds: Double = DEFAULT_PRE_EVENT_WINDOW_SECONDS,
        maxFrames: Int = DEFAULT_PRE_EVENT_MAX_FRAMES,
    ): List<BufferedFrame> = selectPreEventFrames(
        buffer = buffer.toList(),
        currentJpeg = currentJpeg,
        nowSeconds = nowSeconds,
        windowSeconds = windowSeconds,
        maxFrames = maxFrames,
    )

    companion object {
        const val DEFAULT_EVENT_CAPTURE_INTERVAL_SECONDS = 1.0
        const val EVENT_HISTORY_SECONDS = 20.0
        const val MIN_RING_CAPACITY = 25
        const val DEFAULT_PRE_EVENT_WINDOW_SECONDS = 15.0
        const val DEFAULT_PRE_EVENT_MAX_FRAMES = 15
        const val DEFAULT_POST_EVENT_MAX_FRAMES = 10

        fun selectPreEventFrames(
            buffer: List<BufferedFrame>,
            currentJpeg: ByteArray,
            nowSeconds: Double,
            windowSeconds: Double = DEFAULT_PRE_EVENT_WINDOW_SECONDS,
            maxFrames: Int = DEFAULT_PRE_EVENT_MAX_FRAMES,
        ): List<BufferedFrame> {
            val cutoff = nowSeconds - windowSeconds
            val earlier = buffer
                .filter { it.timestampSeconds >= cutoff && it.timestampSeconds < nowSeconds - 0.1 }
                .sortedBy { it.timestampSeconds }
                .takeLast((maxFrames - 1).coerceAtLeast(0))
            return earlier + BufferedFrame(nowSeconds, currentJpeg)
        }

        /**
         * Selects 3 distinct chronological frames across the fall event:
         * 1. Before: ~2s prior to [dwellStartSeconds] (or -12s fallback)
         * 2. Onset: near [dwellStartSeconds] (or -5s fallback)
         * 3. Still Down: [currentJpeg] at [nowSeconds]
         */
        fun selectEventFrames(
            buffer: List<BufferedFrame>,
            currentJpeg: ByteArray,
            nowSeconds: Double,
            dwellStartSeconds: Double?,
        ): List<LabeledFrame> {
            val result = mutableListOf<LabeledFrame>()
            val eligible = buffer.withIndex()
                .filter { it.value.timestampSeconds < nowSeconds - 0.1 }

            if (eligible.isNotEmpty()) {
                val onsetAnchor = dwellStartSeconds?.coerceIn(nowSeconds - 18.0, nowSeconds - 1.0)
                    ?: (nowSeconds - 5.0)
                val beforeTarget = (dwellStartSeconds ?: (nowSeconds - 10.0)) - 2.0

                val beforePick = eligible.minByOrNull { abs(it.value.timestampSeconds - beforeTarget) }
                val onsetPick = eligible
                    .filter { it.index != beforePick?.index }
                    .minByOrNull { abs(it.value.timestampSeconds - onsetAnchor) }

                val chronological = listOfNotNull(beforePick, onsetPick)
                    .sortedBy { it.value.timestampSeconds }

                if (chronological.size == 2) {
                    val f1Delta = ((chronological[0].value.timestampSeconds - nowSeconds)).roundToInt().coerceAtMost(-1)
                    val f2Delta = ((chronological[1].value.timestampSeconds - nowSeconds)).roundToInt().coerceAtMost(-1)
                    result += LabeledFrame("${f1Delta}s Before", chronological[0].value.jpegBytes)
                    result += LabeledFrame("${f2Delta}s Onset", chronological[1].value.jpegBytes)
                } else if (chronological.size == 1) {
                    val f1Delta = ((chronological[0].value.timestampSeconds - nowSeconds)).roundToInt().coerceAtMost(-1)
                    result += LabeledFrame("${f1Delta}s Before", chronological[0].value.jpegBytes)
                }
            }

            result += LabeledFrame("0s Still Down", currentJpeg)
            return result
        }

        fun selectBurstFrames(
            buffer: List<BufferedFrame>,
            currentJpeg: ByteArray,
            nowSeconds: Double,
            burstFrames: Int = ScreeningConfig.DEFAULT_BURST_FRAMES,
            intervalSeconds: Double = ScreeningConfig.DEFAULT_BURST_INTERVAL_SECONDS,
        ): List<ByteArray> {
            val count = maxOf(1, minOf(burstFrames, ScreeningConfig.MAX_BURST_FRAMES))
            if (count == 1 || buffer.isEmpty()) {
                return listOf(currentJpeg)
            }

            val selectedIndices = mutableListOf<Int>()
            val earlierFrames = mutableListOf<ByteArray>()

            for (offsetIdx in (count - 1) downTo 1) {
                val targetTs = nowSeconds - offsetIdx * intervalSeconds
                var bestIdx: Int? = null
                var bestDiff = Double.POSITIVE_INFINITY

                for (i in buffer.indices) {
                    if (i in selectedIndices) continue
                    val ts = buffer[i].timestampSeconds
                    if (ts >= nowSeconds - 0.1) continue
                    val diff = abs(ts - targetTs)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        bestIdx = i
                    }
                }

                if (bestIdx != null) {
                    selectedIndices += bestIdx
                    earlierFrames += buffer[bestIdx].jpegBytes
                }
            }

            earlierFrames += currentJpeg
            return earlierFrames
        }
    }
}
