package com.phms.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class LogoutNavigationTest {
    private val dashboardHeading = hasText("Dashboard") and
        SemanticsMatcher.keyNotDefined(SemanticsProperties.Role)

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun cancelKeepsDashboardAndConfirmedLogoutAllowsAnotherAccount() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val ids = mutableListOf<Long>()
        val repository = UserRepository(database.userDao())
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val first = "First$suffix"
        val second = "Second$suffix"
        fun register(identifier: String) = runBlocking {
            val result = repository.register(
                RegistrationInput(
                    "Test", "Account", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city"
                )
            ) as RegistrationResult.Success
            ids += result.accountId
        }

        try {
            register(first)
            register(second)
            compose.onNodeWithText("Login").performClick()
            submitLogin(first)
            compose.onNode(dashboardHeading).assertExists()

            openLogoutDialog()
            compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
            compose.onNode(dashboardHeading).assertExists()

            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNode(dashboardHeading).assertExists()

            openLogoutDialog()
            compose.onNode(hasText("Logout") and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText("User ID or email *").assertExists()
            compose.onNode(dashboardHeading).assertDoesNotExist()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("Welcome to PHMS").assertExists()
            compose.onNode(dashboardHeading).assertDoesNotExist()

            compose.onNodeWithText("Login").performClick()
            submitLogin(second)
            compose.onNode(dashboardHeading).assertExists()
        } finally {
            // End only this test's active session and remove only the accounts it created.
            compose.runOnIdle {
                val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
                if (login.currentUserId.value in ids) login.logout()
            }
            ids.forEach { id ->
                database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(id))
            }
        }
    }

    private fun openLogoutDialog() {
        compose.onNodeWithContentDescription("Open navigation menu").performClick()
        compose.onNodeWithText("Logout").performScrollTo().performClick()
    }

    private fun submitLogin(identifier: String) {
        compose.onNode(hasSetTextAction() and hasText("User ID or email *"))
            .performTextInput(identifier)
        compose.onNode(hasSetTextAction() and hasText("Password *"))
            .performTextInput("Health1!")
        compose.onNodeWithText("Submit").performScrollTo().performClick()
        val signedIn = runCatching {
            compose.waitUntil(15_000) {
                runCatching { compose.onNode(dashboardHeading).assertExists() }.isSuccess
            }
        }
        if (signedIn.isFailure) {
            throw AssertionError("Login did not reach Dashboard. Current UI:\n" +
                compose.onRoot().printToString(), signedIn.exceptionOrNull())
        }
    }
}
