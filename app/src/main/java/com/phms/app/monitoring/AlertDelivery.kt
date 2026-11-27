package com.phms.app.monitoring

/*
 * Delivery identity, outcomes, deduplication and retry policy (pure; no worker is running and
 * nothing is delivered in Phase 1). Event identity (one alert) and delivery identity (one target
 * for that alert) are separate: one event may have several deliveries, and retrying a delivery
 * never creates a new event. External delivery cannot be guaranteed exactly once; processing is
 * designed to be idempotent so a retry after an uncertain outcome is safe.
 */

/** Where a delivery goes. Recipients are opaque references; no Communication classes are used. */
internal sealed interface Recipient {
    /** The account owner, through a notification on this device. */
    data object Owner : Recipient

    /** A designee (emergency contact) of the same account; the id is resolved by Communication later. */
    data class Designee(val contactId: Long) : Recipient {
        init {
            require(contactId > 0) { "Invalid designee id" }
        }
    }
}

internal enum class DeliveryChannel(val reachesDesignee: Boolean) {
    /** A notification posted on this device. It is NOT delivery to any designee. */
    LOCAL_NOTIFICATION(reachesDesignee = false),
    DESIGNEE_SMS(reachesDesignee = true),
    DESIGNEE_EMAIL(reachesDesignee = true)
}

/** Identity of one delivery target for one event; deduplicates deliveries, not events. */
internal data class DeliveryIdentity(val event: EventIdentity, val channel: DeliveryChannel, val recipient: Recipient) {
    init {
        require(channel.reachesDesignee == (recipient is Recipient.Designee)) {
            "Local notifications go to the owner; SMS and e-mail go to designees"
        }
    }

    /** Stable text for a future unique index, e.g. `LOCAL_NOTIFICATION|owner`. */
    val targetKey: String
        get() = "${channel.name}|" + when (recipient) {
            Recipient.Owner -> "owner"
            is Recipient.Designee -> "contact:${recipient.contactId}"
        }
}

/** Structured reasons (no free text, so no health data can reach a stored reason or a log). */
internal enum class FailureCode { TRANSIENT, SERVICE_UNAVAILABLE, TIMEOUT }

internal enum class SkipCode { NOTIFICATIONS_DISABLED, NO_ADDRESS_FOR_CHANNEL, DESIGNEE_OPTED_OUT, DESIGNEE_NOT_AUTHORIZED, CHANNEL_UNAVAILABLE }

/**
 * Result of one attempt. There is deliberately no "received by designee" value: PHMS can at most
 * hand a message to an SMS service or an e-mail app and cannot observe receipt.
 */
internal sealed interface DeliveryOutcome {
    /** A local notification was posted. Valid only for [DeliveryChannel.LOCAL_NOTIFICATION]; proves nothing about designees. */
    data object PostedLocally : DeliveryOutcome

    /** Handed to an SMS service or e-mail app; receipt is not confirmed. Valid only for designee channels. */
    data object HandedOff : DeliveryOutcome

    /** May succeed later; eligible for retry. */
    data class RetryableFailure(val code: FailureCode) : DeliveryOutcome

    /** Will not succeed by retrying. */
    data class Skipped(val code: SkipCode) : DeliveryOutcome

    /** Whether this outcome can be the result of an attempt on [channel]. */
    fun isValidFor(channel: DeliveryChannel): Boolean = when (this) {
        PostedLocally -> channel == DeliveryChannel.LOCAL_NOTIFICATION
        HandedOff -> channel.reachesDesignee
        is RetryableFailure, is Skipped -> true
    }
}

/** Event-level deduplication rule. In Phase 2 the database unique index is the authority; this states the rule. */
internal object AlertDeduplication {
    enum class Decision { RECORD, ALREADY_RECORDED }

    fun decide(event: MonitoringEvent, alreadyRecorded: (EventIdentity) -> Boolean): Decision =
        if (alreadyRecorded(event.identity)) Decision.ALREADY_RECORDED else Decision.RECORD
}

/**
 * Bounded exponential backoff for retryable delivery failures. Delays are deterministic (no
 * jitter) and capped; they are earliest-retry times, not delivery guarantees (Android may run
 * background work later).
 */
internal data class RetryPolicy(
    val initialDelayMillis: Long = 60_000L,
    val multiplier: Int = 2,
    val maxDelayMillis: Long = 6 * 60 * 60_000L,
    val maxAttempts: Int = 8
) {
    init {
        require(initialDelayMillis > 0) { "Initial delay must be positive" }
        require(multiplier >= 1) { "Multiplier must be at least 1" }
        require(maxDelayMillis >= initialDelayMillis) { "Max delay below initial delay" }
        require(maxAttempts >= 1) { "At least one attempt" }
    }

    /** What happens to a delivery after an attempt. Completed, skipped and exhausted are all terminal but distinct. */
    sealed interface Next {
        data class RetryAt(val atMillis: Long) : Next
        /** Posted locally or handed off; nothing further to do. */
        data object Completed : Next
        /** Will not be attempted again for a structured reason. */
        data class Skipped(val code: SkipCode) : Next
        /** Retryable failures used up all [maxAttempts]. */
        data object Exhausted : Next
    }

    /** Delay before the retry that follows attempt number [attemptsMade] (1 = the first attempt failed). */
    fun delayAfter(attemptsMade: Int): Long {
        require(attemptsMade >= 1) { "No attempt made yet" }
        if (multiplier == 1) return initialDelayMillis // Constant; independent of the attempt count.
        var delay = initialDelayMillis
        for (attempt in 2..attemptsMade) {
            if (delay > maxDelayMillis / multiplier) return maxDelayMillis
            delay *= multiplier
            if (delay >= maxDelayMillis) return maxDelayMillis
        }
        return delay
    }

    /**
     * What to do after [attemptsMade] attempts on [channel], the last of which ended with
     * [outcome] at [nowMillis]. Inputs are validated before the outcome is considered.
     */
    fun next(channel: DeliveryChannel, attemptsMade: Int, outcome: DeliveryOutcome, nowMillis: Long): Next {
        require(attemptsMade in 1..maxAttempts) { "Attempt count out of range" }
        require(nowMillis >= 0) { "Invalid time" }
        require(outcome.isValidFor(channel)) { "Outcome is not possible for this channel" }
        return when (outcome) {
            DeliveryOutcome.PostedLocally, DeliveryOutcome.HandedOff -> Next.Completed
            is DeliveryOutcome.Skipped -> Next.Skipped(outcome.code)
            is DeliveryOutcome.RetryableFailure -> {
                if (attemptsMade >= maxAttempts) {
                    Next.Exhausted
                } else {
                    val delay = delayAfter(attemptsMade)
                    Next.RetryAt(if (nowMillis > Long.MAX_VALUE - delay) Long.MAX_VALUE else nowMillis + delay)
                }
            }
        }
    }
}
