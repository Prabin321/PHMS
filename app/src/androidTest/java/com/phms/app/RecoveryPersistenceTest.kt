package com.phms.app

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.RoomRecoveryStore
import com.phms.app.data.UserRepository
import com.phms.app.security.CredentialHash
import com.phms.app.security.PasswordHasher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RecoveryPersistenceTest {
    @Test
    fun lockSurvivesReopenAndFailedUpdatePreservesCredentialsAndCounters() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "recovery-persistence-test.db"
        context.deleteDatabase(name)
        fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, name).build()
        val birthCityQuestion = "What is your birth city?"
        var now = 10_000L
        try {
            val database = open()
            val id = try {
                val registered = UserRepository(database.userDao()).register(
                    RegistrationInput(
                        "Avery", "Morgan", "Avery001", "avery@example.test", "US", "+1",
                        "202-555-0101", "OldHealth1!", birthCityQuestion, "Cedar"
                    )
                ) as RegistrationResult.Success
                database.userDao().incrementLoginFailures(registered.accountId)
                val recovery = RecoveryService(RoomRecoveryStore(database)) { now }
                repeat(3) { assertEquals(RecoveryService.Verification.Mismatch, recovery.verify("Avery001", "avery@example.test", birthCityQuestion, "wrong")) }
                registered.accountId
            } finally {
                database.close()
            }

            val reopened = open()
            try {
                val users = reopened.userDao()
                val recovery = RecoveryService(RoomRecoveryStore(reopened)) { now }
                val locked = checkNotNull(users.findById(id))
                assertEquals(birthCityQuestion, locked.securityQuestion)
                assertEquals(3, locked.failedResetCount)
                assertEquals(now + 900_000L, locked.resetLockedUntil)
                now = locked.resetLockedUntil - 1
                assertEquals(RecoveryService.Verification.Locked, recovery.verify("Avery001", "avery@example.test", birthCityQuestion, "cedar"))
                now += 1
                val verified = recovery.verify("Avery001", "avery@example.test", birthCityQuestion, "cedar") as RecoveryService.Verification.Verified
                reopened.openHelper.writableDatabase.execSQL("""
                    CREATE TRIGGER reject_password_update BEFORE UPDATE OF passwordHash ON users
                    BEGIN SELECT RAISE(ABORT, 'simulated storage failure'); END
                """.trimIndent())
                try {
                    recovery.reset(verified, "NewHealth2!", "NewHealth2!")
                    fail("Expected the test trigger to reject the update")
                } catch (_: SQLiteException) {
                    val unchanged = checkNotNull(users.findById(id))
                    assertEquals(1, unchanged.failedLoginCount)
                    assertEquals(3, unchanged.failedResetCount)
                    assertEquals(locked.resetLockedUntil, unchanged.resetLockedUntil)
                    assertTrue(PasswordHasher.verify("OldHealth1!", CredentialHash(unchanged.passwordHash, unchanged.passwordSalt)))
                }

                reopened.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_password_update")
                assertTrue(recovery.reset(verified, "NewHealth2!", "NewHealth2!"))
                val changed = checkNotNull(users.findById(id))
                assertEquals(0, changed.failedLoginCount)
                assertEquals(0, changed.failedResetCount)
                assertEquals(0L, changed.resetLockedUntil)
                val hash = CredentialHash(changed.passwordHash, changed.passwordSalt)
                assertFalse(PasswordHasher.verify("OldHealth1!", hash))
                assertTrue(PasswordHasher.verify("NewHealth2!", hash))
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }
}
