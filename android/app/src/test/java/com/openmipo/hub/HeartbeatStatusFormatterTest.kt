package com.openmipo.hub

import com.openmipo.hub.core.HeartbeatDisplayState
import com.openmipo.hub.core.HeartbeatStatusFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HeartbeatStatusFormatterTest {

    @Test
    fun resolvesAllStatesWithoutEverUsingNever() {
        val cases = listOf(
            HeartbeatStatusFormatter.resolve(false, false, "", null, "") to HeartbeatDisplayState.NOT_CONFIGURED,
            HeartbeatStatusFormatter.resolve(true, false, "", null, "") to HeartbeatDisplayState.PAUSED,
            HeartbeatStatusFormatter.resolve(true, true, "", null, "") to HeartbeatDisplayState.CHECKING_IN,
            HeartbeatStatusFormatter.resolve(true, true, "14:00:00", true, "OK (200)") to HeartbeatDisplayState.ONLINE,
            HeartbeatStatusFormatter.resolve(true, false, "14:00:00", true, "OK (200)") to HeartbeatDisplayState.PAUSED,
            HeartbeatStatusFormatter.resolve(true, true, "14:05:00", false, "pipeline=CAMERA_STALLED, http=OK") to HeartbeatDisplayState.DEGRADED,
            HeartbeatStatusFormatter.resolve(true, true, "14:05:00", false, "Network error: IOException") to HeartbeatDisplayState.UNREACHABLE,
            HeartbeatStatusFormatter.resolve(true, true, "Never", null, "") to HeartbeatDisplayState.CHECKING_IN,
        )
        for ((display, expectedState) in cases) {
            assertEquals(expectedState, display.state)
            assertFalse("Label must not contain Never: ${display.label}", display.label.contains("never", ignoreCase = true))
            assertFalse("Detail must not contain Never: ${display.detail}", display.detail.contains("never", ignoreCase = true))
        }
    }
}
