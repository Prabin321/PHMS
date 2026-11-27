package com.phms.app.monitoring

import com.phms.app.vitals.VitalOutOfLimitEvent

/**
 * The single MON-004 integration point (Phase 2A: defined and tested, **not yet called** by
 * production code; `VitalSignsService` still passes `VitalAlertHandoff.NotIntegrated`).
 *
 * Phase 2 wiring, once Room v10 exists:
 * 1. Inside `VitalSignsRepository.inTransaction { ... }`, right after the reading is inserted or
 *    updated and the existing in→out transition rule says the reading entered the out-of-limit
 *    state, `VitalSignsService` calls [recordInTransaction] with the transaction-bound writer
 *    (a private receiver like `VitalsTransaction`, unusable outside that transaction).
 * 2. The alert row and its delivery rows are therefore written in the same transaction as the
 *    reading. The transaction's final session check stays the authorization point: if it fails,
 *    the reading, the alert and its deliveries all roll back together.
 * 3. The database unique keys (owner + event key; event + channel + recipient) reject duplicates;
 *    [recordInTransaction] reports [MonitoringEventWriter.RecordResult.ALREADY_RECORDED].
 * 4. After the transaction has committed, if [Mon004Result.wakeDelivery] is true, the caller may
 *    enqueue a delivery worker run. That is only a latency optimization: the periodic worker
 *    drains pending deliveries anyway, so a lost wake-up never loses an alert.
 */
internal data class Mon004Result(val identity: EventIdentity, val result: MonitoringEventWriter.RecordResult) {
    /** Worth waking the delivery worker after commit (a new alert has pending deliveries). */
    val wakeDelivery: Boolean get() = result == MonitoringEventWriter.RecordResult.RECORDED
}

internal object Mon004Recording {
    /**
     * Records the MON-004 event for [handoff] through [writer], which must belong to the same
     * owner. Measured values, unit and limits in [handoff] are dropped; only ids and times are
     * recorded. Before Communication exists, [designees] is [AuthorizedDesignees.none].
     */
    suspend fun recordInTransaction(
        writer: MonitoringEventWriter,
        handoff: VitalOutOfLimitEvent,
        detectedAt: Long,
        designees: AuthorizedDesignees = AuthorizedDesignees.none(handoff.userId),
        designeeChannels: Set<DeliveryChannel> = emptySet()
    ): Mon004Result {
        require(writer.ownerId == handoff.userId) { "Writer belongs to another account" }
        val event = MonitoringEvent.VitalOutOfLimit.from(handoff, detectedAt)
        val plan = EventDeliveryPlan.forEvent(event, designees, designeeChannels)
        return Mon004Result(event.identity, writer.record(plan))
    }
}
