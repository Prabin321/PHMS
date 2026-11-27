package com.phms.app.monitoring

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.phms.app.data.MonitoringRepository
import com.phms.app.phmsContentPanel
import java.time.ZoneId
import kotlinx.coroutines.launch

internal const val ALERTS_SESSION_ENDED = "Your session ended. Please sign in again."
internal const val ALERT_UPDATE_FAILED = "Could not update the alert. Please try again."
internal const val ALERTS_NOTE =
    "Alerts are kept on this device. Alerts to your contacts are not sent yet: Communication is not available."

/**
 * Alerts (MON-004, proposed Room v10). Records come only from the session-bound
 * [MonitoringRepository] through a [com.phms.app.session.SessionDisplay]; nothing protected is
 * kept in remembered state. Once the login ends, only the session-ended panel is shown.
 */
@Composable
internal fun AlertsScreen(
    repository: MonitoringRepository,
    onExit: () -> Unit,
    nowMillis: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
    /** Device notification status and permission request (Phase 2C); replaceable in tests. */
    notificationCard: @Composable () -> Unit = { SystemAlertNotificationCard() },
    /**
     * Called after a seen or dismiss change has committed (never before), so the app can request a
     * coalesced cleanup run that cancels that alert's notification.
     */
    onReadStateCommitted: () -> Unit = {}
) {
    val display = remember(repository) { repository.newDisplay() }
    LaunchedEffect(display) { display.collectFrom(repository.observeAlerts()) }
    display.state.collectAsState(initial = null).value // Recompose only; render displayed().

    if (!repository.isSessionCurrent()) {
        Column(Modifier.fillMaxWidth().padding(16.dp).phmsContentPanel().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Alerts", style = MaterialTheme.typography.headlineMedium)
            Text(ALERTS_SESSION_ENDED, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onExit) { Text("Exit screen") }
        }
        return
    }

    var showDismissed by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onExit)

    fun change(action: suspend () -> MonitoringRepository.ReadChange) {
        message = null
        scope.launch {
            message = try {
                when (action()) {
                    MonitoringRepository.ReadChange.Changed -> {
                        onReadStateCommitted()
                        null
                    }
                    MonitoringRepository.ReadChange.Unchanged -> null
                    MonitoringRepository.ReadChange.NotFound, MonitoringRepository.ReadChange.Conflict -> ALERT_UPDATE_FAILED
                }
            } catch (_: IllegalStateException) {
                ALERTS_SESSION_ENDED
            } catch (_: android.database.sqlite.SQLiteException) {
                ALERT_UPDATE_FAILED
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 12.dp).phmsContentPanel().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Monitoring", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text("Alerts", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Text(ALERTS_NOTE, style = MaterialTheme.typography.bodySmall)
            notificationCard()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = showDismissed, onClick = { showDismissed = !showDismissed }, label = { Text("Show dismissed") })
            }
            message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
        }
        AlertsList(
            items = AlertPresentation.list(repository.userId, display.displayed(), zone, includeDismissed = showDismissed),
            onMarkSeen = { id -> change { repository.markSeen(id, nowMillis()) } },
            onDismiss = { id -> change { repository.dismiss(id, nowMillis()) } },
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onExit, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Back to Dashboard") }
    }
}
