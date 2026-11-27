package com.phms.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.MedicationReminderEngine
import com.phms.app.ReminderAlarms
import com.phms.app.ReminderNotifier
import com.phms.app.ReminderPost
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.DesigneeContact
import com.phms.app.monitoring.DesigneeDirectory
import com.phms.app.monitoring.MonitoringStorageUnavailable
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSaveResult
import com.phms.app.vitals.VitalSignsService
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Designee Delivery Stage 3: every production Monitoring producer resolves the owner's emergency
 * contacts from the real Room directory inside its own transaction. Real in-memory Room database;
 * fictional contacts; phms.db is never touched. Rows in alert_deliveries are planned handoffs only:
 * nothing is sent.
 */
@RunWith(AndroidJUnit4::class)
class DesigneeProducersTest {
    private val zone = ZoneOffset.UTC
    private val t0 = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(zone).toEpochMilli()
    private val day = 24 * 3_600_000L
    private var now = t0
    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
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
        alice = db.userDao().insert(testUser("AliceProduce"))
        bob = db.userDao().insert(testUser("BobProduce01"))
    }

    @After
    fun tearDown() {
        onSql = null
        session.logout()
        db.close()
    }

    private fun binding(owner: Long): SessionBinding {
        session.login(owner)
        return checkNotNull(SessionBinding.of(session, owner))
    }

    /** Contacts consented a day before the events. Returns their ids in order. */
    private fun contacts(owner: Long, vararg inputs: DesigneeInput): List<Long> = runBlocking {
        val repository = DesigneeRepository(db, binding(owner)) { t0 - day }
        inputs.map { (repository.add(it) as DesigneeRepository.Result.Saved).contact.id }
    }

    private fun smsOnly(n: Int) = DesigneeInput("Sms $n", "202-555-01${10 + n}", "US", "", true, false)
    private fun emailOnly(n: Int) = DesigneeInput("Email $n", "", "US", "email$n@example.test", false, true)
    private fun both(n: Int) = DesigneeInput("Both $n", "202-555-01${30 + n}", "US", "both$n@example.test", true, true)

    /** Target keys of [owner]'s alerts whose event key starts with [prefix], by alert. */
    private fun targets(owner: Long, prefix: String): List<Set<String>> = runBlocking {
        db.monitoringDao().alerts(owner).filter { it.eventKey.startsWith(prefix) }.map { alert ->
            db.monitoringDao().deliveriesForAlert(alert.id, owner).map { "${it.delivery.channel}|${it.delivery.recipientKey}" }.toSet()
        }
    }

    private fun count(sql: String) = db.openHelper.writableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }

    private fun vitals(owner: Long, designees: DesigneeDirectory = RoomDesigneeDirectory(db)) =
        VitalSignsService(VitalSignsRepository(db, binding(owner), designees), VitalAlertHandoff.NoDeliveryWorker, { now }, { zone })

    private fun hr(value: String, time: String = "08:30") = VitalReadingInput("HEART_RATE", value, "", "bpm", "2026-11-26", time)

    private val failing = object : DesigneeDirectory {
        override suspend fun contactsOf(ownerId: Long): List<DesigneeContact> = throw MonitoringStorageUnavailable()
        override suspend fun contact(ownerId: Long, contactId: Long): DesigneeContact? = throw MonitoringStorageUnavailable()
    }

    // ---- Vital Signs (MON-004) ----

    @Test
    fun outOfLimitVitalsPlanOneDeliveryPerConsentedChannelAndNormalReadingsNone() = runBlocking<Unit> {
        val (sms, email, dual, revoked) = contacts(alice, smsOnly(1), emailOnly(2), both(3), both(4))
        DesigneeRepository(db, binding(alice)) { t0 - day }.revoke(revoked, 0)
        val malformed = db.careDao().insert(CareRecord(userId = alice, kind = DesigneeRecords.KIND, title = DesigneeRecords.TITLE,
            details = "{\"v\":2}", status = DesigneeRecords.ACTIVE, created = t0))
        val foreign = contacts(bob, both(5)).single()
        val service = vitals(alice)

        val normal = service.record(hr("72")) as VitalSaveResult.Saved
        assertFalse(normal.outOfLimit)
        assertEquals(0, count("SELECT COUNT(*) FROM alerts"))
        val out = service.record(hr("140", "09:00")) as VitalSaveResult.Saved
        assertTrue(out.outOfLimit)
        assertEquals(listOf(setOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:$sms", "DESIGNEE_EMAIL|contact:$email",
            "DESIGNEE_SMS|contact:$dual", "DESIGNEE_EMAIL|contact:$dual")), targets(alice, "v1:vital:"))
        for (excluded in listOf(revoked, malformed, foreign)) {
            assertEquals(0, count("SELECT COUNT(*) FROM alert_deliveries WHERE recipientKey = 'contact:$excluded'"))
        }
        // Rows carry only opaque ids: no number, address or name anywhere in Monitoring.
        val dump = db.openHelper.writableDatabase.query("SELECT * FROM alerts a JOIN alert_deliveries d ON d.alertId = a.id").use { c ->
            buildString { while (c.moveToNext()) for (i in 0 until c.columnCount) append(c.getString(i)).append('|') }
        }
        for (secret in listOf("2025550", "example.test", "Sms", "Both")) assertFalse(secret, dump.contains(secret))
        // An edit into the out-of-limit range is a new event with its own deliveries; staying out adds nothing.
        val edited = service.edit(normal.readingId, hr("150"), (service.loadForEdit(normal.readingId) as com.phms.app.vitals.VitalEditLoad.Loaded).reading)
        assertTrue((edited as VitalSaveResult.Saved).outOfLimit)
        assertEquals(2, targets(alice, "v1:vital:").count { it.size == 5 })
        service.edit(normal.readingId, hr("155"), (service.loadForEdit(normal.readingId) as com.phms.app.vitals.VitalEditLoad.Loaded).reading)
        assertEquals(2, targets(alice, "v1:vital:").size)
    }

    @Test
    fun withoutContactsOnlyTheOwnerNotificationIsPlannedAndItIsStillProcessed() = runBlocking<Unit> {
        vitals(alice).record(hr("140"))
        assertEquals(listOf(setOf("LOCAL_NOTIFICATION|owner")), targets(alice, "v1:vital:"))
        val withContacts = contacts(bob, both(1)).single()
        vitals(bob).record(hr("141"))
        val before = count("SELECT COUNT(*) FROM alert_deliveries WHERE channel != 'LOCAL_NOTIFICATION' AND rowVersion = 0")
        assertEquals(2, before)
        val posts = mutableListOf<Long>()
        val notifier = object : OwnerNotifier {
            override fun availability() = NotificationAvailability.AVAILABLE
            override fun post(deliveryId: Long): PostResult = PostResult.Posted.also { posts += deliveryId }
            override fun activeDeliveryIds(): Set<Long> = posts.toSet()
            override fun cancel(deliveryId: Long) = Unit
        }
        assertEquals(2, OwnerNotificationProcessor(db, notifier, nowMillis = { now }).run().posted) // One per account, as before.
        assertEquals(before, count("SELECT COUNT(*) FROM alert_deliveries WHERE channel != 'LOCAL_NOTIFICATION' AND rowVersion = 0")) // Designee rows untouched.
        assertEquals(1, count("SELECT COUNT(*) FROM alert_deliveries WHERE recipientKey = 'contact:$withContacts' AND channel = 'DESIGNEE_SMS'"))
    }

    @Test
    fun aVitalReadingItsAlertAndAllDeliveriesCommitOrRollBackTogether() = runBlocking<Unit> {
        contacts(alice, both(1))
        fun committed() = Triple(count("SELECT COUNT(*) FROM vital_signs"), count("SELECT COUNT(*) FROM alerts"), count("SELECT COUNT(*) FROM alert_deliveries"))
        // Contact resolution fails: nothing at all is saved.
        assertEquals(VitalSaveResult.Failed, vitals(alice, failing).record(hr("140")))
        assertEquals(Triple(0, 0, 0), committed())
        // Delivery insertion fails.
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE alert_deliveries RENAME TO alert_deliveries_unavailable")
        try {
            assertEquals(VitalSaveResult.Failed, vitals(alice).record(hr("140")))
        } finally {
            raw.execSQL("ALTER TABLE alert_deliveries_unavailable RENAME TO alert_deliveries")
        }
        assertEquals(Triple(0, 0, 0), committed())
        // Logout lands after the designee rows were written, before the final authorization.
        val service = vitals(alice)
        var injected = false
        onSql = { sql -> if (sql.startsWith("INSERT OR ABORT INTO `alert_deliveries`")) { onSql = null; injected = true; session.logout() } }
        assertEquals(VitalSaveResult.SessionEnded, service.record(hr("140")))
        assertTrue(injected)
        assertEquals(Triple(0, 0, 0), committed())
        // A stale service after an account switch cannot write either.
        val stale = vitals(alice)
        binding(bob)
        assertEquals(VitalSaveResult.SessionEnded, stale.record(hr("140")))
        assertEquals(Triple(0, 0, 0), committed())
        // And everything commits together once storage and session are fine.
        assertTrue((vitals(alice).record(hr("140")) as VitalSaveResult.Saved).outOfLimit)
        assertEquals(Triple(1, 1, 3), committed())
    }

    // ---- Missed doses (MON-003) ----

    private class QuietReminders(var allowed: Boolean = true) : ReminderNotifier, ReminderAlarms {
        override fun canNotify() = allowed
        override fun show(doseId: Long): ReminderPost = if (allowed) ReminderPost.Posted else ReminderPost.Blocked
        override fun cancel(doseId: Long) = Unit
        override fun activeDoseIds() = emptySet<Long>()
        override fun schedule(doseId: Long, atMillis: Long) = Unit
    }

    private fun schedule() = ReminderSchedule("1 tablet", "Once", LocalTime.NOON, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 26))

    private fun dose(owner: Long, name: String = "Demo Medicine A", at: Long = t0): Long = runBlocking {
        MedicationRepository(db, binding(owner)).scheduleAcknowledged(name, schedule(), at, t0 - 1).id
    }

    @Test
    fun aDoseMissedAfterFiveUnansweredRemindersPlansDesigneeDeliveriesOnce() = runBlocking<Unit> {
        val (sms, email) = contacts(alice, smsOnly(1), emailOnly(2))
        val id = dose(alice)
        session.logout() // Background: no login is needed, the dose's stored owner is used.
        val reminders = QuietReminders()
        fun engine() = MedicationReminderEngine(db, reminders, reminders, { now })
        repeat(MedicationReminderPolicy.MAX_REMINDERS) {
            assertEquals(MedicationReminderEngine.Outcome.REMINDED, engine().fire(id))
            now += MedicationReminderPolicy.INTERVAL_MILLIS
        }
        assertEquals(MedicationReminderEngine.Outcome.MISSED, engine().fire(id))
        assertEquals(listOf(setOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:$sms", "DESIGNEE_EMAIL|contact:$email")),
            targets(alice, "v1:missed-dose:"))
        // Repeated callbacks and a duplicate finalization add nothing.
        assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, engine().fire(id))
        assertEquals(MedicationDoses.Finish.AlreadyFinished, MedicationDoses.finish(db, id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, now))
        assertEquals(1, targets(alice, "v1:missed-dose:").size)
        assertEquals(3, count("SELECT COUNT(*) FROM alert_deliveries"))
    }

    @Test
    fun selfReportedMissesAndOverdueDosesNotifyNoDesignee() = runBlocking<Unit> {
        contacts(alice, both(1))
        val selfReported = dose(alice)
        MedicationRepository(db, binding(alice)).markMissed(selfReported, now)
        assertEquals(listOf(setOf("LOCAL_NOTIFICATION|owner")), targets(alice, "v1:missed-dose:")) // Owner only (policy default).
        // Fewer than five reminders delivered: overdue, no missed-dose event at all.
        val overdue = dose(alice, "Demo Medicine B", t0 + 1)
        val blocked = QuietReminders(allowed = false)
        now = t0 + 1 + MedicationReminderPolicy.OVERDUE_LIMIT_MILLIS
        assertEquals(MedicationReminderEngine.Outcome.OVERDUE, MedicationReminderEngine(db, blocked, blocked, { now }).fire(overdue))
        assertEquals(1, targets(alice, "v1:missed-dose:").size)
        assertEquals(0, count("SELECT COUNT(*) FROM alert_deliveries WHERE channel != 'LOCAL_NOTIFICATION'"))
    }

    @Test
    fun aContactLookupFailureRollsBackTheMissedTransition() = runBlocking<Unit> {
        contacts(alice, both(1))
        val id = dose(alice)
        assertThrows(MonitoringStorageUnavailable::class.java) {
            runBlocking { MedicationDoses.finish(db, id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, now, designees = failing) }
        }
        assertEquals(MedicationDoses.RECORDED, db.careDao().byId(id)!!.status) // Status, alert and successor all rolled back.
        assertEquals(0, count("SELECT COUNT(*) FROM alerts"))
        assertTrue(MedicationDoses.finish(db, id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, now) is MedicationDoses.Finish.Done)
        assertEquals(3, count("SELECT COUNT(*) FROM alert_deliveries"))
    }

    // ---- Drug interactions (MON-002 / MED-002, demonstration data) ----

    @Test
    fun lifeThreateningSchedulingConflictsReachDesigneesAndModerateOnesDoNot() = runBlocking<Unit> {
        val dual = contacts(alice, both(1)).single()
        dose(alice, "Warfarin")
        dose(alice, "Aspirin") // Demo pair pdi-1: life-threatening.
        assertEquals(listOf(setOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:$dual", "DESIGNEE_EMAIL|contact:$dual")),
            targets(alice, "v1:conflict:schedule:"))
        dose(alice, "Lisinopril")
        dose(alice, "Ibuprofen") // Demo pair pdi-4: moderate, never recorded as an alert.
        assertEquals(1, targets(alice, "v1:conflict:schedule:").size)
        // A failing lookup saves neither the medicine nor its alert.
        val failingRepo = MedicationRepository(db, binding(alice), DemoInteractionSource, failing)
        assertThrows(MonitoringStorageUnavailable::class.java) { runBlocking { failingRepo.scheduleAcknowledged("Aspirin", schedule(), t0, t0 - 1) } }
        assertEquals(1, targets(alice, "v1:conflict:schedule:").size)
        assertEquals(1, db.careDao().openDoses(alice).count { it.title == "Aspirin" })
    }

    @Test
    fun lifeThreateningDoseTimeConflictsReachDesigneesOnceAndStayAtomicWithTheCheck() = runBlocking<Unit> {
        val sms = contacts(alice, smsOnly(1)).single()
        dose(alice, "Warfarin")
        val aspirin = dose(alice, "Aspirin", t0 + 1)
        session.logout()
        // A failing lookup leaves the dose-time check pending and records nothing.
        assertThrows(MonitoringStorageUnavailable::class.java) { runBlocking { DoseInteractionChecks(db, DemoInteractionSource, failing).run(aspirin, t0 + 1) } }
        assertEquals(DoseCheck.Pending, ReminderSchedule.decode(db.careDao().byId(aspirin)!!.details)!!.doseCheck)
        assertTrue(targets(alice, "v1:conflict:dose:").isEmpty())
        val checks = DoseInteractionChecks(db, DemoInteractionSource)
        assertEquals(DoseInteractionChecks.State.CHECKED, checks.run(aspirin, t0 + 1).state)
        assertEquals(DoseInteractionChecks.State.ALREADY_CHECKED, checks.run(aspirin, t0 + 2).state)
        checks.sweep(t0 + 3)
        assertEquals(listOf(setOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:$sms")),
            targets(alice, "v1:conflict:dose:$aspirin:"))
    }

    // ---- Eligibility over time, accounts ----

    @Test
    fun onlyChannelsConsentedByDetectionTimeArePlannedAndNothingIsBackfilled() = runBlocking<Unit> {
        // Consent recorded after the event's detection time (for example a clock change): not planned.
        val late = DesigneeRepository(db, binding(alice)) { now + 1 }
        late.add(both(1))
        vitals(alice).record(hr("140"))
        assertEquals(listOf(setOf("LOCAL_NOTIFICATION|owner")), targets(alice, "v1:vital:"))
        // A contact added after an alert never receives it; the next alert includes it.
        now += day
        val added = contacts(alice, smsOnly(2)).single()
        assertEquals(1, targets(alice, "v1:vital:").single().size)
        vitals(alice).record(hr("141", "10:00"))
        assertTrue(targets(alice, "v1:vital:").any { "DESIGNEE_SMS|contact:$added" in it })
    }

    @Test
    fun accountsNeverShareContactsAndDeletionCascades() = runBlocking<Unit> {
        val aliceContact = contacts(alice, both(1)).single()
        val bobContact = contacts(bob, both(2)).single()
        vitals(alice).record(hr("140"))
        vitals(bob).record(hr("140"))
        assertTrue(targets(alice, "v1:vital:").single().none { it.endsWith("contact:$bobContact") })
        assertTrue(targets(bob, "v1:vital:").single().none { it.endsWith("contact:$aliceContact") })
        db.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(alice))
        assertEquals(0, count("SELECT COUNT(*) FROM alerts WHERE userId = $alice"))
        assertEquals(0, count("SELECT COUNT(*) FROM alert_deliveries WHERE recipientKey = 'contact:$aliceContact'"))
        assertEquals(0, count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
        assertEquals(3, count("SELECT COUNT(*) FROM alert_deliveries")) // Bob's owner, SMS and e-mail rows remain.
    }

    // ---- Medication: failure exactly at the designee-delivery insert (Codex MEDIUM) ----

    /**
     * A real SQLite failure on the first DESIGNEE row only: the alert and the owner's delivery are
     * inserted first (plan order), then this aborts the statement and the transaction rolls back.
     */
    private fun failDesigneeInserts(on: Boolean) = db.openHelper.writableDatabase.execSQL(
        if (on) "CREATE TRIGGER fail_designee_insert BEFORE INSERT ON alert_deliveries WHEN NEW.channel != 'LOCAL_NOTIFICATION' " +
            "BEGIN SELECT RAISE(ABORT, 'injected designee insert failure'); END"
        else "DROP TRIGGER IF EXISTS fail_designee_insert"
    )

    private fun daily() = ReminderSchedule("1 tablet", "Daily", LocalTime.NOON, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30))

    private fun medicationRows(owner: Long) = count("SELECT COUNT(*) FROM care_records WHERE userId = $owner AND kind = 'medication'")

    @Test
    fun aMissedDoseWhoseDesigneeInsertFailsRollsBackEverythingAndRetriesOnce() = runBlocking<Unit> {
        contacts(alice, both(1))
        val id = runBlocking { MedicationRepository(db, binding(alice)).scheduleAcknowledged("Demo Medicine A", daily(), t0, t0 - 1).id }
        session.logout()
        val reminders = QuietReminders()
        fun engine() = MedicationReminderEngine(db, reminders, reminders, { now })
        repeat(MedicationReminderPolicy.MAX_REMINDERS) { engine().fire(id); now += MedicationReminderPolicy.INTERVAL_MILLIS }
        val statements = mutableListOf<String>()
        onSql = { sql -> if (sql.startsWith("INSERT")) statements += sql.substringBefore("(").trim() }
        failDesigneeInserts(true)
        try {
            assertThrows(android.database.sqlite.SQLiteException::class.java) { runBlocking { engine().fire(id) } }
        } finally {
            failDesigneeInserts(false)
            onSql = null
        }
        // The alert and the owner delivery were written before the failing designee row...
        assertTrue(statements.any { it.contains("`alerts`") } && statements.count { it.contains("`alert_deliveries`") } >= 2)
        // ...and everything rolled back: status, alert, owner and designee rows, successor dose; reminder count kept.
        assertEquals(MedicationDoses.RECORDED, db.careDao().byId(id)!!.status)
        assertEquals(MedicationReminderPolicy.MAX_REMINDERS, ReminderSchedule.decode(db.careDao().byId(id)!!.details)!!.remindersSent)
        assertEquals(listOf(0, 0, 1), listOf(count("SELECT COUNT(*) FROM alerts"), count("SELECT COUNT(*) FROM alert_deliveries"), medicationRows(alice)))
        // The retry records exactly one event, one set of deliveries and one successor.
        assertEquals(MedicationReminderEngine.Outcome.MISSED, engine().fire(id))
        assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, engine().fire(id))
        assertEquals(MedicationDoses.Finish.AlreadyFinished, MedicationDoses.finish(db, id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, now))
        assertEquals(1, targets(alice, "v1:missed-dose:").size)
        assertEquals(3, targets(alice, "v1:missed-dose:").single().size)
        assertEquals(listOf(1, 3, 2), listOf(count("SELECT COUNT(*) FROM alerts"), count("SELECT COUNT(*) FROM alert_deliveries"), medicationRows(alice)))
    }

    @Test
    fun aDoseTimeConflictWhoseDesigneeInsertFailsStaysPendingAndTheSweepRecoversItAfterTheDoseIsFinished() = runBlocking<Unit> {
        contacts(alice, both(1))
        val medication = MedicationRepository(db, binding(alice))
        medication.scheduleAcknowledged("Warfarin", schedule(), t0, t0 - 1)
        val aspirin = medication.scheduleAcknowledged("Aspirin", schedule(), t0 + 1, t0 - 1).id // Its scheduling alert is committed now.
        failDesigneeInserts(true)
        try {
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                runBlocking { DoseInteractionChecks(db, DemoInteractionSource).run(aspirin, t0 + 1) }
            }
            assertEquals(DoseCheck.Pending, ReminderSchedule.decode(db.careDao().byId(aspirin)!!.details)!!.doseCheck)
            assertTrue(targets(alice, "v1:conflict:dose:").isEmpty())
            medication.markTaken(aspirin, t0 + 2) // Finalized while the check is still owed.
        } finally {
            failDesigneeInserts(false)
        }
        now = t0 + 3
        val reminders = QuietReminders()
        assertTrue(MedicationReminderEngine(db, reminders, reminders, { now }).sweepDoseChecks() > 0) // The production sweep.
        assertTrue(ReminderSchedule.decode(db.careDao().byId(aspirin)!!.details)!!.doseCheck is DoseCheck.Checked)
        assertEquals(1, targets(alice, "v1:conflict:dose:$aspirin:").size)
        assertEquals(3, targets(alice, "v1:conflict:dose:$aspirin:").single().size)
        MedicationReminderEngine(db, reminders, reminders, { now + 1 }).sweepDoseChecks()
        assertEquals(1, targets(alice, "v1:conflict:dose:$aspirin:").size) // No duplicate.
    }

    @Test
    fun aContactEditRacingAnAlertTransactionCommitsWhollyAfterIt() = runBlocking<Unit> {
        val contact = contacts(alice, both(1)).single()
        val id = dose(alice)
        val editor = DesigneeRepository(db, binding(alice)) { now }
        var editFinishedInsideTransaction = true
        var editing: kotlinx.coroutines.Deferred<DesigneeRepository.Result>? = null
        // Inside the missed-dose transaction, after its contacts were read: an edit of the number starts.
        onSql = { sql ->
            if (sql.startsWith("INSERT OR IGNORE INTO `alerts`")) {
                onSql = null
                editing = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    editor.edit(contact, 0, DesigneeInput("Both 1", "202-555-0199", "US", "both1@example.test", true, true))
                }
                Thread.sleep(500)
                editFinishedInsideTransaction = editing!!.isCompleted
            }
        }
        assertTrue(MedicationDoses.finish(db, id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, now) is MedicationDoses.Finish.Done)
        assertTrue(editing!!.await() is DesigneeRepository.Result.Saved)
        assertFalse(editFinishedInsideTransaction) // Room serializes the two write transactions.
        // The alert was planned from the snapshot before the edit; the edit then invalidated the changed channel only.
        val rows = runBlocking { db.monitoringDao().alerts(alice).single().let { db.monitoringDao().deliveriesForAlert(it.id, alice) } }
            .associate { "${it.delivery.channel}|${it.delivery.recipientKey}" to it.delivery.state + "/" + it.delivery.resultCode }
        assertEquals(mapOf("LOCAL_NOTIFICATION|owner" to "PENDING/null", "DESIGNEE_SMS|contact:$contact" to "SKIPPED/DESIGNEE_OPTED_OUT",
            "DESIGNEE_EMAIL|contact:$contact" to "PENDING/null"), rows)
    }

    @Test
    fun anAccountSwitchDuringAMedicationSaveCommitsNothing() = runBlocking<Unit> {
        contacts(alice, both(1))
        val medication = MedicationRepository(db, binding(alice))
        medication.scheduleAcknowledged("Warfarin", schedule(), t0, t0 - 1)
        val before = listOf(count("SELECT COUNT(*) FROM alerts"), count("SELECT COUNT(*) FROM alert_deliveries"), medicationRows(alice))
        // Bob signs in after the designee rows of Aspirin's life-threatening conflict were written.
        onSql = { sql -> if (sql.startsWith("INSERT OR ABORT INTO `alert_deliveries`")) { onSql = null; binding(bob) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { medication.scheduleAcknowledged("Aspirin", schedule(), t0 + 1, t0 - 1) } }
        assertEquals(before, listOf(count("SELECT COUNT(*) FROM alerts"), count("SELECT COUNT(*) FROM alert_deliveries"), medicationRows(alice)))
        // And a self-reported miss by the stale login is refused too.
        val dose = db.careDao().openDoses(alice).single().id
        assertThrows(IllegalStateException::class.java) { runBlocking { medication.markMissed(dose, now) } }
        assertEquals(MedicationDoses.RECORDED, db.careDao().byId(dose)!!.status)
    }
}
