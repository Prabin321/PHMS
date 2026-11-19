package com.phms.app

import android.database.sqlite.SQLiteException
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Data Maintenance", color = MaterialTheme.colorScheme.primary)
        Text("Edit Record", style = MaterialTheme.typography.headlineMedium)
        if (notice != null) Text(notice!!, color = MaterialTheme.colorScheme.primary)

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

            Text("Edit doctor", style = MaterialTheme.typography.titleLarge)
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
                enabled = !saving, modifier = Modifier.fillMaxWidth(),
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
            TextButton(onClick = ::cancel, enabled = !saving) { Text("Cancel / Exit edit") }
        } else if (type != null) {
            var name by remember(type.id) { mutableStateOf(type.name) }
            Text("Edit medicine type", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                name, { name = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Medicine name *") }, enabled = !saving
            )
            Button(
                enabled = !saving, modifier = Modifier.fillMaxWidth(),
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
            TextButton(onClick = ::cancel, enabled = !saving) { Text("Cancel / Exit edit") }
        } else {
            Text("Saved doctors", style = MaterialTheme.typography.titleLarge)
            if (doctors.isEmpty()) Text("No doctors saved yet")
            doctors.forEach { item ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(item.name, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { notice = null; editingDoctor = item }) { Text("Edit") }
                }
            }
            Text("Your medicine types", style = MaterialTheme.typography.titleLarge)
            Text("Shared starter names are read-only.")
            if (types.isEmpty()) Text("No private medicine types saved yet")
            types.forEach { item ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(item.name, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { notice = null; editingType = item }) { Text("Edit") }
                }
            }
            TextButton(onClick = onExit) { Text("Exit screen") }
        }
    }
}
