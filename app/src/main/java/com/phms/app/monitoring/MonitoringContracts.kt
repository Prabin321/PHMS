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
 * The designee deliveries authorized for one event of [ownerId]: for each contact id, the designee
 * channels it may receive. Only two ways exist to obtain one: [none], or [resolve], which asks an
 * owner-scoped [DesigneeDirectory] and applies [DesigneeAlertPolicy] and [DesigneeEligibility].
 * There is deliberately no factory that accepts bare contact ids, so an in-memory id is never
 * treated as proof that a contact belongs to an account. Every grant is re-checked against the
 * directory again immediately before any handoff ([DesigneeHandoffProcessor]).
 */
internal class AuthorizedDesignees private constructor(val ownerId: Long, val channelsByContact: Map<Long, Set<DeliveryChannel>>) {
    init {
        require(ownerId > 0) { "Invalid owner" }
        require(channelsByContact.keys.all { it > 0 }) { "Invalid designee id" }
        require(channelsByContact.values.all { it.isNotEmpty() && it.all(DeliveryChannel::reachesDesignee) }) { "Not a designee channel" }
    }

    val contactIds: Set<Long> get() = channelsByContact.keys

    companion object {
        private val DESIGNEE_CHANNELS = DeliveryChannel.entries.filter { it.reachesDesignee }

        fun none(ownerId: Long) = AuthorizedDesignees(ownerId, emptyMap())

        /**
         * The designees of [event]'s persisted owner (never the interactive session) that may receive
         * it, per channel. Empty if [policy] does not send this event to designees. A contact is
         * excluded from a channel unless [DesigneeEligibility] allows it at the event's detection
         * time; contacts returned for another owner, or returned twice with different values, are
         * excluded entirely. If two contacts share a destination on a channel, only the lowest
         * contact id receives that channel, so one address gets one delivery. Storage failures
         * propagate (inside a recording transaction they roll the event back, to be retried).
         */
        suspend fun resolve(
            directory: DesigneeDirectory,
            event: MonitoringEvent,
            policy: DesigneeAlertPolicy = DesigneeAlertPolicy(),
            missedDoseCause: MissedDoseCause? = null
        ): AuthorizedDesignees {
            val owner = event.userId
            if (!policy.notifiesDesignees(event, missedDoseCause)) return none(owner)
            val consistent = directory.contactsOf(owner).groupBy { it.contactId }
                .filterValues { copies -> copies.distinct().size == 1 }
                .mapValues { it.value.first() }
                .toSortedMap()
            val grants = sortedMapOf<Long, MutableSet<DeliveryChannel>>()
            for (channel in DESIGNEE_CHANNELS) {
                val destinations = mutableSetOf<String>()
                for ((id, contact) in consistent) {
                    val decision = DesigneeEligibility.decide(contact, owner, id, channel, event.detectedAt)
                    if (decision is DesigneeChannelDecision.Eligible && destinations.add(decision.destination.lowercase())) {
                        grants.getOrPut(id) { mutableSetOf() } += channel
                    }
                }
            }
            return AuthorizedDesignees(owner, grants)
        }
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
         * The owner's local notification (always first, unchanged) plus one delivery per authorized
         * designee channel, ordered by contact id then channel. Production callers use
         * [AuthorizedDesignees.none] until contact storage exists.
         */
        fun forEvent(event: MonitoringEvent, designees: AuthorizedDesignees): EventDeliveryPlan {
            require(designees.ownerId == event.userId) { "Designees belong to another account" }
            val local = DeliveryIdentity(event.identity, DeliveryChannel.LOCAL_NOTIFICATION, Recipient.Owner)
            val designeeDeliveries = designees.channelsByContact.toSortedMap().flatMap { (contact, channels) ->
                channels.sortedBy { it.ordinal }.map { DeliveryIdentity(event.identity, it, Recipient.Designee(contact)) }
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

    /**
     * Designee Stage 3: the designees of this writer's owner eligible for [event], resolved inside
     * the same transaction as [record]. The default is none (a writer with no contact directory).
     */
    suspend fun designeesFor(event: MonitoringEvent): AuthorizedDesignees = AuthorizedDesignees.none(event.userId)
}
