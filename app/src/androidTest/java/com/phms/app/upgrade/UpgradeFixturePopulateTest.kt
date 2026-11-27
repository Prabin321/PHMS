package com.phms.app.upgrade

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import com.phms.app.features.Food
import com.phms.app.features.HealthNote
import com.phms.app.features.HealthStore
import com.phms.app.features.NoteType
import com.phms.app.features.Weight
import com.phms.app.securityQuestions
import com.phms.app.session.SessionManager
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 1 of the authentic upgrade check (see docs/engineering.md, "v8 to v9 upgrade evidence").
 *
 * Compiled against the UNMODIFIED Prabin app at commit fd51957 (Room v8) and run only with
 * `-e phmsUpgradeFixture populate`. It fills that app's real phms.db through the app's own
 * production classes, then records a full row snapshot. It refuses to run if phms.db already
 * exists, so it can never overwrite real data. Skipped in normal test runs.
 *
 * This file must compile against fd51957: it uses only APIs present at that commit.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeFixturePopulateTest {
    @Test
    fun populateVersion8DatabaseThroughTheProductionApp() = runBlocking<Unit> {
        assumeTrue(UpgradeFixture.mode() == "populate")
        val context = UpgradeFixture.context()
        check(!context.getDatabasePath(PhmsDatabase.NAME).exists()) { "phms.db already exists; refusing to touch it" }
        check(!UpgradeFixture.snapshotFile(context).exists()) { "A fixture snapshot already exists" }

        val database = PhmsDatabase.get(context)
        val accounts = UserRepository(database.userDao())
        val alice = (accounts.register(
            RegistrationInput("Alice", "Upgrade", "AliceUpg01", "Alice.Upgrade@example.test",
                "US", "+1", "202-555-0101 ext. 42", UpgradeFixture.ALICE_PASSWORD,
                securityQuestions[0], UpgradeFixture.ALICE_ANSWER)
        ) as RegistrationResult.Success).accountId
        val bob = (accounts.register(
            RegistrationInput("Bob", "Upgrade", "BobUpgrade2", "bob.upgrade@example.test",
                "US", "+1", "(415) 555-0132", "Health2@", securityQuestions[2], "Rex")
        ) as RegistrationResult.Success).accountId

        // Login history, plus a nonzero failed-login counter for Bob.
        val login = LoginService(RoomLoginStore(database), SessionManager())
        assertEquals(LoginResult.SignedIn, login.submit("AliceUpg01", UpgradeFixture.ALICE_PASSWORD))
        assertEquals(LoginResult.Rejected(1), login.submit("bobupgrade2", "Wrong1!x"))
        assertEquals(LoginResult.Rejected(2), login.submit("bob.upgrade@example.test", "Wrong2!x"))

        // Nonzero recovery state: one failed recovery for Alice; Bob locked after three.
        val recovery = RecoveryService(RoomRecoveryStore(database))
        assertEquals(RecoveryService.Verification.Mismatch,
            recovery.verify("AliceUpg01", "alice.upgrade@example.test", securityQuestions[0], "wrong answer"))
        repeat(3) {
            assertEquals(RecoveryService.Verification.Mismatch,
                recovery.verify("BobUpgrade2", "bob.upgrade@example.test", securityQuestions[2], "wrong"))
        }

        DoctorRepository(database.doctorDao(), alice).add("Dr. Ada Heart", "202-555-0199 ext. 7", "ada@example.test", "US")
        DoctorRepository(database.doctorDao(), bob).add("Dr. Bina", "", "bina@example.test", "US")
        assertEquals(MedicineTypeSaveResult.Added, MedicineTypeRepository(database, alice).add("Alice Custom Tonic"))
        assertEquals(MedicineTypeSaveResult.Added, MedicineTypeRepository(database, bob).add("Bob Herbal"))

        val aliceHealth = HealthStore(database, alice) { true }
        val a = alice.toString()
        aliceHealth.savePlan(a, "2026-11-20", "Cut", 2000, 0, 250)
        aliceHealth.addFood(a, Food("Oats", 150, "Breakfast", "2026-11-20"), true)
        aliceHealth.saveWeight(a, Weight("2026-11-20", 70.25))
        aliceHealth.saveNote(a, HealthNote(type = NoteType.RECIPE, title = "Soup", message = "Warm",
            priority = 4, author = "Alice Upgrade", fields = mapOf("Steps" to "Boil"), favorite = true))
        val bobHealth = HealthStore(database, bob) { true }
        bobHealth.addFood(bob.toString(), Food("Rice", 300, "Lunch", "2026-11-21"), true)
        bobHealth.saveNote(bob.toString(), HealthNote(title = "Walk", message = "Park", priority = 2, author = "Bob Upgrade"))
        database.close()

        val snapshot = SQLiteDatabase.openDatabase(
            context.getDatabasePath(PhmsDatabase.NAME).path, null, SQLiteDatabase.OPEN_READONLY
        ).use { UpgradeFixture.snapshot(it) }
        check(snapshot.getInt("userVersion") == 8) { "Baseline app is not Room v8" }
        val tables = snapshot.getJSONObject("rows")
        for (table in UpgradeFixture.V8_TABLES) check(tables.getJSONArray(table).length() > 0) { "$table is empty" }
        UpgradeFixture.snapshotFile(context).apply { parentFile?.mkdirs() }.writeText(snapshot.toString(2))
        UpgradeFixture.evidenceFile(context, "v8").writeText(
            UpgradeFixture.evidence(snapshot).put("createdBy", "unmodified app classes at the installed build").toString(2)
        )
    }
}

