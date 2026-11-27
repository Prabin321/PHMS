package com.phms.app.monitoring

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/*
 * Designee Delivery Stage 1: the user-initiated handoff of one designee delivery to the device's
 * own SMS or e-mail app (SRA Objective 4 and the emulator constraint: "demonstrated by opening the
 * correct app with the information filled in"). PHMS never sends anything itself, and nothing here
 * runs from WorkManager: opening another app needs a foreground Activity and a user's tap.
 * Not yet connected to any screen.
 */

/** A pre-filled message to open in the device's composer. [destination] and [body] are never logged. */
internal class ComposerRequest(val channel: DeliveryChannel, val destination: String, val subject: String?, val body: String) {
    init {
        require(channel.reachesDesignee) { "Not a designee channel" }
        require(destination.isNotBlank() && body.isNotBlank()) { "Empty composer request" }
    }

    override fun toString(): String = "ComposerRequest(${channel.name})"
}

internal enum class LaunchResult {
    /** Android started an app for the request (or asked the user to choose one). Says nothing about sending. */
    OPENED,

    /** No installed app can compose this kind of message. */
    NO_COMPATIBLE_APP,

    /** Nothing was started (for example the screen is no longer in the foreground). */
    NOT_STARTED
}

/**
 * Opens a composer. Implementations must run synchronously on the main thread from a foreground
 * Activity, return without waiting for the user, and never send anything themselves
 * (`AndroidComposerLauncher`). Injected so the processor is testable without starting other apps.
 */
internal fun interface ComposerLauncher {
    fun launch(request: ComposerRequest): LaunchResult

    /**
     * Launches only if [authorize] runs the launch: [authorize] executes its block only while the
     * requesting login is current, atomically with session changes. Implementations that check
     * Activity state (`AndroidComposerLauncher`) do so first, then authorize and start the activity
     * in one synchronous step on the main thread.
     */
    fun launchAuthorized(request: ComposerRequest, authorize: (() -> Unit) -> Boolean): LaunchResult {
        var result = LaunchResult.NOT_STARTED
        return if (authorize { result = launch(request) }) result else LaunchResult.NOT_STARTED
    }
}

/** A validated designee delivery and its parent alert's detection time (the consent cut-off). */
internal data class HandoffDelivery(val deliveryId: Long, val record: DeliveryRecord, val detectedAt: Long)

internal sealed interface HandoffClaim {
    /** This caller holds attempt [token] until its lease expires. */
    data class Claimed(val token: AttemptToken) : HandoffClaim
    data object NotDue : HandoffClaim
    /** Another attempt holds an unexpired lease (for example a second tap). */
    data object InProgress : HandoffClaim
    /** Completed, skipped or exhausted (including a budget exhausted by this claim). */
    data object Finished : HandoffClaim
    /** Missing, or malformed (and quarantined). */
    data object Missing : HandoffClaim
    /** Another writer changed the row first. */
    data object LostRace : HandoffClaim
}

/**
 * The delivery operations a handoff needs, over the one Monitoring outbox (`alert_deliveries`).
 * The Room implementation is `RoomDesigneeDeliveryAttempts`, a thin adapter over
 * `AlertDeliveryStore`: the same claim generation, lease, compare-and-set and completion rules
 * ([DeliveryRules]) as owner notifications. Every method throws [MonitoringStorageUnavailable]
 * (and nothing else) for a storage failure.
 */
internal interface DesigneeDeliveryAttempts {
    /** The validated designee delivery [deliveryId]; null if missing, malformed or not a designee channel. */
    suspend fun current(deliveryId: Long): HandoffDelivery?

    suspend fun claim(deliveryId: Long, nowMillis: Long): HandoffClaim

    /** True if [outcome] is now the recorded result of attempt [token] (applied now, or already identically). */
    suspend fun complete(deliveryId: Long, token: AttemptToken, outcome: DeliveryOutcome, nowMillis: Long): Boolean

    /**
     * True if the claimed but unattempted [token] was returned to PENDING without spending an
     * attempt (an earlier expired attempt is recorded as [FailureCode.TIMEOUT]).
     */
    suspend fun release(deliveryId: Long, token: AttemptToken, nowMillis: Long): Boolean

