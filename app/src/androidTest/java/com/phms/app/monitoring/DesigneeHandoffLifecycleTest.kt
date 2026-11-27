package com.phms.app.monitoring

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import com.phms.app.data.DesigneeHandoffRepository
import com.phms.app.data.DesigneeInput
import com.phms.app.data.DesigneeRepository
import com.phms.app.data.MonitoringRecorder
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomDesigneeDeliveryAttempts
import com.phms.app.data.RoomDesigneeDirectory
import com.phms.app.data.newInMemoryPhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.ui.theme.PHMSTheme
import java.util.Collections
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Designee Stage 4 (Codex HIGH and MEDIUM): interrupted handoffs become retryable after their lease,
 * the screen refreshes on resume and at deadlines, repeated taps open one composer, and the launch's
 * authorization point (session lock + resumed Activity) refuses logout, account switch, idle expiry
 * and a paused Activity. Real in-memory Room; a recording launcher except where noted; fictional data.
 */
class DesigneeHandoffLifecycleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: PhmsDatabase
    @Volatile private var elapsed = 0L
    private val session = SessionManager { elapsed }
    private var alice = 0L
    private var bob = 0L
    private val lease = DesigneeHandoffProcessor.HANDOFF_LEASE_MILLIS
    @Volatile private var now = System.currentTimeMillis()
    private val opened: MutableList<ComposerRequest> = Collections.synchronizedList(mutableListOf())
    private val launcher = ComposerLauncher { opened += it; LaunchResult.OPENED }

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceLife001"))
        bob = db.userDao().insert(testUser("BobLife0001"))
    }

    @After
    fun tearDown() {
        session.logout()
        db.close()
    }

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun binding(owner: Long = alice): SessionBinding {
        session.login(owner)
        return checkNotNull(SessionBinding.of(session, owner))
    }

    private fun alertWithContact(at: Long = now) = runBlocking {
        DesigneeRepository(db, binding(), nowMillis = { at - 1_000 }).add(DesigneeInput("Demo Contact", "202-555-0101", "US", "", true, false))
        db.withTransaction { MonitoringRecorder.recordInTransaction(db, MonitoringEvent.VitalOutOfLimit(alice, 1, 0, "HEART_RATE", at - 1, at), RoomDesigneeDirectory(db)) }
        db.monitoringDao().alerts(alice).flatMap { db.monitoringDao().deliveriesForAlert(it.id, alice) }.single { it.delivery.channel == "DESIGNEE_SMS" }.delivery.id
    }

    private fun row(id: Long) = runBlocking { db.monitoringDao().delivery(id)!!.delivery }.let { listOf(it.state, it.resultCode, it.attempts.toString()) }

    private fun show() {
        val b = binding()
        val handoffs = DesigneeHandoffRepository(db, b, { now })
        val alerts = MonitoringRepository(db, b)
        compose.setContent {
            PHMSTheme { AlertsScreen(alerts, onExit = {}, nowMillis = { now }, notificationCard = {}, handoffs = handoffs, composer = { launcher }) }
        }
    }

    // ---- Interrupted handoffs (Task 1) ----

    @Test
    fun anInterruptedHandoffWaitsForItsLeaseThenBecomesRetryableWhileTheScreenStaysOpen() {
        val sms = alertWithContact()
        runBlocking { RoomDesigneeDeliveryAttempts(db).claim(sms, now) } // The app was closed right after claiming.
        show()
        compose.waitUntil(5_000) { has("Opening… Please wait.") }
        assertTrue(!has("Open messaging app")) // Live lease: not offered again.
        now += lease // Lease expiry while the screen stays visible: refreshed within about a second.
        compose.waitUntil(5_000) { has("Opening was interrupted") }
        assertEquals(listOf("IN_FLIGHT", null, "1"), row(sms)) // Lease expiry is not a result.
        // Two taps in quick succession: one composer.
        compose.onNodeWithText("Open messaging app").performScrollTo().performTouchInput { click(); advanceEventTime(30); click() }
        compose.waitUntil(5_000) { has("Opened your messaging app") }
        assertEquals(1, opened.size)
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "2"), row(sms)) // Reclaimed as generation 2 by the processor.
    }

    @Test
    fun reopeningAlertsAfterAnInterruptionAfterTheLeaseOffersTheRetry() {
        val sms = alertWithContact()
        runBlocking { RoomDesigneeDeliveryAttempts(db).claim(sms, now) }
        now += lease + 1 // The process ended; Alerts is opened again later.
        show()
        compose.waitUntil(5_000) { has("Opening was interrupted") && has("Open messaging app") }
        compose.onNodeWithText("Open messaging app").performScrollTo().performTouchInput { click() }
        compose.waitUntil(5_000) { opened.size == 1 }
        assertEquals("HANDED_OFF", row(sms)[1])
    }

    @Test
    fun returningToTheScreenRefreshesRowsAndFinalizesOnesPastTheWindow() {
        val sms = alertWithContact(at = now)
        show()
        compose.waitUntil(5_000) { has("Open messaging app") }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED) // The user left PHMS.
        now += DesigneeHandoffExpiry.MAX_AGE_MILLIS // More than 24 hours later.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED) // ...and came back.
        compose.waitUntil(5_000) { has("Not offered: this alert is more than 24 hours old.") }
        compose.waitUntil(5_000) { row(sms)[1] == "EXPIRED" } // Finalized durably on resume.
        assertTrue(opened.isEmpty() && !has("Open messaging app"))
    }

    // ---- The launch's authorization point (Task 3) ----

    private fun request() = ComposerRequest(DeliveryChannel.DESIGNEE_SMS, "+12025550101", null, DesigneeMessageText.SMS_BODY)

    /** The real Android launcher, called on the main thread like the screen does. */
    private fun launchOnMain(authorize: (() -> Unit) -> Boolean): LaunchResult {
        var result = LaunchResult.OPENED
        compose.runOnUiThread { result = AndroidComposerLauncher(compose.activity).launchAuthorized(request(), authorize) }
        return result
    }

    @Test
    fun logoutAccountReplacementAndIdleExpiryAtTheLastMomentAreRefusedAtLaunch() {
        val b = binding()
        assertEquals(LaunchResult.NOT_STARTED, launchOnMain { block -> session.logout(); b.runIfCurrent(block) })
        val c = binding()
        assertEquals(LaunchResult.NOT_STARTED, launchOnMain { block -> session.login(bob); c.runIfCurrent(block) }) // Another account.
        val d = binding()
        assertEquals(LaunchResult.NOT_STARTED, launchOnMain { block -> elapsed += 10 * 60_000L; d.runIfCurrent(block) }) // Idle timeout.
        assertTrue(compose.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) // Nothing was started over PHMS.
        // Off the main thread, nothing is launched either.
        val e = binding()
        assertEquals(LaunchResult.NOT_STARTED, AndroidComposerLauncher(compose.activity).launchAuthorized(request(), e::runIfCurrent))
    }

    @Test
    fun aPausedActivityLaunchesNothingAndNeverAsksForAuthorization() {
        val b = binding()
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED) // Paused (for example a dialog or the shade over it).
        var asked = 0
        compose.activityRule.scenario.onActivity { activity ->
            assertEquals(LaunchResult.NOT_STARTED, AndroidComposerLauncher(activity).launchAuthorized(request()) { block -> asked++; b.runIfCurrent(block) })
        }
        assertEquals(0, asked)
    }

    @Test
    fun theSessionCannotEndDuringTheAuthorizedLaunch() {
        val b = binding()
        var loggedOutDuringLaunch = true
        // Inside the authorized section a logout from another thread must wait until the launch returned.
        val ran = b.runIfCurrent {
            val other = Thread { session.logout() }.also { it.start() }
            Thread.sleep(200)
            loggedOutDuringLaunch = !b.isCurrent() || !other.isAlive
        }
        assertTrue(ran)
        assertTrue(!loggedOutDuringLaunch)
        Thread.sleep(100)
        assertTrue(!b.isCurrent()) // ...and takes effect right after.
    }

    @Test
    fun aValidAuthenticatedRequestOpensOnceAndAnIdleExpiryWhilePendingOpensNothing() = runBlocking<Unit> {
        val sms = alertWithContact()
        assertEquals(HandoffResult.ComposerOpened, DesigneeHandoffRepository(db, binding(), { now }).handOff(sms, launcher))
        assertEquals(1, opened.size)
        // Another alert; its request is pending (waiting for another handoff) while the login idles out.
        db.withTransaction { MonitoringRecorder.recordInTransaction(db, MonitoringEvent.VitalOutOfLimit(alice, 2, 0, "HEART_RATE", now - 1, now), RoomDesigneeDirectory(db)) }
        val again = db.monitoringDao().alerts(alice).single { it.sourceId == 2L }
            .let { db.monitoringDao().deliveriesForAlert(it.id, alice) }.single { it.delivery.channel == "DESIGNEE_SMS" }.delivery.id
        val gate = kotlinx.coroutines.sync.Mutex()
        val idling = DesigneeHandoffRepository(db, binding(), { now }, gate)
        gate.lock()
        val pending = async(kotlinx.coroutines.Dispatchers.IO) { idling.handOff(again, launcher) }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Thread.sleep(200) }
        elapsed += 10 * 60_000L // The 10-minute inactivity deadline passes; nothing extends it.
        gate.unlock()
        assertEquals(HandoffResult.NotStarted, pending.await())
        assertEquals(listOf("PENDING", null, "0"), row(again)) // Nothing opened or spent.
        assertEquals(1, opened.size)
        assertTrue(!idling.isSessionCurrent())
    }
}
