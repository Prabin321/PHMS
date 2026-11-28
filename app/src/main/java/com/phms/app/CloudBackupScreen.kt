package com.phms.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.phms.app.backup.BackupAccountMismatch
import com.phms.app.backup.RemoteBackup
import com.phms.app.backup.UnreadableMedicationBackup
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.crypto.AEADBadTagException
import org.json.JSONException

internal enum class CloudBackupStep { LOCAL, ENCRYPT, DECRYPT, RESTORE, DRIVE }

internal enum class CloudBackupFailure(val text: String) {
    UNREADABLE("This backup is unreadable, damaged, or unsupported. Choose another backup."),
    WRONG_ACCOUNT("This backup belongs to a different PHMS account."),
    ENCRYPTION("Could not encrypt the backup on this device. Please try again."),
    DECRYPTION("Could not decrypt this backup with this installation’s key. Try another backup."),
    DRIVE("Could not complete the Google Drive request. Check your connection and try again."),
    SESSION("Your session ended. Sign in again."),
    MEDICATION_RECORDS("Backup stopped: a medication record could not be read. Review Medication and try again, or contact support if the problem continues."),
    UNEXPECTED("Could not complete the backup operation. Please try again.")
}

internal fun cloudBackupFailure(step: CloudBackupStep, error: Exception, sessionCurrent: Boolean): CloudBackupFailure {
    if (!sessionCurrent) return CloudBackupFailure.SESSION
    if (error is BackupAccountMismatch) return CloudBackupFailure.WRONG_ACCOUNT
    if (error is UnreadableMedicationBackup) return CloudBackupFailure.MEDICATION_RECORDS
    return when (step) {
        CloudBackupStep.ENCRYPT -> CloudBackupFailure.ENCRYPTION
        CloudBackupStep.DECRYPT -> when (error) {
            is AEADBadTagException, is IllegalArgumentException -> CloudBackupFailure.UNREADABLE
            else -> CloudBackupFailure.DECRYPTION
        }
        CloudBackupStep.RESTORE -> when (error) {
            is JSONException, is IllegalArgumentException -> CloudBackupFailure.UNREADABLE
            else -> CloudBackupFailure.UNEXPECTED
        }
        CloudBackupStep.DRIVE -> CloudBackupFailure.DRIVE
        CloudBackupStep.LOCAL -> CloudBackupFailure.UNEXPECTED
    }
}

@Composable
internal fun CloudBackupErrorMessage(failure: CloudBackupFailure) {
    Text(failure.text)
}

private fun backupDate(time: Instant): String = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm:ss a")
    .withZone(ZoneId.systemDefault()).format(time)

private fun backupLabel(index: Int, item: RemoteBackup): String {
    val date = try {
        backupDate(Instant.parse(item.modifiedTime))
    } catch (_: DateTimeParseException) {
        null
    }
    return if (date == null) "Backup ${index + 1}" else "Backup ${index + 1} · $date"
}

/** SRA §4.9/004-005: real Drive appDataFolder, authenticated and encrypted. */
@Composable
internal fun CloudBackupScreen(
    userId: Long,
    state: CloudBackupState,
    request: (BackupAction, RemoteBackup?) -> Unit,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val persistedBackupTime = remember(context, userId) { verifiedBackupTime(context, userId) }
    val lastBackupTime = maxOf(state.lastVerifiedAt, persistedBackupTime)
    val (busy, message, failure, remote) = state
    var selected by remember { mutableStateOf<RemoteBackup?>(null) }

    selected?.takeIf { it in remote }?.let { target ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("Replace your records?") },
            text = {
                Text(
                    "Restore ${backupLabel(remote.indexOf(target), target)}? Included records will be replaced. " +
                        "Newer appointments, Vital Signs readings, medication schedules and dose history, and Monitoring alerts (including unread alerts) may be permanently removed. " +
                        "Pending emergency contact handoffs may also be cleared. Restored reminders stay paused. " +
                        "Your current Emergency Contacts and consent settings stay in place."
                )
            },
            confirmButton = {
                TextButton(onClick = { selected = null; request(BackupAction.RESTORE, target) }) {
                    Text("Confirm restore")
                }
            },
            dismissButton = {
                TextButton(onClick = { selected = null }) { Text("Cancel") }
            }
        )
    }

    BackHandler(enabled = !busy) { onExit() }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 16.dp)
            .phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PhmsPageHeading("Encrypted Cloud Backup")
        Text("Google Drive private app-data storage · Encrypted on this device")
        Text(
            "Restore works only while this installation's Android Keystore key remains available. " +
                "Uninstalling PHMS or switching devices can make the backup permanently unreadable.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (lastBackupTime > 0L) {
            val date = backupDate(Instant.ofEpochMilli(lastBackupTime))
            Text("Last verified backup: $date")
        } else Text("No verified backup on this installation.")

        Button(
            enabled = !busy, modifier = Modifier.fillMaxWidth(),
            onClick = { request(BackupAction.BACKUP, null) }
        ) { Text("Back up now") }
        OutlinedButton(
            enabled = !busy, modifier = Modifier.fillMaxWidth(),
            onClick = { request(BackupAction.LIST, null) }
        ) { Text("Find available backups") }

        if (busy) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                Text("Connecting securely to Google Drive…")
            }
        }
        if (failure != null) CloudBackupErrorMessage(checkNotNull(failure))
        else if (message.isNotBlank()) Text(message)
        if (state.warning.isNotBlank()) Text(state.warning)
        remote.forEachIndexed { index, item ->
            OutlinedButton(
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
                onClick = { selected = item }
            ) {
                Text(backupLabel(index, item))
            }
        }
        if (!busy && failure != null && failure != CloudBackupFailure.SESSION && state.retry != null) {
            OutlinedButton(
                onClick = {
                    val retry = state.retry
                    if (retry.action == BackupAction.RESTORE) {
                        selected = retry.target?.takeIf { it in remote }
                    } else {
                        request(retry.action, retry.target)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Retry") }
        }
        TextButton(onClick = onExit, enabled = !busy) { Text("Cancel / Exit screen") }
    }
}
