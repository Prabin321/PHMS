package com.phms.app

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Dashboard -> Vital Signs -> record -> Dashboard -> reopen, through MainActivity, the single
 * LoginViewModel session and the real phms.db of this test install. Removes only its own account.
 */
class VitalSignsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun vitalSignsOpensFromTheDashboardSavesAndReturns() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val identifier = "Vital" + UUID.randomUUID().toString().replace("-", "").take(12)
        val accountId = runBlocking {
            (UserRepository(database.userDao()).register(
                RegistrationInput("Vital", "Tester", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city")
            ) as RegistrationResult.Success).accountId
        }
        val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
        try {
            compose.runOnIdle { login.submit(identifier, "Health1!") }
            compose.waitUntil(30_000) { has("Dashboard") }

            compose.onNodeWithText("Readings and limits").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("No readings saved yet") }
            compose.onNodeWithText("Vital Signs").assertExists()

            compose.onNodeWithText("Record").performClick()
            compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
            compose.onNode(hasSetTextAction() and hasText("Heart rate *")).performTextInput("72")
            // Let the keyboard close and the layout settle before tapping the unit.
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.waitForIdle()
            compose.onNode(hasContentDescription("Unit bpm")).performScrollTo().performClick()
            compose.onNode(hasText("Submit") and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { has("72 bpm") }

            compose.onNodeWithText("Back to Dashboard").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Dashboard") }
            // Second visit through the dashboard's navigation menu.
            compose.onNode(hasContentDescription("Open navigation menu")).performClick()
            // The drawer entry, not the dashboard card (whose merged text also has "Readings and limits").
            compose.onNode(hasText("Vital Signs") and hasClickAction() and !hasText("Readings and limits")).performClick()
            compose.waitUntil(5_000) { has("72 bpm") }
            assertEquals(1, runBlocking { database.vitalSignDao().observeForUser(accountId).first().size })

            // Logging out removes the protected screen and its records.
            compose.runOnIdle { login.logout() }
            compose.waitUntil(5_000) { has("User ID or email *") }
            compose.onNodeWithText("72 bpm").assertDoesNotExist()
            compose.onNodeWithText("Vital Signs").assertDoesNotExist()
        } finally {
            compose.runOnIdle { if (login.currentUserId.value == accountId) login.logout() }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(accountId))
        }
    }
}
