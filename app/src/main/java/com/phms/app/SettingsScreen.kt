package com.phms.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// Settings is the account-management hub, not an alternative navigation/database implementation.
@Composable
internal fun SettingsScreen(
    onExport: () -> Unit,
    onDeleteAccount: () -> Unit,
    onExit: () -> Unit
) {
    BackHandler(onBack = onExit)
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        Text("Manage your PHMS account and personal records.")
        Card(
            modifier = Modifier.fillMaxWidth().phmsHoverLift(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.70f)
            )
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Data and privacy", style = MaterialTheme.typography.titleLarge)
                Button(onClick = onExport, modifier = Modifier.fillMaxWidth()) { Text("Export Data") }
                Text(
                    "Cloud Backup and Restore are not available yet. Google Drive authorization, " +
                        "encryption-key handling, and shared health-record integration must be completed first.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                Text("Account", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Deleting your account permanently removes its local records. " +
                        "It does not automatically remove remote cloud backups.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onDeleteAccount,
                    modifier = Modifier.fillMaxWidth(),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete Account")
                }
            }
        }
        TextButton(onClick = onExit) { Text("Back to Dashboard") }
    }
}
