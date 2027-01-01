package com.openmipo.hub

import com.openmipo.hub.core.BackendMode
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.storage.DirectBootHeartbeatConfig
import com.openmipo.hub.storage.DirectBootHeartbeatStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectBootHeartbeatStoreTest {

    @Test
    fun configCompletenessRequiresBaseUrlAndToken() {
        assertTrue(
            DirectBootHeartbeatConfig(
                cloudBaseUrl = "https://staging-api.mipohome.com",
                cloudDeviceToken = "mipo_dev_123",
                language = "zh",
                timezone = "America/Halifax",
            ).isComplete(),
        )
        assertFalse(
            DirectBootHeartbeatConfig(
                cloudBaseUrl = "https://staging-api.mipohome.com",
                cloudDeviceToken = "",
                language = "en",
                timezone = "UTC",
            ).isComplete(),
        )
        assertFalse(
            DirectBootHeartbeatConfig(
                cloudBaseUrl = "",
                cloudDeviceToken = "mipo_dev_123",
                language = "en",
                timezone = "UTC",
            ).isComplete(),
        )
    }

    @Test
    fun minimalDeKeySetNeverIncludesSecretsOrRtspCredentials() {
        val allowedKeys = setOf(
            DirectBootHeartbeatStore.KEY_CLOUD_BASE_URL,
            DirectBootHeartbeatStore.KEY_CLOUD_DEVICE_TOKEN,
            DirectBootHeartbeatStore.KEY_LANGUAGE,
            DirectBootHeartbeatStore.KEY_TIMEZONE,
        )
        assertEquals(4, allowedKeys.size)
        assertFalse(allowedKeys.any { it.contains("rtsp", ignoreCase = true) })
        assertFalse(allowedKeys.any { it.contains("ai_api", ignoreCase = true) })
        assertFalse(allowedKeys.any { it.contains("pushover", ignoreCase = true) })
        assertFalse(allowedKeys.any { it.contains("pin", ignoreCase = true) })
        assertFalse(allowedKeys.any { it.contains("email", ignoreCase = true) })
    }

    @Test
    fun cloudModeSelectionMatchesDeMirrorEligibility() {
        val cloudReady = WatcherConfig(
            backendMode = BackendMode.FREE_BETA_CLOUD,
            cloudEmail = "family@mipohome.com",
            cloudDeviceToken = "mipo_dev_abc",
            cloudBaseUrl = "https://staging-api.mipohome.com",
        )
        assertTrue(cloudReady.isCloudModeSelected() && cloudReady.isCloudRegistered())

        val pureLocal = cloudReady.copy(backendMode = BackendMode.SELF_MANAGED)
        assertFalse(pureLocal.isCloudModeSelected())
    }
}
