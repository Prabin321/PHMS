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
    internal class VerifiedIdentity internal constructor(
        val accountId: Long,
        val previousPassword: CredentialHash
    )

    private val operations = Mutex()
    private val unknownAttempts = mutableMapOf<String, RecoveryAttempts>()
    private val dummyAnswer = CredentialHash(ByteArray(32), ByteArray(16))

    // Unmatched credentials still receive a challenge and generic failure on Submit.
    suspend fun question(userId: String, email: String): String {
        val key = normalizeAccountIdentifier(userId)
        val account = store.findByLoginId(key)
        return account?.takeIf { it.emailKey == normalizeAccountIdentifier(email) }?.question
            ?: securityQuestions[Math.floorMod(key.hashCode(), securityQuestions.size)]
    }

    suspend fun verify(userId: String, email: String, answer: String): VerifiedIdentity? =
        operations.withLock {
            if (userId.isBlank() || email.isBlank() || answer.isBlank()) return@withLock null
            val key = normalizeAccountIdentifier(userId)
            val account = store.findByLoginId(key)
            val attempts = account?.attempts ?: unknownAttempts.getOrDefault(key, RecoveryAttempts())
            val now = nowMillis()
            if (attempts.isLocked(now)) return@withLock null

            val matchedEmail = account?.emailKey == normalizeAccountIdentifier(email)
            val credential = if (matchedEmail) account?.answer ?: dummyAnswer else dummyAnswer
            val matches = withContext(Dispatchers.Default) {
                PasswordHasher.verify(normalizeAccountIdentifier(answer), credential)
            }

            if (account != null && matchedEmail && matches) {
                VerifiedIdentity(account.id, account.password)
            } else {
                if (account != null) store.recordFailure(account.id, now)
                else unknownAttempts[key] = attempts.afterFailure(now)
                null
            }
        }

    suspend fun reset(identity: VerifiedIdentity, password: String, confirmation: String): Boolean =
        operations.withLock {
            if (registrationPasswordError(password) != null || password != confirmation) {
                return@withLock false
            }
            val replacement = withContext(Dispatchers.Default) { PasswordHasher.hash(password) }
            store.replacePassword(identity.accountId, identity.previousPassword, replacement, nowMillis())
        }
}
