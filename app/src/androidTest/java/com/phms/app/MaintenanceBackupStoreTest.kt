package com.phms.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.backup.EncryptedBackupCodec
import com.phms.app.backup.MaintenanceBackupStore
import com.phms.app.data.DoctorRepository
import com.phms.app.data.MedicineTypeRepository
import com.phms.app.data.MedicineTypeSaveResult
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.VitalSignEntity
import com.phms.app.data.VitalLimitEntity
import com.phms.app.data.CareRecord
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MonitoringRowMapper
import com.phms.app.data.ReminderSchedule
import com.phms.app.monitoring.MonitoringEvent
import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.first
import com.phms.app.features.HealthStore
import com.phms.app.features.Food
import com.phms.app.features.Weight
import com.phms.app.features.HealthNote
import com.phms.app.features.NoteType
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MaintenanceBackupStoreTest {
    @Test
    fun capturesAndAtomicallyRestoresOnlyOneOwnersDeployedRecords() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        try {
            val users = UserRepository(db.userDao())
            val owner = (users.register(input("OwnerBak01")) as RegistrationResult.Success).accountId
            val other = (users.register(input("OtherBak01")) as RegistrationResult.Success).accountId
            val ownerDoctors = DoctorRepository(db.doctorDao(), owner)
            val otherDoctors = DoctorRepository(db.doctorDao(), other)
            val ownerTypes = MedicineTypeRepository(db, owner)
            ownerDoctors.add("Dr. Original", "", "original@example.test", "US")
            otherDoctors.add("Dr. Other", "", "other@example.test", "US")
            assertEquals(MedicineTypeSaveResult.Added, ownerTypes.add("Original Private Type"))
            val originalHealth = HealthStore(db, owner) { true }
            val otherHealth = HealthStore(db, other) { true }
            originalHealth.addFood(owner.toString(), Food("Oats", 150, "Test", "2026-11-19"), true)
            originalHealth.savePlan(owner.toString(), "2026-11-19", "Test plan", 2000, 1900, 0)
            originalHealth.saveWeight(owner.toString(), Weight("2026-11-19", 65.0))
            originalHealth.saveNote(owner.toString(), HealthNote(
                type = NoteType.RECIPE,
                title = "Test recipe", priority = 3, author = "Test author",
                fields = mapOf(
                    "Ingredients" to "Oats", "Steps" to "Cook",
                    "Calories" to "150", "Cook time (minutes)" to "10", "Rating (1–5)" to "5"
                ), favorite = true
            ))
            otherHealth.saveNote(other.toString(), HealthNote(
                title = "Other user note", message = "Keep", author = "Other"
            ))

            val store = MaintenanceBackupStore(db)
            val original = store.capture(owner) { true }
            val cipher = EncryptedBackupCodec()
            val encrypted = cipher.encrypt(owner, original)
            assertNotEquals(original.toList(), encrypted.toList())
            ownerDoctors.add("Dr. New", "", "new@example.test", "US")
            assertEquals(MedicineTypeSaveResult.Added, ownerTypes.add("New Private Type"))
            originalHealth.addFood(owner.toString(), Food("Unbacked Food", 20, "Test", "2026-11-19"), true)
            originalHealth.saveWeight(owner.toString(), Weight("2026-11-19", 77.0))
            originalHealth.saveNote(owner.toString(), HealthNote(
                title = "New extra note", message = "Should disappear", author = "Test"
            ))
            val tampered = encrypted.clone()
            tampered[tampered.lastIndex] = (tampered.last().toInt() xor 1).toByte()
            val corruptRestore = runCatching { store.restore(owner, cipher.decrypt(owner, tampered)) { true } }
            assertTrue(corruptRestore.exceptionOrNull() is AEADBadTagException)
            assertEquals(setOf("Dr. Original", "Dr. New"), ownerDoctors.observeDoctors().first().map { it.name }.toSet())

            val decrypted = cipher.decrypt(owner, encrypted)
            var authorizationChecks = 0
            val interruptedRestore = runCatching { store.restore(owner, decrypted) { ++authorizationChecks == 1 } }
            assertTrue(interruptedRestore.exceptionOrNull() is IllegalStateException)
            assertEquals(2, authorizationChecks)
            assertEquals(setOf("Dr. Original", "Dr. New"), ownerDoctors.observeDoctors().first().map { it.name }.toSet())
            assertEquals(77.0, originalHealth.weights(owner.toString()).single().kilograms, 0.001)

            store.restore(owner, decrypted) { true }
            assertEquals("Dr. Original", ownerDoctors.observeDoctors().first().single().name)
            assertEquals("Original Private Type", ownerTypes.observeOwned().first().single().name)
            assertEquals("Dr. Other", otherDoctors.observeDoctors().first().single().name)
            assertEquals(listOf("Oats"), originalHealth.foods(owner.toString()).map { it.name })
            assertEquals(65.0, originalHealth.weights(owner.toString()).single().kilograms, 0.001)
            assertEquals(1900L, originalHealth.dietDay(owner.toString(), "2026-11-19").intake)
            val restoredNote = originalHealth.notes(owner.toString()).single()
            assertEquals("Test recipe", restoredNote.title)
            assertEquals("Oats", restoredNote.fields["Ingredients"])
            assertTrue(restoredNote.favorite)
            assertEquals("Other user note", otherHealth.notes(other.toString()).single().title)
        } finally {
            db.close()
        }
    }

    @Test
    fun rejectsWrongOwnerOrMalformedBackupWithoutDeletingExistingRows() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        try {
            val users = UserRepository(db.userDao())
            val owner = (users.register(input("OwnerBak02")) as RegistrationResult.Success).accountId
            val another = (users.register(input("OtherBak02")) as RegistrationResult.Success).accountId
            val repository = DoctorRepository(db.doctorDao(), owner)
            repository.add("Dr. Keep", "", "keep@example.test", "US")
            val store = MaintenanceBackupStore(db)
            val snapshot = store.capture(owner) { true }
            val altered = snapshot.toString(Charsets.UTF_8)
                .replace("\"ownerId\":$owner", "\"ownerId\":$another")
                .toByteArray()
            val invalid = runCatching { store.restore(owner, altered) { true } }
            assertTrue(invalid.isFailure)
            assertEquals("Dr. Keep", repository.observeDoctors().first().single().name)
            val sessionEnded = runCatching { store.restore(owner, snapshot) { false } }
            assertTrue(sessionEnded.isFailure)
            assertEquals("Dr. Keep", repository.observeDoctors().first().single().name)
            val malformed = snapshot.toString(Charsets.UTF_8)
                .replace("\"foods\":[]", "\"foods\":[{\"id\":1}]")
                .toByteArray(Charsets.UTF_8)
            val rejected = runCatching { store.restore(owner, malformed) { true } }
            assertTrue(rejected.isFailure)
            assertEquals("Dr. Keep", repository.observeDoctors().first().single().name)
        } finally {
            db.close()
        }
    }


    @Test
    fun officialNestedV3RestoresHistoryWithoutReplayingMedicationOrDeliveries() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java).build()
        try {
            val users = UserRepository(db.userDao())
            val owner = (users.register(input("OwnerBakV11")) as RegistrationResult.Success).accountId
            val other = (users.register(input("OtherBakV11")) as RegistrationResult.Success).accountId
            val instant = 1700000000000L
            val own = VitalSignEntity(userId = owner, type = VitalSignEntity.TYPE_HEART_RATE,
                value1 = 150.0, unit = VitalSignEntity.UNIT_BPM, recordedAt = instant, outOfLimit = true)
            val oldVital = db.vitalSignDao().insert(own)
            val foreignVital = db.vitalSignDao().insert(own.copy(userId = other, value1 = 72.0))
            val day = LocalDate.of(2027, 2, 10)
            val schedule = ReminderSchedule("Fictional dosage", "Once", LocalTime.NOON, day, day)
            val due = schedule.at(day)
            val oldDose = db.careDao().insert(CareRecord(userId = owner, kind = "medication", title = "Fictional medicine",
                details = schedule.encode(), status = "Recorded", created = due))
            val event = MonitoringEvent.VitalOutOfLimit(owner, oldVital, 0, own.type, instant, instant + 1)
            val originalAlert = MonitoringRowMapper.alertEntity(event)
            val oldAlert = db.monitoringDao().insertAlert(originalAlert)
            val nil = JSONObject.NULL
            val legacyCare = JSONObject().put("id", oldDose).put("userId", owner).put("kind", "medication")
                .put("title", "Fictional medicine").put("details", schedule.encode()).put("status", "Recorded").put("created", due)
            val nested = JSONObject()
                .put("vital_signs", JSONArray().put(JSONObject().put("id", oldVital).put("userId", owner)
                    .put("type", own.type).put("value1", 150).put("value2", nil).put("unit", own.unit)
                    .put("recordedAt", instant).put("updatedAt", 0).put("outOfLimit", 1)))
                .put("vital_limits", JSONArray().put(JSONObject().put("id", 1).put("userId", owner)
                    .put("type", own.type).put("min1", 50).put("max1", 100).put("min2", nil).put("max2", nil)))
                .put("care_records", JSONArray().put(legacyCare))
                .put("alerts", JSONArray().put(JSONObject().put("id", oldAlert).put("userId", owner)
                    .put("type", originalAlert.type).put("eventKey", originalAlert.eventKey)
                    .put("sourceId", oldVital).put("sourceRevision", 0).put("sourceCode", own.type)
                    .put("occurredAt", instant).put("detectedAt", instant + 1).put("urgency", originalAlert.urgency)
                    .put("seenAt", instant + 2).put("dismissedAt", nil)))
                .put("alert_deliveries", JSONArray().put(JSONObject().put("id", 1).put("alertId", oldAlert)
                    .put("channel", "LOCAL_NOTIFICATION").put("recipientKey", "owner").put("state", "PENDING")
                    .put("attempts", 0).put("nextAttemptAt", instant + 1).put("claimedAt", nil).put("leaseUntil", nil)
                    .put("lastFailureCode", nil).put("resultCode", nil).put("finishedAt", nil).put("rowVersion", 0)))

            val store = MaintenanceBackupStore(db)
            val legacy = JSONObject(store.capture(owner) { true }.toString(Charsets.UTF_8)).apply {
                for (key in listOf("vitalReadings", "vitalLimits", "careRecords", "alerts")) remove(key)
                put("version", 3).put("roomV11", nested)
            }
            val codec = EncryptedBackupCodec()
            val archive = codec.encrypt(owner, legacy.toString().toByteArray())
            store.restore(owner, codec.decrypt(owner, archive)) { true }
            val reading = db.vitalSignDao().readingsForBackup(owner).single()
            assertNotEquals(oldVital, reading.id)
            assertEquals(150.0, reading.value1, 0.0)
            assertEquals(72.0, db.vitalSignDao().getById(foreignVital, other)!!.value1, 0.0)
            val paused = db.careDao().backupRecords(owner).single()
            assertNotEquals(oldDose, paused.id)
            assertEquals(MedicationDoses.PAUSED_AFTER_RESTORE, paused.status)
            val alert = db.monitoringDao().alerts(owner).single()
            assertEquals(reading.id, alert.sourceId)
            assertEquals(instant + 2, alert.seenAt)
            assertTrue(db.monitoringDao().deliveriesForAlert(alert.id, owner).isEmpty())
            assertEquals(100.0, db.vitalLimitDao().getForUserAndType(owner, own.type)!!.max1, 0.0)

            legacyCare.put("userId", other)
            assertTrue(runCatching { store.restore(owner, legacy.toString().toByteArray()) { true } }.isFailure)
            assertEquals(paused, db.careDao().backupRecords(owner).single())
            assertEquals(72.0, db.vitalSignDao().getById(foreignVital, other)!!.value1, 0.0)
            legacyCare.put("userId", owner)
            nested.getJSONArray("alert_deliveries").getJSONObject(0).put("alertId", oldAlert + 100)
            assertTrue(runCatching { store.restore(owner, legacy.toString().toByteArray()) { true } }.isFailure)
            assertEquals(alert, db.monitoringDao().alerts(owner).single())
        } finally {
            db.close()
        }
    }

    private fun input(identifier: String) = RegistrationInput(
        "Demo", "User", identifier, "$identifier@example.test",
        "US", "+1", "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
    )
}
