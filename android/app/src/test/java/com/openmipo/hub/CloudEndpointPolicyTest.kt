package com.openmipo.hub

import com.openmipo.hub.core.CloudEndpointPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class CloudEndpointPolicyTest {

    @Test
    fun debugAndStagingDefaultToStagingEndpoint() {
        assertEquals(
            "https://staging-api.mipohome.com",
            CloudEndpointPolicy.resolveDefaultBaseUrl(
                allowOverride = true,
                buildConfigUrl = "",
            ),
        )
        assertEquals(
            "https://staging-api.mipohome.com",
            CloudEndpointPolicy.resolveEffectiveBaseUrl(
                allowOverride = true,
                buildConfigUrl = "https://staging-api.mipohome.com",
                urlExplicitlyOverridden = false,
                savedUrl = "",
            ),
        )
        assertEquals(
            "https://staging-api.mipohome.com",
            CloudEndpointPolicy.resolveEffectiveBaseUrl(
                allowOverride = true,
                buildConfigUrl = "https://staging-api.mipohome.com",
                urlExplicitlyOverridden = false,
                savedUrl = "https://api.openmipo.com/",
            ),
        )
    }

    @Test
    fun debugOverrideWinsEvenWhenSavedUrlExists() {
        assertEquals(
            "http://192.0.2.10:8000",
            CloudEndpointPolicy.resolveEffectiveBaseUrl(
                allowOverride = true,
                buildConfigUrl = "http://192.0.2.10:8000/",
                urlExplicitlyOverridden = true,
                savedUrl = "https://staging-api.mipohome.com",
            ),
        )
    }

    @Test
    fun releaseBuildIsAlwaysPinnedToProduction() {
        assertEquals(
            "https://api.mipohome.com",
            CloudEndpointPolicy.resolveDefaultBaseUrl(
                allowOverride = false,
                buildConfigUrl = "http://evil.example:8000",
            ),
        )
        assertEquals(
            "https://api.mipohome.com",
            CloudEndpointPolicy.resolveEffectiveBaseUrl(
                allowOverride = false,
                buildConfigUrl = "https://staging-api.mipohome.com",
                urlExplicitlyOverridden = true,
                savedUrl = "http://192.0.2.10:8000",
            ),
        )
    }

    @Test
    fun gatewaySwitchInvalidatesTokenOnlyAcrossDifferentBackends() {
        assertEquals(
            true,
            CloudEndpointPolicy.shouldInvalidateTokenOnGatewaySwitch(
                savedUrl = "https://api.mipohome.com",
                effectiveUrl = "https://staging-api.mipohome.com",
            ),
        )
        assertEquals(
            true,
            CloudEndpointPolicy.shouldInvalidateTokenOnGatewaySwitch(
                savedUrl = "https://staging-api.mipohome.com",
                effectiveUrl = "http://192.0.2.10:8000",
            ),
        )
        assertEquals(
            false,
            CloudEndpointPolicy.shouldInvalidateTokenOnGatewaySwitch(
                savedUrl = "https://staging-api.mipohome.com/",
                effectiveUrl = "https://staging-api.mipohome.com",
            ),
        )
        assertEquals(
            false,
            CloudEndpointPolicy.shouldInvalidateTokenOnGatewaySwitch(
                savedUrl = "https://api.openmipo.com/",
                effectiveUrl = "https://api.mipohome.com",
            ),
        )
        assertEquals(
            false,
            CloudEndpointPolicy.shouldInvalidateTokenOnGatewaySwitch(
                savedUrl = "",
                effectiveUrl = "https://staging-api.mipohome.com",
            ),
        )
    }
}
