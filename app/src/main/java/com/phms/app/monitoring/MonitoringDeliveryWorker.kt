package com.phms.app.monitoring

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteException
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.phms.app.data.OwnerNotificationProcessor
import com.phms.app.data.PhmsDatabase
import com.phms.app.vitals.VitalAlertHandoff
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/**
 * Monitoring Phase 2C background worker: one run of [OwnerNotificationProcessor] over the durable
 * `alert_deliveries` queue. It takes no input data (nothing about an alert, owner or reading is
 * passed through WorkManager) and uses no interactive session.
 *
 * If WorkManager stops it, or the process dies, attempts already claimed stay IN_FLIGHT until their
 * lease expires and are then reclaimed by a later run (that attempt counts as made).
 */
class MonitoringDeliveryWorker internal constructor(
    context: Context,
    params: WorkerParameters,
    private val processor: () -> OwnerNotificationProcessor,
    /**
     * Other background upkeep that must not depend on an open screen: re-arming every open
     * medication dose's alarm from Room (recovers a dose committed without an alarm). Never throws.
     */
    private val maintenance: suspend () -> Unit = {}
) : CoroutineWorker(context, params) {

    /** Production constructor, used by WorkManager's default factory. */
    constructor(context: Context, params: WorkerParameters) : this(context, params, {
        OwnerNotificationProcessor(PhmsDatabase.get(context.applicationContext), AndroidOwnerNotifier(context.applicationContext))
    }, { com.phms.app.MedicationReminders.reconcileQuietly(context.applicationContext) })

    override suspend fun doWork(): Result = try {
        maintenance()
        processor().run(isStopped = { isStopped })
        Result.success() // Retries are scheduled in the queue itself (backoff in alert_deliveries), not by WorkManager.
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLiteException) {
        Result.retry() // Storage temporarily unavailable; nothing was lost (rows are durable).
    } catch (_: SQLException) {
        Result.retry()
    }
}

/**
 * Scheduling for [MonitoringDeliveryWorker].
 * - **Periodic** (unique, KEEP): every 15 minutes, Android's minimum, and often later (Doze, battery
 *   saver, standby buckets). It recovers expired leases, retries due failures, resumes deliveries
 *   that waited while notifications were blocked, and catches any missed wake-up. WorkManager
 *   keeps it across reboots.
 * - **Wake-up** (unique one-time, KEEP): requested after a reading's transaction has committed,
 *   when notification settings may have changed, and after an account deletion. Duplicate requests
 *   coalesce into one pending run; a request that arrives while a run is already in progress is
 *   dropped, and the periodic run covers it.
 * Neither is ever enqueued from inside a database transaction. No timing is guaranteed.
 */
internal object MonitoringWork {
    const val PERIODIC = "phms-monitoring-delivery-periodic"
    const val WAKE = "phms-monitoring-delivery-wake"
    const val PERIOD_MINUTES = 15L

    fun schedulePeriodic(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MonitoringDeliveryWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).build()
        )
    }

    fun wake(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WAKE, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<MonitoringDeliveryWorker>().build()
        )
    }

    /** Never throws: a failed wake-up must not affect the committed reading; the periodic run recovers. */
    fun wakeQuietly(context: Context) {
        try {
            wake(context)
        } catch (_: RuntimeException) {
            // WorkManager unavailable; the periodic run (or the next app start) processes the delivery.
        }
    }

    /**
     * Permission and settings recovery, called on every foreground resume (and after returning
     * from Android's notification settings, which resumes the activity). If notifications can be
     * posted and an owner delivery is waiting, or a PHMS notification is showing (cleanup), it
     * requests one coalesced wake-up. It never requests the permission itself. Returns whether it
     * woke the worker. Best effort; periodic work recovers anything missed.
     */
    suspend fun resumeIfAllowed(
        context: Context,
        notifier: OwnerNotifier = AndroidOwnerNotifier(context.applicationContext),
        hasWaiting: suspend () -> Boolean = { PhmsDatabase.get(context.applicationContext).monitoringDao().hasWaitingLocalDeliveries() }
    ): Boolean = try {
        val available = notifier.availability() == NotificationAvailability.AVAILABLE
        val wake = (available && hasWaiting()) || notifier.activeDeliveryIds().isNotEmpty()
        if (wake) wake(context)
        wake
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        false
    }

    /**
     * Startup: registers the periodic work, then the channel, then one wake-up. Each step is
     * separate, so a notification-service error can never prevent periodic recovery from being
     * registered (and vice versa).
     */
    fun start(context: Context) {
        val app = context.applicationContext
        try {
            schedulePeriodic(app)
        } catch (_: RuntimeException) {
            // WorkManager unavailable; the next start tries again.
        }
        try {
            OwnerNotifications.ensureChannel(app)
        } catch (_: RuntimeException) {
            // Notification service unavailable; availability checks recreate the channel later.
        }
        wakeQuietly(app)
    }

    /**
     * The Vital Signs post-commit handoff: wakes the worker. It ignores the event's contents, so no
     * reading value reaches WorkManager.
     */
    fun wakeUpHandoff(context: Context): VitalAlertHandoff {
        val app = context.applicationContext
        return VitalAlertHandoff { wakeQuietly(app) }
    }
}
