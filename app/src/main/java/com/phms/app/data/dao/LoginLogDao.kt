package com.phms.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.phms.app.data.entity.LoginLogEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data access for `login_logs` (REG-002). Insert-only by contract: there are no update or
 * delete methods. Rows are removed only by cascade when the owning user is deleted (DM-007).
 */
@Dao
interface LoginLogDao {

    /** Throws `SQLiteConstraintException` if [log] references a user that does not exist. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(log: LoginLogEntity): Long

    @Query("SELECT * FROM login_logs WHERE userId = :userId ORDER BY loggedInAt DESC, id DESC")
    fun observeForUser(userId: Long): Flow<List<LoginLogEntity>>

    @Query("SELECT * FROM login_logs WHERE userId = :userId ORDER BY loggedInAt DESC, id DESC LIMIT 1")
    suspend fun getLatestForUser(userId: Long): LoginLogEntity?
}
