package com.phms.app.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.Locale

@Entity(
    tableName = "users",
    indices = [Index("loginIdKey", unique = true), Index("emailKey", unique = true)]
)
internal data class UserEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val firstName: String,
    val lastName: String,
    val loginId: String,
    val loginIdKey: String,
    val email: String,
    val emailKey: String,
    val phoneRegion: String,
    val phoneDialingCode: String,
    val phoneText: String,
    val passwordHash: ByteArray,
    val passwordSalt: ByteArray,
    val securityQuestion: String,
    val securityAnswerHash: ByteArray,
    val securityAnswerSalt: ByteArray,
    @ColumnInfo(defaultValue = "0") val failedLoginCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val failedResetCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val resetLockedUntil: Long = 0,
    val phoneExtension: String? = null
)

@Dao
internal interface UserDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(user: UserEntity): Long

    @Query("DELETE FROM users WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("SELECT * FROM users WHERE id = :id")
    suspend fun findById(id: Long): UserEntity?

    @Query("""
        SELECT id, passwordHash, passwordSalt, failedLoginCount FROM users
        WHERE loginIdKey = :key OR emailKey = :key LIMIT 2
    """)
    suspend fun findLoginAccounts(key: String): List<LoginAccount>

    @Query("SELECT * FROM users WHERE loginIdKey = :key")
    suspend fun findRecoveryAccount(key: String): UserEntity?

    @Query("""
        UPDATE users SET failedResetCount = :count, resetLockedUntil = :lockedUntil
        WHERE id = :id
    """)
    suspend fun updateRecoveryFailures(id: Long, count: Int, lockedUntil: Long)

    @Query("""
        UPDATE users SET passwordHash = :hash, passwordSalt = :salt, failedLoginCount = 0,
            failedResetCount = 0, resetLockedUntil = 0
        WHERE id = :id AND passwordHash = :previousHash AND passwordSalt = :previousSalt
            AND resetLockedUntil <= :now
    """)
    suspend fun replaceRecoveredPassword(
        id: Long, previousHash: ByteArray, previousSalt: ByteArray, hash: ByteArray, salt: ByteArray, now: Long
    ): Int

    @Query("UPDATE users SET failedLoginCount = MIN(failedLoginCount + 1, 3) WHERE id = :id")
    suspend fun incrementLoginFailures(id: Long)

    @Query("""
        UPDATE users SET failedLoginCount = 0
        WHERE id = :id AND failedLoginCount < 3 AND passwordHash = :hash AND passwordSalt = :salt
    """)
    suspend fun resetLoginFailures(id: Long, hash: ByteArray, salt: ByteArray): Int

    @Query("UPDATE users SET failedLoginCount = 0 WHERE id = :id AND failedLoginCount >= 3")
    suspend fun restartLoginOperation(id: Long): Int
}

