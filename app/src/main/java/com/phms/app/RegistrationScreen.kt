package com.phms.app

import android.util.Log

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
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
import androidx.compose.ui.platform.LocalDensity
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

internal val securityQuestions = listOf(
    "What is your birth city?",
    "What is your mother's maiden name?",
    "What is your favorite pet?",
    "What was your childhood nickname?"
)

private enum class RegistrationInputField { FirstName, LastName, Email, Phone, UserId, Password, Confirmation, Question, Answer }

@OptIn(ExperimentalMaterial3Api::class)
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

    val scope = rememberCoroutineScope()
    val targets = remember { RegistrationInputField.entries.associateWith { FormFieldTarget() } }
    val firstInvalid = listOf(
        RegistrationInputField.FirstName to firstNameError,
        RegistrationInputField.LastName to lastNameError,
        RegistrationInputField.Email to emailError,
        RegistrationInputField.Phone to phoneError,
        RegistrationInputField.UserId to userIdError,
        RegistrationInputField.Password to passwordError,
        RegistrationInputField.Confirmation to confirmationError,
        RegistrationInputField.Question to questionError,
        RegistrationInputField.Answer to answerError
    ).firstOrNull { it.second != null }?.first
    val hasMissingFields = listOf(
        firstName, lastName, email, phoneNumber, userID, password,
        confirmPassword, securityQuestion, securityAnswer
    ).any { it.isBlank() }
    var validationFailed by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val edit = {
        validationFailed = false
        onEdit()
    }

    Column(
        modifier = Modifier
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
        RequiredFieldsNote()
        if (submitted && hasMissingFields) RequiredFieldsError()
        val firstNameField: @Composable (Modifier) -> Unit = { modifier ->
            RegistrationField(
                label = "First Name",
                target = targets.getValue(RegistrationInputField.FirstName),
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
                target = targets.getValue(RegistrationInputField.LastName),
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
            target = targets.getValue(RegistrationInputField.Email),
            enabled = !saving,
            value = email,
            onValueChange = {
                email = it
                edit()
            },
            error = emailError.takeIf { submitted },
            keyboardType = KeyboardType.Email
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val countryPicker: @Composable (Modifier) -> Unit = { modifier ->
                PhoneCountryPicker(
                    selected = phoneCountry,
                    enabled = !saving,
                    countries = phoneCountries,
                    onSelect = { country ->
                        phoneCountryRegion = country.region
                        edit()
                    },
                    modifier = modifier
                )
            }
            val phoneField: @Composable (Modifier) -> Unit = { modifier ->
                RegistrationField(
                    label = "Phone Number",
                    target = targets.getValue(RegistrationInputField.Phone),
                    enabled = !saving,
                    value = phoneNumber,
                    onValueChange = {
                        phoneNumber = it
                        edit()
                    },
                    error = phoneError.takeIf { submitted },
                    keyboardType = KeyboardType.Phone,
                    modifier = modifier
                )
            }
            if (maxWidth >= 300.dp && LocalDensity.current.fontScale < 1.4f) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    countryPicker(Modifier.weight(0.44f).padding(top = 8.dp))
                    phoneField(Modifier.weight(0.56f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    countryPicker(Modifier.fillMaxWidth())
                    phoneField(Modifier.fillMaxWidth())
                }
            }
        }
        RegistrationField(
            label = "User ID",
            target = targets.getValue(RegistrationInputField.UserId),
            enabled = !saving,
            value = userID,
            onValueChange = {
                userID = it
                edit()
            },
            error = userIdError.takeIf { submitted }
        )
        RegistrationField(
            label = "Password",
            target = targets.getValue(RegistrationInputField.Password),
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
            target = targets.getValue(RegistrationInputField.Confirmation),
            enabled = !saving,
            value = confirmPassword,
            onValueChange = {
                confirmPassword = it
                edit()
            },
            error = confirmationError.takeIf { submitted },
            keyboardType = KeyboardType.Password
        )
        val visibleQuestionError = questionError.takeIf { submitted }
        ExposedDropdownMenuBox(
            expanded = questionMenuExpanded,
            onExpandedChange = { expanded ->
                if (!saving) questionMenuExpanded = expanded
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = securityQuestion,
                onValueChange = {},
                modifier = targets.getValue(RegistrationInputField.Question).modifier()
                    .requiredField()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !saving)
                    .fillMaxWidth(),
                label = { Text("Security question *") },
                readOnly = true,
                enabled = !saving,
                isError = visibleQuestionError != null,
                supportingText = if (visibleQuestionError != null) {
                    { Text(visibleQuestionError) }
                } else {
                    null
                },
                shape = MaterialTheme.shapes.medium,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(questionMenuExpanded) }
            )
            ExposedDropdownMenu(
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
        RegistrationField(
            label = "Security Answer",
            target = targets.getValue(RegistrationInputField.Answer),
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
                validationFailed = firstInvalid != null
                if (firstInvalid != null && BuildConfig.DEBUG) {
                    Log.d("PHMSRegistration", "form_validation_rejected")
                }
                if (firstInvalid != null) {
                    targets.getValue(firstInvalid).reveal(scope)
                } else {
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
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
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
    target: FormFieldTarget,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    keyboardType: KeyboardType = KeyboardType.Text,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Next,
    enabled: Boolean = true
) {
    val focus = LocalFocusManager.current
    val isPassword = keyboardType == KeyboardType.Password
    var passwordVisible by remember { mutableStateOf(false) }

    OutlinedTextField(
        modifier = modifier.fillMaxWidth().then(target.modifier()).requiredField(),
        value = value,
        enabled = enabled,
        onValueChange = onValueChange,
        label = { Text("$label *") },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        isError = error != null,
        supportingText = if (error != null) {
            { Text(error) }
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
