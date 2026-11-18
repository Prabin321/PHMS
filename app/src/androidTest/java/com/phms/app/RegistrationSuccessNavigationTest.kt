package com.phms.app

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.normalizeAccountIdentifier
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class RegistrationSuccessNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun savedRegistrationShowsStandaloneSuccessAndLoginDoesNotReopenTheForm() {
        val userId = "Success" + UUID.randomUUID().toString().replace("-", "")
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        try {
            compose.onNodeWithText("Create Account").performClick()
            compose.onNodeWithText("First Name *").assertExists()
            compose.onNodeWithText("Registration successful").assertDoesNotExist()

            compose.runOnIdle {
                val registration = ViewModelProvider(compose.activity)[RegistrationViewModel::class.java]
                registration.submit(
                    RegistrationInput(
                        "Test", "Account", userId, "$userId@example.test", "US", "+1",
                        "2025550123", "Health1!", "What is your birth city?", "Test city"
                    )
                )
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Registration successful").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("First Name *").assertDoesNotExist()
            compose.onNodeWithText("Dashboard").assertDoesNotExist()
            compose.onNodeWithText("User ID or email *").assertDoesNotExist()

            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("Registration successful").assertExists()
            compose.onNodeWithText("Login").performClick()
            compose.onNodeWithText("User ID or email *").assertExists()
            compose.onNodeWithText("Registration successful").assertDoesNotExist()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("Welcome to PHMS").assertExists()
            compose.onNodeWithText("First Name *").assertDoesNotExist()
        } finally {
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM users WHERE loginIdKey = ?", arrayOf(normalizeAccountIdentifier(userId))
            )
        }
    }
}
