package com.phms.app.monitoring

/*
 * Monitoring Phase 2A: delivery state machine and processing rules (pure; no worker, no
 * notification is posted, no database claim). A future `alert_deliveries` row maps to
 * [DeliveryRecord]. Phase 2B must validate rows at the Room boundary and perform [DeliveryRules.claim]
 * as one atomic conditional update (generation + lease), so two workers cannot both claim.
 *
 * Three identities stay separate: the event ([EventIdentity]), the delivery ([DeliveryIdentity])
 * and one attempt at that delivery ([AttemptToken] = delivery + generation). Only an attempt that
 * was explicitly claimed can report a result; a retry time becoming due is not an attempt.
 *
 * Processing is at-least-once: an attempt whose lease expires without a result is treated as
 * made (it may have reached the target), so a target can occasionally receive a duplicate.
 * Exactly-once external delivery is not claimed.
 */

/** One claimed attempt at one delivery. [generation] is the attempt number, starting at 1. */
internal data class AttemptToken(val delivery: DeliveryIdentity, val generation: Int) {
    init {
        require(generation >= 1) { "Invalid attempt generation" }
    }
}

/** Lifecycle of one delivery. [Pending] and [InFlight] are active; the other three are final and distinct. */
internal sealed interface DeliveryState {
    /** Not being attempted. [attemptsMade] so far; may be claimed at or after [nextAttemptAt]. [lastFailure] is the last attempt's result, if any. */
    data class Pending(val attemptsMade: Int, val nextAttemptAt: Long, val lastFailure: FailureCode? = null) : DeliveryState {
        init {
            require(attemptsMade >= 0) { "Invalid attempt count" }
            require(nextAttemptAt >= 0) { "Invalid retry time" }
            require((lastFailure == null) == (attemptsMade == 0)) { "Failure recorded inconsistently with attempts" }
        }
    }

    /** Attempt [generation] has been claimed at [claimedAt] and is held until [leaseUntil]. */
    data class InFlight(val generation: Int, val claimedAt: Long, val leaseUntil: Long) : DeliveryState {
        init {
            require(generation >= 1) { "Invalid attempt generation" }
            require(claimedAt >= 0 && leaseUntil > claimedAt) { "Invalid lease" }
        }
    }

    /** Attempt [generation] posted locally or handed off (receipt not confirmed). */
    data class Completed(val generation: Int, val outcome: DeliveryOutcome, val at: Long) : DeliveryState {
        init {
            require(generation >= 1 && at >= 0) { "Invalid completion" }
            require(outcome == DeliveryOutcome.PostedLocally || outcome == DeliveryOutcome.HandedOff) { "Not a completion" }
        }
    }

    /**
     * Attempt [generation] found it cannot succeed for [code]. For a skip decided without an attempt
     * ([SkipCode.EXPIRED], or a designee delivery invalidated by a contact change:
     * [SkipCode.DESIGNEE_OPTED_OUT], [SkipCode.DESIGNEE_NOT_AUTHORIZED]), [generation] is the number
     * of attempts already made (0 if none).
     */
    data class Skipped(val generation: Int, val code: SkipCode, val at: Long) : DeliveryState {
        init {
            require((generation >= 1 || (generation == 0 && code in WITHOUT_ATTEMPT)) && at >= 0) { "Invalid skip" }
        }

        companion object {
            val WITHOUT_ATTEMPT = setOf(SkipCode.EXPIRED, SkipCode.DESIGNEE_OPTED_OUT, SkipCode.DESIGNEE_NOT_AUTHORIZED)
        }
    }

    /** No attempt budget left after [attemptsMade] attempts (retryable failures, expired leases, or a lowered budget). */
    data class Exhausted(val attemptsMade: Int, val at: Long) : DeliveryState {
        init {
            require(attemptsMade >= 1 && at >= 0) { "Invalid exhaustion" }
        }
    }

    val isFinal: Boolean get() = this is Completed || this is Skipped || this is Exhausted
}

