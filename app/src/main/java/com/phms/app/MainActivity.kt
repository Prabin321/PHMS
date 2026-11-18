package com.phms.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import com.phms.app.data.RegistrationResult
import com.phms.app.ui.theme.PHMSTheme

private enum class AuthPage { Welcome, Login, Registration }

class MainActivity : ComponentActivity() {
    private val registration by viewModels<RegistrationViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var page by rememberSaveable { mutableStateOf(AuthPage.Welcome) }
            var registrationSucceeded by rememberSaveable { mutableStateOf(false) }
            val result = registration.result

            LaunchedEffect(result) {
                if (result is RegistrationResult.Success) {
                    registrationSucceeded = true
                    page = AuthPage.Login
                    registration.clearResult()
                }
            }

            val returnToLogin: () -> Unit = {
                if (!registration.isSaving && registration.result !is RegistrationResult.Success) {
                    page = AuthPage.Login
                    registration.clearResult()
                }
            }
            val returnToWelcome: () -> Unit = {
                registrationSucceeded = false
                page = AuthPage.Welcome
            }
            BackHandler(enabled = page != AuthPage.Welcome) {
                if (page == AuthPage.Registration) returnToLogin() else returnToWelcome()
            }

            val darkTheme = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }

            PHMSTheme(darkTheme = darkTheme, dynamicColor = false) {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                ) { padding ->
                    Box(
                        Modifier.fillMaxSize()
                            .padding(padding)
                            .consumeWindowInsets(padding)
                            .imePadding()
                    ) {
                        Crossfade(targetState = page, label = "Authentication screen") { screen ->
                            when (screen) {
                                AuthPage.Welcome -> WelcomeScreen(
                                    onLogin = { page = AuthPage.Login },
                                    onRegister = { page = AuthPage.Registration }
                                )
                                AuthPage.Login -> LoginScreen(
                                    registrationSucceeded = registrationSucceeded,
                                    onBack = returnToWelcome,
                                    onRegister = {
                                        registrationSucceeded = false
                                        page = AuthPage.Registration
                                    }
                                )
                                AuthPage.Registration -> RegistrationScreen(
                                    saving = registration.isSaving || result is RegistrationResult.Success,
                                    saveFailed = result != null && result !is RegistrationResult.Success,
                                    onSubmit = registration::submit,
                                    onEdit = registration::clearResult,
                                    onExit = returnToLogin
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
