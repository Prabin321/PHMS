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
