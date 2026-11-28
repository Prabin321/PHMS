package com.phms.app

import android.net.Uri
import android.widget.DatePicker
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.backup.EncryptedBackupCodec
import com.phms.app.backup.MaintenanceBackupStore
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.testUser
import com.phms.app.features.HealthNote
import com.phms.app.features.HealthStore
import com.phms.app.features.NoteType
import com.phms.app.features.NotesScreen
import com.phms.app.features.SearchCategory
import com.phms.app.features.SearchService
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppointmentBackupTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun restoredAppointmentsReachTheCalendarSearchAndExport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PhmsDatabase::class.java).build()
        val pdf = File.createTempFile("phms-appointment-test-", ".pdf", context.cacheDir)
        try {
            val past = LocalDate.now().minusDays(3)
            val upcoming = LocalDate.now().plusDays(3)
            val (owner, health) = runBlocking {
                val ownerId = db.userDao().insert(testUser("BackupAppointments"))
                val healthStore = HealthStore(db, ownerId) { true }
                val user = ownerId.toString()
                val pastVisit = HealthNote(type = NoteType.APPOINTMENT, title = "Fictional past doctor", author = "Demo",
                    fields = mapOf(DATE to past.toString()))
                val upcomingVisit = HealthNote(type = NoteType.APPOINTMENT, title = "Fictional upcoming doctor", author = "Demo",
                    fields = mapOf(DATE to upcoming.toString(), TIME to "09:30"))
                healthStore.saveNote(user, pastVisit)
                healthStore.saveNote(user, upcomingVisit)
                val maintenance = MaintenanceBackupStore(db)
                val codec = EncryptedBackupCodec()
                val archive = codec.encrypt(ownerId, maintenance.capture(ownerId) { true })
                healthStore.notes(user).forEach { healthStore.deleteNote(user, it.id) }
                val bytes = codec.decrypt(ownerId, archive)
                maintenance.restore(ownerId, bytes) { true }

                val restored = healthStore.notes(user).associateBy { it.title }
                assertEquals(pastVisit.fields, restored.getValue(pastVisit.title).fields)
                assertEquals(upcomingVisit.fields, restored.getValue(upcomingVisit.title).fields)
                val search = SearchService(healthStore, null)
                assertEquals(pastVisit.title, search.find(user, "", SearchCategory.LAST_VISIT)?.single()?.title)
                assertEquals("$upcoming · 9:30 AM", search.find(user, "", SearchCategory.NEXT_VISIT)?.single()?.description)
                assertEquals(upcomingVisit.title, search.find(user, "9:30", SearchCategory.APPOINTMENTS)?.single()?.title)

                // The export preview and both writers use this exact row list.
                val rows = SafeExport.snapshot(db, ownerId)
                for ((title, restoredNote) in restored) {
                    val id = restoredNote.id.toString()
                    assertTrue(rows.contains(ExportRow("note", id, "title", title)))
                    val fields = rows.single { it.kind == "note" && it.id == id && it.field == "fields_json" }
                    assertEquals(restoredNote.fields.getValue(DATE), JSONObject(fields.value).getString(DATE))
                }
                val csv = SafeExport.csv(rows)
                assertTrue(csv.contains("Fictional past doctor") && csv.contains("Fictional upcoming doctor") && csv.contains("09:30"))
                SafeExport.pdf(context, Uri.fromFile(pdf), rows)
                assertEquals("%PDF".toByteArray().toList(), pdf.readBytes().take(4))

                val malformed = JSONObject(bytes.toString(Charsets.UTF_8))
                malformed.getJSONArray("notes").getJSONObject(0).put("fields", JSONObject().put(DATE, "invalid").toString())
                assertTrue(runCatching { maintenance.restore(ownerId, malformed.toString().toByteArray()) { true } }.isFailure)
                assertEquals(restored, healthStore.notes(user).associateBy { it.title })
                val legacy = JSONObject(bytes.toString(Charsets.UTF_8)).put("version", 2).put("notes", JSONArray())
                for (key in listOf("vitalReadings", "vitalLimits", "careRecords", "alerts")) legacy.remove(key)
                maintenance.restore(ownerId, legacy.toString().toByteArray()) { true }
                assertEquals(restored, healthStore.notes(user).associateBy { it.title })
                ownerId to healthStore
            }

            compose.setContent { NotesScreen(health, owner.toString(), "Demo", {}, appointmentsOnly = true) }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Visit date: $upcoming · 9:30 AM").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Visit date: $past").assertExists()
            compose.onAllNodesWithText("View / edit")[0].performScrollTo().performClick()
            compose.onNodeWithText("📅 $upcoming").performScrollTo().performClick()
            onView(isAssignableFrom(DatePicker::class.java)).inRoot(isDialog()).check { view, error ->
                if (error != null) throw error
                val picker = view as DatePicker
                assertEquals(upcoming, LocalDate.of(picker.year, picker.month + 1, picker.dayOfMonth))
            }
        } finally {
            db.close()
            pdf.delete()
        }
    }

    private companion object {
        const val DATE = "Appointment date (YYYY-MM-DD)"
        const val TIME = "Appointment time (HH:mm)"
    }
}
