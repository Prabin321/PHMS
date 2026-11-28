package com.phms.app.features

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.LocalContext
import java.util.Locale
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
internal fun NotesScreen(store: HealthStore, userId: String, author: String, onExit: () -> Unit, appointmentsOnly: Boolean = false) {
    var notes by remember { mutableStateOf<List<HealthNote>>(emptyList()) }
    var editor by remember { mutableStateOf<HealthNote?>(null) }
    var recordingPastVisit by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<HealthNote?>(null) }
    var query by remember { mutableStateOf("") }
    val task = rememberScreenTask()
    BackHandler(enabled = !task.busy) {
        if (editor != null) editor = null else onExit()
    }
    fun reload() = task.run({ store.notes(userId) }) { notes = it }
    LaunchedEffect(userId) { reload() }

    FeaturePage {
        Heading(if (appointmentsOnly) "Appointments" else "Notes")
        TextButton(
            onClick = { editor = null; deleting = null; onExit() },
            enabled = !task.busy
        ) { Text("Exit screen") }
        if (task.error.isNotEmpty()) {
            Text(task.error)
            TextButton(onClick = { reload() }, enabled = !task.busy) { Text("Reload notes") }
        }
        val draft = editor
        if (draft != null) {
            NoteEditor(draft, task.busy, cancel = { editor = null },
                appointmentsOnly = appointmentsOnly, pastVisit = recordingPastVisit) { saved ->
                task.run({
                    store.saveNote(userId, saved)
                    store.notes(userId)
                }) {
                    notes = it
                    editor = null
                }
            }
        } else {
            Button(onClick = {
                recordingPastVisit = false
                editor = HealthNote(author = author, type = if (appointmentsOnly) NoteType.APPOINTMENT else NoteType.GENERAL)
            }, enabled = !task.busy && author.isNotBlank()) { Text(if (appointmentsOnly) "Schedule appointment" else "Add note") }
            if (appointmentsOnly) {
                androidx.compose.material3.OutlinedButton(onClick = {
                    recordingPastVisit = true
                    editor = HealthNote(author = author, type = NoteType.APPOINTMENT)
                }, enabled = !task.busy && author.isNotBlank()) { Text("Record past doctor visit") }
            }
            Field(if (appointmentsOnly) "Find an appointment" else "Find a note or article", query) { query = it }
            val keyword = query.trim()
            val matches = notes.filter { note ->
                (!appointmentsOnly || note.type == NoteType.APPOINTMENT) &&
                listOf(note.title, note.message, note.type.label, note.author)
                    .plus(note.fields.values).any { it.contains(keyword, ignoreCase = true) }
            }
            if (!appointmentsOnly && keyword.isEmpty()) {
                Text("Recommended articles from your saved collection")
                Text("Shown by most recent written date; no external articles are fetched.")
                val articles = notes.filter { it.type == NoteType.ARTICLE }
                    .sortedByDescending { it.fields["Date written (YYYY-MM-DD)"] }
                    .take(3)
                if (articles.isEmpty()) Text("Save a health article to see it here.")
                articles.forEach { article ->
                    TextButton(onClick = { editor = article }, enabled = !task.busy) { Text(article.title) }
                }
                HorizontalDivider()
            }
            if (matches.isEmpty() && !task.busy) Text(if (keyword.isEmpty()) (if (appointmentsOnly) "No appointments saved." else "No notes saved.") else "No results found")
            matches.forEach { note ->
                Text(note.title)
                if (appointmentsOnly) {
                    val date = note.fields["Appointment date (YYYY-MM-DD)"].orEmpty()
                    val time = runCatching { LocalTime.parse(note.fields[APPOINTMENT_TIME_KEY].orEmpty()) }.getOrNull()
                    Text(
                        "Visit date: $date" + (time?.let { " · ${it.format(APPOINTMENT_TIME_DISPLAY)}" } ?: ""),
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium
                    )
                    val visitDate = runCatching { LocalDate.parse(date) }.getOrNull()
                    val visitStatus = when {
                        visitDate == null -> "Date unavailable"
                        visitDate.isBefore(LocalDate.now()) -> "Past visit"
                        visitDate.isAfter(LocalDate.now()) -> "Upcoming"
                        else -> "Today"
                    }
                    Text(visitStatus)
                } else {
                    Text("${note.type.label} · Priority ${note.priority} · #${note.id}")
                }
                Text("Saved by ${note.author} · ${note.day}")
                if (note.message.isNotBlank()) Text(note.message)
                if (note.favorite) Text("Favorite recipe")
                Row {
                    TextButton(onClick = {
                        recordingPastVisit = appointmentsOnly && runCatching {
                            LocalDate.parse(note.fields["Appointment date (YYYY-MM-DD)"].orEmpty())
                        }.getOrNull()?.isBefore(LocalDate.now()) == true
                        editor = note
                    }, enabled = !task.busy) { Text("View / edit") }
                    TextButton(onClick = { deleting = note }, enabled = !task.busy) { Text("Delete") }
                }
                HorizontalDivider()
            }
        }
    }

    deleting?.let { note ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete note?") },
            text = { Text(note.title) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    task.run({
                        store.deleteNote(userId, note.id)
                        store.notes(userId)
                    }) { notes = it }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun NoteEditor(
    note: HealthNote, busy: Boolean, cancel: () -> Unit,
    appointmentsOnly: Boolean = false, pastVisit: Boolean = false, save: (HealthNote) -> Unit
) {
    var type by remember(note) { mutableStateOf(note.type) }
    var priority by remember(note) { mutableStateOf(note.priority) }
    var title by remember(note) { mutableStateOf(note.title) }
    var message by remember(note) { mutableStateOf(note.message) }
    var details by remember(note) { mutableStateOf(note.fields) }
    var favorite by remember(note) { mutableStateOf(note.favorite) }
    var error by remember(note) { mutableStateOf("") }
    val context = LocalContext.current

    Text(if (appointmentsOnly) (if (note.id == 0L) (if (pastVisit) "Record past doctor visit" else "Schedule appointment") else "Edit appointment") else (if (note.id == 0L) "New note" else "Note #${note.id}"))
    if (!appointmentsOnly) Choice("Type", type, NoteType.entries, { it.label }) {
        if (type != it) {
            details = emptyMap()
            favorite = false
            type = it
        }
    }
    if (!appointmentsOnly) Choice("Priority", priority, (1..5).toList(), { it.toString() }) { priority = it }

    Field(type.fields.first(), title) { title = it }
    if (type == NoteType.GENERAL) {
        Field("Message", message, multiline = true) { message = it }
    } else {
        type.fields.drop(1).forEach { label ->
            if (type == NoteType.APPOINTMENT && label == "Appointment date (YYYY-MM-DD)") {
                val selected = runCatching { LocalDate.parse(details[label]) }.getOrNull()
                Text(if (pastVisit) "Select a date before today" else "Select today or a future date")
                OutlinedButton(
                    onClick = {
                        val today = LocalDate.now()
                        val initial = selected?.takeIf {
                            if (pastVisit) it.isBefore(today) else !it.isBefore(today)
                        } ?: if (pastVisit) today.minusDays(1) else today
                        val picker = DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                val picked = LocalDate.of(year, month + 1, day)
                                if ((pastVisit && picked.isBefore(LocalDate.now())) ||
                                    (!pastVisit && !picked.isBefore(LocalDate.now()))) {
                                    details = details + (label to picked.toString())
                                    error = ""
                                } else {
                                    error = if (pastVisit) "Choose a date before today." else "Past dates cannot be scheduled."
                                }
                            },
                            initial.year,
                            initial.monthValue - 1,
                            initial.dayOfMonth
                        )
                        val limit = java.util.Calendar.getInstance().apply {
                            val date = if (pastVisit) today.minusDays(1) else today
                            set(date.year, date.monthValue - 1, date.dayOfMonth,
                                if (pastVisit) 23 else 0, if (pastVisit) 59 else 0)
                            set(java.util.Calendar.SECOND, if (pastVisit) 59 else 0)
                            set(java.util.Calendar.MILLISECOND, if (pastVisit) 999 else 0)
                        }.timeInMillis
                        if (pastVisit) picker.datePicker.maxDate = limit
                        else picker.datePicker.minDate = limit
                        picker.show()
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("📅 " + (selected?.toString() ?: "Select appointment date"))
                }
            } else {
                Field(label, details[label].orEmpty(), label in listOf("Ingredients", "Steps", "Description")) {
                    details = details + (label to it)
                }
            }
        }
        if (type == NoteType.APPOINTMENT) {
            val storedTime = runCatching { LocalTime.parse(details[APPOINTMENT_TIME_KEY].orEmpty()) }.getOrNull()
            Text(if (pastVisit) "Visit time (optional)" else "Appointment time" +
                if (note.id != 0L) " (optional for existing records)" else "")
            OutlinedButton(
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val initialTime = storedTime ?: LocalTime.of(9, 0)
                    TimePickerDialog(
                        context,
                        { _, hour, minute ->
                            details = details + (APPOINTMENT_TIME_KEY to LocalTime.of(hour, minute).toString())
                            error = ""
                        },
                        initialTime.hour,
                        initialTime.minute,
                        false
                    ).show()
                }
            ) { Text("Time: " + (storedTime?.format(APPOINTMENT_TIME_DISPLAY) ?: "Tap to choose time")) }
            if (storedTime != null) {
                TextButton(enabled = !busy, onClick = { details = details - APPOINTMENT_TIME_KEY }) {
                    Text("Clear time")
                }
            }
        }
    }
    if (type == NoteType.RECIPE) {
        androidx.compose.material3.FilterChip(
            colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                selectedContainerColor = androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = androidx.compose.material3.MaterialTheme.colorScheme.onPrimaryContainer
            ),
            selected = favorite, onClick = { favorite = !favorite }, label = { Text("Favorite") }
        )
    }
    if (error.isNotEmpty()) Text(error)
    FormButtons("Submit", busy, {
        val values = details.mapValues { it.value.trim() }
        error = when {
            title.isBlank() || (type == NoteType.GENERAL && message.isBlank()) -> "Enter a title and the required note information."
            type != NoteType.GENERAL && type.fields.drop(1).any { values[it].isNullOrBlank() } -> "Complete each field."
            type in listOf(NoteType.RECIPE, NoteType.DIET) && (values["Calories"]?.toIntOrNull() ?: -1) < 0 -> "Enter a whole number of calories."
            type == NoteType.RECIPE && (values["Cook time (minutes)"]?.toIntOrNull() ?: -1) < 0 -> "Enter a valid cook time."
            type == NoteType.RECIPE && (values["Rating (1–5)"]?.toIntOrNull() ?: 0) !in 1..5 -> "Enter a rating from 1 to 5."
            type == NoteType.APPOINTMENT && runCatching {
                LocalDate.parse(values["Appointment date (YYYY-MM-DD)"].orEmpty())
            }.isFailure -> "Choose a valid appointment date."
            type == NoteType.APPOINTMENT && !pastVisit && note.id == 0L &&
                values[APPOINTMENT_TIME_KEY].isNullOrBlank() -> "Choose an appointment time."
            type == NoteType.APPOINTMENT && !values[APPOINTMENT_TIME_KEY].isNullOrBlank() &&
                runCatching { LocalTime.parse(values[APPOINTMENT_TIME_KEY]) }.isFailure ->
                "Choose a valid appointment time."
            type == NoteType.APPOINTMENT && runCatching {
                LocalDate.parse(values["Appointment date (YYYY-MM-DD)"].orEmpty())
            }.getOrNull()?.let {
                if (pastVisit) !it.isBefore(LocalDate.now()) else it.isBefore(LocalDate.now())
            } == true -> if (pastVisit) "Past visits must be dated before today." else "Past dates cannot be scheduled."
            type == NoteType.APPOINTMENT && !pastVisit && !values[APPOINTMENT_TIME_KEY].isNullOrBlank() &&
                runCatching {
                    val date = LocalDate.parse(values["Appointment date (YYYY-MM-DD)"].orEmpty())
                    val time = LocalTime.parse(values[APPOINTMENT_TIME_KEY])
                    date.atTime(time).isBefore(java.time.LocalDateTime.now())
                }.getOrDefault(false) -> "Choose a future appointment date and time."
            type == NoteType.ARTICLE && runCatching {
                LocalDate.parse(values.getValue("Date written (YYYY-MM-DD)"))
            }.getOrNull()?.toString()?.length != 10 -> "Enter a valid article date in YYYY-MM-DD format."
            else -> ""
        }
        if (error.isEmpty()) {
            save(note.copy(
                type = type, title = title.trim(), priority = priority,
                message = if (type == NoteType.GENERAL) message.trim() else "",
                fields = if (type == NoteType.GENERAL) emptyMap() else values,
                favorite = type == NoteType.RECIPE && favorite
            ))
        }
    }, cancel)
}

/** Saved as an optional detail, preserving date-only appointments and backups. */
private const val APPOINTMENT_TIME_KEY = "Appointment time (HH:mm)"
private val APPOINTMENT_TIME_DISPLAY: DateTimeFormatter =
    DateTimeFormatter.ofPattern("h:mm a", Locale.US)
