package com.phms.app.monitoring

import com.phms.app.data.MonitoringRowMapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Designee Delivery Stage 1: the handoff processor against an in-memory outbox that applies the
 * same pure [DeliveryRules] as the Room store (RoomDesigneeDeliveryAttempts is covered by the
 * instrumented DesigneeHandoffRoomTest). No Android app is started: the launcher is a fake.
 */
class DesigneeHandoffProcessorTest {
    private val t0 = 1_795_000_000_000L
    private val lease = DesigneeHandoffProcessor.HANDOFF_LEASE_MILLIS
    private val policy = RetryPolicy(maxAttempts = 3)
    private val alice = 1L
    private val bob = 2L
    private var now = t0

    /** Rows keyed by delivery id, each with its alert's detection time. Mirrors AlertDeliveryStore over DeliveryRules. */
    private inner class Outbox : DesigneeDeliveryAttempts {
        val rows = mutableMapOf<Long, Pair<DeliveryRecord, Long>>()
        var failing: Set<String> = emptySet()

        fun state(id: Long) = rows.getValue(id).first.state

        private fun guard(op: String) {
            if (op in failing) throw MonitoringStorageUnavailable()
        }

        override suspend fun current(deliveryId: Long): HandoffDelivery? {
            guard("current")
            val (record, detectedAt) = rows[deliveryId] ?: return null
            return HandoffDelivery(deliveryId, record, detectedAt).takeIf { record.identity.channel.reachesDesignee }
        }

        override suspend fun claim(deliveryId: Long, nowMillis: Long): HandoffClaim {
            guard("claim")
            val (record, detectedAt) = rows[deliveryId] ?: return HandoffClaim.Missing
            return when (val result = DeliveryRules.claim(record, nowMillis, lease, policy)) {
                is ClaimResult.Claimed -> HandoffClaim.Claimed(result.token).also { rows[deliveryId] = result.record to detectedAt }
                is ClaimResult.BudgetExhausted -> HandoffClaim.Finished.also { rows[deliveryId] = result.record to detectedAt }
                is ClaimResult.NotDue -> HandoffClaim.NotDue
                is ClaimResult.AlreadyClaimed -> HandoffClaim.InProgress
                is ClaimResult.AlreadyFinal -> HandoffClaim.Finished
            }
        }

        override suspend fun complete(deliveryId: Long, token: AttemptToken, outcome: DeliveryOutcome, nowMillis: Long): Boolean {
            guard("complete")
            val (record, detectedAt) = rows[deliveryId] ?: return false
            return when (val result = DeliveryRules.complete(record, token, outcome, nowMillis, policy)) {
                is AttemptResult.Accepted -> true.also { rows[deliveryId] = result.record to detectedAt }
                is AttemptResult.Duplicate -> true
                is AttemptResult.Rejected -> false
            }
        }

        override suspend fun release(deliveryId: Long, token: AttemptToken, nowMillis: Long): Boolean {
            guard("release")
            val (record, detectedAt) = rows[deliveryId] ?: return false
            val released = DeliveryRules.release(record, token, nowMillis, FailureCode.TIMEOUT) ?: return false
            rows[deliveryId] = released to detectedAt
            return true
        }

        override suspend fun expire(deliveryId: Long, nowMillis: Long): Boolean {
            guard("expire")
            val (record, detectedAt) = rows[deliveryId] ?: return false
            val expired = DeliveryRules.expireHandoff(record, detectedAt, nowMillis) ?: return false
            rows[deliveryId] = expired to detectedAt
            return true
        }
    }

    /** Stands in for Android: records each request and answers with [result]. */
    private class FakeLauncher(var result: LaunchResult = LaunchResult.OPENED) : ComposerLauncher {
        val requests = mutableListOf<ComposerRequest>()
        override fun launch(request: ComposerRequest): LaunchResult {
            requests += request
            return result
        }
    }

    private val outbox = Outbox()
    private val directory = FakeDesigneeDirectory(contact(alice, 5), contact(bob, 9))
    private val launcher = FakeLauncher()
    private var seam: suspend (Long) -> Unit = {}
    private val gate = kotlinx.coroutines.sync.Mutex()
    private val processor = DesigneeHandoffProcessor(outbox, directory, { now }, { seam(it) }, gate = gate, gateWaitMillis = 0)

