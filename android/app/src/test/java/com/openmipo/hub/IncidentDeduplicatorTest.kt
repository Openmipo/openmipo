package com.openmipo.hub

import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.DedupDecision
import com.openmipo.hub.core.IncidentDeduplicator
import org.junit.Assert.assertEquals
import org.junit.Test

class IncidentDeduplicatorTest {

    @Test
    fun eighteenRepeatedFailOpenTriggersCollapseToSingleAlert() {
        val dedup = IncidentDeduplicator(
            recoveryResetSeconds = 10.0,
            failOpenBackoffSeconds = 300.0,
            reAlertWindowSeconds = 600.0,
        )
        var sentCount = 0
        for (i in 0 until 18) {
            val t = i * 30.0 // Simulates old 30s cooldown loop over 8.5 minutes
            dedup.observeFrame(isCandidate = true, nowSeconds = t)
            if (dedup.canTrigger(t, hasOpenEscalation = false) == DedupDecision.ALLOW) {
                sentCount += 1
                dedup.recordDispatched(t, AiVerdict.UNAVAILABLE_FAIL_OPEN)
            }
        }
        // Only t=0 allowed; t=30..270 hit fail-open backoff; t=300..510 hit same-episode latch
        assertEquals(1, sentCount)
    }

    @Test
    fun suppressesWhileOpenEscalationExists() {
        val dedup = IncidentDeduplicator()
        assertEquals(
            DedupDecision.SUPPRESSED_ACTIVE_ESCALATION,
            dedup.canTrigger(nowSeconds = 100.0, hasOpenEscalation = true),
        )
    }

    @Test
    fun unlatchesAfterContinuousNonCandidateRecoveryForConfirmedFall() {
        val dedup = IncidentDeduplicator(
            recoveryResetSeconds = 10.0,
            failOpenBackoffSeconds = 300.0,
            reAlertWindowSeconds = 600.0,
        )
        dedup.recordDispatched(nowSeconds = 100.0, aiVerdict = AiVerdict.CONFIRMED_SUSPECTED_FALL)
        assertEquals(
            DedupDecision.SUPPRESSED_SAME_EPISODE,
            dedup.canTrigger(nowSeconds = 120.0, hasOpenEscalation = false),
        )

        // Non-candidate for only 5s -> still latched
        dedup.observeFrame(isCandidate = false, nowSeconds = 120.0)
        dedup.observeFrame(isCandidate = false, nowSeconds = 125.0)
        assertEquals(
            DedupDecision.SUPPRESSED_SAME_EPISODE,
            dedup.canTrigger(nowSeconds = 126.0, hasOpenEscalation = false),
        )

        // Continuous non-candidate >= 10s -> clears latch for new real events
        dedup.observeFrame(isCandidate = false, nowSeconds = 131.0)
        assertEquals(
            DedupDecision.ALLOW,
            dedup.canTrigger(nowSeconds = 132.0, hasOpenEscalation = false),
        )
    }
}
