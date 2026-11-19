package com.phms.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun RecoveryScreen(model: RecoveryViewModel, onExit: () -> Unit) {
    val stage = model.stage
    var userId by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var question by rememberSaveable { mutableStateOf("") }
    var answer by remember(stage) { mutableStateOf("") }
    var password by remember(stage) { mutableStateOf("") }
    var confirmation by remember(stage) { mutableStateOf("") }
    var submitted by remember(stage) { mutableStateOf(false) }

    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val firstField = remember { FormFieldTarget() }
    val secondField = remember { FormFieldTarget() }
    val questionField = remember { FormFieldTarget() }
    val answerField = remember { FormFieldTarget() }
    val hasMissingFields = when (stage) {
        RecoveryStage.Identify -> userId.isBlank() || email.isBlank() || question.isBlank() || answer.isBlank()
        is RecoveryStage.Replace -> password.isBlank() || confirmation.isEmpty()
        RecoveryStage.Complete -> false
    }
    val passwordError = registrationPasswordError(password)
    val confirmationError = when {
        confirmation.isEmpty() -> "Confirm your password"
        confirmation != password -> "Passwords do not match"
        else -> null
    }
    val submit: () -> Unit = {
        if (!model.loading) {
            submitted = true
            val firstInvalid = when (stage) {
                RecoveryStage.Identify -> when {
                    userId.isBlank() -> firstField
                    email.isBlank() -> secondField
                    question.isBlank() -> questionField
                    answer.isBlank() -> answerField
                    else -> null
                }
                is RecoveryStage.Replace -> when {
                    passwordError != null -> firstField
                    confirmationError != null -> secondField
                    else -> null
                }
                RecoveryStage.Complete -> null
            }
            if (firstInvalid != null) {
                firstInvalid.reveal(scope)
            } else {
                focus.clearFocus()
                when (stage) {
                    RecoveryStage.Identify -> model.verify(userId, email, question, answer)
                    is RecoveryStage.Replace -> model.reset(password, confirmation)
                    RecoveryStage.Complete -> Unit
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("PHMS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("Reset password", style = MaterialTheme.typography.headlineMedium)
        if (stage != RecoveryStage.Complete) RequiredFieldsNote()
        if (submitted && hasMissingFields) RequiredFieldsError()

        when (stage) {
            RecoveryStage.Identify -> {
                Text("Enter your registered details and select the security question you chose.")
                RecoveryField("User ID", firstField, userId, { userId = it; model.clearFailure() }, !model.loading,
                    error = "Enter your User ID".takeIf { submitted && userId.isBlank() })
                RecoveryField("Registered email", secondField, email, { email = it; model.clearFailure() }, !model.loading,
                    error = "Enter your registered email".takeIf { submitted && email.isBlank() },
                    keyboardType = KeyboardType.Email)
                SecurityQuestionSelector(
                    selected = question,
                    onSelect = {
                        question = it
                        model.clearFailure()
                    },
                    target = questionField,
                    enabled = !model.loading,
                    error = "Select your security question".takeIf { submitted && question.isBlank() }
                )
                RecoveryField("Security answer", answerField, answer, { answer = it; model.clearFailure() },
                    !model.loading, error = "Enter your security answer".takeIf { submitted && answer.isBlank() },
                    keyboardType = KeyboardType.Password, onDone = submit)
            }
            is RecoveryStage.Replace -> {
                Text("Choose a new password for your account.")
                RecoveryField("New password", firstField, password, { password = it; model.clearFailure() },
                    !model.loading, error = passwordError.takeIf { submitted }, keyboardType = KeyboardType.Password)
                RecoveryField("Confirm new password", secondField, confirmation, { confirmation = it; model.clearFailure() },
                    !model.loading, error = confirmationError.takeIf { submitted },
                    keyboardType = KeyboardType.Password, onDone = submit)
            }
            RecoveryStage.Complete -> Unit
        }

        if (model.failed || (submitted && stage is RecoveryStage.Replace &&
                (passwordError != null || confirmationError != null))) {
            Text(
                "Operation failed, please try again",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error
            )
        }

        if (model.identityMismatch) {
            Text(
                "The User ID, email, security question, or answer does not match our records.",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error
            )
        }

        if (stage != RecoveryStage.Complete) {
            Button(onClick = submit, enabled = !model.loading, modifier = Modifier.fillMaxWidth()) {
                if (model.loading) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Working…", Modifier.padding(start = 8.dp))
                } else {
                    Text("Submit")
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onExit, enabled = !model.loading) { Text("Cancel") }
                TextButton(onClick = onExit, enabled = !model.loading) { Text("Exit screen") }
            }
        }
    }
}

@Composable
private fun RecoveryField(
    label: String,
    target: FormFieldTarget,
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
    error: String?,
    keyboardType: KeyboardType = KeyboardType.Text,
    onDone: (() -> Unit)? = null
) {
    var visible by remember { mutableStateOf(false) }
    val secret = keyboardType == KeyboardType.Password
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = target.modifier().fillMaxWidth().requiredField(),
        label = { Text("$label *") },
        enabled = enabled,
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        isError = error != null,
        supportingText = if (error != null) ({ Text(error) }) else null,
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (secret) ({
            TextButton(onClick = { visible = !visible }, enabled = enabled) {
                Text(if (visible) "Hide" else "Show")
            }
        }) else null,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            autoCorrectEnabled = false,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done
        ),
        keyboardActions = KeyboardActions(onDone = onDone?.let { callback -> { callback() } })
    )
}
