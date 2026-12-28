package com.openmipo.hub

import com.openmipo.hub.core.RtspCameraConfig
import com.openmipo.hub.core.VideoSourceType
import com.openmipo.hub.core.WatcherConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraSourcePolicyTest {

    private fun rtsp(enabled: Boolean = true, url: String = "rtsp://192.168.1.20/stream1") =
        RtspCameraConfig(id = "cam1", name = "Living Room", rtspUrl = url, enabled = enabled)

    @Test
    fun activeExternalCameraDisablesBuiltInCamera() {
        val config = WatcherConfig(
            useBuiltInCamera = true,
            videoSource = VideoSourceType.BUILT_IN_CAMERA,
            rtspCameras = listOf(rtsp()),
        ).enforceCameraSourcePolicy()

        assertFalse(config.useBuiltInCamera)
        assertEquals(VideoSourceType.RTSP, config.videoSource)
        assertTrue(config.hasActiveExternalCamera())
        assertFalse(config.requiresCameraFgs())
        assertEquals("1 RTSP Camera", config.activeSourceSummary())
    }

    @Test
    fun builtInCameraIsAllowedAsTrialWithoutExternalCamera() {
        val config = WatcherConfig(useBuiltInCamera = true).enforceCameraSourcePolicy()

        assertTrue(config.useBuiltInCamera)
        assertTrue(config.requiresCameraFgs())
        assertEquals("Built-in (Back)", config.activeSourceSummary())
        assertTrue(config.isReadyToMonitor())
    }

    @Test
    fun disabledOrBlankRtspCameraDoesNotBlockBuiltInCamera() {
        val disabled = WatcherConfig(useBuiltInCamera = true, rtspCameras = listOf(rtsp(enabled = false)))
            .enforceCameraSourcePolicy()
        val blankUrl = WatcherConfig(useBuiltInCamera = true, rtspCameras = listOf(rtsp(url = "   ")))
            .enforceCameraSourcePolicy()

        assertTrue(disabled.useBuiltInCamera)
        assertTrue(blankUrl.useBuiltInCamera)
    }

    @Test
    fun rtspOnlyConfigRemainsOnRtspPath() {
        val config = WatcherConfig(useBuiltInCamera = false, rtspCameras = listOf(rtsp()))
            .enforceCameraSourcePolicy()

        assertFalse(config.useBuiltInCamera)
        assertEquals(VideoSourceType.RTSP, config.videoSource)
        assertTrue(config.isReadyToMonitor())
        assertFalse(config.requiresCameraFgs())
    }
}
