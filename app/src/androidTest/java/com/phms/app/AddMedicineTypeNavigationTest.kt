package com.phms.app

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import com.phms.app.data.MedicineTypeRepository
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

class AddMedicineTypeNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun onlySubmitAddsToTheSignedInCatalog() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val loginId = "Medicine" + UUID.randomUUID().toString().replace("-", "")
        val accountId = runBlocking {
            val result = UserRepository(database.userDao()).register(
                RegistrationInput(
                    "Test", "Catalog", loginId, "$loginId@example.test", "US", "+1",
                    "2025550123", "Health1!", "What is your birth city?", "Test city"
                )
            ) as RegistrationResult.Success
            result.accountId
        }
        val catalog = MedicineTypeRepository(database, accountId)
        fun medicineNames() = runBlocking { catalog.observeAvailable().first().map { it.name }.toSet() }

        try {
            compose.onNodeWithText("Add Medicine Type").assertDoesNotExist()
            // This test targets medicine catalog navigation, not the login form. Authenticate
            // through the same session ViewModel used by MainActivity to avoid UI keyboard/
            // focus flakiness during a full-suite run. Password hashing can take several seconds.
            compose.runOnIdle {
                ViewModelProvider(compose.activity)[LoginViewModel::class.java]
                    .submit(loginId, "Health1!")
            }
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("Dashboard").fetchSemanticsNodes().isNotEmpty()
            }

            val before = medicineNames()
            fun enterMedicineName(text: String) {
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasSetTextAction())
                        .fetchSemanticsNodes().size == 1
                }
                compose.onNode(hasSetTextAction())
                    .performTextInput(text)
            }
            fun openMedicineType() {
                compose.onNodeWithContentDescription("Open navigation menu").performClick()
                click("Add Medicine Type")
            }
            for (action in listOf("Cancel", "Exit screen")) {
                openMedicineType()
                enterMedicineName("Draft $action")
                click(action)
                waitFor("Dashboard")
                assertEquals(before, medicineNames())
            }

            openMedicineType()
            click("Submit")
            compose.onNodeWithText("Enter a medicine name").assertExists()
            assertEquals(before, medicineNames())
            enterMedicineName("TrialMedNew")
            click("Submit")
            waitFor("Medicine type added successfully")
            assertEquals(before + "TrialMedNew", medicineNames())
        } finally {
            compose.runOnIdle {
                val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
                if (login.currentUserId.value == accountId) login.logout()
            }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(accountId))
        }
    }

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun waitFor(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
