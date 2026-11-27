package com.phms.app.acceptance

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import com.phms.app.MainActivity
import com.phms.app.acceptance.AcceptanceSupport.has
import com.phms.app.acceptance.AcceptanceSupport.openFromDrawer
import com.phms.app.acceptance.AcceptanceSupport.signIn
import com.phms.app.acceptance.AcceptanceSupport.signOut
import com.phms.app.acceptance.AcceptanceSupport.waitFor
import com.phms.app.data.AlertDeliveryStore
import com.phms.app.data.OwnerNotificationProcessor
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.HoldingWorkManager
import com.phms.app.monitoring.NO_ALERTS
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Increment 2 acceptance journey, VIT-001 / VIT-004 / MON-004 (owner part), in one app session:
 * a signed-in user records an out-of-limit reading on the real Vital Signs screen; the reading,
 * alert and owner delivery are committed together; the alert appears on the authenticated Alerts
 * screen; the real notification processor posts it; dismissing it persists; another account sees
 * none of it; and deleting the account from Settings removes all of it.
 *
 * Fictional accounts only; the app's test-install database is used and the accounts are removed.
 * A holding WorkManager keeps background work from running, and a recording notifier stands in for
 * Android's NotificationManager, so no real notification is posted.
 */
class VitalSignsMonitoringAcceptanceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val db get() = AcceptanceSupport.database
    private val alertText = "A Heart rate reading was outside your limits."

    private fun count(sql: String) = db.openHelper.writableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun outOfLimitReadingToAlertToNotificationToDismissalAndCleanup() {
        HoldingWorkManager.install(AcceptanceSupport.context)
        val (alice, aliceLogin) = AcceptanceSupport.register("AccVitA")
        val (bob, bobLogin) = AcceptanceSupport.register("AccVitB")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.signIn(scenario, aliceLogin, alice)

                // 1. Record an out-of-limit heart rate on the real Vital Signs screen.
                compose.onNodeWithText("Readings and limits").performScrollTo().performClick()
                compose.waitFor("No readings saved yet")
                compose.onNodeWithText("Record").performClick()
                compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
                compose.onNode(hasSetTextAction() and hasText("Heart rate *")).performTextInput("140")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.waitForIdle()
                compose.onNode(hasContentDescription("Unit bpm")).performScrollTo().performClick()
                compose.onNode(hasText("Submit") and hasClickAction()).performScrollTo().performClick()
                compose.waitFor("Reading outside your limits")
                compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()

                // 2. Reading, alert and owner delivery committed together (one each, for this account only).
                assertEquals(1, count("SELECT COUNT(*) FROM vital_signs WHERE userId = $alice AND outOfLimit = 1"))
                val alert = runBlocking { db.monitoringDao().alerts(alice) }.single()
                val delivery = runBlocking { db.monitoringDao().deliveriesForAlert(alert.id, alice) }.single().delivery
                assertEquals("PENDING", delivery.state)
                assertEquals("LOCAL_NOTIFICATION", delivery.channel)

                // 3. The alert appears on the authenticated Alerts screen.
                compose.onNodeWithText("Back to Dashboard").performScrollTo().performClick()
                compose.waitFor("Dashboard")
                compose.onNodeWithText("Vital and medication alerts").performScrollTo().performClick()
                compose.waitFor(alertText)

                // 4. The real notification processor posts this owner delivery (generic text; Android stand-in).
                val notifier = AcceptanceSupport.RecordingNotifier()
                runBlocking { OwnerNotificationProcessor(db, notifier).run() }
                assertTrue(delivery.id in notifier.posted)
                val state = runBlocking { AlertDeliveryStore(db).record(delivery.id) }!!.state
                assertTrue(state is DeliveryState.Completed && state.outcome == DeliveryOutcome.PostedLocally)

                // 5. Dismissing on the screen persists, and the alert leaves the list.
                compose.onNode(hasContentDescription("Dismiss:", substring = true)).performClick()
                compose.waitUntil(5_000) { runBlocking { db.monitoringDao().alerts(alice) }.single().dismissedAt != null }
                compose.waitUntil(5_000) { !compose.has(alertText) }
                assertNotNull(runBlocking { db.monitoringDao().alerts(alice) }.single().seenAt) // Dismissed implies seen.

                // 12. Account switch: Bob sees none of Alice's readings or alerts.
                compose.onNodeWithText("Back to Dashboard").performClick()
                compose.waitFor("Dashboard")
                compose.signOut(scenario)
                assertTrue(!compose.has(alertText))
                compose.signIn(scenario, bobLogin, bob)
                compose.onNodeWithText("Vital and medication alerts").performScrollTo().performClick()
                compose.waitFor(NO_ALERTS)
                compose.onNodeWithText("Show dismissed").performClick()
                compose.waitForIdle()
                assertTrue(!compose.has(alertText))
                compose.onNodeWithText("Back to Dashboard").performClick()
                compose.waitFor("Dashboard")
                compose.signOut(scenario)

                // 13. Alice deletes her account from Settings: every owner-scoped record goes with it.
                compose.signIn(scenario, aliceLogin, alice)
                compose.openFromDrawer("Settings", expect = "Delete Account")
                compose.onNodeWithText("Delete Account").performClick()
                compose.onNode(hasSetTextAction() and hasText("Current password *")).performTextInput(AcceptanceSupport.PASSWORD)
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithText("Delete my account permanently").performClick()
                compose.waitUntil(15_000) { runBlocking { db.userDao().findById(alice) } == null }
                assertEquals(0, count("SELECT COUNT(*) FROM vital_signs WHERE userId = $alice"))
                assertEquals(0, count("SELECT COUNT(*) FROM alerts WHERE userId = $alice"))
                assertNull(runBlocking { db.monitoringDao().delivery(delivery.id) })
                assertEquals(0, count("SELECT COUNT(*) FROM alert_deliveries d LEFT JOIN alerts a ON a.id = d.alertId WHERE a.id IS NULL"))
                compose.waitUntil(10_000) { !compose.has("Dashboard") }
            }
        } finally {
            AcceptanceSupport.endSession()
            AcceptanceSupport.remove(alice, bob)
        }
    }
}
