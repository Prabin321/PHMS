package com.phms.app

import android.app.Application
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.phms.app.security.CredentialHash
import com.phms.app.security.PasswordHasher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomLoginStore
import com.phms.app.session.SessionManager
import com.phms.app.session.SessionStamp
import java.security.GeneralSecurityException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class DeleteAccountResult { Deleted, WrongPassword, Unavailable }

internal class LoginViewModel(application: Application) : AndroidViewModel(application) {
    // Activity recreation reuses the ViewModel. The process owns the operation counters and session.
    private val loginService = service(application)
    val currentUserId = session.currentUserId
    val expiresAt = session.expiresAt

    fun sessionStamp(userId: Long): SessionStamp? = session.stampFor(userId)
    fun isCurrentSession(stamp: SessionStamp?): Boolean = session.isCurrent(stamp)
    /** See [com.phms.app.session.SessionManager.runIfCurrent]. */
    fun runIfCurrentSession(stamp: SessionStamp?, block: () -> Unit): Boolean = session.runIfCurrent(stamp, block)

    var loading by mutableStateOf(false)
        private set
    var result by mutableStateOf<LoginResult?>(null)
        private set
    var restartFailed by mutableStateOf(false)
        private set

    fun submit(identifier: String, password: String) {
        if (identifier.isBlank() || password.isEmpty() || result.loginOperationEnded) return
        runOperation { loginService.submit(identifier, password) }
    }

    fun restart(identifier: String) {
        if (result.loginOperationEnded && identifier.isNotBlank()) {
            runOperation(restarting = true) { loginService.restart(identifier) }
        }
    }

    private fun runOperation(restarting: Boolean = false, operation: suspend () -> LoginResult) {
        if (loading || currentUserId.value != null) return
        loading = true
        restartFailed = false
        if (!restarting) result = null
        viewModelScope.launch {
            try {
                val outcome = try {
                    operation()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: SQLiteException) {
                    LoginResult.Unavailable
                } catch (_: GeneralSecurityException) {
                    LoginResult.Unavailable
                } catch (_: IllegalStateException) {
                    LoginResult.Unavailable
                }
                if (restarting && outcome != LoginResult.Restarted) {
                    restartFailed = true
                } else {
                    result = outcome
                }
            } finally {
                loading = false
            }
        }
    }

    var deletingAccount by mutableStateOf(false)
        private set
    var deleteAccountResult by mutableStateOf<DeleteAccountResult?>(null)
        private set

    fun clearDeleteResult() {
        if (!deletingAccount) deleteAccountResult = null
    }

    // DM-007: verify the password before any write and delete the owner under one Room transaction.
    fun deleteAccount(password: String) {
        if (deletingAccount || password.isEmpty()) return
        val expectedUserId = currentUserId.value ?: return
        val stamp = session.stampFor(expectedUserId) ?: return
        deletingAccount = true
        deleteAccountResult = null
        viewModelScope.launch {
            try {
                val database = PhmsDatabase.get(getApplication())
                val account = database.userDao().findById(expectedUserId)
                val matches = if (account == null) false else withContext(Dispatchers.Default) {
                    PasswordHasher.verify(password, CredentialHash(account.passwordHash, account.passwordSalt))
                }
                if (!matches) {
                    deleteAccountResult = if (account != null) DeleteAccountResult.WrongPassword
                        else DeleteAccountResult.Unavailable
                } else {
                    val deleted = database.withTransaction {
                        val fresh = database.userDao().findById(expectedUserId)
                        if (!session.isCurrent(stamp) ||
                            fresh == null ||
                            !fresh.passwordHash.contentEquals(account!!.passwordHash) ||
                            !fresh.passwordSalt.contentEquals(account!!.passwordSalt)
                        ) {
                            false
                        } else {
                            database.userDao().deleteById(expectedUserId) == 1
                        }
                    }
                    if (deleted) {
                        // Do not log out a newer session that started while deletion was finishing.
                        if (session.logoutIfCurrent(stamp)) result = null
                        deleteAccountResult = DeleteAccountResult.Deleted
                    } else {
                        deleteAccountResult = DeleteAccountResult.Unavailable
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SQLiteException) {
                deleteAccountResult = DeleteAccountResult.Unavailable
            } catch (_: GeneralSecurityException) {
                deleteAccountResult = DeleteAccountResult.Unavailable
            } catch (_: IllegalStateException) {
                deleteAccountResult = DeleteAccountResult.Unavailable
            } finally {
                deletingAccount = false
            }
        }
    }

    fun clearFeedback() {
        if (!loading) {
            result = null
            restartFailed = false
        }
    }

    fun logout() {
        clearFeedback()
        session.logout()
    }

    fun recordActivity() {
        session.recordInteraction()
    }

    fun checkExpiry() {
        if (session.expireIfIdle()) clearFeedback()
    }

    fun remainingIdleMillis(): Long? = session.remainingIdleMillis()

    private companion object {
        val session = SessionManager(SystemClock::elapsedRealtime)
        private var loginService: LoginService? = null

        @Synchronized
        fun service(application: Application): LoginService =
            loginService ?: LoginService(RoomLoginStore(PhmsDatabase.get(application)), session)
                .also { loginService = it }
    }
}
