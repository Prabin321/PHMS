package com.phms.app

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.RegistrationInput
import com.phms.app.data.RegistrationResult
import com.phms.app.data.UserRepository
import kotlinx.coroutines.launch

internal class RegistrationViewModel(application: Application) : AndroidViewModel(application) {
    private val repository by lazy { UserRepository(PhmsDatabase.get(application).userDao()) }

    var isSaving by mutableStateOf(false)
        private set
    var result by mutableStateOf<RegistrationResult?>(null)
        private set

    fun submit(input: RegistrationInput) {
        if (isSaving || result is RegistrationResult.Success) return
        isSaving = true
        result = null
        viewModelScope.launch {
            try {
                val outcome = try {
                    repository.register(input)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: IllegalStateException) {
                    RegistrationResult.SaveFailed
                }
                result = outcome
                if (BuildConfig.DEBUG) {
                    val diagnostic = when (outcome) {
                        is RegistrationResult.Success -> "saved"
                        RegistrationResult.DuplicateAccount -> "duplicate_id_or_email"
                        RegistrationResult.InvalidInput -> "repository_validation_rejected"
                        RegistrationResult.CredentialFailure -> "credential_hash_failed"
                        RegistrationResult.SaveFailed -> "storage_failed"
                    }
                    Log.d("PHMSRegistration", diagnostic)
                }
            } finally {
                isSaving = false
            }
        }
    }

    fun clearResult() {
        result = null
    }
}
