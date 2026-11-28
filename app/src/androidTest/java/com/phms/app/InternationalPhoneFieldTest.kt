package com.phms.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import com.phms.app.ui.theme.PHMSTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class InternationalPhoneFieldTest {
    @get:Rule
    val compose = createComposeRule()

    private var rawPhone by mutableStateOf("")
    private val phone get() = compose.onNode(hasSetTextAction() and hasText("Phone Number *"))

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun usNumberKeepsRawEditingAndFormatsAfterFocusLeaves() {
        showPhoneField()
        assertClosedSelector("United States", "+1", "🇺🇸")

        phone.performClick()
        phone.performTextInput("202555")
        phone.performTextInput("0101")
        phone.assertTextContains("2025550101")
        phone.performKeyInput { pressKey(Key.Backspace) }
        phone.assertTextContains("202555010")
        phone.performTextInput("2")
        phone.assertTextContains("2025550102")

        blurPhone()

        phone.assertTextContains("(202) 555-0102")
        assertRawPhone("2025550102")
        phone.performClick()
        phone.assertTextContains("2025550102")
    }

    @Test
    fun internationalReplacementSurvivesCountryChangesWithoutDuplicatingTheCode() {
        showPhoneField()
        val replacement = "+977 9841234567"

        phone.performClick()
        phone.performTextReplacement(replacement)
        blurPhone()
        phone.assertTextContains(replacement)

        chooseCountry("United States", "+1", "Nepal")
        blurPhone()
        assertClosedSelector("Nepal", "+977", "🇳🇵")
        phone.assertTextContains("984-1234567")
        assertRawPhone(replacement)
        phone.performClick()
        phone.assertTextContains(replacement)

        chooseCountry("Nepal", "+977", "United States")
        blurPhone()
        assertClosedSelector("United States", "+1", "🇺🇸")
        phone.assertTextContains(replacement)
        assertRawPhone(replacement)
    }

    @Test
    fun optionalSelectorPreservesAccessibleCountryWithoutRequiredState() {
        showPhoneField(required = false)
        countrySelector("United States", "+1")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            .assertTextContains("🇺🇸", substring = true)
            .assertTextContains("+1", substring = true)
        compose.onNodeWithText("United States", useUnmergedTree = true).assertDoesNotExist()
    }

    private fun showPhoneField(required: Boolean = true) {
        val countries = loadPhoneCountries(Locale.US)
        compose.setContent {
            val focusManager = LocalFocusManager.current
            val target = remember { FormFieldTarget() }
            var selected by remember { mutableStateOf(countries.first { it.region == "US" }) }
            PHMSTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    InternationalPhoneField(
                        label = "Phone Number",
                        selected = selected,
                        countries = countries,
                        onSelect = { selected = it },
                        value = rawPhone,
                        onValueChange = { rawPhone = it },
                        target = target,
                        required = required,
                        enabled = true,
                        error = null
                    )
                    Button(onClick = { focusManager.clearFocus() }) {
                        Text("Done editing")
                    }
                }
            }
        }
    }

    private fun blurPhone() {
        compose.onNodeWithText("Done editing").performScrollTo().performClick()
    }

    private fun assertClosedSelector(name: String, code: String, flag: String) {
        countrySelector(name, code)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Required"))
            .assertTextContains(flag, substring = true)
            .assertTextContains(code, substring = true)
        compose.onNodeWithText(name, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun countrySelector(name: String, code: String) =
        compose.onNodeWithContentDescription("Country or region: $name, $code")

    private fun chooseCountry(current: String, code: String, next: String) {
        countrySelector(current, code).performScrollTo().performClick()
        compose.onNodeWithText("Country or region").assertExists()
        compose.onNode(hasSetTextAction() and hasText("Search name or dialing code"))
            .performTextInput(next)
        compose.onNode(hasText(next) and hasAnyAncestor(isDialog()) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
    }

    private fun assertRawPhone(expected: String) {
        compose.runOnIdle { assertEquals(expected, rawPhone) }
    }
}