@Entity(
    tableName = "login_logs",
    foreignKeys = [ForeignKey(
        entity = UserEntity::class,
        parentColumns = ["id"],
        childColumns = ["userId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("userId")]
)
internal data class LoginLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long,
    val loggedInAt: Long
)

@Dao
internal interface LoginLogDao {
    @Insert
    suspend fun insert(log: LoginLogEntity)

    @Query("SELECT * FROM login_logs WHERE userId = :userId ORDER BY id DESC LIMIT 1")
    suspend fun latestForUser(userId: Long): LoginLogEntity?
}

@Database(
    entities = [
        UserEntity::class, LoginLogEntity::class, DoctorEntity::class, MedicineTypeEntity::class,
        FoodEntity::class, DailyPlanEntity::class, WeightEntity::class,
        NoteEntity::class, NoteDetailsEntity::class,
        VitalSignEntity::class, VitalLimitEntity::class,
        AlertEntity::class, AlertDeliveryEntity::class, CareRecord::class
    ],
    version = 11,
    exportSchema = true
)
internal abstract class PhmsDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun loginLogDao(): LoginLogDao
    abstract fun doctorDao(): DoctorDao
    abstract fun medicineTypeDao(): MedicineTypeDao
    abstract fun healthRecordsDao(): HealthRecordsDao
    abstract fun vitalSignDao(): VitalSignDao
    abstract fun vitalLimitDao(): VitalLimitDao
    abstract fun monitoringDao(): MonitoringDao
    abstract fun careDao(): CareDao

    companion object {
        const val NAME = "phms.db"
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE users ADD COLUMN failedLoginCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS login_logs (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        userId INTEGER NOT NULL,
                        loggedInAt INTEGER NOT NULL,
                        FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_login_logs_userId ON login_logs(userId)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE users ADD COLUMN failedResetCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE users ADD COLUMN resetLockedUntil INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS doctors (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        userId INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        specialty TEXT,
                        phone TEXT,
                        email TEXT,
                        FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_doctors_userId ON doctors(userId)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE doctors ADD COLUMN phoneRegion TEXT")
                db.execSQL("ALTER TABLE doctors ADD COLUMN phoneDialingCode TEXT")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE users ADD COLUMN phoneExtension TEXT")
                db.execSQL("ALTER TABLE doctors ADD COLUMN phoneExtension TEXT")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS medicine_types (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        userId INTEGER,
                        name TEXT NOT NULL,
                        normalizedName TEXT NOT NULL,
                        FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_medicine_types_userId_normalizedName " +
                        "ON medicine_types(userId, normalizedName)"
                )
                seedMedicineTypes(db)
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS food (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        userId INTEGER NOT NULL, day TEXT NOT NULL, name TEXT NOT NULL,
                        calories INTEGER NOT NULL, dietType TEXT NOT NULL,
                        FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_food_userId ON food(userId)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS daily_plan (
                        userId INTEGER NOT NULL, day TEXT NOT NULL, name TEXT NOT NULL,
                        target INTEGER, adjustment INTEGER NOT NULL, burned INTEGER NOT NULL,
                        PRIMARY KEY(userId, day),
                        FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS weight (
                        userId INTEGER NOT NULL, day TEXT NOT NULL, kilograms REAL NOT NULL,
                        PRIMARY KEY(userId, day),
                        FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS notes (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        userId INTEGER NOT NULL, type TEXT NOT NULL, title TEXT NOT NULL,
                        message TEXT NOT NULL, priority INTEGER NOT NULL,
                        author TEXT NOT NULL, day TEXT NOT NULL,
                        FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notes_userId ON notes(userId)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS note_details (
                        noteId INTEGER NOT NULL, fields TEXT NOT NULL, favorite INTEGER NOT NULL,
                        PRIMARY KEY(noteId),
                        FOREIGN KEY(noteId) REFERENCES notes(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
            }
        }

        /**
         * Version 9 adds Vital Signs (VIT-001 to VIT-004, MON-004). Strictly additive: creates
         * two new owner-scoped tables and their indexes; no existing table, row or seed changes.
         * SQL matches the exported schemas/com.phms.app.data.PhmsDatabase/9.json.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `vital_signs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`userId` INTEGER NOT NULL, `type` TEXT NOT NULL, `value1` REAL NOT NULL, `value2` REAL, " +
                        "`unit` TEXT NOT NULL, `recordedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "`outOfLimit` INTEGER NOT NULL, FOREIGN KEY(`userId`) REFERENCES `users`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_vital_signs_userId` ON `vital_signs` (`userId`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_vital_signs_userId_recordedAt` " +
                        "ON `vital_signs` (`userId`, `recordedAt`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `vital_limits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`userId` INTEGER NOT NULL, `type` TEXT NOT NULL, `min1` REAL NOT NULL, `max1` REAL NOT NULL, " +
                        "`min2` REAL, `max2` REAL, FOREIGN KEY(`userId`) REFERENCES `users`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_vital_limits_userId` ON `vital_limits` (`userId`)")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_vital_limits_userId_type` " +
                        "ON `vital_limits` (`userId`, `type`)"
                )
            }
        }

        /**
         * PROPOSED version 10 (number provisional until coordinated with Prabin and Mark): Monitoring
         * `alerts` and `alert_deliveries` for MON-004. Strictly additive: two new owner-scoped tables
         * and their indexes; no existing table or row changes. SQL matches the exported 10.json.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `alerts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`userId` INTEGER NOT NULL, `type` TEXT NOT NULL, `eventKey` TEXT NOT NULL, `sourceId` INTEGER NOT NULL, " +
                        "`sourceRevision` INTEGER NOT NULL, `sourceCode` TEXT NOT NULL, `occurredAt` INTEGER NOT NULL, " +
                        "`detectedAt` INTEGER NOT NULL, `urgency` TEXT NOT NULL, `seenAt` INTEGER DEFAULT NULL, " +
                        "`dismissedAt` INTEGER DEFAULT NULL, FOREIGN KEY(`userId`) REFERENCES `users`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_alerts_userId_eventKey` ON `alerts` (`userId`, `eventKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_alerts_userId_detectedAt` ON `alerts` (`userId`, `detectedAt`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `alert_deliveries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`alertId` INTEGER NOT NULL, `channel` TEXT NOT NULL, " +
                        "`recipientKey` TEXT NOT NULL, `state` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
                        "`nextAttemptAt` INTEGER NOT NULL, `claimedAt` INTEGER, `leaseUntil` INTEGER, " +
                        "`lastFailureCode` TEXT, `resultCode` TEXT, `finishedAt` INTEGER, `rowVersion` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`alertId`) REFERENCES `alerts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_alert_deliveries_alertId_channel_recipientKey` " +
                        "ON `alert_deliveries` (`alertId`, `channel`, `recipientKey`)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_alert_deliveries_state_nextAttemptAt` ON `alert_deliveries` (`state`, `nextAttemptAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_alert_deliveries_state_leaseUntil` ON `alert_deliveries` (`state`, `leaseUntil`)")
            }
        }

        /**
         * PROPOSED version 11 (Mark's Medication and Communication, numbering provisional until
         * confirmed by Prabin): adds `care_records` only; every v10 table is unchanged. SQL matches
         * the exported 11.json.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `care_records` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`userId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, `details` TEXT NOT NULL, " +
                        "`status` TEXT NOT NULL, `created` INTEGER NOT NULL, FOREIGN KEY(`userId`) REFERENCES `users`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_care_records_userId` ON `care_records` (`userId`)")
            }
        }

        /** Every supported upgrade step, in order. Production and migration tests use this list. */
        val MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
            MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11
        )

        val MEDICINE_TYPE_SEED = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) = seedMedicineTypes(db)
        }

        private fun seedMedicineTypes(db: SupportSQLiteDatabase) {
            val names = listOf(
                "Aspirin", "Clarithromycin", "Ibuprofen", "Lisinopril",
                "Nitroglycerin", "Sildenafil", "Simvastatin", "Warfarin"
            )
            for (name in names) {
                val normalizedName = name.lowercase(Locale.ROOT)
                db.execSQL(
                    "INSERT INTO medicine_types (userId, name, normalizedName) SELECT NULL, ?, ? " +
                        "WHERE NOT EXISTS (SELECT 1 FROM medicine_types WHERE userId IS NULL AND normalizedName = ?)",
                    arrayOf(name, normalizedName, normalizedName)
                )
            }
        }

        @Volatile private var instance: PhmsDatabase? = null

        fun get(context: Context): PhmsDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                PhmsDatabase::class.java,
                NAME
            ).addMigrations(*MIGRATIONS).addCallback(MEDICINE_TYPE_SEED).build().also { instance = it }
        }
    }
}
