package com.phms.app.data

import android.content.Intent
import android.net.Uri
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.monitoring.AndroidComposerLauncher
import com.phms.app.monitoring.ComposerLauncher
import com.phms.app.monitoring.ComposerRequest
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DesigneeContact
import com.phms.app.monitoring.DesigneeDirectory
import com.phms.app.monitoring.DesigneeHandoffProcessor
import com.phms.app.monitoring.DesigneeMessageText
import com.phms.app.monitoring.HandoffResult
import com.phms.app.monitoring.LaunchResult
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.MonitoringEventWriter
import com.phms.app.monitoring.MonitoringStorageUnavailable
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import com.phms.app.monitoring.RetryPolicy
import com.phms.app.monitoring.SkipCode
import com.phms.app.monitoring.UnavailableReason
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Designee Delivery Stage 1 over the real Room outbox (in-memory databases only; phms.db is never
 * touched; fictional contacts). The directory and launcher are fakes: no contact table exists yet,
 * and no other app is started.
 */
@RunWith(AndroidJUnit4::class)
class DesigneeHandoffRoomTest {
    private val t0 = 1_795_000_000_000L
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L
    private val contacts = mutableListOf<DesigneeContact>()
    private val opened = mutableListOf<ComposerRequest>()
    private val launcher = ComposerLauncher { opened += it; LaunchResult.OPENED }

