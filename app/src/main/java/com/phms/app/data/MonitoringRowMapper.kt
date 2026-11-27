package com.phms.app.data

import com.phms.app.monitoring.AlertReadState
import com.phms.app.monitoring.AlertRecord
import com.phms.app.monitoring.AlertType
import com.phms.app.monitoring.AlertUrgency
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryIdentity
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryRecord
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.FailureCode
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.monitoring.Recipient
import com.phms.app.monitoring.SkipCode

/**
 * Validating mapping between Monitoring rows and domain types. Rows are untrusted: any row that
 * does not decode to a consistent domain value maps to null (it is then skipped by readers and
 * cannot be claimed). Persistable events: MON-004 vital out-of-limit, and MON-003 / MED-005 missed
 * doses (source id = the dose's `care_records` id, revision 0, source code [MISSED_DOSE_SOURCE]).
 * Medication conflicts are rejected until an approved interaction source exists.
 */
internal object MonitoringRowMapper {
    const val PENDING = "PENDING"
    const val IN_FLIGHT = "IN_FLIGHT"
    const val COMPLETED = "COMPLETED"
    const val SKIPPED = "SKIPPED"
    const val EXHAUSTED = "EXHAUSTED"
    /** A malformed row taken out of the queue; never decoded, claimed or sent. */
    const val QUARANTINED = "QUARANTINED"
    private const val POSTED_LOCALLY = "POSTED_LOCALLY"
    private const val HANDED_OFF = "HANDED_OFF"
    /** Structured source code of a missed-dose alert (no medicine name or dosage is stored). */
    const val MISSED_DOSE_SOURCE = "DOSE"

    fun alertEntity(event: MonitoringEvent): AlertEntity = when (event) {
        is MonitoringEvent.VitalOutOfLimit -> AlertEntity(
            userId = event.userId, type = event.type.code, eventKey = event.identity.key, sourceId = event.readingId,
            sourceRevision = event.revision, sourceCode = event.vitalTypeCode, occurredAt = event.occurredAt,
            detectedAt = event.detectedAt, urgency = event.urgency.name
        )
        is MonitoringEvent.MissedDose -> AlertEntity(
            userId = event.userId, type = event.type.code, eventKey = event.identity.key, sourceId = event.doseEventId,
            sourceRevision = 0, sourceCode = MISSED_DOSE_SOURCE, occurredAt = event.occurredAt,
            detectedAt = event.detectedAt, urgency = event.urgency.name
        )
        is MonitoringEvent.MedicationConflict -> throw IllegalArgumentException("Medication conflicts are not persistable without an approved interaction source")
    }

    fun alertRecord(row: AlertEntity): AlertRecord? = decode {
        val event: MonitoringEvent = when (AlertType.fromCode(row.type)) {
            AlertType.VITAL_OUT_OF_LIMIT ->
                MonitoringEvent.VitalOutOfLimit(row.userId, row.sourceId, row.sourceRevision, row.sourceCode, row.occurredAt, row.detectedAt)
            AlertType.MISSED_DOSE -> {
                require(row.sourceRevision == 0L && row.sourceCode == MISSED_DOSE_SOURCE) { "Missed-dose source mismatch" }
                MonitoringEvent.MissedDose(row.userId, row.sourceId, row.occurredAt, row.detectedAt)
            }
            else -> throw IllegalArgumentException("Unsupported alert type")
        }
        require(event.identity.key == row.eventKey) { "Event key does not match its source" }
        require(event.urgency.name == row.urgency && AlertUrgency.entries.any { it.name == row.urgency }) { "Urgency mismatch" }
        val state = when {
            row.seenAt == null && row.dismissedAt == null -> AlertReadState.Unread
            row.seenAt != null && row.dismissedAt == null -> AlertReadState.Seen(row.seenAt)
            row.seenAt != null && row.dismissedAt != null -> AlertReadState.Dismissed(row.seenAt, row.dismissedAt)
            else -> error("Dismissed without being seen")
        }
        AlertRecord(row.id, event, state)
    }

    fun recipientKey(recipient: Recipient): String = when (recipient) {
        Recipient.Owner -> "owner"
        is Recipient.Designee -> "contact:${recipient.contactId}"
    }

    private fun recipient(key: String): Recipient = when {
        key == "owner" -> Recipient.Owner
        key.startsWith("contact:") -> Recipient.Designee(key.removePrefix("contact:").toLong())
        else -> throw IllegalArgumentException("Unknown recipient")
    }

