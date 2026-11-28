package com.phms.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.phms.app.data.CareRecord
import com.phms.app.data.DoseInteractionChecks
import com.phms.app.data.MedicationDoses
import com.phms.app.data.MedicationReminderPolicy
import com.phms.app.data.PhmsDatabase
import com.phms.app.data.ReminderSchedule
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.InteractionSource
import com.phms.app.monitoring.MonitoringWork
import com.phms.app.monitoring.OwnerNotifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/*
 * MED-003 / MED-005 medication reminders (Mark's module), integrated with Monitoring.
 * AlarmManager (inexact, allowed while idle) wakes the app at each dose time and every
 * [MedicationReminderPolicy.INTERVAL_MILLIS]; [MedicationReminderEngine] decides what to do from
 * the persisted dose row only (no session, no ids or values in intents, generic notification text).
 * Android may deliver alarms late; no reminder timing is guaranteed.
 */

/** Result of handing one reminder to Android. Only [Posted] counts as a sent reminder. */
internal enum class ReminderPost {
    /** Accepted by NotificationManager; this does not prove the user saw it. */
    Posted,
    /** Refused: permission revoked, app or channel notifications off. */
    Blocked,
    /** The notification service failed. */
    Failed
}

/** Showing and clearing the generic reminder notification (injectable for tests). */
internal interface ReminderNotifier {
    fun canNotify(): Boolean
    fun show(doseId: Long): ReminderPost
    fun cancel(doseId: Long)
    fun activeDoseIds(): Set<Long>
}

/** Arming the next wake-up for a dose (injectable for tests). Idempotent: one alarm per dose, replaced. */
internal interface ReminderAlarms {
    fun schedule(doseId: Long, atMillis: Long)
}

/**
 * Background reminder decisions for one dose (MED-003 / MED-005). Room is authoritative: every
 * decision reads the stored row, whose owner is the persisted `userId` (no session). Posting a
 * reminder is a four-step sequence, because the database update and Android's post cannot be atomic:
 *
 * 1. **Reserve** (compare-and-set on the row): only one callback at a time may post; the alarm for
 *    the next attempt is armed immediately, so a crash at any later step is recovered.
 * 2. **Recheck** immediately before posting: the dose still exists, is still open, its account still
 *    exists, and the reservation is still this callback's. Otherwise nothing is posted.
 * 3. **Post**: [ReminderNotifier.show] returns [ReminderPost].
 * 4. **Finalize** (compare-and-set on the reservation): only an accepted post increments the count;
 *    a refused or failed post releases the reservation and counts nothing. If the dose changed while
 *    posting (taken, missed, deleted), the posted notification is cancelled.
 *
 * Interruptions: a crash after (1) leaves a reservation that times out and is retaken; after (3), an
 * accepted but uncounted reminder (the next attempt re-posts under the same tag and counts it), so
 * the count can only be low, never falsely exhausted. Between the final recheck and Android's post
 * the dose can still be finished elsewhere; the notification is then cancelled at (4) or by
 * reconciliation.
 */
