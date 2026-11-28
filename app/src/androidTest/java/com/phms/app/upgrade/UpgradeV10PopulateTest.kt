package com.phms.app.upgrade

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.LoginResult
import com.phms.app.LoginService
import com.phms.app.data.AlertDeliveryStore
import com.phms.app.data.DoctorRepository
import com.phms.app.data.MedicineTypeRepository
import com.phms.app.data.MedicineTypeSaveResult
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.RoomLoginStore
import com.phms.app.data.UserRepository
import com.phms.app.data.VitalSignsRepository
import com.phms.app.features.Food
import com.phms.app.features.HealthNote
import com.phms.app.features.HealthStore
import com.phms.app.features.NoteType
import com.phms.app.features.Weight
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.securityQuestions
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalLimitsInput
import com.phms.app.vitals.VitalLimitsSaveResult
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSaveResult
import com.phms.app.vitals.VitalSignsService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 1 of the authentic v10 -> v11 upgrade check (docs/verification/v10-to-v11-upgrade).
 *
 * Compiled against the UNMODIFIED app at commit 165c14e (Room v10: Monitoring Phase 2C, no
 * care_records) and run only with `-e phmsUpgradeFixture populate-v10`. It fills that app's real
 * phms.db through the app's own production classes, covering all thirteen v10 tables for two
 * accounts, including alerts in different read states and deliveries in different states, then
 * records a full row snapshot. It refuses to run over an existing phms.db and posts no notification.
 *
 * This file must compile against 165c14e and this branch: it uses only APIs present in both.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeV10PopulateTest {
    @Test
    fun populateVersion10DatabaseThroughTheProductionApp() = runBlocking<Unit> {
        assumeTrue(UpgradeFixture.mode() == "populate-v10")
        val context = UpgradeFixture.context()
        check(!context.getDatabasePath(PhmsDatabase.NAME).exists()) { "phms.db already exists; refusing to touch it" }
        check(!UpgradeFixture.snapshotFile(context, "v10").exists()) { "A fixture snapshot already exists" }

        val database = PhmsDatabase.get(context)
        val accounts = UserRepository(database.userDao())
        val alice = (accounts.register(
            RegistrationInput("Alice", "Monitor", ALICE_LOGIN, "alice.monitor@example.test",
                "US", "+1", "202-555-0121 ext. 4", ALICE_PASSWORD, securityQuestions[0], "Oak Ridge")
        ) as RegistrationResult.Success).accountId
        val bob = (accounts.register(
            RegistrationInput("Bob", "Monitor", BOB_LOGIN, "bob.monitor@example.test",
                "US", "+1", "(415) 555-0152", BOB_PASSWORD, securityQuestions[2], "Rex")
        ) as RegistrationResult.Success).accountId

        val login = LoginService(RoomLoginStore(database), SessionManager())
        assertEquals(LoginResult.SignedIn, login.submit(ALICE_LOGIN, ALICE_PASSWORD))
        assertEquals(LoginResult.SignedIn, login.submit(BOB_LOGIN, BOB_PASSWORD))
        assertEquals(LoginResult.Rejected(1), login.submit(BOB_LOGIN, "Wrong1!x"))

        DoctorRepository(database.doctorDao(), alice).add("Dr. Ten Pulse", "202-555-0188", "ten@example.test", "US")
        DoctorRepository(database.doctorDao(), bob).add("Dr. Ten Lumen", "", "lumen10@example.test", "US")
        assertEquals(MedicineTypeSaveResult.Added, MedicineTypeRepository(database, alice).add("Alice Ten Tonic"))
        assertEquals(MedicineTypeSaveResult.Added, MedicineTypeRepository(database, bob).add("Bob Ten Herb"))
        val aliceHealth = HealthStore(database, alice) { true }
        aliceHealth.savePlan(alice.toString(), "2026-11-20", "Cut", 2000, 0, 250)
        aliceHealth.addFood(alice.toString(), Food("Oats", 150, "Breakfast", "2026-11-20"), true)
        aliceHealth.saveWeight(alice.toString(), Weight("2026-11-20", 70.25))
        aliceHealth.saveNote(alice.toString(), HealthNote(type = NoteType.RECIPE, title = "Soup", message = "Warm",
            priority = 4, author = "Alice Monitor", fields = mapOf("Steps" to "Boil"), favorite = true))
        HealthStore(database, bob) { true }.addFood(bob.toString(), Food("Rice", 300, "Lunch", "2026-11-21"), true)

        // Vital Signs with custom limits; out-of-limit readings record v10 alerts and owner deliveries.
        val aliceSession = SessionManager().also { it.login(alice) }
        val aliceBinding = checkNotNull(SessionBinding.of(aliceSession, alice))
        val aliceVitals = VitalSignsService(VitalSignsRepository(database, aliceBinding), VitalAlertHandoff { }) // No wake-up: nothing is posted.
        assertEquals(VitalLimitsSaveResult.Saved, aliceVitals.saveLimits(VitalLimitsInput("HEART_RATE", "55", "95")))
        assertTrue(saved(aliceVitals, VitalReadingInput("HEART_RATE", "72", "", "bpm", "2026-11-20", "08:00")).not())
        assertTrue(saved(aliceVitals, VitalReadingInput("HEART_RATE", "130", "", "bpm", "2026-11-20", "09:00")))
        assertTrue(saved(aliceVitals, VitalReadingInput("BLOOD_PRESSURE", "150", "95", "mmHg", "2026-11-21", "07:30")))
        val bobSession = SessionManager().also { it.login(bob) }
        val bobVitals = VitalSignsService(VitalSignsRepository(database, checkNotNull(SessionBinding.of(bobSession, bob))), VitalAlertHandoff { })
        assertEquals(VitalLimitsSaveResult.Saved, bobVitals.saveLimits(VitalLimitsInput("GLUCOSE", "80", "160")))
        assertTrue(saved(bobVitals, VitalReadingInput("GLUCOSE", "220", "", "mg/dL", "2026-11-22", "18:45")))

        // Read and delivery states: Alice marks one alert seen; Bob's delivery is claimed and completed (no real post).
        val alerts = MonitoringRepository(database, aliceBinding)
        val aliceAlerts = alerts.observeAlerts().first().valueIfCurrent()!!
        assertEquals(2, aliceAlerts.size)
        assertEquals(MonitoringRepository.ReadChange.Changed, alerts.markSeen(aliceAlerts.last().alertId, System.currentTimeMillis()))
        val store = AlertDeliveryStore(database)
        val bobAlert = database.monitoringDao().alerts(bob).single().id
        val bobDelivery = database.monitoringDao().deliveriesForAlert(bobAlert, bob).single().delivery.id
        val claim = store.claim(bobDelivery, System.currentTimeMillis()) as AlertDeliveryStore.ClaimOutcome.Claimed
        assertTrue(store.complete(bobDelivery, claim.token, DeliveryOutcome.PostedLocally, System.currentTimeMillis()) is AlertDeliveryStore.CompleteOutcome.Applied)
        assertEquals(DeliveryChannel.LOCAL_NOTIFICATION, claim.token.delivery.channel)
        aliceSession.logout()
        bobSession.logout()
        database.close()

        val snapshot = SQLiteDatabase.openDatabase(
            context.getDatabasePath(PhmsDatabase.NAME).path, null, SQLiteDatabase.OPEN_READONLY
        ).use { UpgradeFixture.snapshot(it, UpgradeFixture.V10_TABLES) }
        check(snapshot.getInt("userVersion") == 10) { "Baseline app is not Room v10" }
        check(!snapshot.getJSONObject("schema").has("care_records")) { "Baseline app already has care_records" }
        val tables = snapshot.getJSONObject("rows")
        for (table in UpgradeFixture.V10_TABLES) check(tables.getJSONArray(table).length() > 0) { "$table is empty" }
        UpgradeFixture.snapshotFile(context, "v10").apply { parentFile?.mkdirs() }.writeText(snapshot.toString(2))
        UpgradeFixture.evidenceFile(context, "v10-baseline").writeText(
            UpgradeFixture.evidence(snapshot, UpgradeFixture.V10_TABLES) { !it.contains("care_records") }
                .put("createdBy", "unmodified app classes at the installed build").toString(2)
        )
    }

    private suspend fun saved(service: VitalSignsService, input: VitalReadingInput): Boolean =
        (service.record(input) as VitalSaveResult.Saved).outOfLimit

    internal companion object {
        const val ALICE_LOGIN = "AliceMon10"
        const val ALICE_PASSWORD = "Health1!"
        const val BOB_LOGIN = "BobMonit10"
        const val BOB_PASSWORD = "Health2@"
    }
}
