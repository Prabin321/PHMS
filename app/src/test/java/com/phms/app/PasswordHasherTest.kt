package com.phms.app

import com.phms.app.security.PasswordHasher
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordHasherTest {
    @Test
    fun credentialsUseIndependentSaltsAndPreserveExactPassword() {
        val password = " Health1! "
        val first = PasswordHasher.hash(password)
        val second = PasswordHasher.hash(password)

        assertFalse(first.salt.contentEquals(second.salt))
        assertFalse(first.hash.contentEquals(second.hash))
        assertTrue(PasswordHasher.verify(password, first))
        assertFalse(PasswordHasher.verify(password.trim(), first))
        assertFalse(PasswordHasher.verify(" health1! ", first))
    }
}
