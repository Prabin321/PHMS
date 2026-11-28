package com.phms.app

import android.os.Bundle
import android.content.Intent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityCompat
import androidx.core.app.ActivityOptionsCompat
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
import com.phms.app.data.MedicineTypeRepository
import com.phms.app.data.PhmsDatabase
import com.phms.app.features.HealthStore
import com.phms.app.features.DietScreen
import com.phms.app.features.NotesScreen
import com.phms.app.features.SearchScreen
import com.phms.app.features.SearchService
import com.phms.app.features.VitalSignsSearchSource
import com.phms.app.data.CommunicationRepository
import com.phms.app.data.DesigneeHandoffRepository
import com.phms.app.data.DesigneeRepository
import com.phms.app.data.MedicationRepository
import com.phms.app.data.MonitoringRepository
import com.phms.app.data.VitalSignsRepository
import com.phms.app.monitoring.AlertsScreen
import com.phms.app.session.SessionBinding
import com.phms.app.monitoring.MonitoringWork
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.phms.app.vitals.VitalSignsScreen
import com.phms.app.vitals.VitalSignsService
import com.phms.app.ui.theme.PHMSTheme
import com.phms.app.ui.theme.PhmsBackdrop
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay

private enum class AuthPage { Welcome, Login, Registration, Recovery }
private enum class DashboardPage { Medication, Communication, EmergencyContacts, Overview, VitalSigns, Alerts, Doctors, Diet, Notes, Search, Appointments, AddMedicineType, EditRecords, DeleteAccount, ExportData, Settings, CloudBackup }

class MainActivity : ComponentActivity() {
    private val registration by viewModels<RegistrationViewModel>()
    private val login by viewModels<LoginViewModel>()
    private val recovery by viewModels<RecoveryViewModel>()

    private var foreground by mutableStateOf(false)
    // Instance-local collaborators let instrumentation drive the production Activity result path.
    internal var startDriveResolution: (Int, IntentSenderRequest) -> Unit = { code, request ->
        ActivityCompat.startIntentSenderForResult(
            this, request.intentSender, code, request.fillInIntent, request.flagsMask, request.flagsValues, 0, null
        )
    }
    internal var authorizeDrive: (ActivityResultRegistry, (DriveAuthorizationResult) -> Unit) -> Unit =
        { registry, complete -> requestDriveAuthorization(this, registry, complete) }
    internal var runDriveOperation: CloudBackupOperation = { session, action, target, token, authorized, update ->
        runCloudBackupOperation(applicationContext, session.userId, action, target, token, authorized, update)
    }
    private val interruptedBackup by lazy { lastCustomNonConfigurationInstance as? BackupInterruption }

