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
import com.phms.app.backup.DriveBackupTransport
import com.phms.app.backup.EncryptedBackupCodec
import com.phms.app.backup.MaintenanceBackupStore
import com.phms.app.backup.RemoteBackup
import com.phms.app.data.PhmsDatabase
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
            message = "Google Drive authorization returned no access token."
            return
        }
        val requested = action
        lastAction = requested
        coroutine.launch {
            try {
                check(stillSignedIn()) { "Your PHMS session has ended." }
                val drive = DriveBackupTransport(token)
                when (requested) {
                    "backup" -> {
                        val bytes = withContext(Dispatchers.IO) {
                            val plaintext = snapshot.capture(userId, stillSignedIn)
                            codec.encrypt(userId, plaintext)
                        }
                        check(stillSignedIn()) { "Session changed before upload." }
                        val name = "phms-$userId-${System.currentTimeMillis()}.phmsbak"
                        drive.uploadVerified(name, bytes)
                        check(stillSignedIn()) { "Session changed after upload." }
                        val completedAt = System.currentTimeMillis()
                        context.getSharedPreferences("phms-backup-state", 0).edit()
                            .putLong("last-$userId", completedAt).apply()
                        lastBackupTime = completedAt
                        message = "Encrypted backup uploaded and independently verified in Google Drive."
                        remote = drive.list(userId)
                    }
                    "restore" -> {
                        val chosen = selected ?: error("No backup selected")
                        // Select only from this session's Drive list.
                        check(remote.any { it.fileId == chosen.fileId }) { "Backup selection expired" }
                        val ciphertext = drive.download(chosen.fileId)
                        check(stillSignedIn()) { "Session changed before restore." }
                        withContext(Dispatchers.IO) {
                            val decrypted = codec.decrypt(userId, ciphertext)
                            snapshot.restore(userId, decrypted, stillSignedIn)
                        }
                        message = "Backup restored successfully. Current PHMS records were replaced."
                        selected = null
                    }
                    else -> {
                        remote = drive.list(userId)
                        message = if (remote.isEmpty()) "No backups found in Google Drive."
                            else "Found ${remote.size} encrypted backup(s)."
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                message = "Cloud operation failed: ${e.message ?: "Unknown error"}. You can retry or cancel."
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
                message = "Could not complete Google authorization. Please retry."
            }
        }
    }

    fun request(which: String) {
        if (busy) return
        if (!stillSignedIn()) {
            message = "Your session ended. Sign in again."
            return
        }
        action = which
        lastAction = which
        busy = true
        message = ""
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
                    message = "Google authorization could not start. Check OAuth configuration."
                }
            }
            .addOnFailureListener {
                busy = false
                message = "Google Drive authorization failed. Verify Drive API, OAuth consent, and Android SHA-1 setup."
            }
    }

    if (confirming && selected != null) {
        val target = selected!!
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Replace your records?") },
            text = {
                Text(
                    "Restore ${target.name}? This will replace this account's currently " +
                        "integrated Doctors, Medicine Types, Diet and Notes records. " +
                        "Other accounts are not affected. This operation cannot be undone."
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
            val date = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(lastBackupTime))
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
        if (message.isNotBlank()) Text(message)
        remote.forEach { item ->
            OutlinedButton(
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
                onClick = { selected = item; confirming = true }
            ) {
                Column { Text(item.name); Text(item.modifiedTime, style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (!busy && message.contains("failed", ignoreCase = true) && lastAction != null) {
            OutlinedButton(
                onClick = { request(lastAction!!) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Retry") }
        }
        TextButton(onClick = onExit, enabled = !busy) { Text("Cancel / Exit screen") }
    }
}
