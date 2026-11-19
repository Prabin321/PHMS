package com.phms.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun LoginScreen(
    identifier: String,
    onIdentifierChange: (String) -> Unit,
    registrationSucceeded: Boolean,
    passwordResetSucceeded: Boolean,
    loading: Boolean,
    result: LoginResult?,
    onSubmit: (String, String) -> Unit,
    onEdit: () -> Unit,
    onForgotPassword: () -> Unit,
    onBack: () -> Unit,
    onRegister: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val identifierTarget = remember { FormFieldTarget() }
    val passwordTarget = remember { FormFieldTarget() }
    val identifierMissing = submitted && identifier.isBlank()
    val passwordMissing = submitted && password.isEmpty()
    val submit: () -> Unit = {
        if (!loading) {
            submitted = true
            when {
                identifier.isBlank() -> identifierTarget.reveal(scope)
                password.isEmpty() -> passwordTarget.reveal(scope)
                else -> {
                    focus.clearFocus()
                    onSubmit(identifier, password)
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("PHMS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("Login", style = MaterialTheme.typography.headlineMedium)
        if (registrationSucceeded) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.clearAndSetSemantics { }
                    ) {
                        Text("✓", Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                    Text("Registration successful", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        RequiredFieldsNote()
        if (identifierMissing || passwordMissing) RequiredFieldsError()
        if (passwordResetSucceeded) {
            Text(
                "Password reset successful",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.primary
            )
        }
        OutlinedTextField(
            value = identifier,
            onValueChange = {
                onIdentifierChange(it)
                onEdit()
            },
            modifier = identifierTarget.modifier().fillMaxWidth().requiredField(),
            label = { Text("User ID or email *") },
            singleLine = true,
            enabled = !loading,
            isError = identifierMissing,
            supportingText = if (identifierMissing) ({ Text("Enter your User ID or email") }) else null,
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next)
        )
        OutlinedTextField(
            value = password,
            onValueChange = {
                password = it
                onEdit()
            },
            modifier = passwordTarget.modifier().fillMaxWidth().requiredField(),
            label = { Text("Password *") },
            singleLine = true,
            enabled = !loading,
            isError = passwordMissing,
            supportingText = if (passwordMissing) ({ Text("Enter your password") }) else null,
            shape = MaterialTheme.shapes.medium,
            visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { passwordVisible = !passwordVisible }, enabled = !loading) {
                    Text(if (passwordVisible) "Hide" else "Show")
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() })
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(
                onClick = onForgotPassword,
                enabled = !loading,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("Forgot password?") }
            TextButton(
                onClick = {},
                enabled = false,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("Forgot username?") }
        }
        Text(
            "Username recovery is not available yet",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val error = when (result) {
            is LoginResult.Rejected -> "Incorrect username or password"
            LoginResult.Unavailable -> "Operation failed, please try again"
            else -> null
        }
        if (error != null) {
            Text(
                error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error
            )
        }
        if (result == LoginResult.Restarted) {
            Text("New login attempt started.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        Button(onClick = submit, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Signing in…", modifier = Modifier.padding(start = 8.dp))
            } else {
                Text("Submit")
            }
        }
        TextButton(
            onClick = onRegister,
            enabled = !loading,
            modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)
        ) { Text("Create account") }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack, enabled = !loading) { Text("Cancel") }
            TextButton(onClick = onBack, enabled = !loading) { Text("Exit screen") }
        }
    }
}

@Composable
internal fun LoginOperationEndedScreen(
    rejected: Boolean,
    restarting: Boolean,
    restartFailed: Boolean,
    onRestart: () -> Unit,
    onForgotPassword: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("PHMS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("Login", style = MaterialTheme.typography.headlineMedium)
        if (rejected) {
            Text("Incorrect username or password", color = MaterialTheme.colorScheme.error)
        }
        Text(
            "Operation failed. Please use Forgot Password.",
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error
        )
        if (restartFailed) {
            Text(
                "Could not start a new login attempt. Please try again.",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error
            )
        }
        Button(onClick = onRestart, enabled = !restarting, modifier = Modifier.fillMaxWidth()) {
            if (restarting) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Starting…", modifier = Modifier.padding(start = 8.dp))
            } else {
                Text("Start new login attempt")
            }
        }
        TextButton(onClick = onForgotPassword, enabled = !restarting) { Text("Forgot password?") }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack, enabled = !restarting) { Text("Cancel") }
            TextButton(onClick = onBack, enabled = !restarting) { Text("Exit screen") }
        }
    }
}
