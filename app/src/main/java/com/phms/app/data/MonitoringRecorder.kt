package com.phms.app.data

import com.phms.app.monitoring.AuthorizedDesignees
import com.phms.app.monitoring.DeliveryRules
import com.phms.app.monitoring.DesigneeAlertPolicy
import com.phms.app.monitoring.DesigneeDirectory
import com.phms.app.monitoring.EventDeliveryPlan
import com.phms.app.monitoring.MissedDoseCause
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.MonitoringEventWriter

/**
 * The one Monitoring-owned way to record an event (alert plus its initial deliveries). Used by the
 * Vital Signs transaction writer (MON-004) and by medication dose transitions (MON-003 / MED-005).
 *
 * It must run inside a Room transaction on [database] that the caller opened, so the event commits
 * or rolls back with the source change that caused it (a reading, a dose status). The caller is
 * responsible for ownership: it passes an event whose owner it has already established, either
 * from a current session (interactive) or from the persisted source row (background). Insert-or-
 * ignore on the (owner, event key) unique index is the deduplication authority, and deliveries are
 * inserted only with a newly inserted alert. Any failure propagates and rolls the transaction back.
 */
internal object MonitoringRecorder {
    suspend fun recordInTransaction(database: PhmsDatabase, plan: EventDeliveryPlan): MonitoringEventWriter.RecordResult {
        check(database.inTransaction()) { "Monitoring events are recorded only inside the source change's transaction" }
        val dao = database.monitoringDao()
        val alertId = dao.insertAlert(MonitoringRowMapper.alertEntity(plan.event))
        if (alertId == -1L) return MonitoringEventWriter.RecordResult.ALREADY_RECORDED
        dao.insertDeliveries(DeliveryRules.initialRecords(plan).map { MonitoringRowMapper.deliveryEntity(alertId, it.identity, it.state) })
        return MonitoringEventWriter.RecordResult.RECORDED
    }

    /**
     * Designee Delivery integration point, used since Stage 3 by missed doses and by scheduling- and
     * dose-time conflicts (Vital Signs resolves through its transaction writer). Resolves [event]'s designees from
     * [directory] for the event's persisted owner, inside this same transaction, then records the
     * event with the owner notification and one PENDING delivery per eligible contact channel.
     * Deliveries are planned only here, when the alert is first recorded: a contact added or
     * re-consented later never receives earlier alerts (no backfill), and a duplicate event adds
     * nothing. A directory failure propagates and rolls the source change back.
     */
    suspend fun recordInTransaction(
        database: PhmsDatabase,
        event: MonitoringEvent,
        directory: DesigneeDirectory,
        policy: DesigneeAlertPolicy = DesigneeAlertPolicy(),
        missedDoseCause: MissedDoseCause? = null
    ): MonitoringEventWriter.RecordResult {
        check(database.inTransaction()) { "Monitoring events are recorded only inside the source change's transaction" }
        val designees = AuthorizedDesignees.resolve(directory, event, policy, missedDoseCause)
        return recordInTransaction(database, EventDeliveryPlan.forEvent(event, designees))
    }
}
