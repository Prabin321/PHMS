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
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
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
            fun register(name: String): Long {
                error("Call register suspend lambda instead")
            }
            val owner = (users.register(input("OwnerBak01")) as RegistrationResult.Success).accountId
            val other = (users.register(input("OtherBak01")) as RegistrationResult.Success).accountId
            val ownerDoctors = DoctorRepository(db.doctorDao(), owner)
            val otherDoctors = DoctorRepository(db.doctorDao(), other)
            val ownerTypes = MedicineTypeRepository(db, owner)
            ownerDoctors.add("Dr. Original", "", "original@example.test", "US")
            otherDoctors.add("Dr. Other", "", "other@example.test", "US")
            assertEquals(MedicineTypeSaveResult.Added, ownerTypes.add("Original Private Type"))

            val store = MaintenanceBackupStore(db)
            val original = store.capture(owner) { true }
            val cipher = EncryptedBackupCodec()
            val encrypted = cipher.encrypt(owner, original)
            assertNotEquals(original.toList(), encrypted.toList())
            ownerDoctors.add("Dr. New", "", "new@example.test", "US")
            assertEquals(MedicineTypeSaveResult.Added, ownerTypes.add("New Private Type"))
            store.restore(owner, cipher.decrypt(owner, encrypted)) { true }
            assertEquals("Dr. Original", ownerDoctors.observeDoctors().first().single().name)
            assertEquals("Original Private Type", ownerTypes.observeOwned().first().single().name)
            assertEquals("Dr. Other", otherDoctors.observeDoctors().first().single().name)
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
        } finally {
            db.close()
        }
    }

    private fun input(identifier: String) = RegistrationInput(
        "Demo", "User", identifier, "$identifier@example.test",
        "US", "+1", "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
    )
}
