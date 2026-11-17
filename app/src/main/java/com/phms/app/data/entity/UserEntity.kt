package com.phms.app.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.Locale

/**
 * A registered PHMS user (REG-001 to REG-004). Contract: docs/engineering.md section 3.2, `users`.
 *
 * Several users share one device, and [id] is the `userId` every user-owned table points to.
 *
 * Security: only salted PBKDF2 hashes are stored ([passwordHash], [securityAnswerHash]).
 * This entity has no plaintext password or security-answer field and must never get one.
 *
 * Case-insensitive uniqueness: [loginId] and [email] are stored lowercase (enforced in `init`)
 * and their columns use `COLLATE NOCASE`, so the unique indexes and lookups ignore case even
 * if a row is ever written without going through this class.
 *
 * Personal info ([gender], [age], [weightLbs], [heightIn]) is nullable at the database level
 * only, to allow incremental integration with the registration screen. REG-001 still
 * requires these fields for a completed registration; the registration validator/repository
 * must enforce that. Nullability here is not a relaxation of REG-001.
 */
@Entity(
    tableName = "users",
    indices = [
        Index(value = ["loginId"], unique = true),
        Index(value = ["email"], unique = true),
    ],
)
data class UserEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** The "User ID" (REG-001). Must already be normalized with [normalizeLoginId]. */
    @ColumnInfo(collate = ColumnInfo.NOCASE)
    val loginId: String,
    val firstName: String,
    val lastName: String,
    /** Must already be normalized with [normalizeEmail]. */
    @ColumnInfo(collate = ColumnInfo.NOCASE)
    val email: String,
    val phone: String,
    val passwordHash: String,
    val passwordSalt: String,
    val securityQuestion: String,
    val securityAnswerHash: String,
    val securityAnswerSalt: String,
    val gender: String? = null,
    val age: Int? = null,
    val weightLbs: Double? = null,
    val heightIn: Double? = null,
    /** REG-002: reset to 0 on successful login or password reset. */
    @ColumnInfo(defaultValue = "0")
    val failedLoginCount: Int = 0,
    /** REG-003. */
    @ColumnInfo(defaultValue = "0")
    val failedResetCount: Int = 0,
    /** REG-003 reset lock, epoch millis; 0 = not locked. Lock duration is still team-to-confirm. */
    @ColumnInfo(defaultValue = "0")
    val resetLockedUntil: Long = 0,
    /** DM-004, epoch millis; 0 = never backed up. */
    @ColumnInfo(defaultValue = "0")
    val lastBackupAt: Long = 0,
    /** Epoch millis. */
    val createdAt: Long,
) {
    init {
        require(loginId == normalizeLoginId(loginId)) { "loginId must be normalized with normalizeLoginId()" }
        require(email == normalizeEmail(email)) { "email must be normalized with normalizeEmail()" }
    }

    companion object {
        /** Trims and lowercases a User ID. Format rules (8+ letters/digits) belong to RegistrationValidator. */
        fun normalizeLoginId(raw: String): String = raw.trim().lowercase(Locale.ROOT)

        /** Trims and lowercases an e-mail address. Format rules belong to RegistrationValidator. */
        fun normalizeEmail(raw: String): String = raw.trim().lowercase(Locale.ROOT)
    }
}
