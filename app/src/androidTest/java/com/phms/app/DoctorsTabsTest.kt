package com.phms.app

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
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

class DoctorsTabsTest {
    @get:Rule
    val compose = createComposeRule()

    private val dao = FakeDoctorDao()
    private val repository = DoctorRepository(dao, 7)
    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val emptyInput = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(""))

    @Test
    fun emptyStateActionOpensFormAndSaveSelectsSavedDoctorsWithBlankNextDraft() {
        showDoctors()
        tab("Saved Doctors").assertIsSelected()
        compose.onNodeWithText("No doctors saved yet").assertExists()

        compose.onNode(hasText("Add Doctor") and hasClickAction() and !isTab)
            .performScrollTo()
            .performClick()
        tab("Add Doctor").assertIsSelected()
        field("Doctor name *").performScrollTo().performTextInput("Dr. Morgan")
        field("Email").performScrollTo().performTextInput("morgan@example.test")
        compose.onNodeWithText("Submit").performScrollTo().performClick()

        tab("Saved Doctors").assertIsSelected()
        compose.onNodeWithText("Doctor added successfully").assertExists()
        compose.onNodeWithText("Dr. Morgan").assertExists()
        compose.runOnIdle { assertEquals("morgan@example.test", dao.rows.value.single().email) }

        tab("Add Doctor").performClick()
        assertEmptyForm()
    }

    @Test
    fun switchingTabsKeepsDraftAndCancelOrExitDiscardsIt() {
        showDoctors()
        for (discard in listOf("Cancel", "Exit screen")) {
            tab("Add Doctor").performClick()
            field("Doctor name *").performScrollTo().performTextInput("Dr. Morgan")
            field("Email").performScrollTo().performTextInput("morgan@example.test")
            field("Phone (optional)").performScrollTo().performTextInput("202")

            tab("Saved Doctors").performClick()
            compose.onNodeWithText("No doctors saved yet").assertExists()
            tab("Add Doctor").performClick()
            field("Doctor name *").assertTextContains("Dr. Morgan")
            field("Email").assertTextContains("morgan@example.test")
            field("Phone (optional)").assertTextContains("202")

            compose.onNodeWithText(discard).performScrollTo().performClick()
            tab("Saved Doctors").assertIsSelected()
            tab("Add Doctor").performClick()
            assertEmptyForm()
            tab("Saved Doctors").performClick()
        }
        compose.runOnIdle { assertTrue(dao.rows.value.isEmpty()) }
    }

    private fun assertEmptyForm() {
        field("Doctor name *").assert(emptyInput)
        field("Email").assert(emptyInput)
        field("Phone").assert(emptyInput)
    }

    private fun showDoctors() {
        compose.setContent { PHMSTheme { DoctorsScreen(repository, onExit = {}) } }
    }

    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())

    private fun tab(label: String) = compose.onNode(hasText(label) and isTab)

    private class FakeDoctorDao : DoctorDao {
        val rows = MutableStateFlow<List<DoctorEntity>>(emptyList())

        override suspend fun insert(doctor: DoctorEntity) {
            rows.value += doctor
        }

        // Integration fix: owner-scoped members added to DoctorDao after this fake was written
        // (same compatibility fix as DoctorContactValidationTest, 6513a79). Not used by these tabs tests.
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
                if (it.id == id && it.userId == userId) it.copy(
                    name = name, phone = phone, email = email, phoneRegion = phoneRegion,
                    phoneDialingCode = phoneDialingCode, phoneExtension = phoneExtension
                ) else it
            }
            return 1
        }

        override suspend fun deleteOwned(userId: Long): Int {
            val before = rows.value.size
            rows.value = rows.value.filterNot { it.userId == userId }
            return before - rows.value.size
        }

        override suspend fun listForUser(userId: Long): List<DoctorEntity> =
            rows.value.filter { it.userId == userId }

        override suspend fun findOwned(id: Long, userId: Long): DoctorEntity? =
            rows.value.firstOrNull { it.id == id && it.userId == userId }

        override fun observeForUser(userId: Long) = rows.map { doctors -> doctors.filter { it.userId == userId } }
    }
}
