package com.phms.app.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One row per successful login (REG-002 post-condition "log the date and time of login").
 * Contract: docs/engineering.md section 3.2, `login_logs`. Insert-only.
 *
 * Deleting the owning user (DM-007) cascades to these rows.
 */
@Entity(
    tableName = "login_logs",
    foreignKeys = [
        ForeignKey(
            entity = UserEntity::class,
            parentColumns = ["id"],
            childColumns = ["userId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["userId"])],
)
data class LoginLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val userId: Long,
    /** Epoch millis of the successful login. */
    val loggedInAt: Long,
)
