package com.phms.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Monitoring tables (proposed v10). Used only by the owner-scoped [MonitoringRepository], the
 * transaction-bound writer inside `VitalSignsRepository`, and [AlertDeliveryStore]. Every
 * user-facing query is scoped by the alert's `userId`; a delivery has no owner column of its own
 * and is always read joined to its parent alert, whose owner it inherits. Delivery processing
 * selects by those persisted owners, never by the interactive session.
 */
@Dao
internal interface MonitoringDao {
    /** Insert-or-ignore: returns -1 when the (owner, event key) unique index already has this event. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlert(alert: AlertEntity): Long

    /** New deliveries of a newly inserted alert; a duplicate target aborts (and rolls back) the transaction. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDeliveries(deliveries: List<AlertDeliveryEntity>): List<Long>

    @Query("SELECT * FROM alerts WHERE userId = :userId ORDER BY detectedAt DESC, occurredAt DESC, id DESC")
    fun observeAlerts(userId: Long): Flow<List<AlertEntity>>

    @Query("SELECT * FROM alerts WHERE userId = :userId ORDER BY detectedAt DESC, occurredAt DESC, id DESC")
    suspend fun alerts(userId: Long): List<AlertEntity>

    @Query("DELETE FROM alerts WHERE userId = :userId")
    suspend fun deleteForRestore(userId: Long)

    @Query("SELECT * FROM alerts WHERE id = :id AND userId = :userId")
    suspend fun alert(id: Long, userId: Long): AlertEntity?

    /** Conditional, owner-scoped read-state change: applies only if the row still has the expected state. */
    @Query("""
        UPDATE alerts SET seenAt = :seenAt, dismissedAt = :dismissedAt
        WHERE id = :id AND userId = :userId AND seenAt IS :expectedSeenAt AND dismissedAt IS :expectedDismissedAt
    """)
    suspend fun updateReadState(
        id: Long, userId: Long, seenAt: Long?, dismissedAt: Long?, expectedSeenAt: Long?, expectedDismissedAt: Long?
    ): Int

    /** Deliveries of alert [alertId], only if that alert belongs to [userId]. */
    @Query("$DELIVERY_WITH_ALERT WHERE d.alertId = :alertId AND a.userId = :userId ORDER BY d.id")
    suspend fun deliveriesForAlert(alertId: Long, userId: Long): List<AlertDeliveryWithEvent>

    @Query("$DELIVERY_WITH_ALERT WHERE d.id = :id")
    suspend fun delivery(id: Long): AlertDeliveryWithEvent?

    /**
     * One page of queue candidates of one [channel] at [now]: PENDING rows that are due and IN_FLIGHT rows whose
     * lease has expired (or is missing, which is malformed), whatever their attempt budget, so the
     * caller can claim, finalize as exhausted, or quarantine each one. Ordered by due time
     * ([READY_AT]) then id, strictly after the keyset cursor ([afterReadyAt], [afterId]), so every
     * page makes progress and a page of rows that cannot be claimed never hides later rows.
     */
    @Query("""
        $DELIVERY_WITH_ALERT
        WHERE d.channel = :channel
          AND ((d.state = 'PENDING' AND d.nextAttemptAt <= :now)
               OR (d.state = 'IN_FLIGHT' AND (d.leaseUntil IS NULL OR d.leaseUntil <= :now)))
          AND ($READY_AT > :afterReadyAt OR ($READY_AT = :afterReadyAt AND d.id > :afterId))
        ORDER BY $READY_AT, d.id
        LIMIT :limit
    """)
    suspend fun claimCandidates(now: Long, channel: String, afterReadyAt: Long, afterId: Long, limit: Int): List<AlertDeliveryWithEvent>

    /**
     * Of [ids], the owner-notification deliveries that still exist and whose alert is still
     * unread: their device notification may stay. Any other PHMS notification is stale (its
     * account was deleted, or the owner already viewed the alert) and is cancelled.
     */
    @Query("""
        SELECT d.id FROM alert_deliveries d JOIN alerts a ON a.id = d.alertId
        WHERE d.id IN (:ids) AND d.channel = 'LOCAL_NOTIFICATION' AND a.seenAt IS NULL AND a.dismissedAt IS NULL
    """)
    suspend fun unviewedLocalDeliveryIds(ids: List<Long>): List<Long>

