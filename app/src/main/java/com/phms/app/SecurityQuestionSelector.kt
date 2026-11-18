package com.phms.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

internal val securityQuestions = listOf(
    "What is your birth city?",
    "What is your mother's maiden name?",
    "What is your favorite pet?",
    "What was your childhood nickname?"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SecurityQuestionSelector(
    selected: String,
    onSelect: (String) -> Unit,
    target: FormFieldTarget,
    enabled: Boolean,
    error: String?
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { expanded = it && enabled },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            modifier = target.modifier()
                .requiredField()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
                .fillMaxWidth(),
            label = { Text("Security question *") },
            readOnly = true,
            enabled = enabled,
            isError = error != null,
            supportingText = if (error != null) ({ Text(error) }) else null,
            shape = MaterialTheme.shapes.medium,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded && enabled) }
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false }
        ) {
            securityQuestions.forEach { question ->
                DropdownMenuItem(
                    text = { Text(question) },
                    onClick = {
                        expanded = false
                        onSelect(question)
                    }
                )
            }
        }
    }
}
