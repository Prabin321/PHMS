package com.phms.app.manual

import android.graphics.Bitmap
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.LoginViewModel
import com.phms.app.MainActivity
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Manual visual check (not run by Gradle: `@ManualOnly` is excluded with `notAnnotation`). Run with
 * `-e phmsLayoutCheck screenshots` after setting the device font scale / display size. Saves
 * full-screen screenshots (including the keyboard) to the app's cache dir `layout-check/`.
 * Uses a temporary account and deletes it afterwards.
 */
@ManualOnly
class VitalSignsLayoutCheck {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun shot(name: String) {
        compose.waitForIdle()
        Thread.sleep(800)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val dir = File(compose.activity.cacheDir, "layout-check").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun captureVitalSignsScreens() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phmsLayoutCheck") == "screenshots")
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val identifier = "Layout" + UUID.randomUUID().toString().replace("-", "").take(10)
        val accountId = runBlocking {
            (UserRepository(database.userDao()).register(
                RegistrationInput("Layout", "Check", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city")
            ) as RegistrationResult.Success).accountId
        }
        val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
        try {
            compose.runOnIdle { login.submit(identifier, "Health1!") }
            compose.waitUntil(30_000) { has("Dashboard") }
            shot("1-dashboard")
            compose.onNodeWithText("Readings and limits").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("No readings saved yet") }
            compose.onNodeWithText("Record").performClick()
            compose.waitForIdle()
            shot("2-record-form-top")
            compose.onNode(hasText("Time (HH:MM) *") and hasSetTextAction()).performScrollTo()
            shot("3-record-form-date-time")
            compose.onNode(hasText("Systolic *") and hasSetTextAction()).performScrollTo().performClick()
            Thread.sleep(1500) // Keyboard animation.
            shot("4-keyboard-open")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNode(hasText("Submit") and hasClickAction()).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNode(hasText("Systolic *") and hasSetTextAction()).performScrollTo()
            shot("5-validation-errors")
            compose.onNodeWithText("Limits").performClick()
            compose.waitForIdle()
            shot("6-limits")
        } finally {
            compose.runOnIdle { if (login.currentUserId.value == accountId) login.logout() }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(accountId))
        }
    }
}
