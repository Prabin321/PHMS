package com.phms.app.data

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.monitoring.ComposerLauncher
import com.phms.app.monitoring.ComposerRequest
import com.phms.app.monitoring.DesigneeHandoffProcessor
import com.phms.app.monitoring.HandoffResult
import com.phms.app.monitoring.LaunchResult
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.MonitoringStorageUnavailable
import com.phms.app.monitoring.SkipCode
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Designee Delivery Stage 2: emergency contacts in Room v11 `care_records` (kind `designee`), the
 * Room DesigneeDirectory, and their effect on pending designee deliveries. In-memory or named test
 * databases only; phms.db is never touched. All contacts are fictional.
 */
@RunWith(AndroidJUnit4::class)
class DesigneeStorageTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L
    private var bob = 0L
    private var now = 1_795_000_000_000L
    private val opened = mutableListOf<ComposerRequest>()
    private val launcher = ComposerLauncher { opened += it; LaunchResult.OPENED }

    @Before
    fun setUp() = runBlocking<Unit> {
        for (name in UPGRADE_FILES) context.deleteDatabase(name)
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceContact"))
        bob = db.userDao().insert(testUser("BobContact01"))
    }

    @After
    fun tearDown() {
        session.logout()
        db.close()
        for (name in UPGRADE_FILES) context.deleteDatabase(name)
    }

    private fun repo(owner: Long, database: PhmsDatabase = db, clock: () -> Long = { now }): DesigneeRepository {
        session.login(owner)
        return DesigneeRepository(database, checkNotNull(SessionBinding.of(session, owner)), nowMillis = clock)
    }

    private fun input(name: String = "Demo Contact", phone: String = "202-555-0101", email: String = "demo.contact@example.test", sms: Boolean = phone.isNotEmpty(), mail: Boolean = email.isNotEmpty()) =
        DesigneeInput(name, phone, "US", email, sms, mail)

    private suspend fun DesigneeRepository.addOk(i: DesigneeInput = input()) = (add(i) as DesigneeRepository.Result.Saved).contact

    private fun rawRow(owner: Long, details: String, status: String = DesigneeRecords.ACTIVE, title: String = DesigneeRecords.TITLE) =
        CareRecord(userId = owner, kind = DesigneeRecords.KIND, title = title, details = details, status = status, created = now)

    private fun valid(phone: String? = "+12025550101", email: String? = "demo.contact@example.test", sms: Long? = 1, mail: Long? = 1, revoked: Long? = null, revision: Long = 0) =
        StoredDesignee(0, alice, "Demo Contact", phone, email, sms, mail, revoked, revision, now)

    @Test
    fun addListEditRevokeAndDeleteWithPerChannelConsent() = runBlocking<Unit> {
        val contacts = repo(alice)
        val both = contacts.addOk()
        val smsOnly = contacts.addOk(input(name = "Sms Only", phone = "202-555-0102", email = "", mail = false))
        val emailOnly = contacts.addOk(input(name = "Email Only", phone = "", email = "email.only@example.test", sms = false))
        val neither = contacts.addOk(input(name = "No Consent", phone = "202-555-0103", email = "", sms = false, mail = false))
        assertEquals(listOf(true to true, true to false, false to true, false to false),
            listOf(both, smsOnly, emailOnly, neither).map { it.smsAllowed to it.emailAllowed })
        assertEquals(now, both.smsConsentAt)
        val listed = contacts.observeContacts().first().valueIfCurrent()!!
        assertEquals(listOf(both, smsOnly, emailOnly, neither), listed.map { (it as DesigneeEntry.Valid).contact })
        val directory = RoomDesigneeDirectory(db)
        assertEquals(listOf(both.id, smsOnly.id, emailOnly.id, neither.id), directory.contactsOf(alice).map { it.contactId })

        // Renaming keeps consent; a new number needs a new confirmation and restarts SMS consent.
        now += 1_000
        val renamed = (contacts.edit(both.id, 0, input(name = "Demo Renamed")) as DesigneeRepository.Result.Saved).contact
        assertEquals(listOf("Demo Renamed", both.smsConsentAt, both.emailConsentAt, 1L), listOf(renamed.name, renamed.smsConsentAt, renamed.emailConsentAt, renamed.revision))
        now += 1_000
        val renumbered = (contacts.edit(both.id, 1, input(name = "Demo Renamed", phone = "202-555-0104")) as DesigneeRepository.Result.Saved).contact
        assertEquals(now, renumbered.smsConsentAt)
        assertEquals(both.emailConsentAt, renumbered.emailConsentAt)
        // Withdrawing one channel.
        val noMail = (contacts.edit(both.id, 2, input(name = "Demo Renamed", phone = "202-555-0104", mail = false)) as DesigneeRepository.Result.Saved).contact
        assertTrue(noMail.smsAllowed && !noMail.emailAllowed)

        // Revoke: nothing allowed, kept until deleted; editing with consent restores it with fresh consent.
        now += 1_000
        val revoked = (contacts.revoke(both.id, 3) as DesigneeRepository.Result.Saved).contact
        assertTrue(revoked.revoked && !revoked.smsAllowed && revoked.smsConsentAt == null)
        assertEquals(DesigneeRecords.REVOKED, db.careDao().designee(both.id, alice)!!.status)
        assertEquals(both.id, directory.contact(alice, both.id)!!.contactId) // Still in the directory, but revoked.
        assertEquals(now, directory.contact(alice, both.id)!!.revokedAt)
        val stillRevoked = (contacts.edit(both.id, 4, input(name = "Demo Renamed", phone = "202-555-0104", sms = false, mail = false)) as DesigneeRepository.Result.Saved).contact
        assertTrue(stillRevoked.revoked)
        now += 1_000
        val restored = (contacts.edit(both.id, 5, input(name = "Demo Renamed", phone = "202-555-0104", mail = false)) as DesigneeRepository.Result.Saved).contact
        assertTrue(!restored.revoked && restored.smsAllowed && restored.smsConsentAt == now)

        // Stale revisions change nothing.
        assertEquals(DesigneeRepository.Result.Changed, contacts.edit(both.id, 0, input()))
        assertEquals(DesigneeRepository.Result.Changed, contacts.revoke(both.id, 0))
        assertTrue(contacts.delete(both.id))
        assertFalse(contacts.delete(both.id))
        assertNull(directory.contact(alice, both.id))
        assertEquals(DesigneeRepository.Result.NotFound, contacts.edit(both.id, 6, input()))
    }

    @Test
    fun invalidMissingAndDuplicateContactsAreRejected() = runBlocking<Unit> {
        val contacts = repo(alice)
        assertTrue(contacts.add(input(name = "", phone = "", email = "")) is DesigneeRepository.Result.Invalid)
        assertTrue(contacts.add(input(phone = "123")) is DesigneeRepository.Result.Invalid)
        assertTrue(contacts.add(input(phone = "", sms = true)) is DesigneeRepository.Result.Invalid) // Consent without a number.
        assertTrue(db.careDao().designees(alice).isEmpty())
        val first = contacts.addOk()
        assertEquals(DesigneeRepository.Result.Duplicate, contacts.add(input(name = "Other", email = "")))
        assertEquals(DesigneeRepository.Result.Duplicate, contacts.add(input(name = "Other", phone = "", email = "DEMO.Contact@example.test")))
        contacts.revoke(first.id, 0)
        assertEquals(DesigneeRepository.Result.Duplicate, contacts.add(input(name = "Other"))) // Revoked contacts still count.
        val second = contacts.addOk(input(name = "Second", phone = "202-555-0102", email = ""))
        assertEquals(DesigneeRepository.Result.Duplicate, contacts.edit(second.id, 0, input(name = "Second", email = ""))) // Into another's number.
        // Bob may store the same fictional number: duplicates are per account.
        assertTrue(repo(bob).add(input()) is DesigneeRepository.Result.Saved)
        val many = repo(alice)
        for (n in 3..DesigneeValidation.MAX_CONTACTS) many.addOk(input(name = "Contact $n", phone = "", email = "c$n@example.test", sms = false))
        assertEquals(DesigneeRepository.Result.TooMany, many.add(input(name = "One more", phone = "", email = "more@example.test", sms = false)))
    }

    @Test
    fun malformedAndUnsupportedRowsFailClosed() = runBlocking<Unit> {
        val good = valid()
        val goodRow = DesigneeRecords.row(good)
        val inserted = db.careDao().insert(goodRow)
        assertEquals(good.copy(id = inserted), DesigneeRecords.decode(goodRow.copy(id = inserted)))
        fun json(change: JSONObject.() -> Unit) = JSONObject(goodRow.details).apply(change).toString()
        val malformed = listOf(
            goodRow.details.replace("{", "{ "), // Not canonical text.
            "not json", "", "[]",
            json { put("v", 2) }, json { put("v", "1") }, json { put("extra", 1) }, json { remove("revision") },
            json { put("name", "") }, json { put("name", 5) }, json { put("phone", "202-555-0101") }, json { put("phone", "+1202555010") },
            json { put("email", "bad") }, json { put("phone", JSONObject.NULL); put("email", JSONObject.NULL); put("smsConsentAt", JSONObject.NULL); put("emailConsentAt", JSONObject.NULL) },
            json { put("phone", JSONObject.NULL) }, // SMS consent without a number.
            json { put("revokedAt", 5) }, // Revoked while still consented (and status says Active).
            json { put("smsConsentAt", -1) }, json { put("revision", 1.5) }, json { put("smsConsentAt", "1") }
        )
        for (details in malformed) assertNull(details, DesigneeRecords.decode(goodRow.copy(id = 9, details = details)))
        assertNull(DesigneeRecords.decode(goodRow.copy(id = 9, status = DesigneeRecords.REVOKED))) // Status mismatch.
        assertNull(DesigneeRecords.decode(goodRow.copy(id = 9, title = "Dr. Demo")))
        assertNull(DesigneeRecords.decode(goodRow.copy(id = 9, kind = "medication")))

        // Stored malformed rows: listed as unreadable, never in the directory, deletable.
        val bad = db.careDao().insert(rawRow(alice, json { put("v", 2) }))
        val directory = RoomDesigneeDirectory(db)
        assertEquals(listOf(inserted), directory.contactsOf(alice).map { it.contactId })
        assertNull(directory.contact(alice, bad))
        val contacts = repo(alice)
        assertEquals(DesigneeEntry.Unreadable(bad), contacts.observeContacts().first().valueIfCurrent()!!.last())
        assertEquals(DesigneeRepository.Result.Changed, contacts.edit(bad, 0, input(name = "New", phone = "202-555-0109", email = "")))
        assertTrue(contacts.delete(bad))
    }

    @Test
    fun accountsAndSessionsAreIsolated() = runBlocking<Unit> {
        val aliceContact = repo(alice).addOk()
        val bobContacts = repo(bob)
        assertTrue(bobContacts.observeContacts().first().valueIfCurrent()!!.isEmpty())
        assertEquals(DesigneeRepository.Result.NotFound, bobContacts.edit(aliceContact.id, 0, input()))
        assertEquals(DesigneeRepository.Result.NotFound, bobContacts.revoke(aliceContact.id, 0))
        assertFalse(bobContacts.delete(aliceContact.id))
        assertNull(RoomDesigneeDirectory(db).contact(bob, aliceContact.id))
        assertTrue(RoomDesigneeDirectory(db).contactsOf(bob).isEmpty())
        assertEquals(0L, (db.careDao().designee(aliceContact.id, alice)?.let(DesigneeRecords::decode))!!.revision) // Untouched.

        // After Bob's login, Alice's earlier repository can neither read nor write.
        val aliceAgain = repo(alice)
        session.logout()
        session.login(bob)
        assertNull(aliceAgain.observeContacts().firstOrNull()?.valueIfCurrent()) // A stale login observes nothing.
        assertThrows(IllegalStateException::class.java) { runBlocking { aliceAgain.add(input(name = "Late", phone = "202-555-0105", email = "")) } }
        // A session that ends inside the write's transaction rolls it back (final check).
        val ending = SessionManager { 0L }.also { it.login(alice) }
        val racing = DesigneeRepository(db, checkNotNull(SessionBinding.of(ending, alice))) { ending.logout(); now }
        assertThrows(IllegalStateException::class.java) { runBlocking { racing.add(input(name = "Rolled Back", phone = "202-555-0106", email = "")) } }
        assertEquals(listOf(aliceContact.id), db.careDao().designees(alice).map { it.id })
    }

    @Test
    fun accountDeletionRemovesContactsAndOtherKindsAreUnaffected() = runBlocking<Unit> {
        val contact = repo(alice).addOk()
        // Medication, Communication and doctor data of the same account, side by side.
        val schedule = ReminderSchedule("1 tablet", "Daily", LocalTime.NOON, LocalDate.now(), LocalDate.now().plusDays(3)).encode()
        val dose = db.careDao().insert(CareRecord(userId = alice, kind = MedicationDoses.KIND, title = "Demo Medicine A", details = schedule,
            status = MedicationDoses.RECORDED, created = now))
        val communication = CommunicationRepository(db, checkNotNull(SessionBinding.of(session, alice)))
        communication.recordReply("Demo reply", "Fictional text")
        db.doctorDao().insert(DoctorEntity(userId = alice, name = "Dr. Demo Fictional", phone = "+12025550199", email = "dr.demo@example.test"))
        assertEquals(listOf(dose), db.careDao().openDoses(alice).map { it.id })
        assertEquals(listOf(dose), db.careDao().pending().map { it.id })
        assertEquals(listOf(dose), db.careDao().doseCheckCandidates(Long.MAX_VALUE, 0, 50).map { it.id })
        assertEquals(1, communication.observeReplies().first().valueIfCurrent()!!.size)
        assertTrue(communication.observeOutgoing().first().valueIfCurrent()!!.isEmpty())
        assertEquals(listOf(dose), MedicationRepository(db, checkNotNull(SessionBinding.of(session, alice))).observeDoses().first().valueIfCurrent()!!.map { it.id })
        // Doctors are never designees; medication rows never decode as contacts.
        assertEquals(listOf(contact.id), RoomDesigneeDirectory(db).contactsOf(alice).map { it.contactId })
        assertNull(DesigneeRecords.decode(db.careDao().byId(dose)!!))
        assertNull(RoomDesigneeDirectory(db).contact(alice, dose))
        // Medication writes never touch a designee row, even by its id.
        assertEquals(0, db.careDao().status(contact.id, alice, MedicationDoses.TAKEN_SELF_REPORTED))
        assertEquals(0, db.careDao().updateDetails(contact.id, db.careDao().byId(contact.id)!!.details, "{}"))

        db.openHelper.writableDatabase.execSQL("DELETE FROM users WHERE id = ?", arrayOf(alice))
        assertTrue(db.careDao().designees(alice).isEmpty())
        assertNull(db.careDao().byId(contact.id))
    }

    @Test
    fun pendingDeliveriesFollowRevocationEditsAndDeletion() = runBlocking<Unit> {
        val contacts = repo(alice)
        val c = contacts.addOk()
        val other = contacts.addOk(input(name = "Second", phone = "202-555-0102", email = "second@example.test"))
        val directory = RoomDesigneeDirectory(db)
        now += 1_000
        suspend fun alert(reading: Long): Map<String, Long> {
            val event = MonitoringEvent.VitalOutOfLimit(alice, reading, 0, "HEART_RATE", now - 1, now)
            db.withTransaction { MonitoringRecorder.recordInTransaction(db, event, directory) }
            val alertId = db.monitoringDao().alerts(alice).single { it.sourceId == reading }.id
            return db.monitoringDao().deliveriesForAlert(alertId, alice).associate { "${it.delivery.channel}|${it.delivery.recipientKey}" to it.delivery.id }
        }
        val processor = DesigneeHandoffProcessor(RoomDesigneeDeliveryAttempts(db), directory, { now })
        val first = alert(1)
        assertEquals(setOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:${c.id}", "DESIGNEE_EMAIL|contact:${c.id}",
            "DESIGNEE_SMS|contact:${other.id}", "DESIGNEE_EMAIL|contact:${other.id}"), first.keys)
        val stored = db.monitoringDao().alerts(alice).toString() + first.values.map { db.monitoringDao().delivery(it) }
        for (secret in listOf("2025550", "example.test", "Demo")) assertFalse(secret, stored.contains(secret)) // Ids only.

        // Rename only: still handed off, to the stored number.
        now += 1_000
        contacts.edit(c.id, 0, input(name = "Demo Renamed"))
        assertEquals(HandoffResult.ComposerOpened, processor.handOff(first.getValue("DESIGNEE_SMS|contact:${c.id}"), alice, launcher))
        assertEquals("+12025550101", opened.single().destination)
        // A new address after the alert: that channel's pending delivery is not handed to it.
        now += 1_000
        contacts.edit(c.id, 1, input(name = "Demo Renamed", email = "new.address@example.test"))
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), processor.handOff(first.getValue("DESIGNEE_EMAIL|contact:${c.id}"), alice, launcher))
        // Revoked, then deleted.
        contacts.revoke(other.id, 0)
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), processor.handOff(first.getValue("DESIGNEE_SMS|contact:${other.id}"), alice, launcher))
        contacts.delete(other.id)
        // Since Stage 3 the revocation already invalidated both of its rows, so the later deletion finds none outstanding.
        assertEquals(HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), processor.handOff(first.getValue("DESIGNEE_EMAIL|contact:${other.id}"), alice, launcher))
        assertEquals(1, opened.size)

        // A new alert is planned from the contacts as they are now; a deleted contact's id is never reused.
        val second = alert(2)
        assertEquals(setOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:${c.id}", "DESIGNEE_EMAIL|contact:${c.id}"), second.keys)
        val replacement = contacts.addOk(input(name = "Replacement", phone = "202-555-0103", email = ""))
        assertTrue(replacement.id > other.id)
        assertFalse(first.keys.any { it.endsWith("contact:${replacement.id}") })
    }

    @Test
    fun directoryStorageFailuresAreReportedAsUnavailable() = runBlocking<Unit> {
        repo(alice).addOk()
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE care_records RENAME TO care_records_unavailable")
        try {
            assertThrows(MonitoringStorageUnavailable::class.java) { runBlocking { RoomDesigneeDirectory(db).contactsOf(alice) } }
            assertThrows(MonitoringStorageUnavailable::class.java) { runBlocking { RoomDesigneeDirectory(db).contact(alice, 1) } }
        } finally {
            raw.execSQL("ALTER TABLE care_records_unavailable RENAME TO care_records")
        }
    }

    @Test
    fun contactsPersistInRoomV11WithoutAnySchemaChange() = runBlocking<Unit> {
        // An existing v11 install (built from the exported 11.json; Room validates its identity on open), with a dose already stored.
        ExportedSchema.create(context, V11_FILE, 11).close()
        val opened = Room.databaseBuilder(context, PhmsDatabase::class.java, V11_FILE).addMigrations(*PhmsDatabase.MIGRATIONS).build()
        val owner: Long
        try {
            owner = opened.userDao().insert(testUser("UpgradeUser1"))
            val dose = opened.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = "Demo Medicine A", details = "{}",
                status = MedicationDoses.RECORDED, created = 1))
            val contact = repo(owner, opened).addOk()
            assertEquals(11, opened.openHelper.readableDatabase.version)
            assertEquals(listOf(dose), opened.careDao().openDoses(owner).map { it.id }) // The existing dose is untouched.
            assertTrue(contact.id > dose)
        } finally {
            opened.close()
        }
        val reopened = Room.databaseBuilder(context, PhmsDatabase::class.java, V11_FILE).addMigrations(*PhmsDatabase.MIGRATIONS).build()
        try {
            assertEquals(listOf("Demo Contact"), RoomDesigneeDirectory(reopened).contactsOf(owner).map { reopened.careDao().designee(it.contactId, owner)!!.let(DesigneeRecords::decode)!!.name })
        } finally {
            reopened.close()
        }
        // And a v10 install upgrades to v11 and can store contacts.
        ExportedSchema.create(context, V10_FILE, 10).close()
        val upgraded = Room.databaseBuilder(context, PhmsDatabase::class.java, V10_FILE).addMigrations(*PhmsDatabase.MIGRATIONS).build()
        try {
            val owner = upgraded.userDao().insert(testUser("UpgradeTen01"))
            assertTrue(repo(owner, upgraded).add(input()) is DesigneeRepository.Result.Saved)
            assertEquals(11, upgraded.openHelper.readableDatabase.version)
        } finally {
            upgraded.close()
        }
    }

    private companion object {
        const val V11_FILE = "designee-v11-test.db"
        const val V10_FILE = "designee-v10-test.db"
        val UPGRADE_FILES = listOf(V11_FILE, V10_FILE)
    }
}
