package com.phms.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.phms.app.data.CareRecord
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationRepository
import com.phms.app.data.ReminderSchedule
import com.phms.app.monitoring.MonitoringWork
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val MEDICATION_SESSION_ENDED = "Your session ended. Please sign in again."
internal const val MEDICATION_SAVE_FAILED = "Could not save. Please try again."
internal const val MEDICATION_UPDATE_FAILED = "Could not update this dose. Please try again."
internal const val MEDICATION_ALREADY_FINISHED = "This dose was already recorded."
internal const val MEDICATION_SAVED = "Schedule saved"
/** The dose is saved (Room is authoritative); only its alarm failed, and PHMS re-arms it automatically. */
internal const val MEDICATION_SAVED_REMINDER_PENDING =
    "Schedule saved. Its reminder could not be set right now; PHMS will set it automatically. Do not add it again."
internal const val MEDICATION_RECORDED_REMINDER_PENDING =
    "Dose recorded. The next reminder could not be set right now; PHMS will set it automatically."

/**
 * Medication (Mark's MED-001/003/004/005 screen) on the session contract: records come only from
 * `SessionDisplay.displayed()` of the session-bound [MedicationRepository]; after logout, expiry, an
 * account switch or a new login, only the session-ended panel is shown. Every action re-authorizes
 * in the repository, and a failure is shown (never reported as success).
 */