    /** True if delivery [deliveryId] was finalized as SKIPPED / EXPIRED ([DeliveryRules.expireHandoff]) at [nowMillis]. */
    suspend fun expire(deliveryId: Long, nowMillis: Long): Boolean
}

internal enum class UnavailableReason {
    /** No such designee delivery for this owner (missing, another account's, malformed or an owner notification). */
    NOT_FOUND,
    /** Another attempt is in progress. */
    IN_PROGRESS,
    /** Already completed, skipped or exhausted. */
    ALREADY_FINISHED,
    NOT_DUE,
    /** The claim expired or was taken over before the composer could open; nothing was opened. */
    LEASE_LOST,
    /** The alert is 24 hours old or more ([DesigneeHandoffExpiry]); finalized as SKIPPED / EXPIRED, nothing opened. */
    EXPIRED
}

/** The truthful result of one handoff request. None of them means "sent", "delivered" or "received". */
internal sealed interface HandoffResult {
    /**
     * The device's SMS or e-mail app was opened with the message filled in, and the delivery is
     * recorded as HANDED_OFF. Not sent: the user may edit, send or discard it, unobserved by PHMS.
     */
    data object ComposerOpened : HandoffResult

    /**
     * The composer was opened but recording that failed. The delivery stays claimed until its
     * lease expires and may then be offered again (at-least-once: a second handoff is possible).
     */
    data object ComposerOpenedNotRecorded : HandoffResult

    /** No installed app can compose this message. Nothing opened, no attempt spent; may be retried. */
    data object NoCompatibleApp : HandoffResult

    /**
     * The contact is no longer this account's ([SkipCode.DESIGNEE_NOT_AUTHORIZED]), or was revoked
     * or no longer allows this channel ([SkipCode.DESIGNEE_OPTED_OUT]). Finalized as SKIPPED.
     */
    data class NotAuthorized(val code: SkipCode) : HandoffResult

    /** The contact's address for this channel is missing or invalid. Finalized as SKIPPED / NO_ADDRESS_FOR_CHANNEL. */
    data object InvalidDestination : HandoffResult

    /** The composer could not be started (for example the screen left the foreground). No attempt spent. */
    data object NotStarted : HandoffResult

    /** Not offered for [reason]; nothing was opened or changed. */
    data class Unavailable(val reason: UnavailableReason) : HandoffResult

    /** Storage failed before anything was opened; no attempt was spent where it could be avoided. Retry later. */
    data object StorageFailure : HandoffResult
}

/**
 * Hands one designee delivery to the device's composer, on the user's request.
 *
 * Sequence (one delivery, one attempt):
 * 1. Read the delivery. It must be a designee delivery whose persisted owner (its parent alert's
 *    `userId`) is [handOff]'s `viewerId`; anything else is reported as NOT_FOUND without a claim.
 * 2. Claim it (generation + lease, compare-and-set). A second tap finds it IN_PROGRESS.
 * 3. Final checks, after the last suspending reads: the coroutine is active; the claim is still
 *    the current attempt with an unexpired lease at a freshly sampled time; the contact is
 *    re-read from the owner-scoped [DesigneeDirectory] using the persisted owner and passes
 *    [DesigneeEligibility] (ownership, revocation, channel consent, destination).
 * 4. An ineligible contact is finalized as SKIPPED with its code; nothing is opened.
 * 5. Otherwise the launcher is called synchronously. OPENED completes the attempt as HANDED_OFF
 *    (recorded even if the caller is cancelled meanwhile); NO_COMPATIBLE_APP and NOT_STARTED
 *    release the claim, so an attempt that never started spends nothing.
 *
 * A claim is never held indefinitely: cancellation or a storage failure before the launch
 * releases it, and if the process dies first the lease ([HANDOFF_LEASE_MILLIS]) expires. Under
 * the existing [DeliveryRules], an expired lease counts as an attempt made (its outcome is
 * unknown), so retries remain bounded by the retry policy. Destinations and message text are
 * never logged or stored.
 */
