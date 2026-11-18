package com.phms.app

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.DoctorRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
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
                DoctorRepository(database.doctorDao(), owner.accountId).add("Dr. Morgan", "", "morgan@example.test")
                owner.accountId to other.accountId
            } finally {
                database.close()
            }

            val reopened = open()
            try {
                val dao = reopened.doctorDao()
                val saved = DoctorRepository(dao, ownerId).observeDoctors().first().single()
                assertEquals("Dr. Morgan", saved.name)
                assertEquals("morgan@example.test", saved.email)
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
        "555-0100", "Health1!", "What is your birth city?", "Cedar"
    )
}
