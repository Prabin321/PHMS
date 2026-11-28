package com.phms.app.monitoring

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.phms.app.MainActivity
import com.phms.app.R

/*
 * Monitoring Phase 2C: owner-local device notifications (MON-004). Posting is best effort:
 * Android may delay background work, the user may block notifications at any time, and a
 * successful post never proves the user saw it. Every notification has the same generic text
 * (MonitoringNotificationText): no reading, unit, limit, medicine, contact, name or database key.
 * The tap intent carries no extras and opens the app's normal sign-in / session flow.
 */

/** Whether a PHMS alert notification can be posted right now, and if not, what the user must change. */
internal enum class NotificationAvailability {
    AVAILABLE,
    /** Android 13+ and POST_NOTIFICATIONS is not granted. */
    PERMISSION_DENIED,
    /** Notifications are turned off for the whole app in system settings. */
    APP_NOTIFICATIONS_OFF,
    /** The PHMS alerts channel is blocked (importance NONE). */
    CHANNEL_BLOCKED;

    companion object {
        /** IMPORTANCE_NONE (android.app.NotificationManager), kept here so this rule is plain JVM logic. */
        const val IMPORTANCE_NONE = 0
        const val TIRAMISU = 33

        fun from(sdkInt: Int, permissionGranted: Boolean, appNotificationsEnabled: Boolean, channelImportance: Int?): NotificationAvailability =
            when {
                sdkInt >= TIRAMISU && !permissionGranted -> PERMISSION_DENIED
                !appNotificationsEnabled -> APP_NOTIFICATIONS_OFF
                channelImportance == IMPORTANCE_NONE -> CHANNEL_BLOCKED
                else -> AVAILABLE
            }
    }
}

/** Result of one post. Only [Posted] may complete a delivery; it means "handed to Android", not "seen". */
internal enum class PostResult {
    Posted,
    /** Permission, app or channel blocked at post time: needs user action, not a blind retry. */
    Blocked,
    /** The notification service failed; may work later. */
    TransientFailure
}

/**
 * The device-notification boundary used by the delivery processor (injectable for tests). Every
 * operation identifies a notification by its full delivery id ([OwnerNotifications.tag]).
 */
internal interface OwnerNotifier {
    fun availability(): NotificationAvailability

    /** Posts the generic PHMS alert notification for delivery [deliveryId]. Never throws. */
    fun post(deliveryId: Long): PostResult

    /** Delivery ids of PHMS alert notifications currently shown. */
    fun activeDeliveryIds(): Set<Long>

    fun cancel(deliveryId: Long)
}

internal object OwnerNotifications {
    /** Prefix of every PHMS alert notification tag. */
    const val TAG_PREFIX = LocalNotificationPlan.TAG + ":"
    /** Fixed Android notification id; the tag alone identifies the delivery. */
    const val NOTIFICATION_ID = 1
    const val GROUP = "phms-monitoring-alerts"
    const val CHANNEL_NAME = "PHMS alerts"
    const val CHANNEL_DESCRIPTION = "Tells you when PHMS records a new alert. Details are shown only after you sign in."

    /**
     * Lossless identity: one notification per delivery, tagged `phms-monitoring:{full delivery id}`
     * with the fixed id [NOTIFICATION_ID]. Distinct deliveries (and so alerts and accounts) can never
     * share a notification, and a re-post of the same delivery replaces itself instead of stacking.
     * The tag holds only the opaque delivery row id (never shown): no owner, alert type or health data.
     * It is derived from the persisted row, so it is the same after a process restart.
     */
    fun tag(deliveryId: Long): String {
        require(deliveryId > 0) { "Invalid delivery" }
        return TAG_PREFIX + deliveryId
    }

    /** The delivery id in a PHMS tag, or null for any other tag (exact inverse of [tag]). */
    fun deliveryIdOf(tag: String?): Long? {
        if (tag == null || !tag.startsWith(TAG_PREFIX)) return null
        val digits = tag.substring(TAG_PREFIX.length)
        if (digits.isEmpty() || digits.length > 19 || !digits.all { it in '0'..'9' } || digits.startsWith("0")) return null
        return digits.toLongOrNull()?.takeIf { it > 0 }
    }

    /** Creates or refreshes the PHMS alerts channel (idempotent; the user's own channel settings are kept by Android). */
    fun ensureChannel(context: Context) {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(MonitoringNotificationText.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(CHANNEL_NAME)
                .setDescription(CHANNEL_DESCRIPTION)
                .build()
        )
    }

    /**
     * What a tap opens: the app exactly as the launcher does. No extras and no data, so no alert,
     * owner or key; the app shows sign-in, or the signed-in account's own dashboard.
     */
    fun launchIntent(context: Context): Intent = Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    /** Immutable, so no other app can fill in or redirect it. */
    fun tapIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 0, launchIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/** Device notification settings, read fresh each time. */
internal interface NotificationSettings {
    val sdkInt: Int
    fun permissionGranted(): Boolean
    fun appNotificationsEnabled(): Boolean
    /** The PHMS alerts channel importance, or null if the channel does not exist. */
    fun channelImportance(): Int?
}

internal class SystemNotificationSettings(private val context: Context) : NotificationSettings {
    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun permissionGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun appNotificationsEnabled(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    override fun channelImportance(): Int? =
        NotificationManagerCompat.from(context).getNotificationChannelCompat(MonitoringNotificationText.CHANNEL_ID)?.importance
}

/** Posts through Android's NotificationManager. */
internal class AndroidOwnerNotifier(
    private val context: Context,
    private val settings: NotificationSettings = SystemNotificationSettings(context)
) : OwnerNotifier {
    private val manager get() = NotificationManagerCompat.from(context)

    override fun availability(): NotificationAvailability {
        OwnerNotifications.ensureChannel(context)
        return NotificationAvailability.from(settings.sdkInt, settings.permissionGranted(), settings.appNotificationsEnabled(), settings.channelImportance())
    }

    override fun post(deliveryId: Long): PostResult = try {
        if (availability() != NotificationAvailability.AVAILABLE) {
            PostResult.Blocked
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            PostResult.Blocked
        } else {
            manager.notify(OwnerNotifications.tag(deliveryId), OwnerNotifications.NOTIFICATION_ID, build())
            PostResult.Posted
        }
    } catch (_: SecurityException) {
        PostResult.Blocked // Permission revoked between the check and the post.
    } catch (_: RuntimeException) {
        PostResult.TransientFailure // e.g. the notification service is unavailable.
    }

    override fun activeDeliveryIds(): Set<Long> = try {
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.id == OwnerNotifications.NOTIFICATION_ID }
            .mapNotNull { OwnerNotifications.deliveryIdOf(it.tag) }.toSet()
    } catch (_: RuntimeException) {
        emptySet()
    }

    override fun cancel(deliveryId: Long) {
        try {
            manager.cancel(OwnerNotifications.tag(deliveryId), OwnerNotifications.NOTIFICATION_ID)
        } catch (_: RuntimeException) {
            // Best effort; the next run tries again.
        }
    }

    private fun build() = NotificationCompat.Builder(context, MonitoringNotificationText.CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_phms_alert)
        .setContentTitle(MonitoringNotificationText.TITLE)
        .setContentText(MonitoringNotificationText.BODY)
        .setContentIntent(OwnerNotifications.tapIntent(context))
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .setGroup(OwnerNotifications.GROUP)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(
            NotificationCompat.Builder(context, MonitoringNotificationText.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_phms_alert)
                .setContentTitle(MonitoringNotificationText.TITLE)
                .setContentText(MonitoringNotificationText.BODY)
                .build()
        )
        .build()
}
