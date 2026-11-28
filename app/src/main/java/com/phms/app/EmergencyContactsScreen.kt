package com.phms.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.phms.app.data.DesigneeEntry
import com.phms.app.data.DesigneeErrors
import com.phms.app.data.DesigneeInput
import com.phms.app.data.DesigneeRecords
import com.phms.app.data.DesigneeRepository
import com.phms.app.data.StoredDesignee
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val EMERGENCY_CONTACTS_TITLE = "Emergency Contacts"
internal const val EMERGENCY_CONTACTS_EMPTY = "No emergency contacts yet."
internal const val EMERGENCY_CONTACTS_NOTE =
    "Saving a contact does not send anything. PHMS does not yet offer alerts to emergency contacts, and it never sends messages on its own."
internal const val CONSENT_NOTE =
    "Only check a box if this person has told you they agree. PHMS records your confirmation; it does not verify the agreement."
internal const val SMS_CONSENT_LABEL = "This person agreed to receive PHMS alerts by text message"
internal const val EMAIL_CONSENT_LABEL = "This person agreed to receive PHMS alerts by email"
internal const val CONTACT_SESSION_ENDED = "Your session ended. Please sign in again."
internal const val CONTACT_DUPLICATE = "Another emergency contact already has this phone number or email address. Edit or delete that contact instead."
internal const val CONTACT_CHANGED = "This contact changed or was removed. Review the list and try again."
internal const val CONTACT_TOO_MANY = "You can save up to 20 emergency contacts."

/**
 * Emergency Contacts (Designee Delivery Stage 2): list, add, edit, revoke and delete the signed-in
 * owner's designees, with per-channel consent the owner must confirm. Nothing here sends or opens
 * anything, and doctors are never designees. Data is shown only while the login it was read for is
 * current (SessionDisplay); after logout or an account switch nothing of it is rendered.
 */
@Composable
internal fun EmergencyContactsScreen(repository: DesigneeRepository, onExit: () -> Unit) {
    val display = remember(repository) { repository.newDisplay() }
    LaunchedEffect(display) { display.collectFrom(repository.observeContacts()) }
    display.state.collectAsState(initial = null).value // Recompose only.

    if (!repository.isSessionCurrent()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp)
                .phmsContentPanel().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(EMERGENCY_CONTACTS_TITLE, style = MaterialTheme.typography.headlineMedium)
            Text(CONTACT_SESSION_ENDED, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onExit) { Text("Exit screen") }
        }
        return
    }

    var editing by remember { mutableStateOf<Editing?>(null) }
    var feedback by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    val scope = rememberCoroutineScope()

    fun run(action: suspend () -> String) {
        scope.launch {
            feedback = try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                CONTACT_SESSION_ENDED
            } catch (_: Exception) {
                "Could not save. Please try again."
            }
        }
    }

    BackHandler(onBack = { if (editing != null) editing = null else onExit() })
    val contacts = display.displayed()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp, vertical = 16.dp)
        .phmsContentPanel().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onExit) { Text("‹ Dashboard") }
        Text(EMERGENCY_CONTACTS_TITLE, style = MaterialTheme.typography.headlineMedium)
        Text(EMERGENCY_CONTACTS_NOTE, style = MaterialTheme.typography.bodyMedium)
        if (feedback.isNotEmpty()) Text(feedback, color = MaterialTheme.colorScheme.primary)

        val form = editing
        if (form != null) {
            ContactForm(
                initial = form.contact,
                onCancel = { editing = null },
                onSubmit = { input, report ->
                    run {
                        val result = if (form.contact == null) repository.add(input) else repository.edit(form.contact.id, form.contact.revision, input)
                        when (result) {
                            is DesigneeRepository.Result.Saved -> { editing = null; "Contact saved." }
                            is DesigneeRepository.Result.Invalid -> { report(result.errors); "Check the highlighted fields." }
                            DesigneeRepository.Result.Duplicate -> CONTACT_DUPLICATE
                            DesigneeRepository.Result.TooMany -> CONTACT_TOO_MANY
                            DesigneeRepository.Result.Changed, DesigneeRepository.Result.NotFound -> { editing = null; CONTACT_CHANGED }
                        }
                    }
                }
            )
        } else {
            Button(onClick = { feedback = ""; editing = Editing(null) }) { Text("Add emergency contact") }
            if (contacts.isEmpty()) Text(EMERGENCY_CONTACTS_EMPTY)
            for (entry in contacts) {
                when (entry) {
                    is DesigneeEntry.Valid -> ContactCard(
                        entry.contact,
                        onEdit = { feedback = ""; editing = Editing(entry.contact) },
                        onRevoke = { confirm = Confirm.Revoke(entry.contact) },
                        onDelete = { confirm = Confirm.Delete(entry.id) }
                    )
                    is DesigneeEntry.Unreadable -> Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("A saved contact could not be read and is never used for alerts.")
                            TextButton(onClick = { confirm = Confirm.Delete(entry.id) }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }

    when (val pending = confirm) {
        is Confirm.Revoke -> AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Revoke this contact?") },
            text = { Text("Text message and email alerts will no longer be offered for this contact, including alerts not yet handed off. You can allow them again later by editing the contact.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    run {
                        when (repository.revoke(pending.contact.id, pending.contact.revision)) {
                            is DesigneeRepository.Result.Saved -> "Contact revoked."
                            else -> CONTACT_CHANGED
                        }
                    }
                }) { Text("Revoke") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
        is Confirm.Delete -> AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete this contact?") },
            text = { Text("The contact is removed from PHMS. Alerts not yet handed off to it will not be offered.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    run { if (repository.delete(pending.id)) "Contact deleted." else CONTACT_CHANGED }
                }) { Text("Delete contact") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
        null -> Unit
    }
}

private data class Editing(val contact: StoredDesignee?)

private sealed interface Confirm {
    data class Revoke(val contact: StoredDesignee) : Confirm
    data class Delete(val id: Long) : Confirm
}

@Composable
private fun ContactCard(contact: StoredDesignee, onEdit: () -> Unit, onRevoke: () -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(contact.name, style = MaterialTheme.typography.titleMedium)
            contact.phoneE164?.let { Text("Phone: $it") }
            contact.email?.let { Text("Email: $it") }
            if (contact.revoked) Text("Revoked: no alerts are offered to this contact", color = MaterialTheme.colorScheme.error)
            Text("Text messages: " + channelStatus(contact.phoneE164 != null, contact.smsAllowed, "phone number"))
            Text("Email: " + channelStatus(contact.email != null, contact.emailAllowed, "email address"))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onEdit) { Text("Edit") }
                if (!contact.revoked) TextButton(onClick = onRevoke) { Text("Revoke") }
                TextButton(onClick = onDelete) { Text("Delete") }
            }
        }
    }
}

