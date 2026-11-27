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
import com.phms.app.features.HealthStore
import com.phms.app.features.Food
import com.phms.app.features.Weight
import com.phms.app.features.HealthNote
import com.phms.app.features.NoteType
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.flow.first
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

    private fun input(identifier: String) = RegistrationInput(
        "Demo", "User", identifier, "$identifier@example.test",
        "US", "+1", "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
    )
}
