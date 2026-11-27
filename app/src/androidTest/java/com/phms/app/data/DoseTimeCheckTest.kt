package com.phms.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.MedicationReminderEngine
import com.phms.app.ReminderAlarms
import com.phms.app.ReminderNotifier
import com.phms.app.ReminderPost
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.DrugNamePair
import com.phms.app.monitoring.InteractionLookup
import com.phms.app.monitoring.InteractionSource
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Codex Stage 2 review, HIGH 3: the durable, recoverable MON-001 / MON-002 dose-time check. Its
 * state lives in each dose's schedule JSON, survives Taken / Missed, and changes only together with
 * the conflict events it records. Demonstration data only. In-memory databases.
 */
@RunWith(AndroidJUnit4::class)
class DoseTimeCheckTest {
    private val t0 = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val hour = 3_600_000L
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceDoseChk"))
        bob = db.userDao().insert(testUser("BobDoseChk1"))
    }

    @After
    fun tearDown() = db.close()

    /** The demo source with controllable failures: [offline] names cannot be answered; [onCheck] runs inside the check. */
    private class Source(var offline: Set<String> = emptySet()) : InteractionSource {
        var onCheck: () -> Unit = {}
        override val ref = DemoInteractionSource.ref
        override fun lookup(pair: DrugNamePair) = (check(pair) as? InteractionLookup.Listed)?.report
        override fun check(pair: DrugNamePair): InteractionLookup {
            onCheck()
            return if (pair.first.normalized in offline || pair.second.normalized in offline) InteractionLookup.Unavailable
            else DemoInteractionSource.check(pair)
        }
    }

    private fun schedule() = ReminderSchedule("1 tablet", "Once", LocalTime.NOON, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30))

    /** A dose scheduled through the checked path (its dose-time check starts pending). */
    private fun dose(owner: Long, name: String, at: Long): Long = runBlocking {
        val session = SessionManager { 0L }.also { it.login(owner) }
        MedicationRepository(db, checkNotNull(SessionBinding.of(session, owner))).scheduleAcknowledged(name, schedule(), at, t0).id
    }

    private fun check(id: Long) = ReminderSchedule.decode(runBlocking { db.careDao().byId(id) }!!.details)!!.doseCheck

    private fun doseAlerts(owner: Long) = runBlocking { db.monitoringDao().alerts(owner) }.filter { it.eventKey.startsWith("v1:conflict:dose:") }

    private class Quiet(var allowed: Boolean = true) : ReminderNotifier, ReminderAlarms {
        val shown: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        override fun canNotify() = allowed
        override fun show(doseId: Long): ReminderPost { if (!allowed) return ReminderPost.Blocked; shown += doseId; return ReminderPost.Posted }
        override fun cancel(doseId: Long) = Unit
        override fun activeDoseIds() = shown.toSet()
        override fun schedule(doseId: Long, atMillis: Long) = Unit
    }

    private fun engine(now: Long, source: InteractionSource = DemoInteractionSource, quiet: Quiet = Quiet()) =
        MedicationReminderEngine(db, quiet, quiet, { now }, interactions = source)

    @Test
    fun theStateIsPendingUntilDueThenCheckedWithItsAlertAndNeverRepeated() = runBlocking<Unit> {
        dose(alice, "Warfarin", t0)
        val aspirin = dose(alice, "Aspirin", t0 + hour)
        assertEquals(DoseCheck.Pending, check(aspirin))
        val checks = DoseInteractionChecks(db, DemoInteractionSource)
        assertEquals(DoseInteractionChecks.State.NOT_YET_DUE, checks.run(aspirin, t0 + 1).state)
        assertEquals(DoseCheck.Pending, check(aspirin))
        val done = checks.run(aspirin, t0 + hour)
        assertEquals(DoseInteractionChecks.Result(DoseInteractionChecks.State.CHECKED, 1), done)
        assertEquals(DoseCheck.Checked(t0 + hour), check(aspirin))
        assertEquals(1, doseAlerts(alice).count { it.eventKey.startsWith("v1:conflict:dose:$aspirin:") })
        // After completion: never checked again, even if another conflicting medicine is added.
        dose(alice, "Warfarin", t0 + 2 * hour)
        assertEquals(DoseInteractionChecks.State.ALREADY_CHECKED, checks.run(aspirin, t0 + 3 * hour).state)
        assertEquals(1, doseAlerts(alice).count { it.eventKey.startsWith("v1:conflict:dose:$aspirin:") })
    }

    @Test
    fun anUnavailableSourceAtDoseTimeIsRetriedWithBackoffAndNeverReportedAsChecked() = runBlocking<Unit> {
        dose(alice, "Warfarin", t0)
        val aspirin = dose(alice, "Aspirin", t0)
        val source = Source(offline = setOf("warfarin"))
        val checks = DoseInteractionChecks(db, source)
        assertEquals(DoseInteractionChecks.State.RETRY_SCHEDULED, checks.run(aspirin, t0).state)
        val failed = check(aspirin) as DoseCheck.Failed
        assertEquals(1, failed.attempts)
        assertEquals(t0 + DoseInteractionChecks.backoff(1), failed.retryAt)
        assertTrue(doseAlerts(alice).isEmpty()) // Nothing fabricated.
        assertEquals(DoseInteractionChecks.State.WAITING_FOR_RETRY, checks.run(aspirin, t0 + 60_000).state) // No tight loop.
        assertEquals(DoseInteractionChecks.State.RETRY_SCHEDULED, checks.run(aspirin, failed.retryAt).state)
        assertEquals(2, (check(aspirin) as DoseCheck.Failed).attempts)
        source.offline = emptySet()
        val later = (check(aspirin) as DoseCheck.Failed).retryAt
        assertEquals(DoseInteractionChecks.Result(DoseInteractionChecks.State.CHECKED, 1), checks.run(aspirin, later))
        assertEquals(DoseCheck.Checked(later), check(aspirin))
    }

    @Test
    fun anAlertWriteFailureInTheTerminalCallbackLeavesTheCheckPendingAndTheMissedDoseIntact() = runBlocking<Unit> {
        dose(alice, "Warfarin", t0 - 10 * hour)
        val aspirin = dose(alice, "Aspirin", t0)
        // Five accepted reminders already, the interval after the fifth has passed: this callback finalizes the dose as missed.
        val row = db.careDao().byId(aspirin)!!
        val five = ReminderSchedule.decode(row.details)!!.copy(remindersSent = 5, lastReminderAt = t0)
        assertEquals(1, db.careDao().updateDetails(aspirin, row.details, five.encode()))
        val source = Source()
        var injected = false
        // Inside the check's own transaction the delivery table disappears, so its alert write fails; the
        // DDL is transactional, so the rollback restores the table for the missed-dose write that follows.
        source.onCheck = { if (!injected) { injected = true; db.openHelper.writableDatabase.execSQL("ALTER TABLE alert_deliveries RENAME TO alert_deliveries_gone") } }
        val outcome = engine(t0 + 10 * 60_000, source).fire(aspirin)
        assertTrue(injected)
        assertEquals(MedicationReminderEngine.Outcome.MISSED, outcome)
        assertEquals(MedicationDoses.MISSED_UNACKNOWLEDGED, db.careDao().byId(aspirin)!!.status) // Reminder lifecycle preserved.
        assertEquals(DoseCheck.Pending, check(aspirin)) // Not marked checked without its alert.
        assertTrue(doseAlerts(alice).none { it.eventKey.startsWith("v1:conflict:dose:$aspirin:") })
        // Recovery after the dose was finalized (no longer Recorded).
        assertEquals(1, engine(t0 + 11 * 60_000).sweepDoseChecks())
        assertTrue(check(aspirin) is DoseCheck.Checked)
        assertEquals(1, doseAlerts(alice).count { it.eventKey.startsWith("v1:conflict:dose:$aspirin:") })
    }

    @Test
    fun aDoseTakenOrMissedBeforeItsFirstCallbackIsStillCheckedWhenDue() = runBlocking<Unit> {
        dose(alice, "Warfarin", t0 - hour)
        val taken = dose(alice, "Aspirin", t0 + hour)
        val missed = dose(alice, "Aspirin", t0 + hour)
        val session = SessionManager { 0L }.also { it.login(alice) }
        val repo = MedicationRepository(db, checkNotNull(SessionBinding.of(session, alice)))
        repo.markTaken(taken, t0) // Before its dose time and before any alarm.
        repo.markMissed(missed, t0)
        val engine = engine(t0 + 30 * 60_000)
        engine.sweepDoseChecks() // Not yet due: nothing.
        assertEquals(DoseCheck.Pending, check(taken))
        assertEquals(DoseCheck.Pending, check(missed))
        assertEquals(2, engine(t0 + hour).sweepDoseChecks()) // Due: both checked although no longer open.
        assertTrue(check(taken) is DoseCheck.Checked && check(missed) is DoseCheck.Checked)
        assertEquals(1, doseAlerts(alice).count { it.eventKey.startsWith("v1:conflict:dose:$taken:") })
        assertEquals(1, doseAlerts(alice).count { it.eventKey.startsWith("v1:conflict:dose:$missed:") })
    }

    @Test
    fun interruptionsRebootAndThePeriodicWorkerRecoverWithoutDuplicates() = runBlocking<Unit> {
        dose(alice, "Clarithromycin", t0 - hour)
        val simvastatin = dose(alice, "Simvastatin", t0)
        // Process died before checking: the state is still pending in the row; boot recovery (simulated) runs the sweep.
        assertEquals(DoseCheck.Pending, check(simvastatin))
        engine(t0).rearmAll()
        engine(t0).sweepDoseChecks()
        val first = doseAlerts(alice).size
        assertTrue(first >= 1)
        // Process died after the atomic check: a restarted engine and repeated sweeps add nothing.
        repeat(3) { engine(t0 + it * 60_000L).sweepDoseChecks() }
        engine(t0 + hour).fire(simvastatin)
        assertEquals(first, doseAlerts(alice).size)
        // The periodic worker's maintenance runs the same sweep without any screen or session.
        val later = dose(alice, "Simvastatin", t0 + 2 * hour)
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
                        }, nowMillis = { t0 + 2 * hour }) },
                        { engine(t0 + 2 * hour).sweepDoseChecks() })
            }).build()
        assertEquals(androidx.work.ListenableWorker.Result.success(), worker.doWork())
        assertTrue(check(later) is DoseCheck.Checked)
    }

    @Test
    fun concurrentRunnersRecordEachDoseTimeConflictOnce() = runBlocking<Unit> {
        dose(alice, "Nitroglycerin", t0)
        val sildenafil = dose(alice, "Sildenafil", t0)
        val start = CompletableDeferred<Unit>()
        val runs = (1..8).map { n ->
            async(Dispatchers.IO) {
                start.await()
                if (n % 2 == 0) DoseInteractionChecks(db, DemoInteractionSource).run(sildenafil, t0).state else { engine(t0).fire(sildenafil); null }
            }
        }
        start.complete(Unit)
        runs.awaitAll()
        assertEquals(1, doseAlerts(alice).count { it.eventKey.startsWith("v1:conflict:dose:$sildenafil:") })
        assertTrue(check(sildenafil) is DoseCheck.Checked)
    }

    @Test
    fun ownershipLegacyRowsAndAccountDeletion() = runBlocking<Unit> {
        dose(bob, "Warfarin", t0)
        val aliceAspirin = dose(alice, "Aspirin", t0)
        engine(t0).sweepDoseChecks()
        assertTrue(doseAlerts(alice).isEmpty()) // Bob's warfarin is never compared with Alice's aspirin.
        // Legacy rows (no state): an open dose is pending; a finished one is not required.
        val legacyOpen = db.careDao().insert(CareRecord(userId = alice, kind = MedicationDoses.KIND, title = "Ibuprofen", details = schedule().encode(),
            status = MedicationDoses.RECORDED, created = t0))
        val legacyDone = db.careDao().insert(CareRecord(userId = alice, kind = MedicationDoses.KIND, title = "Lisinopril", details = schedule().encode(),
            status = MedicationDoses.TAKEN_SELF_REPORTED, created = t0))
        val checks = DoseInteractionChecks(db, DemoInteractionSource)
        assertEquals(DoseInteractionChecks.State.CHECKED, checks.run(legacyOpen, t0).state)
        assertEquals(DoseInteractionChecks.State.NOT_REQUIRED, checks.run(legacyDone, t0).state)
        assertNull(check(legacyDone))
        // Strictly validated: an unknown state makes the schedule malformed rather than guessed.
        assertNull(ReminderSchedule.decode(schedule().encode().replace("}", ""","doseCheck":"maybe"}""")))
        assertNull(ReminderSchedule.decode(schedule().encode().replace("}", ""","doseCheck":"failed"}""")))
        // Deleting the account removes its pending checks with its doses.
        val pending = dose(bob, "Aspirin", t0 + hour)
        assertEquals(DoseCheck.Pending, check(pending))
        db.userDao().deleteById(bob)
        assertNull(db.careDao().byId(pending))
        assertEquals(DoseInteractionChecks.State.GONE, checks.run(pending, t0 + hour).state)
        assertTrue(check(aliceAspirin) is DoseCheck.Checked)
    }

    @Test
    fun theReminderCountAndMissedAccountingAreUnchanged() = runBlocking<Unit> {
        dose(alice, "Warfarin", t0)
        val aspirin = dose(alice, "Aspirin", t0)
        val quiet = Quiet()
        var now = t0
        repeat(5) {
            assertEquals(MedicationReminderEngine.Outcome.REMINDED, MedicationReminderEngine(db, quiet, quiet, { now }).fire(aspirin))
            now += MedicationReminderPolicy.INTERVAL_MILLIS
        }
        assertEquals(5, ReminderSchedule.decode(db.careDao().byId(aspirin)!!.details)!!.remindersSent)
        assertEquals(MedicationReminderEngine.Outcome.MISSED, MedicationReminderEngine(db, quiet, quiet, { now }).fire(aspirin))
        assertTrue(check(aspirin) is DoseCheck.Checked)
        val types = runBlocking { db.monitoringDao().alerts(alice) }.map { it.type }.sorted()
        assertEquals(listOf("MEDICATION_CONFLICT", "MEDICATION_CONFLICT", "MISSED_DOSE"), types) // Scheduling + dose time + missed.
    }
}
