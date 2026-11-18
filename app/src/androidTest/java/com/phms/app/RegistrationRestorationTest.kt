package com.phms.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import com.phms.app.ui.theme.PHMSTheme
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class RegistrationRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun restoresPhoneAndCountryTogetherWithoutRestoringCredentials() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent { PHMSTheme { RegistrationScreen() } }

        val countries = loadPhoneCountries(Locale.getDefault())
        val initial = countries.firstOrNull { it.region == Locale.getDefault().country }
            ?: countries.first { it.region == "US" }
        val nepal = countries.first { it.region == "NP" }
        val phone = composeRule.onNode(hasSetTextAction() and hasText("Phone Number *"))
        phone.performScrollTo().performTextInput("202-555-0101")
        composeRule.onNodeWithText("${initial.flag} ${initial.dialingCode}").performScrollTo().performClick()
        composeRule.onNode(hasSetTextAction() and hasText("Search name or dialing code"))
            .performTextInput("+977")
        composeRule.onNode(hasText(nepal.name) and hasAnyAncestor(isDialog())).performClick()

        val password = composeRule.onNode(hasSetTextAction() and hasText("Password *"))
        password.performScrollTo().performTextInput("Health1!")
        val confirmation = composeRule.onNode(hasSetTextAction() and hasText("Confirm Password *"))
        confirmation.performScrollTo().performTextInput("Health1!")
        val answer = composeRule.onNode(hasSetTextAction() and hasText("Security Answer *"))
        answer.performScrollTo().performTextInput("Cedar")

        restoration.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("🇳🇵 +977").assertExists()
        phone.assertTextContains("202-555-0101")
        val emptyInput = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(""))
        password.assert(emptyInput)
        confirmation.assert(emptyInput)
        answer.assert(emptyInput)
    }
}
