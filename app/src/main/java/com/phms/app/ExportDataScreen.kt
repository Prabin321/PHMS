package com.phms.app

import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.phms.app.data.PhmsDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// DM-006: intentionally whitelist exportable fields; never serialize a UserEntity.
internal data class ExportRow(val kind: String, val id: String, val field: String, val value: String)

internal object SafeExport {
    // Spreadsheet programs may interpret user text beginning with =, +, -, @,
    // or control whitespace as a formula. Prefix those cells with an apostrophe.
    private fun safeCsvCell(value: String): String {
        val first = value.firstOrNull()
        return if (first in listOf('=', '+', '-', '@', '\t', '\r', '\n')) "'$value" else value
    }

    fun csv(rows: List<ExportRow>): String = buildString {
        append("record_type,record_id,field,value\r\n")
        for (row in rows) {
            append(listOf(row.kind, row.id, row.field, row.value).joinToString(",") { field ->
                "\"" + safeCsvCell(field).replace("\"", "\"\"") + "\""
            })
            append("\r\n")
        }
    }

    suspend fun snapshot(db: PhmsDatabase, userId: Long): List<ExportRow> = db.withTransaction {
        val user = db.userDao().findById(userId) ?: error("Account no longer exists")
        val doctors = db.doctorDao().listForUser(userId)
        val medicineTypes = db.medicineTypeDao().listOwned(userId)
        val healthDao = db.healthRecordsDao()
        val foods = healthDao.foods(userId)
        val plans = healthDao.plans(userId)
        val weights = healthDao.weights(userId)
        val notes = healthDao.notes(userId)
        // Export all account-owned health, medication, alert and communication records,
        // not just the original Diet/Notes subset. Table names are fixed (never user input).
        // Alert delivery rows have no owner column; filter through their parent alert.
        val extraTables = listOf(
            Triple("vital_signs", "vital_sign", "SELECT * FROM vital_signs WHERE userId = ?"),
            Triple("vital_limits", "vital_limit", "SELECT * FROM vital_limits WHERE userId = ?"),
            Triple("care_records", "care_record", "SELECT * FROM care_records WHERE userId = ?"),
            Triple("alerts", "monitoring_alert", "SELECT * FROM alerts WHERE userId = ?"),
            Triple("alert_deliveries", "alert_delivery",
                "SELECT d.* FROM alert_deliveries d JOIN alerts a ON a.id = d.alertId WHERE a.userId = ?")
        )
        val expandedRows = buildList {
            extraTables.forEach { (_, recordKind, sql) ->
                db.openHelper.readableDatabase.query(SimpleSQLiteQuery(sql, arrayOf<Any>(userId))).use { cursor ->
                    val columns = cursor.columnNames
                    val idColumn = cursor.getColumnIndex("id")
                    while (cursor.moveToNext()) {
                        val recordId = if (idColumn >= 0) cursor.getLong(idColumn).toString() else ""
                        for (i in columns.indices) {
                            val field = columns[i]
                            if (field == "userId") continue
                            val value = when (cursor.getType(i)) {
                                android.database.Cursor.FIELD_TYPE_NULL -> ""
                                android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i).toString()
                                android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i).toString()
                                android.database.Cursor.FIELD_TYPE_STRING -> cursor.getString(i).orEmpty()
                                else -> "[binary data omitted]"
                            }
                            add(ExportRow(recordKind, recordId, field, value))
                        }
                    }
                }
            }
        }
        buildList {
            add(ExportRow("account", userId.toString(), "first_name", user.firstName))
            add(ExportRow("account", userId.toString(), "last_name", user.lastName))
            add(ExportRow("account", userId.toString(), "user_id", user.loginId))
            add(ExportRow("account", userId.toString(), "email", user.email))
            add(ExportRow("account", userId.toString(), "phone", user.phoneText))
            doctors.forEach { doctor ->
                val id = doctor.id.toString()
                add(ExportRow("doctor", id, "name", doctor.name))
                add(ExportRow("doctor", id, "specialty", doctor.specialty.orEmpty()))
                add(ExportRow("doctor", id, "phone", doctor.phone.orEmpty()))
                add(ExportRow("doctor", id, "phone_region", doctor.phoneRegion.orEmpty()))
                add(ExportRow("doctor", id, "email", doctor.email.orEmpty()))
            }
            medicineTypes.forEach { type ->
                add(ExportRow("medicine_type", type.id.toString(), "name", type.name))
            }
            foods.forEach { food ->
                val id = food.id.toString()
                add(ExportRow("food", id, "day", food.day))
                add(ExportRow("food", id, "name", food.name))
                add(ExportRow("food", id, "calories", food.calories.toString()))
                add(ExportRow("food", id, "diet_type", food.dietType))
            }
            plans.forEach { plan ->
                val id = plan.day
                add(ExportRow("daily_plan", id, "name", plan.name))
                add(ExportRow("daily_plan", id, "target", plan.target?.toString().orEmpty()))
                add(ExportRow("daily_plan", id, "adjustment", plan.adjustment.toString()))
                add(ExportRow("daily_plan", id, "burned", plan.burned.toString()))
            }
            weights.forEach { weight ->
                add(ExportRow("weight", weight.day, "kilograms", weight.kilograms.toString()))
            }
            addAll(expandedRows)
            notes.forEach { note ->
                val id = note.id.toString()
                add(ExportRow("note", id, "type", note.type))
                add(ExportRow("note", id, "title", note.title))
                add(ExportRow("note", id, "message", note.message))
                add(ExportRow("note", id, "priority", note.priority.toString()))
                add(ExportRow("note", id, "author", note.author))
                add(ExportRow("note", id, "day", note.day))
                healthDao.details(note.id)?.let { detail ->
                    add(ExportRow("note", id, "fields_json", detail.fields))
                    add(ExportRow("note", id, "favorite", detail.favorite.toString()))
                }
            }
        }
    }

    fun pdf(context: Context, uri: Uri, rows: List<ExportRow>) {
        val document = PdfDocument()
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = android.graphics.Color.BLACK }
            val width = 595
            val height = 842
            var pageNo = 0
            var page: PdfDocument.Page? = null
            var y = 0f
            fun nextPage() {
                page?.let(document::finishPage)
                pageNo++
                page = document.startPage(PdfDocument.PageInfo.Builder(width, height, pageNo).create())
                y = 48f
                page!!.canvas.drawText("PHMS - Personal Data Export", 40f, y, paint)
                y += 30f
            }
            nextPage()
            if (rows.isEmpty()) {
                page!!.canvas.drawText("No records available", 40f, y, paint)
            } else for (row in rows) {
                val line = "${row.kind} #${row.id} / ${row.field}: ${row.value}"
                // Wrap by measured rendered width, not by number of characters.
                val pieces = mutableListOf<String>()
                var remaining = line.replace("\n", " ").replace("\r", " ")
                while (remaining.isNotEmpty()) {
                    val count = paint.breakText(remaining, true, width - 80f, null).coerceAtLeast(1)
                    pieces.add(remaining.take(count))
                    remaining = remaining.drop(count)
                }
                for (piece in pieces) {
                    if (y >= height - 45f) nextPage()
                    page!!.canvas.drawText(piece, 40f, y, paint)
                    y += 18f
                }
            }
            page?.let(document::finishPage)
            context.contentResolver.openOutputStream(uri, "w")?.use(document::writeTo)
                ?: error("Could not open destination")
        } finally {
            document.close()
        }
    }
}