internal class DesigneeHandoffProcessor(
    private val attempts: DesigneeDeliveryAttempts,
    private val directory: DesigneeDirectory,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Test seam: runs between the claim and the final checks, where the contact, clock or account can change. */
    private val beforeFinalCheck: suspend (deliveryId: Long) -> Unit = {},
    /** Serializes this handoff's claim, final checks, launch and result with other handoffs, expiry and contact changes ([DesigneeMutationGate]). */
    private val gate: Mutex = DesigneeMutationGate.mutex,
    /** How long a request waits for another live handoff before reporting IN_PROGRESS (bounded; never blocks a thread). */
    private val gateWaitMillis: Long = DEFAULT_GATE_WAIT_MILLIS,
    /** Where the final checks and the launch run: the main thread in the app (`Dispatchers.Main.immediate`). */
    private val launchContext: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext
) {
    /**
     * [authorize] is the launch's authorization point: it must run its block only while the
     * requesting login is still current, atomically with respect to logout, account switch and idle
     * expiry (`SessionBinding.runIfCurrent`). The default authorizes unconditionally (tests and
     * non-interactive callers, of which there are none in production).
     */
    suspend fun handOff(
        deliveryId: Long,
        viewerId: Long,
        launcher: ComposerLauncher,
        authorize: (() -> Unit) -> Boolean = { block -> block(); true }
    ): HandoffResult {
        // Read-only pre-checks; nothing is claimed or written here.
        val before = try {
            attempts.current(deliveryId)
        } catch (_: MonitoringStorageUnavailable) {
            return HandoffResult.StorageFailure
        }
        val record = before?.record
        if (record == null || record.ownerId != viewerId || !record.identity.channel.reachesDesignee) {
            return HandoffResult.Unavailable(UnavailableReason.NOT_FOUND)
        }
        finished(record)?.let { return it }
        // One live handoff at a time in this process, from the claim to the recorded result: a second
        // request cannot reclaim (even after the first one's lease ran out) while the first still runs.
        if (!acquireGate()) return HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS)
        try {
            return claimCheckLaunchAndRecord(deliveryId, launcher, authorize)
        } finally {
            gate.unlock()
        }
    }

    /** The result for a delivery that can no longer be handed off, or null. */
    private fun finished(record: DeliveryRecord): HandoffResult? {
        (record.state as? DeliveryState.Skipped)?.code?.let { code ->
            if (code in CONTACT_CHANGE_CODES) return HandoffResult.NotAuthorized(code)
            if (code == SkipCode.EXPIRED) return HandoffResult.Unavailable(UnavailableReason.EXPIRED)
        }
        return if (record.state.isFinal) HandoffResult.Unavailable(UnavailableReason.ALREADY_FINISHED) else null
    }

    /** Bounded wait for [gate] (never an indefinite block of the caller); polling, so no lock can leak on cancellation. */
    private suspend fun acquireGate(): Boolean {
        var waited = 0L
        while (!gate.tryLock()) {
            if (waited >= gateWaitMillis) return false
            delay(GATE_POLL_MILLIS)
            waited += GATE_POLL_MILLIS
        }
        return true
    }

    /** Holding [gate]: re-read, expire or claim, then the final checks, launch and recorded result. */
    private suspend fun claimCheckLaunchAndRecord(deliveryId: Long, launcher: ComposerLauncher, authorize: (() -> Unit) -> Boolean): HandoffResult {
        val current = try {
            attempts.current(deliveryId)
        } catch (_: MonitoringStorageUnavailable) {
            return HandoffResult.StorageFailure
        } ?: return HandoffResult.Unavailable(UnavailableReason.NOT_FOUND)
        val record = current.record
        finished(record)?.let { return it } // For example completed by the request we waited for.
        if (DesigneeHandoffExpiry.isExpired(current.detectedAt, nowMillis())) {
            try {
                attempts.expire(deliveryId, nowMillis()) // Durable: never offered again.
            } catch (_: MonitoringStorageUnavailable) {
                // Still not opened; the next request or screen visit finalizes it.
            }
            return HandoffResult.Unavailable(UnavailableReason.EXPIRED)
        }
        val claim = try {
            attempts.claim(deliveryId, nowMillis())
        } catch (_: MonitoringStorageUnavailable) {
            return HandoffResult.StorageFailure
        }
        val token = when (claim) {
            is HandoffClaim.Claimed -> claim.token
            HandoffClaim.NotDue -> return HandoffResult.Unavailable(UnavailableReason.NOT_DUE)
            // A live lease held by no request in this process: an earlier process that died. Retry after it expires.
            HandoffClaim.InProgress, HandoffClaim.LostRace -> return HandoffResult.Unavailable(UnavailableReason.IN_PROGRESS)
            HandoffClaim.Finished -> return HandoffResult.Unavailable(UnavailableReason.ALREADY_FINISHED)
            HandoffClaim.Missing -> return HandoffResult.Unavailable(UnavailableReason.NOT_FOUND)
        }
        check(token.delivery == record.identity) { "Claimed another delivery" }
        try {
            beforeFinalCheck(deliveryId) // Test seam: may suspend; still holding the gate.
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { releaseQuietly(deliveryId, token) }
            throw cancelled
        }
        return checkLaunchAndRecord(deliveryId, record, token, launcher, authorize)
    }

    /** The synchronous final section's decision; side effects are applied afterwards. */
    private sealed interface Final {
        data object Gone : Final
        data class Invalidated(val code: SkipCode) : Final
        data class Expired(val at: Long) : Final
        data class LeaseLost(val at: Long) : Final
        data class Ineligible(val code: SkipCode, val at: Long) : Final
        data class Launched(val result: LaunchResult) : Final
    }

    /**
     * Runs while holding [gate]: no other handoff, expiry or contact change of this process can
     * commit between these reads, the launch and its recorded result. The reads suspend; then the
     * final checks and the launch run as ONE synchronous block on [launchContext] (the main thread in
     * the app, where an Activity may be started), with no suspension point in between.
     */
    private suspend fun checkLaunchAndRecord(
        deliveryId: Long,
        record: DeliveryRecord,
        token: AttemptToken,
        launcher: ComposerLauncher,
        authorize: (() -> Unit) -> Boolean
    ): HandoffResult {
        val final: Final
        try {
            val owner = record.ownerId // Persisted owner, never the session.
            val contactId = (record.identity.recipient as Recipient.Designee).contactId
            val channel = record.identity.channel
            val contact = directory.contact(owner, contactId)
            val current = attempts.current(deliveryId) // The last suspending read before the launch.
            val caller = coroutineContext[kotlinx.coroutines.Job]
            // NonCancellable: once the block has launched, leaving it must not turn into a cancellation
            // (that would release a claim whose composer is already open). The caller's own
            // cancellation is checked explicitly, before the launch only.
            final = withContext(launchContext + NonCancellable) {
                // ---- Final checks and launch: synchronous, no suspension point. ----
                caller?.ensureActive()
                if (current == null) return@withContext Final.Gone // Account deleted or row malformed.
                (current.record.state as? DeliveryState.Skipped)?.let { skipped ->
                    // Invalidated by a contact change (or deletion) since the claim: never opened.
                    if (skipped.code in CONTACT_CHANGE_CODES) return@withContext Final.Invalidated(skipped.code)
                }
                val now = nowMillis()
                if (DesigneeHandoffExpiry.isExpired(current.detectedAt, now)) return@withContext Final.Expired(now)
                if (!DeliveryRules.mayStartSend(current.record, token, now)) return@withContext Final.LeaseLost(now)
                when (val decision = DesigneeEligibility.decide(contact, owner, contactId, channel, current.detectedAt)) {
                    is DesigneeChannelDecision.Ineligible -> Final.Ineligible(decision.code, now)
                    is DesigneeChannelDecision.Eligible -> {
                        val message = DesigneeMessageText.forChannel(channel)
                        val request = ComposerRequest(channel, decision.destination, message.subject, message.body)
                        Final.Launched(
                            try {
                                launcher.launchAuthorized(request, authorize) // The authorization point: session checked atomically with the launch.
                            } catch (_: RuntimeException) {
                                LaunchResult.NOT_STARTED // A synchronous failure to start an activity opened nothing.
                            }
                        )
                    }
                }
            }
        } catch (_: MonitoringStorageUnavailable) {
            releaseQuietly(deliveryId, token) // Not attempted: spend nothing if the store recovers.
            return HandoffResult.StorageFailure
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { releaseQuietly(deliveryId, token) } // Cancelled before any launch.
            throw cancelled
        }
        return withContext(NonCancellable) { // Record what actually happened, even if the caller was cancelled.
            try {
                when (final) {
                    Final.Gone -> HandoffResult.Unavailable(UnavailableReason.NOT_FOUND)
                    is Final.Invalidated -> HandoffResult.NotAuthorized(final.code)
                    is Final.Expired -> {
                        // Became 24 hours old while claimed: give the claim back unspent, then finalize it.
                        if (attempts.release(deliveryId, token, final.at)) attempts.expire(deliveryId, final.at)
                        HandoffResult.Unavailable(UnavailableReason.EXPIRED)
                    }
                    is Final.LeaseLost -> {
                        attempts.release(deliveryId, token, final.at) // Returned only if still ours; never opened.
                        HandoffResult.Unavailable(UnavailableReason.LEASE_LOST)
                    }
                    is Final.Ineligible -> finalizeSkipped(deliveryId, token, final.code, final.at)
                    is Final.Launched -> when (final.result) {
                        LaunchResult.OPENED ->
                            if (attempts.complete(deliveryId, token, DeliveryOutcome.HandedOff, nowMillis())) HandoffResult.ComposerOpened
                            else HandoffResult.ComposerOpenedNotRecorded
                        LaunchResult.NO_COMPATIBLE_APP -> releaseQuietly(deliveryId, token).let { HandoffResult.NoCompatibleApp }
                        LaunchResult.NOT_STARTED -> releaseQuietly(deliveryId, token).let { HandoffResult.NotStarted }
                    }
                }
            } catch (_: MonitoringStorageUnavailable) {
                if (final is Final.Launched && final.result == LaunchResult.OPENED) HandoffResult.ComposerOpenedNotRecorded
                else HandoffResult.StorageFailure
            }
        }
    }

    private suspend fun finalizeSkipped(deliveryId: Long, token: AttemptToken, code: SkipCode, now: Long): HandoffResult {
        if (!attempts.complete(deliveryId, token, DeliveryOutcome.Skipped(code), now)) {
            return HandoffResult.Unavailable(UnavailableReason.LEASE_LOST)
        }
        return if (code == SkipCode.NO_ADDRESS_FOR_CHANNEL) HandoffResult.InvalidDestination else HandoffResult.NotAuthorized(code)
    }

    /** Best effort: if this fails too, the lease bounds the claim. */
    private suspend fun releaseQuietly(deliveryId: Long, token: AttemptToken) {
        try {
            attempts.release(deliveryId, token, nowMillis())
        } catch (_: MonitoringStorageUnavailable) {
            // The lease expires on its own.
        }
    }

    companion object {
        /** Long enough for one tap-to-launch, short enough that an interrupted claim frees quickly. */
        const val HANDOFF_LEASE_MILLIS = 60_000L
        const val DEFAULT_GATE_WAIT_MILLIS = 5_000L
        private const val GATE_POLL_MILLIS = 25L

        /** Skips that mean "the contact changed, was revoked or was deleted": reported as [HandoffResult.NotAuthorized]. */
        private val CONTACT_CHANGE_CODES = setOf(SkipCode.DESIGNEE_OPTED_OUT, SkipCode.DESIGNEE_NOT_AUTHORIZED)
    }
}

/**
 * Designee Stage 3/4: the in-process synchronization boundary between handoffs, handoff expiry and
 * contact changes. [DesigneeHandoffProcessor] holds [mutex] from its claim through the final reads,
 * the composer launch and the recorded result (so no second request can reclaim a live handoff);
 * handoff expiry holds it for its writes; `DesigneeRepository` holds it around every contact mutation's transaction (which
 * also invalidates that contact's outstanding deliveries). So a contact edit commits either before
 * the final reads (the handoff then sees the invalidated row and opens nothing) or after the result
 * is recorded (the handoff used the earlier, still-consented destination, and the edit does not
 * touch the completed row). Never held across a suspension that waits for the user, and never nested.
 * It covers this app process only, which is the only writer of contacts.
 */
internal object DesigneeMutationGate {
    val mutex = Mutex()
}
