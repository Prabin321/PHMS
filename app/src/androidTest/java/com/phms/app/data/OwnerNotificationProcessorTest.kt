package com.phms.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.monitoring.AttemptResult
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.FailureCode
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotifications
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import com.phms.app.monitoring.RejectReason
import com.phms.app.monitoring.RetryPolicy
import com.phms.app.monitoring.SkipCode
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSaveResult
import com.phms.app.vitals.VitalSignsService
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Monitoring Phase 2C: owner-local notification processing over the real Room queue, with a
 * deterministic notifier in place of Android's NotificationManager (see OwnerNotifierAndroidTest
 * for the real one). In-memory databases only; phms.db is never touched.
 */
@RunWith(AndroidJUnit4::class)
class OwnerNotificationProcessorTest {
    private val zone = ZoneOffset.UTC
    private val t0 = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(zone).toEpochMilli()
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val policy = RetryPolicy(initialDelayMillis = 60_000, multiplier = 2, maxDelayMillis = 600_000, maxAttempts = 3)
    private val lease = 30_000L
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceNote01"))
        bob = db.userDao().insert(testUser("BobNotify01"))
    }

    @After
    fun tearDown() = db.close()

    /**
     * Stands in for Android. [shade] is what the system is showing; pass the same set to a new
     * notifier to simulate an app restart (Android keeps notifications across process death).
     */
    private class FakeNotifier(
        var availability: NotificationAvailability = NotificationAvailability.AVAILABLE,
        val shade: MutableSet<Long> = Collections.synchronizedSet(mutableSetOf())
    ) : OwnerNotifier {
        val posts: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val cancelled: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        var results: (Long) -> PostResult = { PostResult.Posted }
        var onPost: (Long) -> Unit = {}
        override fun availability() = availability
        override fun post(deliveryId: Long): PostResult {
            onPost(deliveryId)
            val result = results(deliveryId)
            posts += deliveryId
            if (result == PostResult.Posted) shade += deliveryId
            return result
        }
        override fun activeDeliveryIds(): Set<Long> = synchronized(shade) { shade.toSet() }
        override fun cancel(deliveryId: Long) {
            shade -= deliveryId
            cancelled += deliveryId
        }
    }

    private var now = t0

    private fun processor(notifier: OwnerNotifier, beforeFinalLookup: suspend (Long) -> Unit = {}) =
        OwnerNotificationProcessor(db, notifier, policy, lease, { now }, beforeFinalLookup)

    private val store get() = AlertDeliveryStore(db, policy, lease)

    /**
     * Saves an out-of-limit reading as [owner] through the real service, detected at [detectedAt];
     * returns its delivery id. [date]/[time] are the measurement time (may be historical).
     */
    private fun outOfLimit(
        owner: Long, minute: Int = 30, detectedAt: Long = now, date: String = "2026-11-26",
        handoff: VitalAlertHandoff = VitalAlertHandoff.NoDeliveryWorker
    ): Long = runBlocking {
        val session = SessionManager { 0L }.also { it.login(owner) }
        val service = VitalSignsService(VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, owner))), handoff, { detectedAt }, { zone })
        val saved = service.record(VitalReadingInput("HEART_RATE", "140", "", "bpm", date, "08:%02d".format(minute))) as VitalSaveResult.Saved
        session.logout() // Processing never depends on this (or any) login.
        val alert = db.monitoringDao().alerts(owner).single { it.sourceId == saved.readingId }
        db.monitoringDao().deliveriesForAlert(alert.id, owner).single().delivery.id
    }

    private fun state(id: Long) = runBlocking { store.record(id)!!.state }

    private fun rowVersion(id: Long) = runBlocking { db.monitoringDao().delivery(id)!!.delivery.rowVersion }

    // ---- Posting ----

    @Test
    fun postsTheOwnerNotificationWithoutAnyActiveSessionAndCompletesThatAttempt() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        val notifier = FakeNotifier()
        val summary = processor(notifier).run()
        assertEquals(1, summary.posted)
        assertEquals(listOf(id), notifier.posts)
        assertEquals(DeliveryState.Completed(1, DeliveryOutcome.PostedLocally, t0), state(id))
        assertEquals(0, processor(notifier).run().posted) // Completed: never posted again.
        assertEquals(1, notifier.posts.size)
    }

    @Test
    fun theWakeUpHandoffRunsOnlyAfterTheReadingTransactionCommitted() = runBlocking<Unit> {
        var observed: Pair<Boolean, Int>? = null
        outOfLimit(alice, handoff = VitalAlertHandoff {
            observed = db.inTransaction() to runBlocking { db.monitoringDao().alerts(alice).size }
        })
        assertEquals(false to 1, observed) // Outside the transaction, and the alert is already committed.
    }

    // ---- Task 1: availability changes mid-run ----

    @Test
    fun notificationsBlockedAfterTheFirstPostSpendNoAttemptsOnTheRemainingDeliveries() = runBlocking<Unit> {
        val ids = (0 until 5).map { outOfLimit(if (it % 2 == 0) alice else bob, minute = 10 + it) }
        val notifier = FakeNotifier()
        notifier.onPost = { notifier.availability = NotificationAvailability.PERMISSION_DENIED } // Revoked right after the first post.
        val summary = processor(notifier).run()
        assertEquals(1, summary.posted)
        assertEquals(NotificationAvailability.PERMISSION_DENIED, summary.availability)
        val rest = ids - notifier.posts.toSet()
        assertEquals(4, rest.size)
        for (id in rest) {
            assertEquals(DeliveryState.Pending(0, t0), state(id)) // Not claimed: no attempt spent, nothing stranded in flight.
            assertEquals(0L, rowVersion(id))
        }
        repeat(5) { now += hour; processor(notifier).run() } // Still blocked: no loop, nothing exhausted.
        for (id in rest) assertEquals(DeliveryState.Pending(0, t0), state(id))
        notifier.onPost = {}
        notifier.availability = NotificationAvailability.AVAILABLE
        assertEquals(4, processor(notifier).run().posted)
        for (id in rest) assertEquals(DeliveryState.Completed(1, DeliveryOutcome.PostedLocally, now), state(id))
    }

    @Test
    fun whileNotificationsAreBlockedNothingIsClaimedAndDeliveriesResumeWhenAllowed() = runBlocking<Unit> {
        val blocked = listOf(
            NotificationAvailability.PERMISSION_DENIED, NotificationAvailability.APP_NOTIFICATIONS_OFF, NotificationAvailability.CHANNEL_BLOCKED
        )
        val ids = blocked.indices.map { outOfLimit(alice, minute = 10 + it) }
        val notifier = FakeNotifier()
        for (availability in blocked) {
            notifier.availability = availability
            repeat(3) { now += hour; assertEquals(0, processor(notifier).run().posted) }
        }
        assertTrue(notifier.posts.isEmpty())
        for (id in ids) assertEquals(DeliveryState.Pending(0, t0), state(id))
        notifier.availability = NotificationAvailability.AVAILABLE
        assertEquals(3, processor(notifier).run().posted)
    }

    @Test
    fun blockedDuringTheSuspendedLookupIsReleasedWithoutSpendingTheAttempt() = runBlocking<Unit> {
        val first = outOfLimit(alice, minute = 10)
        val second = outOfLimit(alice, minute = 11)
        val notifier = FakeNotifier()
        val summary = processor(notifier) { notifier.availability = NotificationAvailability.CHANNEL_BLOCKED }.run()
        assertEquals(1, summary.released)
        assertTrue(summary.stoppedEarly)
        assertTrue(notifier.posts.isEmpty())
        assertEquals(DeliveryState.Pending(0, t0), state(first))
        assertEquals(DeliveryState.Pending(0, t0), state(second)) // Never claimed.
    }

    @Test
    fun blockedDuringThePostItselfUsesThatOneAttemptAndStopsTheRun() = runBlocking<Unit> {
        val first = outOfLimit(alice, minute = 10)
        val second = outOfLimit(alice, minute = 11)
        val notifier = FakeNotifier().apply { results = { PostResult.Blocked } } // Revoked inside Android's post.
        val summary = processor(notifier).run()
        assertEquals(1, summary.retryScheduled)
        assertTrue(summary.stoppedEarly)
        assertEquals(DeliveryState.Pending(1, t0 + 60_000, FailureCode.NOTIFICATIONS_BLOCKED), state(first))
        assertEquals(DeliveryState.Pending(0, t0), state(second))
    }

    // ---- Task 3: final checks immediately before posting ----

    @Test
    fun cancellationDuringTheSuspendedLookupPostsNothingAndSpendsNoAttempt() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        val notifier = FakeNotifier()
        val job = launch(Dispatchers.IO) { processor(notifier) { coroutineContext.job.cancel() }.run() }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(notifier.posts.isEmpty())
        assertEquals(DeliveryState.Pending(0, t0), state(id)) // Released under NonCancellable.
    }

    @Test
    fun aStoppedWorkerReleasesItsUnattemptedClaim() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        var stop = false
        val notifier = FakeNotifier()
        val summary = processor(notifier) { stop = true }.run(isStopped = { stop })
        assertEquals(1, summary.released)
        assertTrue(summary.stoppedEarly)
        assertTrue(notifier.posts.isEmpty())
        assertEquals(DeliveryState.Pending(0, t0), state(id))
        assertEquals(1, processor(notifier).run().posted)
    }

    @Test
    fun anAlertMarkedSeenDuringTheLookupIsNeverPosted() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        val session = SessionManager { 0L }.also { it.login(alice) }
        val alerts = MonitoringRepository(db, checkNotNull(SessionBinding.of(session, alice)))
        val notifier = FakeNotifier()
        val summary = processor(notifier) { alerts.markSeen(db.monitoringDao().delivery(id)!!.delivery.alertId, t0 + 1) }.run()
        assertEquals(1, summary.skippedViewed)
        assertTrue(notifier.posts.isEmpty())
        assertEquals(DeliveryState.Skipped(1, SkipCode.ALREADY_VIEWED, t0), state(id))
        session.logout()
    }

    @Test
    fun aLeaseThatExpiresDuringTheLookupIsNeverPostedAndIsReleased() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        val notifier = FakeNotifier()
        var once = true
        var postedOnExpiredLease = false
        notifier.onPost = { postedOnExpiredLease = postedOnExpiredLease || state(id).let { it is DeliveryState.InFlight && it.leaseUntil <= now } }
        // The fresh clock sample is past the lease the first time: not posted, released.
        val summary = processor(notifier) { if (once) { once = false; now = t0 + lease } }.run()
        assertEquals(1, summary.released)
        assertFalse(postedOnExpiredLease)
        // Released without spending the attempt, so the same run claims it again as attempt 1 and posts it.
        assertEquals(1, summary.posted)
        assertEquals(DeliveryState.Completed(1, DeliveryOutcome.PostedLocally, t0 + lease), state(id))
    }

    @Test
    fun anAccountDeletedDuringTheLookupIsNeverPosted() = runBlocking<Unit> {
        outOfLimit(alice)
        val bobId = outOfLimit(bob, minute = 31)
        val notifier = FakeNotifier()
        var deleted = false
        val summary = processor(notifier) { if (!deleted) { deleted = true; db.userDao().deleteById(alice) } }.run()
        assertEquals(1, summary.missing)
        assertEquals(listOf(bobId), notifier.posts) // Bob's delivery continues normally.
    }

    @Test
    fun anAccountDeletedWhilePostingLeavesNoNotificationBehind() = runBlocking<Unit> {
        outOfLimit(alice)
        val notifier = FakeNotifier()
        notifier.onPost = { runBlocking { db.userDao().deleteById(alice) } } // The unavoidable race: after the final check.
        val summary = processor(notifier).run()
        assertEquals(1, summary.missing)
        assertEquals(1, summary.cancelledNotifications) // Cleaned up in the same run.
        assertTrue(notifier.shade.isEmpty())
    }

    @Test
    fun aLateResultAfterAnotherWorkerReclaimedIsRejected() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        val notifier = FakeNotifier()
        notifier.onPost = { // While this worker is posting, its lease expires and another worker reclaims.
            notifier.onPost = {}
            runBlocking { assertTrue(store.claim(id, t0 + lease) is AlertDeliveryStore.ClaimOutcome.Claimed) }
        }
        val summary = processor(notifier).run()
        assertEquals(1, summary.stale)
        assertEquals(0, summary.posted)
        assertEquals(DeliveryState.InFlight(2, t0 + lease, t0 + 2 * lease), state(id)) // The reclaimed attempt is untouched.
    }

    // ---- Failures, interruption, competition ----

    @Test
    fun temporaryFailuresBackOffAndExhaustTheBudget() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        val notifier = FakeNotifier().apply { results = { PostResult.TransientFailure } }
        assertEquals(1, processor(notifier).run().retryScheduled)
        assertEquals(DeliveryState.Pending(1, t0 + 60_000, FailureCode.TRANSIENT), state(id))
        now = t0 + 59_999
        processor(notifier).run()
        assertEquals(1, notifier.posts.size) // Not due yet.
        now = t0 + 60_000
        processor(notifier).run()
        assertEquals(DeliveryState.Pending(2, t0 + 180_000, FailureCode.TRANSIENT), state(id))
        now = t0 + 180_000
        assertEquals(1, processor(notifier).run().exhausted)
        assertEquals(DeliveryState.Exhausted(3, t0 + 180_000), state(id))
        now += hour
        processor(notifier).run()
        assertEquals(3, notifier.posts.size) // Never after exhaustion; the alert stays in the app.
    }

    @Test
    fun aProcessThatDiedAfterPostingIsRecoveredWithoutStackingNotifications() = runBlocking<Unit> {
        val shade = Collections.synchronizedSet(mutableSetOf<Long>())
        val id = outOfLimit(bob)
        val claim = store.claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION).claimed.single()
        FakeNotifier(shade = shade).post(id) // Posted, then the process died before saving the result.
        assertEquals(DeliveryState.InFlight(1, now, now + lease), state(id))
        now += lease
        val restarted = FakeNotifier(shade = shade) // A new process; Android still shows the notification.
        assertEquals(1, processor(restarted).run().posted)
        assertEquals(DeliveryState.Completed(2, DeliveryOutcome.PostedLocally, now), state(id))
        assertEquals(setOf(id), shade) // Same identity: the re-post replaced it, nothing stacked.
        assertEquals(RejectReason.STALE_ATTEMPT,
            ((store.complete(id, claim.token, DeliveryOutcome.PostedLocally, now) as AlertDeliveryStore.CompleteOutcome.Applied).result as AttemptResult.Rejected).reason)
    }

    @Test
    fun twoCompetingWorkersNeverPostTheSameAttemptTwice() = runBlocking<Unit> {
        val ids = (0 until 12).map { outOfLimit(if (it % 2 == 0) alice else bob, minute = 10 + it) }.toSet()
        val first = FakeNotifier()
        val second = FakeNotifier()
        val start = CompletableDeferred<Unit>()
        val runs = listOf(first, second).map { n -> async(Dispatchers.IO) { start.await(); processor(n).run() } }
        start.complete(Unit)
        assertEquals(12, runs.awaitAll().sumOf { it.posted })
        assertTrue(first.posts.toSet().intersect(second.posts.toSet()).isEmpty())
        assertEquals(ids, (first.posts + second.posts).toSet())
        assertEquals(12, first.posts.size + second.posts.size)
    }

    @Test
    fun malformedDeliveriesAreQuarantinedAndNeverPosted() = runBlocking<Unit> {
        val bad = outOfLimit(alice, minute = 10)
        val good = outOfLimit(bob, minute = 11)
        db.openHelper.writableDatabase.execSQL("UPDATE alert_deliveries SET attempts = 2 WHERE id = $bad")
        val notifier = FakeNotifier()
        val summary = processor(notifier).run()
        assertEquals(1, summary.quarantined)
        assertEquals(listOf(good), notifier.posts)
        assertNull(store.record(bad))
    }

    // ---- Task 2: lossless identity ----

    @Test
    fun deliveryIdsOneAndAboveIntMaxValueNeverShareANotification() = runBlocking<Unit> {
        val small = outOfLimit(alice, minute = 10)
        assertEquals(1L, small)
        val bobAlert = db.monitoringDao().alerts(bob).let { outOfLimit(bob, minute = 11); db.monitoringDao().alerts(bob).single().id }
        val raw = db.openHelper.writableDatabase
        val big = Int.MAX_VALUE.toLong() + 1
        raw.execSQL("DELETE FROM alert_deliveries WHERE alertId = $bobAlert")
        raw.execSQL(
            "INSERT INTO alert_deliveries (id, alertId, channel, recipientKey, state, attempts, nextAttemptAt, rowVersion) " +
                "VALUES ($big, $bobAlert, 'LOCAL_NOTIFICATION', 'owner', 'PENDING', 0, $t0, 0)"
        )
        assertTrue(OwnerNotifications.tag(small) != OwnerNotifications.tag(big))
        val shade = Collections.synchronizedSet(mutableSetOf<Long>())
        assertEquals(2, processor(FakeNotifier(shade = shade)).run().posted)
        assertEquals(setOf(small, big), shade) // Both shown: Int narrowing would have collided (big wraps to 1).
        // A restarted process sees the same full identities and keeps both (both unread).
        assertEquals(0, processor(FakeNotifier(shade = shade)).reconcile())
        // Deleting Alice cancels exactly her notification, never Bob's.
        assertEquals(1, db.userDao().deleteById(alice))
        val restarted = FakeNotifier(shade = shade)
        assertEquals(1, processor(restarted).reconcile())
        assertEquals(listOf(small), restarted.cancelled)
        assertEquals(setOf(big), shade)
    }

    // ---- Accounts, sessions and privacy ----

    @Test
    fun ownershipComesFromTheParentAlertAndOtherChannelsAreNeverProcessed() = runBlocking<Unit> {
        val aliceId = outOfLimit(alice, minute = 10)
        val bobId = outOfLimit(bob, minute = 11)
        val aliceAlert = db.monitoringDao().alerts(alice).single().id
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO alert_deliveries (alertId, channel, recipientKey, state, attempts, nextAttemptAt, rowVersion) " +
                "VALUES ($aliceAlert, 'DESIGNEE_SMS', 'contact:5', 'PENDING', 0, $t0, 0)"
        )
        val sms = db.monitoringDao().deliveriesForAlert(aliceAlert, alice).single { it.delivery.channel == "DESIGNEE_SMS" }.delivery
        val bobSession = SessionManager { 0L }.also { it.login(bob) } // Bob is the active login: irrelevant.
        val notifier = FakeNotifier()
        assertEquals(2, processor(notifier).run().posted)
        assertEquals(setOf(aliceId, bobId), notifier.posts.toSet())
        assertEquals(0L, rowVersion(sms.id)) // Untouched.
        val bobClaim = store.claim(outOfLimit(bob, minute = 12), now) as AlertDeliveryStore.ClaimOutcome.Claimed
        assertEquals(bob, bobClaim.ownerId)
        val wrong = store.complete(aliceId, bobClaim.token, DeliveryOutcome.PostedLocally, now) as AlertDeliveryStore.CompleteOutcome.Applied
        assertTrue(wrong.result is AttemptResult.Rejected)
        bobSession.logout()
    }

    @Test
    fun anAlertAlreadyViewedInTheAppIsNotNotifiedAndViewingCancelsItsNotification() = runBlocking<Unit> {
        val viewed = outOfLimit(alice, minute = 10)
        val later = outOfLimit(alice, minute = 11)
        val other = outOfLimit(bob, minute = 12)
        val session = SessionManager { 0L }.also { it.login(alice) }
        val alerts = MonitoringRepository(db, checkNotNull(SessionBinding.of(session, alice)))
        assertEquals(MonitoringRepository.ReadChange.Changed, alerts.markSeen(db.monitoringDao().delivery(viewed)!!.delivery.alertId, t0 + 1))
        val notifier = FakeNotifier()
        val summary = processor(notifier).run()
        assertEquals(1, summary.skippedViewed)
        assertEquals(setOf(later, other), notifier.posts.toSet())
        assertEquals(DeliveryState.Skipped(1, SkipCode.ALREADY_VIEWED, t0), state(viewed))
        assertEquals(MonitoringRepository.ReadChange.Changed, alerts.dismiss(db.monitoringDao().delivery(later)!!.delivery.alertId, t0 + 2))
        assertEquals(1, processor(notifier).run().cancelledNotifications)
        assertEquals(setOf(other), notifier.shade) // Bob's notification is never touched.
        session.logout()
    }

    @Test
    fun deletingAnAccountCancelsOnlyItsNotificationsAndLeavesNoDeliveries() = runBlocking<Unit> {
        val aliceId = outOfLimit(alice, minute = 10)
        val bobId = outOfLimit(bob, minute = 11)
        val notifier = FakeNotifier()
        assertEquals(2, processor(notifier).run().posted)
        assertEquals(1, db.userDao().deleteById(alice))
        assertEquals(1, processor(notifier).reconcile())
        assertEquals(setOf(bobId), notifier.shade)
        assertEquals(listOf(aliceId), notifier.cancelled)
        val raw = db.openHelper.writableDatabase
        raw.query("SELECT COUNT(*) FROM alert_deliveries d LEFT JOIN alerts a ON a.id = d.alertId WHERE a.id IS NULL").use {
            it.moveToFirst(); assertEquals(0, it.getInt(0))
        }
    }

    @Test
    fun runSummariesCarryNoHealthDataOrIdentifiers() = runBlocking<Unit> {
        outOfLimit(alice)
        val text = processor(FakeNotifier()).run().toString()
        assertFalse(text.contains("140") || text.contains("bpm") || text.contains("HEART") || text.contains("userId") || text.contains("owner"))
    }

    // ---- Task 5: 24-hour expiry, from detection time ----

    @Test
    fun onlyAlertsDetectedLessThan24HoursAgoAreNotified() = runBlocking<Unit> {
        now = t0 + 10 * day
        val processingAt = now
        val oneHour = outOfLimit(alice, minute = 10, detectedAt = processingAt - hour)
        val almost = outOfLimit(alice, minute = 11, detectedAt = processingAt - day + 60_000)
        val exactly = outOfLimit(alice, minute = 12, detectedAt = processingAt - day)
        val older = outOfLimit(bob, minute = 13, detectedAt = processingAt - day - 1)
        val historical = outOfLimit(bob, minute = 14, detectedAt = processingAt - hour, date = "1900-01-01") // Measured in 1900, saved an hour ago.
        val future = outOfLimit(bob, minute = 15, detectedAt = processingAt + hour) // Clock moved back after saving.
        val notifier = FakeNotifier()
        val summary = processor(notifier).run()
        assertEquals(2, summary.expired)
        assertEquals(setOf(oneHour, almost, historical), notifier.posts.toSet())
        // A future detection time is never expired early; it becomes due at its detection time (Phase 2A rule).
        assertEquals(DeliveryState.Pending(0, processingAt + hour), state(future))
        now = processingAt + hour
        assertEquals(1, processor(notifier).run().posted)
        assertTrue(future in notifier.posts)
        assertEquals(DeliveryState.Skipped(0, SkipCode.EXPIRED, processingAt), state(exactly)) // Exactly 24 h: expired; no attempt.
        assertEquals(DeliveryState.Skipped(0, SkipCode.EXPIRED, processingAt), state(older))
        assertEquals(6, db.monitoringDao().alerts(alice).size + db.monitoringDao().alerts(bob).size) // Alerts are never deleted.
    }

    @Test
    fun permissionRestoredAfterSeveralDaysReleasesNoBacklog() = runBlocking<Unit> {
        val stale = (0 until 4).map { outOfLimit(alice, minute = 10 + it) }
        val notifier = FakeNotifier(NotificationAvailability.PERMISSION_DENIED)
        now = t0 + 3 * day // Notifications were off for three days; no run happened meanwhile.
        val fresh = outOfLimit(bob, minute = 20, detectedAt = now - hour)
        notifier.availability = NotificationAvailability.AVAILABLE
        val summary = processor(notifier).run()
        assertEquals(4, summary.expired)
        assertEquals(listOf(fresh), notifier.posts)
        for (id in stale) assertEquals(DeliveryState.Skipped(0, SkipCode.EXPIRED, now), state(id))
    }

    @Test
    fun expiryRunsEvenWhileBlockedAndKeepsAttemptCountsAndOtherChannels() = runBlocking<Unit> {
        val retried = outOfLimit(alice, minute = 10)
        processor(FakeNotifier().apply { results = { PostResult.TransientFailure } }).run() // One real attempt.
        val held = outOfLimit(alice, minute = 11)
        AlertDeliveryStore(db, policy, 2 * day).claim(held, now) // Another worker holds a lease that is still live at expiry time.
        val alertId = db.monitoringDao().delivery(retried)!!.delivery.alertId
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO alert_deliveries (alertId, channel, recipientKey, state, attempts, nextAttemptAt, rowVersion) " +
                "VALUES ($alertId, 'DESIGNEE_EMAIL', 'contact:9', 'PENDING', 0, $t0, 0)"
        )
        val email = db.monitoringDao().deliveriesForAlert(alertId, alice).single { it.delivery.channel == "DESIGNEE_EMAIL" }.delivery.id
        now = t0 + day
        val blocked = FakeNotifier(NotificationAvailability.APP_NOTIFICATIONS_OFF)
        assertEquals(1, processor(blocked).run().expired) // While blocked, too.
        assertEquals(DeliveryState.Skipped(1, SkipCode.EXPIRED, now), state(retried)) // Keeps its 1 attempt; adds none.
        assertEquals(DeliveryState.InFlight(1, t0, t0 + 2 * day), state(held)) // A live attempt is never expired underneath its worker.
        assertEquals(0L, rowVersion(email)) // E-mail (future Communication) is untouched.
        assertTrue(blocked.posts.isEmpty())
    }

    @Test
    fun aDeliveryThatExpiresDuringTheLookupIsFinalizedWithoutAnAttempt() = runBlocking<Unit> {
        val id = outOfLimit(alice)
        val notifier = FakeNotifier()
        // A long lease keeps the attempt valid, so the 24-hour boundary reached during the lookup is what stops it.
        val longLease = OwnerNotificationProcessor(db, notifier, policy, 2 * day, { now }) { now = t0 + day }
        val summary = longLease.run()
        assertEquals(1, summary.expired)
        assertTrue(notifier.posts.isEmpty())
        assertEquals(DeliveryState.Skipped(0, SkipCode.EXPIRED, t0 + day), state(id))
    }
}