internal class MedicationReminderEngine(
    private val database: PhmsDatabase,
    private val notifier: ReminderNotifier,
    private val alarms: ReminderAlarms,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val intervalMillis: Long = MedicationReminderPolicy.INTERVAL_MILLIS,
    /** Called after a missed-dose transition committed (wakes the Monitoring delivery worker). */
    private val onMonitoringEvent: () -> Unit = {},
    /** Test seam: runs after the reservation is saved, before the final recheck (crashes, races). */
    private val afterReservation: suspend (doseId: Long) -> Unit = {},
    /** MON-002 interaction data (demonstration only); replaceable. */
    interactions: InteractionSource = DemoInteractionSource
) {
    private val doseChecks = DoseInteractionChecks(database, interactions)
    enum class Outcome {
        GONE, NOT_OPEN, MALFORMED, NOT_YET, RACED, WAITING_FOR_NOTIFICATIONS,
        REMINDED, NOT_POSTED_BLOCKED, NOT_POSTED_FAILED, MISSED, OVERDUE
    }

    private val dao = database.careDao()

    suspend fun fire(doseId: Long): Outcome {
        val found = dao.byId(doseId)
        if (found == null || found.kind != MedicationDoses.KIND || database.userDao().findById(found.userId) == null) {
            notifier.cancel(doseId) // Account deleted, or not a dose: nothing more ever happens for it.
            return Outcome.GONE
        }
        val now = nowMillis()
        runDoseCheck(doseId, now) // MON-001 -> MON-002: durable, in any status, before and independent of any notification.
        val record = dao.byId(doseId) ?: run { notifier.cancel(doseId); return Outcome.GONE } // Re-read: the check may have updated it.
        if (record.status != MedicationDoses.RECORDED) {
            notifier.cancel(doseId)
            return Outcome.NOT_OPEN
        }
        val schedule = ReminderSchedule.decode(record.details) ?: return Outcome.MALFORMED // Kept for manual review; never reminded.
        if (now < record.created) return arm(doseId, record.created, Outcome.NOT_YET)
        val last = schedule.lastReminderAt
        val nextReminderAt = last?.let { MedicationReminderPolicy.plus(it, intervalMillis) }
        if (schedule.remindersSent >= MedicationReminderPolicy.MAX_REMINDERS) {
            // MED-005: five accepted reminders; missed once the interval after the fifth has passed unanswered.
            return if (nextReminderAt != null && now < nextReminderAt) arm(doseId, nextReminderAt, Outcome.NOT_YET)
            else finish(record, MedicationDoses.MISSED_UNACKNOWLEDGED, now, Outcome.MISSED)
        }
        if (now >= MedicationReminderPolicy.plus(record.created, MedicationReminderPolicy.OVERDUE_LIMIT_MILLIS)) {
            // Fewer than five reminders were ever delivered: overdue, not missed (no Monitoring event).
            return finish(record, MedicationDoses.OVERDUE_REMINDERS_NOT_DELIVERED, now, Outcome.OVERDUE)
        }
        if (nextReminderAt != null && now < nextReminderAt) return arm(doseId, nextReminderAt, Outcome.NOT_YET) // Duplicate or early alarm.
        val held = schedule.reservedAt?.let { MedicationReminderPolicy.plus(it, MedicationReminderPolicy.RESERVATION_TIMEOUT_MILLIS) }
        if (held != null && now < held) return arm(doseId, held, Outcome.RACED) // Another callback is posting right now.
        if (!notifier.canNotify()) {
            // Nothing is counted while blocked; check again later (the periodic worker also re-arms).
            return arm(doseId, MedicationReminderPolicy.plus(now, MedicationReminderPolicy.BLOCKED_RECHECK_MILLIS), Outcome.WAITING_FOR_NOTIFICATIONS)
        }

        // 1. Reserve.
        val reserved = schedule.copy(reservation = java.util.UUID.randomUUID().toString(), reservedAt = now).encode()
        if (dao.updateDetails(doseId, record.details, reserved) != 1) return Outcome.RACED
        alarms.schedule(doseId, MedicationReminderPolicy.plus(now, intervalMillis)) // Recovery if anything below is interrupted.
        afterReservation(doseId)

        // 2. Recheck immediately before posting.
        val current = dao.byId(doseId)
        if (current == null || database.userDao().findById(current.userId) == null) return Outcome.GONE
        if (current.status != MedicationDoses.RECORDED) return Outcome.NOT_OPEN
        if (current.details != reserved) return Outcome.RACED // Another callback took over an abandoned reservation.

        // 3. Post.
        val posted = notifier.show(doseId)

        // 4. Finalize: only an accepted post counts.
        val held2 = ReminderSchedule.decode(reserved)!!.copy(reservation = null, reservedAt = null)
        val final = if (posted == ReminderPost.Posted) held2.copy(remindersSent = held2.remindersSent + 1, lastReminderAt = now) else held2
        if (dao.updateDetails(doseId, reserved, final.encode()) != 1) {
            // The dose changed while posting (taken, missed, deleted, or reservation taken over).
            val latest = dao.byId(doseId)
            if (latest == null || latest.status != MedicationDoses.RECORDED) notifier.cancel(doseId)
            return if (latest == null) Outcome.GONE else if (latest.status != MedicationDoses.RECORDED) Outcome.NOT_OPEN else Outcome.RACED
        }
        return when (posted) {
            ReminderPost.Posted -> Outcome.REMINDED
            ReminderPost.Blocked ->
                arm(doseId, MedicationReminderPolicy.plus(now, MedicationReminderPolicy.BLOCKED_RECHECK_MILLIS), Outcome.NOT_POSTED_BLOCKED)
            ReminderPost.Failed -> Outcome.NOT_POSTED_FAILED // Retried at the alarm armed in step 1.
        }
    }

    /**
     * The dose's durable MON-001 / MON-002 check ([DoseInteractionChecks]). It never blocks the
     * reminder lifecycle: a storage failure leaves the check pending in the row (retried by the next
     * callback or the sweep) and is logged without ids or names.
     */
    private suspend fun runDoseCheck(doseId: Long, now: Long) {
        val recorded = try {
            doseChecks.run(doseId, now).recorded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            MedicationReminders.logFailure()
            0
        }
        if (recorded > 0) onMonitoringEvent()
    }

    /**
     * Recovery of every due dose-time check of every account, whatever the dose's status (it may
     * have been taken or missed before its alarm ran). Runs at app start, after boot and from the
     * periodic background worker. Idempotent. Returns how many conflict events it recorded.
     */
    suspend fun sweepDoseChecks(): Int {
        val recorded = doseChecks.sweep(nowMillis())
        if (recorded > 0) onMonitoringEvent()
        return recorded
    }

    private fun arm(doseId: Long, at: Long, outcome: Outcome): Outcome {
        alarms.schedule(doseId, at)
        return outcome
    }

    private suspend fun finish(record: CareRecord, status: String, now: Long, outcome: Outcome): Outcome =
        when (val result = MedicationDoses.finish(database, record.id, record.userId, status, now)) {
            is MedicationDoses.Finish.Done -> {
                notifier.cancel(record.id)
                result.next?.let { alarms.schedule(it.id, it.created) }
                if (status in MedicationDoses.MISSED_STATUSES) onMonitoringEvent()
                outcome
            }
            MedicationDoses.Finish.AlreadyFinished -> Outcome.RACED
            MedicationDoses.Finish.NotFound -> Outcome.GONE
        }

    /** When an open dose should next be looked at, from its stored state only. */
    fun wakeAt(record: CareRecord, schedule: ReminderSchedule, now: Long): Long {
        if (now < record.created) return record.created
        val held = schedule.reservedAt?.let { MedicationReminderPolicy.plus(it, MedicationReminderPolicy.RESERVATION_TIMEOUT_MILLIS) }
        val next = schedule.lastReminderAt?.let { MedicationReminderPolicy.plus(it, intervalMillis) }
        return maxOf(now, held ?: now, next ?: now)
    }

    /**
     * Re-arms one alarm for every open dose of every account, from Room alone. Idempotent (each dose
     * has exactly one alarm, replaced), so it runs at app start, after a reboot, and from the
     * periodic background worker. It recovers doses whose alarm was never armed because the process
     * died, or scheduling failed, after the dose was committed (first or successor dose).
     */
    suspend fun rearmAll(): Int {
        val now = nowMillis()
        var armed = 0
        for (record in dao.pending()) {
            val schedule = ReminderSchedule.decode(record.details) ?: continue
            alarms.schedule(record.id, wakeAt(record, schedule, now))
            armed++
        }
        return armed
    }

    /** Clears reminder notifications whose dose is gone (account deleted) or no longer open. */
    suspend fun reconcile(): Int {
        var cancelled = 0
        for (id in notifier.activeDoseIds()) {
            val record = dao.byId(id)
            if (record == null || record.status != MedicationDoses.RECORDED) {
                notifier.cancel(id)
                cancelled++
            }
        }
        return cancelled
    }
}

