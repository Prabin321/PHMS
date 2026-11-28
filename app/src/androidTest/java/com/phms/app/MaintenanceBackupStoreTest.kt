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
import com.phms.app.data.AlertEntity
import com.phms.app.data.AlertDeliveryEntity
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
import kotlinx.coroutines.flow.first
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
    fun fullRoomV11SnapshotRestoresVitalsMonitoringAndCareWithoutChangingOtherAccounts() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java).build()
        try {
            val users = UserRepository(db.userDao())
            val owner = (users.register(input("OwnerBakV11")) as RegistrationResult.Success).accountId
            val another = (users.register(input("OtherBakV11")) as RegistrationResult.Success).accountId
            val ownVitalId = db.vitalSignDao().insert(VitalSignEntity(
                userId = owner, type = VitalSignEntity.TYPE_HEART_RATE,
                value1 = 150.0, unit = VitalSignEntity.UNIT_BPM,
                recordedAt = 1700000000000L, outOfLimit = true
            ))
            db.vitalLimitDao().insert(VitalLimitEntity(
                userId = owner, type = VitalSignEntity.TYPE_HEART_RATE,
                min1 = 50.0, max1 = 100.0
            ))
            val alertId = db.monitoringDao().insertAlert(AlertEntity(
                userId = owner, type = "VITAL_OUT_OF_LIMIT", eventKey = "backup-test-unique",
                sourceId = ownVitalId, sourceRevision = 0, sourceCode = VitalSignEntity.TYPE_HEART_RATE,
                occurredAt = 1700000000000L, detectedAt = 1700000000001L, urgency = "NORMAL"
            ))
            db.monitoringDao().insertDeliveries(listOf(AlertDeliveryEntity(
                alertId = alertId, channel = "LOCAL_NOTIFICATION", recipientKey = "owner",
                state = "PENDING", attempts = 0, nextAttemptAt = 1700000001000L
            )))
            val careId = db.careDao().insert(CareRecord(
                userId = owner, kind = "medication", title = "Test medication",
                details = "{\\\"test\\\":true}", status = "Recorded"
            ))
            val anotherVitalId = db.vitalSignDao().insert(VitalSignEntity(
                userId = another, type = VitalSignEntity.TYPE_HEART_RATE,
                value1 = 72.0, unit = VitalSignEntity.UNIT_BPM,
                recordedAt = 1700000000002L
            ))
            val store = MaintenanceBackupStore(db)
            val snapshot = store.capture(owner) { true }
            val root = org.json.JSONObject(snapshot.toString(Charsets.UTF_8))
            assertEquals(3, root.getInt("version"))
            assertEquals(1, root.getJSONObject("roomV11").getJSONArray("alert_deliveries").length())

            // Modify owner rows after capturing the backup.
            db.vitalSignDao().updateReading(
                ownVitalId, owner, 75.0, null, VitalSignEntity.UNIT_BPM,
                1700000000000L, 1L, false
            )
            db.careDao().status(careId, owner, "Changed")
            store.restore(owner, snapshot) { true }

            assertEquals(150.0, db.vitalSignDao().getById(ownVitalId, owner)!!.value1, 0.001)
            assertEquals(72.0, db.vitalSignDao().getById(anotherVitalId, another)!!.value1, 0.001)
            assertEquals("Recorded", db.careDao().find(careId, owner)!!.status)
            assertEquals(1, db.monitoringDao().alerts(owner).size)
            assertEquals(1, db.monitoringDao().deliveriesForAlert(alertId, owner).size)
            assertEquals(100.0, db.vitalLimitDao().getForUserAndType(owner, VitalSignEntity.TYPE_HEART_RATE)!!.max1, 0.001)

            val forged = org.json.JSONObject(snapshot.toString(Charsets.UTF_8))
            forged.getJSONObject("roomV11").getJSONArray("care_records").getJSONObject(0).put("userId", another)
            assertTrue(runCatching {
                store.restore(owner, forged.toString().toByteArray()) { true }
            }.isFailure)
            assertEquals("Recorded", db.careDao().find(careId, owner)!!.status)
            assertEquals(72.0, db.vitalSignDao().getById(anotherVitalId, another)!!.value1, 0.001)
        } finally {
            db.close()
        }
    }

    private fun input(identifier: String) = RegistrationInput(
        "Demo", "User", identifier, "$identifier@example.test",
        "US", "+1", "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
    )
}
