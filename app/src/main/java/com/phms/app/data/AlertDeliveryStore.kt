package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.monitoring.AttemptResult
import com.phms.app.monitoring.AttemptToken
import com.phms.app.monitoring.ClaimResult
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryRecord
import com.phms.app.monitoring.DeliveryRules
import com.phms.app.monitoring.RetryPolicy

/**
 * Durable delivery attempts for background processing (no worker runs yet). It uses persisted
 * owners only, never the interactive SessionManager: each delivery's owner is its parent alert's
 * `userId`. Every state change is the pure [DeliveryRules] decision applied as a compare-and-set
 * on the row's `rowVersion`, so two workers (even in different processes or Room instances) cannot
 * both claim, or both complete, the same attempt. Processing is at-least-once: exactly-once
 * external delivery is not claimed, and no delivery timing is guaranteed.
 *
 * Queue scanning ([claimDue]) walks due rows in (due time, id) order with a keyset cursor, so
 * rows that cannot be claimed never hide later ones. Each candidate is resolved: claimed;
 * finalized as EXHAUSTED when its budget is used (including an expired final attempt); or, if it
 * does not validate (including a malformed parent alert), QUARANTINED: taken out of the queue
 * without ever being decoded into, or sent as, a delivery.
 */
internal class AlertDeliveryStore(
    private val database: PhmsDatabase,
    private val policy: RetryPolicy = RetryPolicy(),
    private val leaseMillis: Long = DEFAULT_LEASE_MILLIS
) {
    private val dao = database.monitoringDao()

    init {
        require(leaseMillis > 0) { "Lease must be positive" }
    }

    sealed interface ClaimOutcome {
        /** This caller holds attempt [token] of delivery [deliveryId], owned by [ownerId], until its lease expires. */
        data class Claimed(val deliveryId: Long, val ownerId: Long, val token: AttemptToken) : ClaimOutcome
        /** Not claimed for the reason in [result] (not due, held, final); a [ClaimResult.BudgetExhausted] was saved. */
        data class NotClaimed(val result: ClaimResult) : ClaimOutcome
        /** Another writer changed the row first. */
        data object LostRace : ClaimOutcome
        data object Malformed : ClaimOutcome
        data object Missing : ClaimOutcome
    }

    sealed interface CompleteOutcome {
        data class Applied(val result: AttemptResult) : CompleteOutcome
        data object LostRace : CompleteOutcome
        data object Malformed : CompleteOutcome
        data object Missing : CompleteOutcome
    }

    /** What one [claimDue] scan did. [scanned] counts candidate rows examined (bounded by `maxScan`). */
    data class ClaimBatch(
        val claimed: List<ClaimOutcome.Claimed>,
        val exhausted: Int,
        val quarantined: Int,
        val lostRaces: Int,
        val scanned: Int
    )

    /**
     * Claims up to [limit] due deliveries at [nowMillis], earliest due first, examining at most
     * [maxScan] candidates in pages of [pageSize]. Over-budget rows are finalized and malformed rows
     * quarantined as they are met, so they never block the queue. The cursor only moves forward,
     * so the scan always terminates.
     */
    suspend fun claimDue(nowMillis: Long, limit: Int = 50, pageSize: Int = 50, maxScan: Int = 1_000): ClaimBatch {
        require(limit > 0 && pageSize > 0 && maxScan > 0) { "Invalid limit" }
        require(nowMillis >= 0 && nowMillis < Long.MAX_VALUE) { "Invalid time" }
        val claimed = mutableListOf<ClaimOutcome.Claimed>()
        var exhausted = 0
        var quarantined = 0
        var lost = 0
        var scanned = 0
        var afterReadyAt = Long.MIN_VALUE
        var afterId = Long.MIN_VALUE
        while (claimed.size < limit && scanned < maxScan) {
            val page = dao.claimCandidates(nowMillis, afterReadyAt, afterId, minOf(pageSize, maxScan - scanned))
            if (page.isEmpty()) break
            for (row in page) {
                scanned++
                when (val outcome = claimRow(row.delivery.id, nowMillis)) {
                    is ClaimOutcome.Claimed -> claimed += outcome
                    is ClaimOutcome.NotClaimed -> if (outcome.result is ClaimResult.BudgetExhausted) exhausted++
                    ClaimOutcome.Malformed -> quarantined++
                    ClaimOutcome.LostRace -> lost++
                    ClaimOutcome.Missing -> Unit
                }
                if (claimed.size >= limit) break
            }
            val last = page.last()
            afterReadyAt = last.readyAt
            afterId = last.delivery.id
        }
        return ClaimBatch(claimed, exhausted, quarantined, lost, scanned)
    }

    /** Claims delivery [deliveryId] at [nowMillis]; a malformed row is quarantined and reported as [ClaimOutcome.Malformed]. */
    suspend fun claim(deliveryId: Long, nowMillis: Long): ClaimOutcome {
        require(nowMillis >= 0 && nowMillis < Long.MAX_VALUE) { "Invalid time" }
        return claimRow(deliveryId, nowMillis)
    }

    private suspend fun claimRow(deliveryId: Long, nowMillis: Long): ClaimOutcome = database.withTransaction {
        val row = dao.delivery(deliveryId) ?: return@withTransaction ClaimOutcome.Missing
        val record = MonitoringRowMapper.deliveryRecord(row) ?: return@withTransaction quarantine(row.delivery)
        when (val result = DeliveryRules.claim(record, nowMillis, leaseMillis, policy)) {
            is ClaimResult.Claimed ->
                if (save(row.delivery, result.record)) ClaimOutcome.Claimed(deliveryId, record.ownerId, result.token) else ClaimOutcome.LostRace
            is ClaimResult.BudgetExhausted -> if (save(row.delivery, result.record)) ClaimOutcome.NotClaimed(result) else ClaimOutcome.LostRace
            else -> ClaimOutcome.NotClaimed(result)
        }
    }

    /**
     * Pre-send check: true only if [token] is still the in-flight attempt of [deliveryId] and its
     * lease has not expired at [nowMillis]. A worker must call this immediately before starting an
     * external send and must not send when it is false. It narrows, but cannot close, the window in
     * which a lease expires mid-send, so duplicates remain possible (at-least-once).
     */
    suspend fun isLeaseCurrent(deliveryId: Long, token: AttemptToken, nowMillis: Long): Boolean =
        record(deliveryId)?.let { DeliveryRules.mayStartSend(it, token, nowMillis) } ?: false

    /** Applies the result of attempt [token]; only the holder of the current generation changes the row. */
    suspend fun complete(deliveryId: Long, token: AttemptToken, outcome: DeliveryOutcome, nowMillis: Long): CompleteOutcome =
        database.withTransaction {
            val row = dao.delivery(deliveryId) ?: return@withTransaction CompleteOutcome.Missing
            val record = MonitoringRowMapper.deliveryRecord(row) ?: return@withTransaction CompleteOutcome.Malformed
            when (val result = DeliveryRules.complete(record, token, outcome, nowMillis, policy)) {
                is AttemptResult.Accepted -> if (save(row.delivery, result.record)) CompleteOutcome.Applied(result) else CompleteOutcome.LostRace
                else -> CompleteOutcome.Applied(result) // Duplicate or rejected: nothing to write.
            }
        }

    /** The validated record for [deliveryId], or null if missing or malformed. */
    suspend fun record(deliveryId: Long): DeliveryRecord? = dao.delivery(deliveryId)?.let(MonitoringRowMapper::deliveryRecord)

    private suspend fun quarantine(row: AlertDeliveryEntity): ClaimOutcome =
        if (dao.quarantineDelivery(row.id, row.rowVersion) == 1) ClaimOutcome.Malformed else ClaimOutcome.LostRace

    private suspend fun save(row: AlertDeliveryEntity, record: DeliveryRecord): Boolean {
        val c = MonitoringRowMapper.columns(record.state)
        return dao.compareAndSetDelivery(
            row.id, row.rowVersion, c.state, c.attempts, c.nextAttemptAt, c.claimedAt, c.leaseUntil,
            c.lastFailureCode, c.resultCode, c.finishedAt
        ) == 1
    }

    companion object {
        const val DEFAULT_LEASE_MILLIS = 5 * 60_000L
    }
}
