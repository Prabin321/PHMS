package com.phms.app

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import com.phms.app.data.DesigneeRecords
import com.phms.app.data.DesigneeRepository
import com.phms.app.data.DesigneeValidation
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.data.newInMemoryPhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.ui.theme.PHMSTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Designee Delivery Stage 2: the Emergency Contacts screen on an in-memory database (fictional contacts). */
class EmergencyContactsScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceScreen1"))
        session.login(alice)
        val repository = DesigneeRepository(db, checkNotNull(SessionBinding.of(session, alice)))
        compose.setContent { PHMSTheme { EmergencyContactsScreen(repository, onExit = {}) } }
    }

    @After
    fun tearDown() {
        session.logout()
        db.close()
    }

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))

    private fun stored() = runBlocking { db.careDao().designees(alice) }.mapNotNull(DesigneeRecords::decode)

    private fun save() {
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Save contact").performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun emptyStateValidationAndConsentConfirmation() {
        compose.waitUntil(5_000) { has(EMERGENCY_CONTACTS_EMPTY) }
        assertTrue(has(EMERGENCY_CONTACTS_NOTE))
        compose.onNodeWithText("Add emergency contact").performClick()
        assertTrue(has(CONSENT_NOTE) && has(SMS_CONSENT_LABEL) && has(EMAIL_CONSENT_LABEL))
        save()
        compose.waitUntil(5_000) { has(DesigneeValidation.NAME_REQUIRED) }
        assertTrue(has(DesigneeValidation.CONTACT_REQUIRED))
        // Consent to text messages without a phone number is refused.
        field("Contact name *").performTextInput("Demo Contact")
        field("Email").performTextInput("demo.contact@example.test")
        compose.onNodeWithText(SMS_CONSENT_LABEL).performScrollTo().performClick()
        save()
        compose.waitUntil(5_000) { has(DesigneeValidation.SMS_NEEDS_PHONE) }
        assertTrue(stored().isEmpty())
        // E-mail only, with the owner's confirmation.
        compose.onNodeWithText(SMS_CONSENT_LABEL).performScrollTo().performClick()
        compose.onNodeWithText(EMAIL_CONSENT_LABEL).performScrollTo().performClick()
        save()
        compose.waitUntil(5_000) { has("Contact saved.") }
        val contact = stored().single()
        assertTrue(contact.emailAllowed && !contact.smsAllowed && contact.phoneE164 == null)
        assertTrue(has("Demo Contact") && has("Email: agreed (confirmed by you)") && has("Text messages: no phone number"))
    }

    @Test
    fun addEditRevokeAndDeleteThroughTheScreen() {
        compose.waitUntil(5_000) { has(EMERGENCY_CONTACTS_EMPTY) }
        compose.onNodeWithText("Add emergency contact").performClick()
        field("Contact name *").performTextInput("Demo Contact")
        field("Phone").performTextInput("2025550101")
        compose.onNodeWithText(SMS_CONSENT_LABEL).performScrollTo().performClick()
        save()
        compose.waitUntil(5_000) { has("Contact saved.") }
        assertEquals("+12025550101", stored().single().phoneE164)
        assertTrue(has("Text messages: agreed (confirmed by you)") && has("Email: no email address"))

        compose.onNodeWithText("Edit").performClick()
        field("Contact name *").performTextClearance()
        field("Contact name *").performTextInput("Demo Renamed")
        save()
        compose.waitUntil(5_000) { has("Demo Renamed") && has("Contact saved.") }
        assertTrue(stored().single().smsAllowed) // Renaming keeps consent.

        compose.onNodeWithText("Revoke").performClick()
        compose.onNode(hasText("Revoke") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { has("Revoked: no alerts are offered to this contact") }
        assertTrue(stored().single().revoked && has("Text messages: not allowed"))

        compose.onNodeWithText("Delete").performClick()
        compose.onNode(hasText("Delete contact") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { has(EMERGENCY_CONTACTS_EMPTY) }
        assertTrue(stored().isEmpty())
    }

    @Test
    fun aDuplicateIsRefusedAndNothingIsShownAfterLogout() {
        runBlocking { DesigneeRepository(db, checkNotNull(SessionBinding.of(session, alice))).add(
            com.phms.app.data.DesigneeInput("Demo Contact", "", "US", "demo.contact@example.test", false, true)) }
        compose.waitUntil(5_000) { has("Demo Contact") }
        compose.onNodeWithText("Add emergency contact").performClick()
        field("Contact name *").performTextInput("Second")
        field("Email").performTextInput("DEMO.contact@example.test")
        save()
        compose.waitUntil(5_000) { has(CONTACT_DUPLICATE) }
        assertEquals(1, stored().size)

        compose.runOnIdle { session.logout() }
        compose.waitUntil(5_000) { has(CONTACT_SESSION_ENDED) }
        assertTrue(!has("Demo Contact") && !has("demo.contact@example.test"))
    }
}

/** The drawer's Emergency Contacts entry is a working destination (no longer "Coming soon"). Removes only its own account. */
class EmergencyContactsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theDrawerOpensEmergencyContactsAndLogoutHidesThem() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val identifier = "Contacts" + UUID.randomUUID().toString().replace("-", "").take(12)
        val accountId = runBlocking {
            (UserRepository(database.userDao()).register(
                RegistrationInput("Contact", "Tester", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city")
            ) as RegistrationResult.Success).accountId
        }
        val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
        try {
            compose.runOnIdle { login.submit(identifier, "Health1!") }
            compose.waitUntil(30_000) { has("Dashboard") }
            compose.onNode(hasContentDescription("Open navigation menu")).performClick()
            assertTrue(!has("Emergency Contacts · Coming soon"))
            compose.onNode(hasText("Emergency Contacts") and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { has(EMERGENCY_CONTACTS_EMPTY) }
            compose.onNodeWithText("Add emergency contact").performClick()
            compose.onNode(hasSetTextAction() and hasText("Contact name *")).performTextInput("Navigation Contact")
            compose.onNode(hasSetTextAction() and hasText("Email")).performTextInput("navigation.contact@example.test")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithText("Save contact").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Navigation Contact") && has("Contact saved.") }

            compose.runOnIdle { login.logout() }
            compose.waitUntil(5_000) { has("User ID or email *") }
            assertTrue(!has("Navigation Contact"))
        } finally {
            compose.runOnIdle { if (login.currentUserId.value == accountId) login.logout() }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(accountId))
        }
    }
}
