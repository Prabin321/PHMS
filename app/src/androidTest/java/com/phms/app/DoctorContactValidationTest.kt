package com.phms.app

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.phms.app.data.DoctorDao
import com.phms.app.data.DoctorEntity
import com.phms.app.data.DoctorRepository
import com.phms.app.ui.theme.PHMSTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class DoctorContactValidationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun optionalLabelsFollowValidContactValues() {
        val repository = DoctorRepository(FakeDoctorDao(), 7)
        compose.setContent { PHMSTheme { DoctorsScreen(repository, onExit = {}) } }
        openAddDoctor()

        val phone = compose.onNode(hasSetTextAction() and hasText("Phone"))
        val email = compose.onNode(hasSetTextAction() and hasText("Email"))
        val optionalPhone = compose.onNode(hasSetTextAction() and hasText("Phone (optional)"))
        val optionalEmail = compose.onNode(hasSetTextAction() and hasText("Email (optional)"))
        phone.assertExists()
        email.assertExists()
        optionalPhone.assertDoesNotExist()
        optionalEmail.assertDoesNotExist()

        val us = loadPhoneCountries(Locale.getDefault()).single { it.region == "US" }
        compose.onNodeWithContentDescription("Country or region:", substring = true)
            .performScrollTo()
            .performClick()
        compose.onNode(hasSetTextAction() and hasText("Search name or dialing code"))
            .performTextInput(us.name)
        compose.onNode(hasText(us.name) and hasAnyAncestor(isDialog()) and isButton).performClick()

        phone.performScrollTo().performTextInput("2025550101")
        optionalEmail.assertExists()
        phone.performTextReplacement("12")
        email.assertExists()
        optionalEmail.assertDoesNotExist()

        email.performScrollTo().performTextInput("morgan@example.test")
        optionalPhone.assertExists()
        email.performTextReplacement("morgan.example.test")
        phone.assertExists()
        optionalPhone.assertDoesNotExist()
    }

    @Test
    fun missingContactsShowGroupErrorAndMalformedEmailShowsOnlyInlineError() {
        val dao = FakeDoctorDao()
        val repository = DoctorRepository(dao, 7)
        compose.setContent { PHMSTheme { DoctorsScreen(repository, onExit = {}) } }
        openAddDoctor()

        val name = compose.onNode(hasSetTextAction() and hasText("Doctor name *"))
        val email = compose.onNode(hasSetTextAction() and hasText("Email"))
        val submit = compose.onNodeWithText("Submit")
        val missingContact = compose.onNodeWithText("Enter a phone number or email address")
        val invalidEmail = compose.onNodeWithText("Enter a valid email address")

        name.performScrollTo().performTextInput("Dr. Morgan")
        submit.performScrollTo().performClick()

        missingContact.assertExists()
        assertTrue(missingContact.getUnclippedBoundsInRoot().top >= submit.getUnclippedBoundsInRoot().bottom)
        invalidEmail.assertDoesNotExist()
        compose.runOnIdle { assertTrue(dao.rows.value.isEmpty()) }

        email.performScrollTo().performTextInput("morgan.example.test")
        submit.performScrollTo().performClick()

        missingContact.assertDoesNotExist()
        invalidEmail.assertExists()
        assertTrue(invalidEmail.getUnclippedBoundsInRoot().bottom <= submit.getUnclippedBoundsInRoot().top)
        email.assertTextContains("morgan.example.test")
        name.assertTextContains("Dr. Morgan")
        compose.runOnIdle { assertTrue(dao.rows.value.isEmpty()) }

        email.performScrollTo().performTextReplacement("morgan@example.test")
        invalidEmail.assertDoesNotExist()
        missingContact.assertDoesNotExist()
        submit.performScrollTo().performClick()

        compose.onNode(hasText("Saved Doctors") and isTab).assertExists()
        compose.onNodeWithText("morgan@example.test").assertExists()
        compose.runOnIdle { assertEquals("morgan@example.test", dao.rows.value.single().email) }
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun openAddDoctor() {
        compose.onNode(hasText("Add Doctor") and isTab).performClick()
    }

    private class FakeDoctorDao : DoctorDao {
        val rows = MutableStateFlow<List<DoctorEntity>>(emptyList())

        override suspend fun insert(doctor: DoctorEntity) {
            val nextId = (rows.value.maxOfOrNull { it.id } ?: 0L) + 1L
            rows.value += doctor.copy(id = if (doctor.id == 0L) nextId else doctor.id)
        }

        override suspend fun updateOwned(
            id: Long,
            userId: Long,
            name: String,
            phone: String?,
            email: String?,
            phoneRegion: String?,
            phoneDialingCode: String?,
            phoneExtension: String?
        ): Int {
            if (rows.value.none { it.id == id && it.userId == userId }) return 0
            rows.value = rows.value.map {
                if (it.id == id && it.userId == userId) {
                    it.copy(
                        name = name,
                        phone = phone,
                        email = email,
                        phoneRegion = phoneRegion,
                        phoneDialingCode = phoneDialingCode,
                        phoneExtension = phoneExtension
                    )
                } else it
            }
            return 1
        }

        override suspend fun deleteOwned(userId: Long): Int {
            val originalCount = rows.value.size
            rows.value = rows.value.filterNot { it.userId == userId }
            return originalCount - rows.value.size
        }

        override suspend fun listForUser(userId: Long): List<DoctorEntity> =
            rows.value.filter { it.userId == userId }.sortedWith(
                compareBy<DoctorEntity> { it.name.lowercase(Locale.ROOT) }.thenBy { it.id }
            )

        override suspend fun findOwned(id: Long, userId: Long): DoctorEntity? =
            rows.value.firstOrNull { it.id == id && it.userId == userId }

        override fun observeForUser(userId: Long) =
            rows.map { doctors -> doctors.filter { it.userId == userId } }
    }
}
