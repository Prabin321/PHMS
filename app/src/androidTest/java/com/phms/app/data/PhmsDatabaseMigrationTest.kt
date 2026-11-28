package com.phms.app.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.LoginResult
import com.phms.app.LoginService
import com.phms.app.security.PasswordHasher
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Canonical PhmsDatabase schema and migration checks.
 *
 * Old databases are created from the exported schemas (app/schemas 1.json, 7.json, 8.json) and
 * upgraded by Room itself. On upgrade Room validates every table's columns, primary key, foreign
 * keys and indices against the v9 entities and throws if a migration left any difference; the
 * negative test below proves that validation is active.
 *
 * Every test uses its own named test database file and deletes only that file. The app's real
 * phms.db is never opened, changed or deleted.
 */
@RunWith(AndroidJUnit4::class)
class PhmsDatabaseMigrationTest {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    @After
    fun deleteTestFiles() {
        for (name in TEST_FILES) context.deleteDatabase(name)
    }

    /**
     * 8.json (exported during integration) is the schema Prabin's v8 code defines; v9 only adds the
     * vital tables; the proposed v10 only adds the Monitoring tables.
     */
    @Test
    fun exportedSchemasAreConsistentAndEachVersionOnlyAddsTables() {
        val v7 = ExportedSchema.entities(7)
        val v8 = ExportedSchema.entities(8)
        val v9 = ExportedSchema.entities(9)
        val v10 = ExportedSchema.entities(10)
        assertEquals(V8_TABLES.toSet(), v8.keys)
        assertTrue(v8.keys.containsAll(v7.keys))
        for (table in v7.keys) assertEquals(table, v7[table], v8[table])
        assertEquals(v8.keys + VITAL_TABLES, v9.keys)
        for (table in v8.keys) assertEquals(table, v8[table], v9[table])
        assertEquals(v9.keys + MONITORING_TABLES, v10.keys)
        for (table in v9.keys) assertEquals(table, v9[table], v10[table])
        // Proposed v11 (Medication and Communication) only adds care_records; every v10 table is unchanged.
        val v11 = ExportedSchema.entities(11)
        assertEquals(v10.keys + CARE_TABLES, v11.keys)
        for (table in v10.keys) assertEquals(table, v10[table], v11[table])
    }

