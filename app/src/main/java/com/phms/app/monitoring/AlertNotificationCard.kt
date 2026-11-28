package com.phms.app.monitoring

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal const val NOTIFICATIONS_OFFER =
    "Get a notification on this device when PHMS records a new alert. It never shows readings, names or contacts."
internal const val NOTIFICATIONS_DENIED =
    "Alert notifications are off. You can turn them on in Android settings. New alerts still appear here."
internal const val NOTIFICATIONS_SYSTEM_OFF =
    "Notifications for PHMS alerts are turned off in Android settings. New alerts still appear here."
internal const val NOTIFICATIONS_BEST_EFFORT =
    "Android may delay notifications. They are not sent to your contacts."
internal const val TURN_ON_NOTIFICATIONS = "Turn on notifications"
internal const val OPEN_NOTIFICATION_SETTINGS = "Open notification settings"

/**
 * Stateless notification status for the Alerts screen. Shows nothing when notifications work.
 * [deniedBefore]: the user already declined the runtime request, so only settings can help.
 */
@Composable
internal fun AlertNotificationCard(
    availability: NotificationAvailability,
    deniedBefore: Boolean,
    onTurnOn: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (availability == NotificationAvailability.AVAILABLE) return
    Column(modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (availability) {
            NotificationAvailability.PERMISSION_DENIED -> if (!deniedBefore) {
                Text(NOTIFICATIONS_OFFER, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onTurnOn) { Text(TURN_ON_NOTIFICATIONS) }
            } else {
                Text(NOTIFICATIONS_DENIED, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onOpenSettings) { Text(OPEN_NOTIFICATION_SETTINGS) }
            }
            NotificationAvailability.APP_NOTIFICATIONS_OFF, NotificationAvailability.CHANNEL_BLOCKED -> {
                Text(NOTIFICATIONS_SYSTEM_OFF, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onOpenSettings) { Text(OPEN_NOTIFICATION_SETTINGS) }
            }
            NotificationAvailability.AVAILABLE -> Unit
        }
        Text(NOTIFICATIONS_BEST_EFFORT, style = MaterialTheme.typography.bodySmall)
    }
}

/** Whether the user declined the runtime request on this device (no health data; one flag). */
internal object NotificationPermissionMemory {
    private const val FILE = "phms_notification_permission"
    private const val DECLINED = "declined"

    fun declined(context: Context): Boolean = try {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(DECLINED, false)
    } catch (_: RuntimeException) {
        false
    }

    fun record(context: Context, granted: Boolean) {
        try {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(DECLINED, !granted).apply()
        } catch (_: RuntimeException) {
            // Not remembered: the card may offer the button once more; Android itself limits repeat prompts.
        }
    }
}

/**
 * The card wired to the device: reads availability now and on every resume (the user may have
 * changed settings), asks for POST_NOTIFICATIONS only when the user taps the button and, after a
 * denial (remembered across restarts), offers only Android settings. Resuming waiting deliveries
 * is done by the activity on every resume ([MonitoringWork.resumeIfAllowed]), not by this card.
 */
@Composable
internal fun SystemAlertNotificationCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val notifier = remember(context) { AndroidOwnerNotifier(context.applicationContext) }
    var availability by remember { mutableStateOf(notifier.availability()) }
    var deniedBefore by remember { mutableStateOf(NotificationPermissionMemory.declined(context)) }

    fun refresh() {
        availability = notifier.availability()
        if (availability == NotificationAvailability.AVAILABLE) MonitoringWork.wakeQuietly(context)
    }

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        NotificationPermissionMemory.record(context, granted)
        deniedBefore = !granted
        refresh()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) availability = notifier.availability() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    AlertNotificationCard(
        availability = availability,
        deniedBefore = deniedBefore,
        onTurnOn = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) request.launch(Manifest.permission.POST_NOTIFICATIONS)
        },
        onOpenSettings = { openNotificationSettings(context, availability) },
        modifier = modifier
    )
}

private fun openNotificationSettings(context: Context, availability: NotificationAvailability) {
    val intent = if (availability == NotificationAvailability.CHANNEL_BLOCKED) {
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, MonitoringNotificationText.CHANNEL_ID)
    } else {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // No settings screen on this device; the card stays visible.
    }
}
