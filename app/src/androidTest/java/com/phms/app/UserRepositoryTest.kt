package com.phms.app

import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserDao
import com.phms.app.data.UserEntity
import com.phms.app.data.UserRepository
import com.phms.app.security.CredentialHash
import com.phms.app.security.PasswordHasher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UserRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: PhmsDatabase
    private val databaseName = "registration-test.db"

    @Before
    fun setUp() {
        context.deleteDatabase(databaseName)
        database = openDatabase()
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun accountSurvivesReopeningWithDisplayValuesAndProtectedCredentials() = runBlocking {
        val repository = UserRepository(database.userDao())
        val result = repository.register(input()) as RegistrationResult.Success
        val unitedStates = repository.register(
            input(id = "UsAvery001", email = "us@example.test", region = "US",
                dialingCode = "+1", phone = "+1 (254) 625-5368 ext. 42")
        ) as RegistrationResult.Success
        database.close()
        database = openDatabase()

        val account = checkNotNull(database.userDao().findById(result.accountId))
        assertEquals("Avery001", account.loginId)
        assertEquals("Avery@Example.test", account.email)
        assertEquals("NP", account.phoneRegion)
        assertEquals("+977", account.phoneDialingCode)
        assertEquals("+9779841234567", account.phoneText)
        val usAccount = checkNotNull(database.userDao().findById(unitedStates.accountId))
        assertEquals("US", usAccount.phoneRegion)
        assertEquals("+12546255368", usAccount.phoneText)
        assertEquals("42", usAccount.phoneExtension)
        val password = CredentialHash(account.passwordHash, account.passwordSalt)
        val answer = CredentialHash(account.securityAnswerHash, account.securityAnswerSalt)
        assertTrue(PasswordHasher.verify(" Health1! ", password))
        assertFalse(PasswordHasher.verify("Health1!", password))
        assertTrue(PasswordHasher.verify("cedar", answer))
        assertFalse(account.passwordSalt.contentEquals(account.securityAnswerSalt))
    }

    @Test
    fun rejectsCaseVariantsOfEitherLookupKeyIndependently() = runBlocking {
        val repository = UserRepository(database.userDao())
        assertTrue(repository.register(input()) is RegistrationResult.Success)
        assertEquals(
            RegistrationResult.DuplicateAccount,
            repository.register(input(id = "aVERY001", email = "different@example.test"))
        )
        assertEquals(
            RegistrationResult.DuplicateAccount,
            repository.register(input(id = "Avery002", email = "AVERY@EXAMPLE.TEST"))
        )
        assertNull(database.userDao().findById(2))
    }

    @Test
    fun storageFailureReturnsSaveFailedAndLeavesNoAccount() = runBlocking {
        val realDao = database.userDao()
        val failingDao = object : UserDao by realDao {
            override suspend fun insert(user: UserEntity): Long = throw SQLiteFullException()
        }
        assertEquals(RegistrationResult.SaveFailed, UserRepository(failingDao).register(input()))
        assertNull(realDao.findById(1))
    }

    @Test
    fun invalidInputIsDistinguishedFromStorageFailure() = runBlocking {
        val dao = database.userDao()
        assertEquals(RegistrationResult.InvalidInput, UserRepository(dao).register(input(id = "Avery01")))
        assertNull(dao.findById(1))
    }

    private fun openDatabase(): PhmsDatabase =
        Room.databaseBuilder(context, PhmsDatabase::class.java, databaseName).build()

    private fun input(
        id: String = " Avery001 ",
        email: String = " Avery@Example.test ",
        region: String = "NP",
        dialingCode: String = "+977",
        phone: String = " 9841234567 "
    ) = RegistrationInput(
        "Avery", "Morgan", id, email, region, dialingCode, phone, " Health1! ", "Birth city?", " Cedar "
    )
}