/** Android implementations: generic notification text, no ids, names or values in intents. */
internal object MedicationReminders {
    const val CHANNEL = "medication_reminders"
    const val TAG_PREFIX = "dose:"
    const val TITLE = "PHMS"
    const val BODY = "You have a medication reminder. Open PHMS to review it."
    private const val LOG_TAG = "PHMS"

    fun engine(context: Context): MedicationReminderEngine {
        val app = context.applicationContext
        return MedicationReminderEngine(PhmsDatabase.get(app), AndroidReminderNotifier(app), AndroidReminderAlarms(app),
            onMonitoringEvent = { MonitoringWork.wakeQuietly(app) })
    }

    fun alarms(context: Context): ReminderAlarms = AndroidReminderAlarms(context.applicationContext)

    fun notifier(context: Context): ReminderNotifier = AndroidReminderNotifier(context.applicationContext)

    /** The dose id from a reminder alarm intent (`phms://reminder/{doseId}`; no owner id). */
    fun doseIdOf(intent: Intent): Long? = intent.data?.takeIf { it.scheme == "phms" && it.host == "reminder" }
        ?.lastPathSegment?.toLongOrNull()?.takeIf { it > 0 }

    fun alarmIntent(context: Context, doseId: Long): Intent =
        Intent(context, MedicationReminderReceiver::class.java).setData(Uri.parse("phms://reminder/$doseId"))

