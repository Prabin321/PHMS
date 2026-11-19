package com.phms.app

import com.phms.app.data.DoctorDao
import com.phms.app.data.DoctorEntity
import com.phms.app.data.DoctorRepository
import com.phms.app.data.DoctorValidation
import com.phms.app.data.phoneForDisplay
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
    fun savesCanonicalPhoneAndKeepsDoctorsScopedToTheOwner() = runBlocking {
        first.add("  Dr. Morgan ", " 9841234567 ", " ", "NP")
        second.add("Dr. Avery", "", " avery@example.test ", "GB")

        val firstDoctor = first.observeDoctors().first().single()
        assertEquals("Dr. Morgan", firstDoctor.name)
        assertEquals("+9779841234567", firstDoctor.phone)
        assertEquals("984-1234567", firstDoctor.phoneForDisplay())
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
    fun formatsRecognizedStoredPhonesAndPreservesLegacyText() = runBlocking {
        first.add("Dr. Morgan", "+1 (202) 555-0101", "", "US")
        val saved = first.observeDoctors().first().single()
        assertEquals("+12025550101", saved.phone)
        assertEquals("(202) 555-0101", saved.phoneForDisplay())

        val legacy = saved.copy(phone = "+1 202 555-0101", phoneRegion = null)
        assertEquals("+1 202 555-0101", legacy.phoneForDisplay())
        assertEquals("+1 202 555-0101", legacy.copy(phoneRegion = "GB").phoneForDisplay())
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
        for (phone in listOf("12", "+44 20 7946 0018")) {
            val invalidPhone = runCatching {
                first.add("Dr. Morgan", phone, "morgan@example.test", "US")
            }
            assertTrue(invalidPhone.exceptionOrNull() is IllegalArgumentException)
        }

        assertTrue(first.observeDoctors().first().isEmpty())
    }

    @Test
    fun refusesInvalidSuppliedEmailEvenWhenPhoneIsValid() = runBlocking {
        val invalidEmail = runCatching {
            first.add("Dr. Morgan", "202-555-0101", " morgan.example.test ", "US")
        }

        assertEquals("Enter a valid email address", DoctorValidation.emailError(" morgan.example.test "))
        assertTrue(invalidEmail.exceptionOrNull() is IllegalArgumentException)
        assertTrue(first.observeDoctors().first().isEmpty())
    }

    @Test
    fun editingRequiresOwnershipAndKeepsRecordIdentity() = runBlocking {
        first.add("Dr. Original", "202-555-0101", "", "US")
        val existing = first.observeDoctors().first().single()
        assertTrue(!second.edit(existing.id, "Dr. Wrong", "", "wrong@example.test", "US"))
        assertTrue(first.edit(existing.id, "Dr. Updated", "", "updated@example.test", "US"))
        val updated = first.observeDoctors().first().single()
        assertEquals(existing.id, updated.id)
        assertEquals("Dr. Updated", updated.name)
        assertEquals("updated@example.test", updated.email)
    }

    private class FakeDoctorDao : DoctorDao {
        private val doctors = MutableStateFlow<List<DoctorEntity>>(emptyList())

        override suspend fun insert(doctor: DoctorEntity) {
            doctors.value += doctor.copy(id = (doctors.value.maxOfOrNull { it.id } ?: 0L) + 1L)
        }

        override suspend fun deleteOwned(userId: Long): Int {
            val sizeBefore = doctors.value.size
            doctors.value = doctors.value.filterNot { it.userId == userId }
            return sizeBefore - doctors.value.size
        }

        override suspend fun listForUser(userId: Long): List<DoctorEntity> =
            doctors.value.filter { it.userId == userId }

        override suspend fun findOwned(id: Long, userId: Long): DoctorEntity? =
            doctors.value.firstOrNull { it.id == id && it.userId == userId }

        override suspend fun updateOwned(
            id: Long, userId: Long, name: String, phone: String?, email: String?,
            phoneRegion: String?, phoneDialingCode: String?, phoneExtension: String?
        ): Int {
            val original = doctors.value.firstOrNull { it.id == id && it.userId == userId } ?: return 0
            doctors.value = doctors.value.map {
                if (it === original) original.copy(
                    name = name, phone = phone, email = email, phoneRegion = phoneRegion,
                    phoneDialingCode = phoneDialingCode, phoneExtension = phoneExtension
                ) else it
            }
            return 1
        }

        override fun observeForUser(userId: Long) = doctors.map { rows -> rows.filter { it.userId == userId } }
    }
}