    // Keep Google result intents out of ComponentActivity's saved registry state.
    private val driveResults = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            startDriveResolution(requestCode, input as IntentSenderRequest)
        }
    }
    private val cloudBackup = lazy {
        CloudBackupController(lifecycleScope, login::isCurrentSession, { authorizeDrive(driveResults, it) }) {
            session, action, target, token, authorized, update ->
            runDriveOperation(session, action, target, token, authorized, update)
        }.also { controller -> interruptedBackup?.let(controller::showInterruption) }
    }

    @Deprecated("Retains only session-bound backup interruption metadata during configuration changes.")
    override fun onRetainCustomNonConfigurationInstance(): Any? =
        if (cloudBackup.isInitialized()) cloudBackup.value.interruption() else null

    @Deprecated("Routes the transient Drive authorization result to its Activity-owned registry.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!driveResults.dispatchResult(requestCode, resultCode, data)) {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onDestroy() {
        if (cloudBackup.isInitialized()) cloudBackup.value.abandon()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        login.checkExpiry()
        foreground = true
        // Notification recovery: e.g. back from Android settings with notifications now allowed.
        lifecycleScope.launch(Dispatchers.IO) { MonitoringWork.resumeIfAllowed(applicationContext) }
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

    /**
     * Monitoring Phase 2C: periodic delivery work, the PHMS alerts channel and one wake-up, each
     * independent (see [MonitoringWork.start]). Best effort: never blocks the app.
     */
    private fun startMonitoringDelivery() {
        MonitoringWork.start(applicationContext)
        lifecycleScope.launch(Dispatchers.IO) { MedicationReminders.reconcileQuietly(applicationContext) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        startMonitoringDelivery()
        setContent {
            var page by rememberSaveable { mutableStateOf(AuthPage.Welcome) }
            var loginIdentifier by rememberSaveable { mutableStateOf("") }
            var registrationSucceeded by rememberSaveable { mutableStateOf(false) }
            var passwordResetSucceeded by rememberSaveable { mutableStateOf(false) }
            val result = registration.result
            val registrationJustSaved = result is RegistrationResult.Success
            val showRegistrationSuccess = registrationJustSaved || registrationSucceeded
            val displayedPage = if (registrationJustSaved) AuthPage.Login else page
            val activeUserId by login.currentUserId.collectAsState()
            // After an account deletion, a worker run cancels that account's leftover alert notifications.
            LaunchedEffect(login.deleteAccountResult) {
                if (login.deleteAccountResult == DeleteAccountResult.Deleted) {
                    MonitoringWork.wakeQuietly(applicationContext)
                    MedicationReminders.reconcileQuietly(applicationContext) // Its reminder notifications.
                }
            }

            var dashboardPage by remember(activeUserId) {
                val interruption = interruptedBackup
                mutableStateOf(
                    if (interruption != null && interruption.session.userId == activeUserId &&
                        login.isCurrentSession(interruption.session)
                    ) DashboardPage.CloudBackup else DashboardPage.Overview
                )
            }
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
                    loginIdentifier = ""
                    registrationSucceeded = false
                    passwordResetSucceeded = false
                    page = AuthPage.Login
                }
            }

            LaunchedEffect(result) {
                if (registrationJustSaved) {
                    login.clearFeedback()
                    registrationSucceeded = true
                    passwordResetSucceeded = false
                    page = AuthPage.Login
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
            val leaveLogin: () -> Unit = {
                login.clearFeedback()
                loginIdentifier = ""
                registrationSucceeded = false
                passwordResetSucceeded = false
            }
            val returnToWelcome: () -> Unit = {
                if (!login.loading) {
                    leaveLogin()
                    page = AuthPage.Welcome
                }
            }
            val openRecovery: () -> Unit = {
                if (!login.loading) {
                    leaveLogin()
                    recovery.clearFlow()
                    page = AuthPage.Recovery
                }
            }
            val logout: () -> Unit = {
                passwordResetSucceeded = false
                page = AuthPage.Login
                login.logout()
            }
            BackHandler(enabled = activeUserId == null && displayedPage != AuthPage.Welcome) {
                when (displayedPage) {
                    AuthPage.Registration -> returnToLogin()
                    AuthPage.Recovery -> exitRecovery()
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
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                ) { padding ->
                    PhmsBackdrop {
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
                                    val sessionStamp = remember(userId) { login.sessionStamp(userId) }
                                    val currentSession = { login.isCurrentSession(sessionStamp) }
                                    val healthStore = remember(userId) {
                                        HealthStore(PhmsDatabase.get(applicationContext), userId, currentSession)
                                    }
                                    var notesAuthor by remember(userId) { mutableStateOf("") }
                                    LaunchedEffect(userId) {
                                        val account = PhmsDatabase.get(applicationContext).userDao().findById(userId)
                                        notesAuthor = account?.let { "${it.firstName} ${it.lastName}".trim() }.orEmpty()
                                    }
                                    when (dashboardPage) {
                                        DashboardPage.Medication -> {
                                            // Bound to this login only; a new login (even to the same account) recreates it.
                                            val medication = remember(userId) {
                                                SessionBinding.of(login, userId)?.let { MedicationRepository(PhmsDatabase.get(applicationContext), it) }
                                            }
                                            if (medication != null) {
                                                MedicationScreen(
                                                    medication,
                                                    onExit = { dashboardPage = DashboardPage.Overview },
                                                    reminders = { ReminderControls.android(applicationContext) }
                                                )
                                            }
                                        }
                                        DashboardPage.Communication -> {
                                            val communication = remember(userId) {
                                                SessionBinding.of(login, userId)?.let { CommunicationRepository(PhmsDatabase.get(applicationContext), it) }
                                            }
                                            if (communication != null) {
                                                CommunicationScreen(communication, onExit = { dashboardPage = DashboardPage.Overview })
                                            }
                                        }
                                        DashboardPage.EmergencyContacts -> {
                                            // Bound to this login only; a new login (even to the same account) recreates it.
                                            val contacts = remember(userId) {
                                                SessionBinding.of(login, userId)?.let { DesigneeRepository(PhmsDatabase.get(applicationContext), it) }
                                            }
                                            if (contacts != null) {
                                                EmergencyContactsScreen(contacts, onExit = { dashboardPage = DashboardPage.Overview })
                                            }
                                        }
                                        DashboardPage.VitalSigns -> {
                                            // Bound to this login only; a new login (even to the same account) recreates it.
                                            val vitals = remember(userId) {
                                                SessionBinding.of(login, userId)?.let { binding ->
                                                    VitalSignsService(
                                                        VitalSignsRepository(PhmsDatabase.get(applicationContext), binding),
                                                        MonitoringWork.wakeUpHandoff(applicationContext) // Called after commit only.
                                                    )
                                                }
                                            }
                                            if (vitals != null) {
                                                VitalSignsScreen(vitals, onExit = { dashboardPage = DashboardPage.Overview })
                                            }
                                        }
                                        DashboardPage.Alerts -> {
                                            // Bound to this login only; a new login (even to the same account) recreates it.
                                            val alerts = remember(userId) {
                                                SessionBinding.of(login, userId)?.let { binding ->
                                                    MonitoringRepository(PhmsDatabase.get(applicationContext), binding)
                                                }
                                            }
                                            val handoffs = remember(userId) {
                                                SessionBinding.of(login, userId)?.let { binding ->
                                                    DesigneeHandoffRepository(PhmsDatabase.get(applicationContext), binding)
                                                }
                                            }
                                            if (alerts != null) {
                                                AlertsScreen(
                                                    alerts,
                                                    onExit = { dashboardPage = DashboardPage.Overview },
                                                    onReadStateCommitted = { MonitoringWork.wakeQuietly(applicationContext) },
                                                    handoffs = handoffs
                                                )
                                            }
                                        }
                                        DashboardPage.Diet -> {
                                            DietScreen(healthStore, userId.toString(), onExit = { dashboardPage = DashboardPage.Overview })
                                        }
                                        DashboardPage.Notes -> {
                                            NotesScreen(healthStore, userId.toString(), notesAuthor, onExit = { dashboardPage = DashboardPage.Overview })
                                        }
                                        DashboardPage.Appointments -> {
                                            NotesScreen(healthStore, userId.toString(), notesAuthor,
                                                onExit = { dashboardPage = DashboardPage.Overview }, appointmentsOnly = true)
                                        }
                                        DashboardPage.Search -> {
                                            val binding = remember(sessionStamp) { SessionBinding.of(login, userId) }
                                            if (binding != null) {
                                                val service = remember(binding, healthStore) {
                                                    val database = PhmsDatabase.get(applicationContext)
                                                    SearchService(
                                                        healthStore, null,
                                                        medicationHistory = { owner ->
                                                            if (owner != userId.toString() || !currentSession()) emptyList() else
                                                                database.careDao().taken(userId).map { record ->
                                                                    com.phms.app.features.TakenDose(record.title, java.time.Instant.ofEpochMilli(record.status.substringAfterLast(" @ ").toLongOrNull() ?: record.created).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime())
                                                                }
                                                        },
                                                        vitalSigns = VitalSignsSearchSource(VitalSignsRepository(database, binding))::results
                                                    )
                                                }
                                                SearchScreen(service, binding, onExit = { dashboardPage = DashboardPage.Overview })
                                            }
                                        }
                                        DashboardPage.Doctors -> {
                                            val doctors = remember(userId) {
                                                DoctorRepository(PhmsDatabase.get(applicationContext).doctorDao(), userId, currentSession)
                                            }
                                            DoctorsScreen(doctors, onExit = { dashboardPage = DashboardPage.Overview })
                                        }
                                        DashboardPage.AddMedicineType -> {
                                            val medicineTypes = remember(userId) {
                                                MedicineTypeRepository(PhmsDatabase.get(applicationContext), userId, currentSession)
                                            }
                                            AddMedicineTypeScreen(
                                                medicineTypes,
                                                onExit = { dashboardPage = DashboardPage.Overview }
                                            )
                                        }
                                        DashboardPage.CloudBackup -> CloudBackupScreen(
                                            userId = userId,
                                            state = cloudBackup.value.stateFor(sessionStamp),
                                            request = { action, target ->
                                                if (foreground && sessionStamp != null) {
                                                    cloudBackup.value.request(sessionStamp, action, target)
                                                }
                                            },
                                            onExit = {
                                                sessionStamp?.let(cloudBackup.value::leave)
                                                dashboardPage = DashboardPage.Settings
                                            }
                                        )
                                        DashboardPage.Settings -> SettingsScreen(
                                            onExport = { dashboardPage = DashboardPage.ExportData },
                                            onCloudBackup = { dashboardPage = DashboardPage.CloudBackup },
                                            onDeleteAccount = {
                                                login.clearDeleteResult()
                                                dashboardPage = DashboardPage.DeleteAccount
                                            },
                                            onExit = { dashboardPage = DashboardPage.Overview }
                                        )
                                        DashboardPage.ExportData -> ExportDataScreen(
                                            userId = userId,
                                            isStillSignedIn = currentSession,
                                            onExit = { dashboardPage = DashboardPage.Overview }
                                        )
                                        DashboardPage.DeleteAccount -> DeleteAccountScreen(
                                            login = login,
                                            onExit = { login.clearDeleteResult(); dashboardPage = DashboardPage.Overview }
                                        )
                                        DashboardPage.EditRecords -> {
                                            val database = PhmsDatabase.get(applicationContext)
                                            val doctorRepository = remember(userId) {
                                                DoctorRepository(database.doctorDao(), userId, currentSession)
                                            }
                                            val typeRepository = remember(userId) {
                                                MedicineTypeRepository(database, userId, currentSession)
                                            }
                                            EditRecordsScreen(
                                                doctorsRepository = doctorRepository,
                                                typesRepository = typeRepository,
                                                onExit = { dashboardPage = DashboardPage.Overview }
                                            )
                                        }
                                        DashboardPage.Overview -> AuthenticatedScreen(
                                            userName = notesAuthor.substringBefore(' ').trim(),
                                            onLogout = logout,
                                            onInteraction = login::recordActivity,
                                            onVitalSigns = { dashboardPage = DashboardPage.VitalSigns },
                                            onMedication = { dashboardPage = DashboardPage.Medication },
                                            onCommunication = { dashboardPage = DashboardPage.Communication },
                                            onEmergencyContacts = { dashboardPage = DashboardPage.EmergencyContacts },
                                            onAlerts = { dashboardPage = DashboardPage.Alerts },
                                            onDoctors = { dashboardPage = DashboardPage.Doctors },
                                            onDiet = { dashboardPage = DashboardPage.Diet },
                                            onNotes = { dashboardPage = DashboardPage.Notes },
                                            onSearch = { dashboardPage = DashboardPage.Search },
                                            onAppointments = { dashboardPage = DashboardPage.Appointments },
                                            onAddMedicineType = { dashboardPage = DashboardPage.AddMedicineType },
                                            onEditRecords = { dashboardPage = DashboardPage.EditRecords },
                                            onExportData = { dashboardPage = DashboardPage.ExportData },
                                            onCloudBackup = { dashboardPage = DashboardPage.CloudBackup },
                                            onSettings = { dashboardPage = DashboardPage.Settings }
                                        )
                                    }
                                }
                            }
                        } else {
                            // Reset the transition on a successful save so the old form is disposed immediately.
                            key(showRegistrationSuccess) {
                                Crossfade(targetState = displayedPage, label = "Authentication screen") { screen ->
                                    when (screen) {
                                        AuthPage.Welcome -> WelcomeScreen(
                                            onLogin = { page = AuthPage.Login },
                                            onRegister = { page = AuthPage.Registration }
                                        )
                                        AuthPage.Login -> {
                                            val loginResult = login.result
                                            if (loginResult.loginOperationEnded) {
                                                LoginOperationEndedScreen(
                                                    rejected = loginResult is LoginResult.Rejected,
                                                    restarting = login.loading,
                                                    restartFailed = login.restartFailed,
                                                    onRestart = { login.restart(loginIdentifier) },
                                                    onForgotPassword = openRecovery,
                                                    onBack = returnToWelcome
                                                )
                                            } else {
                                                LoginScreen(
                                                    identifier = loginIdentifier,
                                                    onIdentifierChange = { loginIdentifier = it },
                                                    registrationSucceeded = showRegistrationSuccess,
                                                    passwordResetSucceeded = passwordResetSucceeded,
                                                    loading = login.loading,
                                                    result = loginResult,
                                                    onSubmit = login::submit,
                                                    onEdit = login::clearFeedback,
                                                    onForgotPassword = openRecovery,
                                                    onBack = returnToWelcome,
                                                    onRegister = {
                                                        leaveLogin()
                                                        page = AuthPage.Registration
                                                    }
                                                )
                                            }
                                        }
                                        AuthPage.Recovery -> RecoveryScreen(recovery, onExit = exitRecovery)
                                        AuthPage.Registration -> RegistrationScreen(
                                            saving = registration.isSaving,
                                            saveFailed = result != null,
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
    }
}
