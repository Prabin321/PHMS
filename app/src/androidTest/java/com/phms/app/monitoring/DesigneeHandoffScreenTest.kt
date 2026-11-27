package com.phms.app.monitoring

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.withTransaction
import com.phms.app.data.DesigneeHandoffRepository
import com.phms.app.data.DesigneeInput
import com.phms.app.data.DesigneeRepository
import com.phms.app.data.MonitoringRecorder
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomDesigneeDirectory
import com.phms.app.data.newInMemoryPhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.ui.theme.PHMSTheme
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Designee Stage 4: the Alerts screen's emergency-contact handoffs over a real in-memory Room
 * database, with a recording launcher instead of Android apps (DesigneeHandoffJourneyTest opens the
 * real ones). Fictional contacts only.
 */
class DesigneeHandoffScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L
    private var bob = 0L
    private val day = 24 * 3_600_000L
    private var now = System.currentTimeMillis()
    private val opened: MutableList<ComposerRequest> = Collections.synchronizedList(mutableListOf())
    @Volatile private var launchResult = LaunchResult.OPENED
    private val launcher = ComposerLauncher { opened += it; launchResult }

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceHandUi1"))
        bob = db.userDao().insert(testUser("BobHandUi01"))
    }

    @After
    fun tearDown() {
        session.logout()
        db.close()
    }

    private fun binding(owner: Long): SessionBinding {
        session.login(owner)
        return checkNotNull(SessionBinding.of(session, owner))
    }

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** A consented contact (both channels, consent two days ago) and one out-of-limit alert detected at [at]. */
    private fun contactAndAlert(owner: Long, at: Long = now, reading: Long = 1, name: String = "Demo Contact"): Long = runBlocking {
        val repo = DesigneeRepository(db, binding(owner), nowMillis = { at - 2 * day })
        val id = (repo.add(DesigneeInput(name, "202-555-0101", "US", "demo.contact@example.test", true, true)) as? DesigneeRepository.Result.Saved)?.contact?.id
            ?: db.careDao().designees(owner).single().id
        val event = MonitoringEvent.VitalOutOfLimit(owner, reading, 0, "HEART_RATE", at - 1, at)
        db.withTransaction { MonitoringRecorder.recordInTransaction(db, event, RoomDesigneeDirectory(db)) }
        id
    }

    private fun row(channel: String) = runBlocking {
        db.monitoringDao().alerts(alice).flatMap { db.monitoringDao().deliveriesForAlert(it.id, alice) }.single { it.delivery.channel == channel }.delivery
    }

    private fun show(owner: Long = alice): DesigneeHandoffRepository {
        val b = binding(owner)
        val handoffs = DesigneeHandoffRepository(db, b, { now })
        val alerts = MonitoringRepository(db, b)
        compose.setContent {
            PHMSTheme { AlertsScreen(alerts, onExit = {}, nowMillis = { now }, notificationCard = {}, handoffs = handoffs, composer = { launcher }) }
        }
        return handoffs
    }

    @Test
    fun pendingHandoffsAreListedAndATapOpensTheComposerOnceAndRecordsHandedOff() {
        contactAndAlert(alice)
        show()
        compose.waitUntil(5_000) { has("Text message to Demo Contact") }
        assertTrue(has(HANDOFFS_NOTE) && has("Email to Demo Contact") && has("Not opened yet."))
        assertTrue(has("For: Vital sign outside your limits"))
        compose.onNodeWithText("Open messaging app").performScrollTo().performClick()
        compose.waitUntil(5_000) { has("Opened your messaging app with the prepared message. PHMS cannot confirm it was sent.") }
        val request = opened.single()
        assertEquals(listOf("DESIGNEE_SMS", "+12025550101", DesigneeMessageText.SMS_BODY), listOf(request.channel.name, request.destination, request.body))
        assertEquals("COMPLETED" to "HANDED_OFF", row("DESIGNEE_SMS").let { it.state to it.resultCode })
        assertTrue(!has("Open messaging app")) // Nothing to open again.
        compose.onNodeWithText("Open email app").performScrollTo().performClick()
        compose.waitUntil(5_000) { opened.size == 2 }
        assertEquals(listOf("demo.contact@example.test", DesigneeMessageText.EMAIL_SUBJECT), listOf(opened[1].destination, opened[1].subject))
        assertEquals("HANDED_OFF", row("DESIGNEE_EMAIL").resultCode)
    }

    @Test
    fun aMissingAppARevokedContactAndAnExpiredAlertOpenNothing() {
        val contact = contactAndAlert(alice)
        contactAndAlert(alice, at = now - day - 1, reading = 2) // More than 24 hours old.
        launchResult = LaunchResult.NO_COMPATIBLE_APP
        show()
        compose.waitUntil(5_000) { has("Not offered: this alert is more than 24 hours old.") }
        compose.waitUntil(5_000) { runBlocking { db.monitoringDao().alerts(alice) }.size == 2 }
        // The stale alert's handoffs were finalized durably when the screen opened.
        compose.waitUntil(5_000) {
            runBlocking { db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM alert_deliveries WHERE resultCode = 'EXPIRED'").use { it.moveToFirst(); it.getInt(0) } } == 2
        }
        compose.onNodeWithText("Open email app").performScrollTo().performClick()
        compose.waitUntil(5_000) { has("No email app is installed on this device. Nothing was opened.") }
        val email = runBlocking { db.monitoringDao().alerts(alice).single { it.sourceId == 1L }.let { db.monitoringDao().deliveriesForAlert(it.id, alice) } }
            .single { it.delivery.channel == "DESIGNEE_EMAIL" }.delivery
        assertEquals("PENDING" to 0, email.state to email.attempts) // Nothing spent; can be retried.
        // The contact is revoked: the fresh alert's handoffs are no longer offered.
        runBlocking { DesigneeRepository(db, checkNotNull(SessionBinding.of(session, alice))).revoke(contact, 0) }
        compose.waitUntil(5_000) { has("Not offered: this contact's consent or details changed after the alert.") }
        assertTrue(!has("Open messaging app") && !has("Open email app"))
    }

    @Test
    fun dismissingTheAlertHidesFinishedHandoffsButKeepsOnesThatCanStillBeOpened() {
        contactAndAlert(alice)
        show()
        compose.waitUntil(5_000) { has("Open messaging app") }
        compose.onNodeWithText("Open messaging app").performScrollTo().performClick()
        compose.waitUntil(5_000) { opened.size == 1 }
        runBlocking { MonitoringRepository(db, checkNotNull(SessionBinding.of(session, alice))).dismiss(db.monitoringDao().alerts(alice).single().id, now + 1) }
        compose.waitUntil(5_000) { !has("Text message to Demo Contact") }
        assertTrue(has("Email to Demo Contact")) // Still pending: still offered.
        compose.onNode(hasText("Show dismissed") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { has("Text message to Demo Contact") }
        assertEquals("PENDING", row("LOCAL_NOTIFICATION").state) // The owner's notification is untouched by handoffs.
    }

    @Test
    fun afterLogoutNothingIsShownAndAStaleLoginCannotOpen() {
        contactAndAlert(alice)
        val handoffs = show()
        compose.waitUntil(5_000) { has("Text message to Demo Contact") }
        compose.runOnIdle { session.logout() }
        compose.waitUntil(5_000) { has(ALERTS_SESSION_ENDED) }
        assertTrue(!has("Demo Contact"))
        val sms = row("DESIGNEE_SMS").id
        assertTrue(runCatching { runBlocking { handoffs.handOff(sms, launcher) } }.exceptionOrNull() is IllegalStateException)
        assertTrue(opened.isEmpty())
        assertEquals("PENDING", row("DESIGNEE_SMS").state)
    }

    @Test
    fun repositoryRulesForDuplicatesLateLogoutAccountsAndStorage() = runBlocking<Unit> {
        contactAndAlert(alice)
        val sms = row("DESIGNEE_SMS").id
        val email = row("DESIGNEE_EMAIL").id
        // Rapid duplicate requests: one composer, one completion.
        val handoffs = DesigneeHandoffRepository(db, binding(alice), { now })
        val results = (1..5).map { async(Dispatchers.IO) { handoffs.handOff(sms, launcher) } }.awaitAll()
        assertEquals(1, results.count { it == HandoffResult.ComposerOpened })
        assertEquals(1, opened.size)
        // Another account never sees or opens Alice's handoffs.
        val bobs = DesigneeHandoffRepository(db, binding(bob), { now })
        assertEquals(HandoffResult.Unavailable(UnavailableReason.NOT_FOUND), bobs.handOff(email, launcher))
        assertTrue(bobs.observeHandoffs().first().valueIfCurrent()!!.isEmpty())
        // The login ends while the request is pending (waiting for another handoff): nothing opens, nothing is spent.
        val gate = Mutex()
        val late = DesigneeHandoffRepository(db, binding(alice), { now }, gate)
        gate.lock()
        val pending = async(Dispatchers.IO) { late.handOff(email, launcher) }
        withContext(Dispatchers.IO) { Thread.sleep(200) } // The request is now waiting for the gate.
        session.logout()
        gate.unlock()
        assertEquals(HandoffResult.NotStarted, pending.await()) // Refused at the launch's authorization point.
        assertEquals("PENDING" to 0, row("DESIGNEE_EMAIL").let { it.state to it.attempts })
        assertEquals(1, opened.size)
        // A storage failure opens nothing.
        val again = DesigneeHandoffRepository(db, binding(alice), { now })
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE alert_deliveries RENAME TO alert_deliveries_unavailable")
        try {
            assertEquals(HandoffResult.StorageFailure, again.handOff(email, launcher))
        } finally {
            raw.execSQL("ALTER TABLE alert_deliveries_unavailable RENAME TO alert_deliveries")
        }
        assertEquals(1, opened.size)
        assertEquals(HandoffResult.ComposerOpened, again.handOff(email, launcher))
    }
}
