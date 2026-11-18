package com.phms.app

import com.phms.app.data.RecoveryAttempts
import com.phms.app.data.RecoveryStore
import com.phms.app.data.normalizeAccountIdentifier
import com.phms.app.security.CredentialHash
import com.phms.app.security.PasswordHasher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class RecoveryService(
    private val store: RecoveryStore,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    sealed interface Verification {
        class Verified(val accountId: Long, val previousPassword: CredentialHash) : Verification
        data object Incomplete : Verification
        data object Mismatch : Verification
        data object Locked : Verification
    }

    private val operations = Mutex()
    private val unknownAttempts = mutableMapOf<String, RecoveryAttempts>()
    private val dummyAnswer = CredentialHash(ByteArray(32), ByteArray(16))

    suspend fun verify(userId: String, email: String, question: String, answer: String): Verification =
        operations.withLock {
            if (userId.isBlank() || email.isBlank() || question.isBlank() || answer.isBlank()) {
                return@withLock Verification.Incomplete
            }
            val key = normalizeAccountIdentifier(userId)
            val account = store.findByLoginId(key)
            val attempts = account?.attempts ?: unknownAttempts.getOrDefault(key, RecoveryAttempts())
            val now = nowMillis()
            if (attempts.isLocked(now)) return@withLock Verification.Locked

            val matchedEmail = account?.emailKey == normalizeAccountIdentifier(email)
            val matchedQuestion = question in securityQuestions && account?.question == question
            val credential = account?.answer?.takeIf { matchedEmail && matchedQuestion } ?: dummyAnswer
            val matches = withContext(Dispatchers.Default) {
                PasswordHasher.verify(normalizeAccountIdentifier(answer), credential)
            }

            if (account != null && matchedEmail && matchedQuestion && matches) {
                Verification.Verified(account.id, account.password)
            } else {
                if (account != null) store.recordFailure(account.id, now)
                else unknownAttempts[key] = attempts.afterFailure(now)
                Verification.Mismatch
            }
        }

    suspend fun reset(identity: Verification.Verified, password: String, confirmation: String): Boolean =
        operations.withLock {
            if (registrationPasswordError(password) != null || password != confirmation) {
                return@withLock false
            }
            val replacement = withContext(Dispatchers.Default) { PasswordHasher.hash(password) }
            store.replacePassword(identity.accountId, identity.previousPassword, replacement, nowMillis())
        }
}