    fun logFailure() = Log.w(LOG_TAG, "Medication reminder processing failed; it will be retried") // No ids or health data.

    /**
     * App start, the periodic background worker and account deletion: re-arms every open dose's
     * alarm from Room and clears stale reminder notifications. Idempotent; never throws.
     */
    suspend fun reconcileQuietly(context: Context) {
        try {
            val engine = engine(context)
            engine.rearmAll()
            engine.reconcile()
            engine.sweepDoseChecks()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            logFailure()
        }
    }
}

private class AndroidReminderAlarms(private val context: Context) : ReminderAlarms {
    override fun schedule(doseId: Long, atMillis: Long) {
        // One PendingIntent per dose (its data URI), so rescheduling replaces rather than adds an alarm.
        val pending = PendingIntent.getBroadcast(
            context, 0, MedicationReminders.alarmIntent(context, doseId), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
    }
}

private class AndroidReminderNotifier(private val context: Context) : ReminderNotifier {
    private val manager get() = NotificationManagerCompat.from(context)

    private fun ensureChannel() = manager.createNotificationChannel(
        NotificationChannelCompat.Builder(MedicationReminders.CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName("Medication reminders")
            .setDescription("Reminders at your recorded medication times. Details are shown only after you sign in.")
            .build()
    )

    override fun canNotify(): Boolean = try {
        ensureChannel()
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled() &&
            manager.getNotificationChannelCompat(MedicationReminders.CHANNEL)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    } catch (_: RuntimeException) {
        false
    }

    override fun show(doseId: Long): ReminderPost {
        if (!canNotify()) return ReminderPost.Blocked
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return ReminderPost.Blocked
        val generic = { NotificationCompat.Builder(context, MedicationReminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_phms_alert)
            .setContentTitle(MedicationReminders.TITLE)
            .setContentText(MedicationReminders.BODY) }
        val notification = generic()
            .setContentIntent(OwnerNotifications.tapIntent(context)) // Opens the app exactly as the launcher does.
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(generic().build())
            .build()
        return try {
            manager.notify(MedicationReminders.TAG_PREFIX + doseId, 1, notification)
            ReminderPost.Posted
        } catch (_: SecurityException) {
            ReminderPost.Blocked // Permission revoked between the check and the post.
        } catch (_: RuntimeException) {
            ReminderPost.Failed
        }
    }

    override fun cancel(doseId: Long) {
        try {
            manager.cancel(MedicationReminders.TAG_PREFIX + doseId, 1)
        } catch (_: RuntimeException) {
            // Best effort.
        }
    }

    override fun activeDoseIds(): Set<Long> = try {
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .mapNotNull { it.tag?.takeIf { tag -> tag.startsWith(MedicationReminders.TAG_PREFIX) }?.removePrefix(MedicationReminders.TAG_PREFIX)?.toLongOrNull() }
            .toSet()
    } catch (_: RuntimeException) {
        emptySet()
    }
}

class MedicationReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val app = context.applicationContext
        val doseId = if (intent.action == Intent.ACTION_BOOT_COMPLETED) null else MedicationReminders.doseIdOf(intent)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val engine = MedicationReminders.engine(app)
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
                    engine.rearmAll()
                    engine.sweepDoseChecks()
                } else if (doseId != null) engine.fire(doseId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Never crash the receiver, and never report success: try this dose again later.
                MedicationReminders.logFailure()
                if (doseId != null) {
                    runCatching { MedicationReminders.alarms(app).schedule(doseId, System.currentTimeMillis() + MedicationReminderPolicy.INTERVAL_MILLIS) }
                }
            } finally {
                result.finish()
            }
        }
    }
}
