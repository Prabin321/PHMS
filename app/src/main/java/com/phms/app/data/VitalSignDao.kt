package com.phms.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Data access for `vital_signs` (VIT-001 to VIT-004).
 *
 * Every read, update and delete is scoped by `userId`, so one user can never read or change
 * another user's readings, even with a guessed reading id. There is no general
 * `@Update`/`@Delete`. Screens use [VitalSignsRepository], which binds the authenticated user's id
 * and session; never pass a user id taken from input.
 */
@Dao
internal interface VitalSignDao {

    /**
     * VIT-001. Returns the new reading's id. Throws `SQLiteConstraintException` if the owning
     * user does not exist or the id is already used; an existing reading is never replaced.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(vital: VitalSignEntity): Long

    /** VIT-001 display: the user's readings, newest first. */
    @Query("SELECT * FROM vital_signs WHERE userId = :userId ORDER BY recordedAt DESC, id DESC")
    fun observeForUser(userId: Long): Flow<List<VitalSignEntity>>

    @Query("SELECT * FROM vital_signs WHERE userId = :userId ORDER BY id")
    suspend fun readingsForBackup(userId: Long): List<VitalSignEntity>

    @Query("DELETE FROM vital_signs WHERE userId = :userId")
    suspend fun deleteForRestore(userId: Long)

    /** The user's readings of one type, newest first. */
    @Query(
        "SELECT * FROM vital_signs WHERE userId = :userId AND type = :type " +
            "ORDER BY recordedAt DESC, id DESC",
    )
    fun observeForUserByType(userId: Long, type: String): Flow<List<VitalSignEntity>>

    /** VIT-003: load one reading to edit. Returns null if it does not belong to [userId]. */
    @Query("SELECT * FROM vital_signs WHERE id = :id AND userId = :userId")
    suspend fun getById(id: Long, userId: Long): VitalSignEntity?

    /**
     * VIT-003: save a corrected reading (already validated per VIT-002 and re-checked per VIT-004).
     * The type and owner cannot be changed. Returns 0 if the reading does not belong to [userId].
     */
    @Query(
        "UPDATE vital_signs SET value1 = :value1, value2 = :value2, unit = :unit, " +
            "recordedAt = :recordedAt, updatedAt = :updatedAt, outOfLimit = :outOfLimit " +
            "WHERE id = :id AND userId = :userId",
    )
    suspend fun updateReading(
        id: Long,
        userId: Long,
        value1: Double,
        value2: Double?,
        unit: String,
        recordedAt: Long,
        updatedAt: Long,
        outOfLimit: Boolean,
    ): Int

    /**
     * Deletes one reading. No VIT requirement asks for this. It is for future screens or data
     * maintenance. Returns 0 if the reading does not belong to [userId].
     */
    @Query("DELETE FROM vital_signs WHERE id = :id AND userId = :userId")
    suspend fun deleteById(id: Long, userId: Long): Int
}
