package com.phms.app.monitoring

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Button
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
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
import com.phms.app.data.DesigneeHandoffRepository
import com.phms.app.data.MonitoringRepository
import com.phms.app.phmsContentPanel
import java.time.ZoneId
import kotlinx.coroutines.launch

internal const val ALERTS_SESSION_ENDED = "Your session ended. Please sign in again."
internal const val ALERT_UPDATE_FAILED = "Could not update the alert. Please try again."
internal const val ALERTS_NOTE =
    "Alerts are kept on this device. PHMS never sends messages to your contacts by itself."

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
    onReadStateCommitted: () -> Unit = {},
    /** Designee Stage 4: this login's emergency-contact handoffs; null hides the section. */
    handoffs: DesigneeHandoffRepository? = null,
    /** Opens a composer from the foreground Activity (replaceable in tests); null when there is none. */
    composer: @Composable () -> ComposerLauncher? = { rememberActivityComposer() }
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
        if (handoffs != null) {
            HandoffSection(handoffs, composer(), showDismissed, zone, nowMillis)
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

/** The foreground Activity's composer launcher (never an application context, so never from the background). */
@Composable
internal fun rememberActivityComposer(): ComposerLauncher? {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember(context) {
        var current: android.content.Context? = context
        while (current is android.content.ContextWrapper && current !is android.app.Activity) current = current.baseContext
        (current as? android.app.Activity)?.let(::AndroidComposerLauncher)
    }
}

/**
 * Designee Stage 4: this account's emergency-contact handoffs. A tap opens the device's own
 * messaging or email app with the prepared message (never automatically); one request at a time.
 */
@Composable
private fun HandoffSection(
    repository: DesigneeHandoffRepository,
    launcher: ComposerLauncher?,
    showDismissed: Boolean,
    zone: ZoneId,
    nowMillis: () -> Long
) {
    val display = remember(repository) { repository.newDisplay() }
    LaunchedEffect(display) { display.collectFrom(repository.observeHandoffs()) }
    display.state.collectAsState(initial = null).value // Recompose only.
    var opening by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    /** Bumped when time alone may change a row (lease end, 24-hour window) and on every resume. */
    var tick by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    suspend fun expireQuietly() {
        try {
            repository.expireStale()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // Shown as expired anyway; the next visit or tap finalizes it.
        }
    }
    LaunchedEffect(repository) { expireQuietly() }
    // Returning to PHMS (for example from the composer, or after the app was in the background) re-evaluates every row.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, repository) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                tick++
                scope.launch { expireQuietly() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val entries = display.displayed()
    val now = tick.let { nowMillis() } // Read after tick so a tick recomputes every row.
    val nextChange = entries.mapNotNull { DesigneeHandoffPresentation.nextChangeAt(it.record, it.alert, now) }.minOrNull()
    LaunchedEffect(nextChange, tick) {
        if (nextChange != null) {
            // Wake at the next deadline, re-checking at least every second (the clock may be adjusted).
            kotlinx.coroutines.delay((nextChange - nowMillis()).coerceIn(50L, 1_000L))
            tick++
        }
    }
    val items = entries
        .map { DesigneeHandoffPresentation.item(it.deliveryId, it.record, it.alert, it.contactName, now, zone) to it.record.identity.channel }
        .filter { (item, _) -> showDismissed || !item.alertDismissed || item.action != null }
    if (items.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp).phmsContentPanel().padding(16.dp)
            .heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(HANDOFFS_HEADING, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text(HANDOFFS_NOTE, style = MaterialTheme.typography.bodySmall)
        result?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.primary) }
        for ((item, channel) in items) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, style = MaterialTheme.typography.bodyLarge)
                Text("For: ${item.alertTitle} (${item.alertTime})", style = MaterialTheme.typography.bodySmall)
                Text(item.status, style = MaterialTheme.typography.bodyMedium)
                item.action?.let { label ->
                    Button(
                        enabled = !opening && launcher != null,
                        onClick = {
                            if (opening || launcher == null) return@Button
                            opening = true
                            result = null
                            scope.launch {
                                result = try {
                                    val outcome = repository.handOff(item.deliveryId, launcher)
                                    if (!repository.isSessionCurrent()) HANDOFF_SESSION_ENDED else DesigneeHandoffPresentation.message(outcome, channel)
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: IllegalStateException) {
                                    HANDOFF_SESSION_ENDED
                                } catch (_: RuntimeException) {
                                    DesigneeHandoffPresentation.message(HandoffResult.StorageFailure, channel)
                                } finally {
                                    opening = false
                                    tick++
                                }
                            }
                        }
                    ) { Text(label) }
                }
            }
        }
    }
}