/**
 * Shared by the fixture steps: v8 populate / verify (fd51957 -> current) and v9 populate / v10
 * verify (5a81580 -> proposed v10). Must compile against both baselines and this branch.
 */
internal object UpgradeFixture {
    const val ALICE_PASSWORD = "Health1!"
    const val ALICE_ANSWER = "Cedar Falls"
    val V8_TABLES = listOf(
        "users", "login_logs", "doctors", "medicine_types", "food", "daily_plan", "weight", "notes", "note_details"
    )
    /** Every table of Room v9 (5a81580): the v8 tables plus Vital Signs. */
    val V9_TABLES = V8_TABLES + listOf("vital_signs", "vital_limits")
    /** Every table of Room v10 (f0a23e4 / 165c14e): v9 plus Monitoring. */
    val V10_TABLES = V9_TABLES + listOf("alerts", "alert_deliveries")

    fun mode(): String? = InstrumentationRegistry.getArguments().getString("phmsUpgradeFixture")

    fun context(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    fun snapshotFile(context: Context, label: String = "v8") = File(context.filesDir, "upgrade-fixture/$label-snapshot.json")

    /** Non-sensitive summary kept as verification evidence (no credential bytes). */
    fun evidenceFile(context: Context, label: String) = File(context.filesDir, "upgrade-fixture/evidence-$label.json")

    fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** [baseSchema] selects the definitions whose hash is recorded (by default the v8 ones). */
    fun evidence(
        snapshot: JSONObject,
        tables: List<String> = V8_TABLES,
        baseSchema: (String) -> Boolean = { !it.contains("vital") && !it.contains("alert") }
    ): JSONObject {
        val rows = snapshot.getJSONObject("rows")
        val counts = JSONObject()
        for (table in tables) counts.put(table, rows.getJSONArray(table).length())
        val v8Schema = JSONObject()
        val schema = snapshot.getJSONObject("schema")
        for (name in schema.keys()) if (name != "room_master_table" && baseSchema(name)) v8Schema.put(name, schema.getString(name))
        val users = JSONArray()
        val userRows = rows.getJSONArray("users")
        for (i in 0 until userRows.length()) {
            val u = userRows.getJSONArray(i)
            users.put(JSONObject().put("id", u.getString(0)).put("loginId", u.getString(3))
                .put("phoneText", u.getString(9)).put("phoneExtension", u.opt(18))
                .put("passwordHashBytes", (u.getString(10).length - 3) / 2)
                .put("securityAnswerHashBytes", (u.getString(13).length - 3) / 2)
                .put("failedLoginCount", u.getString(15)).put("failedResetCount", u.getString(16))
                .put("resetLocked", u.getString(17) != "0"))
        }
        return JSONObject().put("userVersion", snapshot.getInt("userVersion"))
            .put("identityHash", snapshot.optString("identityHash"))
            .put("rowCounts", counts)
            .put("rowsSha256", sha256(rows.toString()))
            .put(if (tables == V8_TABLES) "v8SchemaSha256" else "baseSchemaSha256", sha256(v8Schema.toString()))
            .put("users", users)
    }

    /** Schema version, Room identity hash, table SQL and every row of every table in [tables] (BLOBs as hex). */
    fun snapshot(db: SQLiteDatabase, tables: List<String> = V8_TABLES): JSONObject {
        val rows = JSONObject()
        for (table in tables) rows.put(table, rows(db.rawQuery("SELECT * FROM `$table` ORDER BY rowid", null)))
        val schema = JSONObject()
        db.rawQuery("SELECT name, sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY name", null).use {
            while (it.moveToNext()) schema.put(it.getString(0), it.getString(1))
        }
        val identity = db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return JSONObject().put("userVersion", db.version).put("identityHash", identity)
            .put("schema", schema).put("rows", rows)
    }

    private fun rows(cursor: Cursor): JSONArray = cursor.use {
        val result = JSONArray()
        while (it.moveToNext()) {
            val row = JSONArray()
            for (i in 0 until it.columnCount) {
                row.put(when (it.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                    Cursor.FIELD_TYPE_BLOB -> "x'" + it.getBlob(i).joinToString("") { b -> "%02x".format(b) } + "'"
                    else -> it.getString(i)
                })
            }
            result.put(row)
        }
        result
    }
}
