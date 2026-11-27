package com.phms.app.monitoring

import com.phms.app.vitals.VitalType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * Monitoring Phase 2A: what the future Alerts screen shows for one alert (pure; no Room). Shown
 * only inside the signed-in app to the alert's owner. It names the kind of alert and, for a vital
 * sign, which type, but never measured values, units, limits, medicine names, source wording or
 * designees: the owner opens the source record (for example the reading) for details.
 */

internal data class AlertListItem(
    val alertId: Long,
    val title: String,
    val reason: String,
    val timeText: String,
    val unread: Boolean,
    val dismissed: Boolean,
    val urgent: Boolean
) {
    /** Read state for assistive technology. */
    val stateDescription: String get() = when {
        dismissed -> "Dismissed"
        unread -> "Unread"
        else -> "Seen"
    }

    /** One sentence for screen readers, in reading order. */
    val contentDescription: String get() = "$stateDescription alert. $title. $reason $timeText"
}

internal object AlertPresentation {
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")

    fun item(record: AlertRecord, zone: ZoneId): AlertListItem {
        val event = record.event
        val time = TIME.format(Instant.ofEpochMilli(event.occurredAt).atZone(zone))
        val (title, reason, timeText) = when (event) {
            is MonitoringEvent.VitalOutOfLimit -> {
                val label = VitalType.fromCode(event.vitalTypeCode)?.label ?: "Vital sign"
                Triple("Vital sign outside your limits", "A $label reading was outside your limits.", "Reading time: $time")
            }
            is MonitoringEvent.MissedDose ->
                Triple("Missed dose", "A scheduled dose was recorded as missed.", "Scheduled for: $time")
            is MonitoringEvent.MedicationConflict -> {
                val classified = if (event.classification.lifeThreateningPerSource) {
                    " The source classifies it as life-threatening."
                } else ""
                Triple("Medication conflict", "An interaction data source reported a conflict between two of your medications.$classified",
                    "Checked: $time")
            }
        }
        return AlertListItem(
            alertId = record.alertId,
            title = title,
            reason = reason,
            timeText = timeText,
            unread = record.readState.isUnread,
            dismissed = record.readState.isDismissed,
            urgent = event.urgency == AlertUrgency.URGENT
        )
    }

    /** The owner's list, newest first, presented. Dismissed alerts only if [includeDismissed]. */
    fun list(ownerId: Long, records: Collection<AlertRecord>, zone: ZoneId, includeDismissed: Boolean = false): List<AlertListItem> =
        AlertListRules.forOwner(ownerId, records, includeDismissed).map { item(it, zone) }
}
