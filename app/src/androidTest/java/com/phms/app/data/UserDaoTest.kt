package com.phms.app.data

import android.database.sqlite.SQLiteConstraintException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.data.entity.LoginLogEntity
import com.phms.app.data.entity.UserEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Room tests for `users` and `login_logs` (REG-001 to REG-003 data layer). */
@RunWith(AndroidJUnit4::class)
class UserDaoTest {

    private lateinit var db: AppDatabase
    private val users get() = db.userDao()
    private val logs get() = db.loginLogDao()

    @Before
    fun setUp() {
        db = newInMemoryDatabase()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun insertedUserIsReadBackWithDefaults() = runBlocking<Unit> {
        val id = users.insert(testUser("alice1234"))

        val saved = users.getById(id)
        assertNotNull(saved)
        assertEquals("alice1234", saved!!.loginId)
        assertEquals(0, saved.failedLoginCount)
        assertEquals(0, saved.failedResetCount)
        assertEquals(0L, saved.resetLockedUntil)
        assertNull(saved.age) // nullable at DB level only; REG-001 still requires it
        assertEquals(saved, users.observeById(id).first())
    }

    // REG-001 "duplicate registration is not allowed"
    @Test
    fun duplicateLoginIdIsRejected() = runBlocking<Unit> {
        users.insert(testUser("alice1234", email = "a@example.com"))
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { users.insert(testUser("alice1234", email = "other@example.com")) }
        }
    }

    @Test
    fun duplicateLoginIdDifferingOnlyByCaseIsRejected() = runBlocking<Unit> {
        users.insert(testUser("alice1234", email = "a@example.com"))
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { users.insert(testUser("ALICE1234", email = "other@example.com")) }
        }
    }

    @Test
    fun duplicateEmailDifferingOnlyByCaseIsRejected() = runBlocking<Unit> {
        users.insert(testUser("alice1234", email = "alice@example.com"))
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { users.insert(testUser("bobby5678", email = "Alice@Example.COM")) }
        }
    }

    /** NOCASE unique indexes reject case-only duplicates even if a writer skips normalization. */
    @Test
    fun databaseRejectsCaseOnlyDuplicatesWrittenWithRawSql() = runBlocking<Unit> {
        users.insert(testUser("alice1234", email = "alice@example.com"))
        val sql = db.openHelper.writableDatabase
        val insert = "INSERT INTO users (loginId, firstName, lastName, email, phone, passwordHash, " +
            "passwordSalt, securityQuestion, securityAnswerHash, securityAnswerSalt, createdAt) " +
            "VALUES (?, 'X', 'Y', ?, '8175550100', 'h', 's', 'q', 'ah', 'as', 0)"
        assertThrows(SQLiteConstraintException::class.java) {
            sql.execSQL(insert, arrayOf("ALICE1234", "fresh@example.com"))
        }
        assertThrows(SQLiteConstraintException::class.java) {
            sql.execSQL(insert, arrayOf("fresh12345", "ALICE@EXAMPLE.COM"))
        }
    }

    // REG-002: login by User ID or e-mail, case-insensitive
    @Test
    fun findByLoginIdOrEmailMatchesEitherIgnoringCase() = runBlocking<Unit> {
        val id = users.insert(testUser("alice1234", email = "alice@example.com"))
        users.insert(testUser("bobby5678"))

        assertEquals(id, users.findByLoginIdOrEmail("alice1234")?.id)
        assertEquals(id, users.findByLoginIdOrEmail("ALICE1234")?.id)
        assertEquals(id, users.findByLoginIdOrEmail("Alice@Example.com")?.id)
        assertNull(users.findByLoginIdOrEmail("nobody999"))
    }

    // REG-003: both User ID and e-mail must belong to the same user
    @Test
    fun findByLoginIdAndEmailRequiresBothToMatchSameUser() = runBlocking<Unit> {
        val aliceId = users.insert(testUser("alice1234", email = "alice@example.com"))
        users.insert(testUser("bobby5678", email = "bob@example.com"))

        assertEquals(aliceId, users.findByLoginIdAndEmail("alice1234", "alice@example.com")?.id)
        assertNull(users.findByLoginIdAndEmail("alice1234", "bob@example.com"))
    }

    @Test
    fun takenChecksIgnoreCase() = runBlocking<Unit> {
        users.insert(testUser("alice1234", email = "alice@example.com"))
        assertTrue(users.isLoginIdTaken("Alice1234"))
        assertTrue(users.isEmailTaken("ALICE@example.com"))
        assertFalse(users.isLoginIdTaken("bobby5678"))
        assertFalse(users.isEmailTaken("bob@example.com"))
    }

    @Test
    fun counterAndPasswordUpdatesOnlyAffectTargetUser() = runBlocking<Unit> {
        val a = users.insert(testUser("alice1234"))
        val b = users.insert(testUser("bobby5678"))

        assertEquals(1, users.incrementFailedLoginCount(a))
        users.incrementFailedLoginCount(a)
        users.incrementFailedResetCount(a)
        users.setResetLockedUntil(a, 99_000L)
        users.updatePassword(a, "new-hash", "new-salt")

        val alice = users.getById(a)!!
        assertEquals(2, alice.failedLoginCount)
        assertEquals(1, alice.failedResetCount)
        assertEquals(99_000L, alice.resetLockedUntil)
        assertEquals("new-hash", alice.passwordHash)
        assertEquals(testUser("bobby5678").copy(id = b), users.getById(b))

        users.resetFailedLoginCount(a)
        users.clearResetState(a)
        val reset = users.getById(a)!!
        assertEquals(0, reset.failedLoginCount)
        assertEquals(0, reset.failedResetCount)
        assertEquals(0L, reset.resetLockedUntil)
    }

    @Test
    fun updatesOnMissingUserChangeNothing() = runBlocking<Unit> {
        assertEquals(0, users.incrementFailedLoginCount(404L))
        assertEquals(0, users.updatePassword(404L, "h", "s"))
        assertEquals(0, users.deleteById(404L))
    }

    // REG-002 post-condition: log date/time of login
    @Test
    fun loginLogsAreScopedToUserNewestFirst() = runBlocking<Unit> {
        val a = users.insert(testUser("alice1234"))
        val b = users.insert(testUser("bobby5678"))
        logs.insert(LoginLogEntity(userId = a, loggedInAt = 10L))
        logs.insert(LoginLogEntity(userId = a, loggedInAt = 30L))
        logs.insert(LoginLogEntity(userId = b, loggedInAt = 20L))

        assertEquals(listOf(30L, 10L), logs.observeForUser(a).first().map { it.loggedInAt })
        assertEquals(30L, logs.getLatestForUser(a)?.loggedInAt)
        assertEquals(listOf(20L), logs.observeForUser(b).first().map { it.loggedInAt })
    }

    @Test
    fun loginLogForMissingUserViolatesForeignKey() {
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { logs.insert(LoginLogEntity(userId = 404L, loggedInAt = 1L)) }
        }
    }

    @Test
    fun normalizationHelpersProduceStoredForm() {
        assertEquals("alice1234", UserEntity.normalizeLoginId("  ALICE1234 "))
        assertEquals("alice@example.com", UserEntity.normalizeEmail(" Alice@Example.COM"))
    }
}
