package com.phms.app.vitals

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.ExportedSchema
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.VitalSignEntity
import com.phms.app.data.VitalSignsRepository
import com.phms.app.data.heartRate
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * VIT-001 to VIT-004 through the feature service on the canonical PhmsDatabase. Each account
 * gets its own test-only SessionManager so two accounts can be active at once; production uses
 * the single LoginViewModel session.
 */
@RunWith(AndroidJUnit4::class)
class VitalSignsServiceTest {
    private val zone = ZoneOffset.UTC
    private val now = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(zone).toEpochMilli()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: PhmsDatabase
    private var alice = 0L
    private var bob = 0L
    private val events = java.util.Collections.synchronizedList(mutableListOf<VitalOutOfLimitEvent>())

    /** Runs synchronously as each SQL statement starts (failure and session-change injection). */
    @Volatile private var onSql: ((String) -> Unit)? = null

    @Before
    fun setUp() = runBlocking<Unit> {
        context.deleteDatabase(FILE)
        db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .setQueryCallback({ sql, _ -> onSql?.invoke(sql) }, java.util.concurrent.Executor { it.run() })
            .build()
        alice = db.userDao().insert(testUser("AliceVitUi"))
        bob = db.userDao().insert(testUser("BobVitUi01"))
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(FILE)
    }

    private class Signed(val service: VitalSignsService, val session: SessionManager)

    private fun signIn(
        userId: Long,
        database: PhmsDatabase = db,
        handoff: VitalAlertHandoff = VitalAlertHandoff { events += it }
    ): Signed {
        val session = SessionManager { 0L }
        session.login(userId)
        val repository = VitalSignsRepository(database, checkNotNull(SessionBinding.of(session, userId)))
        return Signed(VitalSignsService(repository, handoff, { now }, { zone }), session)
    }

    private fun reading(type: VitalType, v1: String, v2: String = "", time: String = "08:30") =
        VitalReadingInput(type.code, v1, v2, type.unit, "2026-11-26", time)

    private suspend fun saved(service: VitalSignsService, input: VitalReadingInput) =
        service.record(input) as VitalSaveResult.Saved

    private suspend fun loaded(service: VitalSignsService, id: Long) =
        (service.loadForEdit(id) as VitalEditLoad.Loaded).reading

    /** Edit as the screen does: load the current version, then submit. */
    private suspend fun edit(service: VitalSignsService, id: Long, input: VitalReadingInput) =
        service.edit(id, input, loaded(service, id))

    @Test
    fun recordsAllFourTypesWithUnitsAndTimes() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        saved(vitals, reading(VitalType.BLOOD_PRESSURE, "120", "80", "08:00"))
        saved(vitals, reading(VitalType.GLUCOSE, "95.5", time = "08:10"))
        saved(vitals, reading(VitalType.CHOLESTEROL, "190", time = "08:20"))
        saved(vitals, reading(VitalType.HEART_RATE, "72", time = "08:30"))

