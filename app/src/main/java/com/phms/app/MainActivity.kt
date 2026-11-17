package com.phms.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.phms.app.data.RegistrationResult
import com.phms.app.ui.theme.PHMSTheme

class MainActivity : ComponentActivity() {
    private val registration by viewModels<RegistrationViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var registering by rememberSaveable { mutableStateOf(false) }
            var registrationSucceeded by rememberSaveable { mutableStateOf(false) }
            val result = registration.result

            LaunchedEffect(result) {
                if (result is RegistrationResult.Success) {
                    registrationSucceeded = true
                    registering = false
                    registration.clearResult()
                }
            }

            val returnToLogin: () -> Unit = {
                if (!registration.isSaving && registration.result !is RegistrationResult.Success) {
                    registering = false
                    registration.clearResult()
                }
            }
            BackHandler(enabled = registering, onBack = returnToLogin)

            PHMSTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        if (registering) {
                            RegistrationScreen(
                                saving = registration.isSaving || result is RegistrationResult.Success,
                                saveFailed = result == RegistrationResult.SaveFailed ||
                                    result == RegistrationResult.DuplicateAccount,
                                onSubmit = registration::submit,
                                onEdit = registration::clearResult,
                                onExit = returnToLogin
                            )
                        } else {
                            LoginScreen(registrationSucceeded) {
                                registrationSucceeded = false
                                registering = true
                            }
                        }
                    }
                }
            }
        }
    }
}
