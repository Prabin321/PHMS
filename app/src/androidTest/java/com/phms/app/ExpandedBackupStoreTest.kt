package com.phms.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.backup.EncryptedBackupCodec
import com.phms.app.backup.MaintenanceBackupStore
import com.phms.app.backup.UnreadableMedicationBackup
import com.phms.app.data.CareRecord
import com.phms.app.data.CommunicationRepository
import com.phms.app.data.DesigneeInput
import com.phms.app.data.DesigneeRepository
import com.phms.app.data.DesigneeRecords
import com.phms.app.data.DesigneeValidation
import com.phms.app.data.DoseCheck
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationRepository
import com.phms.app.data.MonitoringRecorder
import com.phms.app.data.MonitoringRowMapper
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.RoomDesigneeDirectory
import com.phms.app.data.VitalLimitEntity
import com.phms.app.data.VitalSignEntity
import com.phms.app.data.testUser
import com.phms.app.monitoring.AuthorizedDesignees
import com.phms.app.monitoring.AlertBasis
import com.phms.app.monitoring.ConflictTrigger
import com.phms.app.monitoring.EventDeliveryPlan
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationPair
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.DesigneeMutationGate
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import androidx.room.withTransaction
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpandedBackupStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val zone = ZoneId.systemDefault()
    private val day = LocalDate.of(2027, 2, 10)
    private val time = LocalTime.of(12, 0)
    private val now = day.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun expandedFormatsRestoreRelationshipsButCannotResumeBackgroundWorkOrHistoricalConsent() = runBlocking {
        val name = "backup-coverage-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, name).build()
        var db = open()
        try {
            val owner = db.userDao().insert(testUser("CoverageOwner"))
            val other = db.userDao().insert(testUser("CoverageOther"))
            val session = SessionManager { 0L }.apply { login(owner) }
            val binding = checkNotNull(SessionBinding.of(session, owner))
            var contactClock = now - 60_000
            val contacts = DesigneeRepository(db, binding, nowMillis = { contactClock })
            val revoked = addContact(contacts, "Live revoked", "2025550101", "revoked@example.test", true, true)
            val deleted = addContact(contacts, "Deleted contact", "2025550102", "deleted@example.test", true, true)
            val channel = addContact(contacts, "Live channels", "2025550103", "channels@example.test", true, true)

            val vital = VitalSignEntity(userId = owner, type = "HEART_RATE", value1 = 140.0,
                unit = "bpm", recordedAt = now - 500, outOfLimit = true)
            val oldReading = db.vitalSignDao().insert(vital)
            val foreignReading = db.vitalSignDao().insert(vital.copy(userId = other, value1 = 63.0))
            db.vitalLimitDao().insert(VitalLimitEntity(userId = owner, type = "HEART_RATE", min1 = 55.0, max1 = 100.0))

            val schedule = ReminderSchedule("Fictional dose", "Daily", time, day.minusDays(1), day.plusDays(3))
            val oldRoot = db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Fictional Medicine",
                details = schedule.copy(doseCheck = DoseCheck.Checked(now - 1000)).encode(),
                status = "${MedicationDoses.TAKEN_SELF_REPORTED} @ ${now - 1000}", created = schedule.at(day.minusDays(1))))
            val oldOpen = db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Fictional Medicine",
                details = schedule.copy(series = oldRoot, doseCheck = DoseCheck.Pending, reservation = "old claim",
                    reservedAt = now).encode(), status = MedicationDoses.RECORDED, created = schedule.at(day)))
            val oldMissed = db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Fictional Missed",
                details = schedule.copy(doseCheck = DoseCheck.Failed(1, now - 2000, now + 1000)).encode(),
                status = MedicationDoses.MISSED_UNACKNOWLEDGED, created = schedule.at(day.minusDays(1))))
            val communication = CommunicationRepository(db, binding)
            communication.recordReply("Fictional reply", "Fictional message")
            communication.recordComposerOpened("Fictional outgoing", "Fictional draft")

            val alert = MonitoringEvent.VitalOutOfLimit(owner, oldReading, 0, "HEART_RATE", vital.recordedAt, now)
            val historical = alert.copy(readingId = oldReading + 50)
            val missed = MonitoringEvent.MissedDose(owner, oldMissed, schedule.at(day.minusDays(1)), now)
            val conflict = MonitoringEvent.MedicationConflict(owner, ConflictTrigger.AtDoseTime(oldOpen),
                MedicationPair.of(MedicationId(oldRoot), MedicationId(oldMissed)),
                AlertBasis.SourceClassification(DemoInteractionSource.ref, "pdi-1", true), schedule.at(day), now)
            db.withTransaction {
                for (event in listOf(alert, historical, missed, conflict)) {
                    MonitoringRecorder.recordInTransaction(db, EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(owner)))
                }
            }

            val codec = EncryptedBackupCodec()
            val envelope = codec.encrypt(owner, MaintenanceBackupStore(db).capture(owner) { true })
            val payload = codec.decrypt(owner, envelope)
            val current = JSONObject(payload.toString(Charsets.UTF_8))
            assertEquals(4, current.getInt("version"))
            assertTrue(!current.toString().contains("deleted@example.test"))
            val alternate = JSONObject(current.toString()).put("version", 3)
            for (contact in db.careDao().designees(owner)) {
                alternate.getJSONArray("careRecords").put(JSONObject()
                    .put("id", contact.id).put("kind", contact.kind).put("title", contact.title)
                    .put("details", contact.details).put("status", contact.status).put("created", contact.created))
            }
            contactClock = now + 1000
            assertTrue(contacts.revoke(revoked, 0) is DesigneeRepository.Result.Saved)
            assertTrue(contacts.delete(deleted))
            assertTrue(contacts.edit(channel, 0,
                DesigneeInput("Live channels", "2025550103", "US", "channels@example.test", false, true)) is DesigneeRepository.Result.Saved)

            val removed = MaintenanceBackupStore(db).restore(owner, alternate.toString().toByteArray()) { true }
            assertEquals(setOf(oldRoot, oldOpen, oldMissed), removed.toSet())
            val currentDoses = db.careDao().medicationIdsForRestore(owner)
            assertEquals(currentDoses.toSet(), MaintenanceBackupStore(db).restore(owner, payload) { true }.toSet())
            db.close()
            db = open()
            val records = db.careDao().backupRecords(owner)
            val paused = records.single { it.status == MedicationDoses.PAUSED_AFTER_RESTORE }
            val completed = records.single { it.status.startsWith("Taken") }
            val missedDose = records.single { it.status == MedicationDoses.MISSED_UNACKNOWLEDGED }
            val pausedSchedule = checkNotNull(ReminderSchedule.decode(paused.details))
            assertNotEquals(oldOpen, paused.id)
            assertNull(db.careDao().byId(oldOpen))
            assertEquals(completed.id, pausedSchedule.series)
            assertNull(pausedSchedule.reservation)
            assertTrue(ReminderSchedule.decode(completed.details)?.doseCheck is DoseCheck.Checked)
            assertTrue(ReminderSchedule.decode(missedDose.details)?.doseCheck is DoseCheck.Failed)
            assertEquals(setOf("Fictional reply", "Fictional outgoing"),
                records.filter { it.kind in setOf(CommunicationRepository.REPLY, CommunicationRepository.OUTGOING) }.map { it.title }.toSet())
            val directory = RoomDesigneeDirectory(db).contactsOf(owner)
            assertEquals(setOf(revoked, channel), directory.map { it.contactId }.toSet())
            assertEquals(contactClock, directory.single { it.contactId == revoked }.revokedAt)
            assertTrue(directory.none { it.email == "deleted@example.test" || it.phoneE164 == "+12025550102" })
            val liveChannel = directory.single { it.contactId == channel }
            assertNull(liveChannel.smsConsentAt)
            assertTrue(liveChannel.emailConsentAt != null)

            val restoredVitals = db.vitalSignDao().readingsForBackup(owner)
            assertEquals(140.0, restoredVitals.single().value1, 0.0)
            assertEquals(foreignReading, db.vitalSignDao().readingsForBackup(other).single().id)
            assertEquals(55.0, db.vitalLimitDao().limitsForBackup(owner).single().min1, 0.0)
            val alerts = db.monitoringDao().alerts(owner)
            val events = alerts.map { checkNotNull(MonitoringRowMapper.alertRecord(it)).event }
            assertEquals(setOf(restoredVitals.single().id, historical.readingId),
                events.filterIsInstance<MonitoringEvent.VitalOutOfLimit>().map { it.readingId }.toSet())
            assertEquals(missedDose.id, events.filterIsInstance<MonitoringEvent.MissedDose>().single().doseEventId)
            val restoredConflict = events.filterIsInstance<MonitoringEvent.MedicationConflict>().single()
            assertEquals(ConflictTrigger.AtDoseTime(paused.id), restoredConflict.trigger)
            assertEquals(MedicationPair.of(MedicationId(completed.id), MedicationId(missedDose.id)), restoredConflict.pair)
            for (row in alerts) assertTrue(db.monitoringDao().deliveriesForAlert(row.id, owner).isEmpty())

            val sideEffects = ReminderProbe()
            val engine = MedicationReminderEngine(db, sideEffects, sideEffects, { schedule.at(day) + 1 })
            assertEquals(0, engine.rearmAll())
            assertEquals(0, engine.sweepDoseChecks())
            assertEquals(MedicationReminderEngine.Outcome.GONE, engine.fire(oldOpen))
            assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, engine.fire(paused.id))
            assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, engine.fire(missedDose.id))
            assertTrue(ReminderSchedule.decode(db.careDao().byId(missedDose.id)!!.details)?.doseCheck is DoseCheck.Failed)
            assertTrue(sideEffects.armed.isEmpty())
            assertTrue(sideEffects.posted.isEmpty())
            assertEquals(4, db.monitoringDao().alerts(owner).size)

            val repository = MedicationRepository(db, binding)
            val resumed = repository.resumeRestoredDose(paused.id, now) as MedicationRepository.ResumeResult.Resumed
            assertEquals(MedicationDoses.RECORDED, resumed.dose.status)
            assertTrue(repository.resumeRestoredDose(paused.id, now) is MedicationRepository.ResumeResult.Blocked)
            assertEquals(1, engine.rearmAll())
            assertEquals(listOf(paused.id), sideEffects.armed)
            assertTrue(sideEffects.posted.isEmpty())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun resumeChecksCurrentInteractionsAndRequiresTheOriginalOwnerSession() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java).build()
        try {
            val owner = db.userDao().insert(testUser("ResumeBackupOwner"))
            val other = db.userDao().insert(testUser("ResumeBackupOther"))
            val session = SessionManager { 0L }.apply { login(owner) }
            val binding = checkNotNull(SessionBinding.of(session, owner))
            val schedule = ReminderSchedule("Fictional dose", "Daily", time, day.minusDays(1), day.plusDays(3))
            val before = schedule.at(day.minusDays(1))
            db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Aspirin",
                details = schedule.encode(), status = MedicationDoses.RECORDED, created = before))
            val store = MaintenanceBackupStore(db)
            store.restore(owner, store.capture(owner) { true }) { true }
            val paused = db.careDao().backupRecords(owner).single()
            val interacting = CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Warfarin",
                details = schedule.encode(), status = MedicationDoses.RECORDED, created = schedule.at(day))
            val interactionId = db.careDao().insert(interacting)
            val repository = MedicationRepository(db, binding)
            assertEquals(MedicationRepository.ResumeResult.Blocked(MedicationRepository.ResumeBlocked.REVIEW_REQUIRED),
                repository.resumeRestoredDose(paused.id, now))
            assertEquals(MedicationDoses.PAUSED_AFTER_RESTORE, db.careDao().byId(paused.id)?.status)
            assertTrue(db.monitoringDao().alerts(owner).isEmpty())
            // Marking this fixture as taken removes it from the owner's active comparison set.
            assertEquals(1, db.careDao().status(interactionId, owner, MedicationDoses.TAKEN_SELF_REPORTED))
            session.login(other)
            val foreign = MedicationRepository(db, checkNotNull(SessionBinding.of(session, other)))
            assertTrue(foreign.resumeRestoredDose(paused.id, now) is MedicationRepository.ResumeResult.Blocked)
            assertTrue(runCatching { repository.resumeRestoredDose(paused.id, now) }.isFailure)
            session.login(owner)
            val newLogin = MedicationRepository(db, checkNotNull(SessionBinding.of(session, owner)))
            val result = newLogin.resumeRestoredDose(paused.id, now) as MedicationRepository.ResumeResult.Resumed
            assertNotEquals(paused.id, result.dose.id)
            assertEquals(schedule.at(day), result.dose.created)
            assertEquals(paused.id, ReminderSchedule.decode(result.dose.details)?.series)
            assertEquals(MedicationDoses.SKIPPED_DURING_RESUME, db.careDao().byId(paused.id)?.status)
            assertTrue(db.monitoringDao().alerts(owner).isEmpty())
            val expiredDay = day.minusDays(1)
            val expiredSchedule = schedule.copy(frequency = "Once", start = expiredDay, end = expiredDay)
            val expired = db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND,
                title = "Expired Fictional Medicine", details = expiredSchedule.encode(),
                status = MedicationDoses.PAUSED_AFTER_RESTORE, created = expiredSchedule.at(expiredDay)))
            assertEquals(MedicationRepository.ResumeResult.Blocked(MedicationRepository.ResumeBlocked.NO_FUTURE_DOSE),
                newLogin.resumeRestoredDose(expired, now))
            assertEquals(MedicationDoses.PAUSED_AFTER_RESTORE, db.careDao().byId(expired)?.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun legacyRestoreAndRejectedLayoutsKeepExistingExpandedRecords() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java).build()
        try {
            val owner = db.userDao().insert(testUser("ValidateBackupOwner"))
            val store = MaintenanceBackupStore(db)
            val initial = db.vitalSignDao().insert(VitalSignEntity(userId = owner, type = "HEART_RATE",
                value1 = 77.0, unit = "bpm", recordedAt = now))
            val alert = db.monitoringDao().insertAlert(MonitoringRowMapper.alertEntity(
                MonitoringEvent.VitalOutOfLimit(owner, initial, 0, "HEART_RATE", now, now)
            ))
            val payload = store.capture(owner) { true }.toString(Charsets.UTF_8)
            fun JSONObject.bytes() = toString().toByteArray(Charsets.UTF_8)
            val legacy = JSONObject(payload).put("version", 2).apply {
                for (section in listOf("vitalReadings", "vitalLimits", "careRecords", "alerts")) remove(section)
            }
            assertTrue(store.restore(owner, legacy.bytes()) { true }.isEmpty())
            suspend fun assertUnchanged() {
                assertEquals(initial, db.vitalSignDao().readingsForBackup(owner).single().id)
                assertEquals(alert, db.monitoringDao().alerts(owner).single().id)
            }
            assertUnchanged()

            val duplicate = JSONObject(payload).apply {
                val rows = getJSONArray("vitalReadings")
                rows.put(rows.getJSONObject(0))
            }
            val brokenSeries = JSONObject(payload).apply {
                val schedule = ReminderSchedule("Fictional dose", "Once", time, day, day, series = 99)
                getJSONArray("careRecords").put(JSONObject().put("id", 22).put("kind", "medication")
                    .put("title", "Fictional Medicine").put("details", schedule.encode())
                    .put("status", MedicationDoses.RECORDED).put("created", now))
            }
            val unknownKind = JSONObject(brokenSeries.toString()).apply {
                getJSONArray("careRecords").getJSONObject(0).put("kind", "unknown")
            }
            val missingAlerts = JSONObject(payload).apply { remove("alerts") }
            val mixed = JSONObject(payload).put("version", 3).put("roomV11", JSONObject())
            for (invalid in listOf(duplicate, brokenSeries, unknownKind, missingAlerts, mixed, JSONObject(payload).put("version", 5))) {
                assertTrue(runCatching { store.restore(owner, invalid.bytes()) { true } }.isFailure)
                assertUnchanged()
            }
            val ambiguous = "{\"version\":3," + payload.removePrefix("{")
            assertTrue(runCatching { store.restore(owner, ambiguous.toByteArray()) { true } }.isFailure)
            assertUnchanged()

            val session = SessionManager { 0L }.apply { login(owner) }
            val binding = checkNotNull(SessionBinding.of(session, owner))
            val other = db.userDao().insert(testUser("ValidateBackupOther"))
            var checks = 0
            assertTrue(runCatching {
                store.restore(owner, payload.toByteArray()) {
                    if (++checks == 2) session.login(other)
                    binding.isCurrent()
                }
            }.isFailure)
            assertEquals(2, checks)
            assertUnchanged()
            db.openHelper.writableDatabase.execSQL("""
                CREATE TRIGGER reject_backup_alert BEFORE INSERT ON alerts BEGIN
                    SELECT RAISE(ABORT, 'Fictional test failure');
                END
            """.trimIndent())
            assertTrue(runCatching { store.restore(owner, payload.toByteArray()) { true } }.isFailure)
            assertUnchanged()
        } finally {
            db.close()
        }
    }

    @Test
    fun unreadableMedicationFailsCaptureWhileContactDetailsAreExcluded() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java).build()
        try {
            val owner = db.userDao().insert(testUser("UnreadableBackup"))
            val store = MaintenanceBackupStore(db)
            val codec = EncryptedBackupCodec()
            val previous = codec.encrypt(owner, store.capture(owner) { true })
            val contact = db.careDao().insert(CareRecord(userId = owner, kind = DesigneeRecords.KIND,
                title = "Fictional contact", details = "omitted contact details", status = DesigneeRecords.ACTIVE, created = now))
            assertFalse(store.capture(owner) { true }.toString(Charsets.UTF_8).contains("omitted contact details"))
            val id = db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Fictional row",
                details = "sensitive fictional invalid record", status = MedicationDoses.RECORDED, created = now))
            val error = runCatching { store.capture(owner) { true } }.exceptionOrNull()
            assertTrue(error is UnreadableMedicationBackup)
            assertFalse(error?.message.orEmpty().contains("sensitive fictional invalid record"))
            assertEquals("sensitive fictional invalid record", db.careDao().byId(id)?.details)
            assertEquals("omitted contact details", db.careDao().byId(contact)?.details)
            assertEquals(4, JSONObject(codec.decrypt(owner, previous).toString(Charsets.UTF_8)).getInt("version"))
        } finally {
            db.close()
        }
    }

    @Test
    fun restoreWaitsForContactEditAndFullDirectoryCannotBlockOtherRecords() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java).build()
        try {
            val owner = db.userDao().insert(testUser("FullBackupDirectory"))
            val session = SessionManager { 0L }.apply { login(owner) }
            val binding = checkNotNull(SessionBinding.of(session, owner))
            val contacts = DesigneeRepository(db, binding, nowMillis = { now })
            val deleted = addContact(contacts, "Deleted", "", "deleted@example.test", false, true)
            val retained = addContact(contacts, "Retained", "2025550104", "retained@example.test", true, true)
            val store = MaintenanceBackupStore(db)
            val reading = db.vitalSignDao().insert(VitalSignEntity(userId = owner, type = "HEART_RATE",
                value1 = 77.0, unit = "bpm", recordedAt = now))
            val payload = store.capture(owner) { true }
            assertTrue(contacts.delete(deleted))
            repeat(DesigneeValidation.MAX_CONTACTS - 1) {
                addContact(contacts, "Live contact ${it + 1}", "", "live${it + 1}@example.test", false, true)
            }
            assertEquals(1, db.vitalSignDao().deleteById(reading, owner))
            var authorizationChecks = 0
            val (edit, restore) = DesigneeMutationGate.mutex.withLock {
                val pendingEdit = async(start = CoroutineStart.UNDISPATCHED) {
                    contacts.edit(retained, 0, DesigneeInput("Retained", "2025550104", "US",
                        "retained@example.test", false, true))
                }
                val pendingRestore = async(start = CoroutineStart.UNDISPATCHED) {
                    store.restore(owner, payload) { authorizationChecks++; binding.isCurrent() }
                }
                assertFalse(pendingEdit.isCompleted)
                assertFalse(pendingRestore.isCompleted)
                assertEquals(0, authorizationChecks)
                pendingEdit to pendingRestore
            }
            withTimeout(10_000) {
                assertTrue(edit.await() is DesigneeRepository.Result.Saved)
                restore.await()
            }
            assertEquals(2, authorizationChecks)
            store.restore(owner, payload, binding::isCurrent)
            assertEquals(77.0, db.vitalSignDao().readingsForBackup(owner).single().value1, 0.0)
            val directory = RoomDesigneeDirectory(db).contactsOf(owner)
            assertEquals(DesigneeValidation.MAX_CONTACTS, directory.size)
            assertTrue(directory.none { it.email == "deleted@example.test" })
            val current = directory.single { it.contactId == retained }
            assertNull(current.smsConsentAt)
            assertEquals(now, current.emailConsentAt)
        } finally {
            db.close()
        }
    }

    private suspend fun addContact(
        repository: DesigneeRepository, name: String, phone: String, email: String, sms: Boolean, mail: Boolean
    ): Long = (repository.add(DesigneeInput(name, phone, "US", email, sms, mail)) as DesigneeRepository.Result.Saved).contact.id

    private class ReminderProbe : ReminderAlarms, ReminderNotifier {
        val posted = mutableListOf<Long>()
        val armed = mutableListOf<Long>()
        override fun schedule(doseId: Long, atMillis: Long) { armed += doseId }
        override fun canNotify() = true
        override fun show(doseId: Long): ReminderPost = ReminderPost.Posted.also { posted += doseId }
        override fun cancel(doseId: Long) = Unit
        override fun activeDoseIds() = posted.toSet()
    }
}
