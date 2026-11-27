package com.phms.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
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

@Composable
internal fun CommunicationScreen(db: PhmsDatabase, userId: Long, current: () -> Boolean, onExit: () -> Unit) {
    BackHandler(onBack = onExit)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val doctors by remember(userId) { db.doctorDao().observeForUser(userId) }.collectAsState(initial = emptyList())
    val records by remember(userId) { db.careDao().observe(userId, "communication") }.collectAsState(initial = emptyList())
    var subject by remember { mutableStateOf("") }; var body by remember { mutableStateOf("") }; var feedback by remember { mutableStateOf("") }
    fun launch(intent: Intent, recipient: String? = null) { if (!current()) return; try { context.startActivity(intent); feedback = "Opened external app; delivery is not confirmed."; if (recipient != null) scope.launch { if (current()) db.careDao().insert(CareRecord(userId = userId, kind = "outgoing", title = recipient + ": " + subject, details = body, status = "Composer opened")) } } catch (e: android.content.ActivityNotFoundException) { feedback = "No compatible app installed." } }
    val outgoing by remember(userId) { db.careDao().observe(userId, "outgoing") }.collectAsState(initial = emptyList())
    val alerts by remember(userId) { db.monitoringDao().observeAlerts(userId) }.collectAsState(initial = emptyList())
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onExit) { Text("‹ Dashboard") }
        Text("💬 Communication", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(subject, { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it }, label = { Text("Message / reply text") }, modifier = Modifier.fillMaxWidth())
        if (doctors.isEmpty()) Text("Add a doctor using Doctors in the dashboard.")
        doctors.forEach { doctor -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp)) {
            Text("🩺 ${doctor.name}", style = MaterialTheme.typography.titleMedium)
            doctor.email?.let { email -> Text(email); Button(onClick = { if (android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) launch(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(email))).putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body), doctor.name) else feedback = "Invalid contact, please retry" }, enabled = subject.isNotBlank() && body.isNotBlank()) { Text("✉ Email") } }
            doctor.phone?.let { phone -> Text(phone); Row { TextButton(onClick = { launch(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone))).putExtra("sms_body", body)) }, enabled = body.isNotBlank()) { Text("Text message") }; TextButton(onClick = { launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phone)))) }) { Text("Call") } } }
            TextButton(onClick = { scope.launch { if (current()) { db.careDao().insert(CareRecord(userId = userId, kind = "communication", title = doctor.name + ": " + subject, details = body, status = "Unread")); feedback = "Reply recorded" } } }, enabled = body.isNotBlank()) { Text("Record reply manually") }
        } } }
        if (feedback.isNotBlank()) Text(feedback)
        Text("Monitoring alert forwarding", style = MaterialTheme.typography.titleLarge)
        Text("Choose a saved doctor to open a composer. Delivery is not automatic or confirmed.")
        if (alerts.isEmpty()) Text("No monitoring alerts")
        alerts.forEach { alert ->
            Text("PHMS alert ${alert.id}")
            doctors.forEach { doctor ->
                doctor.email?.let { email -> TextButton(onClick = { if (android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) launch(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(email))).putExtra(Intent.EXTRA_SUBJECT, "PHMS alert").putExtra(Intent.EXTRA_TEXT, "Please contact me regarding a PHMS alert.")) else feedback = "Invalid contact, please retry" }) { Text("Email ${doctor.name}") } }
                doctor.phone?.let { phone -> TextButton(onClick = { launch(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone))).putExtra("sms_body", "Please contact me regarding a PHMS alert.")) }) { Text("Text ${doctor.name}") } }
            }
        }
        Text("Outgoing message history", style = MaterialTheme.typography.titleLarge)
        outgoing.forEach { Text(it.title); Text(it.details); Text(it.status); HorizontalDivider() }
        Text("Recorded replies", style = MaterialTheme.typography.titleLarge)
        records.forEach { record ->
            Text(record.title); Text(record.details); Text(record.status)
            if (record.status != "Read") TextButton(onClick = { scope.launch { if (current()) db.careDao().read(record.id, userId) } }) { Text("Mark read") }
            HorizontalDivider()
        }
    }
}
