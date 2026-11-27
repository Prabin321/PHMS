package com.phms.app.data

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.MedicationReminderEngine
import com.phms.app.ReminderAlarms
import com.phms.app.ReminderNotifier
import com.phms.app.ReminderPost
import com.phms.app.monitoring.AlertType
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.InteractionCheck
import com.phms.app.monitoring.InteractionLookup
import com.phms.app.monitoring.InteractionSourceRef
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import com.phms.app.monitoring.UnavailableInteractionSource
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drug interactions, Stage 2: the demonstration engine wired into MED-002 scheduling and MON-001 /
 * MON-002 dose time, over real Room. Demonstration data only (PHMS demo interactions v1); Verify
 * here is the provisional acknowledgment of a demo warning, never medical clearance.
 */
@RunWith(AndroidJUnit4::class)
class MedicationInteractionIntegrationTest {
    private val t0 = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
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
        alice = db.userDao().insert(testUser("AliceInter1"))
        bob = db.userDao().insert(testUser("BobInter001"))
    }

    @After
    fun tearDown() = db.close()

    private class Signed(val session: SessionManager, val binding: SessionBinding)

    private fun signIn(owner: Long): Signed {
        val session = SessionManager { 0L }.also { it.login(owner) }
        return Signed(session, checkNotNull(SessionBinding.of(session, owner)))
    }

    private fun schedule() = ReminderSchedule("1 tablet", "Daily", LocalTime.NOON, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30))

    private fun repository(owner: Long, signed: Signed = signIn(owner)) = MedicationRepository(db, signed.binding)

    /** Schedules [name] for [owner] (acknowledging any demo warning). Returns its series (= first dose) id. */
    private fun active(owner: Long, name: String, at: Long = t0): Long = runBlocking {
        repository(owner).scheduleAcknowledged(name, schedule(), at, t0).id
    }

    private fun alerts(owner: Long) = runBlocking { db.monitoringDao().alerts(owner) }

    private fun count(sql: String) = db.openHelper.writableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }

    // ---- MED-002 at scheduling ----

    @Test
    fun everyDemoPairIsFoundInBothOrdersWithItsClassification() = runBlocking<Unit> {
        val pairs = listOf(
            Triple("Aspirin", "Warfarin", true), Triple("Nitroglycerin", "Sildenafil", true),
            Triple("Clarithromycin", "Simvastatin", true), Triple("Ibuprofen", "Lisinopril", false)
        )
        for ((a, b, lifeThreatening) in pairs) for ((existing, candidate) in listOf(a to b, b to a)) {
            val owner = db.userDao().insert(testUser("P" + (existing + candidate).take(9)))
            val series = active(owner, existing)
            val review = repository(owner).reviewInteractions(candidate.uppercase())
            assertEquals(listOf(Triple(series, DemoEntries.idFor(a, b), lifeThreatening)), review.listed)
            assertEquals(if (lifeThreatening) InteractionCheck.Outcome.LIFE_THREATENING_LISTED else InteractionCheck.Outcome.LISTED, review.outcome)
            assertEquals(InteractionPolicy.Decision.SAVE_AFTER_ACKNOWLEDGMENT, InteractionPolicy.decide(review))
        }
    }

    @Test
    fun verifySavesALifeThreateningPairWithItsAlertAtomicallyAndCancelSavesNothing() = runBlocking<Unit> {
        val warfarin = active(alice, "Warfarin")
        val repo = repository(alice)
        val review = repo.reviewInteractions("Aspirin")
        // Cancel = not calling scheduleDose; the review itself wrote nothing.
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
        assertTrue(alerts(alice).isEmpty())
        // Without the acknowledgment nothing is saved.
        assertTrue(repo.scheduleDose("Aspirin", schedule(), t0, review, acknowledged = false, nowMillis = t0) is MedicationRepository.ScheduleResult.NeedsAcknowledgment)
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
        // Verify (provisional: acknowledges the demo warning) saves the medicine and records the conflict.
        val saved = repo.scheduleDose("Aspirin", schedule(), t0, review, acknowledged = true, nowMillis = t0 + 1) as MedicationRepository.ScheduleResult.Scheduled
        assertEquals(1, saved.conflictAlerts)
        assertEquals(t0 + 1, ReminderSchedule.decode(saved.dose.details)!!.interactionAcknowledgedAt)
        val alert = alerts(alice).single()
        assertEquals(AlertType.MEDICATION_CONFLICT.code, alert.type)
        assertEquals("v1:conflict:schedule:${saved.dose.id}:pair:$warfarin-${saved.dose.id}", alert.eventKey)
        assertEquals("URGENT", alert.urgency)
        val event = MonitoringRowMapper.alertRecord(alert)!!.event as MonitoringEvent.MedicationConflict
        assertEquals("pdi-1", event.classification.entryId)
        assertEquals(1, db.monitoringDao().deliveriesForAlert(alert.id, alice).size)
    }

    @Test
    fun aModerateListedPairNeedsVerifyButSendsNothingToMonitoring() = runBlocking<Unit> {
        active(alice, "Ibuprofen")
        val repo = repository(alice)
        val review = repo.reviewInteractions("lisinopril")
        assertEquals(InteractionCheck.Outcome.LISTED, review.outcome)
        val saved = repo.scheduleDose("lisinopril", schedule(), t0, review, acknowledged = true, nowMillis = t0) as MedicationRepository.ScheduleResult.Scheduled
        assertEquals(0, saved.conflictAlerts) // MED-002 sends only life-threatening conflicts to Monitoring.
        assertTrue(alerts(alice).isEmpty())
    }

    @Test
    fun noneListedSavesDirectlyAndIsNeverCalledSafe() = runBlocking<Unit> {
        active(alice, "Aspirin")
        val repo = repository(alice)
        val review = repo.reviewInteractions("Ibuprofen") // Both known, no entry.
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, review.outcome)
        assertEquals(InteractionPolicy.Decision.SAVE, InteractionPolicy.decide(review))
        assertTrue(repo.scheduleDose("Ibuprofen", schedule(), t0, review, acknowledged = false, nowMillis = t0) is MedicationRepository.ScheduleResult.Scheduled)
        assertNull(ReminderSchedule.decode(db.careDao().openDoses(alice).last().details)!!.interactionAcknowledgedAt)
    }

    @Test
    fun unknownMedicinesNeedAcknowledgmentAndAnUnavailableSourceNeverSaves() = runBlocking<Unit> {
        active(alice, "Warfarin")
        val repo = repository(alice)
        val unknown = repo.reviewInteractions("Demo Medicine (fictional)")
        assertEquals(InteractionCheck.Outcome.INCOMPLETE, unknown.outcome)
        assertEquals(InteractionPolicy.Decision.SAVE_AFTER_ACKNOWLEDGMENT, InteractionPolicy.decide(unknown))
        assertTrue(repo.scheduleDose("Demo Medicine (fictional)", schedule(), t0, unknown, acknowledged = false, nowMillis = t0)
            is MedicationRepository.ScheduleResult.NeedsAcknowledgment)
        val offline = MedicationRepository(db, signIn(alice).binding, UnavailableInteractionSource(InteractionSourceRef("future-source", "1")))
        val unavailable = offline.reviewInteractions("Aspirin")
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, unavailable.outcome)
        assertEquals(InteractionPolicy.Decision.DO_NOT_SAVE, InteractionPolicy.decide(unavailable))
        assertTrue(offline.scheduleDose("Aspirin", schedule(), t0, unavailable, acknowledged = true, nowMillis = t0)
            is MedicationRepository.ScheduleResult.CheckUnavailable) // Even acknowledged: never bypassed.
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
    }

    @Test
    fun aDecisionMadeOnStaleDataIsRevalidatedInsideTheSaveTransaction() = runBlocking<Unit> {
        val repo = repository(alice)
        val review = repo.reviewInteractions("Aspirin") // Nothing else active yet: none listed.
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, review.outcome)
        active(alice, "Warfarin") // While the dialog is open, a conflicting medicine is added.
        val result = repo.scheduleDose("Aspirin", schedule(), t0, review, acknowledged = false, nowMillis = t0)
        val changed = result as MedicationRepository.ScheduleResult.InteractionsChanged
        assertEquals(InteractionCheck.Outcome.LIFE_THREATENING_LISTED, changed.current.outcome)
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice")) // Aspirin not saved.
        assertTrue(alerts(alice).isEmpty())
        // A renamed candidate is also a different decision.
        val other = repo.reviewInteractions("Ibuprofen")
        assertTrue(repo.scheduleDose("Aspirin", schedule(), t0, other, acknowledged = true, nowMillis = t0) is MedicationRepository.ScheduleResult.InteractionsChanged)
    }

    @Test
    fun aFailedAlertInsertOrALateLogoutRollsTheMedicineBack() = runBlocking<Unit> {
        active(alice, "Warfarin")
        val signed = signIn(alice)
        val repo = repository(alice, signed)
        val review = repo.reviewInteractions("Aspirin")
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE alert_deliveries RENAME TO alert_deliveries_unavailable")
        try {
            assertThrows(SQLiteException::class.java) { runBlocking { repo.scheduleDose("Aspirin", schedule(), t0, review, true, t0) } }
        } finally {
            raw.execSQL("ALTER TABLE alert_deliveries_unavailable RENAME TO alert_deliveries")
        }
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice")) // Medicine and alert both rolled back.
        assertTrue(alerts(alice).isEmpty())
        // Logout after the alert's delivery is written, before the final authorization: nothing commits.
        onSql = { sql -> if (sql.startsWith("INSERT OR ABORT INTO `alert_deliveries`")) { onSql = null; signed.session.logout() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repo.scheduleDose("Aspirin", schedule(), t0, review, true, t0) } }
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
        assertTrue(alerts(alice).isEmpty())
    }

    @Test
    fun accountsAreCheckedSeparatelyAndEndedSessionsCannotReviewOrSave() = runBlocking<Unit> {
        active(bob, "Warfarin")
        val signed = signIn(alice)
        val repo = repository(alice, signed)
        val review = repo.reviewInteractions("Aspirin")
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, review.outcome) // Bob's warfarin is not Alice's.
        signed.session.logout()
        assertThrows(IllegalStateException::class.java) { runBlocking { repo.reviewInteractions("Aspirin") } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repo.scheduleDose("Aspirin", schedule(), t0, review, false, t0) } }
        signed.session.login(alice) // The same account again: the old binding stays invalid.
        assertThrows(IllegalStateException::class.java) { runBlocking { repo.scheduleDose("Aspirin", schedule(), t0, review, false, t0) } }
        assertEquals(0, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
    }

    // ---- Codex HIGH 1: any unavailable comparison blocks scheduling ----

    /** The demo source, except that comparisons involving one of [offline] cannot be answered; counts lookups. */
    private class ControlledSource(var offline: Set<String> = emptySet(), var override: Map<Set<String>, InteractionLookup> = emptyMap()) :
        com.phms.app.monitoring.InteractionSource {
        @Volatile var lookups = 0
        override val ref = com.phms.app.monitoring.DemoInteractionSource.ref
        override fun lookup(pair: com.phms.app.monitoring.DrugNamePair) = (check(pair) as? InteractionLookup.Listed)?.report
        override fun check(pair: com.phms.app.monitoring.DrugNamePair): InteractionLookup {
            lookups++
            val names = setOf(pair.first.normalized, pair.second.normalized)
            override[names]?.let { return it }
            return if (names.any { it in offline }) InteractionLookup.Unavailable else com.phms.app.monitoring.DemoInteractionSource.check(pair)
        }
    }

    private fun repository(owner: Long, source: com.phms.app.monitoring.InteractionSource) = MedicationRepository(db, signIn(owner).binding, source)

    @Test
    fun aPartlyUnavailableCheckNeverSchedulesWhateverElseWasFound() = runBlocking<Unit> {
        active(alice, "Warfarin")
        active(alice, "Ibuprofen")
        active(alice, "Demo Medicine")
        val cases = listOf(
            "Aspirin" to setOf("ibuprofen"), // Life-threatening (warfarin) + unavailable.
            "Lisinopril" to setOf("warfarin"), // Moderate (ibuprofen) + unavailable.
            "Clarithromycin" to setOf("warfarin") // Unknown (demo medicine) + unavailable.
        )
        for ((candidate, offline) in cases) {
            val repo = repository(alice, ControlledSource(offline))
            val review = repo.reviewInteractions(candidate)
            assertEquals(candidate, InteractionCheck.Outcome.UNAVAILABLE, review.outcome)
            assertEquals(InteractionPolicy.Decision.DO_NOT_SAVE, InteractionPolicy.decide(review))
            assertTrue(review.check.unavailable.isNotEmpty())
            for (acknowledged in listOf(false, true)) {
                assertTrue(repo.scheduleDose(candidate, schedule(), t0, review, acknowledged, t0) is MedicationRepository.ScheduleResult.CheckUnavailable)
            }
        }
        assertEquals(listOf(1, 0, 0), listOf(
            repository(alice, ControlledSource(setOf("ibuprofen"))).reviewInteractions("Aspirin").check.lifeThreatening.size,
            repository(alice, ControlledSource(setOf("warfarin"))).reviewInteractions("Lisinopril").check.lifeThreatening.size,
            repository(alice, ControlledSource(setOf("warfarin"))).reviewInteractions("Clarithromycin").check.lifeThreatening.size
        )) // Partial findings are kept for display.
        assertEquals(3, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice")) // Nothing written while blocked.
        assertTrue(alerts(alice).isEmpty())
    }

    @Test
    fun aRetriedReviewAfterTheSourceReturnsCanBeSaved() = runBlocking<Unit> {
        active(alice, "Warfarin")
        val source = ControlledSource(offline = setOf("warfarin", "aspirin"))
        val repo = repository(alice, source)
        val blocked = repo.reviewInteractions("Aspirin")
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, blocked.outcome)
        source.offline = emptySet() // Available again; the user presses "Check again".
        assertTrue(repo.scheduleDose("Aspirin", schedule(), t0, blocked, true, t0) is MedicationRepository.ScheduleResult.InteractionsChanged) // The old review is stale.
        val retried = repo.reviewInteractions("Aspirin")
        assertEquals(InteractionCheck.Outcome.LIFE_THREATENING_LISTED, retried.outcome)
        assertEquals(1, (repo.scheduleDose("Aspirin", schedule(), t0, retried, true, t0) as MedicationRepository.ScheduleResult.Scheduled).conflictAlerts)
    }

    // ---- Codex HIGH 2: one authoritative evaluation inside the save ----

    @Test
    fun theSaveEvaluatesOnceAndNeverAcceptsAChangedSourceAnswer() = runBlocking<Unit> {
        val warfarin = active(alice, "Warfarin")
        val notListed = mapOf(setOf("aspirin", "warfarin") to InteractionLookup.NotListed)
        // A conflict introduced between review and save is not accepted silently.
        val source = ControlledSource(override = notListed)
        val repo = repository(alice, source)
        val clean = repo.reviewInteractions("Aspirin")
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, clean.outcome)
        source.override = emptyMap() // The source now lists aspirin + warfarin.
        val introduced = repo.scheduleDose("Aspirin", schedule(), t0, clean, false, t0) as MedicationRepository.ScheduleResult.InteractionsChanged
        assertEquals(InteractionCheck.Outcome.LIFE_THREATENING_LISTED, introduced.current.outcome)
        assertTrue(alerts(alice).isEmpty())
        // A conflict removed between review and save cannot produce an alert.
        val listed = repo.reviewInteractions("Aspirin")
        source.override = notListed
        assertTrue(repo.scheduleDose("Aspirin", schedule(), t0, listed, true, t0) is MedicationRepository.ScheduleResult.InteractionsChanged)
        assertTrue(alerts(alice).isEmpty())
        assertEquals(1, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
        // Unchanged approval: exactly one evaluation (one lookup per other series) inside the save, and exactly the expected alert.
        source.override = emptyMap()
        val approved = repo.reviewInteractions("Aspirin")
        val before = source.lookups
        val saved = repo.scheduleDose("Aspirin", schedule(), t0, approved, true, t0 + 5) as MedicationRepository.ScheduleResult.Scheduled
        assertEquals(1, source.lookups - before) // Not queried again after the authoritative evaluation.
        assertEquals(1, saved.conflictAlerts)
        val event = MonitoringRowMapper.alertRecord(alerts(alice).single())!!.event as MonitoringEvent.MedicationConflict
        assertEquals("$warfarin-${saved.dose.id}", event.pair.key) // The real series id, canonical order.
        assertEquals("pdi-1", event.classification.entryId)
    }

    // ---- MON-001 / MON-002 at dose time ----

    private class Reminders(var allowed: Boolean = true) : ReminderNotifier, ReminderAlarms {
        val shown: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        override fun canNotify() = allowed
        override fun show(doseId: Long): ReminderPost { if (!allowed) return ReminderPost.Blocked; shown += doseId; return ReminderPost.Posted }
        override fun cancel(doseId: Long) = Unit
        override fun activeDoseIds() = shown.toSet()
        override fun schedule(doseId: Long, atMillis: Long) = Unit
    }

    private var wakes = 0

    private fun engine(reminders: Reminders, now: Long) = MedicationReminderEngine(db, reminders, reminders, { now }, onMonitoringEvent = { wakes++ })

    @Test
    fun aDueDoseRecordsOneDoseTimeConflictAndTheReminderLifecycleContinues() = runBlocking<Unit> {
        val warfarin = active(alice, "Warfarin", at = t0)
        val aspirin = active(alice, "Aspirin", at = t0 + 3_600_000)
        val atScheduling = alerts(alice).single() // Recorded when aspirin was scheduled.
        val reminders = Reminders()
        // Not yet due: no dose-time check.
        assertEquals(MedicationReminderEngine.Outcome.NOT_YET, engine(reminders, t0 + 1).fire(aspirin))
        assertEquals(1, alerts(alice).size)
        // Due: one MON-002 event for this dose, and the reminder still posts and counts.
        assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine(reminders, t0 + 3_600_000).fire(aspirin))
        val doseTime = alerts(alice).single { it.eventKey != atScheduling.eventKey }
        assertEquals("v1:conflict:dose:$aspirin:pair:$warfarin-$aspirin", doseTime.eventKey)
        assertEquals(t0 + 3_600_000, doseTime.occurredAt) // The scheduled dose time.
        assertEquals(1, db.monitoringDao().deliveriesForAlert(doseTime.id, alice).size) // Alert and delivery together.
        assertEquals(1, ReminderSchedule.decode(db.careDao().byId(aspirin)!!.details)!!.remindersSent)
        assertEquals(1, wakes)
        // The warfarin dose is due too: its own dose-time event for the same pair.
        engine(reminders, t0 + 3_600_000).fire(warfarin)
        assertEquals(3, alerts(alice).size)
    }

    @Test
    fun repeatedAndConcurrentCallbacksRecordTheDoseTimeConflictOnce() = runBlocking<Unit> {
        active(alice, "Clarithromycin")
        val simvastatin = active(alice, "Simvastatin")
        val before = alerts(alice).size
        val start = CompletableDeferred<Unit>()
        val runs = (1..6).map { async(Dispatchers.IO) { start.await(); engine(Reminders(), t0).fire(simvastatin) } }
        start.complete(Unit)
        runs.awaitAll()
        repeat(3) { engine(Reminders(), t0 + it * 1_000L).fire(simvastatin) } // Later callbacks, a "restarted" engine.
        assertEquals(before + 1, alerts(alice).size)
        assertEquals(before + 1, count("SELECT COUNT(*) FROM alert_deliveries d JOIN alerts a ON a.id = d.alertId WHERE a.userId = $alice"))
    }

    @Test
    fun theDoseTimeCheckRunsWhileNotificationsAreBlockedAndOnlyForTheOwnersSeries() = runBlocking<Unit> {
        active(bob, "Sildenafil")
        val lone = active(alice, "Nitroglycerin")
        val blocked = Reminders(allowed = false)
        assertEquals(MedicationReminderEngine.Outcome.WAITING_FOR_NOTIFICATIONS, engine(blocked, t0).fire(lone))
        assertTrue(alerts(alice).isEmpty()) // Bob's sildenafil is never compared with Alice's nitroglycerin.
        val nitro = active(alice, "Nitroglycerin", at = t0 + 60_000) // A later dose, due after Alice adds sildenafil.
        active(alice, "Sildenafil")
        val beforeDose = alerts(alice).size // The scheduling-time alerts.
        engine(blocked, t0 + 60_000).fire(nitro)
        assertEquals(beforeDose + 1, alerts(alice).size) // Recorded although no notification can be shown.
        assertTrue(blocked.shown.isEmpty())
        assertEquals(0, ReminderSchedule.decode(db.careDao().byId(nitro)!!.details)!!.remindersSent) // Nothing counted.
    }

    @Test
    fun conflictDeliveriesArePostedGenericallyAndRespectPermission() = runBlocking<Unit> {
        active(alice, "Warfarin")
        active(alice, "Aspirin")
        val delivery = alerts(alice).single().let { db.monitoringDao().deliveriesForAlert(it.id, alice).single().delivery.id }
        val posted = mutableListOf<Long>()
        fun notifier(availability: NotificationAvailability) = object : OwnerNotifier {
            override fun availability() = availability
            override fun post(deliveryId: Long): PostResult { posted += deliveryId; return PostResult.Posted }
            override fun activeDeliveryIds() = posted.toSet()
            override fun cancel(deliveryId: Long) { posted -= deliveryId }
        }
        assertEquals(0, OwnerNotificationProcessor(db, notifier(NotificationAvailability.PERMISSION_DENIED), nowMillis = { t0 + 1 }).run().posted)
        assertEquals(DeliveryState.Pending(0, t0), AlertDeliveryStore(db).record(delivery)!!.state) // Waiting, no attempt spent.
        assertEquals(1, OwnerNotificationProcessor(db, notifier(NotificationAvailability.AVAILABLE), nowMillis = { t0 + 1 }).run().posted)
        assertEquals(listOf(delivery), posted)
    }

    @Test
    fun accountDeletionRemovesConflictAlertsWithTheMedicines() = runBlocking<Unit> {
        active(alice, "Warfarin")
        active(alice, "Aspirin")
        assertEquals(1, alerts(alice).size)
        assertEquals(1, db.userDao().deleteById(alice))
        assertEquals(0, count("SELECT COUNT(*) FROM alerts WHERE userId = $alice"))
        assertEquals(0, count("SELECT COUNT(*) FROM alert_deliveries d LEFT JOIN alerts a ON a.id = d.alertId WHERE a.id IS NULL"))
    }

    /** The four demo entries' ids, for readable expectations. */
    private object DemoEntries {
        fun idFor(a: String, b: String): String = com.phms.app.monitoring.DemoInteractionSource.entries
            .single { it.pair == com.phms.app.monitoring.DrugNamePair.of(a, b) }.entryId
    }
}