/**
 * A delivery and its state. Construction checks the state's internal consistency and that a
 * completion outcome is possible for the channel; budget checks depend on the [RetryPolicy]
 * and are applied by [DeliveryRules]. Hydrated rows are still untrusted until Phase 2B validates
 * them at the storage boundary.
 */
internal data class DeliveryRecord(val identity: DeliveryIdentity, val state: DeliveryState) {
    init {
        if (state is DeliveryState.Completed) {
            require(state.outcome.isValidFor(identity.channel)) { "Completion outcome is not possible for this channel" }
        }
    }

    val ownerId: Long get() = identity.event.userId
}

internal sealed interface ClaimResult {
    /** A new attempt was claimed; only [token] may report its result. */
    data class Claimed(val record: DeliveryRecord, val token: AttemptToken) : ClaimResult
    data class NotDue(val record: DeliveryRecord) : ClaimResult
    /** Another attempt holds an unexpired lease. */
    data class AlreadyClaimed(val record: DeliveryRecord) : ClaimResult
    data class AlreadyFinal(val record: DeliveryRecord) : ClaimResult
    /** No budget left; [record] is now [DeliveryState.Exhausted] and must be saved. */
    data class BudgetExhausted(val record: DeliveryRecord) : ClaimResult
}

internal enum class RejectReason {
    /** The result belongs to another delivery. */
    WRONG_DELIVERY,
    /** The result is from an older attempt than the current one. */
    STALE_ATTEMPT,
    /** No attempt with this generation is in flight, and the result does not repeat its recorded result. */
    NO_ACTIVE_ATTEMPT
}

internal sealed interface AttemptResult {
    /** The in-flight attempt's result was applied; save [record]. */
    data class Accepted(val record: DeliveryRecord) : AttemptResult
    /** The same result for the same attempt was already applied; nothing changes. */
    data class Duplicate(val record: DeliveryRecord) : AttemptResult
    /** Not applied; nothing changes. */
    data class Rejected(val record: DeliveryRecord, val reason: RejectReason) : AttemptResult
}

internal object DeliveryRules {
    /** Pending deliveries for a newly recorded [plan], each claimable from the event's detection time. */
    fun initialRecords(plan: EventDeliveryPlan): List<DeliveryRecord> =
        plan.deliveries.map { DeliveryRecord(it, DeliveryState.Pending(attemptsMade = 0, nextAttemptAt = plan.event.detectedAt)) }

    /** Whether [record] may be claimed at [nowMillis] under [policy]: pending, due and within budget, or an expired lease with budget left. */
    fun isClaimable(record: DeliveryRecord, nowMillis: Long, policy: RetryPolicy): Boolean = when (val state = record.state) {
        is DeliveryState.Pending -> state.nextAttemptAt <= nowMillis && state.attemptsMade < policy.maxAttempts
        is DeliveryState.InFlight -> state.leaseUntil <= nowMillis && state.generation < policy.maxAttempts
        else -> false
    }

    /**
     * Claims the next attempt. A pending delivery must be due; an in-flight one only after its
     * lease has expired (that attempt then counts as made). If the [policy] budget is already
     * used, for example because maxAttempts was lowered, the delivery becomes [DeliveryState.Exhausted].
     */
    fun claim(record: DeliveryRecord, nowMillis: Long, leaseMillis: Long, policy: RetryPolicy): ClaimResult {
        // At Long.MAX_VALUE no lease could end after the claim, so that clock value is rejected.
        require(nowMillis >= 0 && nowMillis < Long.MAX_VALUE) { "Invalid time" }
        require(leaseMillis > 0) { "Lease must be positive" }
        val attemptsMade = when (val state = record.state) {
            is DeliveryState.Pending -> {
                if (state.nextAttemptAt > nowMillis) return ClaimResult.NotDue(record)
                state.attemptsMade
            }
            is DeliveryState.InFlight -> {
                if (state.leaseUntil > nowMillis) return ClaimResult.AlreadyClaimed(record)
                state.generation // Lease expired: that attempt counts as made.
            }
            else -> return ClaimResult.AlreadyFinal(record)
        }
        if (attemptsMade >= policy.maxAttempts) {
            return ClaimResult.BudgetExhausted(record.copy(state = DeliveryState.Exhausted(maxOf(attemptsMade, 1), nowMillis)))
        }
        val generation = attemptsMade + 1 // attemptsMade < maxAttempts <= Int.MAX_VALUE, so no overflow.
        val leaseUntil = if (nowMillis > Long.MAX_VALUE - leaseMillis) Long.MAX_VALUE else nowMillis + leaseMillis // Saturates; still > nowMillis.
        val claimed = record.copy(state = DeliveryState.InFlight(generation, nowMillis, leaseUntil))
        return ClaimResult.Claimed(claimed, AttemptToken(record.identity, generation))
    }

