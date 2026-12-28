package com.openmipo.hub

import com.openmipo.hub.core.BufferedFrame
import com.openmipo.hub.core.BurstFrameBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BurstFrameBufferTest {

    @Test
    fun selectsChronologicalThreeFrameBurstSpacedByInterval() {
        val buffer = (0..10).map { i ->
            val ts = 100.0 + i * 0.5
            BufferedFrame(ts, "frame_$i".toByteArray())
        }
        val current = "frame_now".toByteArray()
        val selected = BurstFrameBuffer.selectBurstFrames(
            buffer = buffer,
            currentJpeg = current,
            nowSeconds = 105.0,
            burstFrames = 3,
            intervalSeconds = 1.5,
        )

        assertEquals(3, selected.size)
        // Targets: 105.0 - 3.0 = 102.0 (index 4), 105.0 - 1.5 = 103.5 (index 7), and current
        assertArrayEquals("frame_4".toByteArray(), selected[0])
        assertArrayEquals("frame_7".toByteArray(), selected[1])
        assertArrayEquals(current, selected[2])
    }

    @Test
    fun singleFrameModeReturnsOnlyCurrentFrame() {
        val buffer = listOf(BufferedFrame(98.0, "old".toByteArray()))
        val current = "now".toByteArray()
        val selected = BurstFrameBuffer.selectBurstFrames(
            buffer = buffer,
            currentJpeg = current,
            nowSeconds = 100.0,
            burstFrames = 1,
            intervalSeconds = 1.5,
        )
        assertEquals(1, selected.size)
        assertArrayEquals(current, selected[0])
    }

    @Test
    fun emptyBufferFallsBackToCurrentFrame() {
        val current = "now".toByteArray()
        val selected = BurstFrameBuffer.selectBurstFrames(
            buffer = emptyList(),
            currentJpeg = current,
            nowSeconds = 100.0,
            burstFrames = 3,
            intervalSeconds = 1.5,
        )
        assertEquals(1, selected.size)
        assertArrayEquals(current, selected[0])
    }

    @Test
    fun ringBufferRespectsCaptureIntervalAndCapacity() {
        val ring = BurstFrameBuffer(
            burstFrames = 3,
            burstIntervalSeconds = 1.5,
            captureIntervalSeconds = 0.5,
        )
        var encodeCalls = 0
        ring.maybeAdd(10.0) { encodeCalls++; "a".toByteArray() }
        // Too soon (0.2s < 0.5s) -> skipped
        ring.maybeAdd(10.2) { encodeCalls++; "b".toByteArray() }
        // At 0.5s -> captured
        ring.maybeAdd(10.5) { encodeCalls++; "c".toByteArray() }

        assertEquals(2, encodeCalls)
        assertEquals(2, ring.size())
    }

    @Test
    fun selectsCrossEventThreeFramesSpanningBeforeOnsetAndStillDown() {
        // 15s timeline sampled every 1.0s; dwell started at t=104.0, triggered at t=114.0
        val buffer = (100..113).map { sec ->
            BufferedFrame(sec.toDouble(), "sec_$sec".toByteArray())
        }
        val current = "sec_114".toByteArray()
        val selected = BurstFrameBuffer.selectEventFrames(
            buffer = buffer,
            currentJpeg = current,
            nowSeconds = 114.0,
            dwellStartSeconds = 104.0,
        )

        assertEquals(3, selected.size)
        // Before target: 104.0 - 2.0 = 102.0 (-12s)
        assertArrayEquals("sec_102".toByteArray(), selected[0].jpegBytes)
        assertEquals("-12s Before", selected[0].label)
        // Onset target: 104.0 (-10s)
        assertArrayEquals("sec_104".toByteArray(), selected[1].jpegBytes)
        assertEquals("-10s Onset", selected[1].label)
        // Still Down: current (0s)
        assertArrayEquals(current, selected[2].jpegBytes)
        assertEquals("0s Still Down", selected[2].label)
    }

    @Test
    fun selectsChronologicalPreEventFramesCappedAt15ForActionReplay() {
        // 20s history sampled at 1 FPS (t=80..99) + current at t=100
        val buffer = (80..99).map { sec ->
            BufferedFrame(sec.toDouble(), "f_$sec".toByteArray())
        }
        val current = "f_100".toByteArray()
        val pre = BurstFrameBuffer.selectPreEventFrames(
            buffer = buffer,
            currentJpeg = current,
            nowSeconds = 100.0,
            windowSeconds = 15.0,
            maxFrames = 15,
        )
        assertEquals(15, pre.size)
        // Last frame must be current (t=100), preceded by the 14 closest frames (t=86..99)
        assertEquals(86.0, pre.first().timestampSeconds, 1e-6)
        assertEquals(100.0, pre.last().timestampSeconds, 1e-6)
        assertArrayEquals(current, pre.last().jpegBytes)
    }
}
