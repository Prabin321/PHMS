package com.phms.app

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.data.VitalSignsRepository
import com.phms.app.monitoring.HoldingWorkManager
import com.phms.app.monitoring.NO_ALERTS
import com.phms.app.monitoring.OwnerNotifications
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSignsService
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A notification for Alice's alert tapped while Bob is signed in: the generic tap intent opens the
 * app as the launcher does, and only Bob's own (empty) Alerts can be reached. Alice's alert never
 * appears. Uses the test install's database and removes both accounts.
 */
class NotificationTapSessionTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val aliceAlert = "A Heart rate reading was outside your limits."

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun register(prefix: String): Pair<Long, String> = runBlocking {
        val identifier = prefix + UUID.randomUUID().toString().replace("-", "").take(10)
        val id = (UserRepository(PhmsDatabase.get(context).userDao()).register(
            RegistrationInput("Tap", "Tester", identifier, "$identifier@example.test", "US", "+1",
                "202-555-0101", "Health1!", "What is your birth city?", "Test city")
        ) as RegistrationResult.Success).accountId
        id to identifier
    }

    @Test
    fun tappingAnotherAccountsNotificationNeverShowsItsAlert() {
        // No background work in this test: requests stay pending, nothing is posted for real.
        HoldingWorkManager.install(context)
        val database = PhmsDatabase.get(context)
        val (alice, _) = register("TapAlice")
        val (bob, bobLogin) = register("TapBob")
        try {
            runBlocking {
                val session = SessionManager { 0L }.also { it.login(alice) }
                VitalSignsService(VitalSignsRepository(database, checkNotNull(SessionBinding.of(session, alice))), VitalAlertHandoff.NoDeliveryWorker)
                    .record(VitalReadingInput("HEART_RATE", "150", "", "bpm", "2026-11-26", "07:00"))
                session.logout()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var login: LoginViewModel
                scenario.onActivity { login = ViewModelProvider(it)[LoginViewModel::class.java]; login.submit(bobLogin, "Health1!") }
                compose.waitUntil(30_000) { has("Dashboard") }
                scenario.onActivity { it.startActivity(OwnerNotifications.launchIntent(it)) } // The notification tap.
                compose.waitForIdle()
                assertTrue(!has(aliceAlert))
                if (has("Dashboard")) { // Bob's own session: only Bob's alerts are reachable.
                    compose.onNodeWithText("Vital and medication alerts").performScrollTo().performClick()
                    compose.waitUntil(5_000) { has(NO_ALERTS) }
                    assertTrue(!has(aliceAlert))
                } else {
                    assertTrue(has("Welcome to PHMS")) // A fresh instance starts signed out.
                }
                scenario.onActivity { if (login.currentUserId.value == bob) login.logout() }
            }
        } finally {
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id IN (?, ?)", arrayOf(alice, bob))
        }
    }
}
