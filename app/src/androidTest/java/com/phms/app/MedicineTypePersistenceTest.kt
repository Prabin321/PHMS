package com.phms.app

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.DoctorRepository
import com.phms.app.data.MedicineTypeRepository
import com.phms.app.data.MedicineTypeSaveResult
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import java.util.Locale
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

class MedicineTypePersistenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "medicine-type-persistence-test.db"
    private val starterNames = listOf(
        "Aspirin", "Clarithromycin", "Ibuprofen", "Lisinopril",
        "Nitroglycerin", "Sildenafil", "Simvastatin", "Warfarin"
    )

    @Before
    @After
    fun deleteTestDatabase() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun customNamesUpdateTheCatalogAndPersistWithoutCrossingAccounts() = runBlocking {
        val (ownerId, otherId, ownerOptionId) = withDatabase { database ->
            val ownerId = register(database, "MedicOwner1")
            val otherId = register(database, "MedicOther1")
            val owner = MedicineTypeRepository(database, ownerId)
            val other = MedicineTypeRepository(database, otherId)
            val starterOptions = owner.observeAvailable().first()
            assertEquals(starterNames, starterOptions.map { it.name })
            assertEquals(starterOptions, other.observeAvailable().first())
            assertEquals(MedicineTypeSaveResult.MissingName, owner.add(" \t "))
            assertEquals(
                MedicineTypeSaveResult.Duplicate,
                owner.add(starterOptions.first().name.lowercase(Locale.ROOT))
            )

            val liveCatalog = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) {
                    owner.observeAvailable().first { options -> options.any { it.name == "TrialMedI" } }
                }
            }
            assertEquals(MedicineTypeSaveResult.Added, owner.add("  TrialMedI  "))
            val ownerOption = liveCatalog.await().single { it.name == "TrialMedI" }
            assertEquals(MedicineTypeSaveResult.Duplicate, owner.add("  TRIALMEDI "))
            assertEquals(starterOptions, other.observeAvailable().first())
            assertEquals(MedicineTypeSaveResult.Added, other.add("TRIALMEDI"))
            Triple(ownerId, otherId, ownerOption.id)
        }

        withDatabase { database ->
            val ownerChoices = MedicineTypeRepository(database, ownerId).observeAvailable().first()
            val otherChoices = MedicineTypeRepository(database, otherId).observeAvailable().first()
            val ownerChoice = ownerChoices.single { it.name.equals("TrialMedI", ignoreCase = true) }
            val otherChoice = otherChoices.single { it.name.equals("TrialMedI", ignoreCase = true) }
            assertEquals("TrialMedI", ownerChoice.name)
            assertEquals(ownerOptionId, ownerChoice.id)
            assertEquals("TRIALMEDI", otherChoice.name)
            assertNotEquals(ownerChoice.id, otherChoice.id)
        }
    }

    @Test
    fun upgradingVersionSixPreservesExistingRowsAndSeedsTheCatalog() = runBlocking {
        createVersionSixDatabase()

        withDatabase { database ->
            val account = checkNotNull(database.userDao().findById(7L))
            assertEquals("Legacy001", account.loginId)
            assertEquals("42", account.phoneExtension)
            assertEquals(2, account.failedLoginCount)
            assertArrayEquals(byteArrayOf(1, 2), account.passwordHash)
            assertEquals(123456L, database.loginLogDao().latestForUser(7L)?.loggedInAt)
            val doctor = DoctorRepository(database.doctorDao(), 7L).observeDoctors().first().single()
            assertEquals("Dr. Legacy", doctor.name)
            assertEquals("+12025550101", doctor.phone)
            assertEquals("43", doctor.phoneExtension)

            val catalog = MedicineTypeRepository(database, 7L)
            assertEquals(starterNames, catalog.observeAvailable().first().map { it.name })
            assertEquals(MedicineTypeSaveResult.Added, catalog.add("TrialMedAfterUpgrade"))
        }
        withDatabase { database ->
            val choices = MedicineTypeRepository(database, 7L).observeAvailable().first()
            assertEquals((starterNames + "TrialMedAfterUpgrade").sorted(), choices.map { it.name })
        }
    }

    private inline fun <T> withDatabase(block: (PhmsDatabase) -> T): T {
        val database = Room.databaseBuilder(context, PhmsDatabase::class.java, databaseName)
            .addMigrations(PhmsDatabase.MIGRATION_6_7)
            .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
            .build()
        return try {
            block(database)
        } finally {
            database.close()
        }
    }

    private suspend fun register(database: PhmsDatabase, identifier: String): Long {
        val result = UserRepository(database.userDao()).register(
            RegistrationInput(
                "Test", "Account", identifier, "$identifier@example.test", "US", "+1",
                "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
            )
        ) as RegistrationResult.Success
        return result.accountId
    }

    private fun createVersionSixDatabase() {
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { database ->
            database.execSQL("""
                CREATE TABLE users (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    firstName TEXT NOT NULL, lastName TEXT NOT NULL,
                    loginId TEXT NOT NULL, loginIdKey TEXT NOT NULL, email TEXT NOT NULL, emailKey TEXT NOT NULL,
                    phoneRegion TEXT NOT NULL, phoneDialingCode TEXT NOT NULL, phoneText TEXT NOT NULL,
                    passwordHash BLOB NOT NULL, passwordSalt BLOB NOT NULL, securityQuestion TEXT NOT NULL,
                    securityAnswerHash BLOB NOT NULL, securityAnswerSalt BLOB NOT NULL,
                    failedLoginCount INTEGER NOT NULL DEFAULT 0, failedResetCount INTEGER NOT NULL DEFAULT 0,
                    resetLockedUntil INTEGER NOT NULL DEFAULT 0, phoneExtension TEXT
                )
            """.trimIndent())
            database.execSQL("CREATE UNIQUE INDEX index_users_loginIdKey ON users(loginIdKey)")
            database.execSQL("CREATE UNIQUE INDEX index_users_emailKey ON users(emailKey)")
            database.execSQL("""
                CREATE TABLE login_logs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, userId INTEGER NOT NULL, loggedInAt INTEGER NOT NULL,
                    FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )
            """.trimIndent())
            database.execSQL("CREATE INDEX index_login_logs_userId ON login_logs(userId)")
            database.execSQL("""
                CREATE TABLE doctors (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, userId INTEGER NOT NULL, name TEXT NOT NULL,
                    specialty TEXT, phone TEXT, email TEXT, phoneRegion TEXT, phoneDialingCode TEXT,
                    phoneExtension TEXT, FOREIGN KEY(userId) REFERENCES users(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )
            """.trimIndent())
            database.execSQL("CREATE INDEX index_doctors_userId ON doctors(userId)")
            database.execSQL("""
                INSERT INTO users VALUES (
                    7, 'Test', 'Account', 'Legacy001', 'legacy001', 'legacy@example.test', 'legacy@example.test',
                    'US', '+1', '+12025550100', X'0102', X'03', 'Birth city?', X'04', X'05', 2, 0, 0, '42'
                )
            """.trimIndent())
            database.execSQL("INSERT INTO login_logs(userId, loggedInAt) VALUES (7, 123456)")
            database.execSQL("""
                INSERT INTO doctors (userId, name, phone, phoneRegion, phoneDialingCode, phoneExtension)
                VALUES (7, 'Dr. Legacy', '+12025550101', 'US', '+1', '43')
            """.trimIndent())
            database.version = 6
        }
    }
}
