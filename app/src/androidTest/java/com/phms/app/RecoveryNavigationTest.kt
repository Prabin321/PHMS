package com.phms.app

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test

class RecoveryNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun combinedIdentityFormShowsEveryMissingFieldBeforeVerification() {
        compose.onNodeWithText("Login").performClick()
        compose.onNodeWithText("Forgot password?").performScrollTo().performClick()
        listOf("User ID *", "Registered email *", "Security question *", "Security answer *")
            .forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("Submit").performScrollTo().performClick()
        listOf(
            "Please complete all required (*) fields.",
            "Enter your User ID",
            "Enter your registered email",
            "Select your security question",
            "Enter your security answer"
        ).forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("New password *").assertDoesNotExist()
        compose.onNodeWithText("Edit ID or email").assertDoesNotExist()
    }

    @Test
    fun cancelAndExitReturnFromRecoveryToLogin() {
        compose.onNodeWithText("Login").performClick()
        for (action in listOf("Cancel", "Exit screen")) {
            compose.onNodeWithText("Forgot password?").performScrollTo().performClick()
            compose.onNodeWithText("Reset password").assertExists()
            compose.onNodeWithText(action).performScrollTo().performClick()
            compose.onNodeWithText("Forgot password?").assertExists()
        }
    }
}
