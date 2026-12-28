package com.openmipo.hub

import com.openmipo.hub.core.AlertMessageFormatter
import com.openmipo.hub.core.DiscoveredDeviceKind
import com.openmipo.hub.core.LocalizedAlertTemplates
import com.openmipo.hub.core.OnvifDiscoveryParser
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.vision.GlSurfaceTextureFrameGrabber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryAndI18nTest {

    @Test
    fun onvifProbeMatchExtractsBrandUuidAndPrefersSubStream() {
        val probeXml = """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:a="http://schemas.xmlsoap.org/ws/2004/08/addressing">
              <s:Body><d:ProbeMatches><d:ProbeMatch>
                <a:EndpointReference><a:Address>urn:uuid:tapo-c200-abc123</a:Address></a:EndpointReference>
                <d:Scopes>onvif://www.onvif.org/name/TP-Link%20Tapo%20C200 onvif://www.onvif.org/hardware/C200</d:Scopes>
                <d:XAddrs>http://192.168.1.55:2020/onvif/device_service</d:XAddrs>
              </d:ProbeMatch></d:ProbeMatches></s:Body>
            </s:Envelope>
        """.trimIndent()

        val dev = OnvifDiscoveryParser.parseProbeMatchXml(probeXml, "192.168.1.55")
        assertNotNull(dev)
        assertEquals("192.168.1.55", dev!!.ip)
        assertEquals("Tapo", dev.brand)
        assertEquals("TP-Link Tapo C200", dev.displayName)
        assertEquals("urn:uuid:tapo-c200-abc123", dev.hardwareUuid)
        assertEquals(DiscoveredDeviceKind.ONVIF_CAMERA, dev.kind)

        val profilesXml = """
            <trt:GetProfilesResponse>
              <trt:Profiles token="profile_1"><tt:Name>mainStream</tt:Name></trt:Profiles>
              <trt:Profiles token="profile_2"><tt:Name>subStream</tt:Name></trt:Profiles>
            </trt:GetProfilesResponse>
        """.trimIndent()
        assertEquals("profile_2", OnvifDiscoveryParser.selectPreferredProfileToken(profilesXml))

        val uriXml = "<trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>rtsp://192.168.1.55:554/stream2</tt:Uri></trt:MediaUri></trt:GetStreamUriResponse>"
        val rawUri = OnvifDiscoveryParser.parseStreamUri(uriXml)
        assertEquals("rtsp://192.168.1.55:554/stream2", rawUri)
        val authed = OnvifDiscoveryParser.injectCredentials(rawUri!!, "mipo_cam", "p@ss word")
        assertEquals("rtsp://mipo_cam:p%40ss%20word@192.168.1.55:554/stream2", authed)
    }

    @Test
    fun supportedLanguagesRenderWarmZeroJargonAlerts() {
        val forbidden = listOf("fail-open", "failover", "byok", "onnx", "xnnpack", "no aws", "zero aws", "openfallguard", "local model", "本地模型", "米宝", "米波")
        val langs = listOf("en", "zh")

        assertEquals("zh", LocalizedAlertTemplates.normalizeLang("zh-CN"))
        assertEquals("Simplified Chinese (简体中文)", LocalizedAlertTemplates.aiResponseLanguageName("zh-CN"))
        assertEquals("-12s 跌倒前", LocalizedAlertTemplates.localizeFrameLabel("-12s Before", "zh"))
        assertEquals("0s 仍未起身", LocalizedAlertTemplates.localizeFrameLabel("0s Still Down", "zh"))

        for (lang in langs) {
            val tpl = LocalizedAlertTemplates.forLanguage(lang)
            val msgs = listOf(
                AlertMessageFormatter.formatAiConfirmed(tpl, "Mom's Home", "Living Room", listOf("POSE"), 0.92, "On floor"),
                AlertMessageFormatter.formatProlongedDownOverride(tpl, "Mom's Home", "Hallway", listOf("POSE"), 165, 0.78, "Seated"),
                AlertMessageFormatter.formatAiFailOpen(tpl, "Mom's Home", "Kitchen", listOf("POSE"), "timeout"),
                AlertMessageFormatter.formatDirectNoAi(tpl, "Mom's Home", "Bedroom", listOf("POSE")),
                AlertMessageFormatter.formatManualSos(tpl, "Mom's Home", "Living Room"),
            )
            for (m in msgs) {
                val combined = "${m.title}\n${m.body}".lowercase()
                assertTrue("Expected home name in $lang alert", combined.contains("mom's home"))
                for (bad in forbidden) {
                    assertFalse("Forbidden jargon '$bad' in $lang alert: $combined", combined.contains(bad))
                }
                if (lang == "en") {
                    assertFalse("English alert must avoid clinical 'care': $combined", Regex("\\b(care|caregiver|guardian|bedside)\\b").containsMatchIn(combined))
                }
            }
        }
    }

    @Test
    fun builtInCameraDefaultsToOffAndRtspScalerPreservesAspect() {
        val defaultCfg = WatcherConfig()
        assertFalse("Built-in phone camera must default to OFF", defaultCfg.useBuiltInCamera)
        assertFalse("Default fresh config should not auto-start monitoring without a camera", defaultCfg.isReadyToMonitor())

        assertEquals(1280 to 720, GlSurfaceTextureFrameGrabber.computeScaledSize(1920, 1080))
        assertEquals(960 to 720, GlSurfaceTextureFrameGrabber.computeScaledSize(1280, 960))
        assertEquals(640 to 360, GlSurfaceTextureFrameGrabber.computeScaledSize(640, 360))
        assertEquals(320 to 240, GlSurfaceTextureFrameGrabber.computeScaledSize(320, 240))
    }
}
