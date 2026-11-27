package com.phms.app.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * PROPOSED Room v10 Monitoring tables (MON-004 first). The version number is provisional and
 * must be coordinated with Prabin and Mark before integration. Rows hold only owner ids, opaque
 * source ids, timestamps and structured codes: never measured values, units, limits, medicine
 * names or free text. They map to the Phase 1/2A domain types in com.phms.app.monitoring through
 * MonitoringRowMapper, which validates every row (rows are untrusted until mapped).
 */

/** One recorded Monitoring alert. Unique per (owner, event key). */
@Entity(
    tableName = "alerts",
    foreignKeys = [ForeignKey(
        entity = UserEntity::class, parentColumns = ["id"], childColumns = ["userId"], onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index(value = ["userId", "eventKey"], unique = true),
        Index(value = ["userId", "detectedAt"])
    ]
)
internal data class AlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long,
    /** `AlertType.code`. */
    val type: String,
    /** Versioned event key (`EventKeys`). */
    val eventKey: String,
    /** Source record id (MON-004: the vital reading id). */
    val sourceId: Long,
    /** Source revision (MON-004: the reading's committed `updatedAt`, 0 for a new reading). */
    val sourceRevision: Long,
    /** Structured source code (MON-004: the vital type code). */
    val sourceCode: String,
    /** When the cause happened (reading time); any signed epoch-millisecond value. */
    val occurredAt: Long,
    /** When PHMS recorded the event; positive. */
    val detectedAt: Long,
    /** `AlertUrgency.name`. */
    val urgency: String,
    @ColumnInfo(defaultValue = "NULL") val seenAt: Long? = null,
    @ColumnInfo(defaultValue = "NULL") val dismissedAt: Long? = null
)

/**
 * One delivery target of one alert, with its attempt state. Unique per (alert, channel,
 * recipient). There is deliberately **no `userId` column**: the owner is always the parent
 * alert's `userId` (reached through the `alertId` foreign key), so a delivery can never belong
 * to a different account than its alert, and deleting the account cascades users → alerts →
 * alert_deliveries. [rowVersion] increases on every update; every state change is a
 * compare-and-set on it, so two workers cannot both claim, or both complete, the same attempt.
 * [state] may also be `QUARANTINED`: a row that failed validation, taken out of the queue
 * without being attempted.
 */
@Entity(
    tableName = "alert_deliveries",
    foreignKeys = [
        ForeignKey(entity = AlertEntity::class, parentColumns = ["id"], childColumns = ["alertId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [
        Index(value = ["alertId", "channel", "recipientKey"], unique = true),
        Index(value = ["state", "nextAttemptAt"]),
        Index(value = ["state", "leaseUntil"])
    ]
)
internal data class AlertDeliveryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val alertId: Long,
    /** `DeliveryChannel.name`. */
    val channel: String,
    /** `owner` or `contact:{id}`. */
    val recipientKey: String,
    /** PENDING, IN_FLIGHT, COMPLETED, SKIPPED, EXHAUSTED, or QUARANTINED (malformed; never attempted). */
    val state: String,
    /** Attempts made (PENDING, EXHAUSTED) or the attempt's generation (IN_FLIGHT, COMPLETED, SKIPPED). */
    val attempts: Int,
    /** PENDING: earliest claim time. */
    val nextAttemptAt: Long,
    /** IN_FLIGHT: claim time and lease expiry. */
    val claimedAt: Long? = null,
    val leaseUntil: Long? = null,
    /** PENDING after a failure: `FailureCode.name`. */
    val lastFailureCode: String? = null,
    /** COMPLETED: POSTED_LOCALLY or HANDED_OFF. SKIPPED: `SkipCode.name`. */
    val resultCode: String? = null,
    /** COMPLETED, SKIPPED, EXHAUSTED: when it became final. */
    val finishedAt: Long? = null,
    val rowVersion: Long = 0
)

/**
 * A delivery row with its whole parent alert (columns prefixed `alert_`), so the mapper can
 * validate the parent and take the owner and event identity from it. [readyAt] is the queue
 * position: `nextAttemptAt` for PENDING, `leaseUntil` for IN_FLIGHT.
 */
internal data class AlertDeliveryWithEvent(
    @Embedded val delivery: AlertDeliveryEntity,
    @Embedded(prefix = "alert_") val alert: AlertEntity,
    @ColumnInfo(name = "readyAt") val readyAt: Long = 0
)
