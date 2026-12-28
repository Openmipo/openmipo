package com.openmipo.hub

import com.openmipo.hub.core.DiscoveredDeviceKind
import com.openmipo.hub.core.DiscoveredLanDevice
import com.openmipo.hub.core.LanDeviceDeduplicator
import com.openmipo.hub.core.QrCodeEncoder
import com.openmipo.hub.core.QrLoginTokenManager
import com.openmipo.hub.core.RtspCameraConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrAndDeduplicationTest {

    @Test
    fun qrCodeEncoderMatchesIsoFormatBitsAndGeometry() {
        // ISO/IEC 18004 standard format bits for EC Level M: mask 0 -> 0x5412, mask 1 -> 0x5125
        assertEquals(0x5412, QrCodeEncoder.computeFormatBitsLevelM(0))
        assertEquals(0x5125, QrCodeEncoder.computeFormatBitsLevelM(1))

        val url = "http://192.168.1.192:8080/#qr=0123456789abcdef01234567"
        val qr = QrCodeEncoder.encode(url)
        assertTrue("Expected Version 4 (33x33) for 54-byte URL, got v${qr.version}", qr.version in 3..5)
        assertEquals(17 + 4 * qr.version, qr.size)

        // Verify all 3 finder pattern centers & outer rings are dark
        assertTrue(qr.isDark(0, 0))
        assertTrue(qr.isDark(3, 3))
        assertFalse(qr.isDark(1, 1))
        assertTrue(qr.isDark(0, qr.size - 1))
        assertTrue(qr.isDark(3, qr.size - 4))
        assertTrue(qr.isDark(qr.size - 1, 0))
        assertTrue(qr.isDark(qr.size - 4, 3))

        // Verify mandatory dark module at (4*version + 9, 8)
        assertTrue(qr.isDark(4 * qr.version + 9, 8))
    }

    @Test
    fun qrLoginTokenManagerRotatesAndExpiresCleanly() {
        var nowSec = 1_000L
        val mgr = QrLoginTokenManager(ttlSeconds = 900L, clockSec = { nowSec })

        val token1 = mgr.getOrRotateToken()
        assertEquals(24, token1.length)
        assertTrue(mgr.verifyToken(token1))
        assertFalse(mgr.verifyToken("wrong-token-123456789012"))

        // Still valid before expiry
        nowSec = 1_800L
        assertEquals(token1, mgr.getOrRotateToken())
        assertTrue(mgr.verifyToken(token1))

        // Expired after TTL
        nowSec = 1_901L
        assertFalse(mgr.verifyToken(token1))

        // Rotating produces a fresh valid token and invalidates the old one
        val token2 = mgr.getOrRotateToken()
        assertTrue(token2 != token1)
        assertTrue(mgr.verifyToken(token2))
        assertFalse(mgr.verifyToken(token1))
    }

    @Test
    fun lanDeviceDeduplicatorMatchesByHardwareUuidOrRtspHostIp() {
        val existing = listOf(
            RtspCameraConfig(
                id = "cam1",
                name = "Living Room",
                rtspUrl = "rtsp://mipo_user:p%40ss@192.168.1.158:554/stream2",
                enabled = true,
                hardwareUuid = "urn:uuid:tapo-c100-001",
            ),
            RtspCameraConfig(
                id = "cam2",
                name = "Hallway",
                rtspUrl = "rtsp://admin:secret@192.168.1.199/h264Preview_01_sub",
                enabled = true,
                hardwareUuid = "", // Manually added camera with no UUID
            ),
        )

        assertEquals("192.168.1.158", LanDeviceDeduplicator.extractHostFromRtspUrl(existing[0].rtspUrl))
        assertEquals("192.168.1.199", LanDeviceDeduplicator.extractHostFromRtspUrl(existing[1].rtspUrl))

        // Match by hardware UUID even if DHCP IP changed
        val dhcpMovedCam = DiscoveredLanDevice(
            ip = "192.168.1.210",
            brand = "Tapo",
            displayName = "TP-Link Tapo C100",
            hardwareUuid = "urn:uuid:tapo-c100-001",
            kind = DiscoveredDeviceKind.ONVIF_CAMERA,
        )
        assertEquals("Living Room", LanDeviceDeduplicator.findExistingMatch(dhcpMovedCam, existing)?.name)

        // Match manually added camera by IP even when discovered UUID is synthetic
        val manualIpCam = DiscoveredLanDevice(
            ip = "192.168.1.199",
            brand = "Reolink",
            displayName = "Reolink E1",
            hardwareUuid = "rtsp-192.168.1.199",
            kind = DiscoveredDeviceKind.RTSP_CAMERA,
        )
        assertEquals("Hallway", LanDeviceDeduplicator.findExistingMatch(manualIpCam, existing)?.name)

        // Genuinely new camera does not match
        val brandNewCam = DiscoveredLanDevice(
            ip = "192.168.1.222",
            brand = "Tapo",
            displayName = "TP-Link Tapo C120",
            hardwareUuid = "urn:uuid:tapo-c120-new",
            kind = DiscoveredDeviceKind.ONVIF_CAMERA,
        )
        assertNull(LanDeviceDeduplicator.findExistingMatch(brandNewCam, existing))
        assertNotNull(LanDeviceDeduplicator.findExistingMatch(dhcpMovedCam, existing))
    }
}
