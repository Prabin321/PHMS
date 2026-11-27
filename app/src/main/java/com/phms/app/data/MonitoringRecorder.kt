package com.phms.app.data

import com.phms.app.monitoring.DeliveryRules
import com.phms.app.monitoring.EventDeliveryPlan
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
}
