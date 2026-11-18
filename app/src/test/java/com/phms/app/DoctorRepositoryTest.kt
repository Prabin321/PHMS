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
        first.add("  Dr. Morgan ", " +977 555-0100 ", " ")
        second.add("Dr. Avery", "", " avery@example.test ")

        val firstDoctor = first.observeDoctors().first().single()
        assertEquals("Dr. Morgan", firstDoctor.name)
        assertEquals("+977 555-0100", firstDoctor.phone)
        assertNull(firstDoctor.email)

        val secondDoctor = second.observeDoctors().first().single()
        assertEquals("Dr. Avery", secondDoctor.name)
        assertNull(secondDoctor.phone)
        assertEquals("avery@example.test", secondDoctor.email)
    }

    @Test
    fun refusesMissingNamesAndMissingContactDetails() = runBlocking {
        val missingName = runCatching { first.add(" ", "555-0100", "") }
        val missingContact = runCatching { first.add("Dr. Morgan", "", " ") }

        assertTrue(missingName.exceptionOrNull() is IllegalArgumentException)
        assertTrue(missingContact.exceptionOrNull() is IllegalArgumentException)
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
