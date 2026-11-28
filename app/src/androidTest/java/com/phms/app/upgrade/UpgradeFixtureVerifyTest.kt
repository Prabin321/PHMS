package com.phms.app.upgrade

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.LoginResult
import com.phms.app.LoginService
import com.phms.app.RecoveryService
import com.phms.app.data.ExportedSchema
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RoomLoginStore
import com.phms.app.data.RoomRecoveryStore
import com.phms.app.securityQuestions
import com.phms.app.session.SessionManager
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 2 of the authentic upgrade check. Run only with `-e phmsUpgradeFixture verify`, after the
 * v9 app was installed over the fd51957 v8 app with `adb install -r` (no uninstall, no data
 * deletion). Skipped in normal test runs. It never deletes phms.db.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeFixtureVerifyTest {
    @Test
    fun productionV8DatabaseUpgradesInPlaceToV9() = runBlocking<Unit> {
        assumeTrue(UpgradeFixture.mode() == "verify")
        val context = UpgradeFixture.context()
        val file = context.getDatabasePath(PhmsDatabase.NAME)
        val before = JSONObject(UpgradeFixture.snapshotFile(context).readText())

        // The v8 database written by the unmodified fd51957 app matches the exported 8.json.
        assertEquals(8, before.getInt("userVersion"))
        assertEquals(ExportedSchema.json(8).getString("identityHash"), before.getString("identityHash"))
        // The file on disk is still that untouched v8 database: installing v9 did not migrate it yet.
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { onDisk ->
            assertEquals(before.toString(), UpgradeFixture.snapshot(onDisk).toString())
        }

        // Production open path: PhmsDatabase.get() runs MIGRATION_8_9 and Room validates v9.
        val upgraded = PhmsDatabase.get(context)
        upgraded.openHelper.writableDatabase
        val after = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val tables = listOf("vital_signs", "vital_limits", "alerts", "alert_deliveries", "care_records")
            for (table in tables) {
                db.rawQuery("SELECT COUNT(*) FROM `$table`", null).use { assertTrue(it.moveToFirst()); assertEquals(table, 0, it.getInt(0)) }
            }
            db.rawQuery("PRAGMA foreign_key_check", null).use { assertEquals(0, it.count) }
            UpgradeFixture.snapshot(db)
        }
        assertEquals(11, after.getInt("userVersion")) // Proposed v11 (provisional; v10 Monitoring + v11 care_records).
        assertEquals(ExportedSchema.json(11).getString("identityHash"), after.getString("identityHash"))
        // Every row (IDs, credential BLOBs, contacts, counters, lock times, relationships) is unchanged.
        assertEquals(before.getJSONObject("rows").toString(), after.getJSONObject("rows").toString())
        // Every pre-existing table and index definition is unchanged; only vital tables/indexes were added.
        val oldSchema = before.getJSONObject("schema")
        val newSchema = after.getJSONObject("schema")
        for (name in oldSchema.keys()) {
            if (name != "room_master_table") assertEquals(name, oldSchema.getString(name), newSchema.getString(name))
        }
        val added = newSchema.keys().asSequence().filterNot { oldSchema.has(it) }.toSet()
        assertEquals(
            setOf("vital_signs", "vital_limits", "index_vital_signs_userId", "index_vital_signs_userId_recordedAt",
                "index_vital_limits_userId", "index_vital_limits_userId_type",
                // Proposed v10 Monitoring tables.
                "alerts", "index_alerts_userId_eventKey", "index_alerts_userId_detectedAt",
                "alert_deliveries", "index_alert_deliveries_alertId_channel_recipientKey",
                "index_alert_deliveries_state_nextAttemptAt", "index_alert_deliveries_state_leaseUntil",
                // Proposed v11 Medication and Communication table.
                "care_records", "index_care_records_userId"),
            added
        )

        // Login and password recovery work on the upgraded database.
        val session = SessionManager() // Test-only instance; production has one in LoginViewModel.
        val login = LoginService(RoomLoginStore(upgraded), session)
        assertEquals(LoginResult.SignedIn, login.submit("aliceupg01", UpgradeFixture.ALICE_PASSWORD))
        session.logout()

        val recovery = RecoveryService(RoomRecoveryStore(upgraded))
        val verified = recovery.verify("AliceUpg01", "alice.upgrade@example.test", securityQuestions[0], UpgradeFixture.ALICE_ANSWER)
        assertTrue(verified is RecoveryService.Verification.Verified)
        assertTrue(recovery.reset(verified as RecoveryService.Verification.Verified, "Health3#", "Health3#"))
        assertEquals(LoginResult.Rejected(1), login.submit("AliceUpg01", UpgradeFixture.ALICE_PASSWORD))
        assertEquals(LoginResult.SignedIn, login.submit("alice.upgrade@example.test", "Health3#"))
        // Bob's recovery lock from v8 is still enforced.
        assertEquals(RecoveryService.Verification.Locked,
            recovery.verify("BobUpgrade2", "bob.upgrade@example.test", securityQuestions[2], "Rex"))
        upgraded.close()

        UpgradeFixture.evidenceFile(context, "v9").writeText(
            UpgradeFixture.evidence(after)
                .put("vitalTablesEmpty", true)
                .put("foreignKeyCheckClean", true)
                .put("rowsUnchangedFromV8", true)
                .put("v8RowsSha256", UpgradeFixture.sha256(before.getJSONObject("rows").toString()))
                .put("loginWithOriginalPassword", "SignedIn")
                .put("recovery", "Verified, reset succeeded, old password Rejected(1), new password SignedIn")
                .put("bobRecoveryLockStillEnforced", true)
                .put("result", "all assertions passed").toString(2)
        )
    }
}
