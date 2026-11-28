package com.phms.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.VitalSignEntity
import com.phms.app.data.VitalSignsRepository
import com.phms.app.data.testUser
import com.phms.app.features.Food
import com.phms.app.features.HealthNote
import com.phms.app.features.HealthStore
import com.phms.app.features.SearchCategory
import com.phms.app.features.SearchService
import com.phms.app.features.TakenDose
import com.phms.app.features.VitalSignsSearchSource
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import com.phms.app.vitals.VitalType
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VitalSignsSearchTest {
    @Test
    fun searchesTheFourTypesAndKeepsExistingCategoriesAndNewestFirstOrder() = runBlocking {
        val db = database()
        try {
            val alice = db.userDao().insert(testUser("SearchAlice"))
            val bob = db.userDao().insert(testUser("SearchBob"))
            val session = SessionManager { 0L }.apply { login(alice) }
            val binding = checkNotNull(SessionBinding.of(session, alice))
            val vitals = VitalSignsSearchSource(VitalSignsRepository(db, binding)) { ZoneOffset.UTC }
            val owner = alice.toString()
            val health = HealthStore(db, alice, binding::isCurrent)
            health.addFood(owner, Food("Fictional Oats", 150, "Test", "2026-11-18"), true)
            health.saveNote(owner, HealthNote(title = "Fictional Note", message = "Park", author = "Demo"))
            val service = SearchService(health, null, medicationHistory = {
                listOf(TakenDose("Fictional Dose", LocalDateTime.parse("2026-11-18T07:30")))
            }, vitalSigns = vitals::results)
            val time = Instant.parse("2026-11-18T08:09:00Z").toEpochMilli()
            db.vitalSignDao().insert(reading(alice, VitalType.CHOLESTEROL, 181.25, time))
            db.vitalSignDao().insert(reading(alice, VitalType.GLUCOSE, 98.125, time))
            db.vitalSignDao().insert(reading(alice, VitalType.BLOOD_PRESSURE, 120.0, time, 79.5))
            db.vitalSignDao().insert(reading(alice, VitalType.HEART_RATE, 72.0, time + 60_000))
            db.vitalSignDao().insert(reading(bob, VitalType.HEART_RATE, 222.0, time + 120_000))

            suspend fun find(query: String) = checkNotNull(service.find(owner, query, SearchCategory.VITALS))
            assertEquals(listOf("Heart rate", "Blood pressure", "Glucose level", "Cholesterol"), find("  ").map { it.title })
            assertEquals("2026-11-18 08:09 · 120/79.5 mmHg", find("  BLOOD pressure ").single().description)
            assertEquals("2026-11-18 08:10 · 72 bpm", find("2026-11-18 08:10").single().description)
            assertEquals("Glucose level", find("98.125").single().title)
            assertEquals("Cholesterol", find("181.25").single().title)
            assertEquals(2, find("MG/DL").size)
            assertTrue(find("%_").isEmpty())
            assertTrue(find("222").isEmpty())
            assertTrue(runCatching { vitals.results(bob.toString()) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals("Fictional Oats", service.find(owner, "oats", SearchCategory.DIET)?.single()?.title)
            assertEquals("Fictional Note", service.find(owner, "park", SearchCategory.NOTES)?.single()?.title)
            assertEquals("Fictional Dose", service.find(owner, "dose", SearchCategory.MEDICINES)?.single()?.title)
            assertNull(service.find(owner, "", SearchCategory.APPOINTMENTS))
        } finally {
            db.close()
        }
    }

    @Test
    fun logoutSwitchReloginAndExpiryInvalidateTheOriginalProvider() = runBlocking {
        val db = database()
        try {
            val alice = db.userDao().insert(testUser("ExpireAlice"))
            val bob = db.userDao().insert(testUser("ExpireBob"))
            var elapsed = 0L
            val session = SessionManager { elapsed }
            fun provider(owner: Long) = VitalSignsSearchSource(
                VitalSignsRepository(db, checkNotNull(SessionBinding.of(session, owner)))
            )
            suspend fun rejects(source: VitalSignsSearchSource) {
                assertTrue(runCatching { source.results(alice.toString()) }.exceptionOrNull() is IllegalStateException)
            }
            db.vitalSignDao().insert(reading(alice, VitalType.HEART_RATE, 77.0, 1_000L))
            session.login(alice)
            val original = provider(alice)
            assertEquals(1, original.results(alice.toString()).size)
            session.logout()
            rejects(original)
            session.login(bob)
            rejects(original)
            assertTrue(provider(bob).results(bob.toString()).isEmpty())
            session.login(alice)
            rejects(original)
            val newer = provider(alice)
            assertEquals(1, newer.results(alice.toString()).size)
            elapsed = 10 * 60_000L
            rejects(newer)
        } finally {
            db.close()
        }
    }

    private fun database() = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, PhmsDatabase::class.java
    ).build()

    private fun reading(owner: Long, type: VitalType, value: Double, time: Long, second: Double? = null) =
        VitalSignEntity(userId = owner, type = type.code, value1 = value, value2 = second, unit = type.unit, recordedAt = time)
}
