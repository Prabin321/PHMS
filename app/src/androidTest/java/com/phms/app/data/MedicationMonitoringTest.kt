package com.phms.app.data

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.MedicationReminderEngine
import com.phms.app.ReminderPost
import com.phms.app.ReminderAlarms
import com.phms.app.ReminderNotifier
import com.phms.app.monitoring.AlertPresentation
import com.phms.app.monitoring.AlertType
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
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
 * Medication (Mark's module) integrated with Monitoring on Room v11: missed doses recorded through
 * the Monitoring-owned path, atomically with the dose status; duplicate and concurrent callbacks;
 * Alerts decoding; owner-notification processing; account and session isolation; and the reminder
 * lifecycle (persisted count, blocked notifications, deletion, races). Test databases only.
 */
@RunWith(AndroidJUnit4::class)
class MedicationMonitoringTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val t0 = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val interval = MedicationReminderPolicy.INTERVAL_MILLIS
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L

    /** Runs synchronously as each SQL statement starts (failure and session-change injection). */
    @Volatile private var onSql: ((String) -> Unit)? = null

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, PhmsDatabase::class.java)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .setQueryCallback({ sql, _ -> onSql?.invoke(sql) }, java.util.concurrent.Executor { it.run() })
            .build()
        alice = db.userDao().insert(testUser("AliceMeds01"))
        bob = db.userDao().insert(testUser("BobMeds0001"))
    }

    @After
    fun tearDown() = db.close()

    private class Signed(val session: SessionManager, val binding: SessionBinding)

    private fun signIn(owner: Long): Signed {
        val session = SessionManager { 0L }.also { it.login(owner) }
        return Signed(session, checkNotNull(SessionBinding.of(session, owner)))
    }

    private fun schedule(frequency: String = "Once", reminders: Int = 0) =
        ReminderSchedule("1 tablet", frequency, LocalTime.NOON, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30), reminders)

    /** A scheduled dose of [owner] at [at], inserted as Mark's screen would. */
    private fun dose(owner: Long, at: Long = t0, frequency: String = "Once"): Long = runBlocking {
        db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Medicine A", details = schedule(frequency).encode(),
            status = MedicationDoses.RECORDED, created = at))
    }

    private fun row(id: Long) = runBlocking { db.careDao().byId(id) }

    private fun alertsOf(owner: Long) = runBlocking { db.monitoringDao().alerts(owner) }

    private fun count(sql: String) = db.openHelper.writableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }

    // ---- Missed-dose recording (the confirmed defect) ----

    @Test
    fun aMissedDoseCommitsItsStatusAlertAndOwnerDeliveryTogether() = runBlocking<Unit> {
        val id = dose(alice)
        val repository = MedicationRepository(db, signIn(alice).binding)
        assertTrue(repository.markMissed(id, t0 + 60_000) is MedicationDoses.Finish.Done)
        assertEquals(MedicationDoses.MISSED_SELF_REPORTED, row(id)!!.status)
        val alert = alertsOf(alice).single()
        assertEquals(AlertType.MISSED_DOSE.code, alert.type)
        assertEquals("v1:missed-dose:$id", alert.eventKey)
        assertEquals(id, alert.sourceId)
        assertEquals(MonitoringRowMapper.MISSED_DOSE_SOURCE, alert.sourceCode)
        assertEquals(t0, alert.occurredAt) // The scheduled dose time.
        assertEquals(t0 + 60_000, alert.detectedAt)
        assertFalse(alert.toString().contains("Medicine A") || alert.toString().contains("tablet")) // No name or dosage in Monitoring.
        val delivery = MonitoringRowMapper.deliveryRecord(db.monitoringDao().deliveriesForAlert(alert.id, alice).single())!!
        assertEquals(DeliveryChannel.LOCAL_NOTIFICATION, delivery.identity.channel)
        assertEquals(DeliveryState.Pending(0, t0 + 60_000), delivery.state)
    }

    @Test
    fun aFailedAlertInsertRollsBackTheStatusAndTheNextDose() = runBlocking<Unit> {
        val id = dose(alice, frequency = "Daily")
        val repository = MedicationRepository(db, signIn(alice).binding)
        val raw = db.openHelper.writableDatabase
        for (table in listOf("alerts", "alert_deliveries")) { // The confirmed defect: the alert write fails mid-transaction.
            raw.execSQL("ALTER TABLE $table RENAME TO ${table}_unavailable")
            try {
                assertThrows(SQLiteException::class.java) { runBlocking { repository.markMissed(id, t0 + 60_000) } }
            } finally {
                raw.execSQL("ALTER TABLE ${table}_unavailable RENAME TO $table")
            }
            assertEquals(MedicationDoses.RECORDED, row(id)!!.status) // Rolled back, not silently "missed".
            assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice")) // No next dose.
            assertEquals(0, count("SELECT COUNT(*) FROM alerts"))
        }
        assertTrue(repository.markMissed(id, t0 + 60_000) is MedicationDoses.Finish.Done) // Works once storage does.
        assertEquals(2, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
    }

    @Test
    fun theOldDirectInsertPathFailsButTheMonitoringPathSucceeds() = runBlocking<Unit> {
        // Regression: Mark's original code passed a MissedDose to the vital-only mapper and rolled back.
        val event = MonitoringEvent.MissedDose(alice, 7, t0, t0 + 1)
        assertEquals("v1:missed-dose:7", MonitoringRowMapper.alertEntity(event).eventKey)
        assertEquals(event, MonitoringRowMapper.alertRecord(MonitoringRowMapper.alertEntity(event).copy(id = 1))!!.event)
        // Recording requires the source change's own transaction.
        assertThrows(IllegalStateException::class.java) {
            runBlocking { MonitoringRecorder.recordInTransaction(db, com.phms.app.monitoring.EventDeliveryPlan.forEvent(event, com.phms.app.monitoring.AuthorizedDesignees.none(alice))) }
        }
        assertTrue(alertsOf(alice).isEmpty())
    }

    @Test
    fun duplicateAndConcurrentCallbacksRecordOneTransitionAndOneAlert() = runBlocking<Unit> {
        val id = dose(alice, frequency = "Daily")
        val start = CompletableDeferred<Unit>()
        val results = (1..8).map { n ->
            async(Dispatchers.IO) {
                start.await()
                val status = if (n % 2 == 0) MedicationDoses.MISSED_UNACKNOWLEDGED else MedicationDoses.TAKEN_SELF_REPORTED
                MedicationDoses.finish(db, id, alice, status, t0 + n)
            }
        }
        start.complete(Unit)
        val outcomes = results.awaitAll()
        assertEquals(1, outcomes.count { it is MedicationDoses.Finish.Done }) // Taken and missed race: exactly one wins.
        assertEquals(7, outcomes.count { it == MedicationDoses.Finish.AlreadyFinished })
        val missed = row(id)!!.status.startsWith("Missed")
        assertEquals(if (missed) 1 else 0, alertsOf(alice).size)
        assertEquals(2, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice")) // One next dose, not eight.
        assertEquals(MedicationDoses.Finish.AlreadyFinished, MedicationDoses.finish(db, id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, t0 + 99))
    }

    @Test
    fun aDailyDoseCreatesItsNextDoseWithAFreshReminderCount() = runBlocking<Unit> {
        val id = dose(alice, frequency = "Daily")
        val next = (MedicationDoses.finish(db, id, alice, MedicationDoses.TAKEN_SELF_REPORTED, t0 + 1) as MedicationDoses.Finish.Done).next!!
        assertEquals(MedicationDoses.RECORDED, next.status)
        assertEquals(0, ReminderSchedule.decode(next.details)!!.remindersSent)
        assertTrue(next.created > t0)
        assertTrue(row(id)!!.status.startsWith(MedicationDoses.TAKEN_SELF_REPORTED + " @ "))
        assertTrue(alertsOf(alice).isEmpty()) // Taken: no Monitoring event.
    }

    // ---- Alerts and notifications ----

    @Test
    fun missedDoseAlertsAppearInAlertsAndAreProcessedByTheOwnerNotificationWorker() = runBlocking<Unit> {
        val id = dose(alice)
        val signed = signIn(alice)
        MedicationRepository(db, signed.binding).markMissed(id, t0 + 60_000)
        val shown = MonitoringRepository(db, signed.binding).observeAlerts().first().valueIfCurrent()!!.single()
        val item = AlertPresentation.item(shown, zone)
        assertEquals("Missed dose", item.title)
        assertEquals("A scheduled dose was recorded as missed.", item.reason)
        assertFalse(item.contentDescription.contains("Medicine A"))
        val posted = mutableListOf<Long>()
        val notifier = object : OwnerNotifier {
            override fun availability() = NotificationAvailability.AVAILABLE
            override fun post(deliveryId: Long): PostResult { posted += deliveryId; return PostResult.Posted }
            override fun activeDeliveryIds() = posted.toSet()
            override fun cancel(deliveryId: Long) { posted -= deliveryId }
        }
        assertEquals(1, OwnerNotificationProcessor(db, notifier, nowMillis = { t0 + 120_000 }).run().posted)
        assertEquals(1, posted.size)
    }

    @Test
    fun aMalformedMissedDoseAlertIsNeverShownOrNotified() = runBlocking<Unit> {
        val id = dose(alice)
        MedicationRepository(db, signIn(alice).binding).markMissed(id, t0 + 60_000)
        db.openHelper.writableDatabase.execSQL("UPDATE alerts SET sourceCode = 'NAME' WHERE userId = $alice")
        assertTrue(MonitoringRepository(db, signIn(alice).binding).observeAlerts().first().valueIfCurrent()!!.isEmpty())
        val summary = OwnerNotificationProcessor(db, object : OwnerNotifier {
            override fun availability() = NotificationAvailability.AVAILABLE
            override fun post(deliveryId: Long) = error("Must never post a malformed alert")
            override fun activeDeliveryIds() = emptySet<Long>()
            override fun cancel(deliveryId: Long) = Unit
        }, nowMillis = { t0 + 120_000 }).run()
        assertEquals(1, summary.quarantined)
    }

    // ---- Accounts and sessions ----

    @Test
    fun anotherAccountCanNeitherSeeNorChangeADose() = runBlocking<Unit> {
        val id = dose(alice)
        val bobRepository = MedicationRepository(db, signIn(bob).binding)
        assertEquals(MedicationDoses.Finish.NotFound, bobRepository.markMissed(id, t0 + 1))
        assertEquals(MedicationDoses.Finish.NotFound, bobRepository.markTaken(id, t0 + 1))
        assertEquals(MedicationDoses.Finish.NotFound, MedicationDoses.finish(db, id, bob, MedicationDoses.MISSED_UNACKNOWLEDGED, t0 + 1))
        assertTrue(bobRepository.observeDoses().first().valueIfCurrent()!!.isEmpty())
        assertEquals(MedicationDoses.RECORDED, row(id)!!.status)
        assertTrue(alertsOf(alice).isEmpty() && alertsOf(bob).isEmpty())
    }

    @Test
    fun anEndedOrReplacedSessionCannotReadOrChangeDoses() = runBlocking<Unit> {
        val id = dose(alice)
        val signed = signIn(alice)
        val repository = MedicationRepository(db, signed.binding)
        assertEquals(1, repository.observeDoses().first().valueIfCurrent()!!.size)
        signed.session.logout()
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.markMissed(id, t0 + 1) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.scheduleAcknowledged("X", schedule(), t0) } }
        assertTrue(repository.observeDoses().toList().isEmpty())
        signed.session.login(alice) // The same account again: the old binding stays invalid.
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.markTaken(id, t0 + 1) } }
        assertEquals(MedicationDoses.RECORDED, row(id)!!.status)
        assertTrue(alertsOf(alice).isEmpty())
    }

    @Test
    fun aLogoutInsideTheMissedDoseTransactionCommitsNothing() = runBlocking<Unit> {
        val id = dose(alice, frequency = "Daily")
        val signed = signIn(alice)
        val repository = MedicationRepository(db, signed.binding)
        var injected = false
        // Logout lands after the delivery row is written but before the final authorization.
        onSql = { sql -> if (sql.startsWith("INSERT OR ABORT INTO `alert_deliveries`")) { onSql = null; injected = true; signed.session.logout() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.markMissed(id, t0 + 1) } }
        assertTrue(injected)
        assertEquals(MedicationDoses.RECORDED, row(id)!!.status)
        assertEquals(0, count("SELECT COUNT(*) FROM alerts"))
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
    }

    // ---- Reminder lifecycle ----

    /** Android stand-in: [results] decides each post; [onShow] runs inside the post (races, crashes). */
    private class FakeNotifier(var allowed: Boolean = true) : ReminderNotifier {
        val shown: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val active: MutableSet<Long> = Collections.synchronizedSet(mutableSetOf())
        var results: () -> ReminderPost = { if (allowed) ReminderPost.Posted else ReminderPost.Blocked }
        var onShow: (Long) -> Unit = {}
        override fun canNotify() = allowed
        override fun show(doseId: Long): ReminderPost {
            val result = results()
            if (result == ReminderPost.Posted) { shown += doseId; active += doseId }
            onShow(doseId)
            return result
        }
        override fun cancel(doseId: Long) { active -= doseId }
        override fun activeDoseIds(): Set<Long> = synchronized(active) { active.toSet() }
    }

    /** One alarm per dose, replaced on re-arming (like AlarmManager with one PendingIntent per dose). */
    private class FakeAlarms : ReminderAlarms {
        val scheduled: MutableMap<Long, Long> = Collections.synchronizedMap(mutableMapOf())
        var fail = false
        override fun schedule(doseId: Long, atMillis: Long) {
            if (fail) throw IllegalStateException("AlarmManager unavailable")
            scheduled[doseId] = atMillis
        }
    }

    private class Crash : RuntimeException()

    private var now = t0
    private var monitoringWakes = 0

    private fun engine(notifier: ReminderNotifier, alarms: ReminderAlarms, afterReservation: suspend (Long) -> Unit = {}) =
        MedicationReminderEngine(db, notifier, alarms, { now }, interval, { monitoringWakes++ }, afterReservation)

    private fun stored(id: Long) = ReminderSchedule.decode(row(id)!!.details)!!

    private fun reminders(id: Long) = stored(id).remindersSent

    @Test
    fun fiveAcceptedRemindersThenTheIntendedMissedTransitionAcrossARestart() = runBlocking<Unit> {
        val id = dose(alice)
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        repeat(3) { n ->
            assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine(notifier, alarms).fire(id))
            assertEquals(n + 1, reminders(id)) // Counted only after Android accepted it; stored in the row.
            assertNull(stored(id).reservation) // Reservation resolved.
            assertEquals(now + interval, alarms.scheduled[id])
            now += interval
        }
        val rebooted = FakeAlarms() // Simulated reboot: new alarms, re-armed from Room.
        assertEquals(1, engine(notifier, rebooted).rearmAll())
        assertEquals(now, rebooted.scheduled[id])
        repeat(2) { assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine(notifier, rebooted).fire(id)); now += interval }
        assertEquals(MedicationReminderPolicy.MAX_REMINDERS, reminders(id))
        assertEquals(MedicationReminderEngine.Outcome.MISSED, engine(notifier, rebooted).fire(id))
        assertEquals(MedicationDoses.MISSED_UNACKNOWLEDGED, row(id)!!.status)
        assertEquals(5, notifier.shown.size)
        assertTrue(notifier.active.isEmpty())
        assertEquals(1, alertsOf(alice).size) // MON-003 event with the status.
        assertEquals(1, monitoringWakes)
    }

    @Test
    fun refusedAndFailedPostsNeverCountAndResolveTheReservation() = runBlocking<Unit> {
        val id = dose(alice)
        val alarms = FakeAlarms()
        // Permission lost after the reservation, before posting.
        val revoked = FakeNotifier()
        assertEquals(MedicationReminderEngine.Outcome.NOT_POSTED_BLOCKED, engine(revoked, alarms) { revoked.allowed = false }.fire(id))
        assertEquals(0, reminders(id))
        assertNull(stored(id).reservation)
        assertEquals(now + MedicationReminderPolicy.BLOCKED_RECHECK_MILLIS, alarms.scheduled[id])
        // The notification service fails.
        val failing = FakeNotifier().apply { results = { ReminderPost.Failed } }
        assertEquals(MedicationReminderEngine.Outcome.NOT_POSTED_FAILED, engine(failing, alarms).fire(id))
        assertEquals(0, reminders(id))
        assertEquals(now + interval, alarms.scheduled[id]) // Retried at the alarm armed with the reservation.
        // A blocked channel before reserving: nothing is reserved or counted.
        val blocked = FakeNotifier(allowed = false)
        assertEquals(MedicationReminderEngine.Outcome.WAITING_FOR_NOTIFICATIONS, engine(blocked, alarms).fire(id))
        assertEquals(0, reminders(id))
        assertNull(stored(id).reservation)
        // Notifications come back: the next attempt posts and counts.
        assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine(FakeNotifier(), alarms).fire(id))
        assertEquals(1, reminders(id))
    }

    @Test
    fun duplicateSimultaneousAndLateCallbacksPostAndCountOnce() = runBlocking<Unit> {
        val id = dose(alice)
        val notifier = FakeNotifier()
        val start = CompletableDeferred<Unit>()
        val fires = (1..6).map { async(Dispatchers.IO) { start.await(); engine(notifier, FakeAlarms()).fire(id) } }
        start.complete(Unit)
        val outcomes = fires.awaitAll()
        assertEquals(1, outcomes.count { it == MedicationReminderEngine.Outcome.REMINDED })
        assertEquals(1, reminders(id))
        assertEquals(1, notifier.shown.size)
        // A late duplicate after the rearmed alarm, within the same interval, is ignored.
        assertEquals(MedicationReminderEngine.Outcome.NOT_YET, engine(notifier, FakeAlarms()).fire(id))
        now += interval - 1
        assertEquals(MedicationReminderEngine.Outcome.NOT_YET, engine(notifier, FakeAlarms()).fire(id))
        now += 1
        assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine(notifier, FakeAlarms()).fire(id))
        assertEquals(2, reminders(id))
    }

    @Test
    fun aCrashAtEachTransitionIsRecoveredWithoutFalseCounts() = runBlocking<Unit> {
        val id = dose(alice)
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        // Crash after reserving, before posting: nothing posted or counted; the recovery alarm is armed.
        assertThrows(Crash::class.java) { runBlocking { engine(notifier, alarms) { throw Crash() }.fire(id) } }
        assertEquals(0, reminders(id))
        assertTrue(stored(id).reservation != null)
        assertEquals(now + interval, alarms.scheduled[id])
        assertEquals(MedicationReminderEngine.Outcome.RACED, engine(notifier, alarms).fire(id)) // Reservation still live.
        now += MedicationReminderPolicy.RESERVATION_TIMEOUT_MILLIS
        assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine(notifier, alarms).fire(id)) // Abandoned reservation retaken.
        assertEquals(1, reminders(id))
        // Crash after Android accepted the post, before it was counted: the count stays low, never inflated.
        now += interval
        notifier.onShow = { throw Crash() }
        assertThrows(Crash::class.java) { runBlocking { engine(notifier, alarms).fire(id) } }
        assertEquals(1, reminders(id))
        notifier.onShow = {}
        now += MedicationReminderPolicy.RESERVATION_TIMEOUT_MILLIS
        assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine(notifier, alarms).fire(id)) // Re-posted (same tag) and counted.
        assertEquals(2, reminders(id))
        assertEquals(setOf(id), notifier.active)
    }

    @Test
    fun aDoseFinishedOrDeletedBetweenReservationAndPostIsNeverReminded() = runBlocking<Unit> {
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        val taken = dose(alice)
        val repository = MedicationRepository(db, signIn(alice).binding)
        assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, engine(notifier, alarms) { repository.markTaken(taken, now) }.fire(taken))
        val deleted = dose(bob)
        assertEquals(MedicationReminderEngine.Outcome.GONE, engine(notifier, alarms) { db.userDao().deleteById(bob) }.fire(deleted))
        assertTrue(notifier.shown.isEmpty())
        // Finished during Android's post (the unavoidable race): the posted reminder is cancelled, nothing counted.
        val racing = dose(alice, at = t0 + 1)
        now = t0 + 1
        notifier.onShow = { runBlocking { repository.markMissed(racing, now) } }
        assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, engine(notifier, alarms).fire(racing))
        assertFalse(racing in notifier.active)
        assertEquals(MedicationDoses.MISSED_SELF_REPORTED, row(racing)!!.status)
    }

    @Test
    fun blockedRemindersAreNeverTreatedAsUnansweredReminders() = runBlocking<Unit> {
        val id = dose(alice, frequency = "Daily")
        val notifier = FakeNotifier(allowed = false)
        val alarms = FakeAlarms()
        repeat(20) { // Far more than five intervals: still not missed, nothing counted.
            assertEquals(MedicationReminderEngine.Outcome.WAITING_FOR_NOTIFICATIONS, engine(notifier, alarms).fire(id))
            now += interval
        }
        assertEquals(MedicationDoses.RECORDED, row(id)!!.status)
        assertEquals(0, reminders(id))
        assertTrue(alertsOf(alice).isEmpty())
        // Past the overdue limit with fewer than five delivered: overdue, not missed; no Monitoring event; successor created.
        now = t0 + MedicationReminderPolicy.OVERDUE_LIMIT_MILLIS
        assertEquals(MedicationReminderEngine.Outcome.OVERDUE, engine(notifier, alarms).fire(id))
        assertEquals(MedicationDoses.OVERDUE_REMINDERS_NOT_DELIVERED, row(id)!!.status)
        assertTrue(alertsOf(alice).isEmpty())
        assertEquals(0, monitoringWakes)
        assertEquals(2, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
    }

    @Test
    fun takenEarlyAndNotYetDueDosesAreNeverReminded() = runBlocking<Unit> {
        val later = dose(alice, at = t0 + 3_600_000)
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        assertEquals(MedicationReminderEngine.Outcome.NOT_YET, engine(notifier, alarms).fire(later))
        assertEquals(t0 + 3_600_000, alarms.scheduled[later])
        val taken = dose(alice)
        engine(notifier, alarms).fire(taken)
        MedicationRepository(db, signIn(alice).binding).markTaken(taken, t0 + 1)
        assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, engine(notifier, alarms).fire(taken))
        assertFalse(taken in notifier.active)
        assertEquals(1, notifier.shown.size)
    }

    // ---- Task 1: Room is authoritative; alarms are re-armed from it ----

    @Test
    fun dosesCommittedWithoutAnAlarmAreRecoveredIdempotently() = runBlocking<Unit> {
        // Process interruption right after the first dose was committed (no alarm was ever armed).
        val first = runBlocking { MedicationRepository(db, signIn(alice).binding).scheduleAcknowledged("Medicine A", schedule("Daily"), t0 + 60_000) }
        // ... and right after a successor dose was committed by a finish whose alarm was never armed.
        val previous = dose(bob, frequency = "Daily")
        val successor = (MedicationDoses.finish(db, previous, bob, MedicationDoses.TAKEN_SELF_REPORTED, t0 + 1) as MedicationDoses.Finish.Done).next!!
        val alarms = FakeAlarms()
        assertTrue(alarms.scheduled.isEmpty())
        // Startup reconciliation re-arms both, from Room only.
        assertEquals(2, engine(FakeNotifier(), alarms).rearmAll())
        assertEquals(mapOf(first.id to t0 + 60_000, successor.id to successor.created), alarms.scheduled.toMap())
        // Repeated reconciliation: the same single alarm per dose, never duplicates.
        repeat(3) { engine(FakeNotifier(), alarms).rearmAll() }
        assertEquals(2, alarms.scheduled.size)
        assertEquals(t0 + 60_000, alarms.scheduled[first.id])
        // A dose mid-reminders is re-armed for its next reminder, not reminded early.
        now = t0 + 60_000
        engine(FakeNotifier(), alarms).fire(first.id)
        engine(FakeNotifier(), alarms).rearmAll()
        assertEquals(now + interval, alarms.scheduled[first.id])
        // Account deletion: its doses are no longer re-armed.
        db.userDao().deleteById(bob)
        val after = FakeAlarms()
        assertEquals(1, engine(FakeNotifier(), after).rearmAll())
        assertFalse(successor.id in after.scheduled)
    }

    @Test
    fun thePeriodicWorkerReArmsDosesWithoutAnyScreenOrSession() = runBlocking<Unit> {
        val id = dose(alice, at = t0 + 60_000) // Committed; no alarm; no screen, no login.
        val alarms = FakeAlarms()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val worker = androidx.work.testing.TestListenableWorkerBuilder<com.phms.app.monitoring.MonitoringDeliveryWorker>(context)
            .setWorkerFactory(object : androidx.work.WorkerFactory() {
                override fun createWorker(appContext: android.content.Context, workerClassName: String, workerParameters: androidx.work.WorkerParameters) =
                    com.phms.app.monitoring.MonitoringDeliveryWorker(appContext, workerParameters,
                        { OwnerNotificationProcessor(db, object : OwnerNotifier {
                            override fun availability() = NotificationAvailability.AVAILABLE
                            override fun post(deliveryId: Long) = PostResult.Posted
                            override fun activeDeliveryIds() = emptySet<Long>()
                            override fun cancel(deliveryId: Long) = Unit
                        }, nowMillis = { now }) },
                        { engine(FakeNotifier(), alarms).rearmAll() })
            }).build()
        assertEquals(androidx.work.ListenableWorker.Result.success(), worker.doWork())
        assertEquals(t0 + 60_000, alarms.scheduled[id])
    }

    @Test
    fun anAlarmSchedulingFailureAfterCommitLosesNoDose() = runBlocking<Unit> {
        val id = dose(alice)
        val broken = FakeAlarms().apply { fail = true }
        assertThrows(IllegalStateException::class.java) { runBlocking { engine(FakeNotifier(), broken).fire(id) } } // Arming fails mid-reminder.
        assertEquals(MedicationDoses.RECORDED, row(id)!!.status) // Still open in Room.
        val working = FakeAlarms()
        assertEquals(1, engine(FakeNotifier(), working).rearmAll()) // Recovered by the next reconciliation.
        assertTrue(id in working.scheduled)
    }

    @Test
    fun accountDeletionLeavesNoDosesAlertsDeliveriesOrReminderNotifications() = runBlocking<Unit> {
        val aliceDose = dose(alice)
        val missed = dose(alice, at = t0 - 1)
        val bobDose = dose(bob)
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        engine(notifier, alarms).fire(aliceDose)
        engine(notifier, alarms).fire(bobDose)
        MedicationDoses.finish(db, missed, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, t0 + 1)
        assertEquals(1, db.userDao().deleteById(alice))
        assertEquals(0, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
        assertEquals(0, count("SELECT COUNT(*) FROM alerts WHERE userId = $alice"))
        assertEquals(0, count("SELECT COUNT(*) FROM alert_deliveries d LEFT JOIN alerts a ON a.id = d.alertId WHERE a.id IS NULL"))
        assertEquals(1, engine(notifier, alarms).reconcile())
        assertEquals(setOf(bobDose), notifier.active)
        assertEquals(MedicationReminderEngine.Outcome.GONE, engine(notifier, alarms).fire(aliceDose)) // A leftover alarm is a no-op.
        db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
    }

    // ---- Task 5: daily recurrence ----

    @Test
    fun dailyRecurrenceIsBoundedAndNeverCreatesABacklog() {
        val daily = ReminderSchedule("1", "Daily", LocalTime.NOON, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30))
        val day = 24 * 60 * 60_000L
        val window = MedicationReminderPolicy.WINDOW_MILLIS
        val noon26 = daily.at(LocalDate.of(2026, 11, 26), zone)
        assertEquals(noon26 + day, daily.next(noon26, noon26 + 60_000, window, zone)) // Normal: the next day.
        assertEquals(noon26 + day, daily.next(noon26, noon26 + 6 * 3_600_000L, window, zone)) // Hours late: still the next day.
        assertEquals(noon26 + day, daily.next(noon26, noon26 + day + 60_000, window, zone)) // A day late, within its window: that dose.
        // Several days late (device off): skips occurrences whose window passed; one successor, no backlog.
        assertEquals(noon26 + 4 * day, daily.next(noon26, noon26 + 3 * day + window + 1, window, zone))
        assertEquals(noon26 + 3 * day, daily.next(noon26, noon26 + 3 * day + window, window, zone)) // Boundary: still in its window.
        assertNull(daily.next(daily.at(LocalDate.of(2026, 11, 30), zone), noon26 + 10 * day, window, zone)) // Past the end date.
        assertNull(daily.copy(frequency = "Once").next(noon26, noon26, window, zone))
    }

    @Test
    fun aLateDailyFinishCreatesExactlyOneSuccessor() = runBlocking<Unit> {
        val id = dose(alice, frequency = "Daily")
        val late = t0 + 3 * 24 * 60 * 60_000L // The device was off for three days.
        val results = (1..4).map { async(Dispatchers.IO) { MedicationDoses.finish(db, id, alice, MedicationDoses.TAKEN_SELF_REPORTED, late) } }.awaitAll()
        assertEquals(1, results.count { it is MedicationDoses.Finish.Done })
        val successors = runBlocking { db.careDao().pending() }.filter { it.userId == alice }
        assertEquals(1, successors.size)
        assertTrue(successors.single().created >= late - MedicationReminderPolicy.WINDOW_MILLIS)
    }

    // ---- Task 6: Communication history is a hand-off, never a sent message ----

    @Test
    fun composerHistoryIsAHandOffAndSessionBound() = runBlocking<Unit> {
        val signed = signIn(alice)
        val communication = CommunicationRepository(db, signed.binding)
        communication.recordComposerOpened("E-mail to Dr. A: Subject", "Body")
        val outgoing = communication.observeOutgoing().first().valueIfCurrent()!!.single()
        assertEquals(CommunicationRepository.COMPOSER_OPENED, outgoing.status)
        assertTrue(outgoing.status.contains("not confirmed sent"))
        assertTrue(CommunicationRepository(db, signIn(bob).binding).observeOutgoing().first().valueIfCurrent()!!.isEmpty())
        signed.session.logout()
        assertThrows(IllegalStateException::class.java) { runBlocking { communication.recordComposerOpened("X", "Y") } }
        assertTrue(communication.observeOutgoing().toList().isEmpty())
    }

    @Test
    fun reminderSchedulesDecodeOldRowsAndRejectInvalidCounts() {
        val old = """{"dosage":"1","frequency":"Once","time":"12:00","start":"2026-11-26","end":"2026-11-26"}"""
        assertEquals(0, ReminderSchedule.decode(old)!!.remindersSent) // Mark's original format.
        assertEquals(3, ReminderSchedule.decode(schedule(reminders = 3).encode())!!.remindersSent)
        assertNull(ReminderSchedule.decode(old.replace("}", ""","reminders":-1}""")))
        assertEquals(1234L, ReminderSchedule.decode(schedule().copy(lastReminderAt = 1234).encode())!!.lastReminderAt)
        assertNull(ReminderSchedule.decode(old)!!.lastReminderAt)
        assertNull(ReminderSchedule.decode("not json"))
    }
}
