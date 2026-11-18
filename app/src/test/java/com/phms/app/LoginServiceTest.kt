package com.phms.app

import com.phms.app.data.LoginAccount
import com.phms.app.data.LoginStore
import com.phms.app.security.PasswordHasher
import com.phms.app.session.SessionManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoginServiceTest {
    private val session = SessionManager()
    private val store = TestStore()
    private val login = LoginService(store, session) { 1234L }

    @Test
    fun signsInByUserIdAndEmailWithExactPassword() = runBlocking {
        assertEquals(LoginResult.SignedIn, login.submit("  AVERY001  ", " Health1! "))
        assertEquals(9L, session.currentUserId.value)
        session.logout()
        assertEquals(LoginResult.SignedIn, login.submit(" aVERY@EXAMPLE.TEST ", " Health1! "))
        assertEquals(listOf(9L to 1234L, 9L to 1234L), store.logs)
    }

    @Test
    fun successfulLoginResetsFailuresAndCreatesSession() = runBlocking {
        assertEquals(LoginResult.Rejected(1), login.submit("Avery001", "Health1!"))
        assertNull(session.currentUserId.value)
        assertEquals(LoginResult.Rejected(2), login.submit("avery@example.test", "wrong"))
        assertEquals(LoginResult.SignedIn, login.submit("avery@example.test", " Health1! "))
        assertEquals(0, store.failedAttempts)
        assertEquals(9L, session.currentUserId.value)
    }

    @Test
    fun registeredAttemptsAreSharedAcrossAliasesAndServiceRecreation() = runBlocking {
        assertEquals(LoginResult.Rejected(1), login.submit("Avery001", "wrong"))
        assertEquals(LoginResult.Rejected(2), login.submit("avery@example.test", "wrong"))
        val reopened = LoginService(store, session)
        assertEquals(LoginResult.RecoveryRequired, reopened.submit("AVERY001", "wrong"))
        assertEquals(3, store.failedAttempts)
        assertEquals(emptyList<Pair<Long, Long>>(), store.logs)
        assertNull(session.currentUserId.value)
        assertEquals(LoginResult.RecoveryRequired, reopened.submit("avery@example.test", " Health1! "))
        assertEquals(LoginResult.Restarted, reopened.restart("avery@example.test"))
        assertEquals(0, store.failedAttempts)
        assertNull(session.currentUserId.value)
        assertEquals(LoginResult.Rejected(1), reopened.submit("Avery001", "wrong"))
        assertEquals(LoginResult.SignedIn, reopened.submit("avery@example.test", " Health1! "))
        assertEquals(0, store.failedAttempts)
    }

    @Test
    fun unknownIdentifierFailuresAreNormalizedAndNeverCreateSession() = runBlocking {
        assertEquals(LoginResult.Rejected(1), login.submit(" Unknown ", "wrong"))
        assertEquals(LoginResult.Rejected(2), login.submit("UNKNOWN", "wrong"))
        assertEquals(LoginResult.RecoveryRequired, login.submit("unknown", "wrong"))
        assertEquals(LoginResult.Rejected(1), login.submit("other", "wrong"))
        assertEquals(LoginResult.Rejected(1), LoginService(store, session).submit("unknown", "wrong"))
        assertEquals(LoginResult.Restarted, login.restart("UNKNOWN"))
        assertNull(session.currentUserId.value)
        assertEquals(LoginResult.Rejected(1), login.submit("unknown", "wrong"))
        assertEquals(0, store.failedAttempts)
        assertNull(session.currentUserId.value)
    }

    @Test
    fun noSessionWhenSuccessfulLoginCannotBeRecorded() = runBlocking {
        store.acceptSuccess = false
        assertEquals(LoginResult.Unavailable, login.submit("avery001", " Health1! "))
        assertNull(session.currentUserId.value)
    }

    private class TestStore : LoginStore {
        private val credential = PasswordHasher.hash(" Health1! ")
        var failedAttempts = 0
        var acceptSuccess = true
        val logs = mutableListOf<Pair<Long, Long>>()

        override suspend fun findAccounts(key: String): List<LoginAccount> =
            if (key == "avery001" || key == "avery@example.test") {
                listOf(LoginAccount(9L, credential.hash, credential.salt, failedAttempts))
            } else {
                emptyList()
            }

        override suspend fun recordFailure(accountId: Long): Int = ++failedAttempts

        override suspend fun restartOperation(accountId: Long): Boolean {
            if (failedAttempts < 3) return false
            failedAttempts = 0
            return true
        }

        override suspend fun recordSuccess(account: LoginAccount, loggedInAt: Long): Boolean {
            if (!acceptSuccess) return false
            failedAttempts = 0
            logs += account.id to loggedInAt
            return true
        }
    }
}
