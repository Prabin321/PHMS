package com.phms.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.phms.app.data.CareRecord
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationRepository
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.newInMemoryPhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.monitoring.AlertsScreen
import com.phms.app.monitoring.InteractionSourceRef
import com.phms.app.monitoring.UnavailableInteractionSource
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.ui.theme.PHMSTheme
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The MED-002 interaction review on the real Medication screen (demonstration data; provisional Verify). */
class MedicationInteractionScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        assumeTrue(LocalTime.now().isBefore(LocalTime.of(23, 45))) // The screen's default time is five minutes ahead, today.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceInterUi"))
        db.careDao().insert(CareRecord(userId = alice, kind = MedicationDoses.KIND, title = "Warfarin",
            details = ReminderSchedule("1 tablet", "Daily", LocalTime.NOON, LocalDate.now(), LocalDate.now().plusDays(3)).encode(),
            status = MedicationDoses.RECORDED, created = System.currentTimeMillis() + 3_600_000))
    }

    @After
    fun tearDown() = db.close()

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun binding(): SessionBinding {
        session.login(alice)
        return checkNotNull(SessionBinding.of(session, alice))
    }

    private fun review(name: String) {
        compose.onNodeWithText("Add medication record").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Medicine name")).performTextInput(name)
        compose.onNode(hasSetTextAction() and hasText("Prescribed dosage (as recorded)")).performTextInput("1 tablet")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Review and save").performScrollTo().performClick()
        compose.waitUntil(5_000) { has(INTERACTION_REVIEW_TITLE) }
    }

    private fun medicines() = runBlocking { db.careDao().openDoses(alice) }.map { it.title }

    @Test
    fun aLifeThreateningDemoPairIsShownCancelSavesNothingAndVerifySavesWithAnAlert() {
        val binding = binding()
        var showAlerts by mutableStateOf(false)
        val medication = MedicationRepository(db, binding)
        val alerts = MonitoringRepository(db, binding)
        compose.setContent {
            PHMSTheme { if (showAlerts) AlertsScreen(alerts, onExit = {}, notificationCard = {}) else MedicationScreen(medication, onExit = {}) }
        }
        compose.waitUntil(5_000) { has("Warfarin") }
        review("Aspirin")
        assertTrue(has("With Warfarin: listed as LIFE-THREATENING in the demonstration data."))
        assertTrue(has("Source: PHMS demo interactions v1") && has("Not a medical reference and not a safety check"))
        assertTrue(has(INTERACTION_VERIFY_MEANING))
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Warfarin"), medicines()) // Cancel saves nothing.
        assertTrue(runBlocking { db.monitoringDao().alerts(alice) }.isEmpty())

        compose.onNodeWithText("Review and save").performScrollTo().performClick()
        compose.waitUntil(5_000) { has(VERIFY_AND_SAVE) }
        compose.onNodeWithText(VERIFY_AND_SAVE).performClick()
        compose.waitUntil(5_000) { has(INTERACTION_ALERT_SENT) }
        assertEquals(listOf("Warfarin", "Aspirin"), medicines())
        assertEquals(1, runBlocking { db.monitoringDao().alerts(alice) }.size)

        showAlerts = true
        compose.waitUntil(5_000) { has("Medication conflict") }
        assertTrue(has("PHMS demo interactions v1 (demonstration data, not a medical reference)"))
        assertTrue(!has("Aspirin") && !has("Warfarin")) // The alert never names the medicines.
    }

    /** The demo source, except that comparisons involving [offline] names cannot be answered. */
    private class PartlyUnavailable(@Volatile var offline: Set<String>) : com.phms.app.monitoring.InteractionSource {
        override val ref = com.phms.app.monitoring.DemoInteractionSource.ref
        override fun lookup(pair: com.phms.app.monitoring.DrugNamePair) =
            (check(pair) as? com.phms.app.monitoring.InteractionLookup.Listed)?.report
        override fun check(pair: com.phms.app.monitoring.DrugNamePair): com.phms.app.monitoring.InteractionLookup =
            if (pair.first.normalized in offline || pair.second.normalized in offline) com.phms.app.monitoring.InteractionLookup.Unavailable
            else com.phms.app.monitoring.DemoInteractionSource.check(pair)
    }

    @Test
    fun aPartlyUnavailableCheckShowsItsFindingsButCannotBeSavedUntilCheckedAgain() {
        runBlocking {
            db.careDao().insert(CareRecord(userId = alice, kind = MedicationDoses.KIND, title = "Ibuprofen",
                details = ReminderSchedule("1 tablet", "Daily", LocalTime.NOON, LocalDate.now(), LocalDate.now().plusDays(3)).encode(),
                status = MedicationDoses.RECORDED, created = System.currentTimeMillis() + 3_600_000))
        }
        val source = PartlyUnavailable(setOf("ibuprofen"))
        val medication = MedicationRepository(db, binding(), source)
        compose.setContent { PHMSTheme { MedicationScreen(medication, onExit = {}) } }
        compose.waitUntil(5_000) { has("Ibuprofen") }
        review("Aspirin")
        assertTrue(has("With Warfarin: listed as LIFE-THREATENING in the demonstration data.")) // The finding obtained is shown.
        assertTrue(has("$INTERACTION_NOT_CHECKED Ibuprofen."))
        assertTrue(has(INTERACTION_UNAVAILABLE) && has("Not a medical reference"))
        assertTrue(!has(VERIFY_AND_SAVE) && !has(SAVE_SCHEDULE) && has(CHECK_AGAIN))
        compose.onNodeWithText(CHECK_AGAIN).performClick()
        compose.waitUntil(5_000) { has(CHECK_AGAIN) } // Still unavailable: still no way to save.
        assertTrue(!has(VERIFY_AND_SAVE))
        source.offline = emptySet()
        compose.onNodeWithText(CHECK_AGAIN).performClick()
        compose.waitUntil(5_000) { has(VERIFY_AND_SAVE) }
        assertTrue(!has(INTERACTION_NOT_CHECKED))
        assertEquals(listOf("Warfarin", "Ibuprofen"), medicines()) // Nothing was saved while blocked.
    }

    @Test
    fun anUnavailableCheckOffersNoWayToSave() {
        val offline = MedicationRepository(db, binding(), UnavailableInteractionSource(InteractionSourceRef("future-source", "1")))
        compose.setContent { PHMSTheme { MedicationScreen(offline, onExit = {}) } }
        compose.waitUntil(5_000) { has("Warfarin") }
        review("Aspirin")
        assertTrue(has(INTERACTION_UNAVAILABLE))
        assertTrue(!has(VERIFY_AND_SAVE) && !has(SAVE_SCHEDULE))
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("Warfarin"), medicines())
    }
}
