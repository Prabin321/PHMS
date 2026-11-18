package com.phms.app.data

import androidx.room.withTransaction
import java.util.Locale

internal fun normalizeAccountIdentifier(value: String): String =
    value.trim().lowercase(Locale.ROOT)

internal data class LoginAccount(
    val id: Long,
    val passwordHash: ByteArray,
    val passwordSalt: ByteArray,
    val failedLoginCount: Int
)

internal interface LoginStore {
    suspend fun findAccounts(key: String): List<LoginAccount>
    suspend fun recordFailure(accountId: Long): Int
    suspend fun restartOperation(accountId: Long): Boolean
    suspend fun recordSuccess(account: LoginAccount, loggedInAt: Long): Boolean
}

internal class RoomLoginStore(private val database: PhmsDatabase) : LoginStore {
    private val users = database.userDao()

    override suspend fun findAccounts(key: String): List<LoginAccount> = users.findLoginAccounts(key)

    override suspend fun recordFailure(accountId: Long): Int = database.withTransaction {
        users.incrementLoginFailures(accountId)
        users.findById(accountId)?.failedLoginCount ?: 0
    }

    override suspend fun restartOperation(accountId: Long): Boolean =
        users.restartLoginOperation(accountId) == 1

    override suspend fun recordSuccess(account: LoginAccount, loggedInAt: Long): Boolean =
        database.withTransaction {
            if (users.resetLoginFailures(account.id, account.passwordHash, account.passwordSalt) != 1) {
                false
            } else {
                database.loginLogDao().insert(LoginLogEntity(userId = account.id, loggedInAt = loggedInAt))
                true
            }
        }
}
