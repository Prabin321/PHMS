package com.phms.app

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomRecoveryStore
import java.security.GeneralSecurityException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal sealed interface RecoveryStage {
    data object Identify : RecoveryStage
    class Replace(val identity: RecoveryService.Verification.Verified) : RecoveryStage
    data object Complete : RecoveryStage
}

internal class RecoveryViewModel(application: Application) : AndroidViewModel(application) {
    private val service by lazy { serviceFor(application) }

    var stage by mutableStateOf<RecoveryStage>(RecoveryStage.Identify)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    var identityMismatch by mutableStateOf(false)
        private set

    fun verify(userId: String, email: String, question: String, answer: String) {
        if (stage != RecoveryStage.Identify) return
        perform {
            when (val result = service.verify(userId, email, question, answer)) {
                is RecoveryService.Verification.Verified -> stage = RecoveryStage.Replace(result)
                RecoveryService.Verification.Mismatch -> {
                    failed = true
                    identityMismatch = true
                }
                RecoveryService.Verification.Locked -> failed = true
                RecoveryService.Verification.Incomplete -> Unit
            }
        }
    }

    fun reset(password: String, confirmation: String) {
        val verified = stage as? RecoveryStage.Replace ?: return
        perform {
            if (service.reset(verified.identity, password, confirmation)) stage = RecoveryStage.Complete
            else failed = true
        }
    }

    fun clearFailure() {
        if (!loading) {
            failed = false
            identityMismatch = false
        }
    }

    fun clearFlow() {
        if (loading) return
        stage = RecoveryStage.Identify
        clearFailure()
    }

    private fun perform(action: suspend () -> Unit) {
        if (loading) return
        clearFailure()
        loading = true
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SQLiteException) {
                failed = true
            } catch (_: GeneralSecurityException) {
                failed = true
            } catch (_: IllegalStateException) {
                failed = true
            } finally {
                loading = false
            }
        }
    }

    private companion object {
        private var processService: RecoveryService? = null

        @Synchronized
        fun serviceFor(application: Application): RecoveryService =
            processService ?: RecoveryService(RoomRecoveryStore(PhmsDatabase.get(application)))
                .also { processService = it }
    }
}
