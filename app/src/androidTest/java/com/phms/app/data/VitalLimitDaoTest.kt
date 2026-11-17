package com.phms.app.data

import android.database.sqlite.SQLiteConstraintException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.data.entity.VitalLimitEntity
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

/** Room tests for `vital_limits` (VIT-004 user-changeable limits) and two-user isolation. */
@RunWith(AndroidJUnit4::class)
class VitalLimitDaoTest {

    private lateinit var db: AppDatabase
    private val limits get() = db.vitalLimitDao()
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

    /** No defaults are seeded: proposed default values are not approved yet. */
    @Test
    fun newUserHasNoLimits() = runBlocking<Unit> {
        assertTrue(limits.observeForUser(alice).first().isEmpty())
        assertNull(limits.getForUserAndType(alice, VitalSignEntity.TYPE_HEART_RATE))
    }

    @Test
    fun saveInsertsThenUpdatesSingleRowPerType() = runBlocking<Unit> {
        limits.save(heartRateLimit(alice, min = 40.0, max = 120.0))
        limits.save(heartRateLimit(alice, min = 45.0, max = 115.0))

        val all = limits.observeForUser(alice).first()
        assertEquals(1, all.size)
        assertEquals(45.0, all.single().min1, 0.0)
        assertEquals(115.0, all.single().max1, 0.0)
    }

    @Test
    fun bloodPressureLimitsStoreBothRanges() = runBlocking<Unit> {
        limits.save(
            VitalLimitEntity(
                userId = alice, type = VitalSignEntity.TYPE_BLOOD_PRESSURE,
                min1 = 1.0, max1 = 2.0, min2 = 3.0, max2 = 4.0,
            ),
        )
        val saved = limits.getForUserAndType(alice, VitalSignEntity.TYPE_BLOOD_PRESSURE)!!
        assertEquals(3.0, saved.min2!!, 0.0)
        assertEquals(4.0, saved.max2!!, 0.0)
    }

    @Test
    fun duplicateTypeForSameUserIsRejected() = runBlocking<Unit> {
        limits.insert(heartRateLimit(alice))
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { limits.insert(heartRateLimit(alice, min = 1.0, max = 2.0)) }
        }
    }

    @Test
    fun sameTypeForDifferentUsersIsAllowedAndIsolated() = runBlocking<Unit> {
        limits.save(heartRateLimit(alice, min = 40.0, max = 120.0))
        limits.save(heartRateLimit(bob, min = 60.0, max = 100.0))

        assertEquals(40.0, limits.getForUserAndType(alice, VitalSignEntity.TYPE_HEART_RATE)!!.min1, 0.0)
        assertEquals(60.0, limits.getForUserAndType(bob, VitalSignEntity.TYPE_HEART_RATE)!!.min1, 0.0)
        assertTrue(limits.observeForUser(bob).first().all { it.userId == bob })
    }

    @Test
    fun updatingOneUsersLimitsLeavesOtherUserUnchanged() = runBlocking<Unit> {
        limits.save(heartRateLimit(alice, min = 40.0, max = 120.0))
        limits.save(heartRateLimit(bob, min = 60.0, max = 100.0))

        val changed = limits.updateLimits(bob, VitalSignEntity.TYPE_HEART_RATE, 1.0, 2.0, null, null)
        assertEquals(1, changed)
        assertEquals(40.0, limits.getForUserAndType(alice, VitalSignEntity.TYPE_HEART_RATE)!!.min1, 0.0)
    }

    @Test
    fun updateWithoutExistingRowChangesNothing() = runBlocking<Unit> {
        limits.save(heartRateLimit(alice))
        assertEquals(0, limits.updateLimits(bob, VitalSignEntity.TYPE_HEART_RATE, 1.0, 2.0, null, null))
        assertTrue(limits.observeForUser(bob).first().isEmpty())
    }

    @Test
    fun deleteIsScopedToUser() = runBlocking<Unit> {
        limits.save(heartRateLimit(alice))
        limits.save(heartRateLimit(bob))

        assertEquals(1, limits.deleteForUserAndType(bob, VitalSignEntity.TYPE_HEART_RATE))
        assertNull(limits.getForUserAndType(bob, VitalSignEntity.TYPE_HEART_RATE))
        assertEquals(1, limits.observeForUser(alice).first().size)
    }

    @Test
    fun limitForMissingUserViolatesForeignKey() {
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { limits.save(heartRateLimit(404L)) }
        }
    }
}
