package com.phms.app.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertDeliveryTest {
    private val t = 1_795_000_000_000L
    private val local = DeliveryChannel.LOCAL_NOTIFICATION
    private val sms = DeliveryChannel.DESIGNEE_SMS
    private val email = DeliveryChannel.DESIGNEE_EMAIL

    private fun rejects(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    @Test
    fun repeatedTransitionsAreRecordedOncePerIdentity() {
        val recorded = mutableSetOf<EventIdentity>()
        fun report(event: MonitoringEvent) = AlertDeduplication.decide(event) { it in recorded }.also {
            if (it == AlertDeduplication.Decision.RECORD) recorded += event.identity
        }
        val first = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", t, t)
        assertEquals(AlertDeduplication.Decision.RECORD, report(first))
        assertEquals(AlertDeduplication.Decision.ALREADY_RECORDED, report(first))
        assertEquals(AlertDeduplication.Decision.ALREADY_RECORDED, report(first.copy(detectedAt = t + 1)))
        assertEquals(AlertDeduplication.Decision.RECORD, report(first.copy(revision = t + 2))) // out -> in -> out.
        assertEquals(AlertDeduplication.Decision.RECORD, report(first.copy(userId = 2)))
        assertEquals(AlertDeduplication.Decision.RECORD, report(MonitoringEvent.MissedDose(1, 7, t, t)))
        assertEquals(AlertDeduplication.Decision.ALREADY_RECORDED, report(MonitoringEvent.MissedDose(1, 7, t, t + 60_000)))
        assertEquals(4, recorded.size)
    }

    @Test
    fun deliveryIdentityIsSeparateFromEventIdentity() {
        val event = MonitoringEvent.MissedDose(1, 7, t, t).identity
        val all = listOf(
            DeliveryIdentity(event, local, Recipient.Owner),
            DeliveryIdentity(event, sms, Recipient.Designee(5)),
            DeliveryIdentity(event, email, Recipient.Designee(5)),
            DeliveryIdentity(event, sms, Recipient.Designee(6))
        )
        assertEquals(4, all.toSet().size)
        assertEquals(listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:5", "DESIGNEE_EMAIL|contact:5", "DESIGNEE_SMS|contact:6"),
            all.map { it.targetKey })
        rejects { DeliveryIdentity(event, local, Recipient.Designee(5)) }
        rejects { DeliveryIdentity(event, sms, Recipient.Owner) }
        rejects { Recipient.Designee(0) }
    }

    @Test
    fun outcomesAreOnlyValidForTheirChannels() {
        assertTrue(DeliveryOutcome.PostedLocally.isValidFor(local))
        assertFalse(DeliveryOutcome.PostedLocally.isValidFor(sms)) // A local notification is never SMS proof...
        assertFalse(DeliveryOutcome.PostedLocally.isValidFor(email)) // ...nor e-mail proof.
        assertFalse(DeliveryOutcome.HandedOff.isValidFor(local))
        assertTrue(DeliveryOutcome.HandedOff.isValidFor(sms) && DeliveryOutcome.HandedOff.isValidFor(email))
        val policy = RetryPolicy()
        rejects { policy.next(sms, 1, DeliveryOutcome.PostedLocally, t) }
        rejects { policy.next(email, 1, DeliveryOutcome.PostedLocally, t) }
        rejects { policy.next(local, 1, DeliveryOutcome.HandedOff, t) }
        assertFalse(local.reachesDesignee)
    }

    @Test
    fun terminalStatesAreDistinct() {
        val policy = RetryPolicy(maxAttempts = 3)
        assertEquals(RetryPolicy.Next.Completed, policy.next(local, 1, DeliveryOutcome.PostedLocally, t))
        assertEquals(RetryPolicy.Next.Completed, policy.next(sms, 2, DeliveryOutcome.HandedOff, t))
        assertEquals(RetryPolicy.Next.Skipped(SkipCode.NOTIFICATIONS_DISABLED),
            policy.next(local, 1, DeliveryOutcome.Skipped(SkipCode.NOTIFICATIONS_DISABLED), t))
        assertEquals(RetryPolicy.Next.Exhausted, policy.next(email, 3, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), t))
        assertEquals(RetryPolicy.Next.RetryAt(t + 120_000), policy.next(email, 2, DeliveryOutcome.RetryableFailure(FailureCode.TIMEOUT), t))
    }

    @Test
    fun attemptCountsAreValidatedBeforeOutcomes() {
        val policy = RetryPolicy(maxAttempts = 3)
        // Invalid counts are rejected even for outcomes that would otherwise be terminal.
        for (attempts in listOf(0, -1, 4)) {
            rejects { policy.next(local, attempts, DeliveryOutcome.PostedLocally, t) }
            rejects { policy.next(sms, attempts, DeliveryOutcome.Skipped(SkipCode.NO_ADDRESS_FOR_CHANNEL), t) }
            rejects { policy.next(sms, attempts, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), t) }
        }
        rejects { policy.next(local, 1, DeliveryOutcome.PostedLocally, -1) }
        rejects { policy.delayAfter(0) }
        rejects { policy.delayAfter(-3) }
    }

    @Test
    fun backoffIsExponentialCappedAndOverflowSafe() {
        val policy = RetryPolicy(initialDelayMillis = 60_000, multiplier = 2, maxDelayMillis = 600_000, maxAttempts = 6)
        assertEquals(listOf(60_000L, 120_000L, 240_000L, 480_000L, 600_000L, 600_000L), (1..6).map { policy.delayAfter(it) })
        val huge = RetryPolicy(initialDelayMillis = Long.MAX_VALUE / 2, multiplier = 3, maxDelayMillis = Long.MAX_VALUE, maxAttempts = 100)
        assertEquals(Long.MAX_VALUE, huge.delayAfter(50))
        assertTrue((1..100).all { huge.delayAfter(it) > 0 })
        assertEquals(RetryPolicy.Next.RetryAt(Long.MAX_VALUE),
            huge.next(sms, 3, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), Long.MAX_VALUE - 10))
        assertEquals(Long.MAX_VALUE, huge.delayAfter(Int.MAX_VALUE)) // Returns once capped; does not loop forever.
        val defaults = RetryPolicy()
        assertTrue((1..defaults.maxAttempts).all { defaults.delayAfter(it) in defaults.initialDelayMillis..defaults.maxDelayMillis })
    }

    @Test
    fun multiplierOneIsConstantAndImmediateForAnyAttemptCount() {
        val constant = RetryPolicy(initialDelayMillis = 30_000, multiplier = 1, maxDelayMillis = 30_000, maxAttempts = Int.MAX_VALUE)
        assertEquals(30_000L, constant.delayAfter(1))
        assertEquals(30_000L, constant.delayAfter(Int.MAX_VALUE)) // Constant time: no loop over attempts.
        assertEquals(RetryPolicy.Next.RetryAt(t + 30_000),
            constant.next(sms, Int.MAX_VALUE - 1, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), t))
    }

    @Test
    fun invalidRetryPoliciesAreRejected() {
        rejects { RetryPolicy(initialDelayMillis = 0) }
        rejects { RetryPolicy(multiplier = 0) }
        rejects { RetryPolicy(initialDelayMillis = 10, maxDelayMillis = 5) }
        rejects { RetryPolicy(maxAttempts = 0) }
    }
}
