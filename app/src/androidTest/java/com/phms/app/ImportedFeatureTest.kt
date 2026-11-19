package com.phms.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import com.phms.app.features.Food
import com.phms.app.features.HealthNote
import com.phms.app.features.HealthStore
import com.phms.app.features.SearchCategory
import com.phms.app.features.SearchService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportedFeatureTest {
    @Test
    fun dietNotesAndSearchRespectAccountOwnership() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java)
            .allowMainThreadQueries().addCallback(PhmsDatabase.MEDICINE_TYPE_SEED).build()
        try {
            val accounts = UserRepository(database.userDao())
            val one = (accounts.register(input("FoodUserA")) as RegistrationResult.Success).accountId
            val two = (accounts.register(input("FoodUserB")) as RegistrationResult.Success).accountId
            val a = HealthStore(database, one) { true }
            val b = HealthStore(database, two) { true }
            a.addFood(one.toString(), Food("TestOats", 150, "Test", "2026-11-19"), true)
            a.saveNote(one.toString(), HealthNote(title = "Walk", message = "Park", author = "Demo"))
            assertEquals(1, a.foods(one.toString()).size)
            assertTrue(b.foods(two.toString()).isEmpty())
            assertTrue(b.notes(two.toString()).isEmpty())
            assertTrue(runCatching { a.foods(two.toString()) }.isFailure)
            val search = SearchService(a, null)
            assertEquals("TestOats", search.find(one.toString(), "test", SearchCategory.DIET)?.single()?.title)
            assertTrue(search.find(one.toString(), "NoMatchZ901", SearchCategory.NOTES)?.isEmpty() == true)
            assertTrue(search.find(one.toString(), "", SearchCategory.MEDICINES) == null)
        } finally {
            database.close()
        }
    }

    private fun input(value: String) = RegistrationInput(
        "Demo", "User", value, "$value@example.test",
        "US", "+1", "202-555-0101", "Health1!", "What is your birth city?", "Cedar"
    )
}
