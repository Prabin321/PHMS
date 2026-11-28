package com.phms.app.upgrade

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.LoginResult
import com.phms.app.LoginService
import com.phms.app.data.ExportedSchema
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomLoginStore
import com.phms.app.data.VitalSignsRepository
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalAlertHandoff
import com.phms.app.vitals.VitalReadingInput
import com.phms.app.vitals.VitalSaveResult
import com.phms.app.vitals.VitalSignsService
import com.phms.app.vitals.VitalType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 2 of the authentic v9 -> v10 upgrade check. Run only with `-e phmsUpgradeFixture verify-v10`,
 * after this branch's app was installed over the 5a81580 v9 app with `adb install -r` (no
 * uninstall, no data deletion). Skipped in normal test runs. It never deletes phms.db; its last
 * step deletes only the fixture's own Bob account, to prove the cascade.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeV10VerifyTest {
    private val tables = UpgradeFixture.V9_TABLES
    private val monitoring = setOf(
        "alerts", "index_alerts_userId_eventKey", "index_alerts_userId_detectedAt",
        "alert_deliveries", "index_alert_deliveries_alertId_channel_recipientKey",
        "index_alert_deliveries_state_nextAttemptAt", "index_alert_deliveries_state_leaseUntil",
        // Proposed v11 Medication and Communication table.
        "care_records", "index_care_records_userId"
    )

    private fun SQLiteDatabase.count(sql: String): Int = rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun productionV9DatabaseUpgradesInPlaceToV10() = runBlocking<Unit> {
        assumeTrue(UpgradeFixture.mode() == "verify-v10")
        val context = UpgradeFixture.context()
        val file = context.getDatabasePath(PhmsDatabase.NAME)
        val before = JSONObject(UpgradeFixture.snapshotFile(context, "v9").readText())

        // The database written by the unmodified 5a81580 app is Room v9 as exported in 9.json.
        assertEquals(9, before.getInt("userVersion"))
        assertEquals(ExportedSchema.json(9).getString("identityHash"), before.getString("identityHash"))
        // Installing v10 over it did not touch the file: it is still that exact v9 database.
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { onDisk ->
            assertEquals(before.toString(), UpgradeFixture.snapshot(onDisk, tables).toString())
        }

        // Production open path: PhmsDatabase.get() runs MIGRATION_9_10 and Room validates v10.
        val upgraded = PhmsDatabase.get(context)
        upgraded.openHelper.writableDatabase
        val after = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(0, db.count("SELECT COUNT(*) FROM alerts")) // No retroactive alerts for v9 readings.
            assertEquals(0, db.count("SELECT COUNT(*) FROM care_records"))
            assertEquals(0, db.count("SELECT COUNT(*) FROM alert_deliveries"))
            db.rawQuery("PRAGMA foreign_key_check", null).use { assertEquals(0, it.count) }
            UpgradeFixture.snapshot(db, tables)
        }
        assertEquals(11, after.getInt("userVersion")) // Proposed v11 (provisional; v10 Monitoring + v11 care_records).
        assertEquals(ExportedSchema.json(11).getString("identityHash"), after.getString("identityHash"))
        // Every row of all eleven v9 tables is unchanged (IDs, credential BLOBs, readings, limits, counters).
        assertEquals(before.getJSONObject("rows").toString(), after.getJSONObject("rows").toString())
        // Every v9 table and index definition is unchanged; only the Monitoring tables and indexes were added.
        val oldSchema = before.getJSONObject("schema")
        val newSchema = after.getJSONObject("schema")
        for (name in oldSchema.keys()) {
            if (name != "room_master_table") assertEquals(name, oldSchema.getString(name), newSchema.getString(name))
        }
        assertEquals(monitoring, newSchema.keys().asSequence().filterNot { oldSchema.has(it) }.toSet())

        // Login works for both accounts with their original passwords.
        val users = before.getJSONObject("rows").getJSONArray("users")
        val alice = users.getJSONArray(0).getString(0).toLong()
        val bob = users.getJSONArray(1).getString(0).toLong()
        val session = SessionManager() // Test-only instance; production has one in LoginViewModel.
        val login = LoginService(RoomLoginStore(upgraded), session)
        assertEquals(LoginResult.SignedIn, login.submit(UpgradeV9PopulateTest.BOB_LOGIN.lowercase(), UpgradeV9PopulateTest.BOB_PASSWORD))
        assertEquals(bob, session.currentUserId.value)
        session.logout()
        assertEquals(LoginResult.SignedIn, login.submit(UpgradeV9PopulateTest.ALICE_LOGIN, UpgradeV9PopulateTest.ALICE_PASSWORD))
        assertEquals(alice, session.currentUserId.value)

        // Vitals and custom limits survive and are served by the v10 production classes.
        val aliceVitals = VitalSignsService(
            VitalSignsRepository(upgraded, checkNotNull(SessionBinding.of(session, alice))), VitalAlertHandoff.NoDeliveryWorker
        )
        assertEquals(4, aliceVitals.repository.observeReadings().first().valueIfCurrent()!!.size)
        assertTrue(aliceVitals.effectiveLimits(VitalType.HEART_RATE).customized)
        assertTrue(aliceVitals.effectiveLimits(VitalType.BLOOD_PRESSURE).customized)
        assertFalse(aliceVitals.effectiveLimits(VitalType.GLUCOSE).customized)
        assertEquals(95.0, aliceVitals.repository.limitsFor("HEART_RATE")!!.max1, 0.0)

        // v10 works on the upgraded file: an out-of-limit reading records one alert with one delivery.
        val out = aliceVitals.record(VitalReadingInput("HEART_RATE", "130", "", "bpm", "2026-11-23", "10:00")) as VitalSaveResult.Saved
        assertTrue(out.outOfLimit)
        val alerts = MonitoringRepository(upgraded, checkNotNull(SessionBinding.of(session, alice))).observeAlerts().first().valueIfCurrent()!!
        assertEquals(1, alerts.size)
        assertEquals(1, upgraded.monitoringDao().deliveriesForAlert(alerts.single().alertId, alice).size)
        session.logout()

        // Bob's v9 vitals and limits survive; give him a v10 alert too, then prove deletion cascades.
        session.login(bob)
        val bobVitals = VitalSignsService(
            VitalSignsRepository(upgraded, checkNotNull(SessionBinding.of(session, bob))), VitalAlertHandoff.NoDeliveryWorker
        )
        assertEquals(2, bobVitals.repository.observeReadings().first().valueIfCurrent()!!.size)
        assertTrue(bobVitals.effectiveLimits(VitalType.GLUCOSE).customized)
        assertTrue((bobVitals.record(VitalReadingInput("GLUCOSE", "250", "", "mg/dL", "2026-11-23", "11:00")) as VitalSaveResult.Saved).outOfLimit)
        session.logout()
        assertEquals(1, upgraded.userDao().deleteById(bob))
        val cascade = JSONObject()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            for (table in listOf("vital_signs", "vital_limits", "alerts", "doctors", "food", "notes")) {
                assertEquals(table, 0, db.count("SELECT COUNT(*) FROM `$table` WHERE userId = $bob"))
            }
            assertEquals(0, db.count("SELECT COUNT(*) FROM alert_deliveries d LEFT JOIN alerts a ON a.id = d.alertId WHERE a.id IS NULL"))
            assertEquals(5, db.count("SELECT COUNT(*) FROM vital_signs WHERE userId = $alice"))
            assertEquals(2, db.count("SELECT COUNT(*) FROM vital_limits WHERE userId = $alice"))
            assertEquals(1, db.count("SELECT COUNT(*) FROM alerts WHERE userId = $alice"))
            assertEquals(1, db.count("SELECT COUNT(*) FROM alert_deliveries"))
            db.rawQuery("PRAGMA foreign_key_check", null).use { assertEquals(0, it.count) }
            for (name in monitoring) {
                assertEquals(name, 1, db.count("SELECT COUNT(*) FROM sqlite_master WHERE name = '$name'"))
            }
            cascade.put("bobRowsAfterDelete", 0).put("aliceVitalSigns", 5).put("aliceVitalLimits", 2)
                .put("aliceAlerts", 1).put("deliveriesRemaining", 1).put("orphanDeliveries", 0)
        }
        upgraded.close()

        UpgradeFixture.evidenceFile(context, "v10").writeText(
            UpgradeFixture.evidence(after, tables) { !it.contains("alert") }
                .put("v9RowsSha256", UpgradeFixture.sha256(before.getJSONObject("rows").toString()))
                .put("rowsUnchangedFromV9", true)
                .put("v9DefinitionsUnchanged", true)
                .put("addedSchemaObjects", org.json.JSONArray(monitoring.sorted()))
                .put("monitoringTablesEmptyAfterMigration", true)
                .put("foreignKeyCheckClean", true)
                .put("loginWithOriginalPasswords", "Alice SignedIn, Bob SignedIn")
                .put("vitalsAndCustomLimitsServed", "Alice 4 readings, HEART_RATE and BLOOD_PRESSURE custom; Bob 2 readings, GLUCOSE custom")
                .put("v10OutOfLimitRecordsAlertAndDelivery", true)
                .put("accountDeletionCascade", cascade)
                .put("result", "all assertions passed").toString(2)
        )
    }
}
