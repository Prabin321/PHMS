package com.phms.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RegistrationValidationTest {
    @Test
    fun userIdAcceptsEightOrMoreAlphanumericCharacters() {
        assertEquals("User ID must contain at least 8 characters", registrationUserIdError("Avery01"))
        assertNull(registrationUserIdError("Avery001"))
        assertNull(registrationUserIdError("Avery002"))
        assertNull(registrationUserIdError("Avery0002"))
    }

    @Test
    fun userIdRejectsWildCharacters() {
        for (id in listOf("Avery_03", "Avery!04")) {
            assertEquals("User ID must contain only letters and numbers", registrationUserIdError(id))
        }
    }

    @Test
    fun passwordRequiresEachDocumentedCharacterType() {
        assertEquals("Password must contain an uppercase letter", registrationPasswordError("health1!"))
        assertEquals("Password must contain a number", registrationPasswordError("Health!!"))
        assertEquals("Password must contain a special character", registrationPasswordError("Health11"))
        assertEquals("Password must contain a letter", registrationPasswordError("12345!"))
        assertNull(registrationPasswordError("A1!"))
    }
}