    /**
     * Owner-local deliveries whose alert was detected at or before [cutoff] and that are not being
     * attempted (PENDING, or IN_FLIGHT with an expired lease), after [afterId], by id. Other
     * channels are never selected.
     */
    @Query("""
        $DELIVERY_WITH_ALERT
        WHERE d.channel = 'LOCAL_NOTIFICATION' AND a.detectedAt <= :cutoff AND d.id > :afterId
          AND (d.state = 'PENDING' OR (d.state = 'IN_FLIGHT' AND d.leaseUntil <= :now))
        ORDER BY d.id LIMIT :limit
    """)
    suspend fun expiryCandidates(now: Long, cutoff: Long, afterId: Long, limit: Int): List<AlertDeliveryWithEvent>

    /**
     * Designee Stage 3: [ownerId]'s outstanding (PENDING or IN_FLIGHT) deliveries of [channel] to
     * [recipientKey], for invalidation when that contact changes. Owner-scoped through the parent alert.
     */
    @Query("""
        $DELIVERY_WITH_ALERT
        WHERE a.userId = :ownerId AND d.recipientKey = :recipientKey AND d.channel = :channel AND d.state IN ('PENDING', 'IN_FLIGHT')
        ORDER BY d.id
    """)
    suspend fun outstandingDesigneeDeliveries(ownerId: Long, recipientKey: String, channel: String): List<AlertDeliveryWithEvent>

    /** Designee Stage 4: [userId]'s designee deliveries with their alerts, newest alert first (Alerts screen). */
    @Query("$DELIVERY_WITH_ALERT WHERE a.userId = :userId AND d.channel != 'LOCAL_NOTIFICATION' ORDER BY a.detectedAt DESC, a.id DESC, d.id")
    fun observeDesigneeDeliveries(userId: Long): Flow<List<AlertDeliveryWithEvent>>

    @Query("$DELIVERY_WITH_ALERT WHERE a.userId = :userId AND d.channel != 'LOCAL_NOTIFICATION' ORDER BY d.id")
    suspend fun designeeDeliveries(userId: Long): List<AlertDeliveryWithEvent>

    /** Whether any owner-local delivery is still waiting or in flight (no ids or owners are returned). */
    @Query("SELECT EXISTS(SELECT 1 FROM alert_deliveries WHERE channel = 'LOCAL_NOTIFICATION' AND state IN ('PENDING', 'IN_FLIGHT'))")
    suspend fun hasWaitingLocalDeliveries(): Boolean

    /** Compare-and-set on [expectedVersion]; returns 0 if another writer changed the row first. */
    @Query("""
        UPDATE alert_deliveries SET state = :state, attempts = :attempts, nextAttemptAt = :nextAttemptAt,
            claimedAt = :claimedAt, leaseUntil = :leaseUntil, lastFailureCode = :lastFailureCode,
            resultCode = :resultCode, finishedAt = :finishedAt, rowVersion = rowVersion + 1
        WHERE id = :id AND rowVersion = :expectedVersion
    """)
    suspend fun compareAndSetDelivery(
        id: Long, expectedVersion: Long, state: String, attempts: Int, nextAttemptAt: Long, claimedAt: Long?,
        leaseUntil: Long?, lastFailureCode: String?, resultCode: String?, finishedAt: Long?
    ): Int

    /** Takes a malformed row out of the queue (compare-and-set); its other columns are kept for diagnosis. */
    @Query("UPDATE alert_deliveries SET state = 'QUARANTINED', rowVersion = rowVersion + 1 WHERE id = :id AND rowVersion = :expectedVersion")
    suspend fun quarantineDelivery(id: Long, expectedVersion: Long): Int

    companion object {
        /** Queue position: the retry time of a PENDING row, the lease expiry of an IN_FLIGHT one. */
        const val READY_AT = "(CASE WHEN d.state = 'IN_FLIGHT' THEN COALESCE(d.leaseUntil, d.nextAttemptAt) ELSE d.nextAttemptAt END)"

        /** A delivery with every column of its parent alert, prefixed `alert_` (see [AlertDeliveryWithEvent]). */
        const val DELIVERY_WITH_ALERT = "SELECT d.*, " +
            "a.id AS alert_id, a.userId AS alert_userId, a.type AS alert_type, a.eventKey AS alert_eventKey, " +
            "a.sourceId AS alert_sourceId, a.sourceRevision AS alert_sourceRevision, a.sourceCode AS alert_sourceCode, " +
            "a.occurredAt AS alert_occurredAt, a.detectedAt AS alert_detectedAt, a.urgency AS alert_urgency, " +
            "a.seenAt AS alert_seenAt, a.dismissedAt AS alert_dismissedAt, " +
            "$READY_AT AS readyAt " +
            "FROM alert_deliveries d JOIN alerts a ON a.id = d.alertId"
    }
}
