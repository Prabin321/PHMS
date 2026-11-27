package com.phms.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.phms.app.data.*
import kotlinx.coroutines.launch
import java.time.*

@Composable
internal fun MedicationScreen(db: PhmsDatabase, userId: Long, current: () -> Boolean, onExit: () -> Unit) {
    BackHandler(onBack = onExit)
    val context = LocalContext.current
    val dao = db.careDao()
    val records by remember(userId) { dao.observe(userId, "medication") }.collectAsState(initial = emptyList())
    val types by remember(userId) { db.medicineTypeDao().observeAvailable(userId) }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var dosage by remember { mutableStateOf("") }
    var frequency by remember { mutableStateOf("Once") }
    var time by remember { mutableStateOf(LocalTime.now().plusMinutes(5).withSecond(0).withNano(0)) }
    var start by remember { mutableStateOf(LocalDate.now()) }
    var end by remember { mutableStateOf(LocalDate.now()) }
    var error by remember { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (!granted) error = "Notifications disabled. Enable them in Android settings before relying on reminders." }
    fun pickDate(date: LocalDate, update: (LocalDate) -> Unit) {
        DatePickerDialog(context, { _, y, m, d -> update(LocalDate.of(y, m + 1, d)) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onExit) { Text("‹ Dashboard") }
        Text("💊 Medication", style = MaterialTheme.typography.headlineMedium)
        Text("Record an existing prescribed schedule. Reminders may be delayed by Android.")
        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = { permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) { Text("Enable notifications") }
        Button(onClick = { adding = !adding }) { Text("Add medication record") }
        if (adding) {
            Text("Select a medicine type or enter its name")
            types.forEach { type -> TextButton(onClick = { name = type.name }) { Text(type.name) } }
            OutlinedTextField(name, { name = it }, label = { Text("Medicine name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(dosage, { dosage = it }, label = { Text("Prescribed dosage (as recorded)") }, modifier = Modifier.fillMaxWidth())
            Row { listOf("Once", "Daily").forEach { option -> FilterChip(selected = frequency == option, onClick = { frequency = option }, label = { Text(option) }) } }
            OutlinedButton(onClick = { TimePickerDialog(context, { _, h, m -> time = LocalTime.of(h, m) }, time.hour, time.minute, false).show() }) { Text("Reminder time: $time") }
            OutlinedButton(onClick = { pickDate(start) { start = it } }) { Text("Start date: $start") }
            OutlinedButton(onClick = { pickDate(end) { end = it } }) { Text("End date: $end") }
            Button(enabled = !saving, onClick = {
                val schedule = ReminderSchedule(dosage.trim(), frequency, time, start, end)
                if (name.isBlank() || dosage.isBlank() || end < start || schedule.first(System.currentTimeMillis()) == null) error = "Complete all fields and select a future reminder within the date range." else { error = ""; review = true }
            }) { Text("Review and save") }
        }
        if (review) AlertDialog(onDismissRequest = { review = false }, title = { Text("Review schedule") }, text = { Text("Clinical interaction checking is unavailable. This app does not verify prescription safety. Confirm the recorded schedule with your healthcare professional.") }, dismissButton = { TextButton(onClick = { review = false }) { Text("Cancel") } }, confirmButton = { TextButton(onClick = {
            review = false; saving = true
            scope.launch {
                try {
                    val schedule = ReminderSchedule(dosage.trim(), frequency, time, start, end)
                    val at = schedule.first(System.currentTimeMillis())
                    if (current() && at != null) {
                        val record = CareRecord(userId = userId, kind = "medication", title = name.trim(), details = schedule.encode(), status = "Recorded", created = at)
                        MedicationReminders.schedule(context, record.copy(id = dao.insert(record)))
                        adding = false; name = ""; dosage = ""; error = "Schedule saved"
                        if (Build.VERSION.SDK_INT >= 33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else error = "Select a future reminder."
                } finally { saving = false }
            }
        }) { Text("Verify record and save") } })
        if (error.isNotBlank()) Text(error)
        Text("📋 Medication schedule and history", style = MaterialTheme.typography.titleLarge)
        if (records.isEmpty()) Text("No medication records yet.")
        records.forEach { record -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp)) {
            Text(record.title, style = MaterialTheme.typography.titleMedium)
            val schedule = ReminderSchedule.decode(record.details)
            if (schedule == null) Text(record.details) else {
                Text("Recorded dosage: ${schedule.dosage} • ${schedule.frequency}")
                Text("Scheduled: ${Instant.ofEpochMilli(record.created).atZone(ZoneId.systemDefault()).toLocalDateTime()}")
            }
            Text(record.status.substringBefore(" @ "))
            record.status.substringAfterLast(" @ ").toLongOrNull()?.let { Text("Acknowledged: ${Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime()}") }
            if (record.status == "Recorded") Row {
                TextButton(onClick = { scope.launch { if (current()) MedicationReminders.finish(context, db, record, "Taken (self-reported)") } }) { Text("Record taken") }
                TextButton(onClick = { scope.launch { if (current()) MedicationReminders.finish(context, db, record, "Missed (self-reported)") } }) { Text("Record missed") }
            }
        } } }
    }
}
