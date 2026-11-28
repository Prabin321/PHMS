package com.phms.app.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Designee Delivery Stage 1: the generic message text reveals no health, account or contact detail. */
class DesigneeMessageTextTest {
    private val sms = DesigneeMessageText.forChannel(DeliveryChannel.DESIGNEE_SMS)
    private val email = DesigneeMessageText.forChannel(DeliveryChannel.DESIGNEE_EMAIL)
    private val all = listOf(sms.body, email.body, email.subject!!)

    @Test
    fun theTextIdentifiesPhmsAndIsTheSameForEveryAlert() {
        assertTrue(all.all { it.contains("PHMS") })
        assertNull(sms.subject)
        assertEquals("PHMS alert", email.subject)
        assertTrue(sms.body.length <= 160) // One SMS segment.
        // The text does not depend on the event: there is no input through which details could enter.
        assertEquals(sms, DesigneeMessageText.forChannel(DeliveryChannel.DESIGNEE_SMS))
        assertThrows(IllegalArgumentException::class.java) { DesigneeMessageText.forChannel(DeliveryChannel.LOCAL_NOTIFICATION) }
    }

    @Test
    fun noHealthDetailIdentifierOrClinicalClaimAppears() {
        val forbidden = listOf(
            // Alert types, vital signs and measurements.
            "vital", "heart", "pulse", "blood", "pressure", "glucose", "sugar", "temperature", "oxygen", "cholesterol", "weight",
            "bpm", "mmhg", "mg", "limit", "threshold", "reading",
            // Medication and interaction details.
            "medication", "medicine", "dose", "dosage", "tablet", "missed", "warfarin", "aspirin", "interaction", "conflict",
            "life-threatening", "verified", "clinically", "safe",
            // Identity and contact details.
            "@", "+", "http", "login", "account", "id:", "contact:"
        )
        for (text in all) {
            val lower = text.lowercase()
            for (word in forbidden) assertFalse("'$word' in message", lower.contains(word))
            assertFalse("digits in message", text.any(Char::isDigit)) // No values, times, ids or numbers.
        }
        // It does say what it is not.
        assertTrue(email.body.contains("not a medical service") && email.body.contains("does not contact emergency services"))
        assertTrue(sms.body.contains("no health details") && email.body.contains("no health details"))
    }
}
