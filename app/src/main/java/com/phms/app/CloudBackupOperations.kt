package com.phms.app

import android.content.Context
import com.phms.app.backup.DriveBackupTransport
import com.phms.app.backup.EncryptedBackupCodec
import com.phms.app.backup.MaintenanceBackupStore
import com.phms.app.backup.RemoteBackup
import com.phms.app.data.PhmsDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun verifiedBackupTime(context: Context, userId: Long): Long =
    context.getSharedPreferences("phms-backup-state", 0).getLong("last-$userId", 0L)

internal suspend fun runCloudBackupOperation(
    context: Context,
    userId: Long,
    action: BackupAction,
    target: RemoteBackup?,
    token: String,
    stillSignedIn: () -> Boolean,
    update: (CloudBackupState.() -> CloudBackupState) -> Unit
) {
    var step = CloudBackupStep.LOCAL
    try {
        check(stillSignedIn()) { "Your PHMS session has ended." }
        val drive = DriveBackupTransport(token)
        when (action) {
            BackupAction.BACKUP -> {
                val bytes = withContext(Dispatchers.IO) {
                    val plaintext = MaintenanceBackupStore(PhmsDatabase.get(context)).capture(userId, stillSignedIn)
                    step = CloudBackupStep.ENCRYPT
                    EncryptedBackupCodec().encrypt(userId, plaintext)
                }
                check(stillSignedIn()) { "Session changed before upload." }
                val name = "phms-$userId-${System.currentTimeMillis()}.phmsbak"
                step = CloudBackupStep.DRIVE
                traceDrive("Drive upload started")
                drive.uploadVerified(name, bytes)
                traceDrive("Drive upload verified")
                step = CloudBackupStep.LOCAL
                check(stillSignedIn()) { "Session changed after upload." }
                val completedAt = System.currentTimeMillis()
                context.getSharedPreferences("phms-backup-state", 0).edit()
                    .putLong("last-$userId", completedAt).apply()
                update { copy(lastVerifiedAt = completedAt, message = "Encrypted backup uploaded and independently verified in Google Drive.") }
                step = CloudBackupStep.DRIVE
                refreshAfterVerifiedUpload({ drive.list(userId) }, update)
            }
            BackupAction.RESTORE -> {
                val chosen = checkNotNull(target)
                step = CloudBackupStep.DRIVE
                val ciphertext = drive.download(chosen.fileId)
                check(stillSignedIn()) { "Session changed before restore." }
                withContext(Dispatchers.IO) {
                    step = CloudBackupStep.DECRYPT
                    val decrypted = EncryptedBackupCodec().decrypt(userId, ciphertext)
                    step = CloudBackupStep.RESTORE
                    val removedDoses = MaintenanceBackupStore(PhmsDatabase.get(context))
                        .restore(userId, decrypted, stillSignedIn)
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
                update { copy(message = "Backup restored successfully. Current PHMS records were replaced.") }
            }
            BackupAction.LIST -> {
                step = CloudBackupStep.DRIVE
                traceDrive("Drive list started")
                val backups = drive.list(userId)
                val message = if (backups.isEmpty()) "No backups found in Google Drive."
                    else "Found ${backups.size} encrypted backup(s)."
                update { copy(remote = backups, message = message) }
                traceDrive("Drive list succeeded; feedback updated")
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        val failure = cloudBackupFailure(step, e, stillSignedIn())
        update { copy(failure = failure) }
        traceDrive("backup operation failed step=$step category=${failure.name}", e)
    }
}

/** The upload is already verified. A list failure must never make Retry upload it again. */
internal suspend fun refreshAfterVerifiedUpload(
    list: suspend () -> List<RemoteBackup>,
    update: (CloudBackupState.() -> CloudBackupState) -> Unit
) {
    val backups = try {
        list()
    } catch (canceled: CancellationException) {
        throw canceled
    } catch (_: Exception) {
        update { copy(remote = emptyList(), warning = "Backup was verified, but the backup list could not refresh. Use Find available backups to try again.") }
        return
    }
    update { copy(remote = backups) }
}
