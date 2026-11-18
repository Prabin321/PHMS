package com.phms.app

import android.database.sqlite.SQLiteException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.phms.app.data.DoctorRepository
import com.phms.app.data.DoctorValidation
import com.phms.app.data.phoneForDisplay
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
internal fun DoctorsScreen(repository: DoctorRepository, onExit: () -> Unit) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val doctorsFlow = remember(repository) { repository.observeDoctors() }
    val doctors by doctorsFlow.collectAsState(initial = null)
    val back = {
        if (!saving) {
            if (adding) adding = false else onExit()
        }
    }
    BackHandler(onBack = back)
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Data Maintenance", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (adding) {
            AddDoctorForm(repository, saving, onSaving = { saving = it }, onExit = back, onSaved = { adding = false })
        } else {
            Text("Doctors", style = MaterialTheme.typography.headlineMedium)
            Button(onClick = { adding = true }) { Text("Add doctor") }
            doctors?.let { records ->
                if (records.isEmpty()) Text("No doctors saved yet.")
                records.forEach { doctor ->
                    HorizontalDivider()
                    Text(doctor.name, style = MaterialTheme.typography.titleMedium)
                    doctor.phoneForDisplay()?.let { Text(it) }
                    doctor.email?.let { Text(it) }
                }
            }
            TextButton(onClick = onExit) { Text("Back to Dashboard") }
        }
    }
}

@Composable
private fun AddDoctorForm(
    repository: DoctorRepository,
    saving: Boolean,
    onSaving: (Boolean) -> Unit,
    onExit: () -> Unit,
    onSaved: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    val locale = Locale.getDefault()
    val countries = remember(locale) { loadPhoneCountries(locale) }
    var phoneRegion by rememberSaveable { mutableStateOf(defaultPhoneRegion(countries, locale)) }
    val selectedCountry = countries.first { it.region == phoneRegion }
    var submitted by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val nameTarget = remember { FormFieldTarget() }
    val phoneTarget = remember { FormFieldTarget() }
    val emailTarget = remember { FormFieldTarget() }
    val scope = rememberCoroutineScope()
    val nameError = DoctorValidation.nameError(name)
    val contactError = DoctorValidation.contactError(phone, email)
    val emailError = DoctorValidation.emailError(email)
    val phoneError = remember(phone, phoneRegion) {
        if (phone.isBlank()) null else phoneNumberError(phone, phoneRegion)
    }
    val phoneLabel = if (email.isNotBlank() && emailError == null) "Phone (optional)" else "Phone"
    val emailLabel = if (phone.isNotBlank() && phoneError == null) "Email (optional)" else "Email"

    Text("Add doctor", style = MaterialTheme.typography.headlineMedium)
    RequiredFieldsNote()
    Text("Enter at least one contact method.")
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        label = { Text("Doctor name *") },
        modifier = nameTarget.modifier().fillMaxWidth().requiredField(),
        enabled = !saving,
        singleLine = true,
        isError = submitted && nameError != null,
        supportingText = nameError?.takeIf { submitted }?.let { message -> { Text(message) } },
        shape = MaterialTheme.shapes.medium
    )
    InternationalPhoneField(
        label = phoneLabel,
        selected = selectedCountry,
        countries = countries,
        onSelect = { phoneRegion = it.region },
        value = phone,
        onValueChange = { phone = it },
        target = phoneTarget,
        required = false,
        enabled = !saving,
        error = phoneError.takeIf { submitted }
    )
    OutlinedTextField(
        value = email,
        onValueChange = { email = it },
        label = { Text(emailLabel) },
        modifier = emailTarget.modifier().fillMaxWidth(),
        enabled = !saving,
        singleLine = true,
        isError = submitted && emailError != null,
        supportingText = emailError?.takeIf { submitted }?.let { message -> { Text(message) } },
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
    )
    if (failed) {
        Text(
            "Couldn’t save the doctor. Please try again.",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error
        )
    }
    Button(
        modifier = Modifier.fillMaxWidth(),
        enabled = !saving,
        onClick = {
            submitted = true
            when {
                nameError != null -> nameTarget.reveal(scope)
                contactError != null -> Unit
                phoneError != null -> phoneTarget.reveal(scope)
                emailError != null -> emailTarget.reveal(scope)
                else -> {
                    failed = false
                    onSaving(true)
                    scope.launch {
                        try {
                            repository.add(name, phone, email, phoneRegion)
                            onSaved()
                        } catch (_: SQLiteException) {
                            failed = true
                        } finally {
                            onSaving(false)
                        }
                    }
                }
            }
        }
    ) { Text(if (saving) "Saving…" else "Submit") }
    if (submitted && contactError != null) {
        Text(
            contactError,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error
        )
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = onExit, enabled = !saving) { Text("Cancel") }
        TextButton(onClick = onExit, enabled = !saving) { Text("Exit screen") }
    }
}
