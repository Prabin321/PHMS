package com.phms.app.vitals

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.VitalSignsRepository
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.ui.theme.PHMSTheme
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Compose UI for VIT-001 to VIT-004 on a real in-memory PhmsDatabase and a test-only session. */
class VitalSignsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val zone = ZoneOffset.UTC
    private val now = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(zone).toEpochMilli()
    private lateinit var db: PhmsDatabase
    private val session = SessionManager { 0L }
    private var alice = 0L
    private var bob = 0L
    private var exited = 0
    private val events = mutableListOf<VitalOutOfLimitEvent>()
    @Volatile private var onSql: ((String) -> Unit)? = null

    @Before
    fun setUp() = runBlocking<Unit> {
        db = androidx.room.Room.inMemoryDatabaseBuilder(
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext, PhmsDatabase::class.java
        ).addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .setQueryCallback({ sql, _ -> onSql?.invoke(sql) }, java.util.concurrent.Executor { it.run() })
            .build()
        alice = db.userDao().insert(testUser("AliceVitScr"))
        bob = db.userDao().insert(testUser("BobVitScr1"))
    }

    @After
    fun tearDown() = db.close()

    private fun service(userId: Long): VitalSignsService {
        session.login(userId)
        val repository = VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, userId)))
        return VitalSignsService(repository, { events += it }, { now }, { zone })
    }

    private fun show(service: VitalSignsService) {
        compose.setContent { PHMSTheme { VitalSignsScreen(service, onExit = { exited++ }) } }
    }

    private fun field(label: String): SemanticsNodeInteraction = compose.onNode(hasSetTextAction() and hasText(label))

    private fun type(label: String, text: String) {
        field(label).performScrollTo().performTextClearance()
        field(label).performTextInput(text)
    }

    private fun unit(name: String) = compose.onNode(hasContentDescription("Unit $name")).performScrollTo().performClick()

    private fun submit() = compose.onNode(hasText("Submit") and hasClickAction()).performScrollTo().performClick()

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun gone(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()

    private fun rows(owner: Long) = runBlocking { db.vitalSignDao().observeForUser(owner).first() }

    @Test
    fun recordEachTypeShowsItInTheListWithItsUnit() {
        show(service(alice))
        compose.onNodeWithText("No readings saved yet").assertExists()
        val entries = listOf(
            Triple("Blood pressure", listOf("Systolic *" to "120", "Diastolic *" to "80"), "120/80 mmHg"),
            Triple("Glucose level", listOf("Glucose level *" to "95"), "95 mg/dL"),
            Triple("Cholesterol", listOf("Cholesterol *" to "190"), "190 mg/dL"),
            Triple("Heart rate", listOf("Heart rate *" to "72"), "72 bpm")
        )
        for ((label, values, shown) in entries) {
            compose.onNodeWithText("Record").performClick()
            compose.onNode(hasText(label) and hasClickAction()).performClick()
            values.forEach { (fieldLabel, value) -> type(fieldLabel, value) }
            unit(shown.substringAfter(' '))
            submit()
            waitFor("Reading saved")
            waitFor(shown)
        }
        assertEquals(4, rows(alice).size)
        assertTrue(rows(alice).none { it.outOfLimit })
        assertTrue(events.isEmpty())
        compose.onNodeWithText("Back to Dashboard").performScrollTo().performClick()
        assertEquals(1, exited)
    }

    @Test
    fun invalidInputShowsFieldErrorsKeepsTheInputAndSavesNothing() {
        show(service(alice))
        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "abc")
        type("Date (YYYY-MM-DD) *", "2026-02-30")
        submit()
        waitFor(VitalValidator.NOT_A_NUMBER)
        compose.onNodeWithText(VitalValidator.DATE_FORMAT).assertExists()
        compose.onNodeWithText(VitalValidator.UNIT_REQUIRED).assertExists()
        unit("bpm")
        field("Heart rate *").assertTextContains("abc")
        field("Date (YYYY-MM-DD) *").assertTextContains("2026-02-30")

        type("Heart rate *", "999")
        type("Date (YYYY-MM-DD) *", "2026-11-26")
        submit()
        waitFor("Enter a value from 20 to 300 bpm")
        assertTrue(rows(alice).isEmpty())
    }

    @Test
    fun bloodPressureNeedsBothValuesAndSystolicAboveDiastolic() {
        show(service(alice))
        compose.onNodeWithText("Record").performClick()
        unit("mmHg")
        type("Systolic *", "120")
        submit()
        waitFor(VitalValidator.REQUIRED)
        type("Diastolic *", "130")
        submit()
        waitFor(VitalValidator.SYSTOLIC_NOT_GREATER)
        assertTrue(rows(alice).isEmpty())
        type("Diastolic *", "80")
        submit()
        waitFor("120/80 mmHg")
        assertEquals(1, rows(alice).size)
    }

    @Test
    fun outOfLimitReadingShowsADialogAndAMarkedCard() {
        show(service(alice))
        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "130")
        unit("bpm")
        submit()
        waitFor("Reading outside your limits")
        compose.onNode(hasText("130 bpm is outside your limits (50 to 110 bpm)", substring = true) and hasAnyAncestor(isDialog()))
            .assertExists()
        compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
        waitFor("⚠ Outside limits")
        assertTrue(rows(alice).single().outOfLimit)
        assertEquals(1, events.size)
    }

    @Test
    fun editIsPrefilledCancelKeepsStoredDataAndSubmitUpdates() {
        val vitals = service(alice)
        runBlocking {
            vitals.record(VitalReadingInput("GLUCOSE", "95", "", "mg/dL", "2026-11-25", "07:45"))
        }
        val original = rows(alice).single()
        show(vitals)
        waitFor("95 mg/dL")
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        compose.onNodeWithText("Type: Glucose level").assertExists()
        field("Glucose level *").assertTextContains("95")
        field("Date (YYYY-MM-DD) *").assertTextContains("2026-11-25")
        field("Time (HH:MM) *").assertTextContains("07:45")

        type("Glucose level *", "200")
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        waitFor("95 mg/dL")
        assertEquals(original, rows(alice).single())

        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        type("Glucose level *", "105")
        type("Time (HH:MM) *", "08:00")
        submit()
        waitFor("Reading updated")
        waitFor("105 mg/dL")
        compose.onNodeWithText("Edited").assertExists()
        val updated = rows(alice).single()
        assertEquals(original.id, updated.id)
        assertEquals(alice, updated.userId)
        assertEquals(105.0, updated.value1, 0.0)
        assertEquals(now, updated.updatedAt)
    }

    @Test
    fun customizedLimitsAreValidatedSavedAndUsedForNewReadings() {
        show(service(alice))
        compose.onNodeWithText("Limits").performClick()
        compose.onNode(hasContentDescription("Change Heart rate limits")).performScrollTo().performClick()
        type("Maximum (bpm) *", "40")
        submit()
        waitFor(VitalValidator.MIN_NOT_BELOW_MAX)
        type("Maximum (bpm) *", "100")
        submit()
        waitFor("Heart rate limits saved")
        waitFor("50 to 100 bpm")
        compose.onNodeWithText("Your limits").assertExists()

        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "105")
        unit("bpm")
        submit()
        waitFor("Reading outside your limits")
        compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
        assertTrue(rows(alice).single().outOfLimit)

        compose.onNodeWithText("Limits").performClick()
        compose.onNode(hasContentDescription("Change Heart rate limits")).performScrollTo().performClick()
        compose.onNodeWithText("Reset to default").performScrollTo().performClick()
        waitFor("Heart rate limits reset to default")
        waitFor("50 to 110 bpm")
        // The saved reading keeps its status from save time.
        assertTrue(rows(alice).single().outOfLimit)
    }

    @Test
    fun logoutOrAccountSwitchClearsDisplayedRecordsAndBlocksSaving() {
        val vitals = service(alice)
        runBlocking { vitals.record(VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-26", "08:00")) }
        show(vitals)
        waitFor("72 bpm")

        session.logout()
        waitFor(SESSION_ENDED)
        assertTrue(gone("72 bpm"))
        assertTrue(gone("Record"))

        // Bob signs in; Alice's screen still shows nothing and her service cannot save.
        session.login(bob)
        compose.waitForIdle()
        assertTrue(gone("72 bpm"))
        compose.onNodeWithText(SESSION_ENDED).assertExists()
        assertEquals(VitalSaveResult.SessionEnded,
            runBlocking { vitals.record(VitalReadingInput("HEART_RATE", "80", "", "bpm", "2026-11-26", "09:00")) })

        // A new login to Alice does not reactivate the old screen's binding.
        session.logout()
        session.login(alice)
        compose.waitForIdle()
        assertTrue(gone("72 bpm"))
        compose.onNodeWithText(SESSION_ENDED).assertExists()
        assertEquals(1, rows(alice).size)
        assertTrue(rows(bob).isEmpty())
        compose.onNodeWithText("Exit screen").performClick()
        assertEquals(1, exited)
    }

    @Test
    fun openFormAndOutOfLimitDialogDisappearWhenTheSessionEnds() {
        show(service(alice))
        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "130")
        unit("bpm")
        submit()
        waitFor("Reading outside your limits")
        session.logout()
        waitFor(SESSION_ENDED)
        assertTrue(gone("Reading outside your limits"))
        assertTrue(gone("130"))
    }

    @Test
    fun idleExpiryEndsTheScreenWithoutAnyOtherSignal() {
        var clock = 0L
        val expiring = SessionManager { clock }
        expiring.login(alice)
        val repository = VitalSignsRepository(db, checkNotNull(SessionBinding.of(expiring, alice)))
        val vitals = VitalSignsService(repository, { events += it }, { now }, { zone })
        runBlocking { vitals.record(VitalReadingInput("GLUCOSE", "99", "", "mg/dL", "2026-11-26", "08:00")) }
        show(vitals)
        waitFor("99 mg/dL")
        clock += 10 * 60 * 1000L // Nothing calls expireIfIdle().
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(SESSION_ENDED)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(gone("99 mg/dL"))
    }

    @Test
    fun editLoadFailureShowsRetryWithoutRecords() {
        val vitals = service(alice)
        runBlocking { vitals.record(VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-26", "08:00")) }
        show(vitals)
        waitFor("72 bpm")
        // A real storage failure during prefill: the table is temporarily unavailable.
        val raw = db.openHelper.writableDatabase
        raw.execSQL("ALTER TABLE vital_signs RENAME TO vital_signs_unavailable")
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor(LOAD_FAILED)
        assertTrue(gone("Edit reading"))
        raw.execSQL("ALTER TABLE vital_signs_unavailable RENAME TO vital_signs")
        compose.onNodeWithText("Retry").performClick()
        waitFor("Edit reading")
        field("Heart rate *").assertTextContains("72")
    }

    @Test
    fun savedUnitIsShownAndCanBeCorrectedInEdit() {
        val vitals = service(alice)
        runBlocking {
            db.vitalSignDao().insert(com.phms.app.data.VitalSignEntity(userId = alice, type = "GLUCOSE", value1 = 95.0,
                unit = "mg/dl", recordedAt = now - 3_600_000))
        }
        show(vitals)
        waitFor("95 mg/dl") // The saved unit, exactly.
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        compose.onNode(hasContentDescription("Unit mg/dl")).assertIsSelected()
        submit()
        waitFor("Use mg/dL for glucose level")
        unit("mg/dL")
        submit()
        waitFor("Reading updated")
        waitFor("95 mg/dL")
        assertEquals("mg/dL", rows(alice).single().unit)
        assertEquals(95.0, rows(alice).single().value1, 0.0)
    }

    @Test
    fun cancelAndExitDiscardUnsavedChanges() {
        val vitals = service(alice)
        runBlocking { vitals.record(VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-26", "08:00")) }
        show(vitals)
        waitFor("72 bpm")
        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "99")
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        waitFor("72 bpm")
        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        field("Heart rate *").assertTextContains("") // Draft was discarded.
        assertTrue(gone("99"))
        type("Heart rate *", "98")
        compose.onNodeWithText("Exit screen").performScrollTo().performClick()
        assertEquals(1, exited)
        assertEquals(listOf(72.0), rows(alice).map { it.value1 })

        compose.onNodeWithText("Readings").performClick()
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        type("Heart rate *", "150")
        compose.onNodeWithText("Exit screen").performScrollTo().performClick()
        assertEquals(2, exited)
        assertEquals(listOf(72.0), rows(alice).map { it.value1 })
    }

    @Test
    fun logoutWhileAnEditFormIsOpenRemovesIt() {
        val vitals = service(alice)
        runBlocking { vitals.record(VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-26", "08:00")) }
        show(vitals)
        waitFor("72 bpm")
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        type("Heart rate *", "88")
        session.logout()
        waitFor(SESSION_ENDED)
        assertTrue(gone("Edit reading"))
        assertTrue(gone("88"))
        assertTrue(gone("72"))
        assertEquals(listOf(72.0), rows(alice).map { it.value1 })
    }

    @Test
    fun repeatedFallBackTimeAsksWhichOccurrence() {
        session.login(alice)
        val chicago = java.time.ZoneId.of("America/Chicago")
        val clock = java.time.Instant.parse("2026-11-26T18:00:00Z").toEpochMilli()
        val vitals = VitalSignsService(
            VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, alice))), { events += it }, { clock }, { chicago }
        )
        show(vitals)
        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "70")
        unit("bpm")
        type("Date (YYYY-MM-DD) *", "2026-11-01")
        type("Time (HH:MM) *", "01:30")
        waitFor("occurs twice", substring = true)
        submit()
        waitFor(VitalValidator.AMBIGUOUS)
        compose.onNodeWithText("Second (UTC-06:00)").performScrollTo().performClick()
        submit()
        waitFor("Reading saved")
        assertEquals(java.time.Instant.parse("2026-11-01T07:30:00Z").toEpochMilli(), rows(alice).single().recordedAt)

        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "70")
        unit("bpm")
        type("Date (YYYY-MM-DD) *", "2026-03-08")
        type("Time (HH:MM) *", "02:30")
        submit()
        waitFor(VitalValidator.DST_GAP)
        assertEquals(1, rows(alice).size)
    }

    @Test
    fun dateAndTimeStackOnANarrowScreenWithLargeText() {
        val vitals = service(alice)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, fontScale = 2f)
            ) {
                PHMSTheme {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(320.dp)) {
                        VitalSignsScreen(vitals, onExit = { exited++ })
                    }
                }
            }
        }
        compose.onNodeWithText("Record").performClick()
        field("Time (HH:MM) *").performScrollTo()
        // Unclipped positions, both read at the same scroll position.
        val date = field("Date (YYYY-MM-DD) *").fetchSemanticsNode()
        val time = field("Time (HH:MM) *").fetchSemanticsNode()
        assertEquals("same column", date.positionInRoot.x, time.positionInRoot.x, 0.5f)
        assertTrue("time below date", time.positionInRoot.y >= date.positionInRoot.y + date.size.height)
        assertTrue("full width fields", date.size.width > 400 && time.size.width > 400)
        field("Heart rate *").assertDoesNotExist() // Blood pressure is the initial type.
        field("Systolic *").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Submit") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    private fun chicagoService(clock: Long = java.time.Instant.parse("2026-11-26T18:00:00Z").toEpochMilli()): VitalSignsService {
        session.login(alice)
        return VitalSignsService(
            VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, alice))), { events += it }, { clock },
            { java.time.ZoneId.of("America/Chicago") }
        )
    }

    private fun recordHeartRateAt(date: String, time: String) {
        compose.onNodeWithText("Record").performClick()
        compose.onNode(hasText("Heart rate") and hasClickAction()).performClick()
        type("Heart rate *", "70")
        unit("bpm")
        type("Date (YYYY-MM-DD) *", date)
        type("Time (HH:MM) *", time)
    }

    @Test
    fun changingTheTimeOrDateClearsAChosenOccurrence() {
        show(chicagoService())
        recordHeartRateAt("2026-11-01", "01:15")
        compose.onNodeWithText("Second (UTC-06:00)").performScrollTo().performClick()
        compose.onNodeWithText("Second (UTC-06:00)").assertIsSelected()

        // 01:15 -> 01:45: still ambiguous, but the earlier choice no longer applies.
        type("Time (HH:MM) *", "01:45")
        compose.onNodeWithText("First (UTC-05:00)").performScrollTo().assertIsNotSelected()
        compose.onNodeWithText("Second (UTC-06:00)").assertIsNotSelected()
        submit()
        waitFor(VitalValidator.AMBIGUOUS)
        assertTrue(rows(alice).isEmpty())

        // Choose for 01:45, then change the date: the choice is cleared again.
        compose.onNodeWithText("First (UTC-05:00)").performScrollTo().performClick()
        type("Date (YYYY-MM-DD) *", "2026-10-31")
        assertTrue(gone("First (UTC-05:00)")) // Not ambiguous on that date.
        type("Date (YYYY-MM-DD) *", "2026-11-01")
        compose.onNodeWithText("First (UTC-05:00)").performScrollTo().assertIsNotSelected()
        compose.onNodeWithText("Second (UTC-06:00)").performScrollTo().performClick()
        submit()
        waitFor("Reading saved")
        assertEquals(java.time.Instant.parse("2026-11-01T07:45:00Z").toEpochMilli(), rows(alice).single().recordedAt)
    }

    @Test
    fun editingASecondOccurrenceReadingWithoutChangingItsTimeKeepsTheInstant() {
        val stored = java.time.Instant.parse("2026-11-01T07:30:42Z").toEpochMilli()
        runBlocking {
            db.vitalSignDao().insert(com.phms.app.data.VitalSignEntity(userId = alice, type = "HEART_RATE", value1 = 72.0,
                unit = "bpm", recordedAt = stored))
        }
        show(chicagoService())
        waitFor("72 bpm")
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        compose.onNodeWithText("Second (UTC-06:00)").performScrollTo().assertIsSelected()
        type("Heart rate *", "75")
        submit()
        waitFor("Reading updated")
        assertEquals(stored, rows(alice).single().recordedAt)
        assertEquals(75.0, rows(alice).single().value1, 0.0)
    }

    @Test
    fun restoredEditDraftIsDiscardedWhenTheReadingChangedMeanwhile() {
        val vitals = service(alice)
        runBlocking { vitals.record(VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-26", "08:00")) }
        val id = rows(alice).single().id
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restoration.setContent { PHMSTheme { VitalSignsScreen(vitals, onExit = { exited++ }) } }
        waitFor("72 bpm")
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        type("Heart rate *", "88") // Unsaved draft.

        // The reading is changed elsewhere (newer revision) before the screen is recreated.
        runBlocking {
            val baseline = (vitals.loadForEdit(id) as VitalEditLoad.Loaded).reading
            vitals.edit(id, baseline.input.copy(value1 = "95"), baseline)
        }
        restoration.emulateSavedInstanceStateRestore()
        waitFor(DRAFT_DISCARDED)
        field("Heart rate *").assertTextContains("95")
        assertTrue(gone("88"))
        submit()
        waitFor("Reading updated")
        assertEquals(95.0, rows(alice).single().value1, 0.0)
    }

    @Test
    fun restoredEditDraftIsKeptWhenTheReadingDidNotChange() {
        val vitals = service(alice)
        runBlocking { vitals.record(VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-26", "08:00")) }
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restoration.setContent { PHMSTheme { VitalSignsScreen(vitals, onExit = { exited++ }) } }
        waitFor("72 bpm")
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        type("Heart rate *", "88")
        restoration.emulateSavedInstanceStateRestore()
        waitFor("Edit reading")
        field("Heart rate *").assertTextContains("88")
        assertTrue(gone(DRAFT_DISCARDED))
        submit()
        waitFor("Reading updated")
        assertEquals(88.0, rows(alice).single().value1, 0.0)
    }

    /** A draft restored after the device zone changed is discarded; the unchanged instant is kept. */
    @Test
    fun restoredEditDraftIsDiscardedWhenTheDeviceTimeZoneChanged() {
        var zone: java.time.ZoneId = java.time.ZoneId.of("America/Chicago")
        session.login(alice)
        val clock = java.time.Instant.parse("2026-11-26T18:00:00Z").toEpochMilli()
        val vitals = VitalSignsService(
            VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, alice))), { events += it }, { clock }, { zone }
        )
        val stored = java.time.Instant.parse("2026-11-20T14:05:30.250Z").toEpochMilli() // 08:05 Chicago, 23:05 Tokyo.
        runBlocking {
            db.vitalSignDao().insert(com.phms.app.data.VitalSignEntity(userId = alice, type = "HEART_RATE", value1 = 72.0,
                unit = "bpm", recordedAt = stored))
        }
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restoration.setContent { PHMSTheme { VitalSignsScreen(vitals, onExit = { exited++ }) } }
        waitFor("72 bpm")
        compose.onNode(hasContentDescription("Edit reading", substring = true)).performClick()
        waitFor("Edit reading")
        field("Time (HH:MM) *").assertTextContains("08:05")
        type("Heart rate *", "88") // Unsaved Chicago draft.

        zone = java.time.ZoneId.of("Asia/Tokyo") // Device zone changes; the reading's revision does not.
        restoration.emulateSavedInstanceStateRestore()
        waitFor(DRAFT_ZONE_CHANGED)
        field("Date (YYYY-MM-DD) *").assertTextContains("2026-11-20")
        field("Time (HH:MM) *").assertTextContains("23:05") // Current values, in Tokyo.
        field("Heart rate *").assertTextContains("72")
        assertTrue(gone("88"))

        submit() // Unchanged timestamp.
        waitFor("Reading updated")
        assertEquals(stored, rows(alice).single().recordedAt) // Exact original epoch, milliseconds included.
    }
}
