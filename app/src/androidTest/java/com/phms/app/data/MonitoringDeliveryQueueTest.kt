package com.phms.app.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.monitoring.AttemptResult
import com.phms.app.monitoring.ClaimResult
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryIdentity
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.FailureCode
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.Recipient
import com.phms.app.monitoring.RejectReason
import com.phms.app.monitoring.RetryPolicy
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proposed v10 delivery queue: database-enforced ownership (a delivery inherits its parent
 * alert's owner), malformed-row quarantine, budget finalization, due-time ordering with bounded
 * pagination, and lease/clock boundaries, including two Room instances on one file. Test
 * databases only; phms.db is never touched. No external send happens anywhere.
 */
@RunWith(AndroidJUnit4::class)
class MonitoringDeliveryQueueTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val policy = RetryPolicy(initialDelayMillis = 60_000, multiplier = 2, maxDelayMillis = 600_000, maxAttempts = 3)
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        context.deleteDatabase(FILE)
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceQueue1"))
        bob = db.userDao().insert(testUser("BobQueue001"))
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(FILE)
    }

    private val raw get() = db.openHelper.writableDatabase

    private fun store(leaseMillis: Long = 30_000, database: PhmsDatabase = db) = AlertDeliveryStore(database, policy, leaseMillis)

    /** One valid alert of [owner] with one owner-notification delivery in [state]; returns the delivery id. */
    private suspend fun seed(
        owner: Long, reading: Long, detectedAt: Long,
        state: DeliveryState = DeliveryState.Pending(0, detectedAt), database: PhmsDatabase = db
    ): Long {
        val event = MonitoringEvent.VitalOutOfLimit(owner, reading, 0, "HEART_RATE", detectedAt, detectedAt)
        val dao = database.monitoringDao()
        val alertId = dao.insertAlert(MonitoringRowMapper.alertEntity(event))
        val identity = DeliveryIdentity(event.identity, DeliveryChannel.LOCAL_NOTIFICATION, Recipient.Owner)
        return dao.insertDeliveries(listOf(MonitoringRowMapper.deliveryEntity(alertId, identity, state))).single()
    }

    private fun alertOf(deliveryId: Long): Long =
        raw.query("SELECT alertId FROM alert_deliveries WHERE id = $deliveryId").use { it.moveToFirst(); it.getLong(0) }

    private fun state(deliveryId: Long): String =
        raw.query("SELECT state FROM alert_deliveries WHERE id = $deliveryId").use { it.moveToFirst(); it.getString(0) }

    private fun count(sql: String): Int = raw.query(sql).use { it.moveToFirst(); it.getInt(0) }

    private fun pendingInsert(alertId: Long, channel: String = "LOCAL_NOTIFICATION", recipient: String = "owner") =
        "INSERT INTO alert_deliveries (alertId, channel, recipientKey, state, attempts, nextAttemptAt, rowVersion) " +
            "VALUES ($alertId, '$channel', '$recipient', 'PENDING', 0, $now, 0)"

    // ---- Task 1: ownership integrity enforced by the schema ----

    @Test
    fun aDeliveryHasNoOwnerOfItsOwnAndInheritsItsParentAlertsOwner() = runBlocking<Unit> {
        val columns = raw.query("SELECT name FROM pragma_table_info('alert_deliveries')").use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
        assertFalse("userId" in columns)
        val id = seed(alice, 1, now)
        val aliceAlert = alertOf(id)
        // An Alice alert with a Bob-owned delivery cannot even be written: there is no owner column to disagree.
        assertThrows(SQLiteException::class.java) {
            raw.execSQL(
                "INSERT INTO alert_deliveries (alertId, userId, channel, recipientKey, state, attempts, nextAttemptAt, rowVersion) " +
                    "VALUES ($aliceAlert, $bob, 'DESIGNEE_SMS', 'contact:1', 'PENDING', 0, $now, 0)"
            )
        }
        assertEquals(1, count("SELECT COUNT(*) FROM alert_deliveries"))
        // Bob's owner-scoped query cannot reach it; processing takes the owner from the parent alert.
        assertTrue(db.monitoringDao().deliveriesForAlert(aliceAlert, bob).isEmpty())
        val claimed = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION).claimed.single()
        assertEquals(alice, claimed.ownerId)
        assertEquals(alice, claimed.token.delivery.event.userId)
    }

    @Test
    fun foreignKeysRejectOrphansValidRowsInsertAndDeletionCascades() = runBlocking<Unit> {
        val aliceDelivery = seed(alice, 1, now)
        val bobDelivery = seed(bob, 2, now)
        val aliceAlert = alertOf(aliceDelivery)
        assertThrows(SQLiteConstraintException::class.java) { raw.execSQL(pendingInsert(999_999)) } // No such alert.
        assertThrows(SQLiteConstraintException::class.java) {
            raw.execSQL("UPDATE alert_deliveries SET alertId = 999999 WHERE id = $aliceDelivery")
        }
        // A valid, owner-matched raw insert (a second target of Alice's alert) still works and maps to Alice.
        raw.execSQL(pendingInsert(aliceAlert, "DESIGNEE_SMS", "contact:5"))
        val sms = db.monitoringDao().deliveriesForAlert(aliceAlert, alice).single { it.delivery.channel == "DESIGNEE_SMS" }
        assertEquals(alice, MonitoringRowMapper.deliveryRecord(sms)!!.ownerId)
        raw.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }

        assertEquals(1, db.userDao().deleteById(alice))
        assertEquals(0, count("SELECT COUNT(*) FROM alert_deliveries WHERE alertId = $aliceAlert")) // users -> alerts -> deliveries.
        assertEquals(listOf(bobDelivery), raw.query("SELECT id FROM alert_deliveries").use {
            buildList { while (it.moveToNext()) add(it.getLong(0)) }
        })
        raw.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
    }

    @Test
    fun deliveriesOfMalformedParentAlertsAreNeverClaimable() = runBlocking<Unit> {
        val badUrgency = seed(alice, 1, now - 3)
        val badType = seed(alice, 2, now - 2)
        val badReadState = seed(alice, 3, now - 1)
        val badKey = seed(alice, 4, now - 1)
        val valid = seed(bob, 5, now)
        raw.execSQL("UPDATE alerts SET urgency = 'BOGUS' WHERE id = ${alertOf(badUrgency)}")
        raw.execSQL("UPDATE alerts SET type = 'UNKNOWN' WHERE id = ${alertOf(badType)}")
        raw.execSQL("UPDATE alerts SET dismissedAt = $now WHERE id = ${alertOf(badReadState)}") // Dismissed without seen.
        raw.execSQL("UPDATE alerts SET eventKey = 'v1:vital:999:r0' WHERE id = ${alertOf(badKey)}")
        val malformed = listOf(badUrgency, badType, badReadState, badKey)
        for (id in malformed) assertNull(store().record(id))

        val batch = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION)
        assertEquals(listOf(valid), batch.claimed.map { it.deliveryId })
        assertEquals(4, batch.quarantined)
        for (id in malformed) {
            assertEquals(MonitoringRowMapper.QUARANTINED, state(id))
            assertEquals(AlertDeliveryStore.ClaimOutcome.Malformed, store().claim(id, now))
        }
    }

    // ---- Task 2: queue progress ----

    @Test
    fun aFullPageOfMalformedRowsDoesNotHideLaterValidDeliveries() = runBlocking<Unit> {
        val bad = (1L..5L).map { seed(alice, it, now - 10_000 + it) } // Due first.
        val good = (6L..8L).map { seed(bob, it, now - 1_000 + it) }
        for (id in bad) raw.execSQL("UPDATE alert_deliveries SET attempts = 2 WHERE id = $id") // Attempts without a failure: malformed.
        val batch = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION, limit = 10, pageSize = 5)
        assertEquals(good, batch.claimed.map { it.deliveryId })
        assertEquals(5, batch.quarantined)
        assertTrue(bad.all { state(it) == MonitoringRowMapper.QUARANTINED })
        assertTrue(good.all { store().record(it)!!.state is DeliveryState.InFlight })
    }

    @Test
    fun overBudgetRowsAreFinalizedAndValidRowsBehindThemAreClaimed() = runBlocking<Unit> {
        val spent = (1L..4L).map { seed(alice, it, now - 10_000 + it, DeliveryState.Pending(3, now - 10_000 + it, FailureCode.TIMEOUT)) }
        val fresh = seed(alice, 9, now - 1)
        val batch = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION, limit = 1, pageSize = 2)
        assertEquals(listOf(fresh), batch.claimed.map { it.deliveryId })
        assertEquals(4, batch.exhausted)
        for (id in spent) assertEquals(DeliveryState.Exhausted(3, now), store().record(id)!!.state)
        assertEquals(0, store().claimDue(now + 29_999, DeliveryChannel.LOCAL_NOTIFICATION).scanned) // Nothing left in the queue except the in-flight lease ...
        assertEquals(1, store().claimDue(now + 30_000, DeliveryChannel.LOCAL_NOTIFICATION).claimed.size) // ... which is recovered when it expires.
    }

    @Test
    fun anExpiredFinalAttemptIsRecoveredAsExhausted() = runBlocking<Unit> {
        val held = seed(alice, 1, now - 100_000, DeliveryState.InFlight(3, now - 100_000, now + 5_000)) // Final attempt, lease live.
        val expired = seed(alice, 2, now - 100_000, DeliveryState.InFlight(3, now - 100_000, now - 1)) // Final attempt, lease gone.
        val retry = seed(alice, 3, now - 100_000, DeliveryState.InFlight(2, now - 100_000, now - 1)) // Budget left.
        val batch = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION)
        assertEquals(1, batch.exhausted)
        assertEquals(DeliveryState.Exhausted(3, now), store().record(expired)!!.state)
        assertEquals(listOf(retry to 3), batch.claimed.map { it.deliveryId to it.token.generation })
        assertEquals(DeliveryState.InFlight(3, now - 100_000, now + 5_000), store().record(held)!!.state)
        assertEquals(1, store().claimDue(now + 5_000, DeliveryChannel.LOCAL_NOTIFICATION).exhausted)
        assertEquals(DeliveryState.Exhausted(3, now + 5_000), store().record(held)!!.state)
    }

    @Test
    fun claimsFollowDueTimeThenIdNotInsertionOrder() = runBlocking<Unit> {
        val ids = listOf(now - 1, now - 500, now - 500, now - 900).mapIndexed { i, due -> seed(if (i % 2 == 0) alice else bob, i + 1L, due) }
        val notYetDue = seed(alice, 9, now + 1)
        val batch = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION, pageSize = 1)
        assertEquals(listOf(ids[3], ids[1], ids[2], ids[0]), batch.claimed.map { it.deliveryId })
        assertEquals(DeliveryState.Pending(0, now + 1), store().record(notYetDue)!!.state)
        // An expired lease is queued by its expiry time, among pending rows.
        val a = seed(alice, 20, now + 2_000)
        val b = seed(bob, 21, now + 1_000, DeliveryState.InFlight(1, now, now + 1_500))
        assertEquals(listOf(notYetDue, b, a), store().claimDue(now + 2_000, DeliveryChannel.LOCAL_NOTIFICATION).claimed.map { it.deliveryId })
    }

    @Test
    fun scanningIsBoundedAndResumes() = runBlocking<Unit> {
        val bad = (1L..6L).map { seed(alice, it, now - it) }
        for (id in bad) raw.execSQL("UPDATE alert_deliveries SET claimedAt = 1 WHERE id = $id") // Stray column: malformed.
        val first = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION, maxScan = 4, pageSize = 3)
        assertEquals(4, first.scanned)
        assertEquals(4, first.quarantined)
        val second = store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION, maxScan = 4, pageSize = 3)
        assertEquals(2, second.scanned)
        assertEquals(0, store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION).scanned)
    }

    @Test
    fun competingScannersNeverClaimTheSameAttemptTwice() = runBlocking<Unit> {
        val owners = mutableMapOf<Long, Long>()
        repeat(24) { n -> val owner = if (n % 2 == 0) alice else bob; owners[seed(owner, n + 1L, now - n)] = owner }
        val start = CompletableDeferred<Unit>()
        val runs = (1..4).map { async(Dispatchers.IO) { start.await(); store().claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION, limit = 24, pageSize = 5) } }
        start.complete(Unit)
        val claimed = runs.awaitAll().flatMap { it.claimed }
        assertEquals(claimed.size, claimed.map { it.deliveryId }.toSet().size) // No duplicate successful claims.
        assertEquals(owners.keys, claimed.map { it.deliveryId }.toSet())
        for (c in claimed) {
            assertEquals(owners.getValue(c.deliveryId), c.ownerId)
            assertEquals(1, c.token.generation)
        }
    }

    // ---- Task 3: lease and clock boundaries ----

    @Test
    fun aResultAfterLeaseExpiryIsAcceptedOnlyUntilAnotherAttemptIsClaimed() = runBlocking<Unit> {
        val store = store(leaseMillis = 30_000)
        val id = seed(alice, 1, now)
        val claim = store.claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION).claimed.single()
        assertTrue(store.isLeaseCurrent(id, claim.token, now + 29_999))
        assertFalse(store.isLeaseCurrent(id, claim.token, now + 30_000)) // A worker must not start a send now.
        assertFalse(store.isLeaseCurrent(id, claim.token, now - 1)) // Nor before its own claim (clock rollback).
        // Expired but not yet reclaimed: the late result is recorded (the attempt may have reached its target).
        val late = store.complete(id, claim.token, DeliveryOutcome.PostedLocally, now + 45_000) as AlertDeliveryStore.CompleteOutcome.Applied
        assertTrue(late.result is AttemptResult.Accepted)
        assertEquals(DeliveryState.Completed(1, DeliveryOutcome.PostedLocally, now + 45_000), store.record(id)!!.state)

        val other = seed(alice, 2, now)
        val first = store.claim(other, now) as AlertDeliveryStore.ClaimOutcome.Claimed
        val second = store.claim(other, now + 30_000) as AlertDeliveryStore.ClaimOutcome.Claimed // Reclaimed after expiry.
        assertFalse(store.isLeaseCurrent(other, first.token, now + 30_001))
        assertTrue(store.isLeaseCurrent(other, second.token, now + 30_001))
        val stale = store.complete(other, first.token, DeliveryOutcome.PostedLocally, now + 30_002) as AlertDeliveryStore.CompleteOutcome.Applied
        assertEquals(RejectReason.STALE_ATTEMPT, (stale.result as AttemptResult.Rejected).reason)
        assertEquals(DeliveryState.InFlight(2, now + 30_000, now + 60_000), store.record(other)!!.state)
    }

    @Test
    fun aCompletionTimeEarlierThanItsClaimIsClampedToTheClaim() = runBlocking<Unit> {
        val store = store()
        val id = seed(alice, 1, now)
        val first = store.claim(id, now) as AlertDeliveryStore.ClaimOutcome.Claimed
        store.complete(id, first.token, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), now - 50_000) // Clock rolled back.
        assertEquals(DeliveryState.Pending(1, now + 60_000, FailureCode.TRANSIENT), store.record(id)!!.state)
        val second = store.claim(id, now + 60_000) as AlertDeliveryStore.ClaimOutcome.Claimed
        store.complete(id, second.token, DeliveryOutcome.PostedLocally, 5)
        assertEquals(DeliveryState.Completed(2, DeliveryOutcome.PostedLocally, now + 60_000), store.record(id)!!.state)
    }

    @Test
    fun leaseArithmeticSaturatesAtLongMaxValue() = runBlocking<Unit> {
        val forever = store(leaseMillis = Long.MAX_VALUE)
        val id = seed(alice, 1, now)
        forever.claim(id, now) as AlertDeliveryStore.ClaimOutcome.Claimed
        assertEquals(DeliveryState.InFlight(1, now, Long.MAX_VALUE), forever.record(id)!!.state) // Saturated, and round-trips.
        assertTrue((forever.claim(id, Long.MAX_VALUE - 1) as AlertDeliveryStore.ClaimOutcome.NotClaimed).result is ClaimResult.AlreadyClaimed)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { forever.claim(id, Long.MAX_VALUE) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { forever.claimDue(Long.MAX_VALUE, DeliveryChannel.LOCAL_NOTIFICATION) } }

        val nearMax = seed(alice, 2, now)
        val claim = store().claim(nearMax, Long.MAX_VALUE - 1) as AlertDeliveryStore.ClaimOutcome.Claimed
        assertEquals(DeliveryState.InFlight(1, Long.MAX_VALUE - 1, Long.MAX_VALUE), store().record(nearMax)!!.state)
        assertTrue(store().isLeaseCurrent(nearMax, claim.token, Long.MAX_VALUE - 1))
        assertFalse(store().isLeaseCurrent(nearMax, claim.token, Long.MAX_VALUE))
    }

    @Test
    fun twoRoomInstancesOnOneFileHaveExactlyOneWinnerPerAttempt() = runBlocking<Unit> {
        fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, FILE)
            .addMigrations(*PhmsDatabase.MIGRATIONS).addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        val first = open()
        val second = open()
        try {
            val owner = first.userDao().insert(testUser("FileQueue01"))
            val single = (1L..10L).map { seed(owner, it, now, database = first) }
            for (id in single) {
                val start = CompletableDeferred<Unit>()
                val racers = listOf(first, second).map { database ->
                    async(Dispatchers.IO) { start.await(); store(database = database).claim(id, now) }
                }
                start.complete(Unit)
                assertEquals(1, racers.awaitAll().count { it is AlertDeliveryStore.ClaimOutcome.Claimed })
            }
            val batch = (11L..30L).map { seed(owner, it, now - it, database = first) }
            val start = CompletableDeferred<Unit>()
            val scans = listOf(first, second, first, second).map { database ->
                async(Dispatchers.IO) { start.await(); store(database = database).claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION, limit = 20, pageSize = 4) }
            }
            start.complete(Unit)
            val claimed = scans.awaitAll().flatMap { it.claimed }.map { it.deliveryId }
            assertEquals(claimed.size, claimed.toSet().size)
            assertEquals(batch.toSet(), claimed.toSet())
            // Both instances see the same durable result.
            for (id in batch) assertEquals(store(database = first).record(id), store(database = second).record(id))
        } finally {
            first.close()
            second.close()
        }
    }

    private companion object {
        const val FILE = "phms-delivery-queue-test.db"
    }
}
