package com.phms.app.data

import com.phms.app.monitoring.AttemptResult
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryRules
import com.phms.app.monitoring.DeliveryState
import com.phms.app.monitoring.FailureCode
import com.phms.app.monitoring.NotificationAvailability
import com.phms.app.monitoring.OwnerNotificationExpiry
import com.phms.app.monitoring.OwnerNotifier
import com.phms.app.monitoring.PostResult
import com.phms.app.monitoring.RetryPolicy
import com.phms.app.monitoring.SkipCode
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Monitoring Phase 2C: processes persisted owner-local notification deliveries (MON-004) from
 * the one durable queue ([AlertDeliveryStore]). Used by the WorkManager worker; testable directly.
 *
 * - **Owner channel only:** only [DeliveryChannel.LOCAL_NOTIFICATION] rows are selected; SMS and
 *   e-mail rows are never claimed, expired, posted or completed here.
 * - **Persisted ownership, no session:** the owner is each delivery's parent alert. No
 *   SessionManager is used and no login is needed: these deliveries were authorized when the owner
 *   saved the reading, and the notification reveals nothing (generic text, no extras).
 * - **24-hour expiry first, always:** stale owner deliveries are finalized as SKIPPED / EXPIRED
 *   without an attempt, even while notifications are blocked, so re-enabling them later never
 *   releases a backlog ([OwnerNotificationExpiry]).
 * - **One delivery at a time:** availability is re-checked before every claim, so a run that finds
 *   notifications blocked claims nothing more; there is never a claimed batch to strand.
 * - **Final checks just before posting:** after one fresh lookup, synchronously: not stopped or
 *   cancelled, still this attempt with an unexpired lease at a newly sampled time, account and alert
 *   still exist, alert still unread and not expired, and notifications still available. A claim that
 *   fails a check without being attempted is released (no attempt spent). Only the claimed token
 *   completes the attempt; results of reclaimed attempts are rejected as stale.
 * - **Unavoidable race:** the final database check and Android's post are not atomic. In the
 *   milliseconds between them the owner may view the alert, the account may be deleted or settings
 *   may change; the next run's reconciliation then cancels the notification. Processing is
 *   at-least-once and best effort: a post means "handed to Android", never "seen by the user".
 */