@Composable
internal fun MedicationScreen(
    repository: MedicationRepository,
    onExit: () -> Unit,
    nowMillis: () -> Long = System::currentTimeMillis,
    reminders: () -> ReminderControls = { ReminderControls.NONE }
) {
    val doses = remember(repository) { repository.newDosesDisplay() }
    val types = remember(repository) { repository.newTypesDisplay() }
    LaunchedEffect(doses) { doses.collectFrom(repository.observeDoses()) }
    LaunchedEffect(types) { types.collectFrom(repository.observeMedicineTypes()) }
    doses.state.collectAsState(initial = null).value // Recompose only; render displayed().
    types.state.collectAsState(initial = null).value

    if (!repository.isSessionCurrent()) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Medication", style = MaterialTheme.typography.headlineMedium)
            Text(MEDICATION_SESSION_ENDED, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onExit) { Text("Exit screen") }
        }
        return
    }

    BackHandler(onBack = onExit)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var dosage by remember { mutableStateOf("") }
    var frequency by remember { mutableStateOf("Once") }
    var time by remember { mutableStateOf(LocalTime.now().plusMinutes(5).withSecond(0).withNano(0)) }
    var start by remember { mutableStateOf(LocalDate.now()) }
    var end by remember { mutableStateOf(LocalDate.now()) }
    var message by remember { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) message = "Notifications disabled. Enable them in Android settings before relying on reminders."
    }

    fun failure(error: Throwable, fallback: String): String = when (error) {
        is CancellationException -> throw error
        is IllegalStateException -> MEDICATION_SESSION_ENDED
        else -> fallback
    }

    fun pickDate(date: LocalDate, update: (LocalDate) -> Unit) {
        DatePickerDialog(context, { _, y, m, d -> update(LocalDate.of(y, m + 1, d)) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }

    fun finish(record: CareRecord, taken: Boolean) {
        scope.launch {
            message = try {
                val result = if (taken) repository.markTaken(record.id, nowMillis()) else repository.markMissed(record.id, nowMillis())
                when (result) {
                    is MedicationDoses.Finish.Done -> {
                        if (!taken) MonitoringWork.wakeQuietly(context) // The committed missed-dose alert.
                        try {
                            reminders().afterFinish(record.id, result.next)
                            ""
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            MEDICATION_RECORDED_REMINDER_PENDING // Committed; the successor is re-armed from Room later.
                        }
                    }
                    MedicationDoses.Finish.AlreadyFinished -> MEDICATION_ALREADY_FINISHED
                    MedicationDoses.Finish.NotFound -> MEDICATION_UPDATE_FAILED
                }
            } catch (error: Exception) {
                failure(error, MEDICATION_UPDATE_FAILED)
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onExit) { Text("‹ Dashboard") }
        Text("💊 Medication", style = MaterialTheme.typography.headlineMedium)
        Text("Record an existing prescribed schedule. Reminders may be delayed by Android.")
        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = { permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) { Text("Enable notifications") }
        Button(onClick = { adding = !adding }) { Text("Add medication record") }
        if (adding) {
            Text("Select a medicine type or enter its name")
            types.displayed().forEach { type -> TextButton(onClick = { name = type.name }) { Text(type.name) } }
            OutlinedTextField(name, { name = it }, label = { Text("Medicine name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(dosage, { dosage = it }, label = { Text("Prescribed dosage (as recorded)") }, modifier = Modifier.fillMaxWidth())
            Row { listOf("Once", "Daily").forEach { option -> FilterChip(selected = frequency == option, onClick = { frequency = option }, label = { Text(option) }) } }
            OutlinedButton(onClick = { TimePickerDialog(context, { _, h, m -> time = LocalTime.of(h, m) }, time.hour, time.minute, false).show() }) { Text("Reminder time: $time") }
            OutlinedButton(onClick = { pickDate(start) { start = it } }) { Text("Start date: $start") }
            OutlinedButton(onClick = { pickDate(end) { end = it } }) { Text("End date: $end") }
            Button(enabled = !saving, onClick = {
                val schedule = ReminderSchedule(dosage.trim(), frequency, time, start, end)
                if (name.isBlank() || dosage.isBlank() || end < start || schedule.first(nowMillis()) == null) {
                    message = "Complete all fields and select a future reminder within the date range."
                } else {
                    message = ""; review = true
                }
            }) { Text("Review and save") }
        }
        if (review) AlertDialog(
            onDismissRequest = { review = false },
            title = { Text("Review schedule") },
            text = { Text("Clinical interaction checking is unavailable. This app does not verify prescription safety. Confirm the recorded schedule with your healthcare professional.") },
            dismissButton = { TextButton(onClick = { review = false }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = {
                review = false; saving = true
                scope.launch {
                    message = try {
                        val schedule = ReminderSchedule(dosage.trim(), frequency, time, start, end)
                        val at = schedule.first(nowMillis())
                        if (at == null) "Select a future reminder." else {
                            val saved = repository.addDose(name, schedule, at) // Committed: from here on, never "could not save".
                            adding = false; name = ""; dosage = ""
                            val armed = try {
                                reminders().scheduled(saved)
                                true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false // Recovered by the re-arm at app start and in the periodic worker.
                            }
                            if (Build.VERSION.SDK_INT >= 33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            if (armed) MEDICATION_SAVED else MEDICATION_SAVED_REMINDER_PENDING
                        }
                    } catch (error: Exception) {
                        failure(error, MEDICATION_SAVE_FAILED)
                    } finally {
                        saving = false
                    }
                }
            }) { Text("Verify record and save") } }
        )
        if (message.isNotBlank()) Text(message)
        Text("📋 Medication schedule and history", style = MaterialTheme.typography.titleLarge)
        val shown = doses.displayed()
        if (shown.isEmpty()) Text("No medication records yet.")
        shown.forEach { record -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp)) {
            Text(record.title, style = MaterialTheme.typography.titleMedium)
            val schedule = ReminderSchedule.decode(record.details)
            if (schedule == null) Text(record.details) else {
                Text("Recorded dosage: ${schedule.dosage} • ${schedule.frequency}")
                Text("Scheduled: ${Instant.ofEpochMilli(record.created).atZone(ZoneId.systemDefault()).toLocalDateTime()}")
            }
            Text(record.status.substringBefore(" @ "))
            record.status.substringAfterLast(" @ ", "").toLongOrNull()?.let { Text("Acknowledged: ${Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime()}") }
            if (record.status == MedicationDoses.RECORDED) Row {
                TextButton(onClick = { finish(record, taken = true) }) { Text("Record taken") }
                TextButton(onClick = { finish(record, taken = false) }) { Text("Record missed") }
            }
        } } }
    }
}

/** Alarm and notification side effects of the screen, after a committed change (no-ops in tests). */
internal interface ReminderControls {
    fun scheduled(dose: CareRecord)
    fun afterFinish(doseId: Long, next: CareRecord?)

    companion object {
        val NONE = object : ReminderControls {
            override fun scheduled(dose: CareRecord) = Unit
            override fun afterFinish(doseId: Long, next: CareRecord?) = Unit
        }

        fun android(context: android.content.Context): ReminderControls = object : ReminderControls {
            private val alarms = MedicationReminders.alarms(context)
            private val notifier = MedicationReminders.notifier(context)
            override fun scheduled(dose: CareRecord) = alarms.schedule(dose.id, dose.created)
            override fun afterFinish(doseId: Long, next: CareRecord?) {
                notifier.cancel(doseId)
                next?.let { alarms.schedule(it.id, it.created) }
            }
        }
    }
}
