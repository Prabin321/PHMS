package com.phms.app.upgrade

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.LoginResult
import com.phms.app.LoginService
import com.phms.app.RecoveryService
import com.phms.app.data.DoctorRepository
import com.phms.app.data.MedicineTypeRepository
import com.phms.app.data.MedicineTypeSaveResult
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.RoomLoginStore
import com.phms.app.data.RoomRecoveryStore
import com.phms.app.data.UserRepository
import com.phms.app.data.VitalSignsRepository
import com.phms.app.features.Food
import com.phms.app.features.HealthNote
import com.phms.app.features.HealthStore
import com.phms.app.features.NoteType
import com.phms.app.features.Weight
import com.phms.app.securityQuestions
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalEditLoad
import com.phms.app.vitals.VitalLimitsInput
import com.phms.app.vitals.VitalLimitsSaveResult
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSaveResult
import com.phms.app.vitals.VitalSignsService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 1 of the authentic v9 -> v10 upgrade check (docs/verification/v9-to-v10-upgrade).
 *
 * Compiled against the UNMODIFIED app at commit 5a81580 (Room v9: Vital Signs, no Monitoring
 * tables) and run only with `-e phmsUpgradeFixture populate-v9`. It fills that app's real phms.db
 * through the app's own production classes, covering all eleven v9 tables for two accounts, then
 * records a full row snapshot. It refuses to run if phms.db already exists, so it can never
 * overwrite real data. Skipped in normal test runs (the upgrade package is excluded).
 *
 * This file must compile against 5a81580 and this branch: it uses only APIs present in both.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeV9PopulateTest {
    @Test
    fun populateVersion9DatabaseThroughTheProductionApp() = runBlocking<Unit> {
        assumeTrue(UpgradeFixture.mode() == "populate-v9")
        val context = UpgradeFixture.context()
        check(!context.getDatabasePath(PhmsDatabase.NAME).exists()) { "phms.db already exists; refusing to touch it" }
        check(!UpgradeFixture.snapshotFile(context, "v9").exists()) { "A fixture snapshot already exists" }

        val database = PhmsDatabase.get(context)
        val accounts = UserRepository(database.userDao())
        val alice = (accounts.register(
            RegistrationInput("Alice", "Vitals", ALICE_LOGIN, "alice.vitals@example.test",
                "US", "+1", "202-555-0111 ext. 9", ALICE_PASSWORD, securityQuestions[0], "Maple Grove")
        ) as RegistrationResult.Success).accountId
        val bob = (accounts.register(
            RegistrationInput("Bob", "Vitals", BOB_LOGIN, "bob.vitals@example.test",
                "US", "+1", "(415) 555-0142", BOB_PASSWORD, securityQuestions[2], "Rex")
        ) as RegistrationResult.Success).accountId

        // Login history and nonzero counters.
        val login = LoginService(RoomLoginStore(database), SessionManager())
        assertEquals(LoginResult.SignedIn, login.submit(ALICE_LOGIN, ALICE_PASSWORD))
        assertEquals(LoginResult.SignedIn, login.submit(BOB_LOGIN, BOB_PASSWORD))
        assertEquals(LoginResult.Rejected(1), login.submit(BOB_LOGIN, "Wrong1!x"))
        assertEquals(RecoveryService.Verification.Mismatch,
            RecoveryService(RoomRecoveryStore(database)).verify(ALICE_LOGIN, "alice.vitals@example.test", securityQuestions[0], "wrong"))

        DoctorRepository(database.doctorDao(), alice).add("Dr. Vee Pulse", "202-555-0177 ext. 3", "vee@example.test", "US")
        DoctorRepository(database.doctorDao(), bob).add("Dr. Lumen", "", "lumen@example.test", "US")
        assertEquals(MedicineTypeSaveResult.Added, MedicineTypeRepository(database, alice).add("Alice Vital Tonic"))
        assertEquals(MedicineTypeSaveResult.Added, MedicineTypeRepository(database, bob).add("Bob Vital Herb"))

        val aliceHealth = HealthStore(database, alice) { true }
        aliceHealth.savePlan(alice.toString(), "2026-11-20", "Cut", 2000, 0, 250)
        aliceHealth.addFood(alice.toString(), Food("Oats", 150, "Breakfast", "2026-11-20"), true)
        aliceHealth.saveWeight(alice.toString(), Weight("2026-11-20", 70.25))
        aliceHealth.saveNote(alice.toString(), HealthNote(type = NoteType.RECIPE, title = "Soup", message = "Warm",
            priority = 4, author = "Alice Vitals", fields = mapOf("Steps" to "Boil"), favorite = true))
        val bobHealth = HealthStore(database, bob) { true }
        bobHealth.addFood(bob.toString(), Food("Rice", 300, "Lunch", "2026-11-21"), true)
        bobHealth.saveNote(bob.toString(), HealthNote(title = "Walk", message = "Park", priority = 2, author = "Bob Vitals"))

        // Vital Signs through the v9 production service: custom limits, in- and out-of-limit readings, an edit.
        val aliceVitals = vitals(database, alice)
        assertEquals(VitalLimitsSaveResult.Saved, aliceVitals.saveLimits(VitalLimitsInput("HEART_RATE", "55", "95")))
        assertEquals(VitalLimitsSaveResult.Saved, aliceVitals.saveLimits(VitalLimitsInput("BLOOD_PRESSURE", "95", "135", "65", "85")))
        saved(aliceVitals, VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-20", "08:00"), outOfLimit = false)
        val edited = saved(aliceVitals, VitalReadingInput("HEART_RATE", "88", "", "bpm", "2026-11-20", "09:00"), outOfLimit = false)
        saved(aliceVitals, VitalReadingInput("BLOOD_PRESSURE", "142", "91", "mmHg", "2026-11-21", "07:30"), outOfLimit = true)
        saved(aliceVitals, VitalReadingInput("GLUCOSE", "99", "", "mg/dL", "2026-11-21", "12:15"), outOfLimit = false)
        val baseline = (aliceVitals.loadForEdit(edited) as VitalEditLoad.Loaded).reading
        val change = aliceVitals.edit(edited, VitalReadingInput("HEART_RATE", "120", "", "bpm", "2026-11-20", "09:00"), baseline)
        assertTrue((change as VitalSaveResult.Saved).outOfLimit) // in -> out on v9: no Monitoring table exists to record it.

        val bobVitals = vitals(database, bob)
        assertEquals(VitalLimitsSaveResult.Saved, bobVitals.saveLimits(VitalLimitsInput("GLUCOSE", "80", "160")))
        saved(bobVitals, VitalReadingInput("GLUCOSE", "200", "", "mg/dL", "2026-11-22", "18:45"), outOfLimit = true)
        saved(bobVitals, VitalReadingInput("CHOLESTEROL", "180", "", "mg/dL", "2026-11-22", "18:50"), outOfLimit = false)
        database.close()

        val snapshot = SQLiteDatabase.openDatabase(
            context.getDatabasePath(PhmsDatabase.NAME).path, null, SQLiteDatabase.OPEN_READONLY
        ).use { UpgradeFixture.snapshot(it, UpgradeFixture.V9_TABLES) }
        check(snapshot.getInt("userVersion") == 9) { "Baseline app is not Room v9" }
        check(!snapshot.getJSONObject("schema").has("alerts")) { "Baseline app already has Monitoring tables" }
        val tables = snapshot.getJSONObject("rows")
        for (table in UpgradeFixture.V9_TABLES) check(tables.getJSONArray(table).length() > 0) { "$table is empty" }
        UpgradeFixture.snapshotFile(context, "v9").apply { parentFile?.mkdirs() }.writeText(snapshot.toString(2))
        UpgradeFixture.evidenceFile(context, "v9-baseline").writeText(
            UpgradeFixture.evidence(snapshot, UpgradeFixture.V9_TABLES) { !it.contains("alert") }
                .put("createdBy", "unmodified app classes at the installed build").toString(2)
        )
    }

    private fun vitals(database: PhmsDatabase, owner: Long): VitalSignsService {
        val session = SessionManager() // Test-only instance; production has one in LoginViewModel.
        session.login(owner)
        // A no-op handoff, written as a lambda so this compiles against both 5a81580 and this branch.
        return VitalSignsService(VitalSignsRepository(database, checkNotNull(SessionBinding.of(session, owner))), VitalAlertHandoff { })
    }

    private suspend fun saved(service: VitalSignsService, input: VitalReadingInput, outOfLimit: Boolean): Long {
        val result = service.record(input) as VitalSaveResult.Saved
        assertEquals(outOfLimit, result.outOfLimit)
        return result.readingId
    }

    internal companion object {
        const val ALICE_LOGIN = "AliceVit09"
        const val ALICE_PASSWORD = "Health1!"
        const val BOB_LOGIN = "BobVitals9"
        const val BOB_PASSWORD = "Health2@"
    }
}