    /** Plans [event] with the directory as it is now and stores its deliveries as ids 1, 2, ... in plan order. */
    private fun record(event: MonitoringEvent = MonitoringEvent.VitalOutOfLimit(alice, 42, 0, "HEART_RATE", t0 - 1_000, t0)): Map<String, Long> {
        val plan = EventDeliveryPlan.forEvent(event, runBlocking { AuthorizedDesignees.resolve(directory, event) })
        return DeliveryRules.initialRecords(plan).associate { record ->
            val id = outbox.rows.size + 1L
            outbox.rows[id] = record to event.detectedAt
            record.identity.targetKey to id
        }
    }

    private fun handOff(id: Long, viewer: Long = alice) = runBlocking { processor.handOff(id, viewer, launcher) }

    private fun pending(attempts: Int = 0, failure: FailureCode? = null) = DeliveryState.Pending(attempts, now, failure)

    @Test
    fun anOpenedComposerIsRecordedAsHandedOffNeverAsSent() {
        val ids = record()
        assertEquals(HandoffResult.ComposerOpened, handOff(ids.getValue("DESIGNEE_SMS|contact:5")))
        val done = outbox.state(ids.getValue("DESIGNEE_SMS|contact:5")) as DeliveryState.Completed
        assertEquals(DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t0), done)
        assertEquals("HANDED_OFF", MonitoringRowMapper.columns(done).resultCode) // The only stored completion for a designee.
        val request = launcher.requests.single()
        assertEquals(DeliveryChannel.DESIGNEE_SMS to PHONES[0], request.channel to request.destination)
        assertEquals(DesigneeMessageText.SMS_BODY to null, request.body to request.subject)

