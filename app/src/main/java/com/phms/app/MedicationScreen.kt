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
import androidx.compose.material3.FilterChipDefaults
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
import com.phms.app.data.InteractionPolicy
import com.phms.app.data.InteractionReview
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.InteractionCheck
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
internal const val INTERACTION_REVIEW_TITLE = "Interaction check (demonstration only)"
internal const val INTERACTION_SOURCE_NOTE =
    "Source: ${DemoInteractionSource.DISPLAY_NAME}. ${DemoInteractionSource.DISCLOSURE} Confirm your medicines with your healthcare professional."
internal const val INTERACTION_NONE_LISTED =
    "No interaction is listed in the demonstration data for this medicine and your other active medicines. This does not mean the combination is safe."
internal const val INTERACTION_NOTHING_TO_COMPARE = "You have no other active medicines to compare."
internal const val INTERACTION_UNKNOWN = "Not in the demonstration data, so interactions with these could not be checked:"
internal const val INTERACTION_UNAVAILABLE =
    "The interaction check could not be completed, so this schedule cannot be saved right now. Anything listed above is only part of the check."
internal const val INTERACTION_VERIFY_MEANING =
    "Verify only acknowledges this PHMS demonstration warning. It is not medical clearance and does not mean the medicines are safe together."
internal const val INTERACTION_REVIEW_CHANGED = "Your active medicines changed. Please review the interaction check again."
internal const val INTERACTION_ALERT_SENT = "A demonstration conflict alert was added to Alerts."
internal const val VERIFY_AND_SAVE = "Verify and save"
internal const val SAVE_SCHEDULE = "Save schedule"
internal const val CHECK_AGAIN = "Check again"
internal const val INTERACTION_NOT_CHECKED = "Could not be checked right now:"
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
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp)
                .phmsContentPanel().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PhmsPageHeading("Medication")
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
    // The interaction review shown before saving (MED-002); rendered only while the session is current.
    var review by remember { mutableStateOf<InteractionReview?>(null) }
    var reviewNote by remember { mutableStateOf<String?>(null) }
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

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp, vertical = 16.dp)
        .phmsContentPanel().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onExit) { Text("‹ Dashboard") }
        PhmsPageHeading("Medication")
        Text("Record an existing prescribed schedule.", style = MaterialTheme.typography.bodyMedium)
        Text("Android may delay reminders when battery optimization or notification settings restrict delivery.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = { permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) { Text("Enable notifications") }
        Button(onClick = { adding = !adding }) { Text("Add medication record") }
        if (adding) {
            Text("Select a medicine type or enter its name")
            types.displayed().forEach { type -> TextButton(onClick = { name = type.name }) { Text(type.name) } }
            OutlinedTextField(name, { name = it }, label = { Text("Medicine name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(dosage, { dosage = it }, label = { Text("Prescribed dosage (as recorded)") }, modifier = Modifier.fillMaxWidth())
            Row { listOf("Once", "Daily").forEach { option -> FilterChip(
                selected = frequency == option,
                onClick = { frequency = option },
                label = { Text(option) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            ) } }
            OutlinedButton(onClick = { TimePickerDialog(context, { _, h, m -> time = LocalTime.of(h, m) }, time.hour, time.minute, false).show() }) { Text("Reminder time: $time") }
            OutlinedButton(onClick = { pickDate(start) { start = it } }) { Text("Start date: $start") }
            OutlinedButton(onClick = { pickDate(end) { end = it } }) { Text("End date: $end") }
            Button(enabled = !saving, onClick = {
                val schedule = ReminderSchedule(dosage.trim(), frequency, time, start, end)
                if (name.isBlank() || dosage.isBlank() || end < start || schedule.first(nowMillis()) == null) {
                    message = "Complete all fields and select a future reminder within the date range."
                } else {
                    message = ""
                    val proposed = name
                    scope.launch {
                        try {
                            reviewNote = null
                            review = repository.reviewInteractions(proposed)
                        } catch (error: Exception) {
                            message = failure(error, MEDICATION_SAVE_FAILED)
                        }
                    }
                }
            }) { Text("Review and save") }
        }
        review?.let { shown ->
            val decision = InteractionPolicy.decide(shown)
            AlertDialog(
                onDismissRequest = { review = null },
                title = { Text(INTERACTION_REVIEW_TITLE) },
                text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    reviewNote?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    InteractionReviewText(shown)
                } },
                dismissButton = { TextButton(onClick = { review = null }) { Text("Cancel") } }, // Cancel saves nothing.
                confirmButton = {
                    if (decision == InteractionPolicy.Decision.DO_NOT_SAVE) TextButton(onClick = {
                        // Incomplete check: no way to save; only a fresh review.
                        val proposed = name
                        review = null
                        scope.launch {
                            try {
                                reviewNote = null
                                review = repository.reviewInteractions(proposed)
                            } catch (error: Exception) {
                                message = failure(error, MEDICATION_SAVE_FAILED)
                            }
                        }
                    }) { Text(CHECK_AGAIN) }
                    if (decision != InteractionPolicy.Decision.DO_NOT_SAVE) TextButton(onClick = {
                        review = null; saving = true
                        scope.launch {
                            message = try {
                                val schedule = ReminderSchedule(dosage.trim(), frequency, time, start, end)
                                val at = schedule.first(nowMillis())
                                if (at == null) "Select a future reminder." else {
                                    when (val result = repository.scheduleDose(name, schedule, at, shown,
                                        acknowledged = decision == InteractionPolicy.Decision.SAVE_AFTER_ACKNOWLEDGMENT, nowMillis = nowMillis())) {
                                        is MedicationRepository.ScheduleResult.Scheduled -> {
                                            // Committed: from here on, never "could not save".
                                            adding = false; name = ""; dosage = ""
                                            if (result.conflictAlerts > 0) MonitoringWork.wakeQuietly(context)
                                            val armed = try {
                                                reminders().scheduled(result.dose)
                                                true
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                false // Recovered by the re-arm at app start and in the periodic worker.
                                            }
                                            if (Build.VERSION.SDK_INT >= 33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                            (if (armed) MEDICATION_SAVED else MEDICATION_SAVED_REMINDER_PENDING) +
                                                if (result.conflictAlerts > 0) " $INTERACTION_ALERT_SENT" else ""
                                        }
                                        is MedicationRepository.ScheduleResult.InteractionsChanged -> {
                                            reviewNote = INTERACTION_REVIEW_CHANGED; review = result.current; ""
                                        }
                                        is MedicationRepository.ScheduleResult.NeedsAcknowledgment -> { review = result.review; "" }
                                        is MedicationRepository.ScheduleResult.CheckUnavailable -> INTERACTION_UNAVAILABLE
                                    }
                                }
                            } catch (error: Exception) {
                                failure(error, MEDICATION_SAVE_FAILED)
                            } finally {
                                saving = false
                            }
                        }
                    }) { Text(if (decision == InteractionPolicy.Decision.SAVE) SAVE_SCHEDULE else VERIFY_AND_SAVE) }
                }
            )
        }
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
            if (schedule?.isFinalOccurrence(record.created) == true &&
                record.status.startsWith(MedicationDoses.TAKEN_SELF_REPORTED)) {
                Text("Prescription complete", color = MaterialTheme.colorScheme.primary)
            }
            Text(record.status.substringBefore(" @ "))
            record.status.substringAfterLast(" @ ", "").toLongOrNull()?.let { Text("Acknowledged: ${Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime()}") }
            if (record.status == MedicationDoses.RECORDED) Row {
                TextButton(onClick = { finish(record, taken = true) }) { Text("Record taken") }
                TextButton(onClick = { finish(record, taken = false) }) { Text("Record missed") }
            }
            if (record.status == MedicationDoses.PAUSED_AFTER_RESTORE) {
                TextButton(onClick = {
                    scope.launch {
                        message = try {
                            when (val result = repository.resumeRestoredDose(record.id, nowMillis())) {
                                is MedicationRepository.ResumeResult.Resumed -> {
                                    try {
                                        reminders().scheduled(result.dose)
                                        "Schedule resumed."
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        MEDICATION_SAVED_REMINDER_PENDING
                                    }
                                }
                                is MedicationRepository.ResumeResult.Blocked -> when (result.reason) {
                                    MedicationRepository.ResumeBlocked.NO_FUTURE_DOSE -> "No future dose can be resumed. Review the prescription and record a new schedule if needed."
                                    MedicationRepository.ResumeBlocked.REVIEW_REQUIRED -> "This schedule stays paused because it requires a new interaction review. Use Record medication to review a new schedule."
                                    MedicationRepository.ResumeBlocked.NOT_PAUSED -> "This schedule is no longer paused."
                                }
                            }
                        } catch (error: Exception) {
                            failure(error, MEDICATION_UPDATE_FAILED)
                        }
                    }
                }) { Text("Resume reminders") }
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

/** The review's content, worded so nothing reads as a safety statement (provisional MED-002 policy). */
@Composable
private fun InteractionReviewText(review: InteractionReview) {
    val name = { id: Long -> review.names[id] ?: "another of your medicines" }
    Text(INTERACTION_SOURCE_NOTE, style = MaterialTheme.typography.bodySmall)
    for ((other, _, lifeThreatening) in review.listed) {
        Text("With ${name(other)}: listed as " + (if (lifeThreatening) "LIFE-THREATENING" else "a moderate interaction") +
            " in the demonstration data.", color = if (lifeThreatening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
    if (review.check.unknown.isNotEmpty()) Text("$INTERACTION_UNKNOWN ${review.check.unknown.joinToString { name(it.value) }}.")
    if (review.check.unavailable.isNotEmpty()) {
        Text("$INTERACTION_NOT_CHECKED ${review.check.unavailable.joinToString { name(it.value) }}.", color = MaterialTheme.colorScheme.error)
    }
    if (review.check.sameName.isNotEmpty()) Text("Same medicine name as another active schedule: ${review.check.sameName.joinToString { name(it.value) }}.")
    when (review.outcome) {
        InteractionCheck.Outcome.NONE_LISTED ->
            Text(if (review.check.notListed.isEmpty() && review.check.sameName.isEmpty()) INTERACTION_NOTHING_TO_COMPARE else INTERACTION_NONE_LISTED)
        InteractionCheck.Outcome.UNAVAILABLE -> Text(INTERACTION_UNAVAILABLE, color = MaterialTheme.colorScheme.error)
        else -> Text(INTERACTION_VERIFY_MEANING, style = MaterialTheme.typography.bodySmall)
    }
}
