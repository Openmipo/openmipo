package com.openmipo.hub

import com.openmipo.hub.core.AdminPinHelper
import com.openmipo.hub.core.GuardClockFormatter
import com.openmipo.hub.core.NightDimPolicy
import com.openmipo.hub.core.PixelShiftCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GuardScreenLogicTest {

    @Test
    fun nightDimPrefersAmbientLuxAndFallsBackToSchedule() {
        // Ambient lux present: dark room at 14:00 -> dims; bright room at 23:00 -> stays bright
        assertTrue(NightDimPolicy.shouldDim(ambientLux = 2f, hourOfDay = 14, nightStartHour = 22, nightEndHour = 6))
        assertFalse(NightDimPolicy.shouldDim(ambientLux = 40f, hourOfDay = 23, nightStartHour = 22, nightEndHour = 6))

        // No light sensor (null): wraps midnight cleanly 22..6
        assertTrue(NightDimPolicy.shouldDim(ambientLux = null, hourOfDay = 23, nightStartHour = 22, nightEndHour = 6))
        assertTrue(NightDimPolicy.shouldDim(ambientLux = null, hourOfDay = 2, nightStartHour = 22, nightEndHour = 6))
        assertFalse(NightDimPolicy.shouldDim(ambientLux = null, hourOfDay = 6, nightStartHour = 22, nightEndHour = 6))
        assertFalse(NightDimPolicy.shouldDim(ambientLux = null, hourOfDay = 15, nightStartHour = 22, nightEndHour = 6))
    }

    @Test
    fun pixelShiftCyclesOffsetsWithinSafeBounds() {
        val o0 = PixelShiftCalculator.offsetDp(0)
        val o1 = PixelShiftCalculator.offsetDp(1)
        assertNotEquals(o0, o1)
        for (i in 0..15) {
            val (x, y) = PixelShiftCalculator.offsetDp(i)
            assertTrue(x in -6..6 && y in -6..6)
        }
    }

    @Test
    fun periodFormatterAndAdminPinValidation() {
        assertEquals("Morning", GuardClockFormatter.formatPeriod(8, isChinese = false))
        assertEquals("下午", GuardClockFormatter.formatPeriod(15, isChinese = true))
        assertEquals("Night", GuardClockFormatter.formatPeriod(23, isChinese = false))

        assertTrue(AdminPinHelper.isValidPin("482910"))
        assertFalse(AdminPinHelper.isValidPin("12345"))
        assertFalse(AdminPinHelper.isValidPin("12345a"))
        val generated = AdminPinHelper.generateRandomPin(Random(42))
        assertTrue(AdminPinHelper.isValidPin(generated))
    }
}
