package com.phms.app.upgrade

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.LoginResult
import com.phms.app.LoginService
import com.phms.app.data.AlertDeliveryStore
import com.phms.app.data.ExportedSchema
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationRepository
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.scheduleAcknowledged
import com.phms.app.data.RoomLoginStore
import com.phms.app.data.VitalSignsRepository
import com.phms.app.monitoring.AlertType
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryState
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalSignsService
import com.phms.app.vitals.VitalType
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 2 of the authentic v10 -> v11 upgrade check. Run only with `-e phmsUpgradeFixture verify-v11`,
 * after this integration branch's app was installed over the 165c14e v10 app with `adb install -r`
 * (no uninstall, no data deletion). Skipped in normal test runs. It never deletes phms.db; its last
 * step deletes only the fixture's own Bob account, to prove the cascade.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeV11VerifyTest {
    private val tables = UpgradeFixture.V10_TABLES
    private val added = setOf("care_records", "index_care_records_userId")

    private fun SQLiteDatabase.count(sql: String): Int = rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun productionV10DatabaseUpgradesInPlaceToV11() = runBlocking<Unit> {
        assumeTrue(UpgradeFixture.mode() == "verify-v11")
        val context = UpgradeFixture.context()
        val file = context.getDatabasePath(PhmsDatabase.NAME)
        val before = JSONObject(UpgradeFixture.snapshotFile(context, "v10").readText())

        assertEquals(10, before.getInt("userVersion"))
        assertEquals(ExportedSchema.json(10).getString("identityHash"), before.getString("identityHash"))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { onDisk ->
            assertEquals(before.toString(), UpgradeFixture.snapshot(onDisk, tables).toString()) // Untouched by the install.
        }

        val upgraded = PhmsDatabase.get(context) // Production open path: MIGRATION_10_11, then Room validation.
        upgraded.openHelper.writableDatabase
        val after = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(0, db.count("SELECT COUNT(*) FROM care_records"))
            db.rawQuery("PRAGMA foreign_key_check", null).use { assertEquals(0, it.count) }
            UpgradeFixture.snapshot(db, tables)
        }
        assertEquals(11, after.getInt("userVersion")) // Proposed v11 (provisional).
        assertEquals(ExportedSchema.json(11).getString("identityHash"), after.getString("identityHash"))
        assertEquals(before.getJSONObject("rows").toString(), after.getJSONObject("rows").toString()) // All 13 v10 tables unchanged.
        val oldSchema = before.getJSONObject("schema")
        val newSchema = after.getJSONObject("schema")
        for (name in oldSchema.keys()) if (name != "room_master_table") assertEquals(name, oldSchema.getString(name), newSchema.getString(name))
        assertEquals(added, newSchema.keys().asSequence().filterNot { oldSchema.has(it) }.toSet())

        val users = before.getJSONObject("rows").getJSONArray("users")
        val alice = users.getJSONArray(0).getString(0).toLong()
        val bob = users.getJSONArray(1).getString(0).toLong()
        val session = SessionManager() // Test-only instance; production has one in LoginViewModel.
        val login = LoginService(RoomLoginStore(upgraded), session)
        assertEquals(LoginResult.SignedIn, login.submit(UpgradeV10PopulateTest.BOB_LOGIN, UpgradeV10PopulateTest.BOB_PASSWORD))
        assertEquals(bob, session.currentUserId.value)
        // Bob's processed v10 delivery keeps its completed state.
        val bobAlert = upgraded.monitoringDao().alerts(bob).single()
        val bobDelivery = upgraded.monitoringDao().deliveriesForAlert(bobAlert.id, bob).single().delivery.id
        assertTrue(AlertDeliveryStore(upgraded).record(bobDelivery)!!.state.let { it is DeliveryState.Completed && it.outcome == DeliveryOutcome.PostedLocally })
        session.logout()
        assertEquals(LoginResult.SignedIn, login.submit(UpgradeV10PopulateTest.ALICE_LOGIN, UpgradeV10PopulateTest.ALICE_PASSWORD))
        val binding = checkNotNull(SessionBinding.of(session, alice))

        // Vitals, limits and v10 alerts (with their read state) are served by the v11 classes.
        val vitals = VitalSignsService(VitalSignsRepository(upgraded, binding), VitalAlertHandoff.NoDeliveryWorker)
        assertEquals(3, vitals.repository.observeReadings().first().valueIfCurrent()!!.size)
        assertTrue(vitals.effectiveLimits(VitalType.HEART_RATE).customized)
        val monitoring = MonitoringRepository(upgraded, binding)
        val aliceAlerts = monitoring.observeAlerts().first().valueIfCurrent()!!
        assertEquals(2, aliceAlerts.size)
        assertEquals(1, aliceAlerts.count { !it.readState.isUnread })

        // v11 works on the upgraded file: a missed dose records a MON-003 alert atomically.
        val medication = MedicationRepository(upgraded, binding)
        val schedule = ReminderSchedule("1 tablet", "Once", LocalTime.NOON, LocalDate.now(), LocalDate.now().plusDays(1))
        val dose = medication.scheduleAcknowledged("Upgrade Medicine", schedule, System.currentTimeMillis() + 60_000)
        assertTrue(medication.markMissed(dose.id, System.currentTimeMillis()) is MedicationDoses.Finish.Done)
        val withMissed = monitoring.observeAlerts().first().valueIfCurrent()!!
        assertEquals(3, withMissed.size)
        assertEquals(1, withMissed.count { it.event.type == AlertType.MISSED_DOSE })
        session.logout()

        // Deleting Bob cascades through every owner-scoped table; Alice is untouched.
        assertEquals(1, upgraded.userDao().deleteById(bob))
        val cascade = JSONObject()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            for (table in listOf("vital_signs", "vital_limits", "alerts", "care_records", "doctors", "food")) {
                assertEquals(table, 0, db.count("SELECT COUNT(*) FROM `$table` WHERE userId = $bob"))
            }
            assertEquals(0, db.count("SELECT COUNT(*) FROM alert_deliveries d LEFT JOIN alerts a ON a.id = d.alertId WHERE a.id IS NULL"))
            assertEquals(3, db.count("SELECT COUNT(*) FROM vital_signs WHERE userId = $alice"))
            assertEquals(3, db.count("SELECT COUNT(*) FROM alerts WHERE userId = $alice"))
            assertEquals(1, db.count("SELECT COUNT(*) FROM care_records WHERE userId = $alice"))
            db.rawQuery("PRAGMA foreign_key_check", null).use { assertEquals(0, it.count) }
            cascade.put("bobRowsAfterDelete", 0).put("orphanDeliveries", 0).put("aliceVitalSigns", 3).put("aliceAlerts", 3).put("aliceCareRecords", 1)
        }
        upgraded.close()

        UpgradeFixture.evidenceFile(context, "v11").writeText(
            UpgradeFixture.evidence(after, tables) { !it.contains("care_records") }
                .put("v10RowsSha256", UpgradeFixture.sha256(before.getJSONObject("rows").toString()))
                .put("rowsUnchangedFromV10", true)
                .put("v10DefinitionsUnchanged", true)
                .put("addedSchemaObjects", JSONArray(added.sorted()))
                .put("careRecordsEmptyAfterMigration", true)
                .put("foreignKeyCheckClean", true)
                .put("loginWithOriginalPasswords", "Bob SignedIn, Alice SignedIn")
                .put("v10AlertsServed", "Alice 2 alerts, 1 seen; Bob's delivery still COMPLETED / POSTED_LOCALLY")
                .put("vitalsAndLimitsServed", "Alice 3 readings, HEART_RATE custom")
                .put("v11MissedDoseRecordsAlertAtomically", true)
                .put("accountDeletionCascade", cascade)
                .put("result", "all assertions passed").toString(2)
        )
    }
}