    /**
     * Whether the holder of [token] may start (or continue) the external send at [nowMillis]: the
     * attempt is still the in-flight one and its lease has not expired. A worker checks this
     * immediately before each send and must not send once it is false, because another worker may
     * then reclaim the delivery. This narrows, but cannot remove, the window for a duplicate.
     */
    fun mayStartSend(record: DeliveryRecord, token: AttemptToken, nowMillis: Long): Boolean {
        val state = record.state
        return token.delivery == record.identity && state is DeliveryState.InFlight &&
            state.generation == token.generation && nowMillis >= state.claimedAt && nowMillis < state.leaseUntil
    }

    /**
     * Applies the [outcome] reported by [token] at [nowMillis]. Only the current in-flight attempt
     * is accepted. A result that arrives after its lease expired but before any reclaim is still
     * accepted (the attempt may have reached its target, so recording what happened is better than
     * a blind retry); once another attempt has been claimed, the older result is rejected as stale.
     * A [nowMillis] earlier than the claim (clock rollback) is clamped to the claim time, so a
     * final state is never recorded before its attempt began.
     */
    fun complete(record: DeliveryRecord, token: AttemptToken, outcome: DeliveryOutcome, nowMillis: Long, policy: RetryPolicy): AttemptResult {
        require(nowMillis >= 0) { "Invalid time" }
        require(outcome.isValidFor(record.identity.channel)) { "Outcome is not possible for this channel" }
        if (token.delivery != record.identity) return AttemptResult.Rejected(record, RejectReason.WRONG_DELIVERY)
        return when (val state = record.state) {
            is DeliveryState.InFlight -> when {
                token.generation < state.generation -> AttemptResult.Rejected(record, RejectReason.STALE_ATTEMPT)
                token.generation > state.generation -> AttemptResult.Rejected(record, RejectReason.NO_ACTIVE_ATTEMPT)
                else -> AttemptResult.Accepted(record.copy(state = resolve(state.generation, outcome, maxOf(nowMillis, state.claimedAt), policy)))
            }
            else -> repeatOrReject(record, state, token.generation, outcome)
        }
    }

    private fun resolve(generation: Int, outcome: DeliveryOutcome, nowMillis: Long, policy: RetryPolicy): DeliveryState = when (outcome) {
        DeliveryOutcome.PostedLocally, DeliveryOutcome.HandedOff -> DeliveryState.Completed(generation, outcome, nowMillis)
        is DeliveryOutcome.Skipped -> DeliveryState.Skipped(generation, outcome.code, nowMillis)
        is DeliveryOutcome.RetryableFailure ->
            if (generation >= policy.maxAttempts) {
                DeliveryState.Exhausted(generation, nowMillis) // Also covers a budget lowered below this attempt.
            } else {
                val delay = policy.delayAfter(generation)
                DeliveryState.Pending(generation, if (nowMillis > Long.MAX_VALUE - delay) Long.MAX_VALUE else nowMillis + delay, outcome.code)
            }
    }

