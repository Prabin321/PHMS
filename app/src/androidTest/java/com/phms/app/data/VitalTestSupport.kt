package com.phms.app.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider

/** Fresh in-memory canonical database for each test; nothing touches the real phms.db. */
internal fun newInMemoryPhmsDatabase(): PhmsDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), PhmsDatabase::class.java)
        .addCallback(PhmsDatabase.MEDICINE_TYPE_SEED)
        .build()

/**
 * A test account in the canonical `users` table. Hash and salt bytes are opaque placeholders,
 * not real credentials; tests that need a real login use UserRepository or PasswordHasher.
 */
internal fun testUser(loginId: String) = UserEntity(
    firstName = "Test",
    lastName = "User",
    loginId = loginId,
    loginIdKey = normalizeAccountIdentifier(loginId),
    email = "$loginId@example.test",
    emailKey = normalizeAccountIdentifier("$loginId@example.test"),
    phoneRegion = "US",
    phoneDialingCode = "+1",
    phoneText = "202-555-0101",
    passwordHash = ByteArray(32) { 1 },
    passwordSalt = ByteArray(16) { 2 },
    securityQuestion = "What is your birth city?",
    securityAnswerHash = ByteArray(32) { 3 },
    securityAnswerSalt = ByteArray(16) { 4 }
)

internal fun heartRate(userId: Long, bpm: Double, recordedAt: Long = 2_000L) = VitalSignEntity(
    userId = userId,
    type = VitalSignEntity.TYPE_HEART_RATE,
    value1 = bpm,
    unit = VitalSignEntity.UNIT_BPM,
    recordedAt = recordedAt,
)

internal fun bloodPressure(userId: Long, systolic: Double, diastolic: Double, recordedAt: Long = 2_000L) =
    VitalSignEntity(
        userId = userId,
        type = VitalSignEntity.TYPE_BLOOD_PRESSURE,
        value1 = systolic,
        value2 = diastolic,
        unit = VitalSignEntity.UNIT_MMHG,
        recordedAt = recordedAt,
    )

/** Arbitrary test numbers, not the proposed (unapproved) default limits. */
internal fun heartRateLimit(userId: Long, min: Double = 40.0, max: Double = 120.0) = VitalLimitEntity(
    userId = userId,
    type = VitalSignEntity.TYPE_HEART_RATE,
    min1 = min,
    max1 = max,
)
