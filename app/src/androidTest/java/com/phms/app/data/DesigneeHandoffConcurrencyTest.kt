package com.phms.app.data

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.monitoring.ComposerLauncher
import com.phms.app.monitoring.ComposerRequest
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DesigneeHandoffExpiry
import com.phms.app.monitoring.DesigneeHandoffProcessor
import com.phms.app.monitoring.HandoffClaim
import com.phms.app.monitoring.HandoffResult
import com.phms.app.monitoring.LaunchResult
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.UnavailableReason
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Designee Stage 4 (Codex HIGH): a live handoff owns its delivery from the claim to the recorded
 * result. Deterministic (latches, a test clock), real in-memory Room, fictional contact.
 */
@RunWith(AndroidJUnit4::class)
class DesigneeHandoffConcurrencyTest {
    private val t = 1_795_000_000_000L
    private val lease = DesigneeHandoffProcessor.HANDOFF_LEASE_MILLIS
    @Volatile private var now = t
    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L
    private val gate = Mutex()
    private val opened: MutableList<ComposerRequest> = Collections.synchronizedList(mutableListOf())

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceRace001"))
        session.login(alice)
        DesigneeRepository(db, checkNotNull(SessionBinding.of(session, alice)), nowMillis = { t - 1_000 })
            .add(DesigneeInput("Demo Contact", "202-555-0101", "US", "demo.contact@example.test", true, true))
        val event = MonitoringEvent.VitalOutOfLimit(alice, 1, 0, "HEART_RATE", t - 1, t)
        db.withTransaction { MonitoringRecorder.recordInTransaction(db, event, RoomDesigneeDirectory(db)) }
    }

    @After
    fun tearDown() {
        session.logout()
        db.close()
    }

    private fun processor(waitMillis: Long = 200) =
        DesigneeHandoffProcessor(RoomDesigneeDeliveryAttempts(db), RoomDesigneeDirectory(db), { now }, gate = gate, gateWaitMillis = waitMillis)

    private suspend fun id(channel: String) =
        db.monitoringDao().alerts(alice).flatMap { db.monitoringDao().deliveriesForAlert(it.id, alice) }.single { it.delivery.channel == channel }.delivery.id

    private suspend fun row(id: Long) = db.monitoringDao().delivery(id)!!.delivery.let { listOf(it.state, it.resultCode, it.attempts.toString()) }

    /** A launcher that records the launch, reports it accepted, then holds its caller until [release] (A paused before completion). */
    private class HeldLauncher(private val opened: MutableList<ComposerRequest>) : ComposerLauncher {
        val accepted = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun launch(request: ComposerRequest): LaunchResult {
            opened += request
            accepted.countDown()
            check(release.await(20, TimeUnit.SECONDS))
            return LaunchResult.OPENED
        }
    }

    @Test
    fun aSecondRequestAfterTheLeaseCannotStealALiveHandoffOrOpenASecondComposer() = runBlocking<Unit> {
        val sms = id("DESIGNEE_SMS")
        val a = HeldLauncher(opened)
        val requestA = async(Dispatchers.IO) { processor().handOff(sms, alice, a) }
        assertTrue(a.accepted.await(10, TimeUnit.SECONDS)) // Android accepted A's launch; A has not recorded it yet.
        now = t + lease + 1 // A's original lease has run out.
        val b = ComposerLauncher { opened += it; LaunchResult.OPENED }
        assertEquals(HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS), processor().handOff(sms, alice, b))
        assertEquals(listOf("IN_FLIGHT", null, "1"), row(sms)) // B never claimed: still A's generation 1.
        a.release.countDown()
        assertEquals(HandoffResult.ComposerOpened, requestA.await())
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "1"), row(sms)) // A's completion was not stale.
        assertEquals(HandoffResult.Unavailable(UnavailableReason.ALREADY_FINISHED), processor().handOff(sms, alice, b))
        assertEquals(1, opened.size) // Exactly one composer launch.
    }

    @Test
    fun anExpirySweepCompetingWithACompletionWaitsAndDoesNotOverwriteIt() = runBlocking<Unit> {
        val sms = id("DESIGNEE_SMS")
        val a = HeldLauncher(opened)
        val requestA = async(Dispatchers.IO) { processor().handOff(sms, alice, a) }
        assertTrue(a.accepted.await(10, TimeUnit.SECONDS))
        now = t + DesigneeHandoffExpiry.MAX_AGE_MILLIS + lease // Past both the lease and the 24-hour window.
        val handoffs = DesigneeHandoffRepository(db, checkNotNull(SessionBinding.of(session, alice)), { now }, gate)
        val sweep = async(Dispatchers.IO) { handoffs.expireStale() }
        Thread.sleep(300)
        assertFalse(sweep.isCompleted) // Waits for the live handoff.
        a.release.countDown()
        assertEquals(HandoffResult.ComposerOpened, requestA.await())
        assertEquals(1, sweep.await()) // Only the untouched e-mail row expired.
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "1"), row(sms))
        assertEquals(listOf("SKIPPED", "EXPIRED", "0"), row(id("DESIGNEE_EMAIL")))
    }

    @Test
    fun anAbandonedClaimIsRecoveredAfterItsLeaseAndItsStaleResultIsRejected() = runBlocking<Unit> {
        val sms = id("DESIGNEE_SMS")
        val attempts = RoomDesigneeDeliveryAttempts(db)
        val abandoned = (attempts.claim(sms, now) as HandoffClaim.Claimed).token // The app died right after this claim.
        val launcher = ComposerLauncher { opened += it; LaunchResult.OPENED }
        assertEquals(HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS), processor().handOff(sms, alice, launcher)) // Lease still live.
        now += lease
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(sms, alice, launcher)) // Recovered as generation 2.
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "2"), row(sms))
        assertFalse(attempts.complete(sms, abandoned, DeliveryOutcome.HandedOff, now)) // The dead attempt's result is stale.
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "2"), row(sms))
        assertEquals(1, opened.size)
    }
}
