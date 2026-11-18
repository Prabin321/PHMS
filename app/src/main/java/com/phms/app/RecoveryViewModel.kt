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
    class Answer(val userId: String, val email: String, val question: String) : RecoveryStage
    class Replace(val identity: RecoveryService.VerifiedIdentity) : RecoveryStage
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

    fun identify(userId: String, email: String) {
        if (stage != RecoveryStage.Identify || userId.isBlank() || email.isBlank()) return
        perform {
            stage = RecoveryStage.Answer(userId, email, service.question(userId, email))
        }
    }

    fun verify(answer: String) {
        val challenge = stage as? RecoveryStage.Answer ?: return
        if (answer.isBlank()) return
        perform {
            val identity = service.verify(challenge.userId, challenge.email, answer)
            if (identity == null) failed = true else stage = RecoveryStage.Replace(identity)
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
        if (!loading) failed = false
    }

    fun clearFlow() {
        if (loading) return
        stage = RecoveryStage.Identify
        failed = false
    }

    private fun perform(action: suspend () -> Unit) {
        if (loading) return
        loading = true
        failed = false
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
