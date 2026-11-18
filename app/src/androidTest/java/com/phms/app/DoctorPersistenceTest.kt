package com.phms.app

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.DoctorEntity
import com.phms.app.data.DoctorRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.data.phoneForDisplay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DoctorPersistenceTest {
    @Test
    fun savedDoctorSurvivesReopeningAndIsVisibleOnlyToTheOwner() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "doctor-persistence-test.db"
        context.deleteDatabase(name)
        fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, name).build()

        try {
            val database = open()
            val (ownerId, otherId) = try {
                val users = UserRepository(database.userDao())
                val owner = users.register(input("Avery001")) as RegistrationResult.Success
                val other = users.register(input("Blake001")) as RegistrationResult.Success
                val dao = database.doctorDao()
                val repository = DoctorRepository(dao, owner.accountId)
                repository.add("Dr. Morgan", "(202) 555-0101", "morgan@example.test", "US")
                repository.add("Dr. Sharma", "9841234567", "", "NP")
                dao.insert(
                    DoctorEntity(userId = owner.accountId, name = "Dr. Legacy", phone = "555-0102", email = null)
                )
                owner.accountId to other.accountId
            } finally {
                database.close()
            }

            val reopened = open()
            try {
                val dao = reopened.doctorDao()
                val records = DoctorRepository(dao, ownerId).observeDoctors().first().associateBy { it.name }
                val saved = records.getValue("Dr. Morgan")
                assertEquals("+12025550101", saved.phone)
                assertEquals("(202) 555-0101", saved.phoneForDisplay())
                assertEquals("US", saved.phoneRegion)
                assertEquals("+1", saved.phoneDialingCode)
                assertEquals("morgan@example.test", saved.email)
                val nepal = records.getValue("Dr. Sharma")
                assertEquals("+9779841234567", nepal.phone)
                assertEquals("984-1234567", nepal.phoneForDisplay())
                assertEquals("NP", nepal.phoneRegion)
                assertEquals("+977", nepal.phoneDialingCode)
                val legacy = records.getValue("Dr. Legacy")
                assertEquals("555-0102", legacy.phone)
                assertEquals("555-0102", legacy.phoneForDisplay())
                assertTrue(DoctorRepository(dao, otherId).observeDoctors().first().isEmpty())
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    private fun input(userId: String) = RegistrationInput(
        "Test", "Account", userId, "$userId@example.test", "US", "+1",
        "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
    )
}
