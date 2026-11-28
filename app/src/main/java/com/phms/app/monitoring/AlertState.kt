package com.phms.app.monitoring

/*
 * Monitoring Phase 2A: alert read state, owner-scoped listing and ingestion rules (pure; no Room).
 * A future `alerts` row maps to [AlertRecord]: its id, the recorded [MonitoringEvent] (rebuilt
 * from the row's owner, type and source ids) and its [AlertReadState].
 */

/**
 * Whether the owner has looked at or dismissed an alert. Dismissed implies seen. There is no
 * transition back: an alert cannot become unread again, and a dismissal cannot be undone.
 */
internal sealed interface AlertReadState {
    data object Unread : AlertReadState

    data class Seen(val seenAt: Long) : AlertReadState {
        init {
            require(seenAt > 0) { "Invalid seen time" }
        }
    }

    data class Dismissed(val seenAt: Long, val dismissedAt: Long) : AlertReadState {
        init {
            require(seenAt > 0 && dismissedAt >= seenAt) { "Invalid dismissal times" }
        }
    }

    val isUnread: Boolean get() = this == Unread
    val isDismissed: Boolean get() = this is Dismissed
}

/** One recorded alert. [alertId] is the future row id. */
internal data class AlertRecord(val alertId: Long, val event: MonitoringEvent, val readState: AlertReadState = AlertReadState.Unread) {
    init {
        require(alertId > 0) { "Invalid alert id" }
        val state = readState
        if (state is AlertReadState.Seen) require(state.seenAt >= event.detectedAt) { "Seen before it was detected" }
        if (state is AlertReadState.Dismissed) require(state.seenAt >= event.detectedAt) { "Seen before it was detected" }
    }

    val ownerId: Long get() = event.userId
}

/** Result of a read-state change. Repeating a change is not an error; it reports [Unchanged]. */
internal sealed interface ReadTransition {
    data class Changed(override val record: AlertRecord) : ReadTransition
    data class Unchanged(override val record: AlertRecord) : ReadTransition

    val record: AlertRecord
}

/**
 * Owner-scoped read-state changes (Phase 2B performs them as conditional, owner-scoped updates).
 *
 * - The owner is always checked first; another account's alert is rejected even for a replay.
 * - A change that is already in effect (seeing a seen or dismissed alert, dismissing a dismissed
 *   one) is an idempotent replay: [ReadTransition.Unchanged], whatever [nowMillis] is. A stale
 *   mark-seen can never turn a dismissed alert back into a seen one.
 * - A real change keeps times monotonic: if the clock was rolled back, the change is recorded at
 *   the earliest consistent time (the detection time, or the first seen time) instead of failing.
 */
internal object AlertReadRules {
    /** Unread → Seen. Seen or Dismissed stay as they are (the first seen time is kept). */
    fun markSeen(record: AlertRecord, ownerId: Long, nowMillis: Long): ReadTransition {
        requireOwner(record, ownerId)
        if (record.readState != AlertReadState.Unread) return ReadTransition.Unchanged(record)
        requireTime(nowMillis)
        return ReadTransition.Changed(record.copy(readState = AlertReadState.Seen(maxOf(nowMillis, record.event.detectedAt))))
    }

    /** Unread or Seen → Dismissed (dismissing also marks it seen). Dismissed stays as it is. */
    fun dismiss(record: AlertRecord, ownerId: Long, nowMillis: Long): ReadTransition {
        requireOwner(record, ownerId)
        return when (val state = record.readState) {
            is AlertReadState.Dismissed -> ReadTransition.Unchanged(record)
            AlertReadState.Unread -> {
                requireTime(nowMillis)
                val at = maxOf(nowMillis, record.event.detectedAt)
                ReadTransition.Changed(record.copy(readState = AlertReadState.Dismissed(at, at)))
            }
            is AlertReadState.Seen -> {
                requireTime(nowMillis)
                ReadTransition.Changed(record.copy(readState = AlertReadState.Dismissed(state.seenAt, maxOf(nowMillis, state.seenAt))))
            }
        }
    }

    private fun requireOwner(record: AlertRecord, ownerId: Long) {
        require(ownerId > 0 && record.ownerId == ownerId) { "Alert belongs to another account" }
    }

    private fun requireTime(nowMillis: Long) {
        require(nowMillis > 0) { "Invalid time" }
    }
}

/** Which alerts an owner sees, and in what order. */
internal object AlertListRules {
    /**
     * The owner's alerts only, newest first: by detection time, then occurrence time, then alert
     * id (all descending), so the order is total and stable. Dismissed alerts are left out unless
     * [includeDismissed].
     */
    fun forOwner(ownerId: Long, records: Collection<AlertRecord>, includeDismissed: Boolean = false): List<AlertRecord> {
        require(ownerId > 0) { "Invalid owner" }
        return records.asSequence()
            .filter { it.ownerId == ownerId }
            .filter { includeDismissed || !it.readState.isDismissed }
            .sortedWith(
                compareByDescending<AlertRecord> { it.event.detectedAt }
                    .thenByDescending { it.event.occurredAt }
                    .thenByDescending { it.alertId }
            )
            .toList()
    }

    fun unreadCount(ownerId: Long, records: Collection<AlertRecord>): Int =
        forOwner(ownerId, records).count { it.readState.isUnread }
}
