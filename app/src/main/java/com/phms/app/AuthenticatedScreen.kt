package com.phms.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun AuthenticatedScreen(
    onLogout: () -> Unit,
    onInteraction: () -> Unit,
    onDoctors: () -> Unit,
    onAddMedicineType: () -> Unit,
    onEditRecords: () -> Unit,
    onDeleteAccount: () -> Unit,
    onExportData: () -> Unit
) {
    var confirmLogout by remember { mutableStateOf(false) }
    val requestLogout: () -> Unit = {
        onInteraction()
        confirmLogout = true
    }
    val cancelLogout: () -> Unit = {
        onInteraction()
        confirmLogout = false
    }
    BackHandler(enabled = !confirmLogout, onBack = requestLogout)
    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = cancelLogout,
            title = { Text("Log out?") },
            confirmButton = { TextButton(onClick = onLogout) { Text("Logout") } },
            dismissButton = { TextButton(onClick = cancelLogout) { Text("Cancel") } }
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("PHMS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("Dashboard", style = MaterialTheme.typography.headlineMedium)
        Text("You’re signed in.")
        Button(
            onClick = {
                onInteraction()
                onDoctors()
            }
        ) { Text("Doctors") }
        Button(
            onClick = {
                onInteraction()
                onAddMedicineType()
            }
        ) { Text("Add Medicine Type") }
        Button(onClick = {
            onInteraction()
            onEditRecords()
        }) { Text("Edit Records") }
        Button(onClick = {
            onInteraction()
            onExportData()
        }) { Text("Export Data") }
        Button(onClick = {
            onInteraction()
            onDeleteAccount()
        }) { Text("Delete Account") }
        Button(onClick = requestLogout) { Text("Logout") }
    }
}
