package com.phms.app

import com.phms.app.data.LoginStore
import com.phms.app.data.normalizeAccountIdentifier
import com.phms.app.security.CredentialHash
import com.phms.app.security.PasswordHasher
import com.phms.app.session.SessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface LoginResult {
    data object SignedIn : LoginResult
    data class Rejected(val failedAttempts: Int) : LoginResult
    data object Restarted : LoginResult
    data object RecoveryRequired : LoginResult
    data object Unavailable : LoginResult
}

internal val LoginResult?.loginOperationEnded: Boolean
    get() = this == LoginResult.RecoveryRequired || (this is LoginResult.Rejected && failedAttempts >= 3)

internal class LoginService(
    private val store: LoginStore,
    private val session: SessionManager,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private val operations = Mutex()
    private val unknownFailures = mutableMapOf<String, Int>()
    private val dummyCredential = CredentialHash(ByteArray(32), ByteArray(16))

    suspend fun submit(identifier: String, password: String): LoginResult = operations.withLock {
        val key = normalizeAccountIdentifier(identifier)
        val account = store.findAccounts(key).singleOrNull()
        val failedAttempts = account?.failedLoginCount ?: unknownFailures.getOrDefault(key, 0)
        if (failedAttempts >= 3) return@withLock LoginResult.RecoveryRequired

        val credential = account?.let { CredentialHash(it.passwordHash, it.passwordSalt) } ?: dummyCredential
        val matches = withContext(Dispatchers.Default) { PasswordHasher.verify(password, credential) }

        if (account != null && matches) {
            if (!store.recordSuccess(account, nowMillis())) return@withLock LoginResult.Unavailable
            session.login(account.id)
            return@withLock LoginResult.SignedIn
        }

        val count = if (account != null) {
            store.recordFailure(account.id)
        } else {
            (failedAttempts + 1).also { unknownFailures[key] = it }
        }
        LoginResult.Rejected(count)
    }

    suspend fun restart(identifier: String): LoginResult = operations.withLock {
        val key = normalizeAccountIdentifier(identifier)
        val account = store.findAccounts(key).singleOrNull()
        val restarted = if (account != null) {
            store.restartOperation(account.id)
        } else if (unknownFailures.getOrDefault(key, 0) >= 3) {
            unknownFailures.remove(key)
            true
        } else {
            false
        }
        if (restarted) LoginResult.Restarted else LoginResult.Unavailable
    }
}
