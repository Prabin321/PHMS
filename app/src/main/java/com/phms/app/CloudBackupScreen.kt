package com.phms.app

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.phms.app.backup.BackupAccountMismatch
import com.phms.app.backup.DriveBackupTransport
import com.phms.app.backup.EncryptedBackupCodec
import com.phms.app.backup.MaintenanceBackupStore
import com.phms.app.backup.RemoteBackup
import com.phms.app.backup.UnreadableBackupCategory
import com.phms.app.backup.UnreadableBackupRecords
import com.phms.app.data.PhmsDatabase
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    CONTACT_RECORDS("Backup stopped: an emergency contact could not be read. Review Emergency Contacts and try again. Remove an unreadable entry only if you no longer need it."),
    UNEXPECTED("Could not complete the backup operation. Please try again.")
}

internal fun cloudBackupFailure(step: CloudBackupStep, error: Exception, sessionCurrent: Boolean): CloudBackupFailure {
    if (!sessionCurrent) return CloudBackupFailure.SESSION
    if (error is BackupAccountMismatch) return CloudBackupFailure.WRONG_ACCOUNT
    if (error is UnreadableBackupRecords) return when (error.category) {
        UnreadableBackupCategory.MEDICATION -> CloudBackupFailure.MEDICATION_RECORDS
        UnreadableBackupCategory.EMERGENCY_CONTACTS -> CloudBackupFailure.CONTACT_RECORDS
    }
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
    stillSignedIn: () -> Boolean,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val authorization = remember(context) { Identity.getAuthorizationClient(context) }
    val coroutine = rememberCoroutineScope()
    val database = remember(context) { PhmsDatabase.get(context) }
    val codec = remember { EncryptedBackupCodec() }
    val snapshot = remember(database) { MaintenanceBackupStore(database) }
    var busy by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf("list") }
    var message by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<CloudBackupFailure?>(null) }
    var remote by remember { mutableStateOf<List<RemoteBackup>>(emptyList()) }
    var selected by remember { mutableStateOf<RemoteBackup?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var lastAction by remember { mutableStateOf<String?>(null) }
    var lastBackupTime by remember(userId) {
        mutableStateOf(
            context.getSharedPreferences("phms-backup-state", 0)
                .getLong("last-$userId", 0L)
        )
    }

    fun perform(grant: AuthorizationResult) {
        val token = grant.accessToken
        if (token.isNullOrBlank()) {
            busy = false
            failure = CloudBackupFailure.DRIVE
            return
        }
        val requested = action
        lastAction = requested
        coroutine.launch {
            var step = CloudBackupStep.LOCAL
            try {
                check(stillSignedIn()) { "Your PHMS session has ended." }
                val drive = DriveBackupTransport(token)
                when (requested) {
                    "backup" -> {
                        val bytes = withContext(Dispatchers.IO) {
                            val plaintext = snapshot.capture(userId, stillSignedIn)
                            step = CloudBackupStep.ENCRYPT
                            codec.encrypt(userId, plaintext)
                        }
                        check(stillSignedIn()) { "Session changed before upload." }
                        val name = "phms-$userId-${System.currentTimeMillis()}.phmsbak"
                        step = CloudBackupStep.DRIVE
                        drive.uploadVerified(name, bytes)
                        step = CloudBackupStep.LOCAL
                        check(stillSignedIn()) { "Session changed after upload." }
                        val completedAt = System.currentTimeMillis()
                        context.getSharedPreferences("phms-backup-state", 0).edit()
                            .putLong("last-$userId", completedAt).apply()
                        lastBackupTime = completedAt
                        message = "Encrypted backup uploaded and independently verified in Google Drive."
                        step = CloudBackupStep.DRIVE
                        remote = drive.list(userId)
                    }
                    "restore" -> {
                        val chosen = selected ?: error("No backup selected")
                        // Select only from this session's Drive list.
                        check(remote.any { it.fileId == chosen.fileId }) { "Backup selection expired" }
                        step = CloudBackupStep.DRIVE
                        val ciphertext = drive.download(chosen.fileId)
                        check(stillSignedIn()) { "Session changed before restore." }
                        withContext(Dispatchers.IO) {
                            step = CloudBackupStep.DECRYPT
                            val decrypted = codec.decrypt(userId, ciphertext)
                            step = CloudBackupStep.RESTORE
                            val removedDoses = snapshot.restore(userId, decrypted, stillSignedIn)
                            if (removedDoses.isNotEmpty()) {
                                // The transaction has committed. Only cancel old notification tags.
                                try {
                                    val notifier = MedicationReminders.notifier(context)
                                    removedDoses.forEach(notifier::cancel)
                                } catch (_: RuntimeException) {
                                    // Restore is committed; ordinary reconciliation can retry cleanup.
                                }
                            }
                        }
                        message = "Backup restored successfully. Current PHMS records were replaced."
                        selected = null
                    }
                    else -> {
                        step = CloudBackupStep.DRIVE
                        remote = drive.list(userId)
                        message = if (remote.isEmpty()) "No backups found in Google Drive."
                            else "Found ${remote.size} encrypted backup(s)."
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                failure = cloudBackupFailure(step, e, stillSignedIn())
            } finally {
                busy = false
            }
        }
    }

    val grantLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            busy = false
            message = "Google authorization canceled. No records changed."
        } else {
            try {
                perform(authorization.getAuthorizationResultFromIntent(result.data))
            } catch (_: Exception) {
                busy = false
                failure = CloudBackupFailure.DRIVE
            }
        }
    }

    fun request(which: String) {
        if (busy) return
        if (!stillSignedIn()) {
            failure = CloudBackupFailure.SESSION
            return
        }
        action = which
        lastAction = which
        busy = true
        message = ""
        failure = null
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.appdata")))
            .build()
        authorization.authorize(request)
            .addOnSuccessListener { result ->
                try {
                    if (result.hasResolution()) {
                        val pending = result.pendingIntent ?: error("No consent intent available")
                        grantLauncher.launch(
                            IntentSenderRequest.Builder(pending.intentSender).build()
                        )
                    } else perform(result)
                } catch (_: Exception) {
                    busy = false
                    failure = CloudBackupFailure.DRIVE
                }
            }
            .addOnFailureListener {
                busy = false
                failure = CloudBackupFailure.DRIVE
            }
    }

    if (confirming && selected != null) {
        val target = selected!!
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Replace your records?") },
            text = {
                Text(
                    "Restore ${backupLabel(remote.indexOf(target), target)}? Included records will be replaced. " +
                        "Newer Vital Signs readings, medication schedules and Taken/Missed history, and Monitoring alerts (including unread alerts) may be permanently removed. " +
                        "Pending emergency contact handoffs may also be cleared. Restored reminders stay paused."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirming = false; request("restore") }) {
                    Text("Confirm restore")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text("Cancel") }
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
        Text("Encrypted Cloud Backup", style = MaterialTheme.typography.headlineMedium)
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
            onClick = { request("backup") }
        ) { Text("Back up now") }
        OutlinedButton(
            enabled = !busy, modifier = Modifier.fillMaxWidth(),
            onClick = { request("list") }
        ) { Text("Find available backups") }

        if (busy) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                Text("Connecting securely to Google Drive…")
            }
        }
        if (failure != null) CloudBackupErrorMessage(checkNotNull(failure))
        else if (message.isNotBlank()) Text(message)
        remote.forEachIndexed { index, item ->
            OutlinedButton(
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
                onClick = { selected = item; confirming = true }
            ) {
                Text(backupLabel(index, item))
            }
        }
        if (!busy && failure != null && failure != CloudBackupFailure.SESSION && lastAction != null) {
            OutlinedButton(
                onClick = { request(lastAction!!) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Retry") }
        }
        TextButton(onClick = onExit, enabled = !busy) { Text("Cancel / Exit screen") }
    }
}