        assertEquals(HandoffResult.ComposerOpened, handOff(ids.getValue("DESIGNEE_EMAIL|contact:5")))
        val mail = launcher.requests.last()
        assertEquals(listOf(emailOf(5), DesigneeMessageText.EMAIL_SUBJECT, DesigneeMessageText.EMAIL_BODY), listOf(mail.destination, mail.subject, mail.body))
        // Processing the same delivery again changes nothing and opens nothing.
        assertEquals(HandoffResult.Unavailable(UnavailableReason.ALREADY_FINISHED), handOff(ids.getValue("DESIGNEE_SMS|contact:5")))
        assertEquals(2, launcher.requests.size)
    }

    @Test
    fun noCompatibleAppAndNotStartedSpendNoAttemptAndCanBeRetried() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        launcher.result = LaunchResult.NO_COMPATIBLE_APP
        assertEquals(HandoffResult.NoCompatibleApp, handOff(id))
        assertEquals(pending(), outbox.state(id))
        launcher.result = LaunchResult.NOT_STARTED
        assertEquals(HandoffResult.NotStarted, handOff(id))
        assertEquals(pending(), outbox.state(id))
        val throwing = ComposerLauncher { throw IllegalStateException("not in foreground") }
        assertEquals(HandoffResult.NotStarted, runBlocking { processor.handOff(id, alice, throwing) })
        assertEquals(pending(), outbox.state(id))
        launcher.result = LaunchResult.OPENED
        assertEquals(HandoffResult.ComposerOpened, handOff(id))
        assertEquals(DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t0), outbox.state(id)) // Still the first attempt.
    }

    @Test
    fun aContactRevokedOrChangedBetweenPlanningAndHandoffIsNeverOpened() {
        val ids = record()
        directory.replace(5) { it.copy(revokedAt = t0 + 1) }
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), handOff(ids.getValue("DESIGNEE_SMS|contact:5")))
        assertEquals(DeliveryState.Skipped(1, SkipCode.DESIGNEE_OPTED_OUT, t0), outbox.state(ids.getValue("DESIGNEE_SMS|contact:5")))
        directory.replace(5) { it.copy(revokedAt = null, emailConsentAt = null) } // E-mail consent withdrawn.
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), handOff(ids.getValue("DESIGNEE_EMAIL|contact:5")))
        assertTrue(launcher.requests.isEmpty())

        directory.replace(5) { it.copy(emailConsentAt = 0) }
        val again = record(MonitoringEvent.VitalOutOfLimit(alice, 43, 0, "HEART_RATE", t0, t0))
        directory.replace(5) { it.copy(phoneE164 = "202-555-0101") } // Edited to an unusable address.
        assertEquals(HandoffResult.InvalidDestination, handOff(again.getValue("DESIGNEE_SMS|contact:5")))
        assertEquals(DeliveryState.Skipped(1, SkipCode.NO_ADDRESS_FOR_CHANNEL, t0), outbox.state(again.getValue("DESIGNEE_SMS|contact:5")))
        directory.replace(5) { it.copy(emailConsentAt = t0 + 5) } // Re-consented only after the event: no backfill.
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), handOff(again.getValue("DESIGNEE_EMAIL|contact:5")))
        directory.contacts.removeAll { it.contactId == 5L } // Deleted.
        val third = record(MonitoringEvent.VitalOutOfLimit(alice, 44, 0, "HEART_RATE", t0, t0))
        assertEquals(listOf("LOCAL_NOTIFICATION|owner"), third.keys.toList())
        assertTrue(launcher.requests.isEmpty())
    }

    @Test
    fun aForeignContactPackagedUnderTheRightOwnerCannotBeHandedOff() {
        // A delivery of Alice's alert that names Bob's contact 9 (for example a forged or corrupted row).
        val event = MonitoringEvent.VitalOutOfLimit(alice, 42, 0, "HEART_RATE", t0, t0)
        val forged = DeliveryRecord(DeliveryIdentity(event.identity, DeliveryChannel.DESIGNEE_SMS, Recipient.Designee(9)), DeliveryState.Pending(0, t0))
        outbox.rows[1] = forged to t0
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_NOT_AUTHORIZED), handOff(1))
        assertEquals(DeliveryState.Skipped(1, SkipCode.DESIGNEE_NOT_AUTHORIZED, t0), outbox.state(1))
        // Even a directory that ignores the owner predicate cannot make it pass.
        outbox.rows[2] = forged.copy(state = DeliveryState.Pending(0, t0)) to t0
        val leaky = object : DesigneeDirectory {
            override suspend fun contactsOf(ownerId: Long) = listOf(stored(bob, 9))
            override suspend fun contact(ownerId: Long, contactId: Long) = stored(bob, 9)
        }
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_NOT_AUTHORIZED),
            runBlocking { DesigneeHandoffProcessor(outbox, leaky, { now }).handOff(2, alice, launcher) })
        assertTrue(launcher.requests.isEmpty())
    }

    @Test
    fun anotherAccountOrAnOwnerNotificationIsNotFoundAndUntouched() {
        val ids = record()
        val sms = ids.getValue("DESIGNEE_SMS|contact:5")
        assertEquals(HandoffResult.Unavailable(UnavailableReason.NOT_FOUND), handOff(sms, viewer = bob)) // Bob is signed in.
        assertEquals(pending(), outbox.state(sms))
        assertEquals(HandoffResult.Unavailable(UnavailableReason.NOT_FOUND), handOff(ids.getValue("LOCAL_NOTIFICATION|owner")))
        assertEquals(pending(), outbox.state(ids.getValue("LOCAL_NOTIFICATION|owner"))) // The worker's delivery is never claimed here.
        assertEquals(HandoffResult.Unavailable(UnavailableReason.NOT_FOUND), handOff(99))
        assertTrue(launcher.requests.isEmpty())
    }

    @Test
    fun aSecondTapWhileInProgressOpensNothing() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        var second: HandoffResult? = null
        seam = { second = processor.handOff(id, alice, launcher) }
        assertEquals(HandoffResult.ComposerOpened, handOff(id))
        assertEquals(HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS), second)
        assertEquals(1, launcher.requests.size)
    }

    @Test
    fun anExpiredOrReclaimedLeaseNeverOpensAndStaleResultsAreRejected() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        // The lease runs out before the final check (no one else claimed it): released, unspent.
        seam = { now += lease }
        assertEquals(HandoffResult.Unavailable(UnavailableReason.LEASE_LOST), handOff(id))
        assertEquals(pending(), outbox.state(id))
        // A second request while the first is still running (even past its lease) cannot reclaim it.
        var inner: HandoffResult? = null
        seam = {
            seam = {}
            now += lease
            inner = processor.handOff(id, alice, launcher)
        }
        assertEquals(HandoffResult.Unavailable(UnavailableReason.LEASE_LOST), handOff(id)) // The first gives its expired claim back.
        assertEquals(HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS), inner) // Never stole its generation.
        assertTrue(launcher.requests.isEmpty())
        // An abandoned claim (the app died) is reclaimed only once its lease expired, as a new generation.
        runBlocking { outbox.claim(id, now) }
        now += lease
        assertEquals(HandoffResult.ComposerOpened, handOff(id))
        assertEquals(1, launcher.requests.size)
        val done = outbox.state(id) as DeliveryState.Completed
        assertEquals(DeliveryState.Completed(2, DeliveryOutcome.HandedOff, now), done) // The abandoned claim counted as attempt 1 (existing lease rule).
        // A stale generation's result can never overwrite the recorded one.
        val stale = AttemptToken(outbox.rows.getValue(id).first.identity, done.generation - 1)
        assertTrue(!runBlocking { outbox.complete(id, stale, DeliveryOutcome.Skipped(SkipCode.DESIGNEE_OPTED_OUT), now) })
        assertEquals(done, outbox.state(id))
    }

    @Test
    fun aProcessDeathBeforeTheComposerOpensIsBoundedByTheLease() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        runBlocking { outbox.claim(id, now) } // Claimed, then the app died: nothing opened.
        assertEquals(HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS), handOff(id))
        now += lease
        launcher.result = LaunchResult.NO_COMPATIBLE_APP
        assertEquals(HandoffResult.NoCompatibleApp, handOff(id))
        assertEquals(pending(attempts = 1, failure = FailureCode.TIMEOUT), outbox.state(id)) // The unknown attempt is recorded truthfully.
        // Repeated abandonment is bounded by the retry policy: never an endless claim loop.
        runBlocking { outbox.claim(id, now) }
        now += lease
        runBlocking { outbox.claim(id, now) }
        now += lease
        assertEquals(HandoffResult.Unavailable(UnavailableReason.ALREADY_FINISHED), handOff(id))
        assertEquals(DeliveryState.Exhausted(3, now), outbox.state(id))
    }

    @Test
    fun cancellationBeforeTheLaunchReleasesTheClaim() = runBlocking<Unit> {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        val reached = CompletableDeferred<Unit>()
        seam = {
            reached.complete(Unit)
            CompletableDeferred<Unit>().await() // Suspended, as if the screen were closing.
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { processor.handOff(id, alice, launcher) }
        reached.await()
        job.cancelAndJoin()
        assertEquals(pending(), outbox.state(id))
        assertTrue(launcher.requests.isEmpty())
    }

    @Test
    fun aCompletionIsRecordedEvenIfTheCallerIsCancelledAfterTheLaunch() = runBlocking<Unit> {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        lateinit var self: kotlinx.coroutines.Deferred<HandoffResult>
        val cancelling = ComposerLauncher { self.cancel(); LaunchResult.OPENED }
        self = async(start = CoroutineStart.LAZY) { processor.handOff(id, alice, cancelling) }
        self.start()
        self.join()
        assertEquals(DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t0), outbox.state(id))
    }

    @Test
    fun storageFailuresAreDistinguishedFromFailedHandoffs() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        outbox.failing = setOf("current")
        assertEquals(HandoffResult.StorageFailure, handOff(id))
        outbox.failing = setOf("claim")
        assertEquals(HandoffResult.StorageFailure, handOff(id))
        assertEquals(pending(), outbox.state(id))
        outbox.failing = emptySet()
        directory.failing = true // The contact cannot be re-checked: never open blind.
        assertEquals(HandoffResult.StorageFailure, handOff(id))
        assertEquals(pending(), outbox.state(id)) // Released, unspent.
        directory.failing = false
        assertTrue(launcher.requests.isEmpty())
        // Opened, but the result could not be saved: reported as such, and the lease bounds the claim.
        outbox.failing = setOf("complete")
        assertEquals(HandoffResult.ComposerOpenedNotRecorded, handOff(id))
        assertTrue(outbox.state(id) is DeliveryState.InFlight)
        outbox.failing = emptySet()
        now += lease
        assertEquals(HandoffResult.ComposerOpened, handOff(id)) // At-least-once: it may be offered again.
        assertEquals(2, launcher.requests.size)
    }

    @Test
    fun anAccountDeletedBeforeTheFinalCheckOpensNothing() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        seam = { outbox.rows.clear(); directory.contacts.clear() } // Cascade on account deletion.
        assertEquals(HandoffResult.Unavailable(UnavailableReason.NOT_FOUND), handOff(id))
        assertTrue(launcher.requests.isEmpty())
    }

    @Test
    fun aDeliveryInvalidatedByAContactChangeAfterTheClaimIsNeverOpened() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        // The contact's number changes (and consent is re-confirmed at the same instant) after the claim.
        seam = {
            directory.replace(5) { it.copy(phoneE164 = PHONES[1], smsConsentAt = t0) }
            val (row, detectedAt) = outbox.rows.getValue(id)
            outbox.rows[id] = DeliveryRules.invalidate(row, SkipCode.DESIGNEE_OPTED_OUT, now)!! to detectedAt
        }
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), handOff(id))
        assertEquals(DeliveryState.Skipped(1, SkipCode.DESIGNEE_OPTED_OUT, t0), outbox.state(id))
        assertTrue(launcher.requests.isEmpty()) // Never opened with the replacement number.
    }

    @Test
    fun theGateIsHeldFromTheClaimThroughTheRecordedResult() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        var heldDuringLaunch = false
        val probing = ComposerLauncher { heldDuringLaunch = gate.isLocked && !gate.tryLock(); LaunchResult.OPENED }
        assertEquals(HandoffResult.ComposerOpened, runBlocking { DesigneeHandoffProcessor(outbox, directory, { now }, gate = gate).handOff(id, alice, probing) })
        assertTrue(heldDuringLaunch) // A contact change could not have committed during the launch.
        assertTrue(!gate.isLocked) // Released afterwards.
        // While another handoff holds the gate, a request waits (bounded) and then reports IN_PROGRESS without claiming.
        val other = record(MonitoringEvent.VitalOutOfLimit(alice, 43, 0, "HEART_RATE", t0, t0)).getValue("DESIGNEE_SMS|contact:5")
        runBlocking { gate.lock() }
        assertEquals(HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS),
            runBlocking { DesigneeHandoffProcessor(outbox, directory, { now }, gate = gate, gateWaitMillis = 100).handOff(other, alice, launcher) })
        assertEquals(pending(), outbox.state(other)) // Nothing claimed or spent.
        gate.unlock()
    }

    @Test
    fun aHandoffTwentyFourHoursOldIsExpiredDurablyAndNeverOpened() {
        val ids = record()
        val day = DesigneeHandoffExpiry.MAX_AGE_MILLIS
        now = t0 + day - 1
        assertEquals(HandoffResult.ComposerOpened, handOff(ids.getValue("DESIGNEE_SMS|contact:5"))) // Just inside the window.
        now = t0 + day // Exactly 24 hours: expired.
        assertEquals(HandoffResult.Unavailable(UnavailableReason.EXPIRED), handOff(ids.getValue("DESIGNEE_EMAIL|contact:5")))
        assertEquals(DeliveryState.Skipped(0, SkipCode.EXPIRED, now), outbox.state(ids.getValue("DESIGNEE_EMAIL|contact:5")))
        assertEquals(HandoffResult.Unavailable(UnavailableReason.EXPIRED), handOff(ids.getValue("DESIGNEE_EMAIL|contact:5"))) // Stays expired.
        assertEquals(1, launcher.requests.size)
        // It turns 24 hours old while claimed: released unspent, then expired; nothing opened.
        val late = record(MonitoringEvent.VitalOutOfLimit(alice, 43, 0, "HEART_RATE", now - 1, now)).getValue("DESIGNEE_SMS|contact:5")
        seam = { now += day }
        assertEquals(HandoffResult.Unavailable(UnavailableReason.EXPIRED), handOff(late))
        assertEquals(DeliveryState.Skipped(0, SkipCode.EXPIRED, now), outbox.state(late))
        assertEquals(1, launcher.requests.size)
        // The owner's notification has its own rule and is never expired by a handoff.
        assertEquals(null, DeliveryRules.expireHandoff(outbox.rows.getValue(ids.getValue("LOCAL_NOTIFICATION|owner")).first, t0, now))
    }

    @Test
    fun anAuthorizationRefusedAtTheLaunchOpensNothingAndSpendsNothing() {
        val id = record().getValue("DESIGNEE_SMS|contact:5")
        var checkedAtLaunch = 0
        val refused = runBlocking { processor.handOff(id, alice, launcher) { _ -> checkedAtLaunch++; false } } // Session ended at the last instant.
        assertEquals(HandoffResult.NotStarted, refused)
        assertEquals(1, checkedAtLaunch) // Asked exactly once, at the launch.
        assertTrue(launcher.requests.isEmpty())
        assertEquals(pending(), outbox.state(id))
        assertEquals(HandoffResult.ComposerOpened, runBlocking { processor.handOff(id, alice, launcher) { block -> block(); true } })
        assertEquals(1, launcher.requests.size)
    }
}
