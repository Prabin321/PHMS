package com.phms.app

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class LoginRetryNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun thirdFailureEndsLoginAndExplicitStartRequiresNewPasswordSubmission() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val identifier = "Retry" + UUID.randomUUID().toString().replace("-", "")
        val accountId = runBlocking {
            val result = UserRepository(database.userDao()).register(
                RegistrationInput(
                    "Test", "Account", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city"
                )
            ) as RegistrationResult.Success
            result.accountId
        }
        val identifierField = hasSetTextAction() and hasText("User ID or email *")
        val passwordField = hasSetTextAction() and hasText("Password *")

        try {
            compose.onNodeWithText("Login").performClick()
            compose.onNode(identifierField).performTextInput(identifier)
            repeat(2) { attempt ->
                compose.onNode(passwordField).performTextReplacement("Wrong1!")
                compose.onNodeWithText("Submit").performScrollTo().performClick()
                waitForText("Incorrect username or password")
                compose.onNodeWithText("Submit").assertExists()
                assertEquals(attempt + 1, runBlocking { database.userDao().findById(accountId) }?.failedLoginCount)
            }
            compose.onNode(passwordField).performTextReplacement("Wrong1!")
            compose.onNodeWithText("Submit").performScrollTo().performClick()
            waitForText("Start new login attempt")

            compose.onNodeWithText("Submit").assertDoesNotExist()
            compose.onNode(passwordField).assertDoesNotExist()
            compose.onNodeWithText("Dashboard").assertDoesNotExist()
            assertEquals(3, runBlocking { database.userDao().findById(accountId) }?.failedLoginCount)
            assertNull(runBlocking { database.loginLogDao().latestForUser(accountId) })

            compose.onNodeWithText("Start new login attempt").performScrollTo().performClick()
            waitForText("Submit")
            compose.onNode(identifierField and hasText(identifier)).assertExists()
            compose.onNodeWithText("Dashboard").assertDoesNotExist()
            assertEquals(0, runBlocking { database.userDao().findById(accountId) }?.failedLoginCount)
            assertNull(runBlocking { database.loginLogDao().latestForUser(accountId) })

            compose.onNodeWithText("Submit").performScrollTo().performClick()
            compose.onNodeWithText("Enter your password").assertExists()
            compose.onNode(passwordField).performTextInput("Health1!")
            compose.onNodeWithText("Submit").performScrollTo().performClick()
            waitForText("Dashboard")
        } finally {
            compose.runOnIdle {
                val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
                if (login.currentUserId.value == accountId) login.logout()
            }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(accountId))
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
