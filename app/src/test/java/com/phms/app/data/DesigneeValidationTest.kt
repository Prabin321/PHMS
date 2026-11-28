package com.phms.app.data

import com.phms.app.INVALID_PHONE_MESSAGE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Designee Delivery Stage 2: emergency-contact input validation and consent timing (pure; fictional data). */
class DesigneeValidationTest {
    private fun input(name: String = "Demo Contact", phone: String = "", email: String = "", sms: Boolean = false, mail: Boolean = false, region: String = "US") =
        DesigneeInput(name, phone, region, email, sms, mail)

    @Test
    fun smsOnlyEmailOnlyAndBothAreCanonicalized() {
        assertEquals(ValidDesignee("Demo Contact", "+12025550101", null, true, false),
            DesigneeValidation.validate(input(phone = "(202) 555-0101", sms = true)).first)
        assertEquals(ValidDesignee("Demo Contact", null, "demo@example.test", false, true),
            DesigneeValidation.validate(input(name = "  Demo Contact ", email = " demo@example.test ", mail = true)).first)
        assertEquals(ValidDesignee("Demo Contact", "+12025550101", "demo@example.test", true, true),
            DesigneeValidation.validate(input(phone = "202-555-0101", email = "demo@example.test", sms = true, mail = true)).first)
        // A contact with destinations but no consent yet is valid (no channel is allowed).
        assertEquals(ValidDesignee("Demo Contact", "+12025550101", null, false, false),
            DesigneeValidation.validate(input(phone = "202-555-0101")).first)
    }

    @Test
    fun missingOrInvalidFieldsAreReportedAndNothingIsAccepted() {
        val empty = DesigneeValidation.validate(input(name = " "))
        assertNull(empty.first)
        assertEquals(DesigneeValidation.NAME_REQUIRED, empty.second.name)
        assertEquals(DesigneeValidation.CONTACT_REQUIRED, empty.second.contact)
        assertEquals(DesigneeValidation.NAME_TOO_LONG, DesigneeValidation.validate(input(name = "x".repeat(81), email = "a@example.test")).second.name)
        assertEquals(DesigneeValidation.NAME_INVALID, DesigneeValidation.validate(input(name = "Bad\nName", email = "a@example.test")).second.name)
        assertEquals(INVALID_PHONE_MESSAGE, DesigneeValidation.validate(input(phone = "123")).second.phone)
        assertTrue(DesigneeValidation.validate(input(phone = "020 7946 0018")).second.phone != null) // A UK number under the US region.
        assertEquals(DesigneeValidation.PHONE_EXTENSION, DesigneeValidation.validate(input(phone = "202-555-0101 ext. 7")).second.phone)
        for (bad in listOf("not-an-email", "a@b@example.test", "a,b@example.test", "x@localhost")) {
            assertEquals(bad, DesigneeValidation.EMAIL_INVALID, DesigneeValidation.validate(input(email = bad)).second.email)
        }
        // Consent needs a usable destination for that channel.
        val consentWithout = DesigneeValidation.validate(input(email = "a@example.test", sms = true))
        assertNull(consentWithout.first)
        assertEquals(DesigneeValidation.SMS_NEEDS_PHONE, consentWithout.second.smsConsent)
        assertEquals(DesigneeValidation.EMAIL_NEEDS_ADDRESS, DesigneeValidation.validate(input(phone = "202-555-0101", email = "bad", mail = true)).second.emailConsent)
        assertTrue(DesigneeValidation.validate(input(phone = "202-555-0101")).second.isEmpty)
    }

    @Test
    fun consentIsKeptOnlyForTheSameDestinationAndRestartsAfterRevocation() {
        val earlier = 1_000L
        val now = 9_000L
        assertNull(DesigneeValidation.consentAt(checked = false, previousAt = earlier, sameDestination = true, wasRevoked = false, now = now))
        assertEquals(earlier, DesigneeValidation.consentAt(true, earlier, sameDestination = true, wasRevoked = false, now = now))
        assertEquals(now, DesigneeValidation.consentAt(true, earlier, sameDestination = false, wasRevoked = false, now = now)) // New address.
        assertEquals(now, DesigneeValidation.consentAt(true, null, sameDestination = true, wasRevoked = false, now = now)) // Newly allowed.
        assertEquals(now, DesigneeValidation.consentAt(true, earlier, sameDestination = true, wasRevoked = true, now = now)) // Restored.
    }

    @Test
    fun inputsAndContactsNeverPrintPersonalDetails() {
        val text = input(name = "Demo Contact", phone = "202-555-0101", email = "demo@example.test").toString() +
            DesigneeValidation.validate(input(name = "Demo Contact", phone = "202-555-0101")).first +
            StoredDesignee(5, 1, "Demo Contact", "+12025550101", "demo@example.test", 1, 1, null, 0, 1)
        for (secret in listOf("Demo", "555", "example")) assertFalse(secret, text.contains(secret))
    }

    @Test
    fun aStoredNumberIsShownBackInItsRegionForEditing() {
        assertEquals("US" to "(202) 555-0101", DesigneeRecords.phoneFields("+12025550101"))
        assertNull(DesigneeRecords.phoneFields("not a number"))
    }
}