        val rows = db.vitalSignDao().observeForUser(alice).first()
        assertEquals(listOf("HEART_RATE", "CHOLESTEROL", "GLUCOSE", "BLOOD_PRESSURE"), rows.map { it.type })
        assertEquals(listOf("bpm", "mg/dL", "mg/dL", "mmHg"), rows.map { it.unit })
        val bp = rows.last()
        assertEquals(120.0, bp.value1, 0.0)
        assertEquals(80.0, bp.value2!!, 0.0)
        assertEquals(LocalDateTime.of(2026, 11, 26, 8, 0).toInstant(zone).toEpochMilli(), bp.recordedAt)
        assertTrue(rows.all { it.userId == alice && it.updatedAt == 0L && !it.outOfLimit })
        assertTrue(db.vitalSignDao().observeForUser(bob).first().isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun readingsAndCustomizedLimitsPersistAcrossReopen() = runBlocking<Unit> {
        fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, FILE)
            .addMigrations(*PhmsDatabase.MIGRATIONS).addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        val first = open()
        val owner = first.userDao().insert(testUser("PersistVit1"))
        val vitals = signIn(owner, first).service
        saved(vitals, reading(VitalType.HEART_RATE, "72"))
        assertEquals(VitalLimitsSaveResult.Saved, vitals.saveLimits(VitalLimitsInput(VitalType.HEART_RATE.code, "60", "100")))
        first.close()

        val reopened = open()
        try {
            val again = signIn(owner, reopened).service
            assertEquals(72.0, reopened.vitalSignDao().observeForUser(owner).first().single().value1, 0.0)
            val limits = again.effectiveLimits(VitalType.HEART_RATE)
            assertTrue(limits.customized)
            assertEquals(VitalRange(60.0, 100.0), limits.limits.first)
            assertTrue(saved(again, reading(VitalType.HEART_RATE, "105")).outOfLimit)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun invalidReadingsAreNeverSaved() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        val inputs = listOf(
            reading(VitalType.HEART_RATE, ""),
            reading(VitalType.HEART_RATE, "abc"),
            reading(VitalType.HEART_RATE, "NaN"),
            reading(VitalType.HEART_RATE, "Infinity"),
            reading(VitalType.HEART_RATE, "500"),
            reading(VitalType.BLOOD_PRESSURE, "120"),
            reading(VitalType.BLOOD_PRESSURE, "80", "90"),
            reading(VitalType.HEART_RATE, "72").copy(unit = "mmHg"),
            reading(VitalType.HEART_RATE, "72").copy(date = "2026-02-30"),
            reading(VitalType.HEART_RATE, "72", time = "12:30"), // Future.
            VitalReadingInput("TEMPERATURE", "37", "", "C", "2026-11-26", "08:00")
        )
        for (input in inputs) assertTrue(input.toString(), vitals.record(input) is VitalSaveResult.Invalid)
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun defaultLimitsApplyWithoutAnySavedRowAndBoundariesAreInclusive() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        for (type in VitalType.entries) {
            val limits = vitals.effectiveLimits(type)
            assertFalse(limits.customized)
            assertEquals(type.defaultLimits, limits.limits)
        }
        assertTrue(db.vitalLimitDao().observeForUser(alice).first().isEmpty()) // Nothing seeded.

        assertFalse(saved(vitals, reading(VitalType.HEART_RATE, "110")).outOfLimit)
        assertTrue(saved(vitals, reading(VitalType.HEART_RATE, "110.5")).outOfLimit)
        assertFalse(saved(vitals, reading(VitalType.HEART_RATE, "50")).outOfLimit)
        assertTrue(saved(vitals, reading(VitalType.HEART_RATE, "49")).outOfLimit)
        assertFalse(saved(vitals, reading(VitalType.BLOOD_PRESSURE, "140", "90")).outOfLimit)
        assertTrue(saved(vitals, reading(VitalType.BLOOD_PRESSURE, "141", "90")).outOfLimit)
        assertTrue(saved(vitals, reading(VitalType.BLOOD_PRESSURE, "140", "91")).outOfLimit)
        assertTrue(saved(vitals, reading(VitalType.BLOOD_PRESSURE, "120", "59")).outOfLimit)
        assertFalse(saved(vitals, reading(VitalType.GLUCOSE, "180")).outOfLimit)
        assertTrue(saved(vitals, reading(VitalType.GLUCOSE, "181")).outOfLimit)
        assertFalse(saved(vitals, reading(VitalType.CHOLESTEROL, "240")).outOfLimit)
        assertTrue(saved(vitals, reading(VitalType.CHOLESTEROL, "241")).outOfLimit)

        val stored = db.vitalSignDao().observeForUser(alice).first().associate { it.id to it.outOfLimit }
        assertEquals(12, stored.size)
        assertEquals(stored.values.count { it }, events.size)
    }

    @Test
    fun customizedLimitsApplyOnlyToTheirAccountAndCanBeReset() = runBlocking<Unit> {
        val aliceVitals = signIn(alice).service
        val bobVitals = signIn(bob).service
        assertEquals(VitalLimitsSaveResult.Saved,
            aliceVitals.saveLimits(VitalLimitsInput(VitalType.BLOOD_PRESSURE.code, "100", "130", "65", "85")))
        assertTrue(aliceVitals.saveLimits(VitalLimitsInput(VitalType.BLOOD_PRESSURE.code, "130", "100", "65", "85"))
            is VitalLimitsSaveResult.Invalid)

        assertTrue(saved(aliceVitals, reading(VitalType.BLOOD_PRESSURE, "135", "80")).outOfLimit)
        assertFalse(saved(bobVitals, reading(VitalType.BLOOD_PRESSURE, "135", "80")).outOfLimit)
        assertFalse(bobVitals.effectiveLimits(VitalType.BLOOD_PRESSURE).customized)

        assertEquals(VitalLimitsSaveResult.Saved, aliceVitals.resetLimits(VitalType.BLOOD_PRESSURE))
        assertEquals(VitalType.BLOOD_PRESSURE.defaultLimits, aliceVitals.effectiveLimits(VitalType.BLOOD_PRESSURE).limits)
        assertFalse(saved(aliceVitals, reading(VitalType.BLOOD_PRESSURE, "135", "80")).outOfLimit)
    }

    @Test
    fun changingLimitsDoesNotRewriteSavedReadings() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        val id = saved(vitals, reading(VitalType.HEART_RATE, "105")).readingId
        vitals.saveLimits(VitalLimitsInput(VitalType.HEART_RATE.code, "60", "100"))
        val stored = db.vitalSignDao().getById(id, alice)!!
        assertFalse(stored.outOfLimit) // Result at save time is kept.
        assertEquals(105.0, stored.value1, 0.0)
        assertEquals(0L, stored.updatedAt)
        assertTrue(events.isEmpty()) // No retroactive alert.
    }

