package com.phms.app.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.phms.app.data.entity.UserEntity
import com.phms.app.data.entity.VitalLimitEntity
import com.phms.app.data.entity.VitalSignEntity

/** Fresh in-memory database for each test; nothing touches the real phms.db. */
fun newInMemoryDatabase(): AppDatabase =
    Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        AppDatabase::class.java,
    ).build()

/**
 * Test user. Hash/salt values are opaque placeholders (hashing is not part of Step 2);
 * they are not real passwords.
 */
fun testUser(loginId: String, email: String = "$loginId@example.com") = UserEntity(
    loginId = UserEntity.normalizeLoginId(loginId),
    firstName = "Test",
    lastName = "User",
    email = UserEntity.normalizeEmail(email),
    phone = "8175550100",
    passwordHash = "hash-placeholder",
    passwordSalt = "salt-placeholder",
    securityQuestion = "What is your birth city?",
    securityAnswerHash = "answer-hash-placeholder",
    securityAnswerSalt = "answer-salt-placeholder",
    createdAt = 1_000L,
)

fun heartRate(userId: Long, bpm: Double, recordedAt: Long = 2_000L) = VitalSignEntity(
    userId = userId,
    type = VitalSignEntity.TYPE_HEART_RATE,
    value1 = bpm,
    unit = VitalSignEntity.UNIT_BPM,
    recordedAt = recordedAt,
)

fun bloodPressure(userId: Long, systolic: Double, diastolic: Double, recordedAt: Long = 2_000L) =
    VitalSignEntity(
        userId = userId,
        type = VitalSignEntity.TYPE_BLOOD_PRESSURE,
        value1 = systolic,
        value2 = diastolic,
        unit = VitalSignEntity.UNIT_MMHG,
        recordedAt = recordedAt,
    )

/** Arbitrary test numbers, not the proposed (unapproved) default limits. */
fun heartRateLimit(userId: Long, min: Double = 40.0, max: Double = 120.0) = VitalLimitEntity(
    userId = userId,
    type = VitalSignEntity.TYPE_HEART_RATE,
    min1 = min,
    max1 = max,
)
