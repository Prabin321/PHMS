package com.phms.app.monitoring

import com.phms.app.vitals.VitalOutOfLimitEvent
import com.phms.app.vitals.VitalType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryAndMon004Test {
    private val t = 1_795_000_000_000L
    private val lease = 30_000L
    private val policy = RetryPolicy(initialDelayMillis = 60_000, multiplier = 2, maxDelayMillis = 600_000, maxAttempts = 3)
    private val transient = DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT)

    private fun rejects(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    private fun plan(owner: Long = 1, designees: Set<Long> = emptySet()): EventDeliveryPlan {
        val event = MonitoringEvent.VitalOutOfLimit(owner, 42, 0, "HEART_RATE", t - 1_000, t)
        return EventDeliveryPlan.forEvent(
            event, AuthorizedDesignees.fromOwnerScopedQuery(owner, designees),
            if (designees.isEmpty()) emptySet() else setOf(DeliveryChannel.DESIGNEE_SMS)
        )
    }

    private fun sms(): DeliveryRecord = DeliveryRules.initialRecords(plan(designees = setOf(5)))[1]

    private fun claimed(record: DeliveryRecord, now: Long) = DeliveryRules.claim(record, now, lease, policy) as ClaimResult.Claimed

    private fun accepted(result: AttemptResult) = (result as AttemptResult.Accepted).record

    @Test
    fun newPlansStartPendingAndAreClaimableAtDetectionTime() {
        val records = DeliveryRules.initialRecords(plan(designees = setOf(5)))
        assertEquals(listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:5"), records.map { it.identity.targetKey })
        assertTrue(records.all { it.state == DeliveryState.Pending(0, t) })
        assertTrue(records.all { DeliveryRules.isClaimable(it, t, policy) && !DeliveryRules.isClaimable(it, t - 1, policy) })
    }

    /** The reported defect: attempt 1's delayed result arriving after attempt 2 is due and then claimed. */
    @Test
    fun staleAttemptResultsAreRejectedAndCurrentOnesAccepted() {
        // Attempt 1 is claimed and fails: a retry is scheduled.
        val first = claimed(sms(), t)
        assertEquals(AttemptToken(first.record.identity, 1), first.token)
        val afterFailure = accepted(DeliveryRules.complete(first.record, first.token, transient, t + 1_000, policy))
        assertEquals(DeliveryState.Pending(1, t + 61_000, FailureCode.TRANSIENT), afterFailure.state)

        // Attempt 2 becomes due but is NOT claimed. Attempt 1's result replays:
        val dueNotClaimed = t + 61_000
        // - the same failure is a duplicate (no second retry consumed),
        assertEquals(AttemptResult.Duplicate(afterFailure), DeliveryRules.complete(afterFailure, first.token, transient, dueNotClaimed, policy))
        // - a delayed success from attempt 1 cannot complete the delivery,
        assertEquals(AttemptResult.Rejected(afterFailure, RejectReason.NO_ACTIVE_ATTEMPT),
            DeliveryRules.complete(afterFailure, first.token, DeliveryOutcome.HandedOff, dueNotClaimed, policy))
        // - a token for attempt 2, which was never claimed, has no active attempt.
        assertEquals(AttemptResult.Rejected(afterFailure, RejectReason.NO_ACTIVE_ATTEMPT),
            DeliveryRules.complete(afterFailure, AttemptToken(afterFailure.identity, 2), DeliveryOutcome.HandedOff, dueNotClaimed, policy))

        // Attempt 2 is explicitly claimed.
        val second = claimed(afterFailure, dueNotClaimed)
        assertEquals(2, second.token.generation)
        assertEquals(DeliveryState.InFlight(2, dueNotClaimed, dueNotClaimed + lease), second.record.state)
        // Attempt 1's results are now stale: a stale success cannot complete, a stale failure cannot consume a retry.
        assertEquals(AttemptResult.Rejected(second.record, RejectReason.STALE_ATTEMPT),
            DeliveryRules.complete(second.record, first.token, DeliveryOutcome.HandedOff, dueNotClaimed + 1, policy))
        assertEquals(AttemptResult.Rejected(second.record, RejectReason.STALE_ATTEMPT),
            DeliveryRules.complete(second.record, first.token, transient, dueNotClaimed + 1, policy))
        // Attempt 2's own result is accepted.
        val done = accepted(DeliveryRules.complete(second.record, second.token, DeliveryOutcome.HandedOff, dueNotClaimed + 2, policy))
        assertEquals(DeliveryState.Completed(2, DeliveryOutcome.HandedOff, dueNotClaimed + 2), done.state)
        // Duplicate completion is idempotent; a different result for the same attempt and a stale one are rejected.
        assertEquals(AttemptResult.Duplicate(done), DeliveryRules.complete(done, second.token, DeliveryOutcome.HandedOff, dueNotClaimed + 9, policy))
        assertEquals(AttemptResult.Rejected(done, RejectReason.NO_ACTIVE_ATTEMPT),
            DeliveryRules.complete(done, second.token, transient, dueNotClaimed + 9, policy))
        assertEquals(AttemptResult.Rejected(done, RejectReason.STALE_ATTEMPT),
            DeliveryRules.complete(done, first.token, DeliveryOutcome.HandedOff, dueNotClaimed + 9, policy))
    }

    @Test
    fun resultsWithoutAMatchingActiveAttemptAreRejected() {
        val pending = sms()
        // Nothing was ever claimed.
        assertEquals(AttemptResult.Rejected(pending, RejectReason.NO_ACTIVE_ATTEMPT),
            DeliveryRules.complete(pending, AttemptToken(pending.identity, 1), DeliveryOutcome.HandedOff, t, policy))
        // A token from another delivery.
        val local = DeliveryRules.initialRecords(plan(designees = setOf(5)))[0]
        val claimedSms = claimed(pending, t)
        assertEquals(AttemptResult.Rejected(claimedSms.record, RejectReason.WRONG_DELIVERY),
            DeliveryRules.complete(claimedSms.record, AttemptToken(local.identity, 1), DeliveryOutcome.HandedOff, t, policy))
        // A generation ahead of the one in flight.
        assertEquals(AttemptResult.Rejected(claimedSms.record, RejectReason.NO_ACTIVE_ATTEMPT),
            DeliveryRules.complete(claimedSms.record, AttemptToken(pending.identity, 2), DeliveryOutcome.HandedOff, t, policy))
    }

    @Test
    fun claimsRespectDueTimesLeasesAndFinalStates() {
        val pending = sms()
        assertEquals(ClaimResult.NotDue(pending), DeliveryRules.claim(pending, t - 1, lease, policy))
        val first = claimed(pending, t)
        // A second worker cannot claim while the lease holds.
        assertEquals(ClaimResult.AlreadyClaimed(first.record), DeliveryRules.claim(first.record, t + lease - 1, lease, policy))
        // After the lease expires the attempt counts as made; the next claim is generation 2.
        val recovered = claimed(first.record, t + lease)
        assertEquals(2, recovered.token.generation)
        // The expired holder's late result is stale.
        assertEquals(AttemptResult.Rejected(recovered.record, RejectReason.STALE_ATTEMPT),
            DeliveryRules.complete(recovered.record, first.token, DeliveryOutcome.HandedOff, t + lease + 1, policy))
        val done = accepted(DeliveryRules.complete(recovered.record, recovered.token, DeliveryOutcome.Skipped(SkipCode.DESIGNEE_OPTED_OUT), t + lease + 2, policy))
        assertEquals(DeliveryState.Skipped(2, SkipCode.DESIGNEE_OPTED_OUT, t + lease + 2), done.state)
        assertEquals(ClaimResult.AlreadyFinal(done), DeliveryRules.claim(done, t + 10 * lease, lease, policy))
    }

    @Test
    fun budgetIsEnforcedIncludingAfterThePolicyIsLowered() {
        // Three failed attempts exhaust a budget of 3.
        var record = sms()
        var now = t
        repeat(3) { attempt ->
            val c = claimed(record, now)
            assertEquals(attempt + 1, c.token.generation)
            record = accepted(DeliveryRules.complete(c.record, c.token, transient, now, policy))
            now += 600_000
        }
        assertEquals(DeliveryState.Exhausted(3, now - 600_000), record.state)
        assertFalse(DeliveryRules.isClaimable(record, now, policy))

        // Two failures under a budget of 3, then the budget is lowered to 2: not eligible, and claiming exhausts it.
        var two = sms()
        repeat(2) {
            val c = claimed(two, t + it * 600_000L)
            two = accepted(DeliveryRules.complete(c.record, c.token, transient, t + it * 600_000L, policy))
        }
        val lowered = policy.copy(maxAttempts = 2)
        assertFalse(DeliveryRules.isClaimable(two, t + 10_000_000, lowered))
        assertTrue(DeliveryRules.due(listOf(two), t + 10_000_000, lowered).isEmpty())
        val exhausted = DeliveryRules.claim(two, t + 10_000_000, lease, lowered) as ClaimResult.BudgetExhausted
        assertEquals(DeliveryState.Exhausted(2, t + 10_000_000), exhausted.record.state)

        // An attempt in flight when the budget is lowered below it: a failure exhausts instead of failing.
        val inFlight = claimed(sms(), t)
        assertEquals(DeliveryState.Exhausted(1, t + 5),
            accepted(DeliveryRules.complete(inFlight.record, inFlight.token, transient, t + 5, policy.copy(maxAttempts = 1))).state)
        // An expired lease with no budget left also exhausts on claim.
        assertTrue(DeliveryRules.claim(inFlight.record, t + lease, lease, policy.copy(maxAttempts = 1)) is ClaimResult.BudgetExhausted)
    }

    @Test
    fun attemptCountsNearIntMaxDoNotOverflow() {
        val huge = RetryPolicy(initialDelayMillis = 1_000, multiplier = 1, maxDelayMillis = 1_000, maxAttempts = Int.MAX_VALUE)
        val identity = sms().identity
        val nearMax = DeliveryRecord(identity, DeliveryState.Pending(Int.MAX_VALUE - 1, t, FailureCode.TRANSIENT))
        val last = DeliveryRules.claim(nearMax, t, lease, huge) as ClaimResult.Claimed
        assertEquals(Int.MAX_VALUE, last.token.generation)
        assertEquals(DeliveryState.Exhausted(Int.MAX_VALUE, t), accepted(DeliveryRules.complete(last.record, last.token, transient, t, huge)).state)
        val atMax = DeliveryRecord(identity, DeliveryState.Pending(Int.MAX_VALUE, t, FailureCode.TRANSIENT))
        assertFalse(DeliveryRules.isClaimable(atMax, t, huge))
        assertTrue(DeliveryRules.claim(atMax, t, lease, huge) is ClaimResult.BudgetExhausted)
        val leaseAtEnd = DeliveryRules.claim(sms(), Long.MAX_VALUE - 5, lease, policy) as ClaimResult.Claimed
        assertEquals(Long.MAX_VALUE, (leaseAtEnd.record.state as DeliveryState.InFlight).leaseUntil)
    }

    @Test
    fun malformedStatesAndInputsAreRejected() {
        val identity = sms().identity
        val localIdentity = DeliveryRules.initialRecords(plan())[0].identity
        rejects { DeliveryState.Pending(-1, t) }
        rejects { DeliveryState.Pending(0, -1) }
        rejects { DeliveryState.Pending(1, t) } // Attempts made but no recorded failure.
        rejects { DeliveryState.Pending(0, t, FailureCode.TRANSIENT) } // Failure without an attempt.
        rejects { DeliveryState.InFlight(0, t, t + 1) }
        rejects { DeliveryState.InFlight(1, t, t) } // Empty lease.
        rejects { DeliveryState.Completed(1, transient, t) }
        rejects { DeliveryState.Completed(0, DeliveryOutcome.PostedLocally, t) }
        rejects { DeliveryState.Skipped(0, SkipCode.CHANNEL_UNAVAILABLE, t) }
        rejects { DeliveryState.Exhausted(0, t) }
        rejects { AttemptToken(identity, 0) }
        // Completion outcome must be possible for the channel, even for hydrated records.
        rejects { DeliveryRecord(identity, DeliveryState.Completed(1, DeliveryOutcome.PostedLocally, t)) }
        rejects { DeliveryRecord(localIdentity, DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t)) }
        val c = claimed(DeliveryRecord(identity, DeliveryState.Pending(0, t)), t)
        rejects { DeliveryRules.complete(c.record, c.token, DeliveryOutcome.PostedLocally, t, policy) } // Local result is not SMS proof.
        rejects { DeliveryRules.complete(c.record, c.token, DeliveryOutcome.HandedOff, -1, policy) }
        rejects { DeliveryRules.claim(c.record, -1, lease, policy) }
        rejects { DeliveryRules.claim(c.record, t, 0, policy) }
    }

    @Test
    fun dueSelectionIsStableAcrossOwnersAndIncludesExpiredLeasesOnly() {
        val alice = DeliveryRules.initialRecords(plan(owner = 1)).single()
        val bob = DeliveryRules.initialRecords(plan(owner = 2)).single()
        val owner3 = DeliveryRules.initialRecords(plan(owner = 3)).single()
        val held = DeliveryRecord(owner3.identity, DeliveryState.InFlight(1, t - 100_000, t - 70_000)) // Lease long expired.
        val holding = claimed(DeliveryRules.initialRecords(plan(owner = 4)).single(), t).record // Lease still held.
        assertEquals(listOf(held, alice, bob), DeliveryRules.due(listOf(bob, holding, alice, held), t, policy))
        assertTrue(DeliveryRules.due(listOf(alice, bob), t - 1, policy).isEmpty())
    }

    @Test
    fun localNotificationCoversOnlyClaimedOwnerAttemptsWithGenericText() {
        val alice = DeliveryRules.initialRecords(plan(owner = 1, designees = setOf(5)))
        val bob = DeliveryRules.initialRecords(plan(owner = 2))
        val tokens = (alice + bob).map { claimed(it, t).token }
        val notification = LocalNotificationPlan.forClaimed(tokens)!!
        assertEquals(listOf(tokens[0], tokens[2]), notification.covers) // Never the designee SMS attempt.
        assertEquals(NotificationText("monitoring_alerts", "PHMS", "You have a new PHMS alert. Sign in to view it."), notification.text)
        assertEquals("phms-monitoring", LocalNotificationPlan.TAG)
        assertNull(LocalNotificationPlan.forClaimed(listOf(tokens[1])))
        assertNull(LocalNotificationPlan.forClaimed(emptyList()))
        val shown = (notification.text.title + notification.text.body).lowercase()
        assertFalse(shown.any { it.isDigit() } || listOf("heart", "vital", "bpm", "dose", "medic").any { shown.contains(it) })
    }

    /** Test-only stand-in for the Phase 2B transaction-bound writer: owner-bound, unique on identity. */
    private class UniqueKeyWriter(override val ownerId: Long) : MonitoringEventWriter {
        val alerts = mutableSetOf<EventIdentity>()
        val deliveries = mutableListOf<DeliveryIdentity>()
        override suspend fun record(plan: EventDeliveryPlan): MonitoringEventWriter.RecordResult {
            require(plan.event.userId == ownerId) { "Event belongs to another account" }
            if (!alerts.add(plan.event.identity)) return MonitoringEventWriter.RecordResult.ALREADY_RECORDED
            deliveries += plan.deliveries
            return MonitoringEventWriter.RecordResult.RECORDED
        }
    }

    private fun handoff(owner: Long = 1, readingId: Long = 11, revision: Long = 0) = VitalOutOfLimitEvent(
        userId = owner, readingId = readingId, revision = revision, type = VitalType.HEART_RATE, value1 = 140.0, value2 = null,
        unit = "bpm", recordedAt = t - 5_000, limits = VitalType.HEART_RATE.defaultLimits
    )

    @Test
    fun mon004RecordingIsIdempotentOwnerBoundAndWakesDeliveryOnlyForNewAlerts() = runBlocking<Unit> {
        val writer = UniqueKeyWriter(ownerId = 1)
        val first = Mon004Recording.recordInTransaction(writer, handoff(), detectedAt = t)
        assertEquals(EventIdentity(1, "v1:vital:11:r0"), first.identity)
        assertEquals(MonitoringEventWriter.RecordResult.RECORDED, first.result)
        assertTrue(first.wakeDelivery)
        val again = Mon004Recording.recordInTransaction(writer, handoff(), detectedAt = t + 1)
        assertEquals(MonitoringEventWriter.RecordResult.ALREADY_RECORDED, again.result)
        assertFalse(again.wakeDelivery)
        assertEquals(MonitoringEventWriter.RecordResult.RECORDED,
            Mon004Recording.recordInTransaction(writer, handoff(revision = t + 9), detectedAt = t + 9).result)
        assertEquals(2, writer.deliveries.size)
        assertTrue(writer.deliveries.all { it.channel == DeliveryChannel.LOCAL_NOTIFICATION && it.recipient == Recipient.Owner })
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { Mon004Recording.recordInTransaction(writer, handoff(owner = 2), detectedAt = t) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                Mon004Recording.recordInTransaction(writer, handoff(readingId = 12), t, AuthorizedDesignees.fromOwnerScopedQuery(2, setOf(5)),
                    setOf(DeliveryChannel.DESIGNEE_SMS))
            }
        }
        val withDesignee = Mon004Recording.recordInTransaction(writer, handoff(readingId = 13), t,
            AuthorizedDesignees.fromOwnerScopedQuery(1, setOf(5)), setOf(DeliveryChannel.DESIGNEE_EMAIL))
        assertTrue(withDesignee.wakeDelivery)
        assertEquals(listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_EMAIL|contact:5"),
            writer.deliveries.filter { it.event == withDesignee.identity }.map { it.targetKey })
    }
}
