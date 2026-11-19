package com.phms.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.phms.app.data.MedicineTypeRepository
import com.phms.app.data.MedicineTypeSaveResult
import kotlinx.coroutines.launch

@Composable
internal fun AddMedicineTypeScreen(repository: MedicineTypeRepository, onExit: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<MedicineTypeSaveResult?>(null) }
    val target = remember { FormFieldTarget() }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    fun submit() {
        if (saving) return
        if (name.isBlank()) {
            result = MedicineTypeSaveResult.MissingName
            target.reveal(scope)
            return
        }
        val submittedName = name
        saving = true
        result = null
        focus.clearFocus()
        scope.launch {
            try {
                val outcome = repository.add(submittedName)
                if (outcome == MedicineTypeSaveResult.Added) name = ""
                result = outcome
            } catch (_: IllegalStateException) {
                result = MedicineTypeSaveResult.Unavailable
            } finally {
                saving = false
            }
        }
    }

    BackHandler { if (!saving) onExit() }
    val nameError = when (result) {
        MedicineTypeSaveResult.MissingName -> "Enter a medicine name"
        MedicineTypeSaveResult.Duplicate -> "This medicine name is already available"
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            "Data Maintenance",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Text("Add Medicine Type", style = MaterialTheme.typography.headlineMedium)
        RequiredFieldsNote()
        if (result == MedicineTypeSaveResult.MissingName) RequiredFieldsError()
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                if (result != MedicineTypeSaveResult.MissingName || it.isNotBlank()) result = null
            },
            modifier = target.modifier().fillMaxWidth().requiredField(),
            label = { Text("Medicine name *") },
            singleLine = true,
            enabled = !saving,
            isError = nameError != null,
            supportingText = nameError?.let { message -> { Text(message) } },
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { submit() })
        )
        when (result) {
            MedicineTypeSaveResult.Added -> Text(
                "Medicine type added successfully",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.primary
            )
            MedicineTypeSaveResult.Unavailable -> Text(
                "Operation failed, please try again",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error
            )
            else -> Unit
        }
        Button(onClick = ::submit, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
            Text(if (saving) "Saving…" else "Submit")
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onExit, enabled = !saving) { Text("Cancel") }
            TextButton(onClick = onExit, enabled = !saving) { Text("Exit screen") }
        }
    }
}