@Composable
internal fun ExportDataScreen(
    userId: Long,
    isStillSignedIn: () -> Boolean,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var desiredFormat by remember { mutableStateOf("csv") }
    var savedFile by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    var previewRows by remember { mutableStateOf<List<ExportRow>>(emptyList()) }
    var showingPreview by remember { mutableStateOf(false) }

    fun save(uri: Uri?) {
        if (uri == null) {
            message = "Export canceled. No records changed."
            return
        }
        if (!isStillSignedIn()) {
            message = "Session ended; sign in to export."
            return
        }
        savedFile = null
        previewRows = emptyList()
        val exportFormat = desiredFormat
        working = true
        scope.launch {
            try {
                val exported = withContext(Dispatchers.IO) {
                    val rows = SafeExport.snapshot(PhmsDatabase.get(context), userId)
                    if (!isStillSignedIn()) error("Session changed")
                    if (exportFormat == "csv") {
                        context.contentResolver.openOutputStream(uri, "w")?.use {
                            it.write(SafeExport.csv(rows).toByteArray(Charsets.UTF_8))
                        } ?: error("Could not open destination")
                    } else {
                        SafeExport.pdf(context, uri, rows)
                    }
                    rows
                }
                previewRows = exported
                savedFile = uri to exportFormat
                message = "Export saved successfully."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Export failed. Please try again."
            } finally {
                working = false
            }
        }
    }

    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv"), ::save)
    val pdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf"), ::save)
    BackHandler(enabled = !working) { onExit() }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Export Data", style = MaterialTheme.typography.headlineMedium)
        Text("Files are saved through Android. Opening CSV or PDF files in another app requires a compatible viewer; use Preview or Share if no viewer is installed.", style = MaterialTheme.typography.bodySmall)
        Text(
            "Export includes account contact information, doctors, appointments, medicine types, Diet, Weight, Notes, vital signs, medication history, communication, and monitoring alerts. " +
                "Credentials, password hashes, security answers, and encryption keys are excluded."
        )
        Button(
            enabled = !working, modifier = Modifier.fillMaxWidth(),
            onClick = { desiredFormat = "csv"; csvLauncher.launch("phms-export.csv") }
        ) { Text("Save CSV") }
        Button(
            enabled = !working, modifier = Modifier.fillMaxWidth(),
            onClick = { desiredFormat = "pdf"; pdfLauncher.launch("phms-export.pdf") }
        ) { Text("Save PDF") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (showingPreview && isStillSignedIn()) {
            AlertDialog(
                onDismissRequest = { showingPreview = false },
                title = { Text("Export data preview") },
                text = {
                    Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("This previews the data used to create your saved CSV/PDF file.")
                        previewRows.take(150).forEach { row ->
                            Text("${row.kind} #${row.id} · ${row.field}: ${row.value}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (previewRows.size > 150) Text("Showing 150 of ${previewRows.size} fields. The saved export includes all fields.")
                    }
                },
                confirmButton = { TextButton(onClick = { showingPreview = false }) { Text("Close") } }
            )
        }
        savedFile?.let { (uri, format) ->
            Button(
                enabled = !working && isStillSignedIn(), modifier = Modifier.fillMaxWidth(),
                onClick = { showingPreview = true }
            ) { Text("Preview exported data in PHMS") }
            Button(
                enabled = !working && isStillSignedIn(),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val open = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, if (format == "csv") "text/csv" else "application/pdf")
                        clipData = ClipData.newUri(context.contentResolver, "PHMS export", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        context.startActivity(open)
                    } catch (_: android.content.ActivityNotFoundException) {
                        message = "No compatible viewer installed. Use Share saved export."
                    } catch (_: SecurityException) {
                        message = "The viewer could not access the file. Try Share saved export."
                    }
                }
            ) { Text("Open saved export") }
            Button(
                enabled = !working && isStillSignedIn(),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = if (format == "csv") "text/csv" else "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(context.contentResolver, "PHMS export", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share PHMS export"))
                }
            ) { Text("Share saved export") }
        }
        TextButton(onClick = onExit, enabled = !working) { Text("Exit screen") }
    }
}
