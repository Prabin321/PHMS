package com.phms.app.data

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.monitoring.ComposerLauncher
import com.phms.app.monitoring.ComposerRequest
import com.phms.app.monitoring.DesigneeHandoffProcessor
import com.phms.app.monitoring.HandoffResult
import com.phms.app.monitoring.LaunchResult
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.SkipCode
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Designee Stage 3 (Codex HIGH): a contact change durably invalidates that contact's outstanding
 * deliveries on the affected channels, in the contact's own transaction, so an earlier alert can
 * never be handed to a replacement address, whatever the clock says. Real in-memory Room; fictional contacts.
 */
@RunWith(AndroidJUnit4::class)
class DesigneeInvalidationTest {
    private val t = 1_795_000_000_000L
    private val hour = 3_600_000L
    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L
    private var bob = 0L
    private var clock = t - 24 * hour
    private val opened = mutableListOf<ComposerRequest>()
    private val launcher = ComposerLauncher { opened += it; LaunchResult.OPENED }

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceInvalid"))
        bob = db.userDao().insert(testUser("BobInvalid01"))
    }

    @After
    fun tearDown() {
        session.logout()
        db.close()
    }

    private fun contacts(owner: Long): DesigneeRepository {
        session.login(owner)
        return DesigneeRepository(db, checkNotNull(SessionBinding.of(session, owner))) { clock }
    }

    private fun input(name: String = "Demo Contact", phone: String = "202-555-0101", email: String = "demo.contact@example.test") =
        DesigneeInput(name, phone, "US", email, phone.isNotEmpty(), email.isNotEmpty())

    private suspend fun DesigneeRepository.addOk(i: DesigneeInput = input()) = (add(i) as DesigneeRepository.Result.Saved).contact

    /** Records a vital alert for [owner] detected at [at]; returns its deliveries by target key. */
    private suspend fun alert(owner: Long, reading: Long, at: Long = t): Map<String, Long> {
        val event = MonitoringEvent.VitalOutOfLimit(owner, reading, 0, "HEART_RATE", at - 1, at)
        db.withTransaction { MonitoringRecorder.recordInTransaction(db, event, RoomDesigneeDirectory(db)) }
        val id = db.monitoringDao().alerts(owner).single { it.sourceId == reading }.id
        return db.monitoringDao().deliveriesForAlert(id, owner).associate { "${it.delivery.channel}|${it.delivery.recipientKey}" to it.delivery.id }
    }

    private suspend fun row(id: Long) = db.monitoringDao().delivery(id)!!.delivery

    private suspend fun state(id: Long) = row(id).let { listOf(it.state, it.resultCode, it.attempts.toString()) }

    private val pending = listOf("PENDING", null, "0")
    private val invalidated = listOf("SKIPPED", "DESIGNEE_OPTED_OUT", "0")

    private fun processor(seam: suspend (Long) -> Unit = {}) = DesigneeHandoffProcessor(RoomDesigneeDeliveryAttempts(db), RoomDesigneeDirectory(db), { t + 1 }, seam)

    @Test
    fun anEmailChangedAtTheDetectionTimestampNeverReceivesTheEarlierAlertWhileSmsStillDoes() = runBlocking<Unit> {
        val repo = contacts(alice)
        val c = repo.addOk()
        val d = alert(alice, 1)
        clock = t // Exactly the alert's detection time, with consent re-confirmed for the new address.
        repo.edit(c.id, 0, input(email = "replacement@example.test"))
        assertEquals(invalidated, state(d.getValue("DESIGNEE_EMAIL|contact:${c.id}")))
        assertEquals(pending, state(d.getValue("DESIGNEE_SMS|contact:${c.id}"))) // Unaffected channel.
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), processor().handOff(d.getValue("DESIGNEE_EMAIL|contact:${c.id}"), alice, launcher))
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(d.getValue("DESIGNEE_SMS|contact:${c.id}"), alice, launcher))
        assertEquals(listOf("+12025550101"), opened.map { it.destination }) // Never the replacement address.
    }

    @Test
    fun aPhoneChangedAfterTheClockMovedBackNeverReceivesTheEarlierAlertWhileEmailStillDoes() = runBlocking<Unit> {
        val repo = contacts(alice)
        val c = repo.addOk()
        val d = alert(alice, 1)
        clock = t - hour // The clock moved back: the new consent time is BEFORE the alert.
        val edited = (repo.edit(c.id, 0, input(phone = "202-555-0102")) as DesigneeRepository.Result.Saved).contact
        assertTrue(edited.smsConsentAt!! < t) // A timestamp check alone would have allowed it.
        assertEquals(invalidated, state(d.getValue("DESIGNEE_SMS|contact:${c.id}")))
        assertEquals(pending, state(d.getValue("DESIGNEE_EMAIL|contact:${c.id}")))
        processor().handOff(d.getValue("DESIGNEE_SMS|contact:${c.id}"), alice, launcher)
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(d.getValue("DESIGNEE_EMAIL|contact:${c.id}"), alice, launcher))
        assertEquals(listOf("demo.contact@example.test"), opened.map { it.destination })
    }

    @Test
    fun revokeAndReConsentAtTheSameTimestampNeverReviveAndANewAlertIsEligible() = runBlocking<Unit> {
        val repo = contacts(alice)
        val c = repo.addOk()
        val d = alert(alice, 1)
        clock = t
        repo.revoke(c.id, 0)
        repo.edit(c.id, 1, input()) // Restored at the same instant, same details.
        for (key in listOf("DESIGNEE_SMS|contact:${c.id}", "DESIGNEE_EMAIL|contact:${c.id}")) {
            assertEquals(invalidated, state(d.getValue(key)))
            processor().handOff(d.getValue(key), alice, launcher)
        }
        assertTrue(opened.isEmpty())
        val next = alert(alice, 2, at = t + 1) // After re-consent: a new alert is planned and can be handed off.
        assertEquals(pending, state(next.getValue("DESIGNEE_SMS|contact:${c.id}")))
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(next.getValue("DESIGNEE_SMS|contact:${c.id}"), alice, launcher))
    }

    @Test
    fun aRenameKeepsEligibleDeliveriesUntouchedAndDeletionInvalidatesBothChannels() = runBlocking<Unit> {
        val repo = contacts(alice)
        val c = repo.addOk()
        val d = alert(alice, 1)
        clock = t
        repo.edit(c.id, 0, input(name = "Demo Renamed"))
        for (id in d.values) assertEquals(0L, row(id).rowVersion) // Not even rewritten.
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(d.getValue("DESIGNEE_SMS|contact:${c.id}"), alice, launcher))
        assertTrue(repo.delete(c.id))
        assertEquals(listOf("SKIPPED", "DESIGNEE_NOT_AUTHORIZED", "0"), state(d.getValue("DESIGNEE_EMAIL|contact:${c.id}")))
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "1"), state(d.getValue("DESIGNEE_SMS|contact:${c.id}"))) // A completed handoff stays as it happened.
        assertEquals(pending, state(d.getValue("LOCAL_NOTIFICATION|owner"))) // The owner's notification is never touched.
    }

    @Test
    fun anEditCompetingWithALiveClaimWaitsAndAnAbandonedClaimIsInvalidated() = runBlocking<Unit> {
        val repo = contacts(alice)
        val c = repo.addOk()
        val d = alert(alice, 1)
        val sms = d.getValue("DESIGNEE_SMS|contact:${c.id}")
        val email = d.getValue("DESIGNEE_EMAIL|contact:${c.id}")
        clock = t
        // A live handoff holds its claim (and the gate): the edit of the number waits for it.
        var editing: kotlinx.coroutines.Deferred<DesigneeRepository.Result>? = null
        var finishedWhileClaimed = true
        val result = processor {
            editing = CoroutineScope(Dispatchers.IO).async { repo.edit(c.id, 0, input(phone = "202-555-0102")) }
            Thread.sleep(400)
            finishedWhileClaimed = editing!!.isCompleted
        }.handOff(sms, alice, launcher)
        assertEquals(HandoffResult.ComposerOpened, result)
        assertTrue(editing!!.await() is DesigneeRepository.Result.Saved)
        assertFalse(finishedWhileClaimed)
        assertEquals(listOf("+12025550101"), opened.map { it.destination }) // The number consented before the edit.
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "1"), state(sms))
        // A claim abandoned by a process that died (no live request) IS invalidated by a later edit,
        // so the replacement address can never be used for it.
        RoomDesigneeDeliveryAttempts(db).claim(email, t + 1)
        repo.edit(c.id, 1, input(phone = "202-555-0102", email = "replacement@example.test"))
        assertEquals(listOf("SKIPPED", "DESIGNEE_OPTED_OUT", "1"), state(email))
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), processor().handOff(email, alice, launcher))
        assertEquals(1, opened.size)
    }

    @Test
    fun anEditDuringTheLaunchWaitsUntilTheHandoffIsRecorded() = runBlocking<Unit> {
        val repo = contacts(alice)
        val c = repo.addOk()
        val d = alert(alice, 1)
        val sms = d.getValue("DESIGNEE_SMS|contact:${c.id}")
        clock = t
        val editing = CoroutineScope(Dispatchers.IO).async(start = kotlinx.coroutines.CoroutineStart.LAZY) { repo.edit(c.id, 0, input(phone = "202-555-0102")) }
        var finishedDuringLaunch = true
        val launching = ComposerLauncher { request ->
            opened += request
            editing.start()
            Thread.sleep(500) // The edit is now waiting for the gate.
            finishedDuringLaunch = editing.isCompleted
            LaunchResult.OPENED
        }
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(sms, alice, launching))
        assertTrue(editing.await() is DesigneeRepository.Result.Saved)
        assertFalse(finishedDuringLaunch) // Serialized by the gate.
        assertEquals(listOf("+12025550101"), opened.map { it.destination }) // The earlier, consented number.
        assertEquals(listOf("COMPLETED", "HANDED_OFF", "1"), state(sms)) // Recorded truthfully; the edit came after.
        assertEquals(pending, state(d.getValue("DESIGNEE_EMAIL|contact:${c.id}"))) // E-mail unchanged by a phone edit.
    }

    @Test
    fun noContactChangeTouchesAnotherAccountsDeliveries() = runBlocking<Unit> {
        val aliceContact = contacts(alice).addOk()
        val aliceRows = alert(alice, 1)
        val bobRepo = contacts(bob)
        val bobContact = bobRepo.addOk(input(name = "Bob Contact"))
        val bobRows = alert(bob, 2)
        clock = t
        assertEquals(DesigneeRepository.Result.NotFound, bobRepo.edit(aliceContact.id, 0, input(phone = "202-555-0109")))
        assertFalse(bobRepo.delete(aliceContact.id))
        bobRepo.edit(bobContact.id, 0, input(name = "Bob Contact", phone = "202-555-0108", email = "bob.new@example.test"))
        for (id in aliceRows.values) assertEquals(0L, row(id).rowVersion)
        assertEquals(invalidated, state(bobRows.getValue("DESIGNEE_SMS|contact:${bobContact.id}")))
    }
}