private fun channelStatus(hasDestination: Boolean, allowed: Boolean, missing: String) = when {
    !hasDestination -> "no $missing"
    allowed -> "agreed (confirmed by you)"
    else -> "not allowed"
}

@Composable
private fun ContactForm(initial: StoredDesignee?, onCancel: () -> Unit, onSubmit: (DesigneeInput, (DesigneeErrors) -> Unit) -> Unit) {
    val locale = Locale.getDefault()
    val countries = remember(locale) { loadPhoneCountries(locale) }
    val initialPhone = initial?.phoneE164?.let(DesigneeRecords::phoneFields)
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var phoneRegion by rememberSaveable {
        mutableStateOf(initialPhone?.first?.takeIf { region -> countries.any { it.region == region } } ?: defaultPhoneRegion(countries, locale))
    }
    var phone by rememberSaveable { mutableStateOf(initialPhone?.second ?: "") }
    var email by rememberSaveable { mutableStateOf(initial?.email ?: "") }
    var sms by rememberSaveable { mutableStateOf(initial?.smsAllowed ?: false) }
    var mail by rememberSaveable { mutableStateOf(initial?.emailAllowed ?: false) }
    var errors by remember { mutableStateOf(DesigneeErrors()) }
    val selectedCountry = countries.first { it.region == phoneRegion }
    val phoneTarget = remember { FormFieldTarget() }

    Text(if (initial == null) "Add emergency contact" else "Edit emergency contact", style = MaterialTheme.typography.titleLarge)
    if (initial?.revoked == true) Text("This contact is revoked. Check a box below to allow alerts again; that needs this person's agreement again.")
    OutlinedTextField(
        value = name, onValueChange = { name = it }, label = { Text("Contact name *") },
        modifier = Modifier.fillMaxWidth().requiredField(), singleLine = true,
        isError = errors.name != null, supportingText = errors.name?.let { { Text(it) } }
    )
    Text("Enter at least one contact method.")
    errors.contact?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    InternationalPhoneField(
        label = "Phone", selected = selectedCountry, countries = countries, onSelect = { phoneRegion = it.region },
        value = phone, onValueChange = { phone = it }, target = phoneTarget, required = false, enabled = true, error = errors.phone
    )
    OutlinedTextField(
        value = email, onValueChange = { email = it }, label = { Text("Email") },
        modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        isError = errors.email != null, supportingText = errors.email?.let { { Text(it) } }
    )
    Text(CONSENT_NOTE, style = MaterialTheme.typography.bodySmall)
    ConsentBox(SMS_CONSENT_LABEL, sms, errors.smsConsent) { sms = it }
    ConsentBox(EMAIL_CONSENT_LABEL, mail, errors.emailConsent) { mail = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            errors = DesigneeErrors()
            onSubmit(DesigneeInput(name, phone, phoneRegion, email, sms, mail)) { errors = it }
        }) { Text("Save contact") }
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
private fun ConsentBox(label: String, checked: Boolean, error: String?, onChange: (Boolean) -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = checked, onCheckedChange = null)
            Text(label, Modifier.padding(start = 8.dp))
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