    /** Prabin's 7->8 SQL followed by 8->9 and the proposed 9->10 passes Room's validation; every v7 row is unchanged. */
    @Test
    fun version7UpgradesToCurrentVersionAndPassesRoomValidation() = runBlocking<Unit> {
        val before = ExportedSchema.create(context, V7_FILE, 7).use { db ->
            insertUser(db, id = 1, loginId = "MigUser7", withVersion2Columns = true)
            db.execSQL("INSERT INTO login_logs (id, userId, loggedInAt) VALUES (1, 1, 1700000000000)")
            db.execSQL("INSERT INTO doctors (id, userId, name, email) VALUES (3, 1, 'Dr. Seven', 'seven@example.test')")
            seedStarterTypes(db)
            db.execSQL("INSERT INTO medicine_types (id, userId, name, normalizedName) VALUES (20, 1, 'Private', 'private')")
            snapshot(db, V7_TABLES)
        }
        open(V7_FILE).useRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(CURRENT, db.version)
            assertEquals(before, snapshot(db, V7_TABLES))
            for (table in V8_TABLES - V7_TABLES + VITAL_TABLES + MONITORING_TABLES + CARE_TABLES) assertEquals(table, 0, count(db, table))
            assertTrue(rows(db.query("PRAGMA foreign_key_check")).isEmpty())
        }
    }

    /** v8 -> current (9, then proposed 10) is additive: every row of every v8 table is byte-for-byte unchanged, and login works. */
    @Test
    fun version8ToCurrentPreservesEveryExistingRecordAndLogin() = runBlocking<Unit> {
        val password = "Health1!"
        val credential = PasswordHasher.hash(password)
        val before = ExportedSchema.create(context, V8_FILE, 8).use { db ->
            insertUser(db, id = 7, loginId = "AliceMig1", withVersion2Columns = true,
                hash = credential.hash, salt = credential.salt)
            insertUser(db, id = 9, loginId = "BobMig002", withVersion2Columns = true, failedLogins = 2)
            db.execSQL("INSERT INTO login_logs (id, userId, loggedInAt) VALUES (1, 7, 1700000000000), (2, 9, 1700000005000)")
            db.execSQL("""INSERT INTO doctors (id, userId, name, specialty, phone, email, phoneRegion, phoneDialingCode, phoneExtension)
                VALUES (4, 7, 'Dr. A', 'Cardiology', '+12025550101', NULL, 'US', '+1', '12'),
                       (5, 9, 'Dr. B', NULL, NULL, 'b@example.test', NULL, NULL, NULL)""")
            seedStarterTypes(db)
            db.execSQL("INSERT INTO medicine_types (id, userId, name, normalizedName) VALUES (40, 7, 'Alice Custom', 'alice custom')")
            db.execSQL("INSERT INTO food (id, userId, day, name, calories, dietType) VALUES (11, 7, '2026-11-20', 'Oats', 150, 'Breakfast')")
            db.execSQL("INSERT INTO daily_plan (userId, day, name, target, adjustment, burned) VALUES (7, '2026-11-20', 'Plan', 2000, -100, 300)")
            db.execSQL("INSERT INTO daily_plan (userId, day, name, target, adjustment, burned) VALUES (9, '2026-11-21', 'Open', NULL, 0, 0)")
            db.execSQL("INSERT INTO weight (userId, day, kilograms) VALUES (7, '2026-11-20', 70.25)")
            db.execSQL("""INSERT INTO notes (id, userId, type, title, message, priority, author, day)
                VALUES (21, 7, 'RECIPE', 'Soup', 'Warm', 4, 'Alice', '2026-11-20')""")
            db.execSQL("INSERT INTO note_details (noteId, fields, favorite) VALUES (21, '{\"Steps\":\"Boil\"}', 1)")
            snapshot(db, V8_TABLES)
        }
        assertEquals(V8_TABLES.size, before.count { it.value.isNotEmpty() })
        assertEquals("x'" + hex(credential.hash) + "'", before.getValue("users").first()[10])

        open(V8_FILE).useRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(CURRENT, db.version)
            assertEquals(before, snapshot(db, V8_TABLES))
            for (table in VITAL_TABLES + MONITORING_TABLES + CARE_TABLES) assertEquals(table, 0, count(db, table))
            assertTrue(rows(db.query("PRAGMA foreign_key_check")).isEmpty())

            val session = SessionManager { 0L } // Test-only instance; production has one in LoginViewModel.
            assertEquals(LoginResult.SignedIn, LoginService(RoomLoginStore(room), session).submit("alicemig1", password))
            assertEquals(7L, session.currentUserId.value)
            assertEquals(2, room.userDao().findById(9)!!.failedLoginCount)
            assertEquals(STARTER_TYPES.size, room.medicineTypeDao().observeAvailable(9).first().size)

            val vitals = VitalSignsRepository(room, checkNotNull(SessionBinding.of(session, 7)))
            vitals.addReading(heartRate(7, 72.0))
            assertEquals(1, vitals.observeReadings().first().valueIfCurrent()!!.size)
            assertTrue(room.vitalSignDao().observeForUser(9).first().isEmpty())
        }
    }

    /** Oldest supported install (v1) upgrades through every migration to the current version and passes validation. */
    @Test
    fun version1UpgradesThroughEveryMigrationToCurrentVersion() = runBlocking<Unit> {
        ExportedSchema.create(context, V1_FILE, 1).use { db ->
            insertUser(db, id = 3, loginId = "OldUser01", withVersion2Columns = false)
        }
        open(V1_FILE).useRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(CURRENT, db.version)
            assertEquals(
                listOf(listOf("3", "OldUser01", "oldUser01@example.test", "0", "0", "0", null)),
                rows(db.query("SELECT id, loginId, email, failedLoginCount, failedResetCount, resetLockedUntil, phoneExtension FROM users"))
            )
            assertEquals("x'" + hex(DEFAULT_HASH) + "'", rows(db.query("SELECT passwordHash FROM users")).single().single())
            // MIGRATION_6_7 seeded the shared catalog; reopening does not seed again.
            assertEquals(STARTER_TYPES.size, count(db, "medicine_types"))
            for (table in V8_TABLES - listOf("users", "medicine_types") + VITAL_TABLES + MONITORING_TABLES + CARE_TABLES) {
                assertEquals(table, 0, count(db, table))
            }
        }
        open(V1_FILE).useRoom { room ->
            assertEquals(STARTER_TYPES.size, count(room.openHelper.writableDatabase, "medicine_types"))
        }
    }

    /** Proves the tests above really validate: a v9 migration missing one index is rejected. */
    @Test
    fun roomRejectsAnIncompleteVersion9Migration() {
        ExportedSchema.create(context, BROKEN_FILE, 8).close()
        val incomplete = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                PhmsDatabase.MIGRATION_8_9.migrate(db)
                db.execSQL("DROP INDEX `index_vital_signs_userId_recordedAt`")
            }
        }
        val room = Room.databaseBuilder(context, PhmsDatabase::class.java, BROKEN_FILE)
            .addMigrations(incomplete, PhmsDatabase.MIGRATION_9_10, PhmsDatabase.MIGRATION_10_11).build() // Real later steps; only 8->9 is broken.
        try {
            val error = assertThrows(IllegalStateException::class.java) { room.openHelper.writableDatabase }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("vital_signs"))
        } finally {
            room.close()
        }
    }

    /** A new install creates the current version directly, seeds the starter catalog once, and enforces vitals FKs. */
    @Test
    fun freshInstallCreatesCurrentVersionWithSeedAndVitalsForeignKeys() = runBlocking<Unit> {
        open(FRESH_FILE).useRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(CURRENT, db.version)
            assertEquals(STARTER_TYPES.size, count(db, "medicine_types"))
            for (table in VITAL_TABLES) {
                assertEquals(
                    listOf(listOf("users", "userId", "id", "CASCADE")),
                    rows(db.query("SELECT \"table\", \"from\", \"to\", on_delete FROM pragma_foreign_key_list('$table')"))
                )
            }
            val owner = room.userDao().insert(testUser("FreshV901"))
            room.vitalLimitDao().save(heartRateLimit(owner))
            room.vitalSignDao().insert(heartRate(owner, 64.0))
            assertEquals(1, room.vitalSignDao().observeForUser(owner).first().size)
        }
        open(FRESH_FILE).useRoom { room ->
            assertEquals(STARTER_TYPES.size, count(room.openHelper.writableDatabase, "medicine_types"))
        }
    }

    /** Built exactly like PhmsDatabase.get(), but on a test file instead of phms.db. */
    private fun open(name: String): PhmsDatabase =
        Room.databaseBuilder(context, PhmsDatabase::class.java, name)
            .addMigrations(*PhmsDatabase.MIGRATIONS)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .build()

    private inline fun <T> PhmsDatabase.useRoom(block: (PhmsDatabase) -> T): T =
        try { block(this) } finally { close() }

    private fun insertUser(
        db: SQLiteDatabase,
        id: Long,
        loginId: String,
        withVersion2Columns: Boolean,
        hash: ByteArray = DEFAULT_HASH,
        salt: ByteArray = ByteArray(16) { 5 },
        failedLogins: Int = 0
    ) {
        val email = "${loginId.replaceFirstChar { it.lowercase() }}@example.test"
        val base = "id, firstName, lastName, loginId, loginIdKey, email, emailKey, phoneRegion, phoneDialingCode, " +
            "phoneText, passwordHash, passwordSalt, securityQuestion, securityAnswerHash, securityAnswerSalt"
        val values = arrayOf<Any?>(
            id, "Test", "User", loginId, loginId.lowercase(), email, email.lowercase(), "US", "+1",
            "202-555-0101", hash, salt, "What is your birth city?", ByteArray(32) { 6 }, ByteArray(16) { 7 }
        )
        val placeholders = values.joinToString { "?" }
        if (withVersion2Columns) {
            db.execSQL(
                "INSERT INTO users ($base, failedLoginCount, failedResetCount, resetLockedUntil, phoneExtension) " +
                    "VALUES ($placeholders, ?, 0, 0, NULL)",
                values + failedLogins
            )
        } else {
            db.execSQL("INSERT INTO users ($base) VALUES ($placeholders)", values)
        }
    }

    /** Same rows MIGRATION_6_7 and the onCreate callback write for an existing install. */
    private fun seedStarterTypes(db: SQLiteDatabase) {
        STARTER_TYPES.forEachIndexed { i, name ->
            db.execSQL(
                "INSERT INTO medicine_types (id, userId, name, normalizedName) VALUES (?, NULL, ?, ?)",
                arrayOf<Any>(i + 1, name, name.lowercase())
            )
        }
    }

    private fun snapshot(db: SQLiteDatabase, tables: List<String>) =
        tables.associateWith { rows(db.rawQuery("SELECT * FROM `$it` ORDER BY rowid", null)) }

    private fun snapshot(db: SupportSQLiteDatabase, tables: List<String>) =
        tables.associateWith { rows(db.query("SELECT * FROM `$it` ORDER BY rowid")) }

    private fun count(db: SupportSQLiteDatabase, table: String): Int =
        rows(db.query("SELECT COUNT(*) FROM `$table`")).single().single()!!.toInt()

    private fun rows(cursor: Cursor): List<List<String?>> = cursor.use {
        buildList {
            while (it.moveToNext()) {
                add((0 until it.columnCount).map { i ->
                    when (it.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_BLOB -> "x'" + hex(it.getBlob(i)) + "'"
                        else -> it.getString(i)
                    }
                })
            }
        }
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private companion object {
        const val V1_FILE = "phms-migration-test-v1.db"
        const val V7_FILE = "phms-migration-test-v7.db"
        const val V8_FILE = "phms-migration-test-v8.db"
        const val BROKEN_FILE = "phms-migration-test-broken.db"
        const val FRESH_FILE = "phms-migration-test-fresh-v9.db"
        val TEST_FILES = listOf(V1_FILE, V7_FILE, V8_FILE, BROKEN_FILE, FRESH_FILE)
        val DEFAULT_HASH = ByteArray(32) { 9 }
        val V7_TABLES = listOf("users", "login_logs", "doctors", "medicine_types")
        val V8_TABLES = V7_TABLES + listOf("food", "daily_plan", "weight", "notes", "note_details")
        val VITAL_TABLES = listOf("vital_signs", "vital_limits")
        val MONITORING_TABLES = listOf("alerts", "alert_deliveries")
        val CARE_TABLES = listOf("care_records")
        /** Current (proposed) schema version. */
        const val CURRENT = 11
        val STARTER_TYPES = listOf(
            "Aspirin", "Clarithromycin", "Ibuprofen", "Lisinopril",
            "Nitroglycerin", "Sildenafil", "Simvastatin", "Warfarin"
        )
    }
}
