package com.phms.app.features

import android.app.DatePickerDialog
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
import java.time.LocalDate

@Composable
internal fun NotesScreen(store: HealthStore, userId: String, author: String, onExit: () -> Unit, appointmentsOnly: Boolean = false) {
    var notes by remember { mutableStateOf<List<HealthNote>>(emptyList()) }
    var editor by remember { mutableStateOf<HealthNote?>(null) }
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
            NoteEditor(draft, task.busy, cancel = { editor = null }, appointmentsOnly = appointmentsOnly) { saved ->
                task.run({
                    store.saveNote(userId, saved)
                    store.notes(userId)
                }) {
                    notes = it
                    editor = null
                }
            }
        } else {
            Button(onClick = { editor = HealthNote(author = author, type = if (appointmentsOnly) NoteType.APPOINTMENT else NoteType.GENERAL) }, enabled = !task.busy && author.isNotBlank()) { Text(if (appointmentsOnly) "Add appointment" else "Add note") }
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
                    Text("Visit date: $date", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                    Text(if (runCatching { LocalDate.parse(date) }.getOrNull()?.isBefore(LocalDate.now()) == true) "Past visit" else "Upcoming or today")
                } else {
                    Text("${note.type.label} · Priority ${note.priority} · #${note.id}")
                }
                Text("Saved by ${note.author} · ${note.day}")
                if (note.message.isNotBlank()) Text(note.message)
                if (note.favorite) Text("Favorite recipe")
                Row {
                    TextButton(onClick = { editor = note }, enabled = !task.busy) { Text("View / edit") }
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
    note: HealthNote, busy: Boolean, cancel: () -> Unit, appointmentsOnly: Boolean = false, save: (HealthNote) -> Unit
) {
    var type by remember(note) { mutableStateOf(note.type) }
    var priority by remember(note) { mutableStateOf(note.priority) }
    var title by remember(note) { mutableStateOf(note.title) }
    var message by remember(note) { mutableStateOf(note.message) }
    var details by remember(note) { mutableStateOf(note.fields) }
    var favorite by remember(note) { mutableStateOf(note.favorite) }
    var error by remember(note) { mutableStateOf("") }
    val context = LocalContext.current

    Text(if (appointmentsOnly) (if (note.id == 0L) "New appointment" else "Edit appointment") else (if (note.id == 0L) "New note" else "Note #${note.id}"))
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
                OutlinedButton(
                    onClick = {
                        val initial = selected ?: LocalDate.now()
                        DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                details = details + (label to LocalDate.of(year, month + 1, day).toString())
                                error = ""
                            },
                            initial.year,
                            initial.monthValue - 1,
                            initial.dayOfMonth
                        ).show()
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
    }
    if (type == NoteType.RECIPE) {
        androidx.compose.material3.FilterChip(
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
            }.isFailure -> "Enter a valid appointment date in YYYY-MM-DD format."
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
