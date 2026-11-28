package com.phms.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.backup.MaintenanceBackupStore
import com.phms.app.data.CareRecord
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.testUser
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoredMedicationScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun restoredScheduleCanBeResumedFromTheMedicationScreen() {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, PhmsDatabase::class.java
        ).build()
        try {
            val day = LocalDate.of(2027, 2, 10)
            val schedule = ReminderSchedule("Fictional dose", "Once", LocalTime.NOON, day, day)
            val due = schedule.at(day)
            val owner = runBlocking {
                val owner = db.userDao().insert(testUser("BackupResumeScreen"))
                db.careDao().insert(CareRecord(userId = owner, kind = MedicationDoses.KIND,
                    title = "Fictional schedule", details = schedule.encode(), status = MedicationDoses.RECORDED, created = due))
                val store = MaintenanceBackupStore(db)
                store.restore(owner, store.capture(owner) { true }) { true }
                owner
            }
            val session = SessionManager { 0L }.apply { login(owner) }
            val binding = checkNotNull(SessionBinding.of(session, owner))
            val repository = MedicationRepository(db, binding)
            val scheduled = CompletableDeferred<CareRecord>()
            val controls = object : ReminderControls {
                override fun scheduled(dose: CareRecord) { scheduled.complete(dose) }
                override fun afterFinish(doseId: Long, next: CareRecord?) = error("Unexpected dose completion")
            }
            compose.setContent { MedicationScreen(repository, {}, { due - 60_000 }, { controls }) }
            compose.waitUntil(10_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("Resume reminders")).fetchSemanticsNodes().isNotEmpty()
            }
            assertFalse(scheduled.isCompleted)
            compose.onNodeWithText("Resume reminders").performScrollTo().assertIsDisplayed().performClick()
            val resumed = runBlocking { withTimeout(10_000) { scheduled.await() } }
            assertEquals(MedicationDoses.RECORDED, resumed.status)
            assertEquals(resumed, runBlocking { db.careDao().byId(resumed.id) })
            compose.onNodeWithText("Resume reminders").assertDoesNotExist()
        } finally {
            db.close()
        }
    }
}
