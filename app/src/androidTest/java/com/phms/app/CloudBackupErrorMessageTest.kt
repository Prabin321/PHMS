package com.phms.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phms.app.backup.BackupAccountMismatch
import com.phms.app.backup.UnreadableBackupCategory
import com.phms.app.backup.UnreadableBackupRecords
import java.io.IOException
import java.security.InvalidKeyException
import javax.crypto.AEADBadTagException
import org.json.JSONException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudBackupErrorMessageTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun cloudAndRestoreFailuresDisplayOnlyFixedMessages() {
        val record = "private fictional note"
        val token = "fictional-access-token"
        val identifier = "fictional-account-identifier"
        val malformed = JSONException("Could not parse $record")
        val tampered = AEADBadTagException("Tag error: $record")
        val wrongAccount = BackupAccountMismatch().apply { initCause(IllegalArgumentException(identifier)) }
        val invalidKey = InvalidKeyException("Key error for $identifier")
        val drive = IOException("Drive refused Bearer $token")
        val unexpected = IllegalStateException("Unexpected error: $record")
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.RESTORE, malformed, true))
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.DECRYPT, tampered, true))
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.DECRYPT, wrongAccount, true))
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.ENCRYPT, invalidKey, true))
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.DECRYPT, invalidKey, true))
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.DRIVE, drive, true))
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.DRIVE, drive, false))
                CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.LOCAL, unexpected, true))
                for (category in UnreadableBackupCategory.entries) {
                    val failure = UnreadableBackupRecords(category).apply { initCause(JSONException(record)) }
                    CloudBackupErrorMessage(cloudBackupFailure(CloudBackupStep.LOCAL, failure, true))
                }
            }
        }
        for (failure in CloudBackupFailure.entries) {
            if (failure == CloudBackupFailure.UNREADABLE) {
                compose.onAllNodesWithText(failure.text).assertCountEquals(2)
            } else {
                compose.onNodeWithText(failure.text).performScrollTo().assertIsDisplayed()
            }
        }
        for (secret in listOf(record, token, identifier, wrongAccount.message!!, "JSONException", "AEADBadTagException")) {
            compose.onNodeWithText(secret, substring = true).assertDoesNotExist()
        }
    }
}