    private val directory = object : DesigneeDirectory {
        override suspend fun contactsOf(ownerId: Long) = contacts.filter { it.ownerId == ownerId }
        override suspend fun contact(ownerId: Long, contactId: Long) = contacts.firstOrNull { it.ownerId == ownerId && it.contactId == contactId }
    }

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceDesig01"))
        bob = db.userDao().insert(testUser("BobDesign01"))
        contacts += DesigneeContact(alice, 5, "+12025550101", "designee5@example.test", 0, 0, null)
        contacts += DesigneeContact(alice, 6, "+12025550102", null, 0, null, null) // SMS only.
        contacts += DesigneeContact(bob, 9, "+12025550103", "designee9@example.test", 0, 0, null)
    }

    @After
    fun tearDown() = db.close()

    private fun vital(owner: Long = alice, reading: Long = 42) = MonitoringEvent.VitalOutOfLimit(owner, reading, 0, "HEART_RATE", t0 - 1_000, t0)

    private suspend fun record(event: MonitoringEvent, dir: DesigneeDirectory = directory) =
        db.withTransaction { MonitoringRecorder.recordInTransaction(db, event, dir) }

    private suspend fun deliveries(owner: Long = alice) =
        db.monitoringDao().alerts(owner).flatMap { db.monitoringDao().deliveriesForAlert(it.id, owner) }.map { it.delivery }

    private suspend fun id(key: String, owner: Long = alice) = deliveries(owner).single { "${it.channel}|${it.recipientKey}" == key }.id

    private fun processor(now: () -> Long = { t0 }) = DesigneeHandoffProcessor(RoomDesigneeDeliveryAttempts(db, RetryPolicy()), directory, now)

    @Test
    fun recordingPlansOneRowPerConsentedChannelWithOpaqueRecipientsAndNoBackfill() = runBlocking<Unit> {
        assertEquals(MonitoringEventWriter.RecordResult.RECORDED, record(vital()))
        val rows = deliveries()
        assertEquals(listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:5", "DESIGNEE_EMAIL|contact:5", "DESIGNEE_SMS|contact:6"),
            rows.map { "${it.channel}|${it.recipientKey}" })
        assertTrue(rows.all { it.state == "PENDING" && it.attempts == 0 })
        val stored = (db.monitoringDao().alerts(alice).toString() + rows.toString())
        for (secret in listOf("2025550", "example.test", "@")) assertFalse(secret, stored.contains(secret)) // No destination is stored.
        // A duplicate event adds nothing; a contact added later never receives this alert.
        contacts += DesigneeContact(alice, 7, "+12025550104", null, 0, null, null)
        assertEquals(MonitoringEventWriter.RecordResult.ALREADY_RECORDED, record(vital()))
        assertEquals(rows, deliveries())
        // Bob's alert is planned only with Bob's contact; Alice's plan never included it.
        record(vital(owner = bob, reading = 50))
        assertEquals(listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:9", "DESIGNEE_EMAIL|contact:9"),
            deliveries(bob).map { "${it.channel}|${it.recipientKey}" })
    }

    @Test
    fun aDirectoryFailureRollsTheRecordingBack() = runBlocking<Unit> {
        val failing = object : DesigneeDirectory {
            override suspend fun contactsOf(ownerId: Long): List<DesigneeContact> = throw MonitoringStorageUnavailable()
            override suspend fun contact(ownerId: Long, contactId: Long): DesigneeContact? = throw MonitoringStorageUnavailable()
        }
        assertThrows(MonitoringStorageUnavailable::class.java) { runBlocking { record(vital(), failing) } }
        assertTrue(db.monitoringDao().alerts(alice).isEmpty())
        assertEquals(MonitoringEventWriter.RecordResult.RECORDED, record(vital())) // Retried later, recorded once.
    }

    @Test
    fun aHandoffCompletesAsHandedOffAndLeavesOwnerNotificationsToTheWorker() = runBlocking<Unit> {
        record(vital())
        val sms = id("DESIGNEE_SMS|contact:5")
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(sms, alice, launcher))
        val row = deliveries().single { it.id == sms }
        assertEquals(listOf("COMPLETED", "HANDED_OFF"), listOf(row.state, row.resultCode))
        assertEquals("+12025550101" to DesigneeMessageText.SMS_BODY, opened.single().destination to opened.single().body)
        assertEquals(HandoffResult.Unavailable(UnavailableReason.ALREADY_FINISHED), processor().handOff(sms, alice, launcher))
        assertEquals(HandoffResult.Unavailable(UnavailableReason.NOT_FOUND), processor().handOff(id("DESIGNEE_EMAIL|contact:5"), bob, launcher))

        // The owner's notification is still the worker's: the handoff refuses it, and the worker never touches designee rows.
        val local = id("LOCAL_NOTIFICATION|owner")
        assertEquals(HandoffResult.Unavailable(UnavailableReason.NOT_FOUND), processor().handOff(local, alice, launcher))
        assertEquals("PENDING", deliveries().single { it.id == local }.state)
        // Even the adapter alone hands an owner notification straight back, unspent.
        assertEquals(com.phms.app.monitoring.HandoffClaim.Missing, RoomDesigneeDeliveryAttempts(db).claim(local, t0))
        assertEquals(listOf("PENDING", "0"), deliveries().single { it.id == local }.let { listOf(it.state, it.attempts.toString()) })
        val before = deliveries().filter { it.channel != "LOCAL_NOTIFICATION" }
        val posts = mutableListOf<Long>()
        val notifier = object : OwnerNotifier {
            override fun availability() = NotificationAvailability.AVAILABLE
            override fun post(deliveryId: Long): PostResult = PostResult.Posted.also { posts += deliveryId }
            override fun activeDeliveryIds(): Set<Long> = posts.toSet()
            override fun cancel(deliveryId: Long) = Unit
        }
        assertEquals(1, OwnerNotificationProcessor(db, notifier, nowMillis = { t0 + 1 }).run().posted)
        assertEquals(listOf(local), posts)
        assertEquals(before, deliveries().filter { it.channel != "LOCAL_NOTIFICATION" })
    }

    @Test
    fun revocationBeforeTheHandoffIsHonoredOnTheStoredRow() = runBlocking<Unit> {
        record(vital())
        contacts.replaceAll { if (it.contactId == 5L) it.copy(revokedAt = t0 + 1) else it }
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), processor().handOff(id("DESIGNEE_SMS|contact:5"), alice, launcher))
        val row = deliveries().single { it.id == id("DESIGNEE_SMS|contact:5") }
        assertEquals(listOf("SKIPPED", "DESIGNEE_OPTED_OUT"), listOf(row.state, row.resultCode))
        assertTrue(opened.isEmpty())
    }

    @Test
    fun aStorageFailureIsReportedAndOpensNothing() = runBlocking<Unit> {
        record(vital())
        val sms = id("DESIGNEE_SMS|contact:5")
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE alert_deliveries RENAME TO alert_deliveries_unavailable")
        try {
            assertEquals(HandoffResult.StorageFailure, processor().handOff(sms, alice, launcher))
        } finally {
            raw.execSQL("ALTER TABLE alert_deliveries_unavailable RENAME TO alert_deliveries")
        }
        assertTrue(opened.isEmpty())
        assertEquals("PENDING", deliveries().single { it.id == sms }.state)
        assertEquals(HandoffResult.ComposerOpened, processor().handOff(sms, alice, launcher)) // Recovers.
    }

    @Test
    fun noCompatibleAppReleasesTheRowUnspent() = runBlocking<Unit> {
        record(vital())
        val sms = id("DESIGNEE_SMS|contact:5")
        assertEquals(HandoffResult.NoCompatibleApp, processor().handOff(sms, alice, launcher = { LaunchResult.NO_COMPATIBLE_APP }))
        val row = deliveries().single { it.id == sms }
        assertEquals(listOf("PENDING", "0"), listOf(row.state, row.attempts.toString()))
    }

    @Test
    fun composerIntentsTargetOneRecipientWithTheGenericText() {
        val sms = AndroidComposerLauncher.intent(ComposerRequest(DeliveryChannel.DESIGNEE_SMS, "+12025550101", null, DesigneeMessageText.SMS_BODY))
        assertEquals(Intent.ACTION_SENDTO, sms.action)
        assertEquals(Uri.parse("smsto:%2B12025550101"), sms.data)
        assertEquals(DesigneeMessageText.SMS_BODY, sms.getStringExtra("sms_body"))
        val mail = AndroidComposerLauncher.intent(ComposerRequest(DeliveryChannel.DESIGNEE_EMAIL, "a+b@example.test",
            DesigneeMessageText.EMAIL_SUBJECT, DesigneeMessageText.EMAIL_BODY))
        assertEquals(Intent.ACTION_SENDTO, mail.action)
        assertEquals("mailto", mail.data!!.scheme)
        assertEquals("a+b@example.test", Uri.decode(mail.data!!.schemeSpecificPart))
        assertEquals(DesigneeMessageText.EMAIL_SUBJECT, mail.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(DesigneeMessageText.EMAIL_BODY, mail.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(null, mail.getStringArrayExtra(Intent.EXTRA_CC)) // No other recipient.
    }
}
