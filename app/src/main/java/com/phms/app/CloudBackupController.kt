package com.phms.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.phms.app.backup.RemoteBackup
import com.phms.app.session.SessionStamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class BackupAction(val label: String) {
    BACKUP("Backup"),
    LIST("Find available backups"),
    RESTORE("Restore")
}

internal sealed interface DriveAuthorizationResult {
    class Granted(val token: String) : DriveAuthorizationResult
    data object Canceled : DriveAuthorizationResult
    data object Failed : DriveAuthorizationResult
}

internal data class BackupRetry(val action: BackupAction, val target: RemoteBackup?)

internal data class BackupInterruption(
    val session: SessionStamp,
    val action: BackupAction,
    val operationStarted: Boolean
) {
    val message: String
        get() = if (operationStarted) {
            "${action.label} was interrupted after it started. Its outcome may be unknown. Check your records and available backups before trying again."
        } else {
            "Google authorization was interrupted. ${action.label} did not start. You can try again."
        }
}

internal data class CloudBackupState(
    val busy: Boolean = false,
    val message: String = "",
    val failure: CloudBackupFailure? = null,
    val remote: List<RemoteBackup> = emptyList(),
    val lastVerifiedAt: Long = 0,
    val warning: String = "",
    val retry: BackupRetry? = null
)

internal typealias CloudBackupOperation = suspend (SessionStamp, BackupAction, RemoteBackup?, String, () -> Boolean, (CloudBackupState.() -> CloudBackupState) -> Unit) -> Unit

/** In-memory state owned by the Activity. An interrupted request is never recovered or replayed. */
internal class CloudBackupController(
    private val scope: CoroutineScope,
    private val isCurrent: (SessionStamp) -> Boolean,
    private val authorize: ((DriveAuthorizationResult) -> Unit) -> Unit,
    private val operation: CloudBackupOperation
) {
    private class Request(val session: SessionStamp, val action: BackupAction) {
        var operationStarted = false
        var job: Job? = null
    }
    @Volatile private var active: Request? = null
    private var owner: SessionStamp? by mutableStateOf(null)
    private var state by mutableStateOf(CloudBackupState())

    fun stateFor(session: SessionStamp?): CloudBackupState =
        if (session != null && session == owner && isCurrent(session)) state else CloudBackupState()

    fun interruption(): BackupInterruption? =
        active?.takeIf { isCurrent(it.session) }?.let { BackupInterruption(it.session, it.action, it.operationStarted) }

    fun showInterruption(interruption: BackupInterruption) {
        if (!isCurrent(interruption.session)) return
        owner = interruption.session
        state = CloudBackupState(message = interruption.message)
    }

    fun abandon() {
        val abandoned = active
        active = null
        abandoned?.job?.cancel()
        state = CloudBackupState()
        owner = null
    }

    fun leave(session: SessionStamp) {
        if (owner == session && active == null) {
            state = CloudBackupState()
            owner = null
        }
    }

    fun request(session: SessionStamp, action: BackupAction, target: RemoteBackup? = null) {
        if (!isCurrent(session)) return
        active?.let { previous ->
            if (isCurrent(previous.session)) return
            abandon()
        }
        if (action == BackupAction.RESTORE &&
            (target == null || target !in stateFor(session).remote)
        ) return

        val request = Request(session, action)
        val prior = stateFor(session)
        owner = session
        active = request
        state = prior.copy(busy = true, message = "", failure = null, warning = "", retry = null)
        val stillAuthorized = { active === request && isCurrent(session) }
        val retry = BackupRetry(action, target)
        var resultConsumed = false

        fun finish() {
            if (active !== request) return
            active = null
            if (isCurrent(session)) state = state.copy(busy = false)
            else leave(request.session)
        }

        authorize { result ->
            if (resultConsumed || active !== request) return@authorize
            resultConsumed = true
            if (!stillAuthorized()) {
                finish()
                return@authorize
            }
            when (result) {
                DriveAuthorizationResult.Canceled -> {
                    state = state.copy(message = "Google authorization canceled. No records changed.")
                    finish()
                }
                DriveAuthorizationResult.Failed -> {
                    state = state.copy(failure = CloudBackupFailure.DRIVE, retry = retry)
                    finish()
                }
                is DriveAuthorizationResult.Granted -> request.job = scope.launch {
                    try {
                        if (stillAuthorized()) {
                            request.operationStarted = true
                            operation(session, action, target, result.token, stillAuthorized) { update ->
                                if (stillAuthorized()) state = state.update()
                            }
                        }
                    } finally {
                        if (stillAuthorized() && state.failure != null) state = state.copy(retry = retry)
                        finish()
                    }
                }
            }
        }
    }
}
