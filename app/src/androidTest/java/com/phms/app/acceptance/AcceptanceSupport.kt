package com.phms.app.acceptance

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.LoginViewModel
import com.phms.app.MainActivity
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking

/**
 * Shared steps for the Increment 2 acceptance journeys: fictional test accounts, sign-in through
 * the app's single LoginViewModel session, drawer navigation, and a recording notifier for the
 * real background processor (so no real notification is posted by the tests).
 */
internal object AcceptanceSupport {
    const val PASSWORD = "Health1!"

    val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    val database: PhmsDatabase get() = PhmsDatabase.get(context)

    /** A fictional account (example.test addresses, 202-555 numbers). Returns its id and login. */
    fun register(prefix: String): Pair<Long, String> = runBlocking {
        val login = prefix + UUID.randomUUID().toString().replace("-", "").take(8)
        val id = (UserRepository(database.userDao()).register(
            RegistrationInput("Test", prefix, login, "$login@example.test", "US", "+1",
                "202-555-0101", PASSWORD, "What is your birth city?", "Test city")
        ) as RegistrationResult.Success).accountId
        id to login
    }

    /** Ends any process-wide session (through a short-lived activity) so no later test inherits it. */
    fun endSession() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val vm = loginViewModel(scenario)
            scenario.onActivity { if (vm.currentUserId.value != null) vm.logout() }
        }
    }

    /** Removes only the given accounts (cascades). Safe if already deleted. */
    fun remove(vararg ids: Long) {
        for (id in ids) database.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(id))
    }

    fun grantNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun ComposeTestRule.has(text: String) = onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** Visible texts, for a useful failure message (fictional test data only). */
    fun ComposeTestRule.visibleTexts(): String = onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes()
        .flatMap { root -> collect(root) }.joinToString(" | ").take(1_500)

    private fun collect(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        (node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.map { it.text } ?: emptyList()) +
            node.children.flatMap { collect(it) }

    fun ComposeTestRule.waitFor(text: String, millis: Long = 10_000) {
        try {
            waitUntil(millis) { has(text) }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("'$text' not shown. Visible: ${visibleTexts()}", timeout)
        }
    }

    fun loginViewModel(scenario: ActivityScenario<MainActivity>): LoginViewModel {
        lateinit var vm: LoginViewModel
        scenario.onActivity { vm = ViewModelProvider(it)[LoginViewModel::class.java] }
        return vm
    }

    /**
     * Signs in [login] (account [id]). The app's session is process-wide, so any session left by an
     * earlier test is ended first, and this waits until [id] itself is the signed-in account.
     */
    fun ComposeTestRule.signIn(scenario: ActivityScenario<MainActivity>, login: String, id: Long) {
        val vm = loginViewModel(scenario)
        scenario.onActivity { if (vm.currentUserId.value != null) vm.logout() }
        waitUntil(10_000) { vm.currentUserId.value == null }
        scenario.onActivity { vm.submit(login, PASSWORD) }
        waitUntil(30_000) { vm.currentUserId.value == id && has("Dashboard") }
    }

    fun ComposeTestRule.signOut(scenario: ActivityScenario<MainActivity>) {
        val vm = loginViewModel(scenario)
        scenario.onActivity { vm.logout() }
        waitUntil(10_000) { !has("Dashboard") }
    }

    /** Opens a drawer destination by its label and waits for [expect] on the destination screen. */
    fun ComposeTestRule.openFromDrawer(label: String, expect: String) {
        onNode(hasContentDescription("Open navigation menu")).performClick()
        waitForIdle()
        // Only drawer items: a node whose own text is exactly the label (dashboard cards also contain a detail line).
        val item = androidx.compose.ui.test.SemanticsMatcher("drawer item $label") { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.map { it.text } == listOf(label) ||
                node.children.flatMap { child -> child.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.map { it.text } ?: emptyList() } == listOf(label)
        }
        val matches = onAllNodes(item and hasClickAction()).fetchSemanticsNodes()
        check(matches.isNotEmpty()) { "No drawer item $label. Visible: ${visibleTexts()}" }
        val target = onAllNodes(item and hasClickAction())[matches.size - 1] // The drawer is drawn last, on top.
        try {
            target.performScrollTo() // Lower drawer items (Settings) start off screen.
        } catch (_: AssertionError) {
            // Not in a scrollable container: already visible.
        }
        target.performClick()
        waitFor(expect)
    }

    /** Stands in for Android's NotificationManager for the real OwnerNotificationProcessor. */
    class RecordingNotifier : OwnerNotifier {
        val posted: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        override fun availability() = NotificationAvailability.AVAILABLE
        override fun post(deliveryId: Long): PostResult { posted += deliveryId; return PostResult.Posted }
        override fun activeDeliveryIds(): Set<Long> = synchronized(posted) { posted.toSet() }
        override fun cancel(deliveryId: Long) { posted -= deliveryId }
    }
}
