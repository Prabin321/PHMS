package com.phms.app.monitoring

import java.time.ZoneId

/*
 * Designee Delivery Stage 4: what the Alerts screen shows for one designee handoff (pure; no Room).
 * Wording is truthful: PHMS can only open the owner's own messaging or email app with a prepared
 * message. It never says "sent", "delivered" or "received". Shown only to the alert's owner.
 */

internal const val HANDOFFS_HEADING = "Emergency contact messages"
internal const val HANDOFFS_NOTE =
    "PHMS never sends messages itself. For contacts who agreed, you can open your own messaging or email app with a prepared message, " +
        "then decide whether to send it. PHMS cannot confirm that a message was sent or received."
internal const val HANDOFF_OPENED_NOTE = "Opened. PHMS cannot confirm it was sent."
internal const val HANDOFF_SESSION_ENDED = "Your session ended. Please sign in again."

/** One handoff row. [action] is the button label, or null when nothing can be opened. */
internal data class HandoffListItem(
    val deliveryId: Long,
    val title: String,
    val alertTitle: String,
    val alertTime: String,
    val status: String,
    val action: String?,
    /** The alert itself is dismissed (the row is then shown only with "Show dismissed", unless it can still be opened). */
    val alertDismissed: Boolean
)

internal object DesigneeHandoffPresentation {
    fun channelNoun(channel: DeliveryChannel): String = when (channel) {
        DeliveryChannel.DESIGNEE_SMS -> "Text message"
        DeliveryChannel.DESIGNEE_EMAIL -> "Email"
        DeliveryChannel.LOCAL_NOTIFICATION -> throw IllegalArgumentException("Not a designee channel")
    }

    fun appNoun(channel: DeliveryChannel): String = when (channel) {
        DeliveryChannel.DESIGNEE_SMS -> "messaging app"
        DeliveryChannel.DESIGNEE_EMAIL -> "email app"
        DeliveryChannel.LOCAL_NOTIFICATION -> throw IllegalArgumentException("Not a designee channel")
    }

    /**
     * The row for designee delivery [record] of [alert], addressed to [contactName] (null if the
     * contact was deleted or cannot be read), as of [nowMillis].
     */
    fun item(deliveryId: Long, record: DeliveryRecord, alert: AlertRecord, contactName: String?, nowMillis: Long, zone: ZoneId): HandoffListItem {
        val channel = record.identity.channel
        require(channel.reachesDesignee && record.ownerId == alert.ownerId) { "Not this alert's designee delivery" }
        val alertItem = AlertPresentation.item(alert, zone)
        val expired = DesigneeHandoffExpiry.isExpired(alert.event.detectedAt, nowMillis)
        val (status, actionable) = when (val state = record.state) {
            is DeliveryState.Pending -> when {
                expired -> "Not offered: this alert is more than 24 hours old." to false
                contactName == null -> "Not offered: this contact was removed." to false
                else -> "Not opened yet." to true
            }
            is DeliveryState.InFlight -> when {
                // A live claim: another request (or one that is still finishing) owns it. Never offered twice.
                state.leaseUntil > nowMillis -> "Opening… Please wait." to false
                // The claim's lease ran out without a result (for example the app was closed): retryable.
                expired -> "Not offered: this alert is more than 24 hours old." to false
                contactName == null -> "Not offered: this contact was removed." to false
                else -> "Opening was interrupted. Nothing is recorded as opened; you can try again." to true
            }
            is DeliveryState.Completed -> "Opened your ${appNoun(channel)} with the prepared message. PHMS cannot confirm it was sent." to false
            is DeliveryState.Skipped -> when (state.code) {
                SkipCode.DESIGNEE_OPTED_OUT -> "Not offered: this contact's consent or details changed after the alert."
                SkipCode.DESIGNEE_NOT_AUTHORIZED -> "Not offered: this contact was removed."
                SkipCode.NO_ADDRESS_FOR_CHANNEL -> "Not offered: this contact has no valid ${if (channel == DeliveryChannel.DESIGNEE_SMS) "phone number" else "email address"}."
                SkipCode.EXPIRED -> "Not offered: this alert is more than 24 hours old."
                else -> "Not offered."
            } to false
            is DeliveryState.Exhausted -> "Not offered: opening was interrupted too many times." to false
        }
        return HandoffListItem(
            deliveryId = deliveryId,
            title = "${channelNoun(channel)} to ${contactName ?: "a removed contact"}",
            alertTitle = alertItem.title,
            alertTime = alertItem.timeText,
            status = status,
            action = if (actionable) "Open ${appNoun(channel)}" else null,
            alertDismissed = alert.readState.isDismissed
        )
    }

    /**
     * When the row's display may next change by time alone (an active lease ending, or the 24-hour
     * window closing for a row that can still be opened); null if it cannot.
     */
    fun nextChangeAt(record: DeliveryRecord, alert: AlertRecord, nowMillis: Long): Long? {
        val windowEnds = alert.event.detectedAt + DesigneeHandoffExpiry.MAX_AGE_MILLIS
        return when (val state = record.state) {
            is DeliveryState.Pending -> windowEnds
            is DeliveryState.InFlight -> if (state.leaseUntil > nowMillis) state.leaseUntil else windowEnds
            else -> null
        }?.takeIf { it > nowMillis }
    }

    /** What the screen says after a handoff request on [channel]. */
    fun message(result: HandoffResult, channel: DeliveryChannel): String = when (result) {
        HandoffResult.ComposerOpened -> "Opened your ${appNoun(channel)} with the prepared message. PHMS cannot confirm it was sent."
        HandoffResult.ComposerOpenedNotRecorded ->
            "Opened your ${appNoun(channel)}, but PHMS could not record it. It may be offered again. PHMS cannot confirm it was sent."
        HandoffResult.NoCompatibleApp -> "No ${appNoun(channel)} is installed on this device. Nothing was opened."
        is HandoffResult.NotAuthorized ->
            if (result.code == SkipCode.DESIGNEE_NOT_AUTHORIZED) "Not opened: this contact was removed."
            else "Not opened: this contact's consent or details changed after the alert."
        HandoffResult.InvalidDestination -> "Not opened: this contact has no valid address for this message."
        HandoffResult.NotStarted -> "Nothing was opened. Please try again."
        is HandoffResult.Unavailable -> when (result.reason) {
            UnavailableReason.IN_PROGRESS -> "This message is already being opened."
            UnavailableReason.ALREADY_FINISHED -> "This message was already handled."
            UnavailableReason.EXPIRED -> "Not opened: this alert is more than 24 hours old."
            UnavailableReason.NOT_FOUND -> "This message is no longer available."
            UnavailableReason.NOT_DUE, UnavailableReason.LEASE_LOST -> "Nothing was opened. Please try again."
        }
        HandoffResult.StorageFailure -> "Could not open it right now. Please try again."
    }
}
