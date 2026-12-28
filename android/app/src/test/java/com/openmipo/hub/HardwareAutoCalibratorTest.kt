package com.openmipo.hub

import com.openmipo.hub.core.DwellTracker
import com.openmipo.hub.core.HardwareAutoCalibrator
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.ScreeningConfig
import com.openmipo.hub.core.SensitivityPreset
import com.openmipo.hub.core.YoloOnnxParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareAutoCalibratorTest {

    @Test
    fun selectsFastProfileUnder120ms() {
        val profile = HardwareAutoCalibrator.chooseProfile(85L)
        assertEquals(2.0, profile.recommendedFps, 1e-6)
        assertEquals(640, profile.targetWidth)
        assertEquals(480, profile.targetHeight)
        assertEquals("Fast", profile.tierLabel)
    }

    @Test
    fun selectsBalancedProfileBetween120And260ms() {
        val low = HardwareAutoCalibrator.chooseProfile(120L)
        val high = HardwareAutoCalibrator.chooseProfile(260L)
        assertEquals(1.5, low.recommendedFps, 1e-6)
        assertEquals(1.5, high.recommendedFps, 1e-6)
        assertEquals("Balanced", low.tierLabel)
        assertEquals(640, high.targetWidth)
    }

    @Test
    fun selectsBatterySaverProfileAbove260ms() {
        val profile = HardwareAutoCalibrator.chooseProfile(278L)
        assertEquals(1.0, profile.recommendedFps, 1e-6)
        assertEquals(480, profile.targetWidth)
        assertEquals(360, profile.targetHeight)
        assertEquals("Battery-Saver", profile.tierLabel)
    }

    @Test
    fun sensitivityPresetsScaleMonotonically() {
        val cons = ScreeningConfig().applyPreset(SensitivityPreset.CONSERVATIVE)
        val bal = ScreeningConfig().applyPreset(SensitivityPreset.BALANCED)
        val agg = ScreeningConfig().applyPreset(SensitivityPreset.AGGRESSIVE)

        assertTrue(cons.confThreshold > bal.confThreshold && bal.confThreshold > agg.confThreshold)
        assertTrue(cons.aspectRatioThreshold > bal.aspectRatioThreshold && bal.aspectRatioThreshold > agg.aspectRatioThreshold)
        assertTrue(cons.dwellSeconds > bal.dwellSeconds && bal.dwellSeconds > agg.dwellSeconds)
    }

    @Test
    fun threePresetsProduceDistinctResultsOnDemoFallTimeline() {
        fun simulate(preset: SensitivityPreset): Double? {
            val cfg = ScreeningConfig().applyPreset(preset)
            val tracker = DwellTracker(graceSeconds = cfg.dwellGraceSeconds)
            var t = 0.0
            while (t <= 25.0) {
                val det = when {
                    // 0.0-2.5s standing upright (W/H = 0.50)
                    t < 2.5 -> PersonDetection(260f, 80f, 340f, 240f, confidence = 0.85f)
                    // 2.5-5.0s bending/sitting (W/H = 1.18)
                    t < 5.0 -> PersonDetection(230f, 120f, 360f, 230f, confidence = 0.78f)
                    // 5.0-17.0s fallen flat on floor (12.0s duration, W/H = 1.85)
                    t < 17.0 -> PersonDetection(150f, 190f, 446f, 350f, confidence = 0.82f)
                    // 17.0-25.0s recovered upright (W/H = 0.50)
                    else -> PersonDetection(260f, 80f, 340f, 240f, confidence = 0.85f)
                }
                val hasHoriz = YoloOnnxParser.hasHorizontalPerson(
                    detections = listOf(det),
                    aspectRatioThreshold = cfg.aspectRatioThreshold,
                    confThreshold = cfg.confThreshold,
                    frameWidth = 640,
                    frameHeight = 368,
                )
                val dwell = tracker.update(hasHoriz, t)
                if (dwell >= cfg.dwellSeconds) {
                    return t
                }
                t += 0.25
            }
            return null
        }

        val aggressiveTrigger = simulate(SensitivityPreset.AGGRESSIVE)
        val balancedTrigger = simulate(SensitivityPreset.BALANCED)
        val conservativeTrigger = simulate(SensitivityPreset.CONSERVATIVE)

        assertNotNull("Sensitive mode must trigger early on 12s fall timeline", aggressiveTrigger)
        assertNotNull("Balanced mode must trigger after ~10s fallen on 12s fall timeline", balancedTrigger)
        assertNull("Conservative mode must not trigger before 20s threshold", conservativeTrigger)
        assertTrue(
            "Sensitive ($aggressiveTrigger s) must trigger strictly earlier than Balanced ($balancedTrigger s)",
            aggressiveTrigger!! < balancedTrigger!!,
        )
    }
}
