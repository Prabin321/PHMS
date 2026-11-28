package com.phms.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.phms.app.data.CareRecord
import com.phms.app.data.CommunicationRepository
import com.phms.app.data.DoctorEntity
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationRepository
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.newInMemoryPhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.monitoring.AlertsScreen
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.ui.theme.PHMSTheme
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Mark's Medication and Communication screens on the session contract, with a test-only session. */
class MedicationCommunicationScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L
    private var bob = 0L
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceMedUi1"))
        bob = db.userDao().insert(testUser("BobMedUi001"))
    }

    @After
    fun tearDown() = db.close()

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun dose(owner: Long, title: String) = runBlocking {
        db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = title,
            details = ReminderSchedule("1 tablet", "Once", LocalTime.NOON, LocalDate.now(), LocalDate.now()).encode(),
            status = MedicationDoses.RECORDED, created = now - 60_000))
    }

    private fun bind(owner: Long): SessionBinding {
        session.login(owner)
        return checkNotNull(SessionBinding.of(session, owner))
    }

    @Test
    fun medicationShowsOnlyTheOwnersDosesAndClearsOnLogoutSwitchAndReLogin() {
        dose(alice, "Alice Medicine")
        dose(bob, "Bob Medicine")
        val repository = MedicationRepository(db, bind(alice))
        compose.setContent { PHMSTheme { MedicationScreen(repository, onExit = {}) } }
        compose.waitUntil(5_000) { has("Alice Medicine") }
        assertTrue(!has("Bob Medicine"))
        session.logout()
        compose.waitUntil(5_000) { has(MEDICATION_SESSION_ENDED) }
        assertTrue(!has("Alice Medicine"))
        session.login(bob) // Another account, and later a new login to Alice, never reactivate it.
        compose.waitForIdle()
        assertTrue(!has("Alice Medicine") && !has("Bob Medicine"))
        session.logout()
        session.login(alice)
        compose.waitForIdle()
        assertTrue(!has("Alice Medicine") && has(MEDICATION_SESSION_ENDED))
    }

    @Test
    fun recordingAMissedDoseShowsItInAlertsAndAFailureIsReportedNotHidden() {
        val id = dose(alice, "Alice Medicine")
        val binding = bind(alice)
        var showAlerts by mutableStateOf(false)
        val medication = MedicationRepository(db, binding)
        val alerts = MonitoringRepository(db, binding)
        compose.setContent {
            PHMSTheme {
                if (showAlerts) AlertsScreen(alerts, onExit = {}, notificationCard = {}) else MedicationScreen(medication, onExit = {})
            }
        }
        compose.waitUntil(5_000) { has("Alice Medicine") }
        // First attempt: storage fails, so the dose must stay open and the user sees an error.
        db.openHelper.writableDatabase.execSQL("ALTER TABLE alerts RENAME TO alerts_unavailable")
        compose.onNodeWithText("Record missed").performScrollTo().performClick()
        compose.waitUntil(5_000) { has(MEDICATION_UPDATE_FAILED) }
        db.openHelper.writableDatabase.execSQL("ALTER TABLE alerts_unavailable RENAME TO alerts")
        assertEquals(MedicationDoses.RECORDED, runBlocking { db.careDao().byId(id)!!.status })
        compose.onNodeWithText("Record missed").performScrollTo().performClick()
        compose.waitUntil(5_000) { has(MedicationDoses.MISSED_SELF_REPORTED) }
        showAlerts = true
        compose.waitUntil(5_000) { has("A scheduled dose was recorded as missed.") }
        assertTrue(!has("Alice Medicine")) // The alert never names the medicine.
    }

    @Test
    fun aDoseSavedWhoseAlarmFailsIsReportedAsSavedAndNotOfferedForResaving() {
        // Pre-grant so the post-save permission request returns at once instead of covering the screen.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val repository = MedicationRepository(db, bind(alice))
        val failingAlarms = object : ReminderControls {
            override fun scheduled(dose: CareRecord) = throw IllegalStateException("AlarmManager unavailable")
            override fun afterFinish(doseId: Long, next: CareRecord?) = Unit
        }
        compose.setContent { PHMSTheme { MedicationScreen(repository, onExit = {}, reminders = { failingAlarms }) } }
        compose.onNodeWithText("Add medication record").performClick()
        compose.onNode(androidx.compose.ui.test.hasSetTextAction() and hasText("Medicine name")).performTextInput("Saved Medicine")
        compose.onNode(androidx.compose.ui.test.hasSetTextAction() and hasText("Prescribed dosage (as recorded)")).performTextInput("1 tablet")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Review and save").performScrollTo().performClick()
        compose.waitUntil(5_000) { has(SAVE_SCHEDULE) } // The only medicine: nothing to compare.
        compose.onNodeWithText(SAVE_SCHEDULE).performClick()
        compose.waitUntil(5_000) { has(MEDICATION_SAVED_REMINDER_PENDING) }
        assertTrue(!has(MEDICATION_SAVE_FAILED)) // The commit succeeded: never "could not save".
        assertTrue(!has("Review and save")) // The form is closed, so the same dose is not saved twice.
        assertEquals(1, runBlocking { db.careDao().pending() }.count { it.userId == alice && it.title == "Saved Medicine" })
    }

    @Test
    fun communicationListsValidatedAlertsGenericallyAndClearsOnLogout() {
        val id = dose(alice, "Alice Medicine")
        runBlocking {
            db.doctorDao().insert(DoctorEntity(userId = alice, name = "Dr. Alice", phone = null, email = "dr.alice@example.test"))
            db.doctorDao().insert(DoctorEntity(userId = bob, name = "Dr. Bob", phone = null, email = "dr.bob@example.test"))
            MedicationDoses.finish(db, id, alice, MedicationDoses.MISSED_UNACKNOWLEDGED, now)
        }
        val repository = CommunicationRepository(db, bind(alice))
        compose.setContent { PHMSTheme { CommunicationScreen(repository, onExit = {}) } }
        compose.waitUntil(5_000) { has("Dr. Alice") && has("Missed dose") }
        assertTrue(!has("Dr. Bob"))
        assertTrue(!has("PHMS alert 1") && !has("Alice Medicine")) // No database ids or medicine names.
        assertTrue(has("Nothing is sent automatically"))
        session.logout()
        compose.waitUntil(5_000) { has(COMMUNICATION_SESSION_ENDED) }
        assertTrue(!has("Dr. Alice") && !has("Missed dose"))
    }
    @Test
    fun finalTakenDoseShowsPrescriptionComplete() {
        val id = dose(alice, "Demo Medicine")
        val repository = MedicationRepository(db, bind(alice))
        runBlocking { repository.markTaken(id, now) }
        compose.setContent { PHMSTheme { MedicationScreen(repository, onExit = {}) } }
        compose.waitUntil(5_000) { has("Prescription complete") }
        assertTrue(has("Taken (self-reported)"))
    }

    @Test
    fun openingRecordedReplyMarksItRead() {
        val repository = CommunicationRepository(db, bind(alice))
        val id = runBlocking { repository.recordReply("Demo reply", "Fictional response") }
        compose.setContent { PHMSTheme { CommunicationScreen(repository, onExit = {}) } }
        compose.waitUntil(5_000) { has("Demo reply") }
        compose.onNodeWithText("Open reply").performScrollTo().performClick()
        compose.waitUntil(5_000) { has("Fictional response") }
        assertEquals("Read", runBlocking { db.careDao().find(id, alice) }!!.status)
    }

}
