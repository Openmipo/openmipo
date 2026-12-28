package com.openmipo.hub

import com.openmipo.hub.core.ExclusionZone
import com.openmipo.hub.core.OverlayCoordinateMapper
import com.openmipo.hub.core.PersonDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayCoordinateMapperTest {

    @Test
    fun computesFitCenterForPortraitFrameInLandscapeAndPortraitViewports() {
        // Portrait frame (480x640) inside landscape viewport (1280x640) -> scale=1.0, offsetX=400, offsetY=0
        val landscape = OverlayCoordinateMapper.computeFitCenter(480, 640, 1280f, 640f)
        assertNotNull(landscape)
        assertEquals(1.0f, landscape!!.scale, 1e-4f)
        assertEquals(400f, landscape.offsetX, 1e-4f)
        assertEquals(0f, landscape.offsetY, 1e-4f)

        // Portrait frame (480x640) inside narrower/taller portrait viewport (960x1600) -> scale=2.0, offsetX=0, offsetY=160
        val portrait = OverlayCoordinateMapper.computeFitCenter(480, 640, 960f, 1600f)
        assertNotNull(portrait)
        assertEquals(2.0f, portrait!!.scale, 1e-4f)
        assertEquals(0f, portrait.offsetX, 1e-4f)
        assertEquals(160f, portrait.offsetY, 1e-4f)
    }

    @Test
    fun mapsBackCameraDetectionWithoutMirroring() {
        val det = PersonDetection(x1 = 60f, y1 = 100f, x2 = 180f, y2 = 400f, confidence = 0.85f)
        val mapped = OverlayCoordinateMapper.mapDetectionBox(
            detection = det,
            frameWidth = 480,
            frameHeight = 640,
            viewWidth = 960f,
            viewHeight = 1600f,
            mirrorHorizontally = false,
        )
        assertNotNull(mapped)
        assertEquals(120f, mapped!!.left, 1e-3f)
        assertEquals(360f, mapped.top, 1e-3f)
        assertEquals(360f, mapped.right, 1e-3f)
        assertEquals(960f, mapped.bottom, 1e-3f)
    }

    @Test
    fun mapsFrontCameraDetectionWithHorizontalMirroring() {
        val det = PersonDetection(x1 = 60f, y1 = 100f, x2 = 180f, y2 = 400f, confidence = 0.85f)
        // Mirrored around frameWidth=480: [300..420], scaled by 2.0 -> [600..840]
        val mapped = OverlayCoordinateMapper.mapDetectionBox(
            detection = det,
            frameWidth = 480,
            frameHeight = 640,
            viewWidth = 960f,
            viewHeight = 1600f,
            mirrorHorizontally = true,
        )
        assertNotNull(mapped)
        assertTrue(mapped!!.left <= mapped.right)
        assertEquals(600f, mapped.left, 1e-3f)
        assertEquals(360f, mapped.top, 1e-3f)
        assertEquals(840f, mapped.right, 1e-3f)
        assertEquals(960f, mapped.bottom, 1e-3f)
    }

    @Test
    fun mapsNormalizedExclusionZoneWithAndWithoutMirroring() {
        val sofa = ExclusionZone("sofa-1", "Sofa", x1 = 0.1f, y1 = 0.5f, x2 = 0.4f, y2 = 0.8f)

        val back = OverlayCoordinateMapper.mapNormalizedZone(
            zone = sofa,
            frameWidth = 400,
            frameHeight = 300,
            viewWidth = 800f,
            viewHeight = 600f,
            mirrorHorizontally = false,
        )
        assertNotNull(back)
        assertEquals(80f, back!!.left, 1e-3f)
        assertEquals(300f, back.top, 1e-3f)
        assertEquals(320f, back.right, 1e-3f)
        assertEquals(480f, back.bottom, 1e-3f)

        val front = OverlayCoordinateMapper.mapNormalizedZone(
            zone = sofa,
            frameWidth = 400,
            frameHeight = 300,
            viewWidth = 800f,
            viewHeight = 600f,
            mirrorHorizontally = true,
        )
        assertNotNull(front)
        // Mirrored normalized X: [0.6..0.9] -> [480..720]
        assertEquals(480f, front!!.left, 1e-3f)
        assertEquals(300f, front.top, 1e-3f)
        assertEquals(720f, front.right, 1e-3f)
        assertEquals(480f, front.bottom, 1e-3f)
    }

    @Test
    fun returnsNullOnInvalidDimensions() {
        val det = PersonDetection(0f, 0f, 100f, 100f, 0.9f)
        val zone = ExclusionZone("z", "Z", 0f, 0f, 0.5f, 0.5f)
        assertNull(OverlayCoordinateMapper.computeFitCenter(0, 640, 1000f, 1000f))
        assertNull(OverlayCoordinateMapper.computeFitCenter(480, -1, 1000f, 1000f))
        assertNull(OverlayCoordinateMapper.mapDetectionBox(det, 480, 640, 0f, 1000f))
        assertNull(OverlayCoordinateMapper.mapNormalizedZone(zone, 480, 640, 1000f, -5f))
    }
}
