package com.phms.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.InteractionCheck
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationName
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Medication-series identity in the existing v11 schedule JSON (drug interactions, Stage 1):
 * encoding round trip, compatibility with rows written before it existed, propagation to successor
 * doses, and owner-scoped active series read from real rows. No schema change; in-memory database.
 */
@RunWith(AndroidJUnit4::class)
class MedicationSeriesTest {
    private val t0 = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryPhmsDatabase()
        alice = db.userDao().insert(testUser("AliceSeries"))
        bob = db.userDao().insert(testUser("BobSeries01"))
    }

    @After
    fun tearDown() = db.close()

    private fun schedule(frequency: String = "Daily") =
        ReminderSchedule("1 tablet", frequency, LocalTime.NOON, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30))

    private fun dose(owner: Long, name: String, details: String = schedule().encode(), status: String = MedicationDoses.RECORDED, at: Long = t0) =
        runBlocking { db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND, title = name, details = details, status = status, created = at)) }

    @Test
    fun theSeriesFieldRoundTripsAndOlderRowsStillDecode() {
        assertEquals(42L, ReminderSchedule.decode(schedule().copy(series = 42).encode())!!.series)
        assertNull(ReminderSchedule.decode(schedule().encode())!!.series) // A first dose stores nothing.
        val markOriginal = """{"dosage":"1","frequency":"Daily","time":"12:00","start":"2026-11-26","end":"2026-11-30"}"""
        assertNull(ReminderSchedule.decode(markOriginal)!!.series) // Mark's original v11 format.
        val withReminders = """{"dosage":"1","frequency":"Daily","time":"12:00","start":"2026-11-26","end":"2026-11-30","reminders":2,"lastReminder":5}"""
        assertEquals(2, ReminderSchedule.decode(withReminders)!!.remindersSent) // The integration format.
        assertNull(ReminderSchedule.decode(markOriginal.replace("}", ""","series":0}"""))) // Invalid ids are rejected.
        assertEquals(7L, ReminderSchedule.decode(schedule().copy(series = 7, remindersSent = 3).encode())!!.fresh().series) // Kept for successors.
    }

    @Test
    fun successorDosesContinueTheirSeriesAcrossRecurrence() = runBlocking<Unit> {
        val first = dose(alice, "Warfarin")
        val second = (MedicationDoses.finish(db, first, alice, MedicationDoses.TAKEN_SELF_REPORTED, t0 + 1) as MedicationDoses.Finish.Done).next!!
        val third = (MedicationDoses.finish(db, second.id, alice, MedicationDoses.MISSED_SELF_REPORTED, t0 + 2) as MedicationDoses.Finish.Done).next!!
        assertEquals(first, ReminderSchedule.decode(second.details)!!.series)
        assertEquals(first, ReminderSchedule.decode(third.details)!!.series)
        assertEquals(listOf(first), ActiveMedications.fromRecords(alice, db.careDao().pending()).map { it.seriesId })
        // A row written before the field existed uses its own id; its successor continues from it.
        val historical = dose(alice, "Lisinopril", details = """{"dosage":"1","frequency":"Daily","time":"12:00","start":"2026-11-26","end":"2026-11-30"}""")
        val next = (MedicationDoses.finish(db, historical, alice, MedicationDoses.TAKEN_SELF_REPORTED, t0 + 3) as MedicationDoses.Finish.Done).next!!
        assertEquals(historical, ReminderSchedule.decode(next.details)!!.series)
    }

    @Test
    fun activeSeriesComeOnlyFromTheOwnersOpenValidDoses() = runBlocking<Unit> {
        val warfarin = dose(alice, "Warfarin")
        val sameName = dose(alice, "Warfarin") // A separately added medication with the same name: its own series.
        dose(alice, "Aspirin", status = MedicationDoses.TAKEN_SELF_REPORTED) // Finished: not active.
        dose(alice, "Clarithromycin", details = "not json") // Malformed: ignored, never guessed.
        dose(bob, "Aspirin") // Another account.
        val active = ActiveMedications.fromRecords(alice, db.careDao().pending())
        assertEquals(listOf(warfarin, sameName), active.map { it.seriesId }.sorted())
        val candidate = MedicationName(MedicationId(999_999), "aspirin") // A medicine about to be scheduled (Stage 2).
        val check = MedicationInteractionChecker(DemoInteractionSource).check(alice, candidate, active)
        assertEquals(listOf("$warfarin-999999", "$sameName-999999"), check.findings.map { it.pair.key })
        assertEquals(InteractionCheck.Outcome.LIFE_THREATENING_LISTED, check.outcome)
        val bobCheck = MedicationInteractionChecker(DemoInteractionSource)
            .check(bob, MedicationName(MedicationId(999_998), "warfarin"), ActiveMedications.fromRecords(bob, db.careDao().pending()))
        assertEquals(1, bobCheck.findings.size) // Only Bob's own aspirin.
    }
}
