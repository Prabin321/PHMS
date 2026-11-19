package com.phms.app

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomLoginStore
import com.phms.app.security.PasswordHasher
import com.phms.app.session.SessionManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoginPersistenceTest {
    @Test
    fun migratesVersionOneAndPersistsFailuresAndSuccessfulLoginLog() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "login-migration-test.db"
        context.deleteDatabase(name)
        try {
            val password = PasswordHasher.hash(" Health1! ")
            val answer = PasswordHasher.hash("cedar")
            context.openOrCreateDatabase(name, 0, null).use { old ->
                old.execSQL("""
                    CREATE TABLE users (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        firstName TEXT NOT NULL, lastName TEXT NOT NULL,
                        loginId TEXT NOT NULL, loginIdKey TEXT NOT NULL,
                        email TEXT NOT NULL, emailKey TEXT NOT NULL,
                        phoneRegion TEXT NOT NULL, phoneDialingCode TEXT NOT NULL, phoneText TEXT NOT NULL,
                        passwordHash BLOB NOT NULL, passwordSalt BLOB NOT NULL,
                        securityQuestion TEXT NOT NULL, securityAnswerHash BLOB NOT NULL,
                        securityAnswerSalt BLOB NOT NULL
                    )
                """.trimIndent())
                old.execSQL("CREATE UNIQUE INDEX index_users_loginIdKey ON users(loginIdKey)")
                old.execSQL("CREATE UNIQUE INDEX index_users_emailKey ON users(emailKey)")
                old.execSQL(
                    "INSERT INTO users VALUES (7, 'Avery', 'Morgan', 'Avery001', 'avery001', " +
                        "'Avery@Example.test', 'avery@example.test', 'NP', '+977', '01-234567', " +
                        "?, ?, 'Birth city?', ?, ?)",
                    arrayOf(password.hash, password.salt, answer.hash, answer.salt)
                )
                old.version = 1
            }
            fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, name)
                .addMigrations(
                    PhmsDatabase.MIGRATION_1_2, PhmsDatabase.MIGRATION_2_3, PhmsDatabase.MIGRATION_3_4,
                    PhmsDatabase.MIGRATION_4_5, PhmsDatabase.MIGRATION_5_6, PhmsDatabase.MIGRATION_6_7
                ).build()

            val migrated = open()
            try {
                val session = SessionManager()
                val login = LoginService(RoomLoginStore(migrated), session)
                assertEquals(LoginResult.Rejected(1), login.submit(" AVERY001 ", "wrong"))
                assertEquals(LoginResult.Rejected(2), login.submit("avery@example.test", "wrong"))
                assertEquals(LoginResult.Rejected(3), login.submit("avery001", "wrong"))
                assertNull(session.currentUserId.value)
                assertNull(migrated.loginLogDao().latestForUser(7L))
            } finally {
                migrated.close()
            }
            val reopened = open()
            try {
                assertEquals(3, reopened.userDao().findById(7L)?.failedLoginCount)
                val session = SessionManager()
                val login = LoginService(RoomLoginStore(reopened), session) { 1700000000000L }
                assertEquals(LoginResult.RecoveryRequired, login.submit("aVERY@Example.test", " Health1! "))
                assertEquals(LoginResult.Restarted, login.restart("aVERY@Example.test"))
                assertNull(session.currentUserId.value)
                assertNull(reopened.loginLogDao().latestForUser(7L))
                assertEquals(LoginResult.Rejected(1), login.submit("AVERY001", "wrong"))
                assertEquals(LoginResult.SignedIn, login.submit("aVERY@Example.test", " Health1! "))
                assertEquals(7L, session.currentUserId.value)
                assertEquals(0, reopened.userDao().findById(7L)?.failedLoginCount)
                assertEquals(1700000000000L, reopened.loginLogDao().latestForUser(7L)?.loggedInAt)
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }
}
