package com.phms.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

// DM-007: remote Google Drive backups are not removed by local account deletion.
@Composable
internal fun DeleteAccountScreen(login: LoginViewModel, onExit: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirmDeletion by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val result = login.deleteAccountResult
    BackHandler(enabled = !login.deletingAccount && !confirmDeletion) { onExit() }
    if (confirmDeletion) {
        AlertDialog(
            onDismissRequest = { confirmDeletion = false },
            title = { Text("Permanently delete your account?") },
            text = {
                Text(
                    "Your account and its locally stored PHMS records will be permanently deleted. " +
                        "This cannot be undone. Other local accounts and existing cloud backups will not be deleted."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !login.deletingAccount,
                    onClick = {
                        confirmDeletion = false
                        login.deleteAccount(password)
                    }
                ) { Text("Delete Permanently", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeletion = false }) { Text("Cancel") }
            }
        )
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        PhmsPageHeading("Delete Account")
        Text(
            "Warning: deleting this account permanently removes its locally stored PHMS records. " +
                "This cannot be undone. Other local accounts are not affected. " +
                "Existing cloud backups are not deleted by this action."
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it; login.clearDeleteResult() },
            label = { Text("Current password *") },
            modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            enabled = !login.deletingAccount,
            singleLine = true
        )
        when (result) {
            DeleteAccountResult.WrongPassword -> Text(
                "Incorrect password. Please try again.",
                color = MaterialTheme.colorScheme.error
            )
            DeleteAccountResult.Unavailable -> Text(
                "Could not delete account. No deletion confirmed. Please try again.",
                color = MaterialTheme.colorScheme.error
            )
            else -> Unit
        }
        Button(
            enabled = !login.deletingAccount && password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                focusManager.clearFocus()
                confirmDeletion = true
            }
        ) { Text(if (login.deletingAccount) "Deleting…" else "Delete my account permanently") }
        TextButton(onClick = onExit, enabled = !login.deletingAccount) { Text("Cancel") }
    }
}