    /** A result for a delivery with no attempt in flight is a duplicate only if it repeats exactly what that attempt recorded. */
    private fun repeatOrReject(record: DeliveryRecord, state: DeliveryState, generation: Int, outcome: DeliveryOutcome): AttemptResult {
        val recorded: Pair<Int, DeliveryOutcome>? = when (state) {
            is DeliveryState.Pending -> state.lastFailure?.let { state.attemptsMade to DeliveryOutcome.RetryableFailure(it) }
            is DeliveryState.Completed -> state.generation to state.outcome
            is DeliveryState.Skipped -> state.generation to DeliveryOutcome.Skipped(state.code)
            is DeliveryState.Exhausted -> null // The failure codes behind exhaustion are not retained.
            is DeliveryState.InFlight -> error("Handled by caller")
        }
        val latest = when (state) {
            is DeliveryState.Pending -> state.attemptsMade
            is DeliveryState.Completed -> state.generation
            is DeliveryState.Skipped -> state.generation
            is DeliveryState.Exhausted -> state.attemptsMade
            is DeliveryState.InFlight -> state.generation
        }
        return when {
            recorded != null && recorded.first == generation && recorded.second == outcome -> AttemptResult.Duplicate(record)
            state is DeliveryState.Exhausted && generation == latest && outcome is DeliveryOutcome.RetryableFailure -> AttemptResult.Duplicate(record)
            generation < latest -> AttemptResult.Rejected(record, RejectReason.STALE_ATTEMPT)
            else -> AttemptResult.Rejected(record, RejectReason.NO_ACTIVE_ATTEMPT)
        }
    }

    /**
     * Returns a claimed but unattempted attempt [token] to PENDING, so it spends no attempt: for
     * example when notifications became blocked, or the worker stopped, after the claim but before
     * anything was posted. Only the current in-flight generation can be released (null otherwise),
     * and the caller saves it as a compare-and-set, so a release can never undo another worker's
     * claim. The attempt count returns to what it was; because the previous failure code is not
     * stored with an in-flight row, a restored count above zero records [restoredFailure]
     * ([FailureCode.NOTIFICATIONS_BLOCKED] for owner notifications; designee handoffs pass
     * [FailureCode.TIMEOUT], since their only earlier attempts are expired leases).
     */
    fun release(
        record: DeliveryRecord,
        token: AttemptToken,
        nowMillis: Long,
        restoredFailure: FailureCode = FailureCode.NOTIFICATIONS_BLOCKED
    ): DeliveryRecord? {
        require(nowMillis >= 0) { "Invalid time" }
        val state = record.state
        if (token.delivery != record.identity || state !is DeliveryState.InFlight || state.generation != token.generation) return null
        val made = state.generation - 1
        return record.copy(state = DeliveryState.Pending(made, maxOf(nowMillis, state.claimedAt), if (made == 0) null else restoredFailure))
    }

    /**
     * Finalizes an owner-local delivery whose alert is too old to notify ([OwnerNotificationExpiry])
     * as SKIPPED / EXPIRED without an attempt: a PENDING delivery keeps its attempt count, and an
     * IN_FLIGHT one only once its lease has expired (that attempt counts as made). Null if the
     * delivery is not eligible (another channel, final, or an unexpired lease).
     */
    fun expire(record: DeliveryRecord, nowMillis: Long): DeliveryRecord? {
        require(nowMillis >= 0) { "Invalid time" }
        if (record.identity.channel != DeliveryChannel.LOCAL_NOTIFICATION) return null
        val made = when (val state = record.state) {
            is DeliveryState.Pending -> state.attemptsMade
            is DeliveryState.InFlight -> if (state.leaseUntil <= nowMillis) state.generation else return null
            else -> return null
        }
        val at = when (val state = record.state) {
            is DeliveryState.InFlight -> maxOf(nowMillis, state.claimedAt)
            else -> nowMillis
        }
        return record.copy(state = DeliveryState.Skipped(made, SkipCode.EXPIRED, at))
    }

