package com.phms.app.acceptance

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import com.phms.app.MainActivity
import com.phms.app.MedicationReminderEngine
import com.phms.app.ReminderAlarms
import com.phms.app.ReminderNotifier
import com.phms.app.ReminderPost
import com.phms.app.acceptance.AcceptanceSupport.has
import com.phms.app.acceptance.AcceptanceSupport.openFromDrawer
import com.phms.app.acceptance.AcceptanceSupport.signIn
import com.phms.app.acceptance.AcceptanceSupport.signOut
import com.phms.app.acceptance.AcceptanceSupport.waitFor
import com.phms.app.data.AlertDeliveryStore
import com.phms.app.data.CareRecord
import com.phms.app.data.MedicationDoses
import com.phms.app.data.OwnerNotificationProcessor
import com.phms.app.data.ReminderSchedule
import com.phms.app.monitoring.AlertType
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.HoldingWorkManager
import com.phms.app.monitoring.NO_ALERTS
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Increment 2 acceptance journey, MED-001 / MED-003 / MED-004 / MED-005 / MON-003 (owner part), in
 * one app session: a dose is created on the real Medication screen with a valid schedule; its
 * reminder fires (the real engine, with Android's notification and alarm services stood in) and is
 * counted; taking it records no missed-dose alert and stops its reminders; a second dose recorded
 * missed creates exactly one Monitoring alert, shown on Alerts and posted by the real notification
 * processor; duplicate callbacks change nothing; another account sees nothing; and deleting the
 * account removes the doses, alerts and deliveries.
 *
 * Fictional accounts and medicine names only. MED-002 / MON-002 (interaction checks) and designee
 * delivery do not exist and are not tested here.
 */
class MedicationMonitoringAcceptanceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val db get() = AcceptanceSupport.database
    private val missedAlertText = "A scheduled dose was recorded as missed."

    private class RecordingReminders : ReminderNotifier, ReminderAlarms {
        val shown = mutableListOf<Long>()
        val armed = mutableMapOf<Long, Long>()
        override fun canNotify() = true
        override fun show(doseId: Long): ReminderPost { shown += doseId; return ReminderPost.Posted }
        override fun cancel(doseId: Long) { shown -= doseId }
        override fun activeDoseIds() = shown.toSet()
        override fun schedule(doseId: Long, atMillis: Long) { armed[doseId] = atMillis }
    }

    private fun open(owner: Long) = runBlocking { db.careDao().pending() }.filter { it.userId == owner }

    private fun addDose(name: String) {
        compose.onNodeWithText("Add medication record").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Medicine name")).performTextInput(name)
        compose.onNode(hasSetTextAction() and hasText("Prescribed dosage (as recorded)")).performTextInput("1 tablet (fictional)")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Review and save").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.has(com.phms.app.SAVE_SCHEDULE) || compose.has(com.phms.app.VERIFY_AND_SAVE) }
        assertTrue(compose.has(com.phms.app.INTERACTION_REVIEW_TITLE) && compose.has("PHMS demo interactions v1"))
        compose.onNodeWithText(if (compose.has(com.phms.app.SAVE_SCHEDULE)) com.phms.app.SAVE_SCHEDULE else com.phms.app.VERIFY_AND_SAVE).performClick()
        compose.waitFor("Schedule saved")
    }

    @Test
    fun doseCreationReminderTakenMissedAlertNotificationIsolationAndCleanup() {
        // The screen's default reminder time is five minutes ahead, today; skip just before midnight.
        assumeTrue(LocalTime.now().isBefore(LocalTime.of(23, 45)))
        HoldingWorkManager.install(AcceptanceSupport.context)
        AcceptanceSupport.grantNotifications() // So the post-save permission request returns at once.
        val (alice, aliceLogin) = AcceptanceSupport.register("AccMedA")
        val (bob, bobLogin) = AcceptanceSupport.register("AccMedB")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.signIn(scenario, aliceLogin, alice)

                // 6. Create a dose with a valid schedule on the real Medication screen.
                compose.openFromDrawer("Medication", expect = "Add medication record")
                compose.waitFor("No medication records yet.")
                addDose("Demo Medicine A")
                compose.waitUntil(10_000) { open(alice).size == 1 }
                val first: CareRecord = open(alice).single()
                assertEquals(MedicationDoses.RECORDED, first.status)
                assertTrue(ReminderSchedule.decode(first.details) != null)

                // 7. Its reminder fires (the real engine at the dose time) and is counted in the row.
                val reminders = RecordingReminders()
                val engine = MedicationReminderEngine(db, reminders, reminders, { first.created })
                assertEquals(MedicationReminderEngine.Outcome.REMINDED, runBlocking { engine.fire(first.id) })
                assertEquals(1, ReminderSchedule.decode(open(alice).single().details)!!.remindersSent)

                // 8. Recorded taken on the screen: no missed-dose alert; later reminders stop.
                compose.onNodeWithText("Record taken").performScrollTo().performClick()
                compose.waitFor(MedicationDoses.TAKEN_SELF_REPORTED)
                assertTrue(runBlocking { db.monitoringDao().alerts(alice) }.isEmpty())
                assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, runBlocking { engine.fire(first.id) })

                // 9. A second dose recorded missed: exactly one Monitoring alert, committed with the status.
                addDose("Demo Medicine B")
                compose.waitUntil(10_000) { open(alice).size == 1 } // The first dose is finished; only B is open.
                val second = open(alice).single()
                compose.onNodeWithText("Record missed").performScrollTo().performClick()
                compose.waitFor(MedicationDoses.MISSED_SELF_REPORTED)
                val alerts = runBlocking { db.monitoringDao().alerts(alice) }
                assertEquals(listOf(AlertType.MISSED_DOSE.code), alerts.map { it.type })
                assertEquals("v1:missed-dose:${second.id}", alerts.single().eventKey)

                // 11. Duplicate callbacks change nothing.
                assertEquals(MedicationDoses.Finish.AlreadyFinished,
                    runBlocking { MedicationDoses.finish(db, second.id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, System.currentTimeMillis()) })
                assertEquals(MedicationReminderEngine.Outcome.NOT_OPEN, runBlocking { engine.fire(second.id) })
                assertEquals(1, runBlocking { db.monitoringDao().alerts(alice) }.size)
                val delivery = runBlocking { db.monitoringDao().deliveriesForAlert(alerts.single().id, alice) }.single().delivery

                // 10. Shown on Alerts (no medicine name) and posted by the real notification processor.
                compose.onNodeWithText("‹ Dashboard").performScrollTo().performClick()
                compose.waitFor("Dashboard")
                compose.onNodeWithText("Vital and medication alerts").performScrollTo().performClick()
                compose.waitFor(missedAlertText)
                assertTrue(!compose.has("Demo Medicine B"))
                val notifier = AcceptanceSupport.RecordingNotifier()
                runBlocking { OwnerNotificationProcessor(db, notifier).run() }
                assertTrue(delivery.id in notifier.posted)
                assertTrue(runBlocking { AlertDeliveryStore(db).record(delivery.id) }!!.state is DeliveryState.Completed)
                compose.onNodeWithText("Back to Dashboard").performClick()
                compose.waitFor("Dashboard")

                // 12. Logout and account switch: Bob sees none of Alice's doses or alerts.
                compose.signOut(scenario)
                assertTrue(!compose.has("Demo Medicine") && !compose.has(missedAlertText))
                compose.signIn(scenario, bobLogin, bob)
                compose.openFromDrawer("Medication", expect = "Add medication record")
                compose.waitFor("No medication records yet.")
                assertTrue(!compose.has("Demo Medicine"))
                compose.onNodeWithText("‹ Dashboard").performScrollTo().performClick()
                compose.waitFor("Dashboard")
                compose.onNodeWithText("Vital and medication alerts").performScrollTo().performClick()
                compose.waitFor(NO_ALERTS)
                compose.onNodeWithText("Back to Dashboard").performClick()
                compose.waitFor("Dashboard")
                compose.signOut(scenario)

                // 13. Account deletion removes doses, alerts and deliveries.
                compose.signIn(scenario, aliceLogin, alice)
                compose.openFromDrawer("Settings", expect = "Delete Account")
                compose.onNodeWithText("Delete Account").performClick()
                compose.onNode(hasSetTextAction() and hasText("Current password *")).performTextInput(AcceptanceSupport.PASSWORD)
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithText("Delete my account permanently").performClick()
                compose.waitUntil(15_000) { runBlocking { db.userDao().findById(alice) } == null }
                val raw = db.openHelper.writableDatabase
                for (table in listOf("care_records", "alerts")) {
                    raw.query("SELECT COUNT(*) FROM $table WHERE userId = $alice").use { it.moveToFirst(); assertEquals(table, 0, it.getInt(0)) }
                }
                assertTrue(runBlocking { db.monitoringDao().delivery(delivery.id) } == null)
                assertEquals(MedicationReminderEngine.Outcome.GONE, runBlocking { engine.fire(second.id) }) // A leftover alarm is a no-op.
            }
        } finally {
            AcceptanceSupport.endSession()
            AcceptanceSupport.remove(alice, bob)
        }
    }
}
