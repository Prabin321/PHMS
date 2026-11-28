package com.phms.app.data

import com.phms.app.monitoring.AlertBasis
import com.phms.app.monitoring.AlertReadState
import com.phms.app.monitoring.ConflictTrigger
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.InteractionSourceRef
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationPair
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
 * doses (source id = the dose's `care_records` id, revision 0, source code [MISSED_DOSE_SOURCE]),
 * and MON-002 / MED-002 medication conflicts from a KNOWN interaction source (see [conflictCode]).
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
        is MonitoringEvent.MedicationConflict -> {
            verifiedClassification(event.classification.source, event.classification.entryId).let { known ->
                require(known == event.classification) { "Classification differs from the source entry" }
            }
            AlertEntity(
                userId = event.userId, type = event.type.code, eventKey = event.identity.key, sourceId = triggerId(event.trigger),
                sourceRevision = 0, sourceCode = conflictCode(event.classification), occurredAt = event.occurredAt,
                detectedAt = event.detectedAt, urgency = event.urgency.name
            )
        }
    }

    /**
     * Interaction sources whose conflicts may be persisted, with their entries' classifications.
     * A conflict row naming any other source, an unknown entry, or a classification different from
     * the source's entry is malformed (never shown or sent).
     */
    private val KNOWN_SOURCES: Map<InteractionSourceRef, Map<String, Boolean>> = mapOf(
        DemoInteractionSource.ref to DemoInteractionSource.entries.associate { it.entryId to it.lifeThreatening }
    )

    /**
     * The one validation shared by the conflict writer and reader: the source must be known and the
     * entry must exist; the returned classification is the source's own. The writer rejects an event
     * whose classification differs from it (so nothing malformed is ever committed), and the reader
     * builds the event from it (urgency is then checked against the row).
     */
    private fun verifiedClassification(source: InteractionSourceRef, entryId: String): AlertBasis.SourceClassification {
        val entries = requireNotNull(KNOWN_SOURCES[source]) { "Unknown interaction source" }
        val lifeThreatening = requireNotNull(entries[entryId]) { "Unknown interaction entry" }
        return AlertBasis.SourceClassification(source, entryId, lifeThreatening)
    }

    /** `sourceId/version/entryId`: three bounded tokens; '/' cannot occur in a token, so it splits unambiguously. */
    fun conflictCode(classification: AlertBasis.SourceClassification): String =
        "${classification.source.sourceId}/${classification.source.version}/${classification.entryId}"

    private fun triggerId(trigger: ConflictTrigger): Long = when (trigger) {
        is ConflictTrigger.AtDoseTime -> trigger.doseEventId
        is ConflictTrigger.AtScheduling -> trigger.medicationId.value
    }

    private val CONFLICT_KEY = Regex("""v1:conflict:(dose|schedule):([1-9][0-9]{0,18}):pair:([1-9][0-9]{0,18})-([1-9][0-9]{0,18})""")

    private fun conflictEvent(row: AlertEntity): MonitoringEvent.MedicationConflict {
        val match = requireNotNull(CONFLICT_KEY.matchEntire(row.eventKey)) { "Malformed conflict key" }
        val (kind, triggerText, lowText, highText) = match.destructured
        val triggerValue = triggerText.toLong()
        val trigger = if (kind == "dose") ConflictTrigger.AtDoseTime(triggerValue) else ConflictTrigger.AtScheduling(MedicationId(triggerValue))
        require(row.sourceId == triggerValue && row.sourceRevision == 0L) { "Conflict source mismatch" }
        val parts = row.sourceCode.split("/")
        require(parts.size == 3) { "Malformed conflict source" }
        val classification = verifiedClassification(InteractionSourceRef(parts[0], parts[1]), parts[2])
        val pair = MedicationPair.of(MedicationId(lowText.toLong()), MedicationId(highText.toLong()))
        require(pair.low.value == lowText.toLong()) { "Pair not in canonical order" }
        return MonitoringEvent.MedicationConflict(row.userId, trigger, pair, classification, row.occurredAt, row.detectedAt)
    }

    fun alertRecord(row: AlertEntity): AlertRecord? = decode {
        val event: MonitoringEvent = when (AlertType.fromCode(row.type)) {
            AlertType.VITAL_OUT_OF_LIMIT ->
                MonitoringEvent.VitalOutOfLimit(row.userId, row.sourceId, row.sourceRevision, row.sourceCode, row.occurredAt, row.detectedAt)
            AlertType.MISSED_DOSE -> {
                require(row.sourceRevision == 0L && row.sourceCode == MISSED_DOSE_SOURCE) { "Missed-dose source mismatch" }
                MonitoringEvent.MissedDose(row.userId, row.sourceId, row.occurredAt, row.detectedAt)
            }
            AlertType.MEDICATION_CONFLICT -> conflictEvent(row)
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
