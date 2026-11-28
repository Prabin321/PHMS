package com.phms.app

import android.database.sqlite.SQLiteException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.phms.app.data.DoctorEntity
import com.phms.app.data.DoctorRepository
import com.phms.app.data.DoctorValidation
import com.phms.app.data.phoneForDisplay
import java.util.Locale
import kotlinx.coroutines.launch

private enum class DoctorsTab(val label: String) {
    Add("Add Doctor"),
    Saved("Saved Doctors")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DoctorsScreen(repository: DoctorRepository, onExit: () -> Unit) {
    var selectedTab by rememberSaveable { mutableStateOf(DoctorsTab.Saved) }
    var saving by remember { mutableStateOf(false) }
    var showSuccess by rememberSaveable { mutableStateOf(false) }
    val draftState = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    val doctorsFlow = remember(repository) { repository.observeDoctors() }
    val doctors by doctorsFlow.collectAsState(initial = null)

    fun selectTab(tab: DoctorsTab) {
        if (saving || selectedTab == tab) return
        focus.clearFocus()
        selectedTab = tab
        if (tab == DoctorsTab.Add) showSuccess = false
    }

    fun finishForm(saved: Boolean) {
        focus.clearFocus()
        draftState.removeState(DoctorsTab.Add.name)
        showSuccess = saved
        selectedTab = DoctorsTab.Saved
    }

    val back = {
        if (!saving) {
            if (selectedTab == DoctorsTab.Add) finishForm(saved = false) else onExit()
        }
    }
    BackHandler(onBack = back)

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 12.dp).phmsContentPanel().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "Data Maintenance",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            PhmsPageHeading("Doctors")
        }
        PrimaryTabRow(selectedTabIndex = selectedTab.ordinal) {
            DoctorsTab.entries.forEach { tab ->
                Tab(
                    selected = selectedTab == tab,
                    colors = TabDefaults.tabColors(
                        selectedContentColor = MaterialTheme.colorScheme.primary,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    onClick = { selectTab(tab) },
                    enabled = !saving,
                    text = { Text(tab.label, textAlign = TextAlign.Center) }
                )
            }
        }
        when (selectedTab) {
            DoctorsTab.Add -> draftState.SaveableStateProvider(DoctorsTab.Add.name) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 18.dp).phmsContentPanel().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    AddDoctorForm(
                        repository = repository,
                        saving = saving,
                        onSaving = { saving = it },
                        onExit = back,
                        onSaved = { finishForm(saved = true) }
                    )
                }
            }
            DoctorsTab.Saved -> SavedDoctors(
                doctors = doctors,
                showSuccess = showSuccess,
                modifier = Modifier.weight(1f),
                onAdd = { selectTab(DoctorsTab.Add) },
                onExit = onExit
            )
        }
    }
}

@Composable
private fun SavedDoctors(
    doctors: List<DoctorEntity>?,
    showSuccess: Boolean,
    modifier: Modifier,
    onAdd: () -> Unit,
    onExit: () -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showSuccess) {
            item {
                Text(
                    "Doctor added successfully",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        when {
            doctors == null -> item { CircularProgressIndicator() }
            doctors.isEmpty() -> item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("No doctors saved yet")
                    Button(onClick = onAdd) { Text("Add Doctor") }
                }
            }
            else -> items(doctors, key = { it.id }) { doctor ->
                DoctorCard(doctor)
            }
        }
        item {
            TextButton(onClick = onExit) { Text("Back to Dashboard") }
        }
    }
}

@Composable
private fun DoctorCard(doctor: DoctorEntity) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().phmsHoverLift(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                doctor.name,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium
            )
            doctor.phoneForDisplay()?.takeIf { it.isNotBlank() }?.let {
                Text("Phone", style = MaterialTheme.typography.labelMedium)
                Text(it, style = MaterialTheme.typography.bodyLarge)
            }
            doctor.email?.takeIf { it.isNotBlank() }?.let {
                Text("Email", style = MaterialTheme.typography.labelMedium)
                Text(it, style = MaterialTheme.typography.bodyLarge)
            }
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
    var submitted by rememberSaveable { mutableStateOf(false) }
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
                        } catch (_: IllegalStateException) {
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
