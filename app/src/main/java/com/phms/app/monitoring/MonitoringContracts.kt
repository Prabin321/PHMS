package com.phms.app.monitoring

/*
 * Notification text and the persistence contract. Since Phase 2B (proposed Room v10) the only
 * [MonitoringEventWriter] implementation is the private, transaction-bound writer inside
 * `VitalSignsRepository.VitalsTransaction`, used for MON-004. No notification is posted yet.
 */

/** Text for a device notification. Plain strings; no Android types. */
internal data class NotificationText(val channelId: String, val title: String, val body: String)

/**
 * Privacy-safe notification text. Notifications can appear on a lock screen and on a device
 * shared by several PHMS accounts, so the text is identical for every account and alert: no
 * name, alert type, vital type, value, unit, limit, medicine, dose, time or designee. Details
 * are shown only inside the app after the owner signs in (engineering.md section 7).
 * Notification timing is not guaranteed; Android may delay background work.
 */
internal object MonitoringNotificationText {
    const val CHANNEL_ID = "monitoring_alerts"
    const val TITLE = "PHMS"
    const val BODY = "You have a new PHMS alert. Sign in to view it."

    /** The same text for every event: the event is accepted only to make that explicit. */
    @Suppress("UNUSED_PARAMETER")
    fun forEvent(event: MonitoringEvent): NotificationText = NotificationText(CHANNEL_ID, TITLE, BODY)
}

/**
 * Designees (emergency contacts) that a Phase 2 owner-scoped query has confirmed belong to
 * [ownerId] and opted in to this alert type. Only that query may create one; Phase 1 has no
 * such query, so the only instance in production code is [none].
 */
internal class AuthorizedDesignees private constructor(val ownerId: Long, val contactIds: Set<Long>) {
    init {
        require(ownerId > 0) { "Invalid owner" }
        require(contactIds.all { it > 0 }) { "Invalid designee id" }
    }

    companion object {
        fun none(ownerId: Long) = AuthorizedDesignees(ownerId, emptySet())

        /** For the Phase 2 owner-scoped designee query (and tests) only. */
        internal fun fromOwnerScopedQuery(ownerId: Long, contactIds: Set<Long>) = AuthorizedDesignees(ownerId, contactIds)
    }
}

/**
 * An event together with its initial deliveries, validated as one unit: every delivery belongs
 * to this event, the owner's local notification is always included, and every designee delivery
 * targets a designee authorized for this event's owner. Persisted together or not at all.
 */
internal class EventDeliveryPlan private constructor(val event: MonitoringEvent, val deliveries: List<DeliveryIdentity>) {
    init {
        require(deliveries.isNotEmpty() && deliveries.distinct().size == deliveries.size) { "Deliveries must be distinct" }
        require(deliveries.all { it.event == event.identity }) { "Delivery for another event" }
    }

    companion object {
        /**
         * The owner's local notification plus, for each authorized designee, one delivery per
         * [designeeChannels]. Before Communication exists, use [AuthorizedDesignees.none].
         */
        fun forEvent(
            event: MonitoringEvent,
            designees: AuthorizedDesignees,
            designeeChannels: Set<DeliveryChannel> = emptySet()
        ): EventDeliveryPlan {
            require(designees.ownerId == event.userId) { "Designees belong to another account" }
            require(designeeChannels.all { it.reachesDesignee }) { "Not a designee channel" }
            val local = DeliveryIdentity(event.identity, DeliveryChannel.LOCAL_NOTIFICATION, Recipient.Owner)
            val designeeDeliveries = designees.contactIds.sorted().flatMap { contact ->
                designeeChannels.sortedBy { it.ordinal }.map { DeliveryIdentity(event.identity, it, Recipient.Designee(contact)) }
            }
            return EventDeliveryPlan(event, listOf(local) + designeeDeliveries)
        }
    }
}

/**
 * Persistence contract for Monitoring events. Implemented for MON-004 by the transaction-bound
 * writer in `VitalSignsRepository` (proposed Room v10).
 *
 * Implementations must:
 * - be obtainable only as a receiver inside an authorized, owner-scoped Room transaction (like
 *   `VitalSignsRepository.VitalsTransaction`): private, bound to that transaction and its thread,
 *   rejecting every call after the transaction ends, from another thread, or after the session
 *   check fails, so a leaked receiver can never be used later or inside another transaction;
 * - reject a plan whose event owner is not [ownerId];
 * - insert the event and all of [EventDeliveryPlan.deliveries] in that same transaction, so they
 *   commit or roll back together with the change (reading, dose) that caused the event;
 * - use database uniqueness as the deduplication authority (unique owner + event key; unique
 *   event + channel + recipient), with insert-or-ignore, never a read-then-insert check;
 * - store no measured values, limits, medicine names, source wording or other free text.
 *
 * Required Phase 2 instrumentation tests: rollback of the causing change leaves no event or
 * delivery; concurrent inserts of the same event yield one event and one set of deliveries;
 * a plan for another owner is rejected; an unauthorized designee cannot be planned; a writer
 * leaked out of its transaction is rejected afterwards and inside a later transaction.
 *
 * Background delivery (later WorkManager) uses the stored owner, never the SessionManager.
 */
internal interface MonitoringEventWriter {
    enum class RecordResult { RECORDED, ALREADY_RECORDED }

    /** The account whose authorized transaction this writer belongs to. */
    val ownerId: Long

    suspend fun record(plan: EventDeliveryPlan): RecordResult
}
