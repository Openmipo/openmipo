package com.openmipo.hub

import com.openmipo.hub.core.OrientationMapper
import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationMapperTest {

    @Test
    fun mapsCardinalAnglesToSurfaceRotations() {
        assertEquals(OrientationMapper.ROTATION_0, OrientationMapper.resolve(0, OrientationMapper.ROTATION_90))
        assertEquals(OrientationMapper.ROTATION_270, OrientationMapper.resolve(90, OrientationMapper.ROTATION_0))
        assertEquals(OrientationMapper.ROTATION_180, OrientationMapper.resolve(180, OrientationMapper.ROTATION_0))
        assertEquals(OrientationMapper.ROTATION_90, OrientationMapper.resolve(270, OrientationMapper.ROTATION_0))
    }

    @Test
    fun appliesHysteresisNearBoundaryAndKeepsRotationWhenFlat() {
        // From ROTATION_0 (center 0°), 55° is within 45+15=60° deadband -> stays ROTATION_0
        assertEquals(OrientationMapper.ROTATION_0, OrientationMapper.resolve(55, OrientationMapper.ROTATION_0))
        // Past 60° (e.g. 65°) -> switches to ROTATION_270
        assertEquals(OrientationMapper.ROTATION_270, OrientationMapper.resolve(65, OrientationMapper.ROTATION_0))

        // Flat on table (-1 / ORIENTATION_UNKNOWN) -> keeps last valid orientation
        assertEquals(OrientationMapper.ROTATION_90, OrientationMapper.resolve(-1, OrientationMapper.ROTATION_90))
    }
}
