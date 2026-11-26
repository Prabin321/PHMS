package com.phms.app.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A user's safe limits for one vital-sign type (VIT-004 "user can change the default limits",
 * MON-004). Contract: docs/engineering.md section 3.2, `vital_limits`.
 *
 * At most one row per (userId, type), enforced by a unique index. Deleting the owning user
 * cascades.
 *
 * Open decision: the default limit values in engineering.md are proposals ("team to confirm"),
 * and when/where defaults are created for a new user is not decided yet. No defaults are seeded
 * by the database. Added to [PhmsDatabase] in version 9 by [PhmsDatabase.MIGRATION_8_9].
 */
@Entity(
    tableName = "vital_limits",
    foreignKeys = [
        ForeignKey(
            entity = UserEntity::class,
            parentColumns = ["id"],
            childColumns = ["userId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["userId"]),
        Index(value = ["userId", "type"], unique = true),
    ],
)
internal data class VitalLimitEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val userId: Long,
    /** One of the [VitalSignEntity] `TYPE_*` constants. */
    val type: String,
    /** Systolic limits for blood pressure; the reading limits for other types. */
    val min1: Double,
    val max1: Double,
    /** Diastolic limits for blood pressure only; null for other types. */
    val min2: Double? = null,
    val max2: Double? = null,
)
