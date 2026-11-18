package com.phms.app

import com.phms.app.data.LoginAccount
import com.phms.app.data.LoginStore
import com.phms.app.data.RecoveryAccount
import com.phms.app.data.RecoveryAttempts
import com.phms.app.data.RecoveryStore
import com.phms.app.security.CredentialHash
import com.phms.app.security.PasswordHasher
import com.phms.app.session.SessionManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryServiceTest {
    private val birthCityQuestion = "What is your birth city?"
    private val store = TestStore()
    private var now = 1_000L
    private val service = RecoveryService(store) { now }
    private val session = SessionManager()
    private val login = LoginService(store, session)

    @Test
    fun selectedQuestionMustMatchStoredQuestionAndIncompleteInputDoesNotCount() = runBlocking {
        assertTrue(birthCityQuestion in securityQuestions)
        assertEquals(
            RecoveryService.Verification.Incomplete,
            service.verify("avery001", "avery@example.test", "", "cedar")
        )
        assertEquals(RecoveryAttempts(), store.recoveryAttempts)
        assertEquals(
            RecoveryService.Verification.Mismatch,
            service.verify("avery001", "avery@example.test", "What is your favorite pet?", "cedar")
        )
        assertEquals(1, store.recoveryAttempts.failures)
        assertEquals(
            RecoveryService.Verification.Mismatch,
            service.verify("avery001", "wrong@example.test", "What is your favorite pet?", "wrong")
        )
        assertEquals(2, store.recoveryAttempts.failures)
        assertTrue(
            service.verify("avery001", "avery@example.test", birthCityQuestion, "cedar")
                is RecoveryService.Verification.Verified
        )
    }

    @Test
    fun successfulResetClearsBothCountersAndOnlyNewPasswordWorks() = runBlocking {
        store.loginFailures = 3
        assertEquals(RecoveryService.Verification.Mismatch, service.verify("Avery001", "wrong@example.test", birthCityQuestion, "Cedar"))
        assertEquals(1, store.recoveryAttempts.failures)
        val identity = service.verify(" AVERY001 ", " AVERY@example.test ", birthCityQuestion, " CEDAR ") as RecoveryService.Verification.Verified
        assertEquals(1, store.recoveryAttempts.failures)
        assertEquals(3, store.loginFailures)
        assertTrue(service.reset(identity, " NewHealth2! ", " NewHealth2! "))
        assertEquals(RecoveryAttempts(), store.recoveryAttempts)
        assertEquals(0, store.loginFailures)
        assertNull(session.currentUserId.value)
        assertEquals(LoginResult.Rejected(1), login.submit("avery001", "OldHealth1!"))
        assertEquals(LoginResult.SignedIn, login.submit("avery@example.test", " NewHealth2! "))
        assertEquals(0, store.loginFailures)
    }

    @Test
    fun thirdFailureLocksAcrossServiceRestartUntilExactExpiry() = runBlocking {
        assertEquals(RecoveryService.Verification.Mismatch, service.verify("avery001", "wrong@example.test", birthCityQuestion, "cedar"))
        assertEquals(RecoveryService.Verification.Mismatch, service.verify(" AVERY001 ", "avery@example.test", birthCityQuestion, "wrong"))
        assertEquals(RecoveryService.Verification.Mismatch, service.verify("Avery001", "avery@example.test", birthCityQuestion, "wrong"))
        val until = now + 900_000L
        assertEquals(RecoveryAttempts(3, until), store.recoveryAttempts)
        val reopened = RecoveryService(store) { now }
        now = until - 1
        assertEquals(RecoveryService.Verification.Locked, reopened.verify("avery001", "avery@example.test", birthCityQuestion, "cedar"))
        assertEquals(until, store.recoveryAttempts.lockedUntil)
        // The recovery lock does not lock ordinary sign-in.
        assertEquals(LoginResult.SignedIn, login.submit("avery001", "OldHealth1!"))
        session.logout()
        now = until
        assertEquals(RecoveryService.Verification.Mismatch, reopened.verify("avery001", "avery@example.test", birthCityQuestion, "wrong"))
        assertEquals(RecoveryAttempts(1), store.recoveryAttempts)
        assertTrue(reopened.verify("avery001", "avery@example.test", birthCityQuestion, "cedar") is RecoveryService.Verification.Verified)
    }

    @Test
    fun unknownIdCannotVerifyAndDoesNotChangeRegisteredCounters() = runBlocking {
        repeat(3) { assertEquals(RecoveryService.Verification.Mismatch, service.verify(" UNKNOWN ", "avery@example.test", birthCityQuestion, "cedar")) }
        assertEquals(RecoveryService.Verification.Locked, service.verify("unknown", "avery@example.test", birthCityQuestion, "cedar"))
        assertEquals(RecoveryAttempts(), store.recoveryAttempts)
        assertEquals(0, store.loginFailures)
    }

    @Test
    fun cancelInvalidReplacementAndSaveFailurePreserveOriginalCredentialsAndCounters() = runBlocking {
        store.loginFailures = 2
        assertEquals(RecoveryService.Verification.Mismatch, service.verify("avery001", "avery@example.test", birthCityQuestion, "wrong"))
        assertTrue(service.verify("avery001", "avery@example.test", birthCityQuestion, "cedar") is RecoveryService.Verification.Verified)
        // Cancel discards verification without calling reset.
        assertEquals(0, store.replacementCalls)
        val identity = service.verify("avery001", "avery@example.test", birthCityQuestion, "cedar") as RecoveryService.Verification.Verified
        assertFalse(service.reset(identity, "too weak", "too weak"))
        assertFalse(service.reset(identity, "NewHealth2!", "Different3!"))
        assertEquals(0, store.replacementCalls)
        store.saveAllowed = false
        assertFalse(service.reset(identity, "NewHealth2!", "NewHealth2!"))
        assertEquals(1, store.replacementCalls)
        assertEquals(2, store.loginFailures)
        assertEquals(RecoveryAttempts(1), store.recoveryAttempts)
        assertTrue(PasswordHasher.verify("OldHealth1!", store.password))
        assertFalse(PasswordHasher.verify("NewHealth2!", store.password))
    }

    private inner class TestStore : RecoveryStore, LoginStore {
        private val answer = PasswordHasher.hash("cedar")
        var password = PasswordHasher.hash("OldHealth1!")
        var recoveryAttempts = RecoveryAttempts()
        var loginFailures = 0
        var saveAllowed = true
        var replacementCalls = 0

        override suspend fun findByLoginId(key: String): RecoveryAccount? =
            if (key == "avery001") RecoveryAccount(
                9, "avery@example.test", birthCityQuestion, answer, password, recoveryAttempts
            ) else null

        override suspend fun recordFailure(id: Long, now: Long) {
            recoveryAttempts = recoveryAttempts.afterFailure(now)
        }

        override suspend fun replacePassword(
            id: Long, previous: CredentialHash, replacement: CredentialHash, now: Long
        ): Boolean {
            replacementCalls++
            if (!saveAllowed || previous !== password || recoveryAttempts.isLocked(now)) return false
            password = replacement
            recoveryAttempts = RecoveryAttempts()
            loginFailures = 0
            return true
        }

        override suspend fun findAccounts(key: String): List<LoginAccount> =
            if (key == "avery001" || key == "avery@example.test") {
                listOf(LoginAccount(9L, password.hash, password.salt, loginFailures))
            } else emptyList()

        override suspend fun recordFailure(accountId: Long): Int = ++loginFailures
        override suspend fun restartOperation(accountId: Long): Boolean = false
        override suspend fun recordSuccess(account: LoginAccount, loggedInAt: Long): Boolean {
            loginFailures = 0
            return true
        }
    }
}