    @Test
    fun monitoringHandoffFiresOncePerTransitionAfterCommit() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        val inLimit = saved(vitals, reading(VitalType.HEART_RATE, "80")).readingId
        assertTrue(events.isEmpty())

        val high = saved(vitals, reading(VitalType.HEART_RATE, "130")).readingId
        val event = events.single()
        assertEquals(VitalOutOfLimitEvent(alice, high, 0, VitalType.HEART_RATE, 130.0, null, "bpm",
            LocalDateTime.of(2026, 11, 26, 8, 30).toInstant(zone).toEpochMilli(), VitalType.HEART_RATE.defaultLimits), event)
        assertTrue(db.vitalSignDao().getById(high, alice)!!.outOfLimit) // Committed before the handoff.

        // Edit in -> out: one new event. Out -> out: none. Out -> in: none.
        assertTrue((edit(vitals, inLimit, reading(VitalType.HEART_RATE, "140")) as VitalSaveResult.Saved).outOfLimit)
        assertEquals(2, events.size)
        assertEquals(inLimit, events.last().readingId)
        edit(vitals, inLimit, reading(VitalType.HEART_RATE, "150"))
        assertEquals(2, events.size)
        assertFalse((edit(vitals, high, reading(VitalType.HEART_RATE, "90")) as VitalSaveResult.Saved).outOfLimit)
        assertEquals(2, events.size)
    }

    @Test
    fun failingHandoffNeverUndoesTheSavedReading() = runBlocking<Unit> {
        val vitals = signIn(alice, handoff = VitalAlertHandoff { error("Monitoring unavailable") }).service
        val result = saved(vitals, reading(VitalType.GLUCOSE, "400"))
        assertTrue(result.outOfLimit)
        assertTrue(db.vitalSignDao().getById(result.readingId, alice)!!.outOfLimit)
    }

    @Test
    fun editKeepsIdentityOwnerAndTypeAndRejectsOtherAccounts() = runBlocking<Unit> {
        val aliceVitals = signIn(alice).service
        val bobVitals = signIn(bob).service
        val id = saved(aliceVitals, reading(VitalType.BLOOD_PRESSURE, "120", "80")).readingId

        val form = loaded(aliceVitals, id).input
        assertEquals(VitalReadingInput("BLOOD_PRESSURE", "120", "80", "mmHg", "2026-11-26", "08:30",
            LocalOccurrence("2026-11-26", "08:30", "Z", 0)), form)

        val edited = edit(aliceVitals, id, form.copy(value1 = "125", value2 = "82", time = "09:15")) as VitalSaveResult.Saved
        assertEquals(id, edited.readingId)
        val row = db.vitalSignDao().getById(id, alice)!!
        assertEquals(alice, row.userId)
        assertEquals("BLOOD_PRESSURE", row.type)
        assertEquals(125.0, row.value1, 0.0)
        assertEquals(82.0, row.value2!!, 0.0)
        assertEquals(LocalDateTime.of(2026, 11, 26, 9, 15).toInstant(zone).toEpochMilli(), row.recordedAt)
        assertEquals(now, row.updatedAt)
        assertEquals(1, db.vitalSignDao().observeForUser(alice).first().size)

        // Type cannot change; invalid edits change nothing.
        assertTrue(edit(aliceVitals, id, reading(VitalType.HEART_RATE, "72")) is VitalSaveResult.Invalid)
        assertTrue(edit(aliceVitals, id, form.copy(value1 = "70", value2 = "90")) is VitalSaveResult.Invalid)
        assertEquals(row, db.vitalSignDao().getById(id, alice))

        // Bob using Alice's reading id (manipulated id): not found, nothing changed.
        assertEquals(VitalEditLoad.NotFound, bobVitals.loadForEdit(id))
        val aliceBaseline = loaded(aliceVitals, id)
        assertEquals(VitalSaveResult.NotFound, bobVitals.edit(id, form.copy(value1 = "200", value2 = "100"), aliceBaseline))
        assertEquals(VitalSaveResult.NotFound, aliceVitals.edit(999_999, form, aliceBaseline))
        assertEquals(row, db.vitalSignDao().getById(id, alice))
        assertTrue(db.vitalSignDao().observeForUser(bob).first().isEmpty())
    }

    @Test
    fun endedOrExpiredSessionsSaveNothing() = runBlocking<Unit> {
        val signed = signIn(alice)
        val id = saved(signed.service, reading(VitalType.HEART_RATE, "72")).readingId
        val baseline = loaded(signed.service, id)
        signed.session.logout()
        assertEquals(VitalSaveResult.SessionEnded, signed.service.record(reading(VitalType.HEART_RATE, "80")))
        assertEquals(VitalSaveResult.SessionEnded, signed.service.edit(id, reading(VitalType.HEART_RATE, "90"), baseline))
        assertEquals(VitalEditLoad.SessionEnded, signed.service.loadForEdit(id))
        assertEquals(VitalLimitsSaveResult.SessionEnded,
            signed.service.saveLimits(VitalLimitsInput(VitalType.HEART_RATE.code, "60", "100")))
        assertEquals(VitalLimitsSaveResult.SessionEnded, signed.service.resetLimits(VitalType.HEART_RATE))

        // Idle expiry with a controllable clock.
        var clock = 0L
        val session = SessionManager { clock }
        session.login(alice)
        val expiring = VitalSignsService(
            VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, alice))), VitalAlertHandoff { events += it },
            { now }, { zone }
        )
        clock += 10 * 60 * 1000L
        assertEquals(VitalSaveResult.SessionEnded, expiring.record(reading(VitalType.HEART_RATE, "300")))

        val rows = db.vitalSignDao().observeForUser(alice).first()
        assertEquals(listOf(72.0), rows.map { it.value1 })
        assertEquals(0L, rows.single().updatedAt)
        assertTrue(db.vitalLimitDao().observeForUser(alice).first().isEmpty())
        assertTrue(events.isEmpty())
    }

    /** An account created before version 9 (here from the exported v8 schema) gets defaults and can record. */
    @Test
    fun accountUpgradedFromVersion8UsesDefaultLimits() = runBlocking<Unit> {
        ExportedSchema.create(context, FILE, 8).use { old ->
            old.execSQL(
                "INSERT INTO users (id, firstName, lastName, loginId, loginIdKey, email, emailKey, phoneRegion, " +
                    "phoneDialingCode, phoneText, passwordHash, passwordSalt, securityQuestion, securityAnswerHash, " +
                    "securityAnswerSalt, failedLoginCount, failedResetCount, resetLockedUntil) VALUES " +
                    "(5, 'Old', 'User', 'OldVital01', 'oldvital01', 'old@example.test', 'old@example.test', 'US', '+1', " +
                    "'+12025550101', x'01', x'02', 'What is your birth city?', x'03', x'04', 0, 0, 0)"
            )
        }
        val upgraded = Room.databaseBuilder(context, PhmsDatabase::class.java, FILE)
            .addMigrations(*PhmsDatabase.MIGRATIONS).addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        try {
            val vitals = signIn(5, upgraded).service
            for (type in VitalType.entries) assertEquals(type.defaultLimits, vitals.effectiveLimits(type).limits)
            assertTrue(saved(vitals, reading(VitalType.GLUCOSE, "200")).outOfLimit)
            assertEquals(1, upgraded.vitalSignDao().observeForUser(5).first().size)
        } finally {
            upgraded.close()
        }
    }

    private fun signInChicago(userId: Long, clock: () -> Long): VitalSignsService {
        val session = SessionManager { 0L }
        session.login(userId)
        val repository = VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, userId)))
        return VitalSignsService(repository, { events += it }, clock, { java.time.ZoneId.of("America/Chicago") })
    }

    /** VIT-003: an unrelated edit of a reading in the second 01:30 of a fall-back keeps its exact instant. */
    @Test
    fun editingASecondOccurrenceReadingNeverShiftsItsTimestamp() = runBlocking<Unit> {
        val second = java.time.Instant.parse("2026-11-01T07:30:42.500Z").toEpochMilli() // 01:30:42.5 CST.
        val id = db.vitalSignDao().insert(VitalSignEntity(userId = alice, type = "HEART_RATE", value1 = 72.0,
            unit = "bpm", recordedAt = second))
        val clock = java.time.Instant.parse("2026-11-26T18:00:00Z").toEpochMilli()
        val vitals = signInChicago(alice) { clock }

        val form = loaded(vitals, id).input
        assertEquals("2026-11-01", form.date)
        assertEquals("01:30", form.time)
        assertEquals(LocalOccurrence("2026-11-01", "01:30", "America/Chicago", -6 * 3600), form.occurrence)
        assertTrue(edit(vitals, id, form.copy(value1 = "75")) is VitalSaveResult.Saved)
        assertEquals(second, db.vitalSignDao().getById(id, alice)!!.recordedAt) // Exact, including seconds.

        // Choosing the other occurrence explicitly moves it to 01:30 CDT.
        assertTrue(edit(vitals, id, loaded(vitals, id).input.copy(
            occurrence = LocalOccurrence("2026-11-01", "01:30", "America/Chicago", -5 * 3600))) is VitalSaveResult.Saved)
        assertEquals(java.time.Instant.parse("2026-11-01T06:30:00Z").toEpochMilli(), db.vitalSignDao().getById(id, alice)!!.recordedAt)

        // New readings: a spring-forward gap time is rejected, a repeated time needs a choice.
        val gap = vitals.record(VitalReadingInput("HEART_RATE", "70", "", "bpm", "2026-03-08", "02:30")) as VitalSaveResult.Invalid
        assertEquals(VitalValidator.DST_GAP, gap.errors.time)
        val ambiguous = vitals.record(VitalReadingInput("HEART_RATE", "70", "", "bpm", "2026-11-01", "01:15")) as VitalSaveResult.Invalid
        assertEquals(VitalValidator.AMBIGUOUS, ambiguous.errors.time)
        val chosen = saved(vitals, VitalReadingInput("HEART_RATE", "70", "", "bpm", "2026-11-01", "01:15",
            LocalOccurrence("2026-11-01", "01:15", "America/Chicago", -6 * 3600)))
        assertEquals(java.time.Instant.parse("2026-11-01T07:15:00Z").toEpochMilli(),
            db.vitalSignDao().getById(chosen.readingId, alice)!!.recordedAt)
    }

    /** SRA §4.2/001 and /003: the unit is entered and can be corrected; only defined units are saved. */
    @Test
    fun unitIsRequiredValidatedAndCorrectable() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        assertEquals(VitalValidator.UNIT_REQUIRED,
            (vitals.record(reading(VitalType.GLUCOSE, "95").copy(unit = "")) as VitalSaveResult.Invalid).errors.unit)
        assertEquals("Use mg/dL for glucose level",
            (vitals.record(reading(VitalType.GLUCOSE, "95").copy(unit = "mmol/L")) as VitalSaveResult.Invalid).errors.unit)
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty())

        // A stored row with an unsupported unit (for example imported) is shown as saved and must be corrected.
        val id = db.vitalSignDao().insert(VitalSignEntity(userId = alice, type = "GLUCOSE", value1 = 95.0,
            unit = "mg/dl", recordedAt = now - 3_600_000))
        val form = loaded(vitals, id).input
        assertEquals("mg/dl", form.unit)
        assertEquals("Use mg/dL for glucose level", (edit(vitals, id, form) as VitalSaveResult.Invalid).errors.unit)
        assertEquals("mg/dl", db.vitalSignDao().getById(id, alice)!!.unit)
        assertTrue(edit(vitals, id, form.copy(unit = "mg/dL")) is VitalSaveResult.Saved)
        val corrected = db.vitalSignDao().getById(id, alice)!!
        assertEquals("mg/dL", corrected.unit)
        assertEquals(95.0, corrected.value1, 0.0) // Not converted.
        assertEquals(now - 3_600_000, corrected.recordedAt)
    }

    @Test
    fun editLoadDistinguishesStorageFailureMissingOtherAccountAndEndedSession() = runBlocking<Unit> {
        val aliceSigned = signIn(alice)
        val id = saved(aliceSigned.service, reading(VitalType.HEART_RATE, "72")).readingId
        // A real storage failure: the table is temporarily unavailable, so Room's read throws SQLiteException.
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE vital_signs RENAME TO vital_signs_unavailable")
        assertEquals(VitalEditLoad.Failed, aliceSigned.service.loadForEdit(id))
        raw.execSQL("ALTER TABLE vital_signs_unavailable RENAME TO vital_signs")
        assertTrue(aliceSigned.service.loadForEdit(id) is VitalEditLoad.Loaded) // Retry succeeds.
        assertEquals(VitalEditLoad.NotFound, aliceSigned.service.loadForEdit(123_456))
        assertEquals(VitalEditLoad.NotFound, signIn(bob).service.loadForEdit(id))
        aliceSigned.session.logout()
        assertEquals(VitalEditLoad.SessionEnded, aliceSigned.service.loadForEdit(id))
    }

    @Test
    fun staleEditIsRejectedAndNothingIsOverwritten() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        val id = saved(vitals, reading(VitalType.HEART_RATE, "72")).readingId
        val first = loaded(vitals, id)
        val second = loaded(vitals, id)
        assertTrue(vitals.edit(id, first.input.copy(value1 = "80"), first) is VitalSaveResult.Saved)
        assertEquals(VitalSaveResult.Conflict, vitals.edit(id, second.input.copy(value1 = "90"), second))
        assertEquals(80.0, db.vitalSignDao().getById(id, alice)!!.value1, 0.0)
    }

    @Test
    fun simultaneousEditsCommitOnceAndReportTheTransitionOnce() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        val id = saved(vitals, reading(VitalType.HEART_RATE, "72")).readingId
        val baseline = loaded(vitals, id)
        val start = kotlinx.coroutines.CompletableDeferred<Unit>()
        val results = (1..8).map { n ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                start.await()
                vitals.edit(id, reading(VitalType.HEART_RATE, (130 + n).toString()), baseline)
            }
        }
        start.complete(Unit)
        val outcomes = results.awaitAll()
        assertEquals(1, outcomes.count { it is VitalSaveResult.Saved })
        assertEquals(7, outcomes.count { it == VitalSaveResult.Conflict })
        assertEquals(1, events.size)
        val stored = db.vitalSignDao().getById(id, alice)!!
        assertTrue(stored.outOfLimit)
        assertEquals(stored.value1, events.single().value1, 0.0)
        assertEquals(stored.updatedAt, events.single().revision)
    }

    @Test
    fun handoffRunsAfterCommitAndSeesTheCommittedReading() = runBlocking<Unit> {
        val observed = mutableListOf<Pair<Boolean, Boolean>>()
        val vitals = signIn(alice, handoff = VitalAlertHandoff { event ->
            val visible = db.query("SELECT outOfLimit FROM vital_signs WHERE id = ?", arrayOf<Any>(event.readingId)).use {
                it.moveToFirst() && it.getInt(0) == 1
            }
            observed += db.inTransaction() to visible
        }).service
        saved(vitals, reading(VitalType.HEART_RATE, "140"))
        assertEquals(listOf(false to true), observed)
    }

    @Test
    fun sessionChangesDuringAnOperationFollowTheFinalCheckContract() = runBlocking<Unit> {
        val signed = signIn(alice)
        // Logout while the INSERT runs (before the final check): rolled back, nothing saved, no event.
        onSql = { sql -> if (sql.startsWith("INSERT OR ABORT INTO `vital_signs`")) { onSql = null; signed.session.logout() } }
        assertEquals(VitalSaveResult.SessionEnded, signed.service.record(reading(VitalType.HEART_RATE, "140")))
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty())
        assertTrue(db.monitoringDao().alerts(alice).isEmpty()) // No alert without the reading.
        assertTrue(events.isEmpty())

        // Logout at the outer commit (after the final check): authorized, committed, reported once.
        val again = signIn(alice)
        // The reading's transaction now also contains the MON-004 alert inserts (their own nested
        // transactions), so track nesting depth on the writing thread and log out on the outer END.
        // Observed order on the writing thread: outer BEGIN, the insert's BEGIN, INSERT, ... so the
        // depth is 2 at the reading's INSERT. Room's invalidation tracker uses other threads.
        var writer: Thread? = null
        var depth = 0
        onSql = { sql ->
            val thread = Thread.currentThread()
            when {
                sql.startsWith("INSERT OR ABORT INTO `vital_signs`") && writer == null -> { writer = thread; depth = 2 }
                writer !== thread -> Unit
                sql.startsWith("BEGIN") -> depth++
                sql == "END TRANSACTION" && --depth == 0 -> { onSql = null; again.session.logout() }
            }
        }
        val result = again.service.record(reading(VitalType.HEART_RATE, "140"))
        assertTrue(result is VitalSaveResult.Saved)
        assertEquals(alice, db.vitalSignDao().observeForUser(alice).first().single().userId)
        assertEquals(1, db.monitoringDao().alerts(alice).size) // The alert committed with the reading.
        assertEquals(1, events.size)
        assertEquals(VitalSaveResult.SessionEnded, again.service.record(reading(VitalType.HEART_RATE, "80")))
    }

    /** Limits round-trip exactly through the form text, including values like 0.0001. */
    @Test
    fun decimalLimitsRoundTripThroughFormTextUnchanged() = runBlocking<Unit> {
        fun open() = Room.databaseBuilder(context, PhmsDatabase::class.java, FILE)
            .addMigrations(*PhmsDatabase.MIGRATIONS).addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        val first = open()
        val owner = first.userDao().insert(testUser("DecimalVit1"))
        val vitals = signIn(owner, first).service
        assertEquals(VitalLimitsSaveResult.Saved, vitals.saveLimits(VitalLimitsInput("CHOLESTEROL", "0.0001", "239.999999")))
        first.close()

        val reopened = open()
        try {
            val again = signIn(owner, reopened).service
            val limits = again.effectiveLimits(VitalType.CHOLESTEROL).limits.first
            // The form shows these texts; submitting them unchanged must succeed and keep the exact values.
            val minText = VitalValidator.format(limits.min)
            val maxText = VitalValidator.format(limits.max)
            assertEquals("0.0001", minText)
            assertEquals("239.999999", maxText)
            assertEquals(VitalLimitsSaveResult.Saved, again.saveLimits(VitalLimitsInput("CHOLESTEROL", minText, maxText)))
            val row = reopened.vitalLimitDao().getForUserAndType(owner, "CHOLESTEROL")!!
            assertEquals(0.0001, row.min1, 0.0)
            assertEquals(239.999999, row.max1, 0.0)
        } finally {
            reopened.close()
        }
    }

    /** A device time-zone change during an edit never reinterprets unchanged date/time fields. */
    @Test
    fun timeZoneChangeDuringEditKeepsTheExactInstantUnlessTheTimeIsChanged() = runBlocking<Unit> {
        var zone: java.time.ZoneId = java.time.ZoneId.of("America/Chicago")
        val session = SessionManager { 0L }
        session.login(alice)
        val clock = java.time.Instant.parse("2026-11-26T18:00:00Z").toEpochMilli()
        val vitals = VitalSignsService(VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, alice))),
            { events += it }, { clock }, { zone })
        val stored = java.time.Instant.parse("2026-11-20T14:05:30Z").toEpochMilli() // 08:05:30 in Chicago.
        val id = db.vitalSignDao().insert(VitalSignEntity(userId = alice, type = "HEART_RATE", value1 = 72.0, unit = "bpm", recordedAt = stored))

        val baseline = loaded(vitals, id)
        assertEquals("08:05", baseline.input.time)
        zone = java.time.ZoneId.of("Asia/Tokyo") // Device zone changes while the form is open.
        assertTrue(vitals.edit(id, baseline.input.copy(value1 = "74"), baseline) is VitalSaveResult.Saved)
        assertEquals(stored, db.vitalSignDao().getById(id, alice)!!.recordedAt)

        // A changed time is interpreted in the zone in force at Submit (Tokyo, UTC+9).
        val next = loaded(vitals, id)
        assertEquals("2026-11-20", next.input.date)
        assertEquals("23:05", next.input.time) // Now shown in Tokyo.
        assertTrue(vitals.edit(id, next.input.copy(time = "09:00"), next) is VitalSaveResult.Saved)
        // 2026-11-20 09:00 in Tokyo is 2026-11-20 00:00 UTC.
        assertEquals(java.time.Instant.parse("2026-11-20T00:00:00Z").toEpochMilli(), db.vitalSignDao().getById(id, alice)!!.recordedAt)
    }

    /** Changing an existing reading to a different repeated time needs a choice made for that time. */
    @Test
    fun changedAmbiguousTimestampRequiresAFreshOccurrenceChoice() = runBlocking<Unit> {
        val clock = java.time.Instant.parse("2026-11-26T18:00:00Z").toEpochMilli()
        val vitals = signInChicago(alice) { clock }
        val id = saved(vitals, VitalReadingInput("HEART_RATE", "70", "", "bpm", "2026-11-01", "01:15",
            LocalOccurrence("2026-11-01", "01:15", "America/Chicago", -6 * 3600))).readingId
        val baseline = loaded(vitals, id)
        // Keeps the old (01:15) choice while moving to 01:45: rejected, not silently reused.
        val stale = vitals.edit(id, baseline.input.copy(time = "01:45"), baseline) as VitalSaveResult.Invalid
        assertEquals(VitalValidator.AMBIGUOUS, stale.errors.time)
        assertEquals(java.time.Instant.parse("2026-11-01T07:15:00Z").toEpochMilli(), db.vitalSignDao().getById(id, alice)!!.recordedAt)
        // A choice made for 01:45 is used.
        assertTrue(vitals.edit(id, baseline.input.copy(time = "01:45",
            occurrence = LocalOccurrence("2026-11-01", "01:45", "America/Chicago", -5 * 3600)), baseline) is VitalSaveResult.Saved)
        assertEquals(java.time.Instant.parse("2026-11-01T06:45:00Z").toEpochMilli(), db.vitalSignDao().getById(id, alice)!!.recordedAt)
    }

    /** A captured transaction receiver cannot read or write once its transaction has ended. */
    @Test
    fun leakedTransactionReceiverIsRejectedAfterTheTransaction() = runBlocking<Unit> {
        val signed = signIn(alice)
        val repository = signed.service.repository
        val id = saved(signed.service, reading(VitalType.HEART_RATE, "72")).readingId
        var fromOtherThread: Result<Any?>? = null
        val leaked = repository.inTransaction {
            assertEquals(72.0, reading(id)!!.value1, 0.0) // Valid inside.
            val receiver = this
            // Even during the transaction, another thread cannot use it. Suspending, bounded wait
            // (no blocking join inside the Room transaction).
            fromOtherThread = kotlinx.coroutines.withTimeout(5_000) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { receiver.reading(id) } }
            }
            receiver
        }
        assertTrue(fromOtherThread!!.exceptionOrNull() is IllegalStateException)

        fun rejected(block: suspend () -> Unit) =
            assertTrue(runCatching { runBlocking { block() } }.exceptionOrNull() is IllegalStateException)
        rejected { leaked.reading(id) }
        rejected { leaked.limits("HEART_RATE") }
        rejected { leaked.insert(heartRate(alice, 99.0)) }
        rejected { leaked.update(id, 1.0, null, "bpm", 1L, 1L, true) }

        // After logout too, and the stored data is untouched.
        signed.session.logout()
        rejected { leaked.reading(id) }
        rejected { leaked.insert(heartRate(alice, 99.0)) }
        val rows = db.vitalSignDao().observeForUser(alice).first()
        assertEquals(listOf(72.0), rows.map { it.value1 })
    }

    /** Several in→out transitions in the same millisecond, and out→in→out, all get distinct event ids. */
    @Test
    fun sameMillisecondTransitionsHaveDistinctEventIds() = runBlocking<Unit> {
        val vitals = signIn(alice).service // Fixed clock: every edit happens at the same millisecond.
        val ids = (1..4).map { saved(vitals, reading(VitalType.HEART_RATE, "80")).readingId }
        for (id in ids) assertTrue((edit(vitals, id, reading(VitalType.HEART_RATE, "140")) as VitalSaveResult.Saved).outOfLimit)
        val flip = ids.first()
        assertFalse((edit(vitals, flip, reading(VitalType.HEART_RATE, "90")) as VitalSaveResult.Saved).outOfLimit)
        assertTrue((edit(vitals, flip, reading(VitalType.HEART_RATE, "150")) as VitalSaveResult.Saved).outOfLimit)

        assertEquals(5, events.size)
        val keys = events.map { it.readingId to it.revision }
        assertEquals(keys.size, keys.toSet().size) // No duplicate event identity.
        assertEquals(listOf(now, now + 2), events.filter { it.readingId == flip }.map { it.revision })
        assertTrue(events.all { it.userId == alice })
        for (event in events.filter { it.readingId != flip }) {
            assertEquals(event.revision, db.vitalSignDao().getById(event.readingId, alice)!!.updatedAt)
        }
        assertEquals(now + 2, db.vitalSignDao().getById(flip, alice)!!.updatedAt)
    }

    /** A limit change racing a save: the save uses one consistent set of limits for its status. */
    @Test
    fun limitUpdateRacingASaveIsSerialized() = runBlocking<Unit> {
        val vitals = signIn(alice).service
        var racer: kotlinx.coroutines.Deferred<VitalLimitsSaveResult>? = null
        onSql = { sql ->
            if (racer == null && sql.contains("FROM vital_limits WHERE userId") && db.inTransaction()) {
                // While the save's transaction holds the limits it read, another caller lowers the limit.
                racer = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    vitals.saveLimits(VitalLimitsInput("HEART_RATE", "50", "100"))
                }
            }
        }
        val result = saved(vitals, reading(VitalType.HEART_RATE, "105"))
        onSql = null
        assertEquals(VitalLimitsSaveResult.Saved, racer!!.await())
        // The save committed with the limits it read (defaults: 50-110), so 105 is within limits.
        assertEquals(VitalType.HEART_RATE.defaultLimits, result.limits)
        assertFalse(result.outOfLimit)
        assertFalse(db.vitalSignDao().getById(result.readingId, alice)!!.outOfLimit)
        // The racing change committed afterwards and applies to the next save.
        assertEquals(VitalRange(50.0, 100.0), vitals.effectiveLimits(VitalType.HEART_RATE).limits.first)
        val next = saved(vitals, reading(VitalType.HEART_RATE, "105"))
        assertTrue(next.outOfLimit)
        assertEquals(VitalRange(50.0, 100.0), next.limits.first)
        assertEquals(listOf(next.readingId), events.map { it.readingId })
    }

    /** Session revoked while the receiver's DAO read is running: the block never gets the data. */
    @Test
    fun receiverReadsReturnNothingIfTheSessionEndsDuringTheQuery() = runBlocking<Unit> {
        for (sql in listOf("FROM vital_signs WHERE id", "FROM vital_limits WHERE userId")) {
            val signed = signIn(alice)
            val repository = signed.service.repository
            val id = saved(signed.service, reading(VitalType.HEART_RATE, "72")).readingId
            signed.service.saveLimits(VitalLimitsInput("HEART_RATE", "60", "100"))
            var received: Any? = "nothing"
            onSql = { query -> if (query.contains(sql)) { onSql = null; signed.session.logout() } }
            val failure = runCatching {
                withTimeout(5_000) {
                    repository.inTransaction {
                        received = if (sql.contains("vital_signs")) reading(id) else limits("HEART_RATE")
                    }
                }
            }.exceptionOrNull()
            onSql = null
            assertTrue("$sql: ${failure}", failure is IllegalStateException)
            assertEquals(sql, "nothing", received) // The block never received the row.
        }
    }

    /** A receiver leaked from one transaction cannot be used inside a later, different transaction. */
    @Test
    fun leakedReceiverCannotBeReusedInsideAnotherTransaction() = runBlocking<Unit> {
        val signed = signIn(alice)
        val repository = signed.service.repository
        val id = saved(signed.service, reading(VitalType.HEART_RATE, "72")).readingId
        val leaked = repository.inTransaction { this }

        var leakedRead: Result<Any?>? = null
        var leakedWrite: Result<Any?>? = null
        val legitimate = repository.inTransaction {
            leakedRead = runCatching { leaked.reading(id) }
            leakedWrite = runCatching { leaked.insert(heartRate(alice, 99.0)) }
            // The receiver of this transaction works normally.
            val current = reading(id)!!
            val newId = insert(heartRate(alice, 80.0))
            assertTrue(update(id, 75.0, null, "bpm", current.recordedAt, now, false))
            newId to limits("HEART_RATE")
        }
        assertTrue(leakedRead!!.exceptionOrNull() is IllegalStateException)
        assertTrue(leakedWrite!!.exceptionOrNull() is IllegalStateException)
        assertNull(legitimate.second)
        val rows = db.vitalSignDao().observeForUser(alice).first().associate { it.id to it.value1 }
        assertEquals(mapOf(id to 75.0, legitimate.first to 80.0), rows) // No 99.0 from the leaked receiver.
    }

    private companion object {
        const val FILE = "phms-vitals-service-test.db"
    }
}
