package com.phms.app.manual

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.MedicationReminders
import com.phms.app.data.MedicationRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.scheduleAcknowledged
import com.phms.app.data.UserRepository
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionManager
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Manual medication scheduling-recovery check on a device (docs/verification/medication-reminder-recovery/).
 * Run only through `adb shell am instrument` with `-e phmsMedicationRecovery populate|check` on a clean
 * install; excluded from Gradle runs. It refuses to run over an existing phms.db.
 */
@ManualOnly
@RunWith(AndroidJUnit4::class)
class MedicationRecoveryFixture {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val mode: String? get() = InstrumentationRegistry.getArguments().getString("phmsMedicationRecovery")
    private val dir get() = File(context.filesDir, "medication-recovery").apply { mkdirs() }
    private val state get() = File(dir, "fixture.json")

    /** A dose committed through the production repository, then the process ends before any alarm is armed. */
    @Test
    fun populate() = runBlocking<Unit> {
        assumeTrue(mode == "populate")
        check(!context.getDatabasePath(PhmsDatabase.NAME).exists()) { "phms.db already exists; refusing to touch it" }
        val database = PhmsDatabase.get(context)
        val owner = (UserRepository(database.userDao()).register(
            RegistrationInput("Dose", "Recovery", "DoseRecov01", "dose.recovery@example.test", "US", "+1",
                "202-555-0101", "Health1!", "What is your birth city?", "Test city")
        ) as RegistrationResult.Success).accountId
        val session = SessionManager().also { it.login(owner) }
        val dueAt = System.currentTimeMillis() + 90_000
        val local = Instant.ofEpochMilli(dueAt).atZone(ZoneId.systemDefault())
        val schedule = ReminderSchedule("1 tablet", "Once", local.toLocalTime().withSecond(0).withNano(0), local.toLocalDate(), local.toLocalDate())
        val at = schedule.at(local.toLocalDate())
        val dose = MedicationRepository(database, checkNotNull(SessionBinding.of(session, owner))).scheduleAcknowledged("Fixture medicine", schedule, maxOf(at, System.currentTimeMillis() + 30_000))
        session.logout()
        // Deliberately no alarm: this is the gap between the commit and AlarmManager.
        state.writeText(JSONObject().put("doseId", dose.id).toString())
        File(dir, "evidence-1-populate.json").writeText(JSONObject().put("dose", "RECORDED, committed without an alarm").toString(2))
    }

    @Test
    fun check() = runBlocking<Unit> {
        assumeTrue(mode == "check")
        val label = InstrumentationRegistry.getArguments().getString("label") ?: "check"
        val id = JSONObject(state.readText()).getLong("doseId")
        val record = PhmsDatabase.get(context).careDao().byId(id)
        val schedule = record?.let { ReminderSchedule.decode(it.details) }
        File(dir, "evidence-$label.json").writeText(JSONObject()
            .put("doseStatus", record?.status ?: "missing")
            .put("acceptedReminders", schedule?.remindersSent ?: -1)
            .put("reservationOpen", schedule?.reservation != null)
            .put("reminderNotificationShown", id in MedicationReminders.notifier(context).activeDoseIds())
            .toString(2))
    }
}
