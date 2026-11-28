package com.phms.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Data access for `vital_limits` (VIT-004 user-changeable limits, MON-004).
 *
 * Rows are addressed by (userId, type), the table's unique key, and every read, update and
 * delete is scoped by `userId`. There is no general `@Update`/`@Delete`. No default limits are
 * seeded here; how a new user's defaults are created is still an open team decision.
 */
@Dao
internal interface VitalLimitDao {

    /**
     * Inserts limits for a type the user has none for yet. Throws `SQLiteConstraintException`
     * if the user already has limits for that type, or the user does not exist.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(limit: VitalLimitEntity): Long

    @Query("SELECT * FROM vital_limits WHERE userId = :userId ORDER BY type")
    fun observeForUser(userId: Long): Flow<List<VitalLimitEntity>>

    @Query("SELECT * FROM vital_limits WHERE userId = :userId ORDER BY type")
    suspend fun limitsForBackup(userId: Long): List<VitalLimitEntity>

    @Query("DELETE FROM vital_limits WHERE userId = :userId")
    suspend fun deleteForRestore(userId: Long)

    /** VIT-004 / MON-004: limits for checking one reading. Null if none are set. */
    @Query("SELECT * FROM vital_limits WHERE userId = :userId AND type = :type")
    suspend fun getForUserAndType(userId: Long, type: String): VitalLimitEntity?

    /** VIT-004: change limits the user already has. Returns 0 if [userId] has none for [type]. */
    @Query(
        "UPDATE vital_limits SET min1 = :min1, max1 = :max1, min2 = :min2, max2 = :max2 " +
            "WHERE userId = :userId AND type = :type",
    )
    suspend fun updateLimits(
        userId: Long,
        type: String,
        min1: Double,
        max1: Double,
        min2: Double?,
        max2: Double?,
    ): Int

    /**
     * VIT-004: save limits for (limit.userId, limit.type), updating the existing row or inserting
     * one if none exists, atomically. Range validation is the caller's responsibility.
     */
    @Transaction
    suspend fun save(limit: VitalLimitEntity) {
        val updated = updateLimits(limit.userId, limit.type, limit.min1, limit.max1, limit.min2, limit.max2)
        if (updated == 0) insert(limit.copy(id = 0))
    }

    /** Removes the user's limits for one type. Returns 0 if [userId] has none for [type]. */
    @Query("DELETE FROM vital_limits WHERE userId = :userId AND type = :type")
    suspend fun deleteForUserAndType(userId: Long, type: String): Int
}
