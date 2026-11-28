package com.phms.app

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.data.VitalSignEntity
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class VitalSignsSearchNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun has(text: String, substring: Boolean = false) =
        compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun dashboardSearchDisplaysTheSignedInOwnersReadingAndLogoutHidesIt() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val identifier = "Search" + UUID.randomUUID().toString().replace("-", "").take(12)
        val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
        val account = runBlocking {
            (UserRepository(database.userDao()).register(
                RegistrationInput("Search", "Tester", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city")
            ) as RegistrationResult.Success).accountId
        }
        try {
            runBlocking {
                database.vitalSignDao().insert(VitalSignEntity(
                    userId = account, type = VitalSignEntity.TYPE_BLOOD_PRESSURE, value1 = 121.0,
                    value2 = 79.5, unit = VitalSignEntity.UNIT_MMHG,
                    recordedAt = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli()
                ))
            }
            compose.runOnIdle { login.submit(identifier, "Health1!") }
            compose.waitUntil(30_000) { has("Dashboard") }
            compose.onNode(hasContentDescription("Open navigation menu")).performClick()
            compose.onNode(hasText("Search") and hasClickAction()).performScrollTo().performClick()
            compose.onNodeWithText("Diet").performClick()
            compose.onNodeWithText("Vital signs").performClick()
            compose.onNode(hasText("Search") and hasClickAction()).performClick()
            compose.waitUntil(10_000) { has("121/79.5 mmHg", substring = true) }
            compose.onNodeWithText("Blood pressure").assertExists()
            compose.onNodeWithText("This category requires the team's record provider.").assertDoesNotExist()

            val keyword = compose.onNode(hasText("Keyword (optional)") and hasSetTextAction())
            keyword.performTextReplacement("no-matching-reading")
            compose.onNode(hasText("Search") and hasClickAction()).performClick()
            compose.waitUntil(10_000) { has("No results found") }
            keyword.assertExists()
            compose.onNodeWithText("Vital signs").assertExists()
            compose.onNodeWithText("121/79.5 mmHg", substring = true).assertDoesNotExist()

            compose.runOnIdle { login.logout() }
            compose.waitUntil(10_000) { has("User ID or email *") }
            compose.onNodeWithText("121/79.5 mmHg", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnIdle { if (login.currentUserId.value == account) login.logout() }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(account))
        }
    }
}
