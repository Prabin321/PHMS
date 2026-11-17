package com.phms.app.data

import android.database.sqlite.SQLiteConstraintException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.data.entity.VitalSignEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Room tests for `vital_signs` (VIT-001, VIT-003 data layer) and two-user isolation. */
@RunWith(AndroidJUnit4::class)
class VitalSignDaoTest {

    private lateinit var db: AppDatabase
    private val vitals get() = db.vitalSignDao()
    private var alice = 0L
    private var bob = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = newInMemoryDatabase()
        alice = db.userDao().insert(testUser("alice1234"))
        bob = db.userDao().insert(testUser("bobby5678"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun bloodPressureStoresBothValuesAndUnit() = runBlocking<Unit> {
        val id = vitals.insert(bloodPressure(alice, 120.0, 80.0))
        val saved = vitals.getById(id, alice)!!
        assertEquals(VitalSignEntity.TYPE_BLOOD_PRESSURE, saved.type)
        assertEquals(120.0, saved.value1, 0.0)
        assertEquals(80.0, saved.value2!!, 0.0)
        assertEquals(VitalSignEntity.UNIT_MMHG, saved.unit)
        assertEquals(0L, saved.updatedAt)
    }

    @Test
    fun eachUserSeesOnlyOwnReadingsNewestFirst() = runBlocking<Unit> {
        vitals.insert(heartRate(alice, 70.0, recordedAt = 100L))
        vitals.insert(heartRate(alice, 75.0, recordedAt = 300L))
        vitals.insert(bloodPressure(alice, 118.0, 79.0, recordedAt = 200L))
        vitals.insert(heartRate(bob, 90.0))

        val aliceList = vitals.observeForUser(alice).first()
        assertEquals(listOf(300L, 200L, 100L), aliceList.map { it.recordedAt })
        assertTrue(aliceList.all { it.userId == alice })

        val aliceHr = vitals.observeForUserByType(alice, VitalSignEntity.TYPE_HEART_RATE).first()
        assertEquals(listOf(75.0, 70.0), aliceHr.map { it.value1 })

        assertEquals(listOf(90.0), vitals.observeForUser(bob).first().map { it.value1 })
    }

    @Test
    fun otherUserCannotReadReadingById() = runBlocking<Unit> {
        val id = vitals.insert(heartRate(alice, 70.0))
        assertNull(vitals.getById(id, bob))
    }

    // VIT-003
    @Test
    fun ownerCanEditReading() = runBlocking<Unit> {
        val id = vitals.insert(heartRate(alice, 70.0, recordedAt = 100L))
        val changed = vitals.updateReading(
            id, alice, value1 = 72.0, value2 = null, unit = VitalSignEntity.UNIT_BPM,
            recordedAt = 150L, updatedAt = 500L, outOfLimit = true,
        )
        assertEquals(1, changed)
        val saved = vitals.getById(id, alice)!!
        assertEquals(72.0, saved.value1, 0.0)
        assertEquals(150L, saved.recordedAt)
        assertEquals(500L, saved.updatedAt)
        assertTrue(saved.outOfLimit)
        assertEquals(VitalSignEntity.TYPE_HEART_RATE, saved.type)
    }

    @Test
    fun otherUserCannotEditReading() = runBlocking<Unit> {
        val original = heartRate(alice, 70.0)
        val id = vitals.insert(original)
        val changed = vitals.updateReading(
            id, bob, value1 = 200.0, value2 = null, unit = VitalSignEntity.UNIT_BPM,
            recordedAt = 9L, updatedAt = 9L, outOfLimit = true,
        )
        assertEquals(0, changed)
        assertEquals(original.copy(id = id), vitals.getById(id, alice))
    }

    @Test
    fun otherUserCannotDeleteReading() = runBlocking<Unit> {
        val id = vitals.insert(heartRate(alice, 70.0))
        assertEquals(0, vitals.deleteById(id, bob))
        assertEquals(1, vitals.observeForUser(alice).first().size)

        assertEquals(1, vitals.deleteById(id, alice))
        assertTrue(vitals.observeForUser(alice).first().isEmpty())
    }

    @Test
    fun insertReusingAnotherUsersIdDoesNotOverwrite() = runBlocking<Unit> {
        val id = vitals.insert(heartRate(alice, 70.0))
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { vitals.insert(heartRate(bob, 999.0).copy(id = id)) }
        }
        assertEquals(70.0, vitals.getById(id, alice)!!.value1, 0.0)
    }

    @Test
    fun readingForMissingUserViolatesForeignKey() {
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { vitals.insert(heartRate(404L, 70.0)) }
        }
    }
}