    /**
     * Designee Stage 3: finalizes an outstanding designee delivery as SKIPPED with [code] because its
     * contact changed (destination, channel consent or authorization) or was deleted, so it can never
     * be handed to the contact's new state. PENDING keeps its attempt count; IN_FLIGHT (whatever its
     * lease) counts its claimed attempt, so the claim holder's later checks or result find it final.
     * Null for owner notifications and final rows.
     */
    fun invalidate(record: DeliveryRecord, code: SkipCode, nowMillis: Long): DeliveryRecord? {
        require(nowMillis >= 0) { "Invalid time" }
        require(code == SkipCode.DESIGNEE_OPTED_OUT || code == SkipCode.DESIGNEE_NOT_AUTHORIZED) { "Not a contact-change code" }
        if (!record.identity.channel.reachesDesignee) return null
        return when (val state = record.state) {
            is DeliveryState.Pending -> record.copy(state = DeliveryState.Skipped(state.attemptsMade, code, nowMillis))
            is DeliveryState.InFlight -> record.copy(state = DeliveryState.Skipped(state.generation, code, maxOf(nowMillis, state.claimedAt)))
            else -> null
        }
    }

    /**
     * Designee Stage 4: finalizes a designee handoff whose alert is 24 hours old or more
     * ([DesigneeHandoffExpiry]) as SKIPPED / EXPIRED without an attempt: PENDING keeps its count,
     * IN_FLIGHT only once its lease has expired (that attempt counts). Null otherwise (owner
     * notifications keep [expire]; final rows and live leases are untouched).
     */
    fun expireHandoff(record: DeliveryRecord, detectedAt: Long, nowMillis: Long): DeliveryRecord? {
        require(nowMillis >= 0) { "Invalid time" }
        if (!record.identity.channel.reachesDesignee || !DesigneeHandoffExpiry.isExpired(detectedAt, nowMillis)) return null
        return when (val state = record.state) {
            is DeliveryState.Pending -> record.copy(state = DeliveryState.Skipped(state.attemptsMade, SkipCode.EXPIRED, nowMillis))
            is DeliveryState.InFlight ->
                if (state.leaseUntil <= nowMillis) record.copy(state = DeliveryState.Skipped(state.generation, SkipCode.EXPIRED, maxOf(nowMillis, state.claimedAt)))
                else null
            else -> null
        }
    }

    /** Deliveries that may be claimed now, oldest first (stable by owner, event and target). Uses persisted owners only. */
    fun due(records: Collection<DeliveryRecord>, nowMillis: Long, policy: RetryPolicy): List<DeliveryRecord> =
        records.filter { isClaimable(it, nowMillis, policy) }.sortedWith(
            compareBy<DeliveryRecord> { readyAt(it.state) }
                .thenBy { it.identity.event.userId }
                .thenBy { it.identity.event.key }
                .thenBy { it.identity.targetKey }
        )

    private fun readyAt(state: DeliveryState): Long = when (state) {
        is DeliveryState.Pending -> state.nextAttemptAt
        is DeliveryState.InFlight -> state.leaseUntil
        else -> Long.MAX_VALUE
    }
}

/**
 * The owner-notification attempts among [covers] and their generic Phase 1 text. Designee
 * deliveries never produce a device notification. Phase 2C posts one notification per delivery
 * under [TAG] (id from `OwnerNotifications.notificationId`), so alerts and accounts never overwrite
 * each other; the text is identical for all of them, so it reveals neither the alert nor its owner.
 */
internal data class LocalNotificationPlan(val text: NotificationText, val covers: List<AttemptToken>) {
    companion object {
        const val TAG = "phms-monitoring"

        /** Null when no owner-notification attempt is in [claimed]. */
        fun forClaimed(claimed: Collection<AttemptToken>): LocalNotificationPlan? {
            val local = claimed.filter { it.delivery.channel == DeliveryChannel.LOCAL_NOTIFICATION }
            if (local.isEmpty()) return null
            return LocalNotificationPlan(
                NotificationText(MonitoringNotificationText.CHANNEL_ID, MonitoringNotificationText.TITLE, MonitoringNotificationText.BODY),
                local
            )
        }
    }
}
