package com.phms.app.monitoring

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.VitalSignsRepository
import com.phms.app.data.newInMemoryPhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.ui.theme.PHMSTheme
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSignsService
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The Alerts screen on persisted MON-004 alerts (proposed v10), with a test-only session. */
class AlertsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val zone = ZoneOffset.UTC
    private val now = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(zone).toEpochMilli()
    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L
    private var bob = 0L
    private var exited = 0

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceAlrt1"))
        bob = db.userDao().insert(testUser("BobAlrt001"))
    }

    @After
    fun tearDown() = db.close()

    /** Saves readings as [owner] through the real Vital Signs service (alerts are recorded in its transaction). */
    private fun record(owner: Long, vararg readings: Pair<String, String>) = runBlocking {
        val writer = SessionManager { 0L }.also { it.login(owner) }
        val service = VitalSignsService(
            VitalSignsRepository(db, checkNotNull(SessionBinding.of(writer, owner))), VitalAlertHandoff.NoDeliveryWorker, { now }, { zone }
        )
        for ((type, value) in readings) {
            val unit = if (type == "HEART_RATE") "bpm" else "mg/dL"
            service.record(VitalReadingInput(type, value, "", unit, "2026-11-26", "08:${readings.indexOf(type to value) + 10}"))
        }
    }

    private fun show(owner: Long): MonitoringRepository {
        session.login(owner)
        val repository = MonitoringRepository(db, checkNotNull(SessionBinding.of(session, owner)))
        compose.setContent { PHMSTheme { AlertsScreen(repository, onExit = { exited++ }, nowMillis = { now + 60_000 }, zone = zone) } }
        return repository
    }

    private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun gone(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()

    private val heart = "A Heart rate reading was outside your limits."
    private val glucose = "A Glucose level reading was outside your limits."

    @Test
    fun showsOnlyTheOwnersPersistedAlertsAndPersistsSeenAndDismiss() {
        record(alice, "HEART_RATE" to "140", "GLUCOSE" to "300")
        record(bob, "HEART_RATE" to "150")
        show(alice)
        waitFor(heart)
        waitFor(glucose)
        assertEquals(1, runBlocking { db.monitoringDao().alerts(bob).size })
        compose.onAllNodes(hasText("Unread")).fetchSemanticsNodes().let { assertEquals(2, it.size) }

        compose.onNode(hasContentDescription("Mark as seen: $heart", substring = true)).performClick()
        compose.waitUntil(5_000) { runBlocking { db.monitoringDao().alerts(alice).any { it.seenAt != null } } }
        compose.onNode(hasContentDescription("Dismiss: $glucose", substring = true)).performClick()
        compose.waitUntil(5_000) { gone(glucose) }
        val rows = runBlocking { db.monitoringDao().alerts(alice) }
        assertEquals(1, rows.count { it.dismissedAt != null && it.sourceCode == "GLUCOSE" })
        assertEquals(now + 60_000, rows.single { it.sourceCode == "HEART_RATE" }.seenAt)
        assertNull(runBlocking { db.monitoringDao().alerts(bob).single().seenAt })

        compose.onNodeWithText("Show dismissed").performClick()
        waitFor(glucose)
        compose.onNodeWithText("Back to Dashboard").performClick()
        assertEquals(1, exited)
    }

    @Test
    fun emptyStateWhenThereAreNoAlerts() {
        record(alice, "HEART_RATE" to "80") // Within limits: no alert.
        show(alice)
        waitFor(NO_ALERTS)
    }

    @Test
    fun logoutAndAccountSwitchClearTheScreen() {
        record(alice, "HEART_RATE" to "140")
        show(alice)
        waitFor(heart)
        session.logout()
        waitFor(ALERTS_SESSION_ENDED)
        assertTrue(gone(heart))
        session.login(bob) // Another account, and later a new login to Alice, do not reactivate it.
        compose.waitForIdle()
        assertTrue(gone(heart))
        session.logout()
        session.login(alice)
        compose.waitForIdle()
        assertTrue(gone(heart))
        compose.onNodeWithText(ALERTS_SESSION_ENDED).assertExists()
    }
}