internal class OwnerNotificationProcessor(
    database: PhmsDatabase,
    private val notifier: OwnerNotifier,
    policy: RetryPolicy = RetryPolicy(),
    leaseMillis: Long = AlertDeliveryStore.DEFAULT_LEASE_MILLIS,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /**
     * Test seam: runs while the attempt is suspended between its claim and the final lookup, where
     * a real worker can be cancelled or the owner, account, clock or settings can change.
     */
    private val beforeFinalLookup: suspend (deliveryId: Long) -> Unit = {}
) {
    private val store = AlertDeliveryStore(database, policy, leaseMillis)
    private val dao = database.monitoringDao()

    /** Counts only: no ids, owners or health data (safe to log or test). */
    data class RunSummary(
        /** The last availability observed in this run. */
        val availability: NotificationAvailability,
        val posted: Int = 0,
        val retryScheduled: Int = 0,
        val skippedViewed: Int = 0,
        /** Finalized as SKIPPED / EXPIRED (24-hour rule), without an attempt. */
        val expired: Int = 0,
        val exhausted: Int = 0,
        val quarantined: Int = 0,
        /** Claimed but not attempted, and returned to PENDING without spending the attempt. */
        val released: Int = 0,
        /** The claim was no longer ours (lease expired and reclaimed, or changed) before posting: not posted. */
        val leaseLost: Int = 0,
        /** Result rejected because another attempt reclaimed the delivery, or the row changed first. */
        val stale: Int = 0,
        /** The delivery or its account disappeared (or became malformed) before posting or saving. */
        val missing: Int = 0,
        /** The run stopped early (worker stopped, coroutine cancelled, or notifications blocked mid-run). */
        val stoppedEarly: Boolean = false,
        val cancelledNotifications: Int = 0
    )

    /** One run: expiry, then up to [maxDeliveries] deliveries one at a time, then stale-notification cleanup. */
    suspend fun run(maxDeliveries: Int = 50, isStopped: () -> Boolean = { false }): RunSummary {
        require(maxDeliveries > 0) { "Invalid limit" }
        var summary = RunSummary(notifier.availability(), expired = store.expireStale(nowMillis()))
        var handled = 0
        while (handled < maxDeliveries) {
            if (isStopped() || !coroutineContext.isActive) {
                summary = summary.copy(stoppedEarly = true)
                break
            }
            val availability = notifier.availability()
            summary = summary.copy(availability = availability)
            if (availability != NotificationAvailability.AVAILABLE) break // Claim nothing while blocked; resume on a later run.
            val batch = store.claimDue(nowMillis(), DeliveryChannel.LOCAL_NOTIFICATION, limit = 1)
            summary = summary.copy(exhausted = summary.exhausted + batch.exhausted, quarantined = summary.quarantined + batch.quarantined)
            val claim = batch.claimed.singleOrNull() ?: break // Nothing due.
            handled++
            val (next, stop) = attempt(claim, summary, isStopped)
            summary = next
            if (stop) {
                summary = summary.copy(stoppedEarly = true)
                break
            }
        }
        return summary.copy(cancelledNotifications = reconcile())
    }

    /** One claimed delivery. Returns the updated summary and whether the run must stop. */
    private suspend fun attempt(
        claim: AlertDeliveryStore.ClaimOutcome.Claimed,
        summary: RunSummary,
        isStopped: () -> Boolean
    ): Pair<RunSummary, Boolean> {
        check(claim.token.delivery.channel == DeliveryChannel.LOCAL_NOTIFICATION) { "Not an owner notification" }
        val id = claim.deliveryId
        val token = claim.token
        if (claim.alertViewed) return complete(id, claim, DeliveryOutcome.Skipped(SkipCode.ALREADY_VIEWED), summary) to false
        var posting = false
        try {
            beforeFinalLookup(id)
            val current = store.current(id) // The last suspending read before the post.
            // ---- Final checks: synchronous from here to the post. ----
            coroutineContext.ensureActive()
            if (isStopped()) return release(id, token, summary) to true
            if (current == null) return summary.copy(missing = summary.missing + 1) to false // Account deleted, or row malformed.
            val now = nowMillis()
            if (!DeliveryRules.mayStartSend(current.record, token, now)) {
                // Lease expired (or the row moved on). Return it if it is still ours; never post.
                return when (store.release(id, token, now)) {
                    is AlertDeliveryStore.ReleaseOutcome.Released -> summary.copy(released = summary.released + 1)
                    else -> summary.copy(leaseLost = summary.leaseLost + 1)
                } to false
            }
            if (current.alertViewed) return complete(id, claim, DeliveryOutcome.Skipped(SkipCode.ALREADY_VIEWED), summary) to false
            if (OwnerNotificationExpiry.isExpired(current.detectedAt, now)) {
                return when (store.release(id, token, now, expire = true)) {
                    is AlertDeliveryStore.ReleaseOutcome.Released -> summary.copy(expired = summary.expired + 1)
                    else -> summary.copy(leaseLost = summary.leaseLost + 1)
                } to false
            }
            if (notifier.availability() != NotificationAvailability.AVAILABLE) return release(id, token, summary) to true
            posting = true
            val result = notifier.post(id)
            val outcome = when (result) {
                PostResult.Posted -> DeliveryOutcome.PostedLocally
                PostResult.Blocked -> DeliveryOutcome.RetryableFailure(FailureCode.NOTIFICATIONS_BLOCKED) // Blocked during the post itself.
                PostResult.TransientFailure -> DeliveryOutcome.RetryableFailure(FailureCode.TRANSIENT)
            }
            return complete(id, claim, outcome, summary) to (result == PostResult.Blocked)
        } catch (cancelled: CancellationException) {
            if (!posting) withContext(NonCancellable) { store.release(id, token, nowMillis()) } // Not attempted: spend nothing.
            throw cancelled
        }
    }

    private suspend fun release(id: Long, token: com.phms.app.monitoring.AttemptToken, summary: RunSummary): RunSummary =
        when (store.release(id, token, nowMillis())) {
            is AlertDeliveryStore.ReleaseOutcome.Released -> summary.copy(released = summary.released + 1)
            AlertDeliveryStore.ReleaseOutcome.Missing -> summary.copy(missing = summary.missing + 1)
            else -> summary.copy(leaseLost = summary.leaseLost + 1)
        }

    private suspend fun complete(
        id: Long,
        claim: AlertDeliveryStore.ClaimOutcome.Claimed,
        outcome: DeliveryOutcome,
        summary: RunSummary
    ): RunSummary = when (val result = store.complete(id, claim.token, outcome, nowMillis())) {
        is AlertDeliveryStore.CompleteOutcome.Applied -> when (val applied = result.result) {
            is AttemptResult.Accepted -> when {
                outcome == DeliveryOutcome.PostedLocally -> summary.copy(posted = summary.posted + 1)
                outcome is DeliveryOutcome.Skipped -> summary.copy(skippedViewed = summary.skippedViewed + 1)
                applied.record.state is DeliveryState.Exhausted -> summary.copy(exhausted = summary.exhausted + 1)
                else -> summary.copy(retryScheduled = summary.retryScheduled + 1)
            }
            is AttemptResult.Duplicate, is AttemptResult.Rejected -> summary.copy(stale = summary.stale + 1)
        }
        AlertDeliveryStore.CompleteOutcome.LostRace, AlertDeliveryStore.CompleteOutcome.Malformed -> summary.copy(stale = summary.stale + 1)
        AlertDeliveryStore.CompleteOutcome.Missing -> summary.copy(missing = summary.missing + 1)
    }

    /**
     * Cancels PHMS notifications whose delivery no longer exists (its account was deleted) or whose
     * alert the owner has already seen or dismissed. Identity is the full delivery id, so another
     * delivery's (or account's) notification is never touched. Returns how many were cancelled.
     */
    suspend fun reconcile(): Int {
        val active = notifier.activeDeliveryIds()
        if (active.isEmpty()) return 0
        val keep = dao.unviewedLocalDeliveryIds(active.toList()).toSet()
        val stale = active - keep
        stale.forEach(notifier::cancel)
        return stale.size
    }
}
