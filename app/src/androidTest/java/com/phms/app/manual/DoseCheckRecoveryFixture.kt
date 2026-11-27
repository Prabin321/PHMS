package com.phms.app.manual

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phms.app.data.DoseCheck
import com.phms.app.data.MedicationRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.ReminderSchedule
import com.phms.app.data.UserRepository
import com.phms.app.data.scheduleAcknowledged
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
 * Manual on-device recovery check for durable dose-time interaction checks
 * (docs/verification/dose-check-recovery/). Run only via `adb shell am instrument` with
 * `-e phmsDoseCheck populate|check` on a clean install; excluded from Gradle runs. Demonstration data
 * (PHMS demo interactions v1) only; fictional account. Refuses to run over an existing phms.db.
 */
@ManualOnly
@RunWith(AndroidJUnit4::class)
class DoseCheckRecoveryFixture {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val mode: String? get() = InstrumentationRegistry.getArguments().getString("phmsDoseCheck")
    private val dir get() = File(context.filesDir, "dose-check").apply { mkdirs() }
    private val state get() = File(dir, "fixture.json")

    private fun describe(check: DoseCheck?): String = when (check) {
        null -> "none"
        DoseCheck.Pending -> "PENDING"
        is DoseCheck.Failed -> "FAILED attempts=${check.attempts}"
        is DoseCheck.Checked -> "CHECKED"
    }

    /** Two conflicting demo doses due in ~45 s, one already taken; no alarm is armed and the process then ends. */
    @Test
    fun populate() = runBlocking<Unit> {
        assumeTrue(mode == "populate")
        check(!context.getDatabasePath(PhmsDatabase.NAME).exists()) { "phms.db already exists; refusing to touch it" }
        val database = PhmsDatabase.get(context)
        val owner = (UserRepository(database.userDao()).register(
            RegistrationInput("Dose", "Check", "DoseCheck01", "dose.check@example.test", "US", "+1",
                "202-555-0101", "Health1!", "What is your birth city?", "Test city")
        ) as RegistrationResult.Success).accountId
        val session = SessionManager().also { it.login(owner) }
        val repository = MedicationRepository(database, checkNotNull(SessionBinding.of(session, owner)))
        val dueAt = System.currentTimeMillis() + 45_000
        val local = Instant.ofEpochMilli(dueAt).atZone(ZoneId.systemDefault())
        val schedule = ReminderSchedule("1 tablet", "Once", local.toLocalTime(), local.toLocalDate(), local.toLocalDate())
        val warfarin = repository.scheduleAcknowledged("Warfarin", schedule, dueAt)
        val aspirin = repository.scheduleAcknowledged("Aspirin", schedule, dueAt) // Demo pair pdi-1.
        repository.markTaken(aspirin.id, System.currentTimeMillis()) // Taken before its dose time.
        session.logout()
        state.writeText(JSONObject().put("warfarin", warfarin.id).put("aspirin", aspirin.id).toString())
        val db = PhmsDatabase.get(context)
        File(dir, "evidence-1-populate.json").writeText(JSONObject()
            .put("warfarinCheck", describe(ReminderSchedule.decode(db.careDao().byId(warfarin.id)!!.details)!!.doseCheck))
            .put("aspirinCheck", describe(ReminderSchedule.decode(db.careDao().byId(aspirin.id)!!.details)!!.doseCheck))
            .put("aspirinStatus", db.careDao().byId(aspirin.id)!!.status)
            .put("doseTimeConflictAlerts", db.monitoringDao().alerts(owner).count { it.eventKey.startsWith("v1:conflict:dose:") })
            .put("alarmsArmed", "none (simulated process death)").toString(2))
    }

    @Test
    fun check() = runBlocking<Unit> {
        assumeTrue(mode == "check")
        val label = InstrumentationRegistry.getArguments().getString("label") ?: "check"
        val ids = JSONObject(state.readText())
        val db = PhmsDatabase.get(context)
        val warfarin = db.careDao().byId(ids.getLong("warfarin"))!!
        val aspirin = db.careDao().byId(ids.getLong("aspirin"))!!
        val alerts = db.monitoringDao().alerts(warfarin.userId)
        File(dir, "evidence-$label.json").writeText(JSONObject()
            .put("warfarinCheck", describe(ReminderSchedule.decode(warfarin.details)!!.doseCheck))
            .put("aspirinCheck", describe(ReminderSchedule.decode(aspirin.details)!!.doseCheck))
            .put("aspirinStatus", aspirin.status)
            .put("schedulingConflictAlerts", alerts.count { it.eventKey.startsWith("v1:conflict:schedule:") })
            .put("doseTimeConflictAlerts", alerts.count { it.eventKey.startsWith("v1:conflict:dose:") })
            .toString(2))
    }
}
