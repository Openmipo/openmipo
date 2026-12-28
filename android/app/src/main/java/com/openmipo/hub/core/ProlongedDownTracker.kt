package com.openmipo.hub.core

data class ProlongedDownTrigger(
    val downDurationSeconds: Int,
    val priorAiConfidence: Double?,
    val priorAiReason: String?,
    val cues: List<String>,
)

/**
 * Pure-Kotlin Prolonged-Down Safety Override (Long-Lie Fallback).
 *
 * SAFETY INVARIANT:
 * When Vision AI initially dismisses a non-exclusion-zone fall candidate as `is_fall = false`
 * (`FILTERED_FALSE_POSITIVE`), this tracker keeps monitoring the incident.
 * - Occlusion (`allDetections.isEmpty()`) NEVER resets the timer or disarms tracking.
 * - Only confirmed upright recovery via [StandUpRecoveryTracker] disarms tracking.
 * - If the person stays continuously down past [overrideSeconds] (default `150s`, clamped
 *   `120..180s`), emits a single [ProlongedDownTrigger] so the hub can override the AI
 *   dismissal and alert caregivers with a fresh 3-frame collage and transparent explanation.
 */
class ProlongedDownTracker(
    private val overrideSeconds: Double = SafetyOverrideRules.DEFAULT_PROLONGED_DOWN_OVERRIDE_SECONDS,
    private val recoveryTracker: StandUpRecoveryTracker = StandUpRecoveryTracker(),
) {
    private var armed: Boolean = false
    private var downStartSec: Double = 0.0
    private var priorAiConfidence: Double? = null
    private var priorAiReason: String? = null
    private var cues: List<String> = emptyList()

    fun isArmed(): Boolean = armed

    fun armAfterAiDismissal(
        downStartSeconds: Double,
        aiConfidence: Double?,
        aiReason: String?,
        cues: List<String>,
    ) {
        armed = true
        downStartSec = downStartSeconds
        priorAiConfidence = aiConfidence
        priorAiReason = aiReason
        this.cues = cues
        recoveryTracker.reset()
    }

    fun observeFrame(allDetections: List<PersonDetection>, nowSeconds: Double): ProlongedDownTrigger? {
        if (!armed) return null

        // Confirmed upright recovery disarms without overriding.
        // Empty/occluded frames return false and NEVER reset downStartSec.
        if (recoveryTracker.observeFrame(allDetections, nowSeconds)) {
            reset()
            return null
        }

        val elapsed = (nowSeconds - downStartSec).coerceAtLeast(0.0)
        if (elapsed >= overrideSeconds) {
            val trigger = ProlongedDownTrigger(
                downDurationSeconds = elapsed.toInt(),
                priorAiConfidence = priorAiConfidence,
                priorAiReason = priorAiReason,
                cues = cues,
            )
            reset()
            return trigger
        }
        return null
    }

    fun reset() {
        armed = false
        downStartSec = 0.0
        priorAiConfidence = null
        priorAiReason = null
        cues = emptyList()
        recoveryTracker.reset()
    }

    companion object {
        /**
         * Safety-first gate for arming the 150s prolonged-down override after Vision AI dismissal:
         * - Always arm for pose-confirmed cues (`POSE_TORSO_HORIZONTAL`, `POSE_WALL_SLUMP`, `POSE_AXIAL_FALL`)
         *   and `HEIGHT_DROP_SLUMP` so a genuine fall misread by Vision AI still gets a safety check.
         * - For weak box-only `HORIZONTAL_POSTURE` (no torso pose confirmation), skip the 150s override
         *   when Vision AI dismissed with high confidence (`>= skipWeakCueAiConf`), preventing normal
         *   prolonged desk/chair sitting from forcing a false alarm email.
         */
        fun shouldArmAfterAiDismissal(
            cueReason: FallCueReason,
            aiConfidence: Double?,
            skipWeakCueAiConf: Double = SafetyOverrideRules.DEFAULT_OVERRIDE_SKIP_WEAK_CUE_AI_CONF,
        ): Boolean {
            if (cueReason == FallCueReason.HORIZONTAL_POSTURE &&
                aiConfidence != null &&
                aiConfidence >= skipWeakCueAiConf
            ) {
                return false
            }
            return true
        }
    }
}