    /** A new delivery row for [identity] of alert [alertId], in [state]. */
    fun deliveryEntity(alertId: Long, identity: DeliveryIdentity, state: DeliveryState): AlertDeliveryEntity =
        columns(state).let { c ->
            AlertDeliveryEntity(
                alertId = alertId, channel = identity.channel.name,
                recipientKey = recipientKey(identity.recipient), state = c.state, attempts = c.attempts,
                nextAttemptAt = c.nextAttemptAt, claimedAt = c.claimedAt, leaseUntil = c.leaseUntil,
                lastFailureCode = c.lastFailureCode, resultCode = c.resultCode, finishedAt = c.finishedAt
            )
        }

    /** The columns that encode [state]; the inverse of [deliveryRecord]. */
    data class StateColumns(
        val state: String, val attempts: Int, val nextAttemptAt: Long, val claimedAt: Long?, val leaseUntil: Long?,
        val lastFailureCode: String?, val resultCode: String?, val finishedAt: Long?
    )

    fun columns(state: DeliveryState): StateColumns = when (state) {
        is DeliveryState.Pending -> StateColumns(PENDING, state.attemptsMade, state.nextAttemptAt, null, null, state.lastFailure?.name, null, null)
        is DeliveryState.InFlight -> StateColumns(IN_FLIGHT, state.generation, state.claimedAt, state.claimedAt, state.leaseUntil, null, null, null)
        is DeliveryState.Completed -> StateColumns(COMPLETED, state.generation, state.at, null, null, null,
            if (state.outcome == DeliveryOutcome.PostedLocally) POSTED_LOCALLY else HANDED_OFF, state.at)
        is DeliveryState.Skipped -> StateColumns(SKIPPED, state.generation, state.at, null, null, null, state.code.name, state.at)
        is DeliveryState.Exhausted -> StateColumns(EXHAUSTED, state.attemptsMade, state.at, null, null, null, null, state.at)
    }

    /**
     * Decodes and validates a delivery row; null if anything is inconsistent. The owner and event
     * identity come only from the joined parent alert, which must itself be a valid alert and be
     * the row that `alertId` names; a delivery of a malformed alert is malformed.
     */
    fun deliveryRecord(row: AlertDeliveryWithEvent): DeliveryRecord? = decode {
        val d = row.delivery
        require(row.alert.id == d.alertId) { "Joined alert is not the parent" }
        val parent = requireNotNull(alertRecord(row.alert)) { "Parent alert is malformed" }
        val channel = DeliveryChannel.valueOf(d.channel)
        val identity = DeliveryIdentity(parent.event.identity, channel, recipient(d.recipientKey))
        val state: DeliveryState = when (d.state) {
            PENDING -> {
                require(d.claimedAt == null && d.leaseUntil == null && d.resultCode == null && d.finishedAt == null) { "Stray columns" }
                DeliveryState.Pending(d.attempts, d.nextAttemptAt, d.lastFailureCode?.let(FailureCode::valueOf))
            }
            IN_FLIGHT -> {
                require(d.lastFailureCode == null && d.resultCode == null && d.finishedAt == null) { "Stray columns" }
                DeliveryState.InFlight(d.attempts, requireNotNull(d.claimedAt), requireNotNull(d.leaseUntil))
            }
            COMPLETED -> DeliveryState.Completed(d.attempts, when (d.resultCode) {
                POSTED_LOCALLY -> DeliveryOutcome.PostedLocally
                HANDED_OFF -> DeliveryOutcome.HandedOff
                else -> throw IllegalArgumentException("Unknown completion")
            }, requireNotNull(d.finishedAt))
            SKIPPED -> DeliveryState.Skipped(d.attempts, SkipCode.valueOf(requireNotNull(d.resultCode)), requireNotNull(d.finishedAt))
            EXHAUSTED -> DeliveryState.Exhausted(d.attempts, requireNotNull(d.finishedAt))
            else -> throw IllegalArgumentException("Unknown state")
        }
        require(columns(state) == StateColumns(d.state, d.attempts, d.nextAttemptAt, d.claimedAt, d.leaseUntil, d.lastFailureCode, d.resultCode, d.finishedAt)) {
            "Row does not round-trip"
        }
        DeliveryRecord(identity, state) // Also validates channel/outcome compatibility.
    }

    /** Validation failures (require/check, bad enum names, bad numbers) mean "malformed row"; other errors propagate. */
    private inline fun <T> decode(block: () -> T): T? = try {
        block()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}
