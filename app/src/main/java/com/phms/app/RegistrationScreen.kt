package com.phms.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.phms.app.data.RegistrationInput
import com.phms.app.ui.theme.PHMSTheme
import java.util.Locale

private val securityQuestions = listOf(
    "What is your birth city?",
    "What is your mother's maiden name?",
    "What is your favorite pet?",
    "What was your childhood nickname?"
)

@Composable
internal fun RegistrationScreen(
    saving: Boolean = false,
    saveFailed: Boolean = false,
    onSubmit: (RegistrationInput) -> Unit = {},
    onEdit: () -> Unit = {},
    onExit: () -> Unit = {}
) {
    var firstName by rememberSaveable { mutableStateOf("") }
    var lastName by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var phoneNumber by rememberSaveable { mutableStateOf("") }
    val locale = Locale.getDefault()
    val phoneCountries = remember(locale) { loadPhoneCountries(locale) }
    var phoneCountryRegion by rememberSaveable {
        mutableStateOf(if (phoneCountries.any { it.region == locale.country }) locale.country else "US")
    }
    val phoneCountry = phoneCountries.first { it.region == phoneCountryRegion }
    var userID by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var securityQuestion by rememberSaveable { mutableStateOf("") }
    var securityAnswer by remember { mutableStateOf("") }
    var questionMenuExpanded by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }

    val firstNameError = requiredError(firstName, "First name is required")
    val lastNameError = requiredError(lastName, "Last name is required")
    val emailError = requiredError(email, "Email is required")
    val phoneError = requiredError(phoneNumber, "Phone number is required")
    val userIdError = registrationUserIdError(userID.trim())
    val passwordError = registrationPasswordError(password)
    val confirmationError = when {
        confirmPassword.isBlank() -> "Confirm your password"
        confirmPassword != password -> "Passwords do not match"
        else -> null
    }
    val questionError = requiredError(securityQuestion, "Please select a security question")
    val answerError = requiredError(securityAnswer, "Security answer is required")

    val hasErrors = listOf(
        firstNameError, lastNameError, emailError, phoneError, userIdError,
        passwordError, confirmationError, questionError, answerError
    ).any { it != null }
    var validationFailed by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val edit = {
        validationFailed = false
        onEdit()
    }

    Column(
        modifier = Modifier
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("PHMS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("Create your PHMS account", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Enter your contact details and choose how to recover your account.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val firstNameField: @Composable (Modifier) -> Unit = { modifier ->
            RegistrationField(
                label = "First Name",
                enabled = !saving,
                value = firstName,
                onValueChange = {
                    firstName = it
                    edit()
                },
                error = firstNameError.takeIf { submitted },
                modifier = modifier
            )
        }
        val lastNameField: @Composable (Modifier) -> Unit = { modifier ->
            RegistrationField(
                label = "Last Name",
                enabled = !saving,
                value = lastName,
                onValueChange = {
                    lastName = it
                    edit()
                },
                error = lastNameError.takeIf { submitted },
                modifier = modifier
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 400.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    firstNameField(Modifier.weight(1f))
                    lastNameField(Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    firstNameField(Modifier)
                    lastNameField(Modifier)
                }
            }
        }
        RegistrationField(
            label = "Email",
            enabled = !saving,
            value = email,
            onValueChange = {
                email = it
                edit()
            },
            error = emailError.takeIf { submitted },
            keyboardType = KeyboardType.Email
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PhoneCountryPicker(
                selected = phoneCountry,
                enabled = !saving,
                countries = phoneCountries,
                onSelect = { country ->
                    phoneCountryRegion = country.region
                    edit()
                },
                modifier = Modifier.padding(top = 4.dp)
            )
            RegistrationField(
                label = "Phone Number",
                enabled = !saving,
                value = phoneNumber,
                onValueChange = {
                    phoneNumber = it
                    edit()
                },
                error = phoneError.takeIf { submitted },
                keyboardType = KeyboardType.Phone,
                modifier = Modifier.weight(1f)
            )
        }
        RegistrationField(
            label = "User ID",
            enabled = !saving,
            value = userID,
            onValueChange = {
                userID = it
                edit()
            },
            error = userIdError.takeIf { submitted },
            hint = "At least 8 characters. Letters and numbers only."
        )
        RegistrationField(
            label = "Password",
            enabled = !saving,
            value = password,
            onValueChange = {
                password = it
                edit()
            },
            error = passwordError.takeIf { submitted },
            keyboardType = KeyboardType.Password
        )
        RegistrationField(
            label = "Confirm Password",
            enabled = !saving,
            value = confirmPassword,
            onValueChange = {
                confirmPassword = it
                edit()
            },
            error = confirmationError.takeIf { submitted },
            keyboardType = KeyboardType.Password
        )
        Box {
            OutlinedButton(enabled = !saving, onClick = { questionMenuExpanded = true }) {
                Text(securityQuestion.ifBlank { "Select a security question" })
            }
            DropdownMenu(
                expanded = questionMenuExpanded,
                onDismissRequest = { questionMenuExpanded = false }
            ) {
                securityQuestions.forEach { question ->
                    DropdownMenuItem(
                        text = { Text(question) },
                        onClick = {
                            securityQuestion = question
                            questionMenuExpanded = false
                            edit()
                        }
                    )
                }
            }
        }
        if (submitted && questionError != null) {
            Text(questionError, color = MaterialTheme.colorScheme.error)
        }
        RegistrationField(
            label = "Security Answer",
            enabled = !saving,
            value = securityAnswer,
            onValueChange = {
                securityAnswer = it
                edit()
            },
            error = answerError.takeIf { submitted },
            imeAction = ImeAction.Done
        )
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !saving,
            onClick = {
                submitted = true
                validationFailed = hasErrors
                if (!hasErrors) {
                    focus.clearFocus()
                    onSubmit(
                        RegistrationInput(
                            firstName, lastName, userID, email, phoneCountry.region,
                            phoneCountry.dialingCode, phoneNumber, password, securityQuestion, securityAnswer
                        )
                    )
                }
            }
        ) {
            if (saving) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Saving…", modifier = Modifier.padding(start = 8.dp))
            } else {
                Text("Submit")
            }
        }
        if (validationFailed || saveFailed) {
            Text(
                "Operation failed, please try again",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onExit, enabled = !saving) { Text("Cancel") }
            TextButton(onClick = onExit, enabled = !saving) { Text("Exit screen") }
        }
    }
}

private fun requiredError(value: String, message: String): String? =
    if (value.isBlank()) message else null

@Composable
private fun RegistrationField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    keyboardType: KeyboardType = KeyboardType.Text,
    hint: String? = null,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Next,
    enabled: Boolean = true
) {
    val focus = LocalFocusManager.current
    val isPassword = keyboardType == KeyboardType.Password
    var passwordVisible by remember { mutableStateOf(false) }
    val supportingMessage = error ?: hint

    OutlinedTextField(
        modifier = modifier.fillMaxWidth(),
        value = value,
        enabled = enabled,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        isError = error != null,
        supportingText = if (supportingMessage != null) {
            { Text(supportingMessage) }
        } else {
            null
        },
        visualTransformation = if (isPassword && !passwordVisible) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        trailingIcon = if (isPassword) {
            {
                TextButton(enabled = enabled, onClick = { passwordVisible = !passwordVisible }) {
                    Text(if (passwordVisible) "Hide" else "Show")
                }
            }
        } else {
            null
        }
    )
}

@Preview(showBackground = true)
@Composable
fun RegistrationScreenPreview() {
    PHMSTheme {
        RegistrationScreen()
    }
}
