package com.phms.app.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lease and clock boundaries of the pure delivery rules (Phase 2B review, Task 3). */
class DeliveryLeaseBoundaryTest {
    private val t = 1_795_000_000_000L
    private val policy = RetryPolicy(initialDelayMillis = 60_000, multiplier = 2, maxDelayMillis = 600_000, maxAttempts = 3)

    private fun pending(): DeliveryRecord {
        val event = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", t - 1_000, t)
        return DeliveryRules.initialRecords(EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(1))).single()
    }

    private fun claim(record: DeliveryRecord, now: Long, lease: Long = 30_000) = DeliveryRules.claim(record, now, lease, policy) as ClaimResult.Claimed

    @Test
    fun mayStartSendOnlyWithinTheCurrentAttemptsLease() {
        val first = claim(pending(), t)
        assertTrue(DeliveryRules.mayStartSend(first.record, first.token, t))
        assertTrue(DeliveryRules.mayStartSend(first.record, first.token, t + 29_999))
        assertFalse(DeliveryRules.mayStartSend(first.record, first.token, t + 30_000)) // Expired.
        assertFalse(DeliveryRules.mayStartSend(first.record, first.token, t - 1)) // Before the claim (clock rollback).
        val second = claim(first.record, t + 30_000)
        assertFalse(DeliveryRules.mayStartSend(second.record, first.token, t + 30_001)) // Superseded attempt.
        assertTrue(DeliveryRules.mayStartSend(second.record, second.token, t + 30_001))
        assertFalse(DeliveryRules.mayStartSend(pending(), first.token, t)) // Nothing in flight.
        val done = (DeliveryRules.complete(second.record, second.token, DeliveryOutcome.PostedLocally, t + 30_002, policy) as AttemptResult.Accepted).record
        assertFalse(DeliveryRules.mayStartSend(done, second.token, t + 30_003)) // Final.
    }

    @Test
    fun aLateResultIsAcceptedUntilAnotherAttemptIsClaimed() {
        val first = claim(pending(), t)
        val late = DeliveryRules.complete(first.record, first.token, DeliveryOutcome.PostedLocally, t + 90_000, policy)
        assertEquals(DeliveryState.Completed(1, DeliveryOutcome.PostedLocally, t + 90_000), (late as AttemptResult.Accepted).record.state)
        val second = claim(first.record, t + 30_000)
        val stale = DeliveryRules.complete(second.record, first.token, DeliveryOutcome.PostedLocally, t + 90_000, policy)
        assertEquals(RejectReason.STALE_ATTEMPT, (stale as AttemptResult.Rejected).reason)
    }

    @Test
    fun resultTimesBeforeTheClaimAreClampedToTheClaim() {
        val first = claim(pending(), t)
        for (outcome in listOf(DeliveryOutcome.PostedLocally, DeliveryOutcome.Skipped(SkipCode.NOTIFICATIONS_DISABLED))) {
            val state = (DeliveryRules.complete(first.record, first.token, outcome, t - 5_000, policy) as AttemptResult.Accepted).record.state
            assertEquals(t, when (state) {
                is DeliveryState.Completed -> state.at
                is DeliveryState.Skipped -> state.at
                else -> error("Unexpected $state")
            })
        }
        val retry = DeliveryRules.complete(first.record, first.token, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), 0, policy)
        assertEquals(DeliveryState.Pending(1, t + 60_000, FailureCode.TRANSIENT), (retry as AttemptResult.Accepted).record.state)
        val last = claim(claim(first.record, t + 30_000).record, t + 60_000) // Generation 3, the final attempt.
        val exhausted = DeliveryRules.complete(last.record, last.token, DeliveryOutcome.RetryableFailure(FailureCode.TIMEOUT), 1, policy)
        assertEquals(DeliveryState.Exhausted(3, t + 60_000), (exhausted as AttemptResult.Accepted).record.state)
    }

    @Test
    fun leaseArithmeticSaturatesAndTheLastInstantIsRejected() {
        assertEquals(DeliveryState.InFlight(1, t, Long.MAX_VALUE), claim(pending(), t, lease = Long.MAX_VALUE).record.state)
        assertEquals(DeliveryState.InFlight(1, Long.MAX_VALUE - 1, Long.MAX_VALUE), claim(pending(), Long.MAX_VALUE - 1).record.state)
        assertThrows(IllegalArgumentException::class.java) { DeliveryRules.claim(pending(), Long.MAX_VALUE, 30_000, policy) }
        assertThrows(IllegalArgumentException::class.java) { DeliveryRules.claim(pending(), -1, 30_000, policy) }
        assertThrows(IllegalArgumentException::class.java) { DeliveryRules.claim(pending(), t, 0, policy) }
    }
}
