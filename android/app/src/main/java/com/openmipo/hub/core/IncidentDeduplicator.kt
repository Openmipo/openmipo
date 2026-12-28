package com.openmipo.hub.core

enum class DedupDecision {
    ALLOW,
    SUPPRESSED_ACTIVE_ESCALATION,
    SUPPRESSED_SAME_EPISODE,
    SUPPRESSED_FAIL_OPEN_BACKOFF,
}

/**
 * Pure-Kotlin per-room anti-flood guard preventing repeated Pushover storms for a single
 * continuous fall posture or a misbehaving/unparseable Vision AI endpoint.
 *
 * Rules:
 * 1. If an escalation is already open for this room -> suppress (`SUPPRESSED_ACTIVE_ESCALATION`).
 * 2. Once an alert is dispatched for a room, latch the episode until non-candidate recovery
 *    lasts continuously for [recoveryResetSeconds] (default 10s), OR [reAlertWindowSeconds]
 *    (default 10 min) passes with no open escalation.
 * 3. If the last alert relied on `UNAVAILABLE_FAIL_OPEN`, enforce a [failOpenBackoffSeconds]
 *    (default 5 min) per-room backoff so broken AI never spams Pushover every 30s.
 */
class IncidentDeduplicator(
    private val recoveryResetSeconds: Double = DEFAULT_RECOVERY_RESET_SECONDS,
    private val failOpenBackoffSeconds: Double = DEFAULT_FAIL_OPEN_BACKOFF_SECONDS,
    private val reAlertWindowSeconds: Double = DEFAULT_RE_ALERT_WINDOW_SECONDS,
) {
    private var episodeLatched: Boolean = false
    private var lastDispatchedAtSec: Double = -9999.0
    private var lastDispatchedVerdict: AiVerdict? = null
    private var nonCandidateSinceSec: Double? = null

    fun observeFrame(isCandidate: Boolean, nowSeconds: Double) {
        if (isCandidate) {
            nonCandidateSinceSec = null
            return
        }
        if (episodeLatched) {
            val since = nonCandidateSinceSec
            if (since == null) {
                nonCandidateSinceSec = nowSeconds
            } else if ((nowSeconds - since) >= recoveryResetSeconds) {
                episodeLatched = false
                nonCandidateSinceSec = null
            }
        }
    }

    fun canTrigger(nowSeconds: Double, hasOpenEscalation: Boolean): DedupDecision {
        if (hasOpenEscalation) {
            return DedupDecision.SUPPRESSED_ACTIVE_ESCALATION
        }
        if (lastDispatchedVerdict == AiVerdict.UNAVAILABLE_FAIL_OPEN &&
            (nowSeconds - lastDispatchedAtSec) < failOpenBackoffSeconds
        ) {
            return DedupDecision.SUPPRESSED_FAIL_OPEN_BACKOFF
        }
        if (episodeLatched && (nowSeconds - lastDispatchedAtSec) < reAlertWindowSeconds) {
            return DedupDecision.SUPPRESSED_SAME_EPISODE
        }
        return DedupDecision.ALLOW
    }

    fun recordDispatched(nowSeconds: Double, aiVerdict: AiVerdict) {
        episodeLatched = true
        lastDispatchedAtSec = nowSeconds
        lastDispatchedVerdict = aiVerdict
        nonCandidateSinceSec = null
    }

    fun reset() {
        episodeLatched = false
        lastDispatchedAtSec = -9999.0
        lastDispatchedVerdict = null
        nonCandidateSinceSec = null
    }

    companion object {
        const val DEFAULT_RECOVERY_RESET_SECONDS = 10.0
        const val DEFAULT_FAIL_OPEN_BACKOFF_SECONDS = 300.0
        const val DEFAULT_RE_ALERT_WINDOW_SECONDS = 600.0
    }
}
