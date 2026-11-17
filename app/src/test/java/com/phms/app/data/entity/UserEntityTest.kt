package com.phms.app.data.entity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** JVM tests for the lowercase-storage rule on `users.loginId` and `users.email`. */
class UserEntityTest {

    private fun user(loginId: String, email: String) = UserEntity(
        loginId = loginId,
        firstName = "Test",
        lastName = "User",
        email = email,
        phone = "8175550100",
        passwordHash = "h",
        passwordSalt = "s",
        securityQuestion = "q",
        securityAnswerHash = "ah",
        securityAnswerSalt = "as",
        createdAt = 0L,
    )

    @Test
    fun normalizeTrimsAndLowercases() {
        assertEquals("alice1234", UserEntity.normalizeLoginId("  Alice1234\t"))
        assertEquals("alice@example.com", UserEntity.normalizeEmail(" ALICE@Example.com "))
    }

    @Test
    fun acceptsNormalizedValues() {
        user("alice1234", "alice@example.com")
    }

    @Test
    fun rejectsMixedCaseLoginId() {
        assertThrows(IllegalArgumentException::class.java) { user("Alice1234", "alice@example.com") }
    }

    @Test
    fun rejectsMixedCaseEmail() {
        assertThrows(IllegalArgumentException::class.java) { user("alice1234", "Alice@example.com") }
    }

    @Test
    fun rejectsUntrimmedValues() {
        assertThrows(IllegalArgumentException::class.java) { user(" alice1234", "alice@example.com") }
    }
}
