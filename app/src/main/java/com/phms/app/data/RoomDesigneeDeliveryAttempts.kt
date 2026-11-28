package com.phms.app.data

import android.database.SQLException
import com.phms.app.monitoring.AttemptResult
import com.phms.app.monitoring.AttemptToken
import com.phms.app.monitoring.ClaimResult
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DesigneeDeliveryAttempts
import com.phms.app.monitoring.DesigneeHandoffProcessor
import com.phms.app.monitoring.FailureCode
import com.phms.app.monitoring.HandoffClaim
import com.phms.app.monitoring.HandoffDelivery
import com.phms.app.monitoring.MonitoringStorageUnavailable
import com.phms.app.monitoring.RetryPolicy

/**
 * Designee Delivery Stage 1: [DesigneeDeliveryAttempts] over the one Monitoring outbox. A thin
 * adapter over [AlertDeliveryStore], so designee handoffs use exactly the owner-notification
 * claim, lease, compare-and-set and completion rules; no second queue. Owners come from each
 * delivery's parent alert. A SQLite failure is reported as [MonitoringStorageUnavailable].
 */
internal class RoomDesigneeDeliveryAttempts(
    database: PhmsDatabase,
    policy: RetryPolicy = RetryPolicy(),
    leaseMillis: Long = DesigneeHandoffProcessor.HANDOFF_LEASE_MILLIS
) : DesigneeDeliveryAttempts {
    private val store = AlertDeliveryStore(database, policy, leaseMillis)

    override suspend fun current(deliveryId: Long): HandoffDelivery? = storage {
        store.current(deliveryId)
            ?.takeIf { it.record.identity.channel.reachesDesignee }
            ?.let { HandoffDelivery(deliveryId, it.record, it.detectedAt) }
    }

    override suspend fun claim(deliveryId: Long, nowMillis: Long): HandoffClaim = storage {
        when (val outcome = store.claim(deliveryId, nowMillis)) {
            is AlertDeliveryStore.ClaimOutcome.Claimed ->
                if (outcome.token.delivery.channel.reachesDesignee) {
                    HandoffClaim.Claimed(outcome.token)
                } else {
                    store.release(deliveryId, outcome.token, nowMillis) // Owner notifications are the worker's; give it back unspent.
                    HandoffClaim.Missing
                }
            is AlertDeliveryStore.ClaimOutcome.NotClaimed -> when (outcome.result) {
                is ClaimResult.NotDue -> HandoffClaim.NotDue
                is ClaimResult.AlreadyClaimed -> HandoffClaim.InProgress
                is ClaimResult.AlreadyFinal, is ClaimResult.BudgetExhausted -> HandoffClaim.Finished
                is ClaimResult.Claimed -> error("Claimed is reported as ClaimOutcome.Claimed")
            }
            AlertDeliveryStore.ClaimOutcome.LostRace -> HandoffClaim.LostRace
            AlertDeliveryStore.ClaimOutcome.Malformed, AlertDeliveryStore.ClaimOutcome.Missing -> HandoffClaim.Missing
        }
    }

    override suspend fun complete(deliveryId: Long, token: AttemptToken, outcome: DeliveryOutcome, nowMillis: Long): Boolean = storage {
        when (val result = store.complete(deliveryId, token, outcome, nowMillis)) {
            is AlertDeliveryStore.CompleteOutcome.Applied -> result.result is AttemptResult.Accepted || result.result is AttemptResult.Duplicate
            else -> false
        }
    }

    override suspend fun release(deliveryId: Long, token: AttemptToken, nowMillis: Long): Boolean = storage {
        store.release(deliveryId, token, nowMillis, restoredFailure = FailureCode.TIMEOUT) is AlertDeliveryStore.ReleaseOutcome.Released
    }

    override suspend fun expire(deliveryId: Long, nowMillis: Long): Boolean = storage { store.expireDesignee(deliveryId, nowMillis) }

    private inline fun <T> storage(block: () -> T): T = try {
        block()
    } catch (failure: SQLException) {
        throw MonitoringStorageUnavailable(failure)
    }
}
