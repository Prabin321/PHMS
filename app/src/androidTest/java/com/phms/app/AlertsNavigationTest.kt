package com.phms.app

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Out-of-limit reading → durable alert → Dashboard → Alerts (card and drawer) → mark seen,
 * through MainActivity and the single LoginViewModel session. Removes only its own account.
 */
class AlertsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun outOfLimitReadingAppearsInAlertsAndSeenStatePersists() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val identifier = "Alerts" + UUID.randomUUID().toString().replace("-", "").take(12)
        val accountId = runBlocking {
            (UserRepository(database.userDao()).register(
                RegistrationInput("Alert", "Tester", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city")
            ) as RegistrationResult.Success).accountId
        }
        val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
        try {
            compose.runOnIdle { login.submit(identifier, "Health1!") }
            compose.waitUntil(30_000) { has("Dashboard") }

            // Record an out-of-limit heart rate through Vital Signs.
            compose.onNodeWithText("Readings and limits").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("No readings saved yet") }
            compose.onNodeWithText("Record").performClick()
            compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
            compose.onNode(hasSetTextAction() and hasText("Heart rate *")).performTextInput("140")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.waitForIdle()
            compose.onNode(hasContentDescription("Unit bpm")).performScrollTo().performClick()
            compose.onNode(hasText("Submit") and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Reading outside your limits") }
            compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
            assertEquals(1, runBlocking { database.monitoringDao().alerts(accountId).size })

            // Dashboard card → Alerts.
            compose.onNodeWithText("Back to Dashboard").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Dashboard") }
            compose.onNodeWithText("Vital and medication alerts").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("A Heart rate reading was outside your limits.") }
            compose.onNode(hasContentDescription("Mark as seen:", substring = true)).performClick()
            compose.waitUntil(5_000) { runBlocking { database.monitoringDao().alerts(accountId).single().seenAt != null } }

            // Back, then through the drawer menu: the alert is still there and seen.
            compose.onNodeWithText("Back to Dashboard").performClick()
            compose.waitUntil(5_000) { has("Dashboard") }
            compose.onNode(hasContentDescription("Open navigation menu")).performClick()
            compose.onNode(hasText("Alerts") and hasClickAction() and !hasText("Vital and medication alerts")).performClick()
            compose.waitUntil(5_000) { has("A Heart rate reading was outside your limits.") }
            assertTrue(has("Seen"))

            compose.runOnIdle { login.logout() }
            compose.waitUntil(5_000) { has("User ID or email *") }
            assertTrue(!has("A Heart rate reading was outside your limits."))
        } finally {
            compose.runOnIdle { if (login.currentUserId.value == accountId) login.logout() }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(accountId))
        }
    }
}
