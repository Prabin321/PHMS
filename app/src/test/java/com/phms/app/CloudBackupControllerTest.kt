package com.phms.app

import com.phms.app.backup.RemoteBackup
import com.phms.app.session.SessionManager
import com.phms.app.session.SessionStamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudBackupControllerTest {
    private class Fixture(scope: CoroutineScope) {
        var time = 0L
        val sessions = SessionManager { time }.apply { login(1) }
        val original = checkNotNull(sessions.stampFor(1))
        val callbacks = mutableListOf<(DriveAuthorizationResult) -> Unit>()
        val operations = mutableListOf<BackupAction>()
        val backup = RemoteBackup("fixture", "fixture", "2026-01-01T00:00:00Z", 100)
        val controller = CloudBackupController(scope, sessions::isCurrent, { callbacks.add(it) }) {
            _, action, _, _, authorized, update ->
            assertTrue(authorized())
            operations += action
            update { copy(message = "Completed", remote = listOf(backup)) }
        }

        fun grant(index: Int = callbacks.lastIndex) {
            callbacks[index](DriveAuthorizationResult.Granted("fake"))
        }
    }

    @Test fun duplicateAndLateCallbacksCannotStartAnotherOperation() = runBlocking {
        val f = Fixture(this)
        f.controller.request(f.original, BackupAction.LIST)
        f.grant()
        f.grant()
        yield()
        assertEquals(listOf(BackupAction.LIST), f.operations)
        assertEquals("Completed", f.controller.stateFor(f.original).message)

        f.controller.request(f.original, BackupAction.BACKUP)
        f.grant(0)
        assertTrue(f.controller.stateFor(f.original).busy)
        f.grant()
        yield()
        assertEquals(listOf(BackupAction.LIST, BackupAction.BACKUP), f.operations)
    }

    @Test fun logoutDiscardsEveryKindOfPendingOperation() = verifyInvalidation { sessions.logout() }

    @Test fun expiryDiscardsEveryKindOfPendingOperation() = verifyInvalidation {
        time += 10 * 60 * 1000
    }

    @Test fun accountSwitchDiscardsEveryKindOfPendingOperation() = verifyInvalidation { sessions.login(2) }

    @Test fun newLoginToSameAccountDiscardsEveryKindOfPendingOperation() = verifyInvalidation { sessions.login(1) }

    private fun verifyInvalidation(invalidate: Fixture.() -> Unit) = runBlocking {
        for (action in BackupAction.entries) {
            val f = Fixture(this)
            f.controller.request(f.original, BackupAction.LIST)
            f.grant()
            yield()
            f.operations.clear()
            val target = f.backup.takeIf { action == BackupAction.RESTORE }
            f.controller.request(f.original, action, target)
            assertTrue(f.controller.stateFor(f.original).busy)
            assertEquals(2, f.callbacks.size)
            f.invalidate()
            f.grant()
            yield()
            assertTrue(f.operations.isEmpty())
            assertEquals(CloudBackupState(), f.controller.stateFor(f.original))
            for (owner in listOf(1L, 2L)) {
                assertEquals(CloudBackupState(), f.controller.stateFor(f.sessions.stampFor(owner)))
            }
        }
    }

    @Test fun canceledAndFailedAuthorizationsHaveFeedbackAndNoDriveOperation() = runBlocking {
        val f = Fixture(this)
        f.controller.request(f.original, BackupAction.LIST)
        f.callbacks.single()(DriveAuthorizationResult.Canceled)
        assertEquals("Google authorization canceled. No records changed.", f.controller.stateFor(f.original).message)
        assertFalse(f.controller.stateFor(f.original).busy)

        f.controller.request(f.original, BackupAction.LIST)
        f.callbacks.last()(DriveAuthorizationResult.Failed)
        val failed = f.controller.stateFor(f.original)
        assertEquals(CloudBackupFailure.DRIVE, failed.failure)
        assertFalse(failed.busy)
        assertTrue(f.operations.isEmpty())
    }

    @Test fun abandonedControllerCannotReplayAnOutstandingGrant() = runBlocking {
        val f = Fixture(this)
        f.controller.request(f.original, BackupAction.BACKUP)
        f.controller.abandon()
        f.grant()
        yield()
        assertTrue(f.operations.isEmpty())
        assertEquals(CloudBackupState(), f.controller.stateFor(f.original))
    }

    @Test fun verifiedUploadAndTimestampSurviveListRefreshFailureWithoutRetry() = runBlocking {
        val f = Fixture(this)
        lateinit var complete: (DriveAuthorizationResult) -> Unit
        var calls = 0
        val controller = CloudBackupController(this, f.sessions::isCurrent, { complete = it }) {
            _, action, _, _, _, update ->
            assertEquals(BackupAction.BACKUP, action)
            calls++
            update { copy(lastVerifiedAt = 123L, message = "Verified") }
            refreshAfterVerifiedUpload({ throw java.io.IOException() }, update)
        }
        controller.request(f.original, BackupAction.BACKUP)
        complete(DriveAuthorizationResult.Granted("fake"))
        yield()
        val state = controller.stateFor(f.original)
        assertEquals("Verified", state.message)
        assertEquals(123L, state.lastVerifiedAt)
        assertTrue(state.warning.contains("Find available backups"))
        assertEquals(null, state.failure)
        assertEquals(null, state.retry)
        assertFalse(state.busy)
        assertEquals(1, calls)
    }
    @Test fun interruptionNamesEachActionBeforeAndAfterItStarts() {
        val session = SessionStamp(1, 1)
        val labels = mapOf(
            BackupAction.BACKUP to "Backup",
            BackupAction.LIST to "Find available backups",
            BackupAction.RESTORE to "Restore"
        )
        for ((action, label) in labels) {
            val waiting = BackupInterruption(session, action, operationStarted = false)
            val started = waiting.copy(operationStarted = true)
            assertTrue(waiting.message.contains("$label did not start."))
            assertTrue(started.message.startsWith("$label was interrupted after it started."))
            assertTrue(started.message.contains("Its outcome may be unknown."))
        }
    }
}
