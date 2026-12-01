package com.phms.app

import android.database.sqlite.SQLiteException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.phms.app.data.DoctorEntity
import com.phms.app.data.DoctorRepository
import com.phms.app.data.DoctorValidation
import com.phms.app.data.MedicineTypeOption
import com.phms.app.data.MedicineTypeRepository
import com.phms.app.data.MedicineTypeSaveResult
import com.phms.app.data.phoneForDisplay
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// DM-003. The editor owns only a draft until Submit succeeds.
@Composable
internal fun EditRecordsScreen(
    doctorsRepository: DoctorRepository,
    typesRepository: MedicineTypeRepository,
    onExit: () -> Unit
) {
    val doctorsFlow = remember(doctorsRepository) { doctorsRepository.observeDoctors() }
    val typesFlow = remember(typesRepository) { typesRepository.observeOwned() }
    val doctors by doctorsFlow.collectAsState(initial = emptyList())
    val types by typesFlow.collectAsState(initial = emptyList())
    var editingDoctor by remember { mutableStateOf<DoctorEntity?>(null) }
    var editingType by remember { mutableStateOf<MedicineTypeOption?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun cancel() {
        if (!saving) {
            editingDoctor = null
            editingType = null
            notice = null
        }
    }
    BackHandler {
        if (!saving) {
            if (editingDoctor != null || editingType != null) cancel() else onExit()
        }
    }

    Column(
        // MainActivity already consumes system bars/cutouts and applies IME padding.
        // Scroll the whole page so headings and actions stay reachable at large font sizes.
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        EditRecordsPanel {
            TextButton(
                onClick = {
                    if (editingDoctor != null || editingType != null) cancel() else onExit()
                },
                enabled = !saving,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(if (editingDoctor != null || editingType != null) "‹ Edit Records" else "‹ Dashboard")
            }
            Text(
                "Data Maintenance",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            PhmsPageHeading("Edit Records")
            Text(
                "Review and update your saved doctors and custom medicine types.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (notice != null) Text(notice!!, color = MaterialTheme.colorScheme.primary)
        }

        val doctor = editingDoctor
        val type = editingType
        if (doctor != null) {
            var name by remember(doctor.id) { mutableStateOf(doctor.name) }
            var phone by remember(doctor.id) { mutableStateOf(doctor.phoneForDisplay().orEmpty()) }
            var email by remember(doctor.id) { mutableStateOf(doctor.email.orEmpty()) }
            val locale = Locale.getDefault()
            val countries = remember(locale) { loadPhoneCountries(locale) }
            var region by remember(doctor.id) {
                mutableStateOf(doctor.phoneRegion ?: defaultPhoneRegion(countries, locale))
            }
            val country = countries.firstOrNull { it.region == region } ?: countries.first()
            var attempted by remember(doctor.id) { mutableStateOf(false) }
            val nameError = DoctorValidation.nameError(name)
            val contactError = DoctorValidation.contactError(phone, email)
            val emailError = DoctorValidation.emailError(email)
            val phoneError = if (phone.isBlank()) null else phoneNumberError(phone, region)

            EditRecordsPanel {
                EditRecordsSectionHeading("Edit doctor")
                OutlinedTextField(
                    name, { name = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Doctor name *") }, enabled = !saving,
                    isError = attempted && nameError != null,
                    supportingText = nameError?.takeIf { attempted }?.let { { Text(it) } }
                )
                InternationalPhoneField(
                    label = "Phone", selected = country, countries = countries,
                    onSelect = { region = it.region }, value = phone, onValueChange = { phone = it },
                    target = remember { FormFieldTarget() }, required = false,
                    enabled = !saving, error = phoneError.takeIf { attempted }
                )
                OutlinedTextField(
                    email, { email = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Email") }, enabled = !saving,
                    isError = attempted && emailError != null,
                    supportingText = emailError?.takeIf { attempted }?.let { { Text(it) } }
                )
                if (attempted && contactError != null) Text(contactError, color = MaterialTheme.colorScheme.error)
                Button(
                    enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    onClick = {
                        attempted = true
                        if (nameError == null && contactError == null && emailError == null && phoneError == null) {
                            saving = true
                            scope.launch {
                                try {
                                    val updated = doctorsRepository.edit(doctor.id, name, phone, email, region)
                                    notice = if (updated) "Doctor updated successfully" else "Record unavailable"
                                    if (updated) editingDoctor = null
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: SQLiteException) {
                                    notice = "Operation failed, please try again"
                                } catch (_: IllegalStateException) {
                                    notice = "Your session ended. Sign in again."
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    }
                ) { Text(if (saving) "Saving…" else "Submit") }
                TextButton(
                    onClick = ::cancel, enabled = !saving,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Cancel / Exit edit") }
            }
        } else if (type != null) {
            var name by remember(type.id) { mutableStateOf(type.name) }
            EditRecordsPanel {
                EditRecordsSectionHeading("Edit medicine type")
                OutlinedTextField(
                    name, { name = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Medicine name *") }, enabled = !saving
                )
                Button(
                    enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                when (typesRepository.edit(type.id, name)) {
                                    MedicineTypeSaveResult.Added -> {
                                        notice = "Medicine type updated successfully"
                                        editingType = null
                                    }
                                    MedicineTypeSaveResult.MissingName -> notice = "Enter a medicine name"
                                    MedicineTypeSaveResult.Duplicate -> notice = "This medicine name is already available"
                                    MedicineTypeSaveResult.NotOwned -> notice = "Record unavailable"
                                    MedicineTypeSaveResult.Unavailable -> notice = "Operation failed, please try again"
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: IllegalStateException) {
                                notice = "Your session ended. Sign in again."
                            } finally {
                                saving = false
                            }
                        }
                    }
                ) { Text(if (saving) "Saving…" else "Submit") }
                TextButton(
                    onClick = ::cancel, enabled = !saving,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Cancel / Exit edit") }
            }
        } else {
            EditRecordsPanel {
                EditRecordsSectionHeading("Saved doctors")
                Text(
                    "Keep your doctor's contact information up to date.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (doctors.isEmpty()) {
                    EditRecordCard {
                        Text("No doctors saved yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Doctors you add from the Doctors screen will appear here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                doctors.forEach { item ->
                    EditRecordCard {
                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                        item.specialty?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        item.phoneForDisplay()?.takeIf { it.isNotBlank() }?.let {
                            Text("Phone", style = MaterialTheme.typography.labelMedium)
                            Text(it, style = MaterialTheme.typography.bodyLarge)
                        }
                        item.email?.takeIf { it.isNotBlank() }?.let {
                            Text("Email", style = MaterialTheme.typography.labelMedium)
                            Text(it, style = MaterialTheme.typography.bodyLarge)
                        }
                        OutlinedButton(
                            onClick = { notice = null; editingDoctor = item },
                            modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
                                .semantics { contentDescription = "Edit doctor ${item.name}" }
                        ) { Text("Edit") }
                    }
                }
            }
            EditRecordsPanel {
                EditRecordsSectionHeading("Your medicine types")
                Text(
                    "Edit custom medicine names saved to your account.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text(
                        "Shared starter names are read-only.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (types.isEmpty()) {
                    EditRecordCard {
                        Text("No custom medicine types saved yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Shared starter types are still available when recording medication.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                types.forEach { item ->
                    EditRecordCard {
                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                        Text("Custom medicine type", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(
                            onClick = { notice = null; editingType = item },
                            modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
                                .semantics { contentDescription = "Edit medicine type ${item.name}" }
                        ) { Text("Edit") }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditRecordsPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

@Composable
private fun EditRecordsSectionHeading(title: String) {
    Text(title, style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() })
}

/** Matches the saved doctor cards in DoctorsScreen without changing that screen. */
@Composable
private fun EditRecordCard(content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().phmsHoverLift(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
        )
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}
