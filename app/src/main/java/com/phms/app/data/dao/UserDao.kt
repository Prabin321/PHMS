package com.phms.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.phms.app.data.entity.UserEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data access for `users` (REG-001 to REG-004, DM-007).
 *
 * Read/write only: hashing, validation, attempt limits and session handling belong to
 * `logic/` and `session/`. There is deliberately no general `@Update`/`@Delete`; every write
 * targets one user's row by [UserEntity.id].
 *
 * `loginId` and `email` columns are `COLLATE NOCASE`, so lookups below ignore case.
 */
@Dao
interface UserDao {

    /**
     * REG-001. Returns the new user's id. Throws `SQLiteConstraintException` if the User ID or
     * e-mail is already registered (case-insensitive), so duplicates are never overwritten.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(user: UserEntity): Long

    @Query("SELECT * FROM users WHERE id = :userId")
    suspend fun getById(userId: Long): UserEntity?

    @Query("SELECT * FROM users WHERE id = :userId")
    fun observeById(userId: Long): Flow<UserEntity?>

    /** REG-002: login accepts either the User ID or the e-mail address. */
    @Query("SELECT * FROM users WHERE loginId = :identifier OR email = :identifier LIMIT 1")
    suspend fun findByLoginIdOrEmail(identifier: String): UserEntity?

    /** REG-003: forgot-password requires both the User ID and the e-mail to match one user. */
    @Query("SELECT * FROM users WHERE loginId = :loginId AND email = :email LIMIT 1")
    suspend fun findByLoginIdAndEmail(loginId: String, email: String): UserEntity?

    /** REG-001 duplicate check before submitting (the unique index is still the final guard). */
    @Query("SELECT EXISTS(SELECT 1 FROM users WHERE loginId = :loginId)")
    suspend fun isLoginIdTaken(loginId: String): Boolean

    /** REG-001 duplicate check before submitting (the unique index is still the final guard). */
    @Query("SELECT EXISTS(SELECT 1 FROM users WHERE email = :email)")
    suspend fun isEmailTaken(email: String): Boolean

    /** REG-002 failed attempt. Returns the number of rows changed (0 if the user does not exist). */
    @Query("UPDATE users SET failedLoginCount = failedLoginCount + 1 WHERE id = :userId")
    suspend fun incrementFailedLoginCount(userId: Long): Int

    /** REG-002 successful login / REG-003 successful reset. */
    @Query("UPDATE users SET failedLoginCount = 0 WHERE id = :userId")
    suspend fun resetFailedLoginCount(userId: Long): Int

    /** REG-003 failed reset attempt. */
    @Query("UPDATE users SET failedResetCount = failedResetCount + 1 WHERE id = :userId")
    suspend fun incrementFailedResetCount(userId: Long): Int

    /** REG-003 lock. [lockedUntil] is epoch millis; the duration is decided by the caller. */
    @Query("UPDATE users SET resetLockedUntil = :lockedUntil WHERE id = :userId")
    suspend fun setResetLockedUntil(userId: Long, lockedUntil: Long): Int

    /** REG-003 successful reset: clears the reset counter and lock. */
    @Query("UPDATE users SET failedResetCount = 0, resetLockedUntil = 0 WHERE id = :userId")
    suspend fun clearResetState(userId: Long): Int

    /** REG-003 new password. Takes the already-computed salted hash, never a plaintext password. */
    @Query("UPDATE users SET passwordHash = :passwordHash, passwordSalt = :passwordSalt WHERE id = :userId")
    suspend fun updatePassword(userId: Long, passwordHash: String, passwordSalt: String): Int

    /**
     * DM-007. Deletes one user; foreign keys cascade to every row that user owns and leave
     * other users untouched. Password re-confirmation and alarm cancellation are the caller's job.
     */
    @Query("DELETE FROM users WHERE id = :userId")
    suspend fun deleteById(userId: Long): Int
}
