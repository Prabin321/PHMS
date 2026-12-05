package com.phms.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun tearDown() {
        session.logout()
        db.close()
    }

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
    fun simulationCommitsUnreadBeforePostingPrivateAndroidNotificationAndPersistsReadOnRelaunch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val repository = communicationWithDoctor()
        var show by mutableStateOf(true)
        try {
            compose.setContent {
                PHMSTheme {
                    if (show) CommunicationScreen(repository, onExit = {}, postSimulatedReplyNotification = { context, id, binding ->
                        // Query Room from inside the post hook to prove notification follows the committed insert.
                        assertEquals("Unread", repliesFor(alice).single().status)
                        DoctorReplyNotification.post(context, id, binding)
                    })
                }
            }
            clickCommunication("Simulate incoming doctor reply")
            compose.waitUntil(5_000) { has("Simulated reply saved in Communication.") }
            compose.waitUntil(5_000) { replyNoticeTags(manager).size == 1 }
            val notice = manager.activeNotifications.single { it.tag in replyNoticeTags(manager) }.notification
            assertEquals("New reply from doctor", notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("A simulated doctor reply is available in Communication.",
                notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(Notification.VISIBILITY_SECRET, notice.visibility)
            assertNull(notice.contentIntent)

            clickCommunication("Open reply")
            compose.waitUntil(5_000) { has("This is a fictional reply for the PHMS demonstration.") }
            assertEquals("Read", repliesFor(alice).single().status)
            compose.waitUntil(5_000) { replyNoticeTags(manager).isEmpty() }
            compose.runOnIdle { show = false }
            compose.waitForIdle()
            compose.runOnIdle { show = true }
            compose.waitUntil(5_000) { has("Simulated reply from Dr. Alice") && has("Read") }
            assertEquals("Read", repliesFor(alice).single().status)
        } finally {
            replyNoticeTags(manager).forEach { manager.cancel(it, DoctorReplyNotification.ID) }
        }
    }

    @Test
    fun simulationSaveFailureDoesNotAttemptNotification() {
        val repository = communicationWithDoctor()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_demo_reply BEFORE INSERT ON care_records " +
                "WHEN NEW.kind = 'communication' BEGIN SELECT RAISE(ABORT, 'test'); END"
        )
        var attempts = 0
        compose.setContent {
            PHMSTheme { CommunicationScreen(repository, onExit = {}, postSimulatedReplyNotification = { _, _, _ -> attempts++; true }) }
        }
        clickCommunication("Simulate incoming doctor reply")
        compose.waitUntil(5_000) { has("Could not save simulated reply.") }
        assertEquals(0, attempts)
        assertTrue(repliesFor(alice).isEmpty())
    }

    @Test
    fun blockedNotificationLeavesReplyAccessibleAndSessionReplacementHidesIt() {
        var repository by mutableStateOf(communicationWithDoctor())
        compose.setContent {
            PHMSTheme { CommunicationScreen(repository, onExit = {}, postSimulatedReplyNotification = { _, _, _ -> false }) }
        }
        clickCommunication("Simulate incoming doctor reply")
        compose.waitUntil(5_000) { has("Android notifications are unavailable") }
        assertTrue(has("Open notification settings"))
        assertEquals("Unread", repliesFor(alice).single().status)
        clickCommunication("Open reply")
        compose.waitUntil(5_000) { has("This is a fictional reply for the PHMS demonstration.") }
        session.logout()
        compose.waitUntil(5_000) { has(COMMUNICATION_SESSION_ENDED) }
        assertFalse(has("This is a fictional reply for the PHMS demonstration."))

        compose.runOnIdle { repository = CommunicationRepository(db, bind(bob)) }
        compose.waitUntil(5_000) { has("Recorded replies") }
        assertFalse(has("Simulated reply from Dr. Alice"))
        assertFalse(has("This is a fictional reply for the PHMS demonstration."))
        assertFalse(has("Android notifications are unavailable"))
        assertTrue(repliesFor(bob).isEmpty())
    }

    @Test
    fun manualReplyActionStillSavesEnteredTextWithoutPostingNotification() {
        val repository = communicationWithDoctor()
        var attempts = 0
        compose.setContent {
            PHMSTheme { CommunicationScreen(repository, onExit = {}, postSimulatedReplyNotification = { _, _, _ -> attempts++; true }) }
        }
        compose.onNodeWithText("Message / reply text").performTextInput("Manually recorded fictional text")
        clickCommunication("Record reply manually")
        compose.waitUntil(5_000) { has("Reply recorded") }
        assertEquals("Manually recorded fictional text", repliesFor(alice).single().details)
        assertEquals("Unread", repliesFor(alice).single().status)
        assertEquals(0, attempts)
    }

    @Test
    fun openingOneOfTwoRepliesDismissesOnlyItsNoticeAndLogoutClearsTheOther() {
        val manager = replyNotificationManager()
        val repository = communicationWithDoctor()
        compose.setContent { PHMSTheme { CommunicationScreen(repository, onExit = {}) } }
        clickCommunication("Simulate incoming doctor reply")
        compose.waitUntil(5_000) { replyNoticeTags(manager).size == 1 }
        val older = replyNoticeTags(manager).single()
        clickCommunication("Simulate incoming doctor reply")
        compose.waitUntil(5_000) { replyNoticeTags(manager).size == 2 }
        compose.onAllNodesWithText("Open reply")[0].performScrollTo().performClick()
        compose.waitUntil(5_000) { replyNoticeTags(manager) == setOf(older) }
        assertEquals(listOf("Read", "Unread"), repliesFor(alice).map { it.status })
        session.logout()
        compose.waitUntil(5_000) { replyNoticeTags(manager).isEmpty() }
        assertEquals(listOf("Read", "Unread"), repliesFor(alice).map { it.status })
    }

    @Test
    fun accountSwitchClearsOnlyPreviousSessionNoticeEvenIfOldCleanupRunsLate() {
        val manager = replyNotificationManager()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = CommunicationRepository(db, bind(alice))
        fun simulate(repository: CommunicationRepository) = runBlocking {
            repository.simulateReply("Fictional doctor") { id, binding ->
                DoctorReplyNotification.post(context, id, binding)
            }
        }
        assertTrue(simulate(first))
        compose.waitUntil(5_000) { replyNoticeTags(manager).size == 1 }
        val oldTag = replyNoticeTags(manager).single()
        val oldId = repliesFor(alice).single().id
        val second = CommunicationRepository(db, bind(bob))
        assertTrue(simulate(second))
        DoctorReplyNotification.dismiss(oldId)
        compose.waitUntil(5_000) {
            val tags = replyNoticeTags(manager)
            tags.size == 1 && oldTag !in tags
        }
        assertEquals("Unread", repliesFor(bob).single().status)
        session.logout()
        compose.waitUntil(5_000) { replyNoticeTags(manager).isEmpty() }
    }

    private fun replyNotificationManager(): NotificationManager {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        return context.getSystemService(NotificationManager::class.java)
    }

    private fun replyNoticeTags(manager: NotificationManager): Set<String> =
        manager.activeNotifications.mapNotNull { it.tag?.takeIf { tag -> tag.startsWith(DoctorReplyNotification.TAG_PREFIX) } }.toSet()

    private fun communicationWithDoctor(): CommunicationRepository {
        runBlocking { db.doctorDao().insert(DoctorEntity(userId = alice, name = "Dr. Alice", phone = null, email = null)) }
        return CommunicationRepository(db, bind(alice))
    }

    private fun repliesFor(userId: Long) = runBlocking {
        db.careDao().observe(userId, CommunicationRepository.REPLY).first()
    }

    private fun clickCommunication(label: String) {
        compose.waitUntil(5_000) { has(label) }
        compose.onNodeWithText(label).performScrollTo().performClick()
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
