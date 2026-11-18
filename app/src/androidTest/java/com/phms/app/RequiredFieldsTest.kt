package com.phms.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.phms.app.ui.theme.PHMSTheme
import org.junit.Rule
import org.junit.Test

class RequiredFieldsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun registrationReportsMissingFieldsAndClearsOnlyTheCorrectedError() {
        compose.setContent { PHMSTheme { RegistrationScreen() } }
        compose.onNodeWithText("* Required fields").assertExists()
        val firstName = compose.onNode(
            hasSetTextAction() and hasText("First Name *") and
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Required")
        )
        compose.onNodeWithText("Submit").performScrollTo().performClick()

        compose.onNodeWithText("Please complete all required (*) fields.").assertExists()
        compose.onNodeWithText("Operation failed, please try again").assertExists()
        compose.onNodeWithText("First name is required").assertExists()
        compose.onNodeWithText("Last name is required").assertExists()
        compose.onNodeWithText("Please select a security question").assertExists()
        firstName.assertIsFocused().performTextInput("Avery")

        compose.onNodeWithText("First name is required").assertDoesNotExist()
        compose.onNodeWithText("Last name is required").assertExists()
        firstName.assertTextContains("Avery")
    }
}
