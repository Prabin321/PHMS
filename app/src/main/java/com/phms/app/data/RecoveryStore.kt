package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.security.CredentialHash

internal data class RecoveryAttempts(val failures: Int = 0, val lockedUntil: Long = 0) {
    fun isLocked(now: Long): Boolean = lockedUntil > now

    fun afterFailure(now: Long): RecoveryAttempts {
        if (isLocked(now)) return this
        val count = if (lockedUntil != 0L) 1 else failures + 1
        return if (count >= 3) RecoveryAttempts(3, now + 15 * 60 * 1000L)
        else RecoveryAttempts(count)
    }
}

internal data class RecoveryAccount(
    val id: Long,
    val emailKey: String,
    val question: String,
    val answer: CredentialHash,
    val password: CredentialHash,
    val attempts: RecoveryAttempts
)

internal interface RecoveryStore {
    suspend fun findByLoginId(key: String): RecoveryAccount?
    suspend fun recordFailure(id: Long, now: Long)
    suspend fun replacePassword(
        id: Long, previous: CredentialHash, replacement: CredentialHash, now: Long
    ): Boolean
}

internal class RoomRecoveryStore(private val database: PhmsDatabase) : RecoveryStore {
    private val users = database.userDao()

    override suspend fun findByLoginId(key: String): RecoveryAccount? =
        users.findRecoveryAccount(key)?.let { account ->
            RecoveryAccount(
                account.id, account.emailKey, account.securityQuestion,
                CredentialHash(account.securityAnswerHash, account.securityAnswerSalt),
                CredentialHash(account.passwordHash, account.passwordSalt),
                RecoveryAttempts(account.failedResetCount, account.resetLockedUntil)
            )
        }

    override suspend fun recordFailure(id: Long, now: Long) {
        database.withTransaction {
            val account = users.findById(id) ?: return@withTransaction
            val current = RecoveryAttempts(account.failedResetCount, account.resetLockedUntil)
            val next = current.afterFailure(now)
            if (current != next) users.updateRecoveryFailures(id, next.failures, next.lockedUntil)
        }
    }

    override suspend fun replacePassword(
        id: Long, previous: CredentialHash, replacement: CredentialHash, now: Long
    ): Boolean = users.replaceRecoveredPassword(
        id, previous.hash, previous.salt, replacement.hash, replacement.salt, now
    ) == 1
}
