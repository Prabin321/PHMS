package com.phms.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import com.phms.app.data.StoredDesignee
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import com.phms.app.data.CommunicationRepository
import com.phms.app.data.DoctorEntity
import com.phms.app.monitoring.AlertPresentation
import com.phms.app.monitoring.AlertRecord
import com.phms.app.session.SessionBinding
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val COMMUNICATION_SESSION_ENDED = "Your session ended. Please sign in again."
internal const val COMPOSER_HANDOFF_NOTE = "Opened external app; delivery is not confirmed."
internal const val COMPOSER_HISTORY_FAILED = "Opened external app; delivery is not confirmed. This hand-off could not be added to the history."
internal const val ALERT_FORWARDING_NOTE =
    "Choose a saved doctor to open a composer. Nothing is sent automatically, delivery is not confirmed, and doctors are not designated emergency contacts."

/**
 * Communication (Mark's screen) on the session contract. It only opens the device's own e-mail,
 * SMS or phone app (a hand-off): PHMS never sends a message and cannot confirm delivery, so opening
 * a composer is recorded only as "Composer opened (not confirmed sent)". Alert forwarding lists
 * only validated alerts of this account, by their generic title (no database ids).
 */
@Composable
internal fun CommunicationScreen(
    repository: CommunicationRepository,
    onExit: () -> Unit,
    zone: ZoneId = ZoneId.systemDefault(),
    postSimulatedReplyNotification: (Context, Long, SessionBinding) -> Boolean = DoctorReplyNotification::post
) {
    val doctors = remember(repository) { repository.newDisplay(emptyList<DoctorEntity>()) }
    val replies = remember(repository) { repository.newDisplay(emptyList<CareRecord>()) }
    val outgoing = remember(repository) { repository.newDisplay(emptyList<CareRecord>()) }
    val alerts = remember(repository) { repository.newDisplay(emptyList<AlertRecord>()) }
    val contacts = remember(repository) { repository.newDisplay(emptyList<StoredDesignee>()) }
    LaunchedEffect(contacts) { contacts.collectFrom(repository.observeEmergencyContacts()) }
    LaunchedEffect(doctors) { doctors.collectFrom(repository.observeDoctors()) }
    LaunchedEffect(replies) { replies.collectFrom(repository.observeReplies()) }
    LaunchedEffect(outgoing) { outgoing.collectFrom(repository.observeOutgoing()) }
    LaunchedEffect(alerts) { alerts.collectFrom(repository.observeAlerts()) }
    listOf(doctors.state, replies.state, outgoing.state, alerts.state, contacts.state).forEach { it.collectAsState(initial = null).value } // Recompose only.

    if (!repository.isSessionCurrent()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp)
                .phmsContentPanel().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PhmsPageHeading("Communication")
            Text(COMMUNICATION_SESSION_ENDED, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onExit) { Text("Exit screen") }
        }
        return
    }

    BackHandler(onBack = onExit)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var subject by remember(repository) { mutableStateOf("") }
    var body by remember(repository) { mutableStateOf("") }
    var feedback by remember(repository) { mutableStateOf("") }
    var openedReply by remember(repository) { mutableStateOf<CareRecord?>(null) }

    var savingSimulation by remember(repository) { mutableStateOf(false) }
    var simulationFeedback by remember(repository) { mutableStateOf("") }
    var notificationUnavailable by remember(repository) { mutableStateOf(false) }

    fun simulateReply(doctor: DoctorEntity) {
        if (savingSimulation || !repository.isSessionCurrent()) return
        savingSimulation = true
        simulationFeedback = ""
        notificationUnavailable = false
        scope.launch {
            try {
                val posted = repository.simulateReply(doctor.name) { id, session ->
                    postSimulatedReplyNotification(context, id, session)
                }
                notificationUnavailable = !posted
                simulationFeedback = if (posted) "Simulated reply saved in Communication."
                    else "Simulated reply saved. Android notifications are unavailable. Open it under Recorded replies."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                simulationFeedback = if (repository.isSessionCurrent()) "Could not save simulated reply. Please try again."
                    else COMMUNICATION_SESSION_ENDED
            } finally {
                savingSimulation = false
            }
        }
    }

    fun record(write: suspend () -> Unit, done: String) {
        scope.launch {
            feedback = try {
                write(); done
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                COMMUNICATION_SESSION_ENDED
            } catch (_: Exception) {
                "Could not save. Please try again."
            }
        }
    }

    /**
     * Opens [intent] (a hand-off to another app) and, for [historyTitle], records that hand-off,
     * never a sent message. The history write starts before this screen can be left and finishes
     * even if it is (NonCancellable), and a failed write is reported rather than hidden.
     */
    fun launch(intent: Intent, historyTitle: String? = null, historyBody: String = body) {
        if (!repository.isSessionCurrent()) { feedback = COMMUNICATION_SESSION_ENDED; return }
        try {
            context.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            feedback = "No compatible app installed."
            return
        }
        feedback = COMPOSER_HANDOFF_NOTE
        if (historyTitle != null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = withContext(NonCancellable) {
                    try {
                        repository.recordComposerOpened(historyTitle, historyBody); true
                    } catch (_: Exception) {
                        false
                    }
                }
                if (!saved) feedback = COMPOSER_HISTORY_FAILED
            }
        }
    }

    fun contactAction(contact: StoredDesignee, sms: Boolean) {
        scope.launch {
            try {
                val current = repository.currentEmergencyContact(contact.id, contact.revision)
                val phone = current?.phoneE164
                if (current == null || phone == null) { feedback = "Contact changed. Please retry."; return@launch }
                if (sms) launch(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone)))
                    .putExtra("sms_body", body), "Text to ${current.name}")
                else launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phone))))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = "Could not open contact. Please retry." }
        }
    }

    val validEmail = { email: String -> android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp, vertical = 16.dp)
        .phmsContentPanel().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onExit) { Text("‹ Dashboard") }
        PhmsPageHeading("Communication")
        Text("Compose message", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(subject, { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it }, label = { Text("Message / reply text") }, modifier = Modifier.fillMaxWidth())
        HorizontalDivider()
        Text("Doctors", style = MaterialTheme.typography.titleLarge)
        val shownDoctors = doctors.displayed()
        if (shownDoctors.isEmpty()) Text("Add a doctor using Doctors in the dashboard.")
        shownDoctors.forEach { doctor -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp)) {
            Text("🩺 ${doctor.name}", style = MaterialTheme.typography.titleMedium)
            doctor.email?.let { email ->
                Text(email)
                Button(onClick = {
                    if (validEmail(email)) {
                        launch(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(email))).putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body),
                            "E-mail to ${doctor.name}: $subject")
                    } else feedback = "Invalid contact, please retry"
                }, enabled = subject.isNotBlank() && body.isNotBlank()) { Text("✉ Email") }
            }
            doctor.phone?.let { phone ->
                Text(phone)
                Row {
                    TextButton(onClick = { launch(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone))).putExtra("sms_body", body), "Text to ${doctor.name}") }, enabled = body.isNotBlank()) { Text("Text message") }
                    TextButton(onClick = { launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phone)))) }) { Text("Call") }
                }
            }
            TextButton(onClick = { record({ repository.recordReply(doctor.name + ": " + subject, body) }, "Reply recorded") }, enabled = body.isNotBlank()) { Text("Record reply manually") }
            TextButton(onClick = { simulateReply(doctor) }, enabled = !savingSimulation) {
                Text("Simulate incoming doctor reply")
            }
            Text("Demo only. No external inbox is connected.", style = MaterialTheme.typography.bodySmall)
        } } }
        HorizontalDivider()
        Text("Emergency contacts", style = MaterialTheme.typography.titleLarge)
        val shownContacts = contacts.displayed()
        if (shownContacts.isEmpty()) Text("No active emergency contacts. Add one from the dashboard.")
        shownContacts.forEach { contact -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp)) {
            Text(contact.name, style = MaterialTheme.typography.titleMedium)
            contact.phoneE164?.let { phone ->
                Text(phone)
                Row {
                    TextButton(onClick = { contactAction(contact, true) }, enabled = body.isNotBlank()) { Text("Text message") }
                    TextButton(onClick = { contactAction(contact, false) }) { Text("Call") }
                }
            }
        } } }
        if (feedback.isNotBlank()) Text(feedback)
        HorizontalDivider()
        Text("Monitoring alert forwarding", style = MaterialTheme.typography.titleLarge)
        Text(ALERT_FORWARDING_NOTE, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val shownAlerts = alerts.displayed()
        if (shownAlerts.isEmpty()) Text("No monitoring alerts")
        val forwardText = "Please contact me regarding a PHMS alert."
        shownAlerts.forEach { alert ->
            val item = AlertPresentation.item(alert, zone)
            Text("${item.title} (${item.timeText})")
            shownDoctors.forEach { doctor ->
                doctor.email?.let { email -> TextButton(onClick = {
                    if (validEmail(email)) launch(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(email))).putExtra(Intent.EXTRA_SUBJECT, "PHMS alert").putExtra(Intent.EXTRA_TEXT, forwardText))
                    else feedback = "Invalid contact, please retry"
                }) { Text("Email ${doctor.name}") } }
                doctor.phone?.let { phone -> TextButton(onClick = {
                    launch(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone))).putExtra("sms_body", forwardText))
                }) { Text("Text ${doctor.name}") } }
            }
        }
        HorizontalDivider()
        Text("Outgoing message history", style = MaterialTheme.typography.titleLarge)
        outgoing.displayed().forEach { Text(it.title); Text(it.details); Text(it.status); HorizontalDivider() }
        HorizontalDivider()
        Text("Recorded replies", style = MaterialTheme.typography.titleLarge)
        if (simulationFeedback.isNotBlank()) Text(simulationFeedback)
        if (notificationUnavailable) {
            TextButton(onClick = {
                if (repository.isSessionCurrent()) {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        simulationFeedback = "Simulated reply saved. Open Android Settings to manage PHMS notifications."
                    }
                }
            }) { Text("Open notification settings") }
        }
        replies.displayed().forEach { reply ->
            Text(reply.title); Text(reply.status)
            TextButton(onClick = {
                scope.launch {
                    try {
                        if (repository.markReplyRead(reply.id)) {
                            DoctorReplyNotification.dismiss(reply.id)
                            if (repository.isSessionCurrent()) openedReply = reply
                        } else feedback = "Reply unavailable."
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { feedback = "Could not open reply." }
                }
            }) { Text("Open reply") }
            HorizontalDivider()
        }
    }
    openedReply?.let { reply ->
        AlertDialog(onDismissRequest = { openedReply = null }, title = { Text(reply.title) },
            text = { Text(reply.details) }, confirmButton = { TextButton(onClick = { openedReply = null }) { Text("Close") } })
    }
}
