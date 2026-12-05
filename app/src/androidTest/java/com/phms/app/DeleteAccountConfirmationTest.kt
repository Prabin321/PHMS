package com.phms.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import com.phms.app.data.DoctorRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.ui.theme.PHMSTheme
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DeleteAccountConfirmationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun cancelAndBackKeepRecordsAndOnlyConfirmedValidPasswordDeletes() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        lateinit var login: LoginViewModel
        compose.runOnUiThread {
            login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
            assertNull("The test requires a signed-out session", login.currentUserId.value)
        }
        val identifier = "Delete${UUID.randomUUID().toString().replace("-", "")}"
        val accountId = runBlocking {
            (UserRepository(database.userDao()).register(
                RegistrationInput(
                    "Delete", "Test", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city"
                )
            ) as RegistrationResult.Success).accountId
        }
        val doctors = DoctorRepository(database.doctorDao(), accountId)
        var exits = 0
        fun assertRecordsRemain() = runBlocking {
            assertNotNull(database.userDao().findById(accountId))
            assertEquals("Dr. Confirmation", doctors.observeDoctors().first().single().name)
        }

        try {
            runBlocking { doctors.add("Dr. Confirmation", "202-555-0102", "", "US") }
            compose.setContent {
                PHMSTheme(dynamicColor = false) { DeleteAccountScreen(login, onExit = { exits++ }) }
            }
            compose.runOnIdle { login.submit(identifier, "Health1!") }
            compose.waitUntil(30_000) { login.currentUserId.value == accountId }

            compose.onNodeWithText("Delete my account permanently").assertIsNotEnabled()
            val password = compose.onNode(hasSetTextAction() and hasText("Current password *"))
            password.performTextInput("Health1!")
            Espresso.closeSoftKeyboard()

            compose.onNodeWithText("Delete my account permanently").performClick()
            compose.onNodeWithText("Permanently delete your account?").assertExists()
            compose.runOnIdle {
                assertFalse(login.deletingAccount)
                assertNull(login.deleteAccountResult)
            }
            assertRecordsRemain()
            compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText("Permanently delete your account?").assertDoesNotExist()
            assertRecordsRemain()

            compose.onNodeWithText("Delete my account permanently").performClick()
            Espresso.pressBack()
            compose.onNodeWithText("Permanently delete your account?").assertDoesNotExist()
            compose.runOnIdle { assertEquals(0, exits) }
            assertRecordsRemain()

            password.performTextReplacement("WrongPassword1!")
            Espresso.closeSoftKeyboard()
            compose.onNodeWithText("Delete my account permanently").performClick()
            compose.onNodeWithText("Delete Permanently").performClick()
            compose.waitUntil(30_000) { login.deleteAccountResult == DeleteAccountResult.WrongPassword }
            compose.onNodeWithText("Incorrect password. Please try again.").assertExists()
            assertRecordsRemain()
            assertEquals(accountId, login.currentUserId.value)

            password.performTextReplacement("Health1!")
            Espresso.closeSoftKeyboard()
            compose.onNodeWithText("Delete my account permanently").performClick()
            assertRecordsRemain()
            compose.onNodeWithText("Delete Permanently").performClick()
            compose.waitUntil(30_000) { login.deleteAccountResult == DeleteAccountResult.Deleted }
            runBlocking {
                assertNull(database.userDao().findById(accountId))
                assertTrue(doctors.observeDoctors().first().isEmpty())
            }
            assertNull(login.currentUserId.value)
        } finally {
            compose.runOnIdle {
                if (login.currentUserId.value == accountId) login.logout()
            }
            runBlocking { database.userDao().deleteById(accountId) }
        }
    }
}
