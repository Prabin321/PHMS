package com.phms.app.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A saved vital-sign reading (VIT-001 to VIT-004). Contract: docs/engineering.md section 3.2,
 * `vital_signs`.
 *
 * Validation (VIT-002) and limit checking (VIT-004) are not done here; they belong to the
 * Vital Signs feature logic (not implemented yet). Deleting the owning user cascades.
 * Added to [PhmsDatabase] in version 9 by [PhmsDatabase.MIGRATION_8_9].
 */
@Entity(
    tableName = "vital_signs",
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
        Index(value = ["userId", "recordedAt"]),
    ],
)
internal data class VitalSignEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val userId: Long,
    /** One of the `TYPE_*` constants. */
    val type: String,
    /** Systolic for blood pressure; the reading for every other type. */
    val value1: Double,
    /** Diastolic for blood pressure only; null for other types. */
    val value2: Double? = null,
    /** One of the `UNIT_*` constants. */
    val unit: String,
    /** Epoch millis chosen by the user. */
    val recordedAt: Long,
    /** Epoch millis of the last edit (VIT-003); 0 = never edited. */
    val updatedAt: Long = 0,
    /** Result of VIT-004 at save time. */
    val outOfLimit: Boolean = false,
) {
    companion object {
        const val TYPE_BLOOD_PRESSURE = "BLOOD_PRESSURE"
        const val TYPE_GLUCOSE = "GLUCOSE"
        const val TYPE_CHOLESTEROL = "CHOLESTEROL"
        const val TYPE_HEART_RATE = "HEART_RATE"

        val TYPES = listOf(TYPE_BLOOD_PRESSURE, TYPE_GLUCOSE, TYPE_CHOLESTEROL, TYPE_HEART_RATE)

        const val UNIT_MMHG = "mmHg"
        const val UNIT_MG_DL = "mg/dL"
        const val UNIT_BPM = "bpm"
    }
}
