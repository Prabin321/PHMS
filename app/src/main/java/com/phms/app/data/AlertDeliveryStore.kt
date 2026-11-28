package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.monitoring.AttemptResult
import com.phms.app.monitoring.AttemptToken
import com.phms.app.monitoring.ClaimResult
import com.phms.app.monitoring.DeliveryChannel
import com.phms.app.monitoring.DeliveryOutcome
import com.phms.app.monitoring.DeliveryRecord
import com.phms.app.monitoring.DeliveryRules
import com.phms.app.monitoring.FailureCode
import com.phms.app.monitoring.OwnerNotificationExpiry
import com.phms.app.monitoring.RetryPolicy
import com.phms.app.monitoring.SkipCode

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
        /**
         * This caller holds attempt [token] of delivery [deliveryId], owned by [ownerId], until its
         * lease expires. [alertViewed]: the owner had already seen or dismissed the parent alert in
         * the app when it was claimed.
         */
        data class Claimed(val deliveryId: Long, val ownerId: Long, val token: AttemptToken, val alertViewed: Boolean = false) : ClaimOutcome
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

    sealed interface ReleaseOutcome {
        /** The unattempted claim was returned (PENDING, or SKIPPED / EXPIRED) without spending an attempt. */
        data class Released(val record: DeliveryRecord) : ReleaseOutcome
        /** The attempt is no longer the current in-flight one (completed, reclaimed or released). */
        data object NotHeld : ReleaseOutcome
        data object LostRace : ReleaseOutcome
        data object Missing : ReleaseOutcome
        data object Malformed : ReleaseOutcome
    }

    /** A validated delivery together with its parent alert's state, read in one query. */
    data class Current(val record: DeliveryRecord, val alertViewed: Boolean, val detectedAt: Long)

    /** What one [claimDue] scan did. [scanned] counts candidate rows examined (bounded by `maxScan`). */
    data class ClaimBatch(
        val claimed: List<ClaimOutcome.Claimed>,
        val exhausted: Int,
        val quarantined: Int,
        val lostRaces: Int,
        val scanned: Int
    )

    /**
     * Claims up to [limit] due deliveries of [channel] only at [nowMillis], earliest due first, examining at most
     * [maxScan] candidates in pages of [pageSize]. Over-budget rows are finalized and malformed rows
     * quarantined as they are met, so they never block the queue. The cursor only moves forward,
     * so the scan always terminates.
     */
    suspend fun claimDue(nowMillis: Long, channel: DeliveryChannel, limit: Int = 50, pageSize: Int = 50, maxScan: Int = 1_000): ClaimBatch {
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
            val page = dao.claimCandidates(nowMillis, channel.name, afterReadyAt, afterId, minOf(pageSize, maxScan - scanned))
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
                if (save(row.delivery, result.record)) {
                    ClaimOutcome.Claimed(deliveryId, record.ownerId, result.token, alertViewed = row.alert.seenAt != null || row.alert.dismissedAt != null)
                } else {
                    ClaimOutcome.LostRace
                }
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

    /**
     * Releases attempt [token] of [deliveryId] that was claimed but never attempted (see
     * [DeliveryRules.release]); with [expire], the released delivery is finalized as SKIPPED /
     * EXPIRED instead. One transaction, saved as a compare-and-set. [restoredFailure]: see [DeliveryRules.release].
     */
    suspend fun release(
        deliveryId: Long,
        token: AttemptToken,
        nowMillis: Long,
        expire: Boolean = false,
        restoredFailure: FailureCode = FailureCode.NOTIFICATIONS_BLOCKED
    ): ReleaseOutcome =
        database.withTransaction {
            val row = dao.delivery(deliveryId) ?: return@withTransaction ReleaseOutcome.Missing
            val record = MonitoringRowMapper.deliveryRecord(row) ?: return@withTransaction ReleaseOutcome.Malformed
            val released = DeliveryRules.release(record, token, nowMillis, restoredFailure) ?: return@withTransaction ReleaseOutcome.NotHeld
            val result = if (expire) checkNotNull(DeliveryRules.expire(released, nowMillis)) else released
            if (save(row.delivery, result)) ReleaseOutcome.Released(result) else ReleaseOutcome.LostRace
        }

    /**
     * Finalizes owner-local deliveries of alerts detected 24 hours or more before [nowMillis] as
     * SKIPPED / EXPIRED, without an attempt ([OwnerNotificationExpiry]). Other channels, final rows
     * and live leases are untouched; malformed rows are quarantined. Bounded by [maxRows]. Returns
     * how many expired.
     */
    suspend fun expireStale(nowMillis: Long, maxAgeMillis: Long = OwnerNotificationExpiry.MAX_AGE_MILLIS, maxRows: Int = 1_000): Int {
        require(maxRows > 0) { "Invalid limit" }
        val cutoff = OwnerNotificationExpiry.cutoff(nowMillis, maxAgeMillis)
        var expired = 0
        var scanned = 0
        var afterId = 0L
        while (scanned < maxRows) {
            val page = dao.expiryCandidates(nowMillis, cutoff, afterId, minOf(100, maxRows - scanned))
            if (page.isEmpty()) break
            for (candidate in page) {
                scanned++
                val done = database.withTransaction {
                    val row = dao.delivery(candidate.delivery.id) ?: return@withTransaction false
                    val record = MonitoringRowMapper.deliveryRecord(row)
                    if (record == null) {
                        dao.quarantineDelivery(row.delivery.id, row.delivery.rowVersion)
                        return@withTransaction false
                    }
                    if (!OwnerNotificationExpiry.isExpired(row.alert.detectedAt, nowMillis, maxAgeMillis)) return@withTransaction false
                    val result = DeliveryRules.expire(record, nowMillis) ?: return@withTransaction false
                    save(row.delivery, result)
                }
                if (done) expired++
            }
            afterId = page.last().delivery.id
        }
        return expired
    }

    /**
     * Designee Stage 3: finalizes [ownerId]'s outstanding [channel] deliveries to contact [contactId]
     * as SKIPPED / [code] ([DeliveryRules.invalidate]). Meant to run inside the transaction that
     * changes or deletes the contact, so the change and the invalidation commit together. Malformed
     * rows are quarantined. Returns how many were invalidated.
     */
    suspend fun invalidateDesignee(ownerId: Long, contactId: Long, channel: DeliveryChannel, code: SkipCode, nowMillis: Long): Int =
        database.withTransaction {
            require(channel.reachesDesignee) { "Not a designee channel" }
            val key = MonitoringRowMapper.recipientKey(com.phms.app.monitoring.Recipient.Designee(contactId))
            var invalidated = 0
            for (row in dao.outstandingDesigneeDeliveries(ownerId, key, channel.name)) {
                val record = MonitoringRowMapper.deliveryRecord(row)
                if (record == null) {
                    dao.quarantineDelivery(row.delivery.id, row.delivery.rowVersion)
                    continue
                }
                val next = DeliveryRules.invalidate(record, code, nowMillis) ?: continue
                check(save(row.delivery, next)) { "Delivery changed during its contact's transaction" } // Rolls the contact change back.
                invalidated++
            }
            invalidated
        }

    /**
     * Designee Stage 4: finalizes designee delivery [deliveryId] as SKIPPED / EXPIRED if its alert is
     * 24 hours old or more ([DeliveryRules.expireHandoff]); compare-and-set. True if it was expired now.
     */
    suspend fun expireDesignee(deliveryId: Long, nowMillis: Long): Boolean = database.withTransaction {
        val row = dao.delivery(deliveryId) ?: return@withTransaction false
        val record = MonitoringRowMapper.deliveryRecord(row) ?: return@withTransaction false
        val next = DeliveryRules.expireHandoff(record, row.alert.detectedAt, nowMillis) ?: return@withTransaction false
        save(row.delivery, next)
    }

    /**
     * Designee Stage 4: expires [ownerId]'s stale designee handoffs (owner-scoped; used when the Alerts
     * screen is shown). Returns how many were finalized.
     */
    suspend fun expireDesigneeHandoffs(ownerId: Long, nowMillis: Long): Int {
        var expired = 0
        for (row in dao.designeeDeliveries(ownerId)) {
            if (row.delivery.state == MonitoringRowMapper.PENDING || row.delivery.state == MonitoringRowMapper.IN_FLIGHT) {
                if (expireDesignee(row.delivery.id, nowMillis)) expired++
            }
        }
        return expired
    }

    /** The delivery and its parent alert's read state and detection time, or null if missing or malformed. */
    suspend fun current(deliveryId: Long): Current? {
        val row = dao.delivery(deliveryId) ?: return null
        val record = MonitoringRowMapper.deliveryRecord(row) ?: return null
        return Current(record, row.alert.seenAt != null || row.alert.dismissedAt != null, row.alert.detectedAt)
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
