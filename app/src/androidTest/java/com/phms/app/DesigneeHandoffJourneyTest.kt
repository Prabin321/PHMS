package com.phms.app

import android.accessibilityservice.AccessibilityService
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.monitoring.DesigneeMessageText
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Designee Delivery Stage 4, full journey on the emulator with the REAL composer launcher:
 * Emergency contact → out-of-limit Vital Signs reading → Monitoring alert → the device's own
 * Messages and Gmail apps opened with the prepared message → recorded as HANDED_OFF (never "sent").
 * Uses a fictional contact; nothing is sent (the composers are left without pressing Send). Removes
 * only its own account. Requires an SMS and an e-mail app (Pixel_7 API 37: Google Messages, Gmail).
 */
class DesigneeHandoffJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { fd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
        }

    /** The package of the activity the system currently shows on top (the composer, once opened). */
    private fun topPackage(): String? = shell("dumpsys activity activities").lineSequence()
        .firstOrNull { it.contains("topResumedActivity") || it.contains("mResumedActivity") }
        ?.let { Regex("""u0 ([\w.]+)/""").find(it)?.groupValues?.get(1) }

    private fun waitForTop(pkg: String) {
        val deadline = System.currentTimeMillis() + 15_000
        while (topPackage() != pkg) {
            check(System.currentTimeMillis() < deadline) { "Expected $pkg on top, was ${topPackage()}" }
            Thread.sleep(250)
        }
    }

    /** Every node of the active window (another app's, through UiAutomation's accessibility access; no OCR). */
    private fun activeWindowNodes(): List<android.view.accessibility.AccessibilityNodeInfo> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
        val nodes = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            nodes += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }
        return nodes
    }

    /**
     * Waits until the Messages composer shows [recipient] and has exactly [body] in its message field
     * (read from the accessibility tree), then clears that field so no draft is kept. Never presses Send.
     */
    private fun verifyMessagesPrefillAndDiscardDraft(recipient: String, body: String) {
        val deadline = System.currentTimeMillis() + 15_000
        while (true) {
            val nodes = activeWindowNodes().filter { it.packageName == "com.google.android.apps.messaging" }
            val field = nodes.firstOrNull { it.viewIdResourceName == "com.google.android.apps.messaging:id/compose_message_text" }
            val recipientShown = nodes.any { it.text?.toString()?.contains(recipient) == true }
            if (field?.text?.toString() == body && recipientShown) {
                val clear = android.os.Bundle().apply {
                    putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                field.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, clear) // No retained draft.
                return
            }
            check(System.currentTimeMillis() < deadline) { "Messages did not show the prepared recipient and message" }
            Thread.sleep(250)
        }
    }

    private fun phmsOnTop() = compose.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && topPackage() == "com.phms.app"

    /** Leaves the composer (without sending) and returns to PHMS; Back is pressed only while another app is on top. */
    private fun returnToPhms() {
        repeat(6) {
            if (phmsOnTop()) return
            instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline && !phmsOnTop()) Thread.sleep(200)
        }
        if (!phmsOnTop()) shell("am start -W -n com.phms.app/.MainActivity -f 0x00020000") // FLAG_ACTIVITY_REORDER_TO_FRONT.
        compose.waitUntil(10_000) { compose.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    }

    private fun delivery(database: PhmsDatabase, owner: Long, channel: String) = runBlocking {
        database.monitoringDao().alerts(owner).flatMap { database.monitoringDao().deliveriesForAlert(it.id, owner) }.single { it.delivery.channel == channel }.delivery
    }

    @Test
    fun emergencyContactToVitalAlertToRealComposersRecordedAsHandedOff() {
        val database = PhmsDatabase.get(compose.activity.applicationContext)
        val identifier = "Journey" + UUID.randomUUID().toString().replace("-", "").take(12)
        val accountId = runBlocking {
            (UserRepository(database.userDao()).register(
                RegistrationInput("Journey", "Tester", identifier, "$identifier@example.test", "US", "+1",
                    "202-555-0101", "Health1!", "What is your birth city?", "Test city")
            ) as RegistrationResult.Success).accountId
        }
        val login = ViewModelProvider(compose.activity)[LoginViewModel::class.java]
        try {
            compose.runOnIdle { login.submit(identifier, "Health1!") }
            compose.waitUntil(30_000) { has("Dashboard") }

            // 1. Emergency contact, both channels, with the owner's consent confirmation.
            compose.onNode(hasContentDescription("Open navigation menu")).performClick()
            compose.onNode(hasText("Emergency Contacts") and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { has(EMERGENCY_CONTACTS_EMPTY) }
            compose.onNodeWithText("Add emergency contact").performClick()
            compose.onNode(hasSetTextAction() and hasText("Contact name *")).performTextInput("Journey Contact")
            compose.onNode(hasSetTextAction() and hasText("Phone")).performTextInput("2025550198")
            compose.onNode(hasSetTextAction() and hasText("Email")).performTextInput("journey.contact@example.test")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithText(SMS_CONSENT_LABEL).performScrollTo().performClick()
            compose.onNodeWithText(EMAIL_CONSENT_LABEL).performScrollTo().performClick()
            compose.onNodeWithText("Save contact").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Contact saved.") }
            compose.onNodeWithText("‹ Dashboard").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Readings and limits") }

            // 2. An out-of-limit heart rate through Vital Signs.
            compose.onNodeWithText("Readings and limits").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("No readings saved yet") }
            compose.onNodeWithText("Record").performClick()
            compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
            compose.onNode(hasSetTextAction() and hasText("Heart rate *")).performTextInput("140")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.waitForIdle()
            compose.onNode(hasContentDescription("Unit bpm")).performScrollTo().performClick()
            compose.onNode(hasText("Submit") and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Reading outside your limits") }
            compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
            assertEquals("PENDING", delivery(database, accountId, "DESIGNEE_SMS").state) // Planned with the alert, nothing opened yet.

            // 3. The Monitoring alert and its pending handoffs on the Alerts screen.
            compose.onNodeWithText("Back to Dashboard").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Dashboard") }
            compose.onNodeWithText("Vital and medication alerts").performScrollTo().performClick()
            compose.waitUntil(5_000) { has("Text message to Journey Contact") && has("Email to Journey Contact") }
            assertTrue(has("A Heart rate reading was outside your limits."))

            // 4. SMS: the real Messages app opens with the prepared message; recorded as HANDED_OFF.
            compose.onNodeWithText("Open messaging app").performScrollTo().performClick()
            waitForTop("com.google.android.apps.messaging")
            // The real composer shows the authorized recipient and exactly the generic PHMS message (not sent).
            verifyMessagesPrefillAndDiscardDraft(recipient = "(202) 555-0198", body = DesigneeMessageText.SMS_BODY)
            compose.waitUntil(10_000) { delivery(database, accountId, "DESIGNEE_SMS").resultCode == "HANDED_OFF" }
            returnToPhms()
            compose.waitUntil(5_000) { has("Opened your messaging app with the prepared message. PHMS cannot confirm it was sent.") }

            // 5. E-mail: Android starts the real Gmail app; recorded as HANDED_OFF. (On this emulator Gmail has no
            //    signed-in account and closes its composer at once, so its prefill cannot be inspected here; the
            //    mailto intent's recipient and text are verified in DesigneeHandoffRoomTest. See the verification README.)
            compose.onNodeWithText("Open email app").performScrollTo().performClick()
            waitForTop("com.google.android.gm")
            compose.waitUntil(10_000) { delivery(database, accountId, "DESIGNEE_EMAIL").resultCode == "HANDED_OFF" }
            returnToPhms()

            for (channel in listOf("DESIGNEE_SMS", "DESIGNEE_EMAIL")) {
                val row = delivery(database, accountId, channel)
                assertEquals(listOf("COMPLETED", "HANDED_OFF", "1"), listOf(row.state, row.resultCode, row.attempts.toString()))
            }
            assertTrue(delivery(database, accountId, "LOCAL_NOTIFICATION").resultCode != "HANDED_OFF") // The owner's notification is a separate path.
            compose.waitUntil(5_000) { !has("Open messaging app") && !has("Open email app") } // Not offered twice.

            compose.runOnIdle { login.logout() }
            compose.waitUntil(5_000) { has("User ID or email *") }
            assertTrue(!has("Journey Contact"))
        } finally {
            compose.runOnIdle { if (login.currentUserId.value == accountId) login.logout() }
            database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(accountId))
        }
    }
}
