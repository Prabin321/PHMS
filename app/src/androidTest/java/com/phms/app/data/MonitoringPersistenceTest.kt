package com.phms.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.monitoring.AuthorizedDesignees
import com.phms.app.monitoring.ClaimResult
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.EventDeliveryPlan
import com.phms.app.monitoring.FailureCode
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.MonitoringEventWriter
import com.phms.app.monitoring.RejectReason
import com.phms.app.monitoring.AttemptResult
import com.phms.app.monitoring.RetryPolicy
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalEditLoad
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSaveResult
import com.phms.app.vitals.VitalSignsService
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * MON-004 on the proposed Room v10: migration, alerts recorded in the reading's transaction,
 * owner-scoped read state, and durable delivery attempts. Test databases only; phms.db is never touched.
 */
@RunWith(AndroidJUnit4::class)
class MonitoringPersistenceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val zone = ZoneOffset.UTC
    private val now = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(zone).toEpochMilli()
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L

    /** Runs synchronously as each SQL statement starts (failure and session-change injection). */
    @Volatile private var onSql: ((String) -> Unit)? = null

    @Before
    fun setUp() = runBlocking<Unit> {
        for (name in FILES) context.deleteDatabase(name)
        db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .setQueryCallback({ sql, _ -> onSql?.invoke(sql) }, java.util.concurrent.Executor { it.run() })
            .build()
        alice = db.userDao().insert(testUser("AliceMon01"))
        bob = db.userDao().insert(testUser("BobMon0001"))
    }

    @After
    fun tearDown() {
        db.close()
        for (name in FILES) context.deleteDatabase(name)
    }

    private class Signed(val session: SessionManager, val binding: SessionBinding)

    private fun signIn(userId: Long): Signed {
        val session = SessionManager { 0L }
        session.login(userId)
        return Signed(session, checkNotNull(SessionBinding.of(session, userId)))
    }

    private fun vitals(signed: Signed, database: PhmsDatabase = db) =
        VitalSignsService(VitalSignsRepository(database, signed.binding), VitalAlertHandoff.NoDeliveryWorker, { now }, { zone })

    private fun hr(value: String, date: String = "2026-11-26", time: String = "08:30") =
        VitalReadingInput("HEART_RATE", value, "", "bpm", date, time)

    private suspend fun saved(service: VitalSignsService, input: VitalReadingInput) = service.record(input) as VitalSaveResult.Saved

    private suspend fun edit(service: VitalSignsService, id: Long, input: VitalReadingInput) =
        service.edit(id, input, (service.loadForEdit(id) as VitalEditLoad.Loaded).reading)

    private suspend fun alerts(owner: Long) = db.monitoringDao().alerts(owner)

    // ---- Migration and schema ----

    @Test
    fun version9UpgradesToVersion10PreservingEveryRow() = runBlocking<Unit> {
        ExportedSchema.create(context, V9_FILE, 9).use { old ->
            old.execSQL(
                "INSERT INTO users (id, firstName, lastName, loginId, loginIdKey, email, emailKey, phoneRegion, phoneDialingCode, " +
                    "phoneText, passwordHash, passwordSalt, securityQuestion, securityAnswerHash, securityAnswerSalt, failedLoginCount, " +
                    "failedResetCount, resetLockedUntil) VALUES (5, 'Old', 'User', 'OldMon0001', 'oldmon0001', 'o@example.test', " +
                    "'o@example.test', 'US', '+1', '+12025550101', x'01', x'02', 'What is your birth city?', x'03', x'04', 1, 0, 0)"
            )
            old.execSQL("INSERT INTO vital_signs (id, userId, type, value1, value2, unit, recordedAt, updatedAt, outOfLimit) " +
                "VALUES (9, 5, 'HEART_RATE', 140, NULL, 'bpm', -2208988800000, 0, 1)")
            old.execSQL("INSERT INTO vital_limits (id, userId, type, min1, max1, min2, max2) VALUES (3, 5, 'HEART_RATE', 60, 100, NULL, NULL)")
        }
        val room = Room.databaseBuilder(context, PhmsDatabase::class.java, V9_FILE)
            .addMigrations(*PhmsDatabase.MIGRATIONS).addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        try {
            val raw = room.openHelper.writableDatabase
            assertEquals(10, raw.version)
            assertEquals(1, room.userDao().findById(5)!!.failedLoginCount)
            val reading = room.vitalSignDao().getById(9, 5)!!
            assertEquals(-2208988800000L, reading.recordedAt)
            assertTrue(reading.outOfLimit)
            assertEquals(100.0, room.vitalLimitDao().getForUserAndType(5, "HEART_RATE")!!.max1, 0.0)
            assertTrue(room.monitoringDao().alerts(5).isEmpty()) // Migration creates no retroactive alerts.
            raw.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
        } finally {
            room.close()
        }
    }

    @Test
    fun freshVersion10HasCascadingMonitoringTables() = runBlocking<Unit> {
        val raw = db.openHelper.writableDatabase
        assertEquals(10, raw.version)
        fun fks(table: String) = raw.query("SELECT \"table\", on_delete FROM pragma_foreign_key_list('$table') ORDER BY \"table\"").use {
            buildList { while (it.moveToNext()) add(it.getString(0) to it.getString(1)) }
        }
        assertEquals(listOf("users" to "CASCADE"), fks("alerts"))
        // A delivery's only owner link is its parent alert: users -> alerts -> alert_deliveries.
        assertEquals(listOf("alerts" to "CASCADE"), fks("alert_deliveries"))
    }

    // ---- MON-004 recording in the reading's transaction ----

    @Test
    fun outOfLimitReadingCreatesOneAlertWithOneOwnerDeliveryInTheSameTransaction() = runBlocking<Unit> {
        val service = vitals(signIn(alice))
        assertTrue(alerts(alice).isEmpty())
        saved(service, hr("80")) // Within limits: no alert.
        assertTrue(alerts(alice).isEmpty())
        val out = saved(service, hr("140"))
        val alert = alerts(alice).single()
        assertEquals("v1:vital:${out.readingId}:r0", alert.eventKey)
        assertEquals(out.readingId, alert.sourceId)
        assertEquals("HEART_RATE", alert.sourceCode)
        assertEquals(now, alert.detectedAt)
        val deliveries = db.monitoringDao().deliveriesForAlert(alert.id, alice)
        assertEquals(1, deliveries.size)
        val record = MonitoringRowMapper.deliveryRecord(deliveries.single())!!
        assertEquals(DeliveryChannel.LOCAL_NOTIFICATION, record.identity.channel)
        assertEquals(DeliveryState.Pending(0, now), record.state)
        // Only identities and times are stored: no measured value, unit or limit columns exist.
        assertTrue(alert.toString().let { !it.contains("140") && !it.contains("bpm") })
    }

    @Test
    fun historicalReadingAlertKeepsItsMeasurementTime() = runBlocking<Unit> {
        val service = vitals(signIn(alice))
        saved(service, hr("140", date = "1900-01-01", time = "00:00"))
        val alert = alerts(alice).single()
        assertEquals(-2208988800000L, alert.occurredAt)
        assertEquals(-2208988800000L, MonitoringRowMapper.alertRecord(alert)!!.event.occurredAt)
    }

    @Test
    fun alertPersistenceFailureRollsBackTheReading() = runBlocking<Unit> {
        val service = vitals(signIn(alice))
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE alerts RENAME TO alerts_unavailable")
        assertEquals(VitalSaveResult.Failed, service.record(hr("140")))
        raw.execSQL("ALTER TABLE alerts_unavailable RENAME TO alerts")
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty()) // The reading rolled back too.
        assertTrue(alerts(alice).isEmpty())
        // In-limit readings do not touch the alerts table.
        raw.execSQL("ALTER TABLE alerts RENAME TO alerts_unavailable")
        assertTrue(service.record(hr("80")) is VitalSaveResult.Saved)
        raw.execSQL("ALTER TABLE alerts_unavailable RENAME TO alerts")
    }

    private suspend fun committed(owner: Long): Triple<Int, Int, Int> {
        val raw = db.openHelper.writableDatabase
        fun count(sql: String) = raw.query(sql).use { it.moveToFirst(); it.getInt(0) }
        return Triple(
            count("SELECT COUNT(*) FROM vital_signs WHERE userId = $owner"),
            count("SELECT COUNT(*) FROM alerts WHERE userId = $owner"),
            count("SELECT COUNT(*) FROM alert_deliveries d JOIN alerts a ON a.id = d.alertId WHERE a.userId = $owner")
        )
    }

    @Test
    fun successfulOutOfLimitSaveCommitsReadingAlertAndDeliveryTogether() = runBlocking<Unit> {
        val result = saved(vitals(signIn(alice)), hr("140"))
        assertTrue(result.outOfLimit)
        assertEquals(Triple(1, 1, 1), committed(alice)) // Atomicity itself: see the two rollback tests below.
        assertEquals(result.readingId, alerts(alice).single().sourceId)
        assertEquals(Triple(0, 0, 0), committed(bob))
    }

    @Test
    fun deliveryWriteFailureRollsBackTheReadingAndTheAlert() = runBlocking<Unit> {
        val service = vitals(signIn(alice))
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE alert_deliveries RENAME TO alert_deliveries_unavailable") // The alert insert succeeds; the delivery insert fails.
        try {
            assertEquals(VitalSaveResult.Failed, service.record(hr("140")))
        } finally {
            raw.execSQL("ALTER TABLE alert_deliveries_unavailable RENAME TO alert_deliveries")
        }
        assertEquals(Triple(0, 0, 0), committed(alice))
        assertTrue(saved(service, hr("141")).outOfLimit) // Recovers once storage does.
        assertEquals(Triple(1, 1, 1), committed(alice))
    }

    @Test
    fun logoutAfterTheDeliveryInsertCommitsNothing() = runBlocking<Unit> {
        val signed = signIn(alice)
        val service = vitals(signed)
        var injected = false
        // Logout lands after the delivery row is written but before the transaction's final authorization.
        onSql = { sql -> if (sql.startsWith("INSERT OR ABORT INTO `alert_deliveries`")) { onSql = null; injected = true; signed.session.logout() } }
        assertEquals(VitalSaveResult.SessionEnded, service.record(hr("140")))
        assertTrue(injected)
        assertEquals(Triple(0, 0, 0), committed(alice))
    }

    @Test
    fun endedSessionSavesNeitherReadingNorAlert() = runBlocking<Unit> {
        val signed = signIn(alice)
        val service = vitals(signed)
        signed.session.logout()
        assertEquals(VitalSaveResult.SessionEnded, service.record(hr("140")))
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty())
        assertTrue(alerts(alice).isEmpty())
    }

    @Test
    fun repeatedTransitionsCreateOneAlertPerEnteringRevision() = runBlocking<Unit> {
        val service = vitals(signIn(alice))
        val id = saved(service, hr("80")).readingId
        assertTrue((edit(service, id, hr("140")) as VitalSaveResult.Saved).outOfLimit) // in -> out: alert 1.
        edit(service, id, hr("150")) // out -> out: no alert.
        edit(service, id, hr("90")) // out -> in: no alert.
        edit(service, id, hr("145")) // in -> out: alert 2.
        val keys = alerts(alice).map { it.eventKey }
        assertEquals(2, keys.size)
        assertEquals(2, keys.toSet().size)
        assertTrue(keys.all { it.startsWith("v1:vital:$id:r") && !it.endsWith(":r0") })
    }

    @Test
    fun concurrentEditsRecordOneAlert() = runBlocking<Unit> {
        val service = vitals(signIn(alice))
        val id = saved(service, hr("80")).readingId
        val baseline = (service.loadForEdit(id) as VitalEditLoad.Loaded).reading
        val start = CompletableDeferred<Unit>()
        val results = (1..8).map { n ->
            async(Dispatchers.IO) { start.await(); service.edit(id, hr((130 + n).toString()), baseline) }
        }
        start.complete(Unit)
        assertEquals(1, results.awaitAll().count { it is VitalSaveResult.Saved })
        assertEquals(1, alerts(alice).size)
    }

    @Test
    fun duplicateEventKeysAreRejectedByTheDatabase() = runBlocking<Unit> {
        val repository = VitalSignsRepository(db, signIn(alice).binding)
        val event = MonitoringEvent.VitalOutOfLimit(alice, 77, 0, "HEART_RATE", now, now)
        val plan = EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(alice))
        val results = repository.inTransaction { listOf(monitoring.record(plan), monitoring.record(plan)) }
        assertEquals(listOf(MonitoringEventWriter.RecordResult.RECORDED, MonitoringEventWriter.RecordResult.ALREADY_RECORDED), results)
        assertEquals(MonitoringEventWriter.RecordResult.ALREADY_RECORDED, repository.inTransaction { monitoring.record(plan) })
        assertEquals(1, alerts(alice).size)
        assertEquals(1, db.monitoringDao().deliveriesForAlert(alerts(alice).single().id, alice).size)
        // Even raw SQL cannot insert a second alert with the same owner and key.
        assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO alerts (userId, type, eventKey, sourceId, sourceRevision, sourceCode, occurredAt, detectedAt, urgency) " +
                    "VALUES ($alice, 'VITAL_OUT_OF_LIMIT', '${event.identity.key}', 77, 0, 'HEART_RATE', $now, $now, 'ATTENTION')"
            )
        }
    }

    @Test
    fun monitoringWriterIsOwnerBoundAndCannotEscapeItsTransaction() = runBlocking<Unit> {
        val repository = VitalSignsRepository(db, signIn(alice).binding)
        val bobEvent = MonitoringEvent.VitalOutOfLimit(bob, 1, 0, "HEART_RATE", now, now)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repository.inTransaction { monitoring.record(EventDeliveryPlan.forEvent(bobEvent, AuthorizedDesignees.none(bob))) } }
        }
        val leaked = repository.inTransaction { monitoring }
        val event = MonitoringEvent.VitalOutOfLimit(alice, 2, 0, "HEART_RATE", now, now)
        val plan = EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(alice))
        assertThrows(IllegalStateException::class.java) { runBlocking { leaked.record(plan) } } // After its transaction.
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.inTransaction { leaked.record(plan) } } } // Inside another.
        assertTrue(alerts(alice).isEmpty())
    }

    // ---- Ownership, read state, deletion ----

    @Test
    fun alertsAreOwnerScopedAndReadStatePersistsAndIsConditional() = runBlocking<Unit> {
        fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, FILE)
            .addMigrations(*PhmsDatabase.MIGRATIONS).addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        val first = open()
        val owner = first.userDao().insert(testUser("ReadMon001"))
        val other = first.userDao().insert(testUser("ReadMon002"))
        val signed = signIn(owner)
        saved(vitals(signed, first), hr("140"))
        saved(vitals(signIn(other), first), hr("141"))
        val repo = MonitoringRepository(first, signed.binding)
        val alertId = first.monitoringDao().alerts(owner).single().id
        val otherAlert = first.monitoringDao().alerts(other).single().id
        assertEquals(MonitoringRepository.ReadChange.NotFound, repo.markSeen(otherAlert, now + 1)) // Another account's alert.
        assertEquals(listOf(alertId), repo.observeAlerts().first().valueIfCurrent()!!.map { it.alertId })
        assertEquals(MonitoringRepository.ReadChange.Changed, repo.markSeen(alertId, now + 5))
        assertEquals(MonitoringRepository.ReadChange.Unchanged, repo.markSeen(alertId, now + 9))
        assertEquals(MonitoringRepository.ReadChange.Changed, repo.dismiss(alertId, now + 7))
        assertEquals(MonitoringRepository.ReadChange.Unchanged, repo.dismiss(alertId, now - 99_999)) // Replay after clock rollback.
        assertNull(first.monitoringDao().alerts(other).single().seenAt) // Other account untouched.
        first.close()

        val reopened = open()
        try {
            val row = reopened.monitoringDao().alerts(owner).single()
            assertEquals(now + 5, row.seenAt)
            assertEquals(now + 7, row.dismissedAt)
            // The conditional update writes only if the row still has the state that was read.
            assertEquals(0, reopened.monitoringDao().updateReadState(row.id, owner, now + 1, null, null, null))
            assertEquals(0, reopened.monitoringDao().updateReadState(row.id, other, now + 1, now + 1, now + 5, now + 7))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun loggedOutRepositoryCannotChangeReadState() = runBlocking<Unit> {
        val signed = signIn(alice)
        saved(vitals(signed), hr("140"))
        val repo = MonitoringRepository(db, signed.binding)
        val id = alerts(alice).single().id
        signed.session.logout()
        assertThrows(IllegalStateException::class.java) { runBlocking { repo.markSeen(id, now + 1) } }
        assertNull(alerts(alice).single().seenAt)
        assertTrue(repo.observeAlerts().toList().isEmpty()) // An ended session observes nothing.
    }

    @Test
    fun deletingAnAccountCascadesItsAlertsAndDeliveriesOnly() = runBlocking<Unit> {
        saved(vitals(signIn(alice)), hr("140"))
        saved(vitals(signIn(bob)), hr("140"))
        assertEquals(1, db.userDao().deleteById(alice))
        assertTrue(alerts(alice).isEmpty())
        val raw = db.openHelper.writableDatabase
        raw.query("SELECT COUNT(*) FROM alert_deliveries").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) } // Only Bob's.
        raw.query("SELECT COUNT(*) FROM alert_deliveries d LEFT JOIN alerts a ON a.id = d.alertId WHERE a.id IS NULL").use {
            it.moveToFirst(); assertEquals(0, it.getInt(0)) // No orphans.
        }
        raw.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
        assertEquals(1, alerts(bob).size)
        assertEquals(1, db.monitoringDao().deliveriesForAlert(alerts(bob).single().id, bob).size)
    }

    // ---- Durable delivery attempts ----

    private val policy = RetryPolicy(initialDelayMillis = 60_000, multiplier = 2, maxDelayMillis = 600_000, maxAttempts = 3)

    private fun state(deliveryId: Long): String =
        db.openHelper.writableDatabase.query("SELECT state FROM alert_deliveries WHERE id = $deliveryId").use { it.moveToFirst(); it.getString(0) }

    private suspend fun deliveryId(owner: Long) =
        db.monitoringDao().deliveriesForAlert(alerts(owner).single().id, owner).single().delivery.id

    @Test
    fun competingClaimsHaveExactlyOneWinner() = runBlocking<Unit> {
        saved(vitals(signIn(alice)), hr("140"))
        val id = deliveryId(alice)
        val stores = (1..6).map { AlertDeliveryStore(db, policy, leaseMillis = 30_000) }
        val start = CompletableDeferred<Unit>()
        val outcomes = stores.map { store -> async(Dispatchers.IO) { start.await(); store.claim(id, now) } }
        start.complete(Unit)
        val results = outcomes.awaitAll()
        assertEquals(1, results.count { it is AlertDeliveryStore.ClaimOutcome.Claimed })
        assertTrue(results.filterNot { it is AlertDeliveryStore.ClaimOutcome.Claimed }.all {
            it == AlertDeliveryStore.ClaimOutcome.LostRace ||
                (it is AlertDeliveryStore.ClaimOutcome.NotClaimed && it.result is ClaimResult.AlreadyClaimed)
        })
        assertEquals(DeliveryState.InFlight(1, now, now + 30_000), stores.first().record(id)!!.state)
    }

    @Test
    fun leasesExpireStaleResultsAreRejectedAndOutcomesPersist() = runBlocking<Unit> {
        saved(vitals(signIn(alice)), hr("140"))
        val id = deliveryId(alice)
        val store = AlertDeliveryStore(db, policy, leaseMillis = 30_000)
        val first = store.claimDue(now, DeliveryChannel.LOCAL_NOTIFICATION).claimed.single()
        assertEquals(1, first.token.generation)
        assertTrue(store.claimDue(now + 29_999, DeliveryChannel.LOCAL_NOTIFICATION).claimed.isEmpty()) // Lease still held.
        val second = store.claimDue(now + 30_000, DeliveryChannel.LOCAL_NOTIFICATION).claimed.single() // Expired lease recovered.
        assertEquals(2, second.token.generation)
        // The expired holder's late success is stale and changes nothing.
        val stale = store.complete(id, first.token, DeliveryOutcome.PostedLocally, now + 30_001) as AlertDeliveryStore.CompleteOutcome.Applied
        assertEquals(RejectReason.STALE_ATTEMPT, (stale.result as AttemptResult.Rejected).reason)
        assertEquals(DeliveryState.InFlight(2, now + 30_000, now + 60_000), store.record(id)!!.state)
        // The current holder's failure schedules a retry, durably.
        store.complete(id, second.token, DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT), now + 30_002)
        assertEquals(DeliveryState.Pending(2, now + 30_002 + 120_000, FailureCode.TRANSIENT), store.record(id)!!.state)
        val third = store.claimDue(now + 200_000, DeliveryChannel.LOCAL_NOTIFICATION).claimed.single()
        assertEquals(3, third.token.generation)
        store.complete(id, third.token, DeliveryOutcome.PostedLocally, now + 200_001)
        assertEquals(DeliveryState.Completed(3, DeliveryOutcome.PostedLocally, now + 200_001), store.record(id)!!.state)
        val duplicate = store.complete(id, third.token, DeliveryOutcome.PostedLocally, now + 200_002) as AlertDeliveryStore.CompleteOutcome.Applied
        assertTrue(duplicate.result is AttemptResult.Duplicate)
        assertTrue(store.claimDue(now + 10_000_000, DeliveryChannel.LOCAL_NOTIFICATION).claimed.isEmpty())
    }

    @Test
    fun retryBudgetExhaustsDurably() = runBlocking<Unit> {
        saved(vitals(signIn(alice)), hr("140"))
        val id = deliveryId(alice)
        val store = AlertDeliveryStore(db, policy, leaseMillis = 30_000)
        var t = now
        repeat(3) {
            val claim = store.claimDue(t, DeliveryChannel.LOCAL_NOTIFICATION).claimed.single()
            store.complete(id, claim.token, DeliveryOutcome.RetryableFailure(FailureCode.TIMEOUT), t)
            t += 1_000_000
        }
        assertEquals(DeliveryState.Exhausted(3, t - 1_000_000), store.record(id)!!.state)
        assertTrue(store.claimDue(t, DeliveryChannel.LOCAL_NOTIFICATION).claimed.isEmpty())
    }

    @Test
    fun malformedDeliveryRowsAreNeverClaimed() = runBlocking<Unit> {
        saved(vitals(signIn(alice)), hr("140"))
        val id = deliveryId(alice)
        val raw = db.openHelper.writableDatabase
        raw.execSQL("UPDATE alert_deliveries SET attempts = 2 WHERE id = $id") // Attempts without a recorded failure.
        val store = AlertDeliveryStore(db, policy)
        assertNull(store.record(id))
        val batch = store.claimDue(now + 10_000_000, DeliveryChannel.LOCAL_NOTIFICATION)
        assertTrue(batch.claimed.isEmpty())
        assertEquals(1, batch.quarantined) // Taken out of the queue, never attempted.
        assertEquals(MonitoringRowMapper.QUARANTINED, state(id))
        assertEquals(0, store.claimDue(now + 10_000_000, DeliveryChannel.LOCAL_NOTIFICATION).scanned) // No longer a candidate.
        assertEquals(AlertDeliveryStore.ClaimOutcome.Malformed, store.claim(id, now + 10_000_000))
        raw.execSQL("UPDATE alert_deliveries SET attempts = 0, state = 'BOGUS' WHERE id = $id")
        assertEquals(AlertDeliveryStore.ClaimOutcome.Malformed, store.claim(id, now))
        raw.execSQL("UPDATE alerts SET eventKey = 'v1:vital:999:r0' WHERE userId = $alice") // Key no longer matches its source.
        raw.execSQL("UPDATE alert_deliveries SET state = 'PENDING' WHERE id = $id") // A valid delivery of a malformed alert ...
        assertNull(store.record(id)) // ... is itself malformed.
        assertTrue(MonitoringRepository(db, signIn(alice).binding).observeAlerts().first().valueIfCurrent()!!.isEmpty())
    }

    private companion object {
        const val FILE = "phms-monitoring-test.db"
        const val V9_FILE = "phms-monitoring-test-v9.db"
        val FILES = listOf(FILE, V9_FILE)
    }
}
