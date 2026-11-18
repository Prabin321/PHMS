package com.phms.app

import com.phms.app.data.DoctorDao
import com.phms.app.data.DoctorEntity
import com.phms.app.data.DoctorRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DoctorRepositoryTest {
    private val dao = FakeDoctorDao()
    private val first = DoctorRepository(dao, 7)
    private val second = DoctorRepository(dao, 12)

    @Test
    fun trimsInputsAndKeepsDoctorsScopedToTheOwner() = runBlocking {
        first.add("  Dr. Morgan ", " 9841234567 ", " ", "NP")
        second.add("Dr. Avery", "", " avery@example.test ", "GB")

        val firstDoctor = first.observeDoctors().first().single()
        assertEquals("Dr. Morgan", firstDoctor.name)
        assertEquals("9841234567", firstDoctor.phone)
        assertEquals("NP", firstDoctor.phoneRegion)
        assertEquals("+977", firstDoctor.phoneDialingCode)
        assertNull(firstDoctor.email)

        val secondDoctor = second.observeDoctors().first().single()
        assertEquals("Dr. Avery", secondDoctor.name)
        assertNull(secondDoctor.phone)
        assertNull(secondDoctor.phoneRegion)
        assertNull(secondDoctor.phoneDialingCode)
        assertEquals("avery@example.test", secondDoctor.email)
    }

    @Test
    fun refusesMissingNamesAndMissingContactDetails() = runBlocking {
        val missingName = runCatching { first.add(" ", "202-555-0101", "", "US") }
        val missingContact = runCatching { first.add("Dr. Morgan", "", " ", "US") }

        assertTrue(missingName.exceptionOrNull() is IllegalArgumentException)
        assertTrue(missingContact.exceptionOrNull() is IllegalArgumentException)
        assertTrue(first.observeDoctors().first().isEmpty())
    }

    @Test
    fun refusesInvalidSuppliedPhoneEvenWhenEmailIsPresent() = runBlocking {
        val invalidPhone = runCatching {
            first.add("Dr. Morgan", "+44 20 7946 0018", "morgan@example.test", "US")
        }

        assertTrue(invalidPhone.exceptionOrNull() is IllegalArgumentException)
        assertTrue(first.observeDoctors().first().isEmpty())
    }

    private class FakeDoctorDao : DoctorDao {
        private val doctors = MutableStateFlow<List<DoctorEntity>>(emptyList())

        override suspend fun insert(doctor: DoctorEntity) {
            doctors.value += doctor
        }

        override fun observeForUser(userId: Long) = doctors.map { rows -> rows.filter { it.userId == userId } }
    }
}
