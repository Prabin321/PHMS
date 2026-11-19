package com.phms.app

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaintenanceOwnershipTest {
    @Test
    fun editsAreOwnedAndPreserveRecordIdsAndDeletionCascades() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .build()
        try {
            val users = UserRepository(db.userDao())
            fun input(identity: String) = RegistrationInput(
                "Demo", "User", identity, "$identity@example.test",
                "US", "+1", "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
            )
            val alice = (users.register(input("AliceDm01")) as RegistrationResult.Success).accountId
            val bob = (users.register(input("BobDm001")) as RegistrationResult.Success).accountId
            val aliceDoctors = DoctorRepository(db.doctorDao(), alice)
            val bobDoctors = DoctorRepository(db.doctorDao(), bob)
            aliceDoctors.add("Dr. Alice", "202-555-0101", "", "US")
            bobDoctors.add("Dr. Bob", "", "bob@example.test", "US")
            val firstDoctor = aliceDoctors.observeDoctors().first().single()
            assertEquals(false, bobDoctors.edit(firstDoctor.id, "Hacked", "", "b@example.test", "US"))
            assertEquals(true, aliceDoctors.edit(firstDoctor.id, "Dr. Updated", "", "updated@example.test", "US"))
            val changedDoctor = aliceDoctors.observeDoctors().first().single()
            assertEquals(firstDoctor.id, changedDoctor.id)
            assertEquals("Dr. Updated", changedDoctor.name)

            val aliceTypes = MedicineTypeRepository(db, alice)
            val bobTypes = MedicineTypeRepository(db, bob)
            assertEquals(MedicineTypeSaveResult.Added, aliceTypes.add("Custom Alice Type"))
            val savedType = aliceTypes.observeOwned().first().single()
            assertEquals(MedicineTypeSaveResult.NotOwned, bobTypes.edit(savedType.id, "Hacked Type"))
            assertEquals(MedicineTypeSaveResult.Added, aliceTypes.edit(savedType.id, "Renamed Alice Type"))
            assertEquals(savedType.id, aliceTypes.observeOwned().first().single().id)
            assertEquals("Renamed Alice Type", aliceTypes.observeOwned().first().single().name)

            assertEquals(1, db.withTransaction { db.userDao().deleteById(alice) })
            assertNull(db.userDao().findById(alice))
            assertTrue(aliceDoctors.observeDoctors().first().isEmpty())
            assertTrue(aliceTypes.observeOwned().first().isEmpty())
            assertNotNull(db.userDao().findById(bob))
            assertEquals("Dr. Bob", bobDoctors.observeDoctors().first().single().name)
            assertFalse(bobTypes.observeAvailable().first().isEmpty())
        } finally {
            db.close()
        }
    }
}
