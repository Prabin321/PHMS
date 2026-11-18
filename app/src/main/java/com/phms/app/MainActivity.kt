package com.phms.app

import android.os.Bundle
import android.view.MotionEvent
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import com.phms.app.data.RegistrationResult
import com.phms.app.data.DoctorRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.ui.theme.PHMSTheme
import kotlinx.coroutines.delay

private enum class AuthPage { Welcome, Login, Registration, RegistrationSuccess, Recovery }

class MainActivity : ComponentActivity() {
    private val registration by viewModels<RegistrationViewModel>()
    private val login by viewModels<LoginViewModel>()
    private val recovery by viewModels<RecoveryViewModel>()

    private var foreground by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        login.checkExpiry()
        foreground = true
    }

    override fun onPause() {
        foreground = false
        super.onPause()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (foreground) login.recordActivity()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // onUserInteraction covers touch-down. A long drag can continue across the idle boundary.
        if (foreground && event.actionMasked == MotionEvent.ACTION_MOVE) login.recordActivity()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (foreground && event.actionMasked == MotionEvent.ACTION_SCROLL) login.recordActivity()
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var page by rememberSaveable { mutableStateOf(AuthPage.Welcome) }
            var passwordResetSucceeded by rememberSaveable { mutableStateOf(false) }
            val result = registration.result
            val showRegistrationSuccess = result is RegistrationResult.Success || page == AuthPage.RegistrationSuccess
            val activeUserId by login.currentUserId.collectAsState()

            var showingDoctors by remember(activeUserId) { mutableStateOf(false) }
            val deadline by login.expiresAt.collectAsState()

            LaunchedEffect(foreground, deadline) {
                if (foreground) {
                    while (true) {
                        val remaining = login.remainingIdleMillis() ?: break
                        if (remaining > 0) delay(remaining)
                        login.checkExpiry()
                    }
                }
            }

            LaunchedEffect(activeUserId) {
                if (activeUserId != null) {
                    passwordResetSucceeded = false
                    page = AuthPage.Login
                }
            }

            LaunchedEffect(result) {
                if (result is RegistrationResult.Success) {
                    passwordResetSucceeded = false
                    page = AuthPage.RegistrationSuccess
                    registration.clearResult()
                }
            }

            LaunchedEffect(recovery.stage) {
                if (recovery.stage == RecoveryStage.Complete) {
                    passwordResetSucceeded = true
                    login.clearFeedback()
                    page = AuthPage.Login
                    recovery.clearFlow()
                }
            }

            val exitRecovery: () -> Unit = {
                if (!recovery.loading && recovery.stage != RecoveryStage.Complete) {
                    recovery.clearFlow()
                    page = AuthPage.Login
                }
            }

            val returnToLogin: () -> Unit = {
                if (!registration.isSaving && registration.result !is RegistrationResult.Success) {
                    page = AuthPage.Login
                    registration.clearResult()
                }
            }
            val openLoginAfterRegistration: () -> Unit = {
                registration.clearResult()
                login.clearFeedback()
                page = AuthPage.Login
            }
            val returnToWelcome: () -> Unit = {
                if (!login.loading) {
                    login.clearFeedback()
                    passwordResetSucceeded = false
                    page = AuthPage.Welcome
                }
            }
            val logout: () -> Unit = {
                passwordResetSucceeded = false
                page = AuthPage.Login
                login.logout()
            }
            BackHandler(enabled = activeUserId == null && (showRegistrationSuccess || page != AuthPage.Welcome)) {
                when {
                    showRegistrationSuccess -> openLoginAfterRegistration()
                    page == AuthPage.Registration -> returnToLogin()
                    page == AuthPage.Recovery -> exitRecovery()
                    else -> returnToWelcome()
                }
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
                        if (activeUserId != null) {
                            if (foreground) {
                                key(activeUserId) {
                                    val userId = checkNotNull(activeUserId)
                                    if (showingDoctors) {
                                        val doctors = remember(userId) {
                                            DoctorRepository(PhmsDatabase.get(applicationContext).doctorDao(), userId)
                                        }
                                        DoctorsScreen(doctors, onExit = { showingDoctors = false })
                                    } else {
                                        AuthenticatedScreen(
                                            onLogout = logout,
                                            onInteraction = login::recordActivity,
                                            onDoctors = { showingDoctors = true }
                                        )
                                    }
                                }
                            }
                        } else if (showRegistrationSuccess) {
                            // Discard the registration composition immediately, including its password and answer.
                            RegistrationSuccessScreen(onLogin = openLoginAfterRegistration)
                        } else {
                            Crossfade(targetState = page, label = "Authentication screen") { screen ->
                                when (screen) {
                                    AuthPage.Welcome -> WelcomeScreen(
                                        onLogin = { page = AuthPage.Login },
                                        onRegister = { page = AuthPage.Registration }
                                    )
                                    AuthPage.Login -> LoginScreen(
                                        passwordResetSucceeded = passwordResetSucceeded,
                                        loading = login.loading,
                                        result = login.result,
                                        onSubmit = login::submit,
                                        onEdit = login::clearFeedback,
                                        onRestart = login::restart,
                                        onForgotPassword = {
                                            if (!login.loading) {
                                                login.clearFeedback()
                                                recovery.clearFlow()
                                                passwordResetSucceeded = false
                                                page = AuthPage.Recovery
                                            }
                                        },
                                        onBack = returnToWelcome,
                                        onRegister = {
                                            login.clearFeedback()
                                            passwordResetSucceeded = false
                                            page = AuthPage.Registration
                                        }
                                    )
                                    AuthPage.RegistrationSuccess -> Unit
                                    AuthPage.Recovery -> RecoveryScreen(recovery, onExit = exitRecovery)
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
}
