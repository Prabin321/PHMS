package com.phms.app

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import androidx.activity.result.IntentSenderRequest
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.acceptance.AcceptanceSupport
import com.phms.app.acceptance.AcceptanceSupport.openFromDrawer
import com.phms.app.acceptance.AcceptanceSupport.signIn
import com.phms.app.acceptance.AcceptanceSupport.waitFor
import com.phms.app.backup.RemoteBackup
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class CloudBackupAuthorizationLifecycleTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val scenario get() = compose.activityRule.scenario
    private val fixtures = mutableListOf<Long>()
    private lateinit var account: Pair<Long, String>
    private lateinit var activity: MainActivity
    private var requestCode = -1
    private var launches = 0
    private val operations = mutableListOf<BackupAction>()
    private val backup = RemoteBackup("fixture", "fixture", "2026-01-01T00:00:00Z", 100)
    private val listMessage = "Found a test backup."

    @Before fun openBackup() {
        account = newAccount()
        compose.signIn(scenario, account.second, account.first)
        installFakes()
        openScreen()
    }

    @After fun cleanUp() {
        val login = AcceptanceSupport.loginViewModel(scenario)
        scenario.onActivity { login.logout() }
        AcceptanceSupport.remove(*fixtures.toLongArray())
    }

    @Test fun resultWhileScreenIsAbsentBecomesVisibleAfterResume() {
        verifyReturningResult(Activity.RESULT_OK, listMessage, expectedCalls = 1)
    }

    @Test fun canceledResultWhileScreenIsAbsentBecomesVisibleAfterResume() {
        verifyReturningResult(
            Activity.RESULT_CANCELED, "Google authorization canceled. No records changed.", expectedCalls = 0
        )
    }

    @Test fun recreationAbandonsAuthorizationAndShowsInterruptionForCurrentSession() {
        click("Find available backups")
        val abandoned = requestCode
        scenario.recreate()
        compose.waitFor("Google authorization was interrupted. Find available backups did not start.")
        scenario.onActivity { dispatchResult(it, abandoned, Activity.RESULT_OK) }
        assertEquals(1, launches)
        assertTrue(operations.isEmpty())
        compose.onNodeWithText(listMessage).assertDoesNotExist()
    }

    @Test fun recreationAfterOperationStartsWarnsThatOutcomeMayBeUnknown() {
        val started = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        scenario.onActivity {
            it.runDriveOperation = { _, action, _, _, _, _ ->
                assertEquals(BackupAction.BACKUP, action)
                started.complete(Unit)
                held.await()
            }
        }
        click("Back up now")
        deliver(requestCode)
        compose.waitUntil(5_000) { started.isCompleted }
        scenario.recreate()
        compose.waitFor("Backup was interrupted after it started. Its outcome may be unknown.")
        assertEquals(1, launches)
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test fun replacementSessionCanStartWhileOldResolutionIsOutstanding() {
        click("Find available backups")
        val staleCode = requestCode
        val replacement = newAccount()
        val login = AcceptanceSupport.loginViewModel(scenario)
        scenario.moveToState(Lifecycle.State.STARTED)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            login.logout()
            login.submit(replacement.second, AcceptanceSupport.PASSWORD)
        }
        compose.waitUntil(10_000) { login.currentUserId.value == replacement.first }
        scenario.moveToState(Lifecycle.State.RESUMED)
        openScreen()
        click("Find available backups")
        val newCode = requestCode
        deliver(staleCode)
        assertTrue(operations.isEmpty())
        deliver(newCode)
        compose.waitFor(listMessage)
        assertEquals(listOf(BackupAction.LIST), operations)
    }

    @Test fun alreadyStartedOperationLosesAuthorizationAndCannotPublishToNewSession() {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        scenario.onActivity {
            it.runDriveOperation = { _, _, _, _, authorized, update ->
                started.complete(Unit)
                release.await()
                assertFalse(authorized())
                update { copy(message = "Stale result should stay hidden") }
                done.complete(Unit)
            }
        }
        click("Find available backups")
        deliver(requestCode)
        compose.waitUntil(5_000) { started.isCompleted }
        compose.signIn(scenario, account.second, account.first)
        openScreen()
        release.complete(Unit)
        compose.waitUntil(5_000) { done.isCompleted }
        compose.onNodeWithText("Stale result should stay hidden").assertDoesNotExist()
    }

    @Test fun restoreRetryRequiresAnotherConfirmation() {
        click("Find available backups")
        deliver(requestCode)
        compose.waitFor(listMessage)
        scenario.onActivity {
            it.runDriveOperation = { _, action, _, _, _, update ->
                operations += action
                update { copy(failure = CloudBackupFailure.DRIVE) }
            }
        }
        compose.onNodeWithText("Backup 1", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Confirm restore").performClick()
        deliver(requestCode)
        val before = launches

        click("Retry")
        compose.onNodeWithText("Replace your records?").assertExists()
        assertEquals(before, launches)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf(BackupAction.LIST, BackupAction.RESTORE), operations)

        click("Retry")
        compose.onNodeWithText("Confirm restore").performClick()
        deliver(requestCode)
        assertEquals(listOf(BackupAction.LIST, BackupAction.RESTORE, BackupAction.RESTORE), operations)
    }

    private fun verifyReturningResult(code: Int, feedback: String, expectedCalls: Int) {
        click("Find available backups")
        scenario.moveToState(Lifecycle.State.STARTED)
        compose.onNodeWithText("Encrypted Cloud Backup").assertDoesNotExist()
        deliver(requestCode, code)
        assertEquals(expectedCalls, operations.size)
        compose.onNodeWithText(feedback).assertDoesNotExist()
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText(feedback).assertExists()
    }

    private fun newAccount() = AcceptanceSupport.register("DriveTest").also { fixtures += it.first }

    private fun openScreen() = compose.openFromDrawer("Cloud Backup / Restore", "Find available backups")

    private fun click(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()

    private fun deliver(code: Int, result: Int = Activity.RESULT_OK) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            dispatchResult(activity, code, result)
        }
    }

    private fun dispatchResult(subject: MainActivity, code: Int, result: Int) {
        // Inject a framework result through the actual protected Activity callback.
        MainActivity::class.java.getDeclaredMethod(
            "onActivityResult", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java
        ).apply { isAccessible = true }.invoke(subject, code, result, Intent())
    }

    private fun installFakes() = scenario.onActivity { subject ->
        activity = subject
        subject.startDriveResolution = { code, _ ->
            requestCode = code
            launches++
        }
        subject.authorizeDrive = { registry, complete ->
            val pending = PendingIntent.getActivity(
                subject, 0, Intent(subject, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            launchDriveResolution(registry, subject.lifecycle, IntentSenderRequest.Builder(pending.intentSender).build()) {
                complete(
                    if (it.resultCode == Activity.RESULT_OK) DriveAuthorizationResult.Granted("fake")
                    else DriveAuthorizationResult.Canceled
                )
            }
        }
        subject.runDriveOperation = { _, action, _, _, authorized, update ->
            assertTrue(authorized())
            operations += action
            assertEquals(BackupAction.LIST, action)
            update { copy(message = listMessage, remote = listOf(backup)) }
        }
    }
}
