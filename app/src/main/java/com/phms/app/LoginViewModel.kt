package com.phms.app

import android.app.Application
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomLoginStore
import com.phms.app.session.SessionManager
import java.security.GeneralSecurityException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class LoginViewModel(application: Application) : AndroidViewModel(application) {
    // Activity recreation reuses the ViewModel. The process owns the operation counters and session.
    private val loginService = service(application)
    val currentUserId = session.currentUserId
    val expiresAt = session.expiresAt

    var loading by mutableStateOf(false)
        private set
    var result by mutableStateOf<LoginResult?>(null)
        private set

    fun submit(identifier: String, password: String) {
        if (identifier.isBlank() || password.isEmpty()) return
        runOperation { loginService.submit(identifier, password) }
    }

    fun restart(identifier: String) {
        if (result.loginOperationEnded) runOperation { loginService.restart(identifier) }
    }

    private fun runOperation(operation: suspend () -> LoginResult) {
        if (loading || currentUserId.value != null) return
        loading = true
        result = null
        viewModelScope.launch {
            try {
                result = operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SQLiteException) {
                result = LoginResult.Unavailable
            } catch (_: GeneralSecurityException) {
                result = LoginResult.Unavailable
            } catch (_: IllegalStateException) {
                result = LoginResult.Unavailable
            } finally {
                loading = false
            }
        }
    }

    fun clearFeedback() {
        if (!loading) result = null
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
