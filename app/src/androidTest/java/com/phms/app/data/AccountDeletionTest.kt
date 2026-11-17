package com.phms.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.data.entity.LoginLogEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * DM-007 data-layer behavior: deleting a user cascades to all their rows in the Step 2 tables
 * and leaves every other user's rows untouched. (The DM-007 flow itself, with password
 * confirmation and alarm cancellation, is not implemented yet.)
 */
@RunWith(AndroidJUnit4::class)
class AccountDeletionTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = newInMemoryDatabase()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deletingUserCascadesOnlyToThatUsersRows() = runBlocking<Unit> {
        val users = db.userDao()
        val alice = users.insert(testUser("alice1234"))
        val bob = users.insert(testUser("bobby5678"))
        for (owner in listOf(alice, bob)) {
            db.loginLogDao().insert(LoginLogEntity(userId = owner, loggedInAt = 1L))
            db.vitalSignDao().insert(heartRate(owner, 70.0))
            db.vitalSignDao().insert(bloodPressure(owner, 120.0, 80.0))
            db.vitalLimitDao().save(heartRateLimit(owner))
        }

        assertEquals(1, users.deleteById(alice))

        assertNull(users.getById(alice))
        assertTrue(db.loginLogDao().observeForUser(alice).first().isEmpty())
        assertTrue(db.vitalSignDao().observeForUser(alice).first().isEmpty())
        assertTrue(db.vitalLimitDao().observeForUser(alice).first().isEmpty())

        assertNotNull(users.getById(bob))
        assertEquals(1, db.loginLogDao().observeForUser(bob).first().size)
        assertEquals(2, db.vitalSignDao().observeForUser(bob).first().size)
        assertEquals(1, db.vitalLimitDao().observeForUser(bob).first().size)
    }

    @Test
    fun deletedUsersLoginIdAndEmailCanBeRegisteredAgain() = runBlocking<Unit> {
        val users = db.userDao()
        val alice = users.insert(testUser("alice1234"))
        users.deleteById(alice)

        val again = users.insert(testUser("alice1234"))
        assertTrue(again != alice)
        assertTrue(db.vitalSignDao().observeForUser(again).first().isEmpty())
    }
}
